/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.exifinterface.media.ExifInterface
import androidx.preference.PreferenceManager
import me.zhanghai.android.files.BuildConfig
import java.io.File

/**
 * The image behind the panels (Settings > Appearance). All the work is done once, on a worker
 * thread, when the image or its look changes:
 *  - the picked image is decoded with a sample size, cut to the screen's shape and scaled to the
 *    screen ([SOURCE_FILE], kept so the darkening and the blur can change without the gallery);
 *  - the blur (on a quarter-size copy) and the darkening are drawn into it once and the result is
 *    saved as WebP ([FILE]).
 * The main screen decodes that file once into an RGB_565 bitmap kept here ([load]) and shows it in
 * one static ImageView: drawing it costs one bitmap, nothing is computed while the app runs.
 */
object CustomBackground {
    const val FILE = "custom_background.webp"
    const val SOURCE_FILE = "custom_background_src.webp"
    const val KEY_DIM = "key_custom_background_dim"
    const val KEY_BLUR = "key_custom_background_blur"
    const val DEFAULT_DIM = 35
    const val DEFAULT_BLUR = 0
    const val MAX_DIM = 90
    const val MAX_BLUR = 25
    private const val TAG = "OMBackground"

    /** Bumped on every change; the main screen loads the image again when it differs. */
    @Volatile
    var version = 0
        private set

    /** The decoded image, by the file's time and sample size: the main screen shows this one. */
    @Volatile
    private var cached: Triple<Long, Int, Bitmap>? = null

    fun file(context: Context) = File(context.filesDir, FILE)

    private fun sourceFile(context: Context) = File(context.filesDir, SOURCE_FILE)

    fun isSet(context: Context) = file(context).isFile

    fun dim(context: Context): Int =
        PreferenceManager.getDefaultSharedPreferences(context).getInt(KEY_DIM, DEFAULT_DIM).coerceIn(0, MAX_DIM)

    fun blur(context: Context): Int =
        PreferenceManager.getDefaultSharedPreferences(context).getInt(KEY_BLUR, DEFAULT_BLUR).coerceIn(0, MAX_BLUR)

    /** Worker thread: takes [uri] as the new background. False if it cannot be read as an image. */
    fun setImage(context: Context, uri: Uri): Boolean {
        val started = SystemClock.elapsedRealtime()
        val (width, height) = screenSize(context)
        val picture = try {
            decodeCovering(context, uri, width, height)
        } catch (e: Exception) {
            Log.w(TAG, "cannot read $uri", e)
            null
        } ?: return false
        val screen = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val cut = coverCrop(picture.width, picture.height, width, height)
        Canvas(screen).drawBitmap(
            picture, Rect(cut[0], cut[1], cut[0] + cut[2], cut[1] + cut[3]), Rect(0, 0, width, height),
            Paint(Paint.FILTER_BITMAP_FLAG)
        )
        picture.recycle()
        val saved = save(screen, sourceFile(context), 95)
        screen.recycle()
        if (!saved) return false
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "source ${width}x$height ms=${SystemClock.elapsedRealtime() - started}")
        }
        return process(context)
    }

    /**
     * Worker thread: draws the blur and the darkening into the screen-sized image once and saves
     * the result. Called when the image, the darkening or the blur changes, never while drawing.
     */
    fun process(context: Context): Boolean {
        val source = sourceFile(context)
        if (!source.isFile) return false
        val started = SystemClock.elapsedRealtime()
        val dim = dim(context)
        val blur = blur(context)
        val image = BitmapFactory.decodeFile(source.path, BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
        }) ?: return false
        val result = if (blur > 0) blurred(image, blur).also { image.recycle() } else image
        if (dim > 0) Canvas(result).drawColor(Color.argb(dim * 255 / 100, 0, 0, 0))
        val saved = save(result, file(context), 90)
        val size = "${result.width}x${result.height}"
        result.recycle()
        if (!saved) return false
        cached = null
        version++
        if (BuildConfig.DEBUG) {
            Log.d(
                TAG, "processed $size dim=$dim blur=$blur bytes=${file(context).length()} " +
                    "ms=${SystemClock.elapsedRealtime() - started} version=$version"
            )
        }
        return true
    }

    /**
     * Worker thread: the background to show, or null for the default one. Decoded once in
     * RGB_565 (half the memory of ARGB); with Ultra RAM at half the size, a blurred, darkened
     * picture loses nothing to it.
     */
    fun load(context: Context, lowRam: Boolean): Bitmap? {
        val file = file(context)
        if (!file.isFile) {
            cached = null
            return null
        }
        val time = file.lastModified()
        val sample = if (lowRam) 2 else 1
        cached?.let { (cachedTime, cachedSample, bitmap) ->
            if (cachedTime == time && cachedSample == sample && !bitmap.isRecycled) {
                if (BuildConfig.DEBUG) Log.d(TAG, "cached ${bitmap.width}x${bitmap.height}")
                return bitmap
            }
        }
        val started = SystemClock.elapsedRealtime()
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
            inSampleSize = sample
        }) ?: return null
        cached = Triple(time, sample, bitmap)
        if (BuildConfig.DEBUG) {
            Log.d(
                TAG, "loaded ${bitmap.width}x${bitmap.height} config=${bitmap.config} " +
                    "bytes=${bitmap.allocationByteCount} ms=${SystemClock.elapsedRealtime() - started}"
            )
        }
        return bitmap
    }

    /** "Restore default background": forgets the bitmap and deletes the files. */
    fun restore(context: Context) {
        cached = null
        file(context).delete()
        sourceFile(context).delete()
        version++
        if (BuildConfig.DEBUG) Log.d(TAG, "restored default version=$version")
    }

    /** The screen in portrait, all of it (the image also goes behind the system bars). */
    private fun screenSize(context: Context): Pair<Int, Int> {
        val windowManager = context.getSystemService(WindowManager::class.java)
        var width: Int
        var height: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            width = bounds.width()
            height = bounds.height()
        } else {
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            width = metrics.widthPixels
            height = metrics.heightPixels
        }
        if (width <= 0 || height <= 0) {
            width = context.resources.displayMetrics.widthPixels
            height = context.resources.displayMetrics.heightPixels
        }
        return minOf(width, height) to maxOf(width, height)
    }

    /** The picture at the smallest sample size that still covers the screen, upright. */
    private fun decodeCovering(context: Context, uri: Uri, width: Int, height: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // ImageDecoder turns the picture upright by itself.
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(sampleSizeFor(info.size.width, info.size.height, width, height))
            }
        }
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val rotation = try {
            resolver.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } ?: 0
        } catch (_: Exception) {
            0
        }
        val turned = rotation == 90 || rotation == 270
        val sample = if (turned) {
            sampleSizeFor(bounds.outHeight, bounds.outWidth, width, height)
        } else {
            sampleSizeFor(bounds.outWidth, bounds.outHeight, width, height)
        }
        val bitmap = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        if (rotation == 0) return bitmap
        val upright = Bitmap.createBitmap(
            bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(rotation.toFloat()) }, true
        )
        if (upright !== bitmap) bitmap.recycle()
        return upright
    }

    /** The blur at a quarter of the size (the same look, 16 times less work), then back up. */
    private fun blurred(image: Bitmap, level: Int): Bitmap {
        val small = Bitmap.createScaledBitmap(
            image, (image.width / 4).coerceAtLeast(1), (image.height / 4).coerceAtLeast(1), true
        )
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        boxBlur(pixels, small.width, small.height, level)
        small.setPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        val result = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        Canvas(result).drawBitmap(
            small, null, Rect(0, 0, image.width, image.height), Paint(Paint.FILTER_BITMAP_FLAG)
        )
        small.recycle()
        return result
    }

    private fun save(bitmap: Bitmap, target: File, quality: Int): Boolean {
        val temp = File(target.parentFile, target.name + ".tmp")
        return try {
            temp.outputStream().use { out ->
                @Suppress("DEPRECATION")
                val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    Bitmap.CompressFormat.WEBP
                }
                bitmap.compress(format, quality, out)
            } && temp.renameTo(target)
        } catch (e: Exception) {
            Log.w(TAG, "cannot save ${target.name}", e)
            false
        } finally {
            temp.delete()
        }
    }

    /** The largest power of two that still leaves the picture covering [width] x [height]. */
    fun sampleSizeFor(sourceWidth: Int, sourceHeight: Int, width: Int, height: Int): Int {
        var sample = 1
        while (sourceWidth / (sample * 2) >= width && sourceHeight / (sample * 2) >= height) sample *= 2
        return sample
    }

    /** x, y, width, height of the middle of the picture with the screen's shape. */
    fun coverCrop(sourceWidth: Int, sourceHeight: Int, width: Int, height: Int): IntArray {
        return if (sourceWidth.toLong() * height > sourceHeight.toLong() * width) {
            val cutWidth = (sourceHeight.toLong() * width / height).toInt().coerceIn(1, sourceWidth)
            intArrayOf((sourceWidth - cutWidth) / 2, 0, cutWidth, sourceHeight)
        } else {
            val cutHeight = (sourceWidth.toLong() * height / width).toInt().coerceIn(1, sourceHeight)
            intArrayOf(0, (sourceHeight - cutHeight) / 2, sourceWidth, cutHeight)
        }
    }

    /** Three box blurs of [radius] each way (close to a Gaussian), on opaque ARGB pixels. */
    fun boxBlur(pixels: IntArray, width: Int, height: Int, radius: Int) {
        if (radius <= 0 || width <= 0 || height <= 0) return
        val temp = IntArray(pixels.size)
        repeat(3) {
            blurLines(pixels, temp, width, height, radius, horizontal = true)
            blurLines(temp, pixels, width, height, radius, horizontal = false)
        }
    }

    /** One box blur along rows ([horizontal]) or columns, edges repeated, from [src] into [dst]. */
    private fun blurLines(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Int, horizontal: Boolean) {
        val lines = if (horizontal) height else width
        val length = if (horizontal) width else height
        val step = if (horizontal) 1 else width
        val window = radius * 2 + 1
        for (line in 0 until lines) {
            val start = if (horizontal) line * width else line
            fun at(i: Int) = src[start + i.coerceIn(0, length - 1) * step]
            var r = 0
            var g = 0
            var b = 0
            for (i in -radius..radius) {
                val c = at(i)
                r += (c shr 16) and 0xFF
                g += (c shr 8) and 0xFF
                b += c and 0xFF
            }
            val half = window / 2
            for (i in 0 until length) {
                dst[start + i * step] = (0xFF shl 24) or (((r + half) / window) shl 16) or
                    (((g + half) / window) shl 8) or ((b + half) / window)
                val add = at(i + radius + 1)
                val drop = at(i - radius)
                r += ((add shr 16) and 0xFF) - ((drop shr 16) and 0xFF)
                g += ((add shr 8) and 0xFF) - ((drop shr 8) and 0xFF)
                b += (add and 0xFF) - (drop and 0xFF)
            }
        }
    }
}
