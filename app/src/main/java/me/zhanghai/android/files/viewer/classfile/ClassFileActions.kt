/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.classfile

import android.content.Intent
import android.os.Environment
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.io.IOException
import java8.nio.file.Path
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.archive.archiveFile
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.linux.SdCardAccess
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.ui.isUiAlive
import me.zhanghai.android.files.ui.runWithProgressDialog
import me.zhanghai.android.files.ui.showSafeDialog
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.viewer.dex.DexEngine
import me.zhanghai.android.files.viewer.hex.HexEditorActivity
import me.zhanghai.android.files.viewer.text.TextEditorActivity

/** What tapping a `.class` or a `.jar` offers, and the conversions between JAR and DEX. */
object ClassFileActions {

    fun showForClass(activity: FragmentActivity, path: Path) {
        val options = arrayOf(
            activity.getString(R.string.om_class_view_java),
            activity.getString(R.string.om_class_edit_bytecode),
            activity.getString(R.string.open_as_hex_editor),
            activity.getString(R.string.open_as_text_editor)
        )
        activity.showSafeDialog {
            setTitle(path.fileName.toString())
            setItems(options) { _, which ->
                when (which) {
                    0 -> JavaToolsPlugin.require(activity) {
                        openInEditor(activity) { ClassFileEditing.prepareJava(activity, path) }
                    }
                    1 -> openInEditor(activity) { ClassFileEditing.prepareBytecode(activity, path) }
                    2 -> HexEditorActivity.start(activity, path)
                    else -> activity.startActivity(
                        Intent(activity, TextEditorActivity::class.java).apply { extraPath = path }
                    )
                }
            }
        }
    }

    /** As MT Manager: look inside, or convert it. */
    fun showForJar(activity: FragmentActivity, path: Path, browse: () -> Unit) {
        val options = arrayOf(
            activity.getString(R.string.om_jar_browse),
            activity.getString(R.string.om_jar_to_dex)
        )
        activity.showSafeDialog {
            setTitle(path.fileName.toString())
            setItems(options) { _, which -> if (which == 0) browse() else jarToDex(activity, path) }
        }
    }

    private fun openInEditor(activity: FragmentActivity, prepare: () -> File) {
        activity.runWithProgressDialog(
            title = activity.getString(R.string.loading), initialMessage = "", cancelButton = true
        ) {
            val file = withContext(Dispatchers.IO) { runCatching(prepare) }
            coroutineContext.ensureActive()
            file.onSuccess { activity.startActivity(ClassFileEditing.editorIntent(activity, it)) }
                .onFailure { showError(activity, it) }
        }
    }

    fun jarToDex(activity: FragmentActivity, path: Path) {
        if (!JarToDex.isSupported) {
            Toast.makeText(activity, R.string.om_jar_to_dex_needs_android_8, Toast.LENGTH_LONG).show()
            return
        }
        JavaToolsPlugin.require(activity) {
            convert(activity, path, R.string.om_jar_to_dex) { source, name, folder, work, _ ->
                val made = JarToDex.convert(source, File(work, "dex").apply { mkdirs() })
                // More than 65,536 methods do not fit in one DEX.
                made.zip(freeNames(folder, name, made.size)) to 0
            }
        }
    }

    fun dexToJar(activity: FragmentActivity, path: Path) {
        JavaToolsPlugin.require(activity) {
            convert(activity, path, R.string.om_dex_to_jar) { source, name, folder, work, progress ->
                val jar = File(work, "classes.jar")
                val failed = jar.outputStream().buffered().use { DexToJar.convert(listOf(source), it, progress) }
                listOf(jar to freeName(folder, name, "jar")) to failed
            }
        }
    }

    /**
     * Runs [work] on a local copy of [path], with a progress dialog that can cancel it, and says
     * where the result is. It returns the files made, each with the place it goes to, and how many
     * parts could not be translated. Nothing is left in that place when it is cancelled or fails.
     */
    private fun convert(
        activity: FragmentActivity,
        path: Path,
        title: Int,
        work: (File, String, File, File, (Int, Int, String) -> Unit) -> Pair<List<Pair<File, File>>, Int>
    ) {
        activity.runWithProgressDialog(
            title = activity.getString(title),
            initialMessage = path.fileName.toString(),
            cancelButton = true
        ) { updateMessage ->
            val context = coroutineContext
            val result = withContext(Dispatchers.IO) {
                val folder = File(activity.cacheDir, "convert_${System.nanoTime()}").apply { mkdirs() }
                try {
                    runCatching {
                        val source = DexEngine.prepareLocalDexFile(activity, path)
                        val name = path.fileName.toString().substringBeforeLast('.')
                        var last = 0L
                        val (made, failed) = work(source, name, outputFolder(path), folder) { done, total, className ->
                            context.ensureActive()
                            val now = System.currentTimeMillis()
                            if (now - last > 200) {
                                last = now
                                updateMessage("${done + 1}/$total\n${className.replace('/', '.')}")
                            }
                        }
                        context.ensureActive()
                        try {
                            for ((file, target) in made) {
                                SdCardAccess.writing(target) { file.copyTo(it, overwrite = true) }
                            }
                        } catch (e: IOException) {
                            made.forEach { (_, target) -> runCatching { SdCardAccess.writing(target) { it.delete() } } }
                            throw e
                        }
                        made.map { it.second } to failed
                    }
                } finally {
                    folder.deleteRecursively()
                }
            }
            context.ensureActive()
            result.onFailure { showError(activity, it) }.onSuccess { (files, failed) ->
                if (me.zhanghai.android.files.BuildConfig.DEBUG) {
                    android.util.Log.i("OMClass", "Converted to ${files.joinToString { it.name }}, failed $failed")
                }
                activity.showSafeDialog {
                    setTitle(title)
                    var message = activity.getString(R.string.om_convert_done_format, files.joinToString("\n") { it.path })
                    if (failed > 0) {
                        message += "\n\n" + activity.resources.getQuantityString(
                            R.plurals.om_convert_failed_methods_format, failed, failed
                        )
                    }
                    setMessage(message)
                    setPositiveButton(android.R.string.ok, null)
                }
            }
        }
    }

    private fun showError(activity: FragmentActivity, error: Throwable) {
        if (error is CancellationException) throw error
        me.zhanghai.android.files.app.CrashHandler.logHandledException(error, "ClassFile")
        activity.showSafeDialog {
            setTitle(R.string.error)
            setMessage(error.message ?: error.javaClass.simpleName)
            setPositiveButton(android.R.string.ok, null)
        }
    }

    /** Beside the file; for one inside an archive, beside the archive. */
    fun outputFolder(path: Path): File {
        var file = path
        while (file.isArchivePath) file = file.archiveFile
        return file.takeIf { it.isLinuxPath }?.toFile()?.parentFile
            ?: Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
    }

    /** `name.jar`, or `name (2).jar`… when it is taken: no file is replaced. */
    internal fun freeName(folder: File, name: String, extension: String): File =
        generateSequence(1) { it + 1 }
            .map { File(folder, (if (it == 1) name else "$name ($it)") + ".$extension") }
            .first { !it.exists() }

    /** One DEX: `name.dex`. Several: `name-classes.dex`, `name-classes2.dex`… */
    internal fun freeNames(folder: File, name: String, count: Int): List<File> {
        if (count == 1) return listOf(freeName(folder, name, "dex"))
        return generateSequence(1) { it + 1 }.map { attempt ->
            val base = if (attempt == 1) name else "$name ($attempt)"
            (1..count).map { File(folder, "$base-classes${if (it == 1) "" else it.toString()}.dex") }
        }.first { files -> files.none { it.exists() } }
    }
}
