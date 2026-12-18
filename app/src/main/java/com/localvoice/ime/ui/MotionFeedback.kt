package com.localvoice.ime.ui

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * 物理按压微缩放反馈工具，遵循系统“减少动态效果”偏好。
 */
object MotionFeedback {

    private val easeOut = DecelerateInterpolator(1.6f)

    fun isReducedMotion(context: Context): Boolean {
        return try {
            val scale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1.0f
            )
            scale == 0f
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attachPressScale(view: View, scaleDown: Float = 0.96f) {
        view.setOnTouchListener { v, event ->
            if (!isReducedMotion(v.context)) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.animate()
                            .scaleX(scaleDown)
                            .scaleY(scaleDown)
                            .setDuration(110L)
                            .setInterpolator(easeOut)
                            .start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(170L)
                            .setInterpolator(easeOut)
                            .start()
                    }
                }
            }
            false
        }
    }
}
