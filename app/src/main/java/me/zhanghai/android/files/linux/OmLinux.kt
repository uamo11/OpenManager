/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.linux

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.extensions.OmFormatException
import me.zhanghai.android.files.extensions.OmPluginManager
import me.zhanghai.android.files.extensions.OmProgramSize
import me.zhanghai.android.files.extensions.OmSystemImage
import me.zhanghai.android.files.extensions.OmTool
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * The small Alpine Linux where the plugins' tools run without root and without Termux, and the
 * folder with every tool. Android 10+ does not run programs downloaded by an app, so they start
 * through `libom_proot.so` (native/om-proot), which is installed with the APK; `om-linux`
 * (native/om-box, applets/linux.rs) builds its command line.
 */
object OmLinux {
    private const val ALPINE_VERSION = "3.25.1"
    private const val READY_NAME = ".om_ready"
    private const val ACCESS_ALL = "all"
    /** Every Linux has it: it was unpacked whole. In some it is a link to usr/lib. */
    private const val SYSTEM_MARK = "etc/os-release"
    private val MIRRORS = listOf(
        "https://dl-cdn.alpinelinux.org/alpine", "https://mirrors.edge.kernel.org/alpine"
    )
    /** What every tool can count on. */
    private val BASE_PACKAGES = listOf("ca-certificates", "curl", "git", "tzdata")

    /** [size]: with [BASE_PACKAGES], from scripts/measure_sizes.py of OpenManager-Plugins. */
    private class Base(val arch: String, val sha256: String, val size: OmProgramSize)

    private val BASES = mapOf(
        "arm64-v8a" to Base("aarch64", "ec3045bc27d4fdb0a6f4405f7f8a71058477832225c03f853f062e949d442964", OmProgramSize(14_089_801, 26_662_966)),
        "x86_64" to Base("x86_64", "b1382140c8e6c1b83d2aa7a1e2f1ea96d049110e9e75f79ea64af63ec0fa5a53", OmProgramSize(13_723_379, 25_880_854))
    )

    /** Not in filesDir: hundreds of MB that can be downloaded again do not belong in a backup. */
    fun dir(context: Context): File = File(context.noBackupFilesDir, "om-linux")

    fun rootfs(context: Context): File = File(dir(context), "rootfs")

    internal fun toolsDir(context: Context): File = File(dir(context), "tools")

    /** The Linux that a plugin brings, instead of Alpine: see [OmTool.SYSTEM]. */
    internal fun systemDir(context: Context, pluginId: String): File = File(dir(context), "systems/$pluginId")

    /**
     * What that Linux may use of the storage, read by native/om-box: [ACCESS_ALL] or only its folder.
     * It exists once the user has answered.
     */
    private fun accessFile(context: Context, pluginId: String): File = File(dir(context), "access/$pluginId")

    internal fun isAccessChosen(context: Context, pluginId: String): Boolean = accessFile(context, pluginId).isFile

    internal fun hasAllStorage(context: Context, pluginId: String): Boolean =
        runCatching { accessFile(context, pluginId).readText() }.getOrNull() == ACCESS_ALL

    internal fun writeAccess(context: Context, pluginId: String, isAll: Boolean) {
        val file = accessFile(context, pluginId)
        if (file.isFile && hasAllStorage(context, pluginId) == isAll) return
        file.parentFile!!.mkdirs()
        // If it cannot be written, not even the old answer stays.
        runCatching { file.writeText(if (isAll) ACCESS_ALL else "folder") }.onFailure { file.delete() }
    }

    internal fun deleteAccess(context: Context, pluginId: String) {
        accessFile(context, pluginId).delete()
    }

    /** The settings of the plugins, where the answer can be changed, win. */
    private fun syncAccess(context: Context) {
        for (manifest in OmPluginManager.installedPlugins().map { it.manifest }) {
            if (manifest.tool?.isSystem != true) continue
            val isAll = OmPluginManager.settingsFor(manifest.id)[OmToolUi.SETTING_ALL_STORAGE].equals("true", ignoreCase = true)
            if (isAll || isAccessChosen(context, manifest.id)) writeAccess(context, manifest.id, isAll)
        }
    }

    fun binDir(context: Context): File = File(dir(context), "bin")

    /** `arm64-v8a` or `x86_64` if this phone and this installation can run the tools, or null. */
    fun abi(context: Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return null
        val nativeDir = context.applicationInfo?.nativeLibraryDir ?: return null
        if (!File(nativeDir, "libom_proot.so").isFile) return null
        return Build.SUPPORTED_64_BIT_ABIS.firstOrNull { it in BASES }
    }

    internal fun baseSize(abi: String): OmProgramSize = BASES.getValue(abi).size

    fun isInstalled(context: Context): Boolean = File(rootfs(context), READY_NAME).isFile

    private fun launcher(context: Context): File = File(context.applicationInfo.nativeLibraryDir, "libom_box.so")

    /** Downloads (about 4 MB, checked against its SHA-256) and unpacks Alpine if it is not there yet. */
    suspend fun ensureInstalled(context: Context, onProgress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        if (isInstalled(context)) return@withContext
        val abi = abi(context) ?: throw OmFormatException("This phone is not 64-bit")
        val base = BASES.getValue(abi)
        val root = dir(context).apply { mkdirs() }
        val archive = File(root, "alpine.tar.gz")
        val staging = File(root, "rootfs.new")
        try {
            val branch = ALPINE_VERSION.substringBeforeLast('.')
            val path = "v$branch/releases/${base.arch}/alpine-minirootfs-$ALPINE_VERSION-${base.arch}.tar.gz"
            var error: IOException? = null
            for (mirror in MIRRORS) {
                error = try {
                    download("$mirror/$path", archive, "SHA-256", base.sha256, onProgress)
                    null
                } catch (e: IOException) {
                    e
                }
                if (error == null) break
            }
            error?.let { throw it }
            deleteTree(staging)
            staging.mkdirs()
            extract(context, archive, staging)
            if (!File(staging, "bin/busybox").isFile) throw IOException("Alpine could not be unpacked")
            deleteTree(rootfs(context))
            if (!staging.renameTo(rootfs(context))) throw IOException("Cannot create ${rootfs(context)}")
            writeSystemFiles(context, rootfs(context))
            refreshLinks(context)
            runScript(context, "apk add -q --no-progress ${BASE_PACKAGES.joinToString(" ")}")
            // Folders of the phone's storage belong to another user: git would refuse them.
            runScript(context, "git config --system safe.directory '*'")
            File(rootfs(context), READY_NAME).writeText(ALPINE_VERSION)
        } finally {
            archive.delete()
            deleteTree(staging)
        }
    }

    /** Downloads [image] for the plugin and unpacks it, if it is not there yet. */
    internal suspend fun ensureSystem(
        context: Context, pluginId: String, image: OmSystemImage, onProgress: (Int) -> Unit
    ) = withContext(Dispatchers.IO) {
        val target = systemDir(context, pluginId)
        if (File(target, SYSTEM_MARK).isFile) return@withContext
        val archive = File(dir(context).apply { mkdirs() }, "$pluginId.tar.gz")
        val staging = File(target.parentFile, "$pluginId.new")
        try {
            download(image.url, archive, "SHA-256", image.sha256, onProgress)
            onProgress(-1)
            deleteTree(staging)
            staging.mkdirs()
            extract(context, archive, staging, true)
            if (!File(staging, SYSTEM_MARK).isFile) throw IOException("${image.url} is not a Linux system")
            writeSystemFiles(context, staging)
            deleteTree(target)
            if (!staging.renameTo(target)) throw IOException("Cannot create $target")
        } finally {
            archive.delete()
            deleteTree(staging)
        }
    }

    /**
     * With om-box's own tar: it keeps permissions and links, and refuses paths outside [target].
     * Android refuses hard links to apps: with [symlinkHardLinks] they are not a copy each.
     */
    internal suspend fun extract(context: Context, archive: File, target: File, symlinkHardLinks: Boolean = false) {
        val options = if (symlinkHardLinks) listOf("--symlink-hard-links") else emptyList()
        runProcess(
            listOf(launcher(context).path, "tar", "-xzf", archive.path) + options + listOf("-C", target.path), emptyMap(), null
        ) {}
    }

    private fun writeSystemFiles(context: Context, root: File) {
        writeDns(context, listOf(root))
        File(root, "etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost\n")
        writeOpener(root)
    }

    /** Also in an Alpine of an older version of the app, which only opened addresses. */
    private fun writeOpener(root: File) {
        val open = File(root, "usr/local/bin/xdg-open")
        if (!root.isDirectory || runCatching { open.readText() }.getOrNull() == OPENER) return
        open.parentFile!!.mkdirs()
        open.writeText(OPENER)
        open.setExecutable(true, false)
    }

    private val OPENER = """
        #!/bin/sh
        # Asks OpenManager to open an address in the phone's browser, or a file or folder of its storage.
        for a in "${'$'}@"; do
            case "${'$'}a" in
                http://*|https://*) ;;
                -*) continue ;;
                *) a=${'$'}(readlink -f -- "${'$'}a") && [ -e "${'$'}a" ] || continue ;;
            esac
            printf '%s' "${'$'}a" > /run/om-open/.${'$'}${'$'} && mv /run/om-open/.${'$'}${'$'} /run/om-open/url.${'$'}${'$'}
            exit
        done
        exit 1
        """.trimIndent() + "\n"

    /** Alpine has no access to Android's resolver: the DNS servers of the current network. */
    private fun writeDns(
        context: Context,
        roots: List<File> = listOf(rootfs(context)).filter { it.isDirectory } +
            File(dir(context), "systems").listFiles().orEmpty().filter { File(it, SYSTEM_MARK).isFile }
    ) {
        if (roots.isEmpty()) return
        val servers = LinkedHashSet<String>()
        runCatching {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = manager.activeNetwork
            manager.getLinkProperties(network)?.dnsServers.orEmpty()
                // A link-local IPv6 address needs its interface, which resolv.conf cannot always say.
                .filter { it is Inet4Address || !it.isLinkLocalAddress }
                .take(2).mapNotNullTo(servers) { it.hostAddress?.substringBefore('%') }
        }
        servers.add("1.1.1.1")
        servers.add("8.8.8.8")
        // musl asks at most three, all at once, and glibc one after another.
        val text = servers.take(3).joinToString("") { "nameserver $it\n" }
        for (root in roots) {
            val file = File(root, "etc/resolv.conf")
            if (runCatching { file.readText() }.getOrNull() == text) continue
            // Some systems have a link there to a service that does not run here.
            if (!file.isFile) file.delete()
            runCatching { file.writeText(text) }
        }
    }

    /**
     * What a new terminal session needs: the folder with the tools' commands, or null when there are
     * none. Called for every session, so it only touches what changed.
     */
    fun prepareSession(context: Context): File? {
        if (toolsDir(context).list().isNullOrEmpty() || abi(context) == null) return null
        writeDns(context)
        writeOpener(rootfs(context))
        refreshLinks(context)
        OmLinuxLinks.start(context)
        return binDir(context)
    }

    /**
     * Every tool is a link with its name to libom_box.so. The library moves with every update of the
     * app, so the links are made again when they point elsewhere.
     */
    internal fun refreshLinks(context: Context) {
        syncAccess(context)
        val target = launcher(context).path
        val bin = binDir(context).apply { mkdirs() }
        val names = toolsDir(context).list().orEmpty().filterNot { it.startsWith(".") }.toMutableSet()
        names.addAll(listOf("xdg-open", "termux-open-url"))
        if (rootfs(context).isDirectory) names.add("om-linux")
        for (old in bin.list().orEmpty()) if (old !in names) File(bin, old).delete()
        for (name in names) {
            val link = File(bin, name)
            if (runCatching { Os.readlink(link.path) }.getOrNull() == target) continue
            link.delete()
            runCatching { Os.symlink(target, link.path) }
        }
    }

    /** The language of the phone, as Linux programs read it (`es_ES`). */
    internal fun language(): String = Locale.getDefault().run { language + if (country.isEmpty()) "" else "_$country" }

    /** Runs [script] in Alpine, or in the [system] of a plugin, and returns what it printed; throws with its last lines if it fails. */
    suspend fun runScript(
        context: Context,
        script: String,
        env: Map<String, String> = emptyMap(),
        system: String? = null,
        onLine: (String) -> Unit = {}
    ): String {
        writeDns(context)
        // The sh of Debian and Ubuntu has no pipefail.
        val command = if (system == null) listOf("sh", "-c", "set -eo pipefail\n$script")
        else listOf("--system", system, "sh", "-c", "set -e\n$script")
        return runProcess(
            listOf(launcher(context).path, "om-linux") + command,
            env + mapOf(
                "OM_LINUX_DIR" to dir(context).path, "CI" to "1", "NO_COLOR" to "1", "TERM" to "dumb",
                "LANGUAGE" to language()
            ),
            dir(context), onLine = onLine
        )
    }

    /** Runs an installed command of the terminal (`agy --version`). */
    suspend fun runTool(
        context: Context, command: String, env: Map<String, String> = emptyMap(), input: String = "", onLine: (String) -> Unit = {}
    ): String {
        // Without a terminal since the app was updated, they still point to the old version.
        prepareSession(context)
        return runProcess(
            listOf("/system/bin/sh", "-c", command),
            env + mapOf(
                "OM_LINUX_DIR" to dir(context).path, "NO_COLOR" to "1", "TERM" to "dumb", "LANGUAGE" to language(),
                "PATH" to "${binDir(context)}:${System.getenv("PATH") ?: "/system/bin"}"
            ),
            dir(context), input.toByteArray(), onLine
        )
    }

    /**
     * Runs a program that may only open connections (native/om-box, applets/netbox.rs) with [input]
     * as its standard input. It gets none of the app's variables.
     */
    suspend fun runLocked(
        context: Context, program: File, args: List<String>, input: ByteArray = ByteArray(0), onLine: (String) -> Unit = {}
    ): String {
        // Android 10+ does not start programs of the app's folder, but its linker loads them.
        val start = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) listOf("/system/bin/linker64", program.path) else listOf(program.path)
        return runProcess(listOf(launcher(context).path, "om-netbox") + start + args, emptyMap(), null, input, onLine)
    }

    private suspend fun runProcess(
        command: List<String>, env: Map<String, String>, cwd: File?, input: ByteArray = ByteArray(0), onLine: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val process = ProcessBuilder(command).redirectErrorStream(true).apply {
            environment().putAll(env)
            if (cwd != null) directory(cwd)
        }.start()
        // Reading its output can not be interrupted: when cancelled, ending the process ends it.
        val watcher = launch {
            try {
                awaitCancellation()
            } finally {
                end(process)
            }
        }
        try {
            launch {
                // Apart from reading, or both sides could wait for each other. It may end first.
                runCatching { process.outputStream.use { it.write(input) } }
            }
            val output = readOutput(process, onLine)
            val code = process.waitFor()
            ensureActive()
            if (code != 0) {
                val tail = output.trim().lines().takeLast(4).joinToString("\n").takeLast(500)
                throw IOException(tail.ifEmpty { "Exit code $code" })
            }
            output
        } catch (e: IOException) {
            ensureActive()
            throw e
        } finally {
            watcher.cancel()
        }
    }

    /**
     * proot ignores the signal that `destroy()` sends, and what it runs would go on by itself: with
     * this one it ends everything it started.
     */
    private fun end(process: Process) {
        val isRunning = runCatching { process.exitValue() }.isFailure
        if (isRunning) {
            pidOf(process.toString())?.let { pid -> runCatching { Os.kill(pid, OsConstants.SIGABRT) } }
        }
        process.destroy()
    }

    /** Android does not give it in another way: `Process[pid=1234, hasExited=false]`. */
    internal fun pidOf(process: String): Int? =
        Regex("\\b(?:pid|id)=(\\d+)").find(process)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 1 }

    private fun readOutput(process: Process, onLine: (String) -> Unit): String {
        val output = StringBuilder()
        val line = StringBuilder()
        fun flush() {
            val text = cleanLine(line.toString())
            line.setLength(0)
            if (text.isBlank()) return
            if (output.length > MAX_OUTPUT) output.delete(0, output.length - MAX_OUTPUT / 2)
            output.append(text).append('\n')
            onLine(text)
        }
        process.inputStream.reader(Charsets.UTF_8).use { reader ->
            val buffer = CharArray(4096)
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                for (i in 0 until count) {
                    // A progress bar rewrites its line with \r.
                    if (buffer[i] == '\n' || buffer[i] == '\r') flush() else line.append(buffer[i])
                }
                if (line.length > MAX_OUTPUT) flush()
            }
        }
        flush()
        return output.toString()
    }

    private const val MAX_OUTPUT = 256 * 1024
    private val ESCAPES = Regex("\u001B(?:\\[[0-9;?]*[ -/]*[@-~]|\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)|[@-Z\\\\-_])")

    internal fun cleanLine(line: String): String =
        ESCAPES.replace(line, "").filter { it == '\t' || !it.isISOControl() }.trim()

    /** Whole to [target], checked: a wrong or cut file never stays. */
    internal suspend fun download(
        url: String, target: File, algorithm: String, checksum: String, onProgress: (Int) -> Unit
    ) = withContext(Dispatchers.IO) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "OpenManager-Store")
        }
        val digest = MessageDigest.getInstance(algorithm)
        try {
            if (connection.responseCode !in 200..299) throw IOException("HTTP ${connection.responseCode}: $url")
            // HttpURLConnection follows redirects, but never from https to http.
            if (connection.url.protocol != "https") throw IOException("Address not allowed: ${connection.url}")
            val total = connection.contentLengthLong
            var done = 0L
            var shown = -1
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        done += count
                        val percent = if (total > 0) (done * 100 / total).toInt() else -1
                        if (percent != shown) {
                            shown = percent
                            onProgress(percent)
                        }
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(checksum, ignoreCase = true)) throw IOException("Wrong checksum: $url")
        } catch (e: Throwable) {
            target.delete()
            throw e
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Not `File.deleteRecursively()`: that one enters the links to folders, and a link to /sdcard made
     * inside Alpine would delete the user's files. `rm` only deletes the link.
     */
    internal fun deleteTree(file: File) {
        if (!exists(file)) return
        rm(file)
        if (!exists(file)) return
        // What is left is in folders that a program made read-only: Alpine's root does not mind.
        fun unlock(dir: File) {
            val stat = runCatching { Os.lstat(dir.path) }.getOrNull() ?: return
            if (!OsConstants.S_ISDIR(stat.st_mode)) return
            runCatching { Os.chmod(dir.path, 0x1C0) } // 0700
            dir.listFiles()?.forEach { unlock(it) }
        }
        unlock(file)
        rm(file)
    }

    private fun rm(file: File) {
        runCatching {
            val process = ProcessBuilder("/system/bin/rm", "-rf", file.path).redirectErrorStream(true).start()
            // Without anyone reading it, a long list of errors would block it forever.
            process.inputStream.use { while (it.read() >= 0) Unit }
            process.waitFor()
        }
    }

    /** Also for a link to nowhere. */
    internal fun exists(file: File): Boolean = runCatching { Os.lstat(file.path) }.isSuccess

    /**
     * Ends the programs that are running from [files], which would write them again while they are
     * deleted. By their memory: under proot, and with linker64, `exe` is another file.
     */
    internal fun stopProcesses(files: List<File>) {
        val own = android.os.Process.myPid()
        for (dir in File("/proc").listFiles().orEmpty()) {
            val pid = dir.name.toIntOrNull()?.takeIf { it != own } ?: continue
            // Only this app's processes can be read.
            val maps = runCatching { File(dir, "maps").readText() }.getOrNull() ?: continue
            if (usesAny(maps, files)) android.os.Process.killProcess(pid)
        }
    }

    /** [maps]: /proc/PID/maps. The kernel may call /data/user/0 /data/data, so from no_backup on. */
    internal fun usesAny(maps: String, files: List<File>): Boolean {
        val places = files.map { "/no_backup/" + it.path.substringAfter("/no_backup/") }
        return maps.lineSequence().any { line ->
            places.any { place ->
                val end = line.indexOf(place).takeIf { it >= 0 }?.plus(place.length)
                end != null && (end == line.length || line[end] == '/' || line[end] == ' ')
            }
        }
    }

    /** Bytes of [files] on disk, without entering links. */
    internal fun size(files: List<File>): Long {
        val seen = HashSet<Long>()
        fun visit(file: File): Long {
            val stat = runCatching { Os.lstat(file.path) }.getOrNull() ?: return 0L
            if (!seen.add(stat.st_ino)) return 0L
            val own = stat.st_blocks * 512
            return if (OsConstants.S_ISDIR(stat.st_mode)) {
                own + file.listFiles().orEmpty().sumOf { visit(it) }
            } else {
                own
            }
        }
        return files.sumOf { visit(it) }
    }

    /** The file of the phone that Alpine, or the Linux of [system], sees as [path]. */
    internal fun hostFile(context: Context, path: String, system: String? = null): File =
        File(if (system == null) rootfs(context) else systemDir(context, system), path.removePrefix("/"))
}
