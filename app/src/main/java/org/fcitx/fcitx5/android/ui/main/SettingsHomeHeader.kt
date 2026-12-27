/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.CollapsingToolbarLayout
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.settingsColor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** Scroll-driven geometry only; palette, schema and keyboard theme remain owned by their sources. */
internal class SettingsHomeHeader(context: Context) : FrameLayout(context) {
    private val burst = ImageView(context).apply {
        id = R.id.settings_home_burst
        setImageDrawable(SoftBurstDrawable(requireNotNull(context.getDrawable(
            if (BuildConfig.DEBUG) R.drawable.ic_launcher_background_debug else R.drawable.ic_launcher_background
        ))))
    }
    private val icon = FrameLayout(context).apply {
        id = R.id.settings_home_icon
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = context.getString(R.string.about_check_updates)
        isClickable = true
        isFocusable = true
        setOnClickListener {
            if (org.fcitx.fcitx5.android.utils.Const.appUpdatesEnabled) {
                context.startActivity(
                    android.content.Intent(
                        context,
                        org.fcitx.fcitx5.android.ui.main.update.UpdateCheckActivity::class.java
                    ).putExtra(
                        org.fcitx.fcitx5.android.ui.main.update.UpdateCheckActivity.EXTRA_FORCE_REFRESH,
                        true
                    )
                )
            }
        }
        addView(burst, LayoutParams(-1, -1))
        addView(ImageView(context).apply {
            setImageResource(if (BuildConfig.DEBUG) R.drawable.ic_launcher_foreground_debug
                else R.drawable.ic_launcher_foreground)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LayoutParams(-1, -1))
    }
    private val title = TextView(context).apply {
        id = R.id.settings_home_title
        text = AppUtil.appLabel(context)
        textSize = 27f
        setTextColor(context.settingsColor(com.google.android.material.R.attr.colorOnSurface))
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        ViewCompat.setAccessibilityHeading(this, true)
    }
    private val subtitle = TextView(context).apply {
        id = R.id.settings_home_subtitle
        textSize = 13f
        setTextColor(context.settingsColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
    }
    private var progress = 0f
    private var verticalOffset = 0
    private var stacked = false
    private var titleTop = 0
    private var subtitleTop = 0
    private var expandedTitleStart = 0
    private var compactHeight = dp(64f)
    private val titleClip = Rect()
    var expandedHeight = dp(164f)
        private set

    init {
        id = R.id.settings_home_header
        clipChildren = false
        addView(icon)
        addView(title)
        addView(subtitle)
    }

    fun setSubtitle(value: CharSequence) {
        if (subtitle.text == value) return
        subtitle.text = value
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val scale = resources.configuration.fontScale.coerceAtLeast(1f)
        stacked = width < dp(360f) || scale > 1.25f
        expandedTitleStart = dp(if (stacked) 16f else 136f)
        val expandedWidth = (width - expandedTitleStart - dp(16f)).coerceAtLeast(1)
        val compactWidth = ((width - dp(176f)).coerceAtLeast(1) * 27f / 20f).toInt()
        val titleWidth = minOf(expandedWidth, compactWidth)
        title.measure(MeasureSpec.makeMeasureSpec(titleWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        subtitle.measure(MeasureSpec.makeMeasureSpec(expandedWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        icon.measure(MeasureSpec.makeMeasureSpec(dp(104f), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(dp(104f), MeasureSpec.EXACTLY))
        titleTop = dp(if (stacked) 152f else 68f)
        subtitleTop = titleTop + title.measuredHeight + dp(5f)
        expandedHeight = maxOf(dp(164f), subtitleTop + subtitle.measuredHeight + dp(20f))
        compactHeight = maxOf(dp(64f), (title.measuredHeight * 20f / 27f).toInt() + dp(20f))
        expandedHeight = maxOf(expandedHeight, compactHeight + dp(100f))
        setMeasuredDimension(width, expandedHeight)
        // Both states can grow for wrapping text. CollapsingToolbarLayout takes its minimum
        // from the real toolbar, keeping the two menu actions reachable at large font scales.
        (parent as? CollapsingToolbarLayout)?.let { collapsing ->
            collapsing.findViewById<View>(R.id.toolbar)?.let { toolbar ->
                if (toolbar.layoutParams.height != compactHeight) {
                    toolbar.layoutParams = toolbar.layoutParams.apply { height = compactHeight }
                }
            }
            if (collapsing.layoutParams.height != expandedHeight) {
                collapsing.layoutParams = collapsing.layoutParams.apply { height = expandedHeight }
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        icon.layout(0, 0, icon.measuredWidth, icon.measuredHeight)
        title.layout(0, 0, title.measuredWidth, title.measuredHeight)
        subtitle.layout(0, 0, subtitle.measuredWidth, subtitle.measuredHeight)
        applyGeometry()
    }

    fun onOffsetChanged(appBar: AppBarLayout, offset: Int) {
        verticalOffset = -offset
        progress = if (appBar.totalScrollRange == 0) 0f
            else (-offset.toFloat() / appBar.totalScrollRange).coerceIn(0f, 1f)
        applyGeometry()
    }

    private fun applyGeometry() {
        if (width == 0) return
        // Compensate the AppBar translation; all geometry below is in the visible toolbar space.
        translationY = verticalOffset.toFloat()
        val p = progress
        val eased = 1f - (1f - p).pow(3)
        val iconScale = 1f + (36f / 104f - 1f) * eased
        icon.pivotX = 0f
        icon.pivotY = 0f
        icon.scaleX = iconScale
        icon.scaleY = iconScale
        val iconSize = dp(104f) * iconScale
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        icon.translationX = if (rtl) width - dp(16f) - iconSize else dp(16f).toFloat()
        icon.translationY = dp(40f) + ((compactHeight - dp(36f)) / 2f - dp(40f)) * p
        burst.rotation = 32f * p

        val titleScale = 1f + (20f / 27f - 1f) * p
        title.pivotX = if (rtl) title.width.toFloat() else 0f
        title.pivotY = 0f
        title.scaleX = titleScale
        title.scaleY = titleScale
        val start = expandedTitleStart + (dp(64f) - expandedTitleStart) * p
        title.translationX = if (rtl) width - start - title.width else start
        title.translationY = titleTop + ((compactHeight - title.height * titleScale) / 2f - titleTop) * p
        // Reserve both action buttons even in narrow windows and at large font scales.
        val visibleWidth = (width - start - (dp(16f) + dp(96f) * p)).coerceAtLeast(0f)
        val clipWidth = (visibleWidth / titleScale).toInt().coerceAtMost(title.width)
        titleClip.set(if (rtl) title.width - clipWidth else 0, 0,
            if (rtl) title.width else clipWidth, title.height)
        title.clipBounds = titleClip
        subtitle.translationX = if (rtl) (width - expandedTitleStart - subtitle.width).toFloat()
            else expandedTitleStart.toFloat()
        subtitle.translationY = subtitleTop - dp(6f) * p
        subtitle.alpha = (1f - 2.1f * p).coerceAtLeast(0f)
        subtitle.importantForAccessibility = if (subtitle.alpha == 0f)
            View.IMPORTANT_FOR_ACCESSIBILITY_NO else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    private fun dp(value: Float) = (resources.displayMetrics.density * value + 0.5f).toInt()
}

/** The approved 12-lobe soft burst clips the actual launcher background, including build color. */
internal class SoftBurstDrawable(private val launcherBackground: Drawable) : Drawable() {
    private val path = Path().apply {
        repeat(180) { step ->
            val angle = step / 180.0 * 2 * PI - PI / 2
            val wave = (cos(12 * angle) + 1) / 2
            val radius = 46 + 10 * wave.pow(0.72)
            val x = (60 + radius * cos(angle)).toFloat()
            val y = (60 + radius * sin(angle)).toFloat()
            if (step == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }

    override fun draw(canvas: Canvas) {
        val save = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 120f, bounds.height() / 120f)
        canvas.clipPath(path)
        launcherBackground.setBounds(0, 0, 120, 120)
        launcherBackground.draw(canvas)
        canvas.restoreToCount(save)
    }
    override fun setAlpha(alpha: Int) { launcherBackground.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) {
        launcherBackground.colorFilter = colorFilter
        invalidateSelf()
    }
    @Deprecated("Drawable opacity is deprecated by Android", ReplaceWith("PixelFormat.TRANSLUCENT"))
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
