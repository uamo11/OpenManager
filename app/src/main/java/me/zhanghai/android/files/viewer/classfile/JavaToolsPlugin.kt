/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.classfile

import android.app.Activity
import android.content.Context
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import dalvik.system.DexClassLoader
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.extensions.OmExtensionStorage
import me.zhanghai.android.files.extensions.OmPluginCode
import me.zhanghai.android.files.extensions.OmPluginManager
import me.zhanghai.android.files.extensions.OmStoreClient
import me.zhanghai.android.files.ui.runWithProgressDialog
import me.zhanghai.android.files.ui.showSafeDialog

/**
 * The [JavaTools]: 4 MB that only those who convert JAR and DEX files or read Java need, so they
 * are a plugin (tools/java-tools) that is downloaded the first time.
 */
object JavaToolsPlugin {
    const val ID = "org.openmanager.java-tools"
    /** This version of it, not the newest: [OmPluginCode] has its checksum. */
    private const val DOWNLOAD_URL =
        "https://raw.githubusercontent.com/uamo11/OpenManager-Plugins/main/dist/java-tools-1.0.0.omplugin"
    private const val DOWNLOAD_SIZE = "4 MB"
    private const val IMPLEMENTATION = "me.zhanghai.android.files.javatools.JavaToolsImpl"

    /** dex2jar uses what Java got in Android 7. */
    private val isSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N

    @Volatile
    private var loaded: JavaTools? = null

    private fun folder(context: Context): File = OmExtensionStorage.pluginDir(context.filesDir, ID)

    private fun isInstalled(context: Context): Boolean = OmPluginCode.isReady(folder(context), OmPluginCode.JAVA_TOOLS)

    fun isReady(context: Context): Boolean = isSupported && isInstalled(context) &&
        OmPluginManager.installedPlugins().any { it.manifest.id == ID && it.enabled }

    /** Loads them the first time: call off the main thread, after [require]. */
    @Throws(IOException::class)
    fun tools(): JavaTools {
        loaded?.let { return it }
        return synchronized(this) {
            loaded ?: load(application).also { loaded = it }
        }
    }

    private fun load(context: Context): JavaTools {
        if (!isReady(context)) throw IOException(context.getString(R.string.om_java_tools_missing))
        val start = System.nanoTime()
        val path = OmPluginCode.dexFiles(folder(context)).joinToString(File.pathSeparator) { it.path }
        val optimized = File(context.codeCacheDir, "java_tools").apply { mkdirs() }
        val tools = try {
            DexClassLoader(path, optimized.path, null, JavaTools::class.java.classLoader)
                .loadClass(IMPLEMENTATION).getConstructor().newInstance() as JavaTools
        } catch (e: ReflectiveOperationException) {
            throw IOException("${context.getString(R.string.om_java_tools_name)}: $e", e)
        } catch (e: LinkageError) {
            throw IOException("${context.getString(R.string.om_java_tools_name)}: $e", e)
        }
        if (BuildConfig.DEBUG) {
            Log.i("OMClass", "Java tools loaded in ${(System.nanoTime() - start) / 1_000_000} ms")
        }
        return tools
    }

    /** Runs [onReady] now if the plugin is there, or once the user has let it be downloaded. */
    fun require(activity: Activity, onReady: () -> Unit) {
        if (isReady(activity)) {
            onReady()
            return
        }
        if (!isSupported) {
            Toast.makeText(activity, R.string.om_java_tools_needs_android_7, Toast.LENGTH_LONG).show()
            return
        }
        val host = activity as? FragmentActivity ?: return
        val isOff = isInstalled(host) && OmPluginManager.installedPlugins().any { it.manifest.id == ID }
        host.showSafeDialog {
            setTitle(R.string.om_java_tools_name)
            if (isOff) {
                setMessage(R.string.om_java_tools_off)
                setPositiveButton(R.string.om_java_tools_turn_on) { _, _ ->
                    OmPluginManager.setEnabled(host, ID, true)
                    onReady()
                }
            } else {
                setMessage(host.getString(R.string.om_java_tools_needed_format, DOWNLOAD_SIZE))
                setPositiveButton(R.string.install) { _, _ -> install(host, onReady) }
            }
            setNegativeButton(android.R.string.cancel, null)
        }
    }

    private fun install(activity: FragmentActivity, onReady: () -> Unit) {
        activity.runWithProgressDialog(
            title = activity.getString(R.string.om_java_tools_name),
            initialMessage = activity.getString(R.string.loading),
            cancelButton = true
        ) { updateMessage ->
            val context = coroutineContext
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    var last = -1
                    OmStoreClient.downloadAndInstallPlugin(activity.applicationContext, DOWNLOAD_URL) { percent ->
                        context.ensureActive()
                        if (percent != last) {
                            last = percent
                            updateMessage("$percent %")
                        }
                    }
                }
            }
            context.ensureActive()
            result.onSuccess {
                // An older one that was turned off stays so when it is updated.
                if (!isReady(activity)) OmPluginManager.setEnabled(activity, ID, true)
                onReady()
            }.onFailure { error ->
                if (error is CancellationException) throw error
                activity.showSafeDialog {
                    setTitle(R.string.error)
                    setMessage(activity.getString(R.string.om_ext_install_failed_format, error.message ?: error.toString()))
                    setPositiveButton(android.R.string.ok, null)
                }
            }
        }
    }

    /** The JVM tests have the implementation at hand. */
    internal fun useForTests(tools: JavaTools?) {
        loaded = tools
    }
}
