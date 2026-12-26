/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.voices

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.zhanghai.android.files.R
import me.zhanghai.android.files.extensions.OmFormatException
import me.zhanghai.android.files.extensions.OmJson
import me.zhanghai.android.files.extensions.OmPackageSecurity
import me.zhanghai.android.files.extensions.requireString
import me.zhanghai.android.files.linux.OmLinux
import me.zhanghai.android.files.linux.OmToolInstallService
import me.zhanghai.android.files.provider.archive.archiver.ReadArchive
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale

/** A voice that can be downloaded: `es_ES-davefx-medium` is a language, a name and a quality. */
data class OmVoice(val id: String, val file: String, val size: Long, val sha256: String) {
    val locale: Locale get() = localeOf(id)

    val label: String get() = labelOf(id)

    companion object {
        private val ID = Regex("[a-z]{2,3}_[A-Z]{2}-[A-Za-z0-9_]{1,60}-[a-z_]{1,10}")

        /** Also the name of its folder. */
        fun isValidId(id: String): Boolean = ID.matches(id)

        fun localeOf(id: String): Locale = id.substringBefore('-').split('_').let { Locale(it[0], it[1]) }

        /** `Davefx · medium`. */
        fun labelOf(id: String): String = id.split('-').let { (_, name, quality) ->
            name.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) } + " · " + quality.replace('_', ' ')
        }
    }
}

/**
 * The voices of the Offline Voices plugin. Its program is the library of sherpa-onnx, the
 * dictionaries that all the voices share and the list of the ones that can be downloaded.
 * [OmVoiceService] gives them to the whole phone, from a process of its own: it only uses the parts
 * of this that work with files.
 */
object OmVoices {
    const val PLUGIN_ID = "org.openmanager.voices"
    private const val SPOKEN_FILE = "default"
    private const val MODEL = "model.onnx"
    private const val TOKENS = "tokens.txt"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = HashMap<String, Job>()

    /** By voice: percent, or the error it ended with. A finished one is not here any more. */
    data class Download(val percent: Int, val error: String? = null)

    private val _downloads = MutableStateFlow<Map<String, Download>>(emptyMap())
    val downloads: StateFlow<Map<String, Download>> = _downloads

    private fun engineDir(context: Context) = File(OmLinux.dir(context), "android/$PLUGIN_ID")

    /** Apart from the engine, which is replaced whole when it is updated. */
    private fun dir(context: Context) = File(context.noBackupFilesDir, "om-voices")

    fun catalog(context: Context): List<OmVoice> = try {
        parseCatalog(File(engineDir(context), "voices.json").readText())
    } catch (e: Exception) {
        e.printStackTrace()
        emptyList()
    }

    internal fun parseCatalog(text: String): List<OmVoice> {
        val json = OmJson.parseObject(text)
        val base = json.requireString("base")
        if (!OmPackageSecurity.isSafeHttpsUrl(base)) throw OmFormatException("Address not allowed: $base")
        val voices = json.getJSONArray("voices")
        return (0 until voices.length()).map { voices.getJSONObject(it) }
            .map { voice: JSONObject ->
                OmVoice(
                    voice.requireString("id"), "$base/${voice.requireString("file")}", voice.getLong("size"),
                    voice.requireString("sha256")
                )
            }
            .filter { OmVoice.isValidId(it.id) && OmPackageSecurity.isSafeHttpsUrl(it.file) }
    }

    fun installed(context: Context): List<String> = dir(context).list().orEmpty()
        .filter { OmVoice.isValidId(it) && File(dir(context), "$it/$MODEL").isFile }.sorted()

    /** The voice chosen for its language, or the only one there is. */
    fun preferred(context: Context, voices: List<String>): String? {
        val chosen = runCatching { File(dir(context), SPOKEN_FILE).readLines() }.getOrDefault(emptyList())
        return chosen.firstOrNull { it in voices } ?: voices.firstOrNull()
    }

    /** From now on [voice] speaks its language. */
    fun prefer(context: Context, voice: String) {
        val file = File(dir(context), SPOKEN_FILE)
        val others = runCatching { file.readLines() }.getOrDefault(emptyList()).filter { it != voice }
        file.writeText((listOf(voice) + others.take(50)).joinToString("\n"))
    }

    fun download(context: Context, voice: OmVoice) {
        val app = context.applicationContext
        synchronized(jobs) {
            if (jobs[voice.id]?.isActive == true) return
            _downloads.update { it + (voice.id to Download(-1)) }
            jobs[voice.id] = scope.launch {
                val key = OmToolInstallService.VOICE + voice.id
                OmToolInstallService.start(app, key, voice.label)
                try {
                    install(app, voice) { percent ->
                        _downloads.update { it + (voice.id to Download(percent)) }
                        OmToolInstallService.progress(app, key, voice.label, "", percent)
                    }
                    prefer(app, voice.id)
                    _downloads.update { it - voice.id }
                    if (!OmVoicesActivity.isShown) {
                        OmToolInstallService.ended(app, key, voice.label, app.getString(R.string.om_tool_ready_format, voice.label, "").replace("  ", " "))
                    }
                } catch (e: CancellationException) {
                    _downloads.update { it - voice.id }
                    throw e
                } catch (e: Exception) {
                    val error = e.message ?: e.toString()
                    _downloads.update { it + (voice.id to Download(-1, error)) }
                    if (!OmVoicesActivity.isShown) {
                        OmToolInstallService.ended(app, key, "${voice.label}: ${app.getString(R.string.om_tool_failed)}", error)
                    }
                } finally {
                    OmToolInstallService.stop(app, key)
                }
            }
        }
    }

    fun cancel(id: String) {
        synchronized(jobs) { jobs[id] }?.cancel()
    }

    private suspend fun install(context: Context, voice: OmVoice, onProgress: (Int) -> Unit) {
        val root = dir(context).apply { mkdirs() }
        val archive = File(root, "${voice.id}.download")
        val staging = File(root, "${voice.id}.new")
        try {
            OmLinux.download(voice.file, archive, "SHA-256", voice.sha256, onProgress)
            onProgress(-1)
            OmLinux.deleteTree(staging)
            staging.mkdirs()
            unpack(archive, staging)
            val target = File(root, voice.id)
            OmLinux.deleteTree(target)
            if (!staging.renameTo(target)) throw IOException("Cannot create $target")
        } finally {
            archive.delete()
            OmLinux.deleteTree(staging)
        }
    }

    /** Only the voice itself: each brings a copy of the dictionaries, larger than it is. */
    private fun unpack(archive: File, target: File) {
        archive.inputStream().buffered().use { input ->
            ReadArchive(input, emptyList()).use { reader ->
                while (true) {
                    val entry = reader.readEntry(Charsets.UTF_8) ?: break
                    val name = entry.name.substringAfterLast('/')
                    val file = when {
                        entry.isDirectory || entry.isSymbolicLink || "espeak-ng-data" in entry.name -> null
                        name == TOKENS -> File(target, TOKENS)
                        name.endsWith(".onnx") -> File(target, MODEL)
                        // Who recorded it and under which license.
                        name == "MODEL_CARD" -> File(target, name)
                        else -> null
                    } ?: continue
                    file.outputStream().use { reader.newDataInputStream().copyTo(it) }
                }
            }
        }
        if (!File(target, MODEL).isFile || !File(target, TOKENS).isFile) throw IOException("Not a voice: ${archive.name}")
    }

    fun remove(context: Context, id: String) {
        if (OmVoice.isValidId(id)) OmLinux.deleteTree(File(dir(context), id))
    }

    /** The voices go with the plugin. */
    fun clear(context: Context) {
        synchronized(jobs) { jobs.values.toList() }.forEach { it.cancel() }
        _downloads.value = emptyMap()
        OmLinux.deleteTree(dir(context))
    }

    /** Offers the voices to the phone, or stops: without the plugin the app is not a speech engine. */
    fun setOffered(context: Context, isOffered: Boolean) {
        val state = if (isOffered) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        for (component in listOf(OmVoiceService::class.java, OmVoiceDataActivity::class.java)) {
            runCatching {
                context.packageManager.setComponentEnabledSetting(
                    ComponentName(context, component), state, PackageManager.DONT_KILL_APP
                )
            }.onFailure { it.printStackTrace() }
        }
    }

    // region Speaking, in the process of the service

    private var isLibraryLoaded = false

    @SuppressLint("UnsafeDynamicallyLoadedCode")
    @Synchronized
    internal fun load(context: Context, id: String): OfflineTts {
        val engine = engineDir(context)
        if (!isLibraryLoaded) {
            // In this order: the second needs the first, and Android does not look for it here.
            System.load(File(engine, "libonnxruntime.so").path)
            System.load(File(engine, "libsherpa-onnx-jni.so").path)
            isLibraryLoaded = true
        }
        val voice = File(dir(context), id)
        // The library ends the process when a file is missing.
        for (file in listOf(File(voice, MODEL), File(voice, TOKENS), File(engine, "espeak-ng-data/phontab"))) {
            if (!file.isFile) throw IOException("Missing $file")
        }
        return OfflineTts(
            OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = File(voice, MODEL).path, tokens = File(voice, TOKENS).path,
                        dataDir = File(engine, "espeak-ng-data").path
                    ),
                    numThreads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
                )
            )
        )
    }

    // endregion
}
