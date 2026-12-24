/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.linux

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.extensions.OmFormatException
import me.zhanghai.android.files.extensions.OmJson
import me.zhanghai.android.files.extensions.OmPackageSecurity
import me.zhanghai.android.files.extensions.OmPluginManager
import me.zhanghai.android.files.extensions.OmPluginManifest
import me.zhanghai.android.files.extensions.OmTool
import me.zhanghai.android.files.extensions.requireString
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Installs, updates and removes the programs ([OmTool]) of the plugins. */
object OmTools {
    /** [percent] below 0: not known. [error] or [isDone]: it ended. */
    data class Progress(
        val step: String,
        val percent: Int = -1,
        val detail: String = "",
        val error: String? = null,
        val isDone: Boolean = false
    ) {
        val isRunning: Boolean get() = error == null && !isDone
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** One at a time: they share Alpine and its packages. */
    private val lock = Mutex()
    private val jobs = HashMap<String, Job>()

    private val _progress = MutableStateFlow<Map<String, Progress>>(emptyMap())
    /** By plugin. The last result stays until the next installation. */
    val progress: StateFlow<Map<String, Progress>> = _progress

    fun isSupported(context: Context, abis: List<String>): Boolean = abis.isEmpty() || OmLinux.abi(context) in abis

    fun isReady(context: Context, manifest: OmPluginManifest): Boolean {
        val tool = manifest.tool ?: return true
        return versionFile(context, manifest.id).isFile && tool.commands.values.all { exists(context, manifest.id, tool, it) }
    }

    private fun exists(context: Context, pluginId: String, tool: OmTool, program: String): Boolean {
        val file = if (tool.isAndroid) File(androidDir(context, pluginId), program) else OmLinux.hostFile(context, program)
        // A link of Alpine points to a place that only exists inside it.
        return runCatching { android.system.Os.lstat(file.path) }.isSuccess
    }

    /** The program of a tool with its own screen, or null if it is not installed. */
    fun program(context: Context, manifest: OmPluginManifest): File? =
        manifest.tool?.takeIf { it.isLocked }?.commands?.values?.single()
            ?.let { File(androidDir(context, manifest.id), it) }?.takeIf { it.isFile }

    private fun androidDir(context: Context, pluginId: String) = File(OmLinux.dir(context), "android/$pluginId")

    private fun versionFile(context: Context, pluginId: String) = File(OmLinux.dir(context), "versions/$pluginId")

    fun version(context: Context, pluginId: String): String =
        runCatching { versionFile(context, pluginId).readText() }.getOrDefault("")

    /** Installs it or, if it is there, brings the newest version. */
    fun install(context: Context, manifest: OmPluginManifest) {
        val app = context.applicationContext
        val id = manifest.id
        synchronized(jobs) {
            if (jobs[id]?.isActive == true) return
            _progress.update { it + (id to Progress(app.getString(R.string.om_tool_step_wait))) }
            jobs[id] = scope.launch {
                OmToolInstallService.start(app, manifest.name)
                try {
                    lock.withLock { doInstall(app, manifest) }
                    report(app, manifest, Progress(app.getString(R.string.om_tool_ready_format, manifest.name, version(app, id)), 100, isDone = true))
                } catch (e: CancellationException) {
                    _progress.update { it - id }
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not install ${manifest.id}: $e")
                    report(app, manifest, Progress("", error = e.message ?: e.toString()))
                } finally {
                    synchronized(jobs) { if (jobs.values.count { it.isActive } <= 1) OmToolInstallService.stop(app) }
                }
            }
        }
    }

    fun cancel(pluginId: String) {
        synchronized(jobs) { jobs[pluginId] }?.cancel()
    }

    private fun report(context: Context, manifest: OmPluginManifest, progress: Progress) {
        _progress.update { it + (manifest.id to progress) }
        if (progress.isRunning) OmToolInstallService.progress(context, manifest.name, progress)
    }

    private suspend fun doInstall(context: Context, manifest: OmPluginManifest) {
        val tool = manifest.tool ?: return
        if (!isSupported(context, tool.abis)) throw OmFormatException(context.getString(R.string.om_tool_unsupported))
        fun show(step: Int, percent: Int = -1, detail: String = "") = report(
            context, manifest, Progress(
                if (step == R.string.om_tool_step_program) context.getString(step, manifest.name) else context.getString(step),
                percent, detail
            )
        )
        OmLinux.dir(context).mkdirs()
        if (tool.isAndroid) {
            installAndroid(context, manifest, tool) { show(R.string.om_tool_step_program, it) }
        } else {
            show(R.string.om_tool_step_linux)
            OmLinux.ensureInstalled(context) { show(R.string.om_tool_step_linux, it) }
            show(R.string.om_tool_step_packages)
            if (tool.packages.isNotEmpty()) {
                OmLinux.runScript(context, "apk add -q --no-progress ${tool.packages.joinToString(" ")}")
            }
            show(R.string.om_tool_step_program)
            val settings = OmPluginManager.settingsFor(manifest.id).mapKeys { "SETTING_${it.key.uppercase(Locale.ROOT)}" }
            OmLinux.runScript(context, tool.install, tool.env + settings) { line ->
                show(R.string.om_tool_step_program, percentOf(line), if (percentOf(line) < 0) line else "")
            }
        }
        show(R.string.om_tool_step_check)
        for ((name, program) in tool.commands) {
            if (!exists(context, manifest.id, tool, program)) throw IOException("$name was not installed")
        }
        val output = if (tool.isLocked) {
            // Not a command of the terminal, and never without its lock, not even now.
            OmLinux.runLocked(context, program(context, manifest)!!, listOf("version"))
        } else {
            writeCommands(context, manifest, tool)
            if (tool.version.isNotEmpty()) OmLinux.runTool(context, tool.version) else ""
        }
        versionFile(context, manifest.id).apply { parentFile!!.mkdirs() }
            .writeText(versionOf(output))
    }

    private suspend fun installAndroid(
        context: Context, manifest: OmPluginManifest, tool: OmTool, onProgress: (Int) -> Unit
    ) {
        val address = tool.release.replace("{abi}", OmLinux.abi(context).orEmpty())
        val release = OmJson.parseObject(withContext(Dispatchers.IO) { readText(address) })
        val url = release.requireString("url")
        if (!OmPackageSecurity.isSafeHttpsUrl(url)) throw OmFormatException("Address not allowed: $url")
        val dir = androidDir(context, manifest.id)
        val staging = File(dir.parentFile, "${manifest.id}.new")
        val archive = File(OmLinux.dir(context), "${manifest.id}.tar.gz")
        try {
            OmLinux.deleteTree(staging)
            staging.mkdirs()
            OmLinux.download(url, archive, "SHA-512", release.requireString("sha512"), onProgress)
            onProgress(-1)
            OmLinux.extract(context, archive, staging)
            tool.commands.values.forEach { File(staging, it).setExecutable(true, true) }
            OmLinux.deleteTree(dir)
            if (!staging.renameTo(dir)) throw IOException("Cannot create $dir")
            File(OmLinux.dir(context), "home").mkdirs()
        } finally {
            archive.delete()
            OmLinux.deleteTree(staging)
        }
    }

    private fun readText(address: String): String {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 20_000
        }
        try {
            if (connection.responseCode !in 200..299) throw IOException("HTTP ${connection.responseCode}: $address")
            return connection.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        } finally {
            connection.disconnect()
        }
    }

    private fun writeCommands(context: Context, manifest: OmPluginManifest, tool: OmTool) {
        val dir = OmLinux.toolsDir(context).apply { mkdirs() }
        if (OmLinux.isInstalled(context)) {
            // Also for a tool that runs outside Alpine: Android has none of these.
            for (name in SHARED_COMMANDS) File(dir, name).writeText("runtime=linux\nexec=${SHARED_COMMANDS_DIRS.getValue(name)}/$name\n")
        }
        for ((name, program) in tool.commands) {
            File(dir, name).writeText(definition(tool, program, androidDir(context, manifest.id), Build.VERSION.SDK_INT))
        }
        OmLinux.refreshLinks(context)
    }

    /** Read by native/om-box, applets/linux.rs. */
    internal fun definition(tool: OmTool, program: String, androidDir: File, sdk: Int): String = buildString {
        append("runtime=").append(tool.runtime).append('\n')
        val path = if (tool.isAndroid) File(androidDir, program).path else program
        if (tool.isAndroid && sdk >= Build.VERSION_CODES.Q) {
            // Android 10+ does not start programs of the app's folder, but its linker loads them.
            append("exec=/system/bin/linker64\narg=").append(path).append('\n')
        } else {
            append("exec=").append(path).append('\n')
        }
        for ((name, value) in tool.env) append("env=").append(name).append('=').append(value).append('\n')
    }

    /** Whether removing [manifest] also removes Alpine, with the settings and sessions of the tools. */
    fun isLast(context: Context, manifest: OmPluginManifest): Boolean = OmPluginManager.installedPlugins()
        .none { it.manifest.id != manifest.id && it.manifest.tool != null && versionFile(context, it.manifest.id).isFile }

    suspend fun remove(context: Context, manifest: OmPluginManifest) = withContext(Dispatchers.IO) {
        val tool = manifest.tool ?: return@withContext
        cancel(manifest.id)
        lock.withLock {
            if (isLast(context, manifest)) {
                OmLinux.deleteTree(OmLinux.dir(context))
            } else {
                for (name in tool.commands.keys) File(OmLinux.toolsDir(context), name).delete()
                for (file in filesOf(context, manifest, tool)) OmLinux.deleteTree(file)
                versionFile(context, manifest.id).delete()
                OmLinux.refreshLinks(context)
            }
        }
        _progress.update { it - manifest.id }
    }

    private fun filesOf(context: Context, manifest: OmPluginManifest, tool: OmTool): List<File> =
        if (tool.isAndroid) listOf(androidDir(context, manifest.id)) else tool.files.map { OmLinux.hostFile(context, it) }

    suspend fun size(context: Context, manifest: OmPluginManifest): Long = withContext(Dispatchers.IO) {
        val tool = manifest.tool ?: return@withContext 0L
        OmLinux.size(if (isLast(context, manifest)) listOf(OmLinux.dir(context)) else filesOf(context, manifest, tool))
    }

    /** From the last line: some programs write notices, with the time, before it. */
    internal fun versionOf(output: String): String {
        val line = output.trim().lines().last()
        return VERSION.find(line)?.value ?: line.take(40)
    }

    internal fun percentOf(line: String): Int =
        PERCENT.findAll(line).lastOrNull()?.groupValues?.get(1)?.toDoubleOrNull()?.toInt()?.takeIf { it in 0..100 } ?: -1

    private const val TAG = "OMTools"
    private val VERSION = Regex("\\d+(?:\\.\\d+)+")
    private val PERCENT = Regex("(\\d{1,3}(?:\\.\\d+)?)\\s?%")
    private val SHARED_COMMANDS_DIRS = mapOf("git" to "/usr/bin", "apk" to "/sbin")
    private val SHARED_COMMANDS = SHARED_COMMANDS_DIRS.keys
}
