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
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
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
        /** Re-encoding a heavy video to "HD++ smooth" (1440p/1080p the phone decodes in hardware). */
        data class Smoothing(val percent: Int) : Step()
        data class Encrypting(val percent: Int) : Step()
    }

    data class Result(
        val imported: Int,
        val failed: Int,
        val savedBytes: Long,
        val originalsNotDeleted: Int
    )

    val cancelled = AtomicBoolean(false)

    /** "Skip": stops re-encoding the current video, which is then stored as it is. */
    val skipCurrent = AtomicBoolean(false)

    private data class Probe(
        val mime: String,
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val bitrate: Long,
        val fps: Float,
        /** Degrees the player turns the picture: 90 or 270 in a video recorded with the phone upright. */
        val rotation: Int = 0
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
                    bitrate,
                    frameRate(f),
                    if (f.containsKey(KEY_ROTATION)) f.getInteger(KEY_ROTATION) else 0
                )
            }
            null
        } catch (t: Throwable) {
            null
        } finally {
            extractor.release()
        }
    }

    private fun frameRate(f: MediaFormat): Float {
        if (!f.containsKey(MediaFormat.KEY_FRAME_RATE)) return 0f
        return runCatching { f.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
            .recoverCatching { f.getFloat(MediaFormat.KEY_FRAME_RATE) }
            .getOrDefault(0f)
    }

    /** "HD++ smooth": a video too heavy for this phone's decoder, and what to make of it. */
    private fun smoothPlan(p: Probe): VaultSmoothProfile.Plan? {
        if (!VaultConfig.smoothHd(context)) return null
        val check = forceSmoothCheck ?: VaultSmoothProfile.hardwareCheck
        val forced = forceSmoothCheck != null
        // Forced (E2E on the emulator): whatever encoder there is, software included.
        val hevc = if (forced) hasAnyHevcEncoder else VaultSmoothProfile.hasHardwareEncoder(MimeTypes.VIDEO_H265)
        val avc = forced || VaultSmoothProfile.hasHardwareEncoder(MimeTypes.VIDEO_H264)
        val plan = VaultSmoothProfile.plan(p.mime, p.width, p.height, p.fps, p.bitrate, check, hevc, avc)
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "smooth plan in=${p.width}x${p.height}@${p.fps} ${p.mime} ${p.bitrate}bps -> $plan")
        }
        return plan
    }

    /** Re-encoding pays off: an older codec, heavy enough, and an HEVC encoder in hardware. */
    private fun shouldReencode(p: Probe, size: Long): Boolean {
        if (!VaultConfig.compressHevc(context) && !forceSoftwareHevc) return false
        if (p.mime !in REENCODE_FROM) return false
        if (p.bitrate < MIN_BITRATE && size < MIN_SIZE) return false
        // Without any HEVC encoder Transformer falls back to H.264: time and battery for nothing.
        return (forceSoftwareHevc && hasAnyHevcEncoder) || hasHardwareHevcEncoder
    }

    private fun thumbnail(uri: Uri, durationMs: Long): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val frame = thumbnailFrame(retriever, durationMs) ?: return null
            encodeThumbnail(frame).also { frame.recycle() }
        } catch (t: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Re-encode into [out] ([mime], [bitrate]; scaled to [shortSide] and capped to [maxFps] when
     * given); false when it failed or was cancelled.
     */
    private fun reencode(
        uri: Uri,
        out: File,
        bitrate: Int,
        mime: String = MimeTypes.VIDEO_H265,
        shortSide: Int = 0,
        maxFps: Float = 0f,
        onProgress: (Int) -> Unit
    ): Boolean {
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
                    .setVideoMimeType(mime)
                    .setEncoderFactory(encoders)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            ok.set(exportResult.videoMimeType == null || exportResult.videoMimeType == mime)
                            if (BuildConfig.DEBUG) {
                                Log.i(
                                    TAG, "${if (shortSide > 0) "Smooth" else "HEVC"} re-encode done " +
                                        "mime=${exportResult.videoMimeType} encoder=${exportResult.videoEncoderName} " +
                                        "bytes=${out.length()} target=$bitrate size=${exportResult.width}x${exportResult.height}"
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
                val effects = ArrayList<Effect>(2)
                if (shortSide > 0) effects += Presentation.createForShortSide(shortSide)
                if (maxFps > 0f) effects += FrameDropEffect.createDefaultFrameDropEffect(maxFps)
                if (effects.isEmpty()) {
                    t.start(MediaItem.fromUri(uri), out.path)
                } else {
                    t.start(
                        EditedMediaItem.Builder(MediaItem.fromUri(uri))
                            .setEffects(Effects(emptyList(), effects))
                            .build(),
                        out.path
                    )
                }
            } catch (e: Throwable) {
                Log.w(TAG, "HEVC re-encode could not start", e)
                done.countDown()
            }
        }
        val holder = ProgressHolder()
        while (!done.await(400, TimeUnit.MILLISECONDS)) {
            if (cancelled.get() || skipCurrent.get()) {
                if (BuildConfig.DEBUG && skipCurrent.get()) Log.i(TAG, "re-encode skipped at ${percent.get()}%")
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
        return ok.get() && !cancelled.get() && !skipCurrent.get() && out.length() > 0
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
            // Picked in OpenManager's own list: also drop it from the gallery's index.
            uri.scheme == ContentResolver.SCHEME_FILE -> File(uri.path!!).delete().also { deleted ->
                if (deleted) {
                    android.media.MediaScannerConnection.scanFile(context, arrayOf(uri.path!!), null, null)
                }
            }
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
            skipCurrent.set(false)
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
                    var width = probe?.width ?: 0
                    var height = probe?.height ?: 0
                    val smooth = probe?.let { smoothPlan(it) }
                    if (smooth != null) {
                        // Kept whatever its size: the point is a video that plays smoothly.
                        val out = File(tmpDir, "${System.nanoTime()}.mp4")
                        tmp = out
                        onStep(index, Step.Smoothing(0))
                        val ok = reencode(
                            uri, out, smooth.bitrate, smooth.mime, smooth.shortSide, smooth.maxFps
                        ) { onStep(index, Step.Smoothing(it)) }
                        if (cancelled.get()) throw VaultException(OmVaultNative.Code.CANCELLED)
                        if (ok) {
                            source = out.path
                            storedSize = out.length()
                            codec = codecName(smooth.mime)
                            reencoded = true
                            width = smooth.width
                            height = smooth.height
                        } else {
                            out.delete()
                            tmp = null
                        }
                    } else if (probe != null && shouldReencode(probe, size)) {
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
                    // Re-encoding keeps the way it is shown, so the source's rotation still tells it.
                    val (shownWidth, shownHeight) = shownSize(width, height, probe?.rotation ?: 0)
                    val meta = VaultMeta(
                        name = name,
                        mime = if (reencoded) "video/mp4" else (context.contentResolver.getType(uri) ?: "video/mp4"),
                        size = storedSize,
                        originalSize = size,
                        durationMs = probe?.durationMs ?: 0,
                        width = shownWidth,
                        height = shownHeight,
                        codec = codec,
                        reencoded = reencoded,
                        addedMs = System.currentTimeMillis(),
                        thumbRule = THUMB_RULE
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
                    if (reencoded && storedSize < size) saved += size - storedSize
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
        /** `MediaFormat.KEY_ROTATION`. */
        private const val KEY_ROTATION = "rotation-degrees"
        /**
         * The thumbnail: 16:9 like the vault's cells, this big at most (never scaled up). A
         * vertical video's is 9:16, the same turned: [THUMB_HEIGHT]×[THUMB_WIDTH].
         */
        const val THUMB_WIDTH = 960
        const val THUMB_HEIGHT = 540
        private const val THUMB_QUALITY = 88

        /**
         * The thumbnail rule, kept in [VaultMeta.thumbRule]: a video whose thumbnail an older rule
         * took gets a new one the next time the vault is opened ([retakeThumbnail]).
         * 2: the frame at 60 s ([thumbnailTimesMs]), 320 px wide.
         * 3 (owner, 3.5.4): 960×540, cut 16:9 from a frame decoded big enough, so vertical videos
         * (Shorts) are sharp too; a bigger one than the old room goes next to the file.
         * 4 (owner, 3.8.2): a vertical video keeps its vertical picture (9:16) for the Shorts row,
         * and the meta its size as shown. The others keep the picture rule 3 took.
         */
        const val THUMB_RULE = 4
        private const val THUMB_RULE_169 = 3

        /** A [width]×[height] video as it is shown once turned [rotation] degrees. */
        fun shownSize(width: Int, height: Int, rotation: Int): Pair<Int, Int> =
            if (rotation % 180 != 0) height to width else width to height

        /**
         * When to take the thumbnail, best first (owner's rule): the frame at 60 s, or the start
         * in a video of a minute or less. A video of unknown length tries 60 s, then the start.
         */
        fun thumbnailTimesMs(durationMs: Long): List<Long> =
            if (durationMs <= 0 || durationMs > 60_000L) listOf(60_000L, 0L) else listOf(0L)

        /**
         * The thumbnail's frame: exactly at its time ([MediaMetadataRetriever.OPTION_CLOSEST]),
         * because the nearest key frame ("sync") can be the black first one in a video with few of
         * them, as in 3.4.8.
         */
        fun thumbnailFrame(retriever: MediaMetadataRetriever, durationMs: Long): Bitmap? {
            val size = decodeSize(retriever)
            for (atMs in thumbnailTimesMs(durationMs)) {
                val option = if (atMs == 0L) {
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                } else {
                    MediaMetadataRetriever.OPTION_CLOSEST
                }
                val frame = frameAt(retriever, atMs * 1000, option, size)
                    ?: frameAt(retriever, atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size)
                if (frame != null) return frame
            }
            return null
        }

        /**
         * The frame decoded just big enough for its cut to be [THUMB_WIDTH]×[THUMB_HEIGHT]
         * (a 4K frame is not decoded whole: 33 MB); the whole frame when the size is unknown or
         * smaller, or before Android 8.1.
         */
        private fun frameAt(retriever: MediaMetadataRetriever, us: Long, option: Int, size: Pair<Int, Int>?): Bitmap? {
            if (size != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                runCatching { retriever.getScaledFrameAtTime(us, option, size.first, size.second) }.getOrNull()?.let { return it }
            }
            return runCatching { retriever.getFrameAtTime(us, option) }.getOrNull()
        }

        /** The size to decode frames at ([decodeSizeFor]), from the video's size and rotation. */
        private fun decodeSize(retriever: MediaMetadataRetriever): Pair<Int, Int>? =
            shownSize(retriever)?.let { (w, h) -> decodeSizeFor(w, h) }

        /** The video's size as shown, or null when the retriever does not know it. */
        private fun shownSize(retriever: MediaMetadataRetriever): Pair<Int, Int>? {
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            return if (w > 0 && h > 0) shownSize(w, h, rotation) else null
        }

        /**
         * The smallest size of a [width]×[height] frame (as shown) whose center cut ([thumbCut])
         * is still [THUMB_WIDTH]×[THUMB_HEIGHT]; a vertical 1080×1920 video decodes at 540×960.
         * Null when the frame is already that small (decoded whole, never scaled up).
         */
        fun decodeSizeFor(width: Int, height: Int): Pair<Int, Int>? {
            if (width <= 0 || height <= 0) return null
            if (height > width) return decodeSizeFor(height, width)?.let { (h, w) -> w to h }
            val scale = if (width * 9L > height * 16L) {
                THUMB_HEIGHT.toDouble() / height
            } else {
                THUMB_WIDTH.toDouble() / width
            }
            if (scale >= 1.0) return null
            return Math.ceil(width * scale).toInt() to Math.ceil(height * scale).toInt()
        }

        /** The center cut of a [width]×[height] frame, 9:16 if vertical, else 16:9: left, top, width, height. */
        fun thumbCut(width: Int, height: Int): IntArray =
            if (height > width) {
                val (top, left, h, w) = thumbCut(height, width)
                intArrayOf(left, top, w, h)
            } else if (width * 9L > height * 16L) {
                val w = (height * 16L / 9).toInt().coerceIn(1, width)
                intArrayOf((width - w) / 2, 0, w, height)
            } else {
                val h = (width * 9L / 16).toInt().coerceIn(1, height)
                intArrayOf(0, (height - h) / 2, width, h)
            }

        /**
         * [frame] as the thumbnail's JPEG: its center cut ([thumbCut]), at most
         * [THUMB_WIDTH]×[THUMB_HEIGHT] (turned if vertical), quality [THUMB_QUALITY].
         */
        fun encodeThumbnail(frame: Bitmap): ByteArray? {
            val (x, y, w, h) = thumbCut(frame.width, frame.height)
            val scale = minOf(1f, THUMB_WIDTH.toFloat() / maxOf(w, h))
            val outW = (w * scale).toInt().coerceAtLeast(1)
            val outH = (h * scale).toInt().coerceAtLeast(1)
            val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            return try {
                val canvas = android.graphics.Canvas(out)
                val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.DITHER_FLAG)
                canvas.drawBitmap(frame, android.graphics.Rect(x, y, x + w, y + h), android.graphics.Rect(0, 0, outW, outH), paint)
                ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, THUMB_QUALITY, it) }.toByteArray()
            } catch (t: Throwable) {
                null
            } finally {
                out.recycle()
            }
        }

        /**
         * Takes the thumbnail of a video already in the vault again with [THUMB_RULE], decrypted
         * in memory only, and writes it encrypted in place of the old one. Returns the new meta
         * and picture, or null when the file has no thumbnail or the vault is locked. A video
         * whose frame cannot be decoded keeps its thumbnail and is not tried again; so does one that
         * is not vertical and has the picture of rule 3, which is still right (no frame is decoded).
         */
        fun retakeThumbnail(file: java.io.File): Pair<VaultMeta, ByteArray?>? {
            val ref = VaultSession.open(file)
            try {
                val retriever = MediaMetadataRetriever()
                var shown: Pair<Int, Int>? = null
                val jpeg = try {
                    retriever.setDataSource(VaultMediaDataSource(ref))
                    shown = shownSize(retriever)
                    val keep = ref.meta.thumbRule >= THUMB_RULE_169 && shown?.let { (w, h) -> w >= h } == true &&
                        ref.thumbnail()?.also { it.fill(0) } != null
                    val durationMs = ref.meta.durationMs.takeIf { it > 0 }
                        ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        ?: 0L
                    if (keep) null else thumbnailFrame(retriever, durationMs)?.let { frame ->
                        encodeThumbnail(frame).also { frame.recycle() }
                    }
                } catch (e: Exception) {
                    if (!VaultSession.isUnlocked) return null
                    null
                } finally {
                    runCatching { retriever.release() }
                }
                if (jpeg != null && VaultSession.rewriteThumb(file, jpeg) != OmVaultNative.Code.OK) return null
                val meta = ref.meta.copy(
                    width = shown?.first ?: ref.meta.width,
                    height = shown?.second ?: ref.meta.height,
                    thumbRule = THUMB_RULE
                )
                if (VaultSession.rewriteMeta(file, meta.toJson()) != OmVaultNative.Code.OK) return null
                return meta to jpeg
            } finally {
                ref.close()
            }
        }


        private const val MIN_BITRATE = 3_000_000L
        private const val MIN_SIZE = 30L * 1024 * 1024
        private const val MIN_TARGET_BITRATE = 800_000L
        private const val MIN_SAVING_PERCENT = 15

        private val REENCODE_FROM = setOf(
            MimeTypes.VIDEO_H264, MimeTypes.VIDEO_MP4V, MimeTypes.VIDEO_H263, MimeTypes.VIDEO_VP8,
            MimeTypes.VIDEO_MPEG2
        )

        /** Debug builds (E2E): a stand-in for the decoders' limits, as the emulator has none in hardware. */
        @Volatile
        var forceSmoothCheck: VaultSmoothProfile.DecoderCheck? = null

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
