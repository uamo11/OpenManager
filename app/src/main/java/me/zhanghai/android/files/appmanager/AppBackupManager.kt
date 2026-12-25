/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

import android.content.Context
import android.os.Environment
import com.topjohnwu.superuser.Shell
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.util.inSubshell
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * App backups: /sdcard/OM2/Backups/<package>/<date>/ with the APKs, one tar.gz per data
 * folder and an info.json. The work is done by [AppBackupScripts] in a root shell, or through
 * Shizuku without root: then only the APKs and the shared folders (Android/data, obb, media),
 * since the app's private data cannot be read without root.
 */
object AppBackupManager {

    class Backup(
        val dir: File,
        val packageName: String,
        val label: String,
        val versionName: String,
        /** 0 when the backup does not say. */
        val versionCode: Long,
        val date: Long,
        val sizeBytes: Long,
        val format: AppBackupScripts.Format = AppBackupScripts.Format.OPENMANAGER
    ) {
        /** False for a backup made without root: only the APKs and the shared folders. */
        val hasPrivateData: Boolean get() = File(dir, format.fileOf("data")).isFile

        /** An APK the launcher icon can be read from, or an icon file. */
        val iconSource: File?
            get() = if (format == AppBackupScripts.Format.ROM_SHIFTER) {
                File(dir, "Icon.png").takeIf { it.isFile }
            } else {
                File(dir, "apk/base.apk").takeIf { it.isFile }
                    ?: File(dir, "apk").listFiles { f -> f.name.endsWith(".apk") }?.maxByOrNull { it.length() }
            }
    }

    /** Every backup of one app, newest first. */
    class AppBackups(val packageName: String, val backups: List<Backup>) {
        val newest: Backup get() = backups.first()
        val label: String get() = newest.label
    }

    class Result(
        val isSuccess: Boolean,
        val message: String,
        val privateData: Boolean = true,
        /** After a restore: whether the app got a new user id and whether its ANDROID_ID changed. */
        val notes: AppBackupScripts.RestoreNotes? = null
    )

    val root: File get() = File(Environment.getExternalStorageDirectory(), "OM2/Backups")

    fun isAvailable(): Boolean = Shell.isAppGrantedRoot() == true

    /** Blocking: call it off the main thread. [via] is root or Shizuku (see [PrivilegedCommand]). */
    fun backup(app: AppModel, via: PrivilegedCommand.Via = PrivilegedCommand.Via.ROOT): Result {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        val dir = File(File(root, app.packageName), stamp)
        val apkDir = File(app.sourceDir).parent ?: return Result(false, "no APK folder")
        val privateData = via == PrivilegedCommand.Via.ROOT
        val script = AppBackupScripts.backup(
            app.packageName, apkDir, dir.absolutePath, privateData = privateData,
            // Stopping ourselves would cut our own backup short.
            stopApp = app.packageName != BuildConfig.APPLICATION_ID
        )
        val (out, code) = run(script, via)
        if (!out.contains("OM_BACKUP_OK")) {
            run("rm -rf '${dir.absolutePath}'", via)
            return Result(false, out.lines().lastOrNull { it.isNotBlank() } ?: "exit $code", privateData)
        }
        runCatching {
            File(dir, "info.json").writeText(
                JSONObject()
                    .put("package", app.packageName)
                    .put("label", app.label)
                    .put("versionName", app.versionName)
                    .put("versionCode", app.versionCode)
                    .put("date", System.currentTimeMillis())
                    .put("privateData", privateData)
                    .toString(1)
            )
        }
        return Result(true, dir.absolutePath, privateData)
    }

    private fun run(script: String, via: PrivilegedCommand.Via): Pair<String, Int> =
        if (via == PrivilegedCommand.Via.SHIZUKU) {
            // A big app's data can take minutes to archive.
            val r = me.zhanghai.android.files.provider.root.ShizukuShell.exec(script, timeoutSeconds = 1800)
            (r.out + "\n" + r.err) to r.code
        } else {
            val r = Shell.cmd(script.inSubshell()).exec()
            (r.out + r.err).joinToString("\n") to r.code
        }

    /** Backups of [packageName], newest first: ours and ROM-Shifter's. Blocking. */
    fun list(context: Context, packageName: String): List<Backup> =
        (own(packageName) + shifterBackups(context).filter { it.packageName == packageName })
            .sortedByDescending { it.date }

    /** Every app with a backup, installed or not, by name. Blocking. */
    fun listAll(context: Context): List<AppBackups> =
        (root.listFiles { f -> f.isDirectory }.orEmpty().flatMap { own(it.name) } + shifterBackups(context))
            .groupBy { it.packageName }
            .map { (name, backups) -> AppBackups(name, backups.sortedByDescending { it.date }) }
            .sortedBy { it.label.lowercase() }

    private fun own(packageName: String): List<Backup> =
        File(root, packageName).listFiles { f -> f.isDirectory }.orEmpty().map { dir ->
            val info = runCatching { JSONObject(File(dir, "info.json").readText()) }.getOrNull()
            Backup(
                dir,
                packageName,
                info?.optString("label").orEmpty().ifEmpty { packageName },
                info?.optString("versionName").orEmpty(),
                info?.optLong("versionCode") ?: 0L,
                info?.optLong("date") ?: dir.lastModified(),
                sizeOf(dir)
            )
        }

    private fun sizeOf(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /**
     * Backups made with ROM-Shifter: <folder>/Apps/{User,System}/<app name>/ with Meta.txt. Its
     * folder is "Shifter" unless the user chose another, which it marks with .shifter_dir.
     */
    private fun shifterBackups(context: Context): List<Backup> {
        val storages = context.getExternalFilesDirs(null).mapNotNull { dir ->
            dir?.path?.substringBefore("/Android/", "")?.takeIf { it.isNotEmpty() }?.let(::File)
        }
        return storages
            .flatMap { it.listFiles { f -> f.isDirectory }.orEmpty().asList() }
            .filter { it.name == "Shifter" || File(it, ".shifter_dir").exists() }
            .flatMap { listOf(File(it, "Apps/User"), File(it, "Apps/System")) }
            .flatMap { it.listFiles { f -> f.isDirectory }.orEmpty().asList() }
            .mapNotNull { dir ->
                val metaFile = File(dir, "Meta.txt")
                val meta = runCatching { parseShifterMeta(metaFile.readText()) }.getOrNull()
                    ?: return@mapNotNull null
                val packageName = me.zhanghai.android.files.filelist.ApkInstallHelper
                    .validInstallerName(meta["Package"]) ?: return@mapNotNull null
                Backup(
                    dir,
                    packageName,
                    meta["Name"].orEmpty().ifEmpty { dir.name },
                    meta["Version"].orEmpty(),
                    meta["VersionCode"]?.toLongOrNull() ?: 0L,
                    metaFile.lastModified(),
                    sizeOf(dir),
                    AppBackupScripts.Format.ROM_SHIFTER
                )
            }
    }

    /** Meta.txt: one Key=value per line. */
    internal fun parseShifterMeta(text: String): Map<String, String> = text.lineSequence()
        .filter { '=' in it }
        .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }

    /** Blocking: call it off the main thread. */
    fun restore(
        context: Context,
        backup: Backup,
        mode: AppBackupScripts.Mode = AppBackupScripts.Mode.KEEP_INSTALLED
    ): Result {
        if (backup.packageName == BuildConfig.APPLICATION_ID) return Result(false, "OpenManager is running")
        val script = AppBackupScripts.restore(
            backup.packageName, backup.dir.absolutePath, mode = mode, format = backup.format,
            box = File(context.applicationInfo.nativeLibraryDir, "libom_box.so").path
        )
        val shell = Shell.cmd(script.inSubshell()).exec()
        val out = (shell.out + shell.err).joinToString("\n")
        android.util.Log.d("OMBackup", "Restore ${backup.packageName} ${backup.format} $mode code=${shell.code}")
        return if (out.contains("OM_RESTORE_OK")) {
            Result(true, "", notes = AppBackupScripts.parseRestoreNotes(out))
        } else {
            Result(false, AppBackupScripts.parseError(out) ?: "exit ${shell.code}")
        }
    }

    fun delete(backup: Backup): Boolean = backup.dir.deleteRecursively() ||
        Shell.cmd("rm -rf '${backup.dir.absolutePath}'").exec().isSuccess
}
