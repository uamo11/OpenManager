/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.annotation.SuppressLint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * Holding a view still for a long time (seconds, longer than a long press) runs a hidden action.
 * Nothing shows; a haptic tick confirms it. While such a hold is possible on a view that also has
 * a long-press action, that action waits for the finger to lift ([deferLongPress]), so holding on
 * does not open the normal one first.
 */
object SecretHold {
    private class State {
        var fired = false
        var armed = false
        var pending: (() -> Unit)? = null
        var downX = 0f
        var downY = 0f
        var runnable: Runnable? = null
    }

    private val states = WeakHashMap<View, State>()

    /**
     * @param consume take the whole gesture (for a view without its own click handling, which
     *   would otherwise not get the finger lifting).
     */
    @SuppressLint("ClickableViewAccessibility")
    fun attach(
        view: View,
        holdMs: Long,
        consume: Boolean = false,
        enabled: () -> Boolean,
        onHold: (View) -> Unit
    ) {
        val state = State()
        states[view] = state
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop * 2
        state.runnable = Runnable {
            state.fired = true
            state.pending = null
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            view.isPressed = false
            view.cancelLongPress()
            onHold(view)
        }
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    state.fired = false
                    state.pending = null
                    v.removeCallbacks(state.runnable)
                    state.armed = enabled()
                    if (state.armed) {
                        state.downX = event.x
                        state.downY = event.y
                        v.postDelayed(state.runnable, holdMs)
                    }
                    return@setOnTouchListener consume && state.armed
                }
                MotionEvent.ACTION_MOVE -> {
                    if (state.armed && !state.fired &&
                        (abs(event.x - state.downX) > slop || abs(event.y - state.downY) > slop)) {
                        v.removeCallbacks(state.runnable)
                        state.armed = false
                        state.pending?.invoke()
                        state.pending = null
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(state.runnable)
                    state.armed = false
                    val pending = state.pending
                    state.pending = null
                    if (state.fired) {
                        state.fired = false
                        // The rest of the gesture is ours: no click after the secret action.
                        val cancel = MotionEvent.obtain(event)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        v.onTouchEvent(cancel)
                        cancel.recycle()
                        return@setOnTouchListener true
                    }
                    if (pending != null && event.actionMasked == MotionEvent.ACTION_UP) {
                        v.post { pending() }
                    }
                }
            }
            consume && state.armed
        }
    }

    /**
     * From a long-click listener: when a secret hold may still come on [view], keeps [action]
     * for the finger lifting and returns true; otherwise returns false (run it now).
     */
    fun deferLongPress(view: View, action: () -> Unit): Boolean {
        val state = states[view] ?: return false
        if (!state.armed || state.fired) return false
        state.pending = action
        return true
    }
}
