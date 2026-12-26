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
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.cloud.OmCloud
import me.zhanghai.android.files.extensions.OmExtensionStorage
import me.zhanghai.android.files.extensions.OmFormatException
import me.zhanghai.android.files.extensions.OmJson
import me.zhanghai.android.files.extensions.OmPackageSecurity
import me.zhanghai.android.files.extensions.OmPluginManager
import me.zhanghai.android.files.extensions.OmPluginManifest
import me.zhanghai.android.files.extensions.OmProgramSize
import me.zhanghai.android.files.extensions.OmRegistryItem
import me.zhanghai.android.files.extensions.OmTool
import me.zhanghai.android.files.extensions.requireString
import me.zhanghai.android.files.proxycheck.ProxyCheck
import me.zhanghai.android.files.voices.OmVoices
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
        val file = if (tool.isAndroid) File(androidDir(context, pluginId), program)
        else OmLinux.hostFile(context, program, pluginId.takeIf { tool.isSystem })
        // A link of Linux points to a place that only exists inside it.
        return OmLinux.exists(file)
    }

    /** The program of a tool with its own screen, or null if it is not installed. */
    fun program(context: Context, manifest: OmPluginManifest): File? =
        manifest.tool?.takeIf { it.isLocked }?.commands?.values?.single()
            ?.let { File(androidDir(context, manifest.id), it) }?.takeIf { it.isFile }

    private fun androidDir(context: Context, pluginId: String) = File(OmLinux.dir(context), "android/$pluginId")

    private fun versionFile(context: Context, pluginId: String) = File(OmLinux.dir(context), "versions/$pluginId")

    fun version(context: Context, pluginId: String): String =
        runCatching { versionFile(context, pluginId).readText() }.getOrDefault("")

    /** The checksum of the installed package of a [OmTool.ANDROID] one. */
    private fun releaseFile(context: Context, pluginId: String) = File(OmLinux.dir(context), "releases/$pluginId")

    /**
     * Whether its site has another version than the installed one. Null: not known, without a
     * connection or for the programs of Alpine, whose own installer looks for it.
     */
    suspend fun hasUpdate(context: Context, manifest: OmPluginManifest): Boolean? = withContext(Dispatchers.IO) {
        val tool = manifest.tool?.takeIf { it.isAndroid && isReady(context, manifest) } ?: return@withContext null
        try {
            val release = readRelease(context, tool)
            val installed = runCatching { releaseFile(context, manifest.id).readText() }.getOrNull()
            if (installed != null) !installed.equals(release.requireString("sha512"), true)
            // Installed before 3.8.1, which is the first that writes it down.
            else !isSameVersion(version(context, manifest.id), release.requireString("version"))
        } catch (e: Exception) {
            Log.w(TAG, "Could not look for a new ${manifest.id}: $e")
            null
        }
    }

    /** A package may add a number to the version of its program: 1.0.2 and 1.0.2.1. */
    internal fun isSameVersion(installed: String, released: String): Boolean = installed.isNotEmpty() &&
        released.startsWith(installed) && released.getOrNull(installed.length)?.isDigit() != true

    /** Installs it or, if it is there, brings the newest version. */
    fun install(context: Context, manifest: OmPluginManifest) {
        val app = context.applicationContext
        val id = manifest.id
        synchronized(jobs) {
            if (jobs[id]?.isActive == true) return
            _progress.update { it + (id to Progress(app.getString(R.string.om_tool_step_wait))) }
            jobs[id] = scope.launch {
                OmToolInstallService.start(app, id, manifest.name)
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
                    OmToolInstallService.stop(app, id)
                }
            }
        }
    }

    fun cancel(pluginId: String) {
        synchronized(jobs) { jobs[pluginId] }?.cancel()
    }

    private fun report(context: Context, manifest: OmPluginManifest, progress: Progress) {
        _progress.update { it + (manifest.id to progress) }
        if (progress.isRunning) {
            OmToolInstallService.progress(context, manifest.id, manifest.name, progress.step, progress.percent)
        } else if (!OmToolUi.isWatched(manifest.id)) {
            if (progress.isDone) OmToolInstallService.ended(context, manifest.id, manifest.name, progress.step)
            else OmToolInstallService.ended(
                context, manifest.id, "${manifest.name}: ${context.getString(R.string.om_tool_failed)}", progress.error.orEmpty()
            )
        }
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
        var released = ""
        if (tool.isAndroid) {
            released = installAndroid(context, manifest, tool) { show(R.string.om_tool_step_program, it) }
        } else if (tool.isSystem) {
            show(R.string.om_tool_step_program)
            OmLinux.ensureSystem(context, manifest.id, tool.images.getValue(OmLinux.abi(context)!!)) {
                show(R.string.om_tool_step_program, it)
            }
            show(R.string.om_tool_step_packages)
            OmLinux.runScript(context, tool.install, tool.env + settingsOf(manifest), manifest.id) { line ->
                show(R.string.om_tool_step_packages, percentOf(line), if (percentOf(line) < 0) line else "")
            }
        } else {
            show(R.string.om_tool_step_linux)
            OmLinux.ensureInstalled(context) { show(R.string.om_tool_step_linux, it) }
            show(R.string.om_tool_step_packages)
            if (tool.packages.isNotEmpty()) {
                // As a group of its own: removing the plugin removes what nobody else needs.
                OmLinux.runScript(context, "apk add -q --no-progress -U -u -t ${packageGroup(manifest.id)} ${tool.packages.joinToString(" ")}")
            }
            show(R.string.om_tool_step_program)
            val env = tool.env + settingsOf(manifest) + (EXTRA_GROUP to packageGroup(manifest.id) + "-extra")
            OmLinux.runScript(context, tool.install, env) { line ->
                show(R.string.om_tool_step_program, percentOf(line), if (percentOf(line) < 0) line else "")
            }
        }
        show(R.string.om_tool_step_check)
        for ((name, program) in tool.commands) {
            if (!exists(context, manifest.id, tool, program)) throw IOException("$name was not installed")
        }
        val output = if (tool.ui == OmTool.UI_PROXY_CHECK) {
            // Never without its lock, not even now.
            OmLinux.runLocked(context, program(context, manifest)!!, listOf("version"))
        } else if (tool.isLocked) {
            released
        } else {
            writeCommands(context, manifest, tool)
            if (tool.version.isNotEmpty()) OmLinux.runTool(context, tool.version) else ""
        }
        versionFile(context, manifest.id).apply { parentFile!!.mkdirs() }
            .writeText(versionOf(output))
        if (tool.ui == OmTool.UI_VOICES) OmVoices.setOffered(context, true)
    }

    private fun packageGroup(pluginId: String) = ".$pluginId"

    private fun settingsOf(manifest: OmPluginManifest): Map<String, String> =
        OmPluginManager.settingsFor(manifest.id).mapKeys { "SETTING_${it.key.uppercase(Locale.ROOT)}" }

    private suspend fun installAndroid(
        context: Context, manifest: OmPluginManifest, tool: OmTool, onProgress: (Int) -> Unit
    ): String {
        val release = withContext(Dispatchers.IO) { readRelease(context, tool) }
        val url = release.requireString("url")
        if (!OmPackageSecurity.isSafeHttpsUrl(url)) throw OmFormatException("Address not allowed: $url")
        val dir = androidDir(context, manifest.id)
        val staging = File(dir.parentFile, "${manifest.id}.new")
        val archive = File(OmLinux.dir(context), "${manifest.id}.tar.gz")
        try {
            OmLinux.deleteTree(staging)
            staging.mkdirs()
            val sha512 = release.requireString("sha512")
            OmLinux.download(url, archive, "SHA-512", sha512, onProgress)
            onProgress(-1)
            OmLinux.extract(context, archive, staging)
            tool.commands.values.forEach { File(staging, it).setExecutable(true, true) }
            OmLinux.deleteTree(dir)
            if (!staging.renameTo(dir)) throw IOException("Cannot create $dir")
            releaseFile(context, manifest.id).apply { parentFile!!.mkdirs() }.writeText(sha512)
            File(OmLinux.dir(context), "home").mkdirs()
            return release.requireString("version")
        } finally {
            archive.delete()
            OmLinux.deleteTree(staging)
        }
    }

    private fun readRelease(context: Context, tool: OmTool) =
        OmJson.parseObject(readText(tool.release.replace("{abi}", OmLinux.abi(context).orEmpty())))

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
            File(dir, name).writeText(definition(tool, program, androidDir(context, manifest.id), Build.VERSION.SDK_INT, manifest.id))
        }
        OmLinux.refreshLinks(context)
    }

    /** Read by native/om-box, applets/linux.rs. */
    internal fun definition(tool: OmTool, program: String, androidDir: File, sdk: Int, pluginId: String): String = buildString {
        append("runtime=").append(if (tool.isAndroid) OmTool.ANDROID else OmTool.LINUX).append('\n')
        if (tool.isSystem) append("system=").append(pluginId).append("\nfolder=").append(tool.folder).append('\n')
        val path = if (tool.isAndroid) File(androidDir, program).path else program
        if (tool.isAndroid && sdk >= Build.VERSION_CODES.Q) {
            // Android 10+ does not start programs of the app's folder, but its linker loads them.
            append("exec=/system/bin/linker64\narg=").append(path).append('\n')
        } else {
            append("exec=").append(path).append('\n')
        }
        for ((name, value) in tool.env) append("env=").append(name).append('=').append(value).append('\n')
    }

    private fun othersInstalled(context: Context, manifest: OmPluginManifest): List<OmTool> =
        OmPluginManager.installedPlugins().map { it.manifest }
            .filter { it.id != manifest.id && versionFile(context, it.id).isFile }.mapNotNull { it.tool }

    /** Whether removing [manifest] also removes Alpine, with what all the programs saved there. */
    fun isLast(context: Context, manifest: OmPluginManifest): Boolean = OmLinux.isInstalled(context) &&
        OmLinux.rootfs(context).let { rootfs -> filesOf(context, manifest).any { rootfs.startsWith(it) } }

    /**
     * Ends the program and deletes it with all it saved. It goes on if the screen is closed, and
     * throws if something is left.
     */
    suspend fun remove(context: Context, manifest: OmPluginManifest) {
        val app = context.applicationContext
        scope.async { doRemove(app, manifest) }.await()
    }

    private suspend fun doRemove(context: Context, manifest: OmPluginManifest) {
        val tool = manifest.tool ?: return
        val installation = synchronized(jobs) { jobs[manifest.id] }
        installation?.cancelAndJoin()
        if (tool.ui == OmTool.UI_PROXY_CHECK) ProxyCheck.clear(context)
        if (tool.ui == OmTool.UI_VOICES) {
            OmVoices.setOffered(context, false)
            OmVoices.clear(context)
        }
        if (tool.ui == OmTool.UI_CLOUD) OmCloud.clear()
        lock.withLock {
            val files = filesOf(context, manifest)
            val hadAlpine = OmLinux.isInstalled(context)
            OmLinux.stopProcesses(files)
            for (file in files) OmLinux.deleteTree(file)
            if (tool.runtime == OmTool.LINUX && OmLinux.isInstalled(context)) {
                val group = packageGroup(manifest.id)
                // One that was never installed is an error for apk.
                runCatching { OmLinux.runScript(context, "for g in $group $group-extra; do apk del -q --no-progress ${'$'}g || :; done") }
            }
            if (OmLinux.dir(context).isDirectory) {
                if (hadAlpine && !OmLinux.isInstalled(context)) {
                    for (name in SHARED_COMMANDS) File(OmLinux.toolsDir(context), name).delete()
                }
                for (name in tool.commands.keys) File(OmLinux.toolsDir(context), name).delete()
                OmLinux.refreshLinks(context)
            }
            files.firstOrNull { OmLinux.exists(it) }?.let { throw IOException("Could not delete $it") }
            versionFile(context, manifest.id).delete()
            releaseFile(context, manifest.id).delete()
            OmLinux.deleteAccess(context, manifest.id)
        }
        _progress.update { it - manifest.id }
    }

    /** What removing [manifest] deletes: what nobody else uses goes with it. */
    private fun filesOf(context: Context, manifest: OmPluginManifest): List<File> {
        val tool = manifest.tool ?: return emptyList()
        val others = othersInstalled(context, manifest)
        return when {
            others.isEmpty() -> listOf(OmLinux.dir(context))
            tool.isAndroid -> listOfNotNull(
                androidDir(context, manifest.id),
                // Shared by them; a locked one saves nothing.
                File(OmLinux.dir(context), "home").takeIf { !tool.isLocked && others.none { it.isAndroid && !it.isLocked } }
            )
            tool.isSystem -> listOf(OmLinux.systemDir(context, manifest.id))
            others.none { it.runtime == OmTool.LINUX } -> listOf(OmLinux.rootfs(context))
            else -> (tool.files + SAVED_FILES[manifest.id].orEmpty()).map { OmLinux.hostFile(context, it) }
        }
    }

    /**
     * What installing the program of [item] downloads and takes up on this phone: Alpine too if it
     * is not there yet, since that comes with the first one. Null if the catalog does not say it.
     */
    fun sizeToInstall(context: Context, item: OmRegistryItem): OmProgramSize? {
        val abi = OmLinux.abi(context) ?: return null
        val size = item.programSizes[abi] ?: return null
        return if (item.runtime == OmTool.LINUX && !OmLinux.isInstalled(context)) size + OmLinux.baseSize(abi) else size
    }

    /** The same for an installed plugin, from the last catalog read. */
    fun sizeToInstall(context: Context, manifest: OmPluginManifest): OmProgramSize? =
        OmExtensionStorage.loadCatalogCache(context.filesDir).values.asSequence().flatMap { it.items }
            .firstOrNull { it.id == manifest.id && it.programSizes.isNotEmpty() }?.let { sizeToInstall(context, it) }

    suspend fun size(context: Context, manifest: OmPluginManifest): Long = withContext(Dispatchers.IO) {
        OmLinux.size(filesOf(context, manifest))
    }

    /** From the last line: some programs write notices, with the time, before it. */
    internal fun versionOf(output: String): String {
        val line = output.trim().lines().last()
        return VERSION.find(line)?.value ?: line.take(40)
    }

    internal fun percentOf(line: String): Int =
        PERCENT.findAll(line).lastOrNull()?.groupValues?.get(1)?.toDoubleOrNull()?.toInt()?.takeIf { it in 0..100 } ?: -1

    private const val TAG = "OMTools"
    /** The group for the packages that an install script adds by itself: `apk add -t "$EXTRA_GROUP" ...`. */
    private const val EXTRA_GROUP = "EXTRA_GROUP"
    /** Settings, sessions and sign-ins that the first versions of these plugins do not list. */
    private val SAVED_FILES = mapOf(
        "org.openmanager.opencode" to listOf(
            "/root/.config/opencode", "/root/.local/share/opencode", "/root/.local/state/opencode", "/root/.cache/opencode"
        ),
        "org.openmanager.claude-code" to listOf(
            "/root/.claude", "/root/.claude.json", "/root/.claude.json.backup", "/root/.local/state/claude", "/root/.cache/claude"
        )
    )
    private val VERSION = Regex("\\d+(?:\\.\\d+)+")
    private val PERCENT = Regex("(\\d{1,3}(?:\\.\\d+)?)\\s?%")
    private val SHARED_COMMANDS_DIRS = mapOf("git" to "/usr/bin", "apk" to "/sbin")
    private val SHARED_COMMANDS = SHARED_COMMANDS_DIRS.keys
}
