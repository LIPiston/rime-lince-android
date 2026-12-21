/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.candidates

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.text.style.AbsoluteSizeSpan
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.text.inSpans
import androidx.test.platform.app.InstrumentationRegistry
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import org.fcitx.fcitx5.android.input.candidates.floating.LabeledCandidateItemUi
import org.fcitx.fcitx5.android.ui.main.update.UpdateMirrorListActivity
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

/** Android component rendering and cache regression; these are not input latency measurements. */
class CandidateRenderingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun plainAndCommentedCandidatesMatchTheOriginalSpanRendering() = withWindow { host ->
        for (theme in listOf(ThemePreset.MaterialLight, ThemePreset.MaterialDark)) {
            for (overflow in listOf(false, true)) {
                val fixture = createFixture(host, theme, overflow)
                try {
                    for (word in listOf(
                        CandidateWord("1", "MMMMMMMM", ""),
                        CandidateWord("1", "你", ""),
                        CandidateWord("1", "A🙂B", ""),
                        CandidateWord("1", "a-long-candidate-with-a-long-tail", " \t"),
                        CandidateWord("1", "MMMM", "iiii", true),
                        CandidateWord("1", "MMMM", "iiii", false),
                        CandidateWord("2", "你们好", "纠错 · nimenhao"),
                    )) {
                        fixture.ui.updateCandidate(word)
                        for (active in listOf(false, true, false)) {
                            fixture.ui.setActive(active)
                            assertOriginalRendering(fixture, word, active)
                        }
                    }
                } finally { fixture.removeFrom(host) }
            }
        }
    }

    @Test fun plainHighlightKeepsContentColorsAndPixels() = withWindow { host ->
        for (theme in listOf(ThemePreset.MaterialLight, ThemePreset.MaterialDark)) {
            val fixture = createFixture(host, theme, overflow = true)
            try {
                for (comment in listOf("", " \t\n")) {
                    val word = CandidateWord("1", "MMMMMMMM", comment)
                    fixture.ui.updateCandidate(word)
                    layoutCandidate(fixture)
                    val original = fixture.text.text
                    assertFalse(fixture.text.isLayoutRequested)
                    for (active in listOf(true, false, true)) {
                        fixture.ui.setActive(active)
                        assertEquals(original.toString(), fixture.text.text.toString())
                        assertEquals(
                            if (active) theme.genericActiveForegroundColor else theme.candidateTextColor,
                            fixture.text.currentTextColor,
                        )
                        assertOriginalRendering(fixture, word, active)
                    }
                }
            } finally { fixture.removeFrom(host) }
        }
    }

    @Test fun blankCommentTransitionsKeepDefaultMetricsAndPixels() = withWindow { host ->
        val fixture = createFixture(host, ThemePreset.MaterialLight, overflow = true)
        try {
            val plain = CandidateWord("1", "MMMMMMMM", "")
            val commented = CandidateWord("1", "MMMMMMMM", "iiii", true)
            for (word in listOf(plain, commented, plain.copy(comment = " \n"), commented, plain)) {
                fixture.ui.updateCandidate(word)
                for (active in listOf(false, true, false)) {
                    fixture.ui.setActive(active)
                    assertOriginalRendering(fixture, word, active)
                }
            }
        } finally { fixture.removeFrom(host) }
    }

    @Test fun correctionDrawsSeparatedDashesBelowTheBodyInBothCandidateViews() = withWindow { host ->
        for (theme in listOf(ThemePreset.MaterialLight, ThemePreset.MaterialDark)) {
            val fixture = createFixture(host, theme, overflow = false)
            val floating = LabeledCandidateItemUi(host.context, theme, {
                textSize = 20f
                gravity = Gravity.CENTER
            }, 0f)
            host.addView(floating.root, FrameLayout.LayoutParams(300, 100))
            try {
                for (active in listOf(false, true)) {
                    val word = CandidateWord("2 ", "MMMM", "")
                    fixture.ui.setActive(active)
                    fixture.ui.updateCandidate(word)
                    layoutCandidate(fixture)
                    val plain = pixels(fixture.text)
                    fixture.ui.updateCandidate(word.copy(comment = "纠错 · mmmm"))
                    layoutCandidate(fixture)
                    val decorated = pixels(fixture.text)
                    try { assertDashesBelowBaseline(plain, decorated, fixture.text.baseline) }
                    finally { plain.recycle(); decorated.recycle() }

                    floating.update(word, active)
                    floating.root.background = null
                    floating.root.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
                    floating.root.layout(0, 0, 300, 100)
                    val floatingPlain = pixels(floating.root)
                    floating.update(word.copy(comment = "纠错 · mmmm"), active)
                    floating.root.background = null
                    floating.root.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
                    floating.root.layout(0, 0, 300, 100)
                    val floatingDecorated = pixels(floating.root)
                    try { assertDashesBelowBaseline(floatingPlain, floatingDecorated, floating.root.baseline) }
                    finally { floatingPlain.recycle(); floatingDecorated.recycle() }
                }
            } finally {
                fixture.removeFrom(host)
                host.removeView(floating.root)
            }
        }
    }

    private fun assertDashesBelowBaseline(plain: Bitmap, decorated: Bitmap, baseline: Int) {
        assertEquals(plain.width, decorated.width)
        assertEquals(plain.height, decorated.height)
        var mostSegments = 0
        for (y in baseline + 1 until plain.height) {
            var previous = false
            var segments = 0
            for (x in 0 until plain.width) {
                val changed = plain.getPixel(x, y) != decorated.getPixel(x, y)
                if (changed && !previous) segments++
                previous = changed
            }
            mostSegments = maxOf(mostSegments, segments)
        }
        assertTrue("Correction must add multiple separated dashes below the baseline", mostSegments >= 3)
    }

    private class Fixture(
        val ui: CandidateItemUi,
        val text: AutoScaleTextView,
        val reference: AutoScaleTextView,
        val overflow: Boolean,
    ) {
        fun removeFrom(host: FrameLayout) {
            host.removeView(ui.root)
            host.removeView(reference)
        }
    }

    private fun createFixture(host: FrameLayout, theme: Theme, overflow: Boolean): Fixture {
        val context = ContextThemeWrapper(host.context, R.style.Theme_InputViewTheme)
        val ui = CandidateItemUi(context, theme).apply {
            root.layoutDirection = View.LAYOUT_DIRECTION_LTR
            root.longPressEnabled = false
            setHorizontalOverflowEnabled(overflow)
            configureHighlightSpacing(0, 0)
        }
        val text = (ui.root.getChildAt(0) as ViewGroup).getChildAt(0) as AutoScaleTextView
        val reference = AutoScaleTextView(context).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            isSingleLine = true
            gravity = Gravity.CENTER
            background = null
            scaleMode = if (overflow) AutoScaleTextView.Mode.None else AutoScaleTextView.Mode.Proportional
        }
        host.addView(ui.root, FrameLayout.LayoutParams(220, 100))
        host.addView(reference, FrameLayout.LayoutParams(220, 100))
        assertTrue(ui.root.isAttachedToWindow)
        assertTrue(reference.isAttachedToWindow)
        return Fixture(ui, text, reference, overflow)
    }

    private fun assertOriginalRendering(fixture: Fixture, word: CandidateWord, active: Boolean) {
        val text = fixture.text
        val reference = fixture.reference
        val theme = fixture.ui.theme
        val foreground = if (active) theme.genericActiveForegroundColor else theme.candidateTextColor
        val commentColor = if (active) theme.genericActiveForegroundColor else theme.candidateCommentColor
        // Resolve the controlled fixture independently, rather than copying potentially
        // stale metrics from the product. Let TextView apply system font adjustments once.
        reference.typeface = Typeface.DEFAULT
        reference.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        assertEquals(reference.typeface, text.typeface)
        assertEquals(reference.textSize, text.textSize, 0.01f)
        reference.setTextColor(foreground)
        // The previous renderer styled the entire body even when no comment was present.
        reference.text = buildSpannedString {
            color(foreground) { appendCandidateText(word) }
            if (word.displayComment.isNotBlank()) {
                if (word.spaceBetweenComment) append(" ")
                inSpans(
                    AbsoluteSizeSpan((14f * text.resources.displayMetrics.scaledDensity).roundToInt(), false),
                ) { color(commentColor) { append(word.displayComment) } }
            }
        }
        layoutCandidate(fixture)
        reference.measure(
            View.MeasureSpec.makeMeasureSpec(if (fixture.overflow) 0 else 220,
                if (fixture.overflow) View.MeasureSpec.UNSPECIFIED else View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
        )
        reference.layout(0, 0, reference.measuredWidth, reference.measuredHeight)
        assertEquals(word.textWithComment(), text.text.toString())
        assertEquals(reference.measuredWidth, text.measuredWidth)
        assertEquals(reference.measuredHeight, text.measuredHeight)
        assertEquals(reference.baseline, text.baseline)
        val actual = pixels(text)
        val expected = pixels(reference)
        try {
            val colors = IntArray(expected.width * expected.height)
            expected.getPixels(colors, 0, expected.width, 0, 0, expected.width, expected.height)
            assertTrue("The reference must draw visible glyphs", colors.any { Color.alpha(it) > 0 })
            assertTrue("Rendering changed for $word, active=$active, overflow=${fixture.overflow}", expected.sameAs(actual))
        } finally {
            actual.recycle()
            expected.recycle()
        }
    }

    private fun layoutCandidate(fixture: Fixture) {
        fixture.ui.root.measure(View.MeasureSpec.makeMeasureSpec(220, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        fixture.ui.root.layout(0, 0, 220, 100)
    }

    private fun pixels(view: View) = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
        view.draw(Canvas(it))
    }

    private fun withWindow(block: (FrameLayout) -> Unit) {
        // This existing page only reads its configuration when opened; no action is invoked.
        // It supplies a real window without creating an editor or starting an input session.
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, UpdateMirrorListActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
        )
        instrumentation.waitForIdleSync()
        try {
            onMain {
                val host = FrameLayout(activity)
                activity.setContentView(host)
                assertTrue(host.isAttachedToWindow)
                block(host)
            }
        } finally {
            onMain {
                activity.finish()
            }
            instrumentation.waitForIdleSync()
        }
    }

    private fun onMain(block: () -> Unit) {
        var failure: Throwable? = null
        instrumentation.runOnMainSync {
            try { block() } catch (error: Throwable) { failure = error }
        }
        failure?.let { throw it }
    }
}
