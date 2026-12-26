/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.extensions

import android.content.Context
import android.os.Build
import android.util.Log
import dalvik.system.DexClassLoader
import me.zhanghai.android.files.BuildConfig
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

/**
 * Code a plugin brings for the app itself to run. It can do all the app can, so it is not enough
 * that a repository publishes it: only the code whose SHA-256 is written here is installed, and
 * nobody who gets into a repository can change what the app runs.
 */
object OmPluginCode {
    const val FILE_NAME = "code.jar"
    const val JAVA_TOOLS = "java_tools"
    const val KEY_ATTESTATION = "key_attestation"

    /** The SHA-256 of the [FILE_NAME] that this version of the app was tested with. */
    internal var trusted: Map<String, String> = mapOf(
        JAVA_TOOLS to "b02933769b0dce8c18e50ae5db94a0555aa02082fed627a69684342e0b6213b7",
        KEY_ATTESTATION to "e340cef1016c1b4250882dc677e773004a8cdaf7f6f0f97c7fe4eede5b0c5944"
    )

    /** The class in it that the app starts from: a [PluginScreen] for the ones of [SCREENS]. */
    private val IMPLEMENTATIONS = mapOf(
        JAVA_TOOLS to "me.zhanghai.android.files.javatools.JavaToolsImpl",
        KEY_ATTESTATION to "me.zhanghai.android.files.keyattestation.KeyAttestationScreen"
    )
    private val SCREENS = setOf(KEY_ATTESTATION)

    /** The plugin is a screen of its own: see [OmPluginScreenActivity]. */
    fun hasScreen(name: String): Boolean = name in SCREENS

    private const val DIR = "code"
    private const val DONE = "sha256"
    private val DEX = Regex("classes\\d*\\.dex")

    fun verify(name: String, content: ByteArray?) {
        val sha256 = trusted[name] ?: throw OmSecurityException("Unknown code \"$name\"")
        if (content == null) throw OmFormatException("$FILE_NAME is missing")
        if (!OmPackageSecurity.matchesSha256(content, sha256)) {
            throw OmSecurityException("The code of \"$name\" is not the one this version of OpenManager works with")
        }
    }

    /**
     * Leaves the DEX files of the verified [FILE_NAME] ready in the plugin's [folder]: read from
     * inside a compressed file, Android would hold them whole in memory.
     */
    fun unpack(folder: File, name: String) {
        val jar = File(folder, FILE_NAME)
        val dir = File(folder, DIR)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create $dir")
        ZipInputStream(jar.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!DEX.matches(entry.name)) continue
                val dex = File(dir, entry.name)
                dex.outputStream().use { zip.copyTo(it) }
                // Android 14 does not load code that can be written.
                dex.setReadOnly()
            }
        }
        if (dexFiles(folder).isEmpty()) throw OmFormatException("$FILE_NAME has no code")
        jar.delete()
        File(dir, DONE).writeText(trusted.getValue(name))
    }

    /** Whether the code in [folder] is the one this version of the app works with. */
    fun isReady(folder: File, name: String): Boolean =
        runCatching { File(File(folder, DIR), DONE).readText() == trusted[name] }.getOrDefault(false)

    /** All of it is built for Android 7 and later. */
    val isSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N

    /** Starts the code in [folder], which must be [isReady]: call it off the main thread. */
    @Throws(IOException::class)
    fun load(context: Context, folder: File, name: String): Any {
        val start = System.nanoTime()
        val path = dexFiles(folder).joinToString(File.pathSeparator) { it.path }
        val optimized = File(context.codeCacheDir, name).apply { mkdirs() }
        val loaded = try {
            DexClassLoader(path, optimized.path, null, OmPluginCode::class.java.classLoader)
                .loadClass(IMPLEMENTATIONS.getValue(name)).getConstructor().newInstance()
        } catch (e: ReflectiveOperationException) {
            throw IOException("$name: $e", e)
        } catch (e: LinkageError) {
            throw IOException("$name: $e", e)
        }
        if (BuildConfig.DEBUG) Log.i("OMClass", "$name loaded in ${(System.nanoTime() - start) / 1_000_000} ms")
        return loaded
    }

    fun dexFiles(folder: File): List<File> = generateSequence(1) { it + 1 }
        .map { File(File(folder, DIR), if (it == 1) "classes.dex" else "classes$it.dex") }
        .takeWhile { it.isFile }
        .toList()
}
