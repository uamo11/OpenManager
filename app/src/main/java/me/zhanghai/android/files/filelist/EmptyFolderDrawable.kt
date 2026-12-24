/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.animation.LinearInterpolator
import androidx.annotation.WorkerThread
import androidx.appcompat.content.res.AppCompatResources
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The folder over "No files" (3.8.4): it floats over its shadow and, in the Satin style, opens a
 * little and lets some dust out. The other styles float their own folder.
 *
 * It costs nothing to the lists: it only exists while an empty folder is shown. [prepare] draws the
 * folder once into bitmaps away from the main thread, so a frame is one or two of them, a shadow and
 * a few dots, without creating any object. After [CYCLES] it lands where it started and draws no
 * more until it is shown again. With the animations of the system off it is a still picture.
 */
class EmptyFolderDrawable(context: Context, val style: Int) : Drawable(), Animatable {

    private val density = context.resources.displayMetrics.density
    private val folderPx = (FOLDER_DP * density).roundToInt()

    /** From the drawings' 96x96 space to pixels. */
    private val unit = folderPx / 96f

    /** The folder, or its back and its front. Null until [prepare]: only the room it takes. */
    @Volatile
    private var layers: Array<Layer>? = null

    /** Draws the folder; on any thread. */
    @WorkerThread
    fun prepare(context: Context) {
        layers = if (style == FileIconStyles.SATIN) {
            arrayOf(
                Layer(context, R.drawable.filesatin_empty_back, 7, 14, 89, 60),
                Layer(context, R.drawable.filesatin_empty_front, 7, 36, 89, 82)
            )
        } else {
            // The classic one has no margin of its own, and it would touch its shadow.
            val margin = if (style == FileIconStyles.CLASSIC) 9 else 0
            arrayOf(Layer(context, FileIconStyles.styled(R.drawable.file_directory_thumbnail, style), 0, 0, 96, 96, margin))
        }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        // A unit circle, scaled into the oval of each frame. Grey: it shows on black and on white.
        shader = RadialGradient(0f, 0f, 1f, intArrayOf(0x66808080, 0x2E808080, 0x00808080), floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
    }
    private val dustPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = DUST_COLOR }

    /** Seconds since it started; at 0 it is the picture at rest. */
    private var time = 0f
    private var animator: ValueAnimator? = null

    // What the drawing costs, for the tests of the debug build.
    private var frames = 0
    private var drawNanos = 0L

    override fun getIntrinsicWidth(): Int = (WIDTH_DP * density).roundToInt()

    override fun getIntrinsicHeight(): Int = (HEIGHT_DP * density).roundToInt()

    override fun draw(canvas: Canvas) {
        val layers = layers ?: return
        if (!BuildConfig.DEBUG) {
            draw(canvas, layers)
            return
        }
        val start = System.nanoTime()
        draw(canvas, layers)
        drawNanos += System.nanoTime() - start
        frames++
    }

    private fun draw(canvas: Canvas, layers: Array<Layer>) {
        val bounds = bounds
        // 0 at rest, 1 at the top. A cosine: it starts and lands without a jerk.
        val lift = (1f - cos(2.0 * PI * (time / CYCLE_SECONDS))).toFloat() / 2f
        val left = bounds.exactCenterX() - folderPx / 2f
        val top = bounds.top + (FLOAT_DP * (1f - lift)) * density

        val shadowWidth = folderPx * (.40f - .07f * lift)
        canvas.save()
        canvas.translate(bounds.exactCenterX(), bounds.bottom - SHADOW_DP * density)
        canvas.scale(shadowWidth, SHADOW_DP * density * (1f - .15f * lift))
        shadowPaint.alpha = (255 * (1f - .45f * lift)).toInt()
        canvas.drawCircle(0f, 0f, 1f, shadowPaint)
        canvas.restore()

        canvas.save()
        canvas.translate(left, top)
        layers[0].draw(canvas, paint)
        if (layers.size > 1) {
            drawDust(canvas)
            // The front leans out from its lower edge.
            canvas.scale(1f + .03f * lift, 1f - .15f * lift, folderPx / 2f, FRONT_BOTTOM * unit)
            layers[1].draw(canvas, paint)
        }
        canvas.restore()
    }

    private fun drawDust(canvas: Canvas) {
        if (time <= 0f) return
        // None is left in the air when it lands.
        val fade = (time / 1.2f).coerceIn(0f, 1f) * ((DURATION_SECONDS - time) / 1.2f).coerceIn(0f, 1f)
        for (i in 0 until DUST) {
            val life = (time / DUST_SECONDS + i * .381966f) % 1f
            val x = 26f + 44f * ((i * .754878f) % 1f) + 3.5f * sin(2.0 * PI * (life + i * .27f)).toFloat()
            val y = 42f - 44f * life * (2f - life) * .72f
            dustPaint.alpha = (255 * .85f * fade * sin(PI * life).toFloat()).toInt()
            canvas.drawCircle(x * unit, y * unit, (1.2f + .4f * (i % 3)) * (1f - .4f * life) * unit, dustPaint)
        }
    }

    override fun start() {
        if (layers == null || isRunning) return
        frames = 0
        drawNanos = 0
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (DURATION_SECONDS * 1000).toLong()
            interpolator = LinearInterpolator()
            addUpdateListener {
                // With the system's animations off its only step is the last: also at rest.
                val fraction = it.animatedFraction
                time = if (fraction < 1f) fraction * DURATION_SECONDS else 0f
                invalidateSelf()
                if (fraction >= 1f) logCost("landed")
            }
        }
        if (BuildConfig.DEBUG) Log.d(TAG, "started style=$style")
        animator?.start()
    }

    override fun stop() {
        if (isRunning) logCost("stopped")
        animator?.cancel()
        animator = null
        if (time != 0f) {
            time = 0f
            invalidateSelf()
        }
    }

    override fun isRunning(): Boolean = animator?.isRunning == true

    /** The view says here that its window or its panel is no longer seen (Android 7+). */
    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val changed = super.setVisible(visible, restart)
        if (!visible) stop() else if (changed) start()
        return changed
    }

    private fun logCost(event: String) {
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "$event style=$style frames=$frames us per frame=${if (frames > 0) drawNanos / frames / 1000 else 0}")
        }
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    /** A part of a drawing, in its 96x96 space, as a bitmap of the size it is shown. */
    private inner class Layer(context: Context, resId: Int, left: Int, top: Int, right: Int, bottom: Int, margin: Int = 0) {
        private val x = left * unit
        private val y = top * unit
        private val bitmap = Bitmap.createBitmap(
            max(1, ((right - left) * unit).roundToInt()), max(1, ((bottom - top) * unit).roundToInt()), Bitmap.Config.ARGB_8888
        )

        init {
            AppCompatResources.getDrawable(context, resId)?.mutate()?.let {
                val inset = (margin * unit).roundToInt()
                it.bounds = Rect(inset, inset, folderPx - inset, folderPx - inset)
                it.draw(Canvas(bitmap).apply { translate(-x, -y) })
            }
        }

        fun draw(canvas: Canvas, paint: Paint) = canvas.drawBitmap(bitmap, x, y, paint)
    }

    companion object {
        const val TAG = "OMEmptyFolder"
        private const val WIDTH_DP = 112f
        private const val FOLDER_DP = 88f
        private const val FLOAT_DP = 8f
        private const val SHADOW_DP = 6f
        private const val HEIGHT_DP = 100f
        private const val FRONT_BOTTOM = 80.5f
        private const val DUST = 7
        private const val DUST_SECONDS = 2.8f
        private const val DUST_COLOR = 0xFFE8B4A6.toInt()
        private const val CYCLE_SECONDS = 3.6f
        private const val CYCLES = 6
        private const val DURATION_SECONDS = CYCLE_SECONDS * CYCLES
    }
}
