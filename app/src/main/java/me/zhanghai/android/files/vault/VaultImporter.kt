/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import me.zhanghai.android.files.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Brings videos into the vault: looks at the video track first (MediaExtractor); H.264 and other
 * older codecs at a high bitrate or size are re-encoded to HEVC with the hardware encoder when
 * the device has one, kept only if that saves at least 15 %; then the file is encrypted to an
 * `.om4` in 64 KB chunks. The only plain copy ever written is that HEVC re-encode, in the app's
 * private cache, deleted as soon as it is encrypted (or dropped).
 */
@OptIn(UnstableApi::class)
class VaultImporter(private val context: Context) {
    sealed class Step {
        data class Compressing(val percent: Int) : Step()
        data class Encrypting(val percent: Int) : Step()
    }

    data class Result(
        val imported: Int,
        val failed: Int,
        val savedBytes: Long,
        val originalsNotDeleted: Int
    )

    val cancelled = AtomicBoolean(false)

    private data class Probe(
        val mime: String,
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val bitrate: Long
    )

    private fun probe(uri: Uri, size: Long): Probe? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/")) continue
                val durUs = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L
                val rate = if (f.containsKey(MediaFormat.KEY_BIT_RATE)) f.getInteger(MediaFormat.KEY_BIT_RATE).toLong() else 0L
                val bitrate = if (rate > 0) rate else if (durUs > 0) size * 8 * 1_000_000 / durUs else 0L
                return Probe(
                    mime,
                    durUs / 1000,
                    if (f.containsKey(MediaFormat.KEY_WIDTH)) f.getInteger(MediaFormat.KEY_WIDTH) else 0,
                    if (f.containsKey(MediaFormat.KEY_HEIGHT)) f.getInteger(MediaFormat.KEY_HEIGHT) else 0,
                    bitrate
                )
            }
            null
        } catch (t: Throwable) {
            null
        } finally {
            extractor.release()
        }
    }

    /** Re-encoding pays off: an older codec, heavy enough, and an HEVC encoder in hardware. */
    private fun shouldReencode(p: Probe, size: Long): Boolean {
        if (!VaultConfig.compressHevc(context)) return false
        if (p.mime !in REENCODE_FROM) return false
        if (p.bitrate < MIN_BITRATE && size < MIN_SIZE) return false
        // Without any HEVC encoder Transformer falls back to H.264: time and battery for nothing.
        return (forceSoftwareHevc && hasAnyHevcEncoder) || hasHardwareHevcEncoder
    }

    private fun thumbnail(uri: Uri, durationMs: Long): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val at = (durationMs / 3).coerceAtMost(1_000L) * 1000
            val frame = retriever.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            val scale = THUMB_WIDTH.toFloat() / frame.width.coerceAtLeast(1)
            val small = if (scale < 1f) {
                Bitmap.createScaledBitmap(frame, THUMB_WIDTH, (frame.height * scale).toInt().coerceAtLeast(1), true)
            } else {
                frame
            }
            val out = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, 82, out)
            if (small !== frame) small.recycle()
            frame.recycle()
            out.toByteArray()
        } catch (t: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** HEVC re-encode into [out]; false when it failed or was cancelled. */
    private fun reencode(uri: Uri, out: File, bitrate: Int, onProgress: (Int) -> Unit): Boolean {
        val thread = HandlerThread("om-vault-hevc").apply { start() }
        val handler = Handler(thread.looper)
        val done = CountDownLatch(1)
        val ok = AtomicBoolean(false)
        val percent = AtomicInteger(0)
        var transformer: Transformer? = null
        handler.post {
            try {
                val encoders = DefaultEncoderFactory.Builder(context)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                    .setEnableFallback(true)
                    .build()
                val t = Transformer.Builder(context)
                    .setLooper(thread.looper)
                    .setVideoMimeType(MimeTypes.VIDEO_H265)
                    .setEncoderFactory(encoders)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            ok.set(exportResult.videoMimeType == null ||
                                exportResult.videoMimeType == MimeTypes.VIDEO_H265)
                            if (BuildConfig.DEBUG) {
                                Log.i(
                                    TAG, "HEVC re-encode done mime=${exportResult.videoMimeType} " +
                                        "encoder=${exportResult.videoEncoderName} bytes=${out.length()} target=$bitrate"
                                )
                            }
                            done.countDown()
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException
                        ) {
                            Log.w(TAG, "HEVC re-encode failed: ${exportException.errorCodeName}")
                            done.countDown()
                        }
                    })
                    .build()
                transformer = t
                t.start(MediaItem.fromUri(uri), out.path)
            } catch (e: Throwable) {
                Log.w(TAG, "HEVC re-encode could not start", e)
                done.countDown()
            }
        }
        val holder = ProgressHolder()
        while (!done.await(400, TimeUnit.MILLISECONDS)) {
            if (cancelled.get()) {
                handler.post { runCatching { transformer?.cancel() } }
                break
            }
            handler.post {
                val t = transformer ?: return@post
                if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    percent.set(holder.progress)
                }
            }
            onProgress(percent.get())
        }
        thread.quitSafely()
        return ok.get() && !cancelled.get() && out.length() > 0
    }

    private fun queryNameAndSize(uri: Uri): Pair<String, Long> {
        var name: String? = null
        var size = -1L
        if (uri.scheme == ContentResolver.SCHEME_FILE) {
            val f = File(uri.path!!)
            return f.name to f.length()
        }
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        name = c.getString(0)
                        if (!c.isNull(1)) size = c.getLong(1)
                    }
                }
        }
        return (name ?: uri.lastPathSegment ?: "video.mp4") to size
    }

    private fun deleteOriginal(uri: Uri): Boolean = try {
        when {
            uri.scheme == ContentResolver.SCHEME_FILE -> File(uri.path!!).delete()
            DocumentsContract.isDocumentUri(context, uri) ->
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            else -> context.contentResolver.delete(uri, null, null) > 0
        }
    } catch (t: Throwable) {
        false
    }

    private fun newName(dir: File): File {
        val random = SecureRandom()
        while (true) {
            val bytes = ByteArray(10).also { random.nextBytes(it) }
            val f = File(dir, bytes.joinToString("") { "%02x".format(it) } + ".om4")
            if (!f.exists()) return f
        }
    }

    /** Imports [uris] in turn (on a worker thread); [onStep] reports (index, step). */
    fun importAll(uris: List<Uri>, deleteOriginals: Boolean, onStep: (Int, Step) -> Unit): Result {
        val dir = VaultConfig.dir(context)
        val tmpDir = File(context.cacheDir, "vault_tmp").apply { mkdirs() }
        tmpDir.listFiles()?.forEach { it.delete() }
        var imported = 0
        var failed = 0
        var saved = 0L
        var notDeleted = 0
        for ((index, uri) in uris.withIndex()) {
            if (cancelled.get()) break
            val (name, querySize) = queryNameAndSize(uri)
            var tmp: File? = null
            try {
                val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                    ?: throw VaultException(OmVaultNative.Code.IO)
                pfd.use {
                    val size = if (querySize >= 0) querySize else pfd.statSize
                    val probe = probe(uri, size)
                    val thumb = thumbnail(uri, probe?.durationMs ?: 0)
                    var source = "/proc/self/fd/${pfd.fd}"
                    var storedSize = size
                    var codec = codecName(probe?.mime)
                    var reencoded = false
                    if (probe != null && shouldReencode(probe, size)) {
                        val out = File(tmpDir, "${System.nanoTime()}.mp4")
                        tmp = out
                        val target = (probe.bitrate / 2).coerceIn(MIN_TARGET_BITRATE, Int.MAX_VALUE.toLong()).toInt()
                        onStep(index, Step.Compressing(0))
                        val ok = reencode(uri, out, target) { onStep(index, Step.Compressing(it)) }
                        if (cancelled.get()) throw VaultException(OmVaultNative.Code.CANCELLED)
                        if (ok && out.length() <= size * (100 - MIN_SAVING_PERCENT) / 100) {
                            source = out.path
                            storedSize = out.length()
                            codec = "hevc"
                            reencoded = true
                        } else {
                            out.delete()
                            tmp = null
                        }
                    }
                    val meta = VaultMeta(
                        name = name,
                        mime = if (reencoded) "video/mp4" else (context.contentResolver.getType(uri) ?: "video/mp4"),
                        size = storedSize,
                        originalSize = size,
                        durationMs = probe?.durationMs ?: 0,
                        width = probe?.width ?: 0,
                        height = probe?.height ?: 0,
                        codec = codec,
                        reencoded = reencoded,
                        addedMs = System.currentTimeMillis()
                    )
                    onStep(index, Step.Encrypting(0))
                    val code = VaultSession.encrypt(source, newName(dir), meta.toJson(), thumb) { done, total ->
                        onStep(index, Step.Encrypting(if (total > 0) (done * 100 / total).toInt() else 100))
                        !cancelled.get()
                    }
                    if (code != OmVaultNative.Code.OK) throw VaultException(code)
                    if (BuildConfig.DEBUG) {
                        Log.i(TAG, "imported codec=$codec reencoded=$reencoded in=$size stored=$storedSize")
                    }
                    imported++
                    if (reencoded) saved += size - storedSize
                }
                if (deleteOriginals && !deleteOriginal(uri)) notDeleted++
            } catch (t: Throwable) {
                if (t is VaultException && t.code == OmVaultNative.Code.CANCELLED) break
                Log.w(TAG, "import failed: ${t.javaClass.simpleName} ${t.message}")
                failed++
            } finally {
                tmp?.delete()
            }
        }
        tmpDir.listFiles()?.forEach { it.delete() }
        return Result(imported, failed, saved, notDeleted)
    }

    companion object {
        private const val TAG = "OMVault"
        private const val THUMB_WIDTH = 320
        private const val MIN_BITRATE = 3_000_000L
        private const val MIN_SIZE = 30L * 1024 * 1024
        private const val MIN_TARGET_BITRATE = 800_000L
        private const val MIN_SAVING_PERCENT = 15

        private val REENCODE_FROM = setOf(
            MimeTypes.VIDEO_H264, MimeTypes.VIDEO_MP4V, MimeTypes.VIDEO_H263, MimeTypes.VIDEO_VP8,
            MimeTypes.VIDEO_MPEG2
        )

        /** Debug builds may re-encode with a software HEVC encoder (the CI emulator has no other). */
        @Volatile
        var forceSoftwareHevc = false

        fun codecName(mime: String?): String = when (mime) {
            MimeTypes.VIDEO_H265 -> "hevc"
            MimeTypes.VIDEO_H264 -> "h264"
            MimeTypes.VIDEO_AV1 -> "av1"
            MimeTypes.VIDEO_VP9 -> "vp9"
            MimeTypes.VIDEO_VP8 -> "vp8"
            null -> ""
            else -> mime.orEmpty().removePrefix("video/")
        }

        val hasHardwareHevcEncoder: Boolean by lazy {
            runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                    info.isEncoder &&
                        info.supportedTypes.any { it.equals(MimeTypes.VIDEO_H265, ignoreCase = true) } &&
                        isHardware(info)
                }
            }.getOrDefault(false)
        }

        val hasAnyHevcEncoder: Boolean by lazy {
            runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                    info.isEncoder && info.supportedTypes.any { it.equals(MimeTypes.VIDEO_H265, ignoreCase = true) }
                }
            }.getOrDefault(false)
        }

        private fun isHardware(info: MediaCodecInfo): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return info.isHardwareAccelerated
            val name = info.name.lowercase()
            return !name.startsWith("omx.google.") && !name.startsWith("c2.android.") &&
                !name.contains(".sw.")
        }
    }
}
