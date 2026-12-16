/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.view.MotionEvent
import android.view.View
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemePrefs.KeyRippleMode

/** Text rows keep CustomGestureView's input handling. Only a validated tap emits global effects. */
internal class AuxBarItemView(context: Context, private val onHit: (View) -> Unit) :
    CustomGestureView(context) {
    private val prefs = ThemeManager.prefs
    private val jelly = if (prefs.keyJellyEnabled.getValue()) {
        KeyJellyEffect(
            view = this,
            amplitude = prefs.keyJellyScale.getValue() / 100f,
            durationMs = prefs.keyJellyDuration.getValue().toLong(),
            maxTiltDeg = prefs.keyJellyTilt.getValue().toFloat(),
            bgSquash = prefs.keyJellyBgSquash.getValue() / 100f
        )
    } else null
    private var touchX = Float.NaN
    private var touchY = Float.NaN

    // Like KeyView, use the normal pressed highlight while jelly is enabled.
    fun applyRipple(color: Int, horizontal: Int, vertical: Int, radius: Float = 0f) {
        if (jelly != null || prefs.keyRippleMode.getValue() == KeyRippleMode.None) return
        foreground = RippleDrawable(ColorStateList.valueOf(color), null,
            insetRadiusDrawable(horizontal, vertical, radius, Color.WHITE))
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            touchX = event.x
            touchY = event.y
            foreground?.setHotspot(touchX, touchY)
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            touchX = Float.NaN
            touchY = Float.NaN
        }
        return handled
    }

    fun confirmedTap() {
        if (jelly != null && !AppPrefs.getInstance().advanced.disableAnimation.getValue()) {
            jelly.start(if (touchX.isNaN()) width * 0.5f else touchX,
                if (touchY.isNaN()) height * 0.5f else touchY)
        }
        onHit(this)
    }

    override fun draw(canvas: Canvas) {
        val effect = jelly
        if (effect == null || !effect.isDeformed) super.draw(canvas)
        else effect.transform(canvas) { super.draw(it) }
    }

    fun resetEffects() {
        jelly?.cancel()
        foreground?.jumpToCurrentState()
        touchX = Float.NaN
        touchY = Float.NaN
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        resetEffects()
    }
}
