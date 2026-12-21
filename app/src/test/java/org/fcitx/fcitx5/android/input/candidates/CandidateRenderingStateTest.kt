/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.candidates

import android.app.Activity
import android.graphics.Typeface
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.util.TypedValue
import android.view.View
import kotlin.math.roundToInt
import android.view.ViewGroup
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import org.fcitx.fcitx5.android.input.DashedUnderlineSpan
import org.fcitx.fcitx5.android.input.candidates.floating.LabeledCandidateItemUi
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class CandidateRenderingStateTest {
    @Test fun plainHighlightKeepsTextAndUpdatesColors() = fixture { ui, text ->
        for (comment in listOf("", " \t\n")) {
            ui.updateCandidate(CandidateWord("1", "candidate", comment))
            layout(ui)
            val original = text.text
            assertFalse(text.isLayoutRequested)
            for (active in listOf(true, false, true)) {
                ui.setActive(active)
                assertFalse("Color changes must not invalidate text metrics", text.isLayoutRequested)
                assertFalse("Highlight background must not invalidate layout", ui.root.isLayoutRequested)
                assertSame("Highlight must retain the displayed text and spans", original, text.text)
                assertEquals(
                    if (active) ui.theme.genericActiveForegroundColor else ui.theme.candidateTextColor,
                    text.currentTextColor,
                )
            }
        }
    }

    @Test fun commentedHighlightRetainsMeasuredBoundsWithoutRelayout() = fixture { ui, text ->
        ui.updateCandidate(CandidateWord("1", "body", "comment", true))
        layout(ui)
        val width = text.measuredWidth
        val original = text.text
        for (active in listOf(true, false, true)) {
            ui.setActive(active)
            assertSame(original, text.text)
            assertFalse(text.isLayoutRequested)
            assertFalse(ui.root.isLayoutRequested)
            assertEquals(width, text.measuredWidth)
            val expected = if (active) ui.theme.genericActiveForegroundColor else ui.theme.candidateCommentColor
            assertEquals(expected, paintAt(text, 5).color)
            assertEquals(text.typeface, paintAt(text, 5).typeface)
        }
    }

    @Test fun commentAndBlankTransitionsKeepBodyAndCommentColors() = fixture { ui, text ->
        for (comment in listOf("", "comment", " \t", "comment", "")) {
            for (active in listOf(false, true, false)) {
                ui.setActive(active)
                ui.updateCandidate(CandidateWord("1", "body", comment, true))
                assertEquals(if (comment.isBlank()) "body" else "body comment", text.text.toString())
                val foreground = if (active) ui.theme.genericActiveForegroundColor else ui.theme.candidateTextColor
                assertEquals(foreground, paintAt(text, 0).color)
                if (comment.isNotBlank()) {
                    val commentPaint = paintAt(text, 5)
                    assertEquals(
                        if (active) ui.theme.genericActiveForegroundColor else ui.theme.candidateCommentColor,
                        commentPaint.color,
                    )
                    assertEquals(text.typeface, commentPaint.typeface)
                }
            }
        }
    }

    @Test fun systemTypefaceAndSizeChangesInvalidateMetricsAndKeepContent() = fixture { ui, text ->
        ui.updateCandidate(CandidateWord("1", "MMMMMMMM", ""))
        layout(ui)
        val original = text.text
        text.typeface = Typeface.SERIF
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
        assertEquals(Typeface.SERIF, text.typeface)
        assertEquals(28f * text.resources.displayMetrics.scaledDensity, text.textSize, 0.01f)
        assertEquals(original.toString(), text.text.toString())
        assertTrue("Font and size changes must still remeasure", text.isLayoutRequested)
    }

    @Test fun bodyAndCommentKeepIndependentDefaultSizesAndSystemTypeface() = fixture { ui, text ->
        ui.updateCandidate(CandidateWord("1", "body", "comment", true))
        assertEquals(AutoScaleTextView(text.context).typeface, text.typeface)
        assertEquals(20f * text.resources.displayMetrics.scaledDensity, text.textSize, 0.01f)
        val commentPaint = paintAt(text, 5)
        assertEquals(text.typeface, commentPaint.typeface)
        assertEquals((14f * text.resources.displayMetrics.scaledDensity).roundToInt().toFloat(),
            commentPaint.textSize, 0.01f)
    }

    @Test fun correctionUnderlineCoversOnlyTheBodyAndFollowsHighlightColors() = fixture { ui, text ->
        val word = CandidateWord("2", "你们好", "纠错 · nimenhao")
        ui.updateCandidate(word)
        assertEquals("你们好", text.text.toString())
        assertEquals(word.text, word.textWithComment())
        val spanned = text.text as Spanned
        val underline = spanned.getSpans(0, spanned.length, DashedUnderlineSpan::class.java).single()
        assertEquals(0, spanned.getSpanStart(underline))
        assertEquals(word.text.length, spanned.getSpanEnd(underline))
        layout(ui)
        val original = text.text
        for (active in listOf(true, false, true)) {
            ui.setActive(active)
            assertSame(original, text.text)
            assertFalse(text.isLayoutRequested)
            assertEquals(if (active) ui.theme.genericActiveForegroundColor else ui.theme.candidateTextColor,
                paintAt(text, 0).color)
        }
        ui.updateCandidate(word.copy(comment = ""))
        assertEquals(word.text, text.text.toString())
        assertTrue((text.text as Spanned).getSpans(0, text.text.length, DashedUnderlineSpan::class.java).isEmpty())
    }

    @Test fun floatingCorrectionUnderlineExcludesTheLabelAndDoesNotLeakIntoPlainCandidates() = fixture { _, text ->
        val theme = ThemePreset.MaterialLight
        val ui = LabeledCandidateItemUi(text.context, theme, { textSize = 20f }, 0f)
        val word = CandidateWord("2 ", "你们好", "纠错 · nimenhao")
        for (active in listOf(false, true, false)) {
            ui.update(word, active)
            val spanned = ui.root.text as Spanned
            assertEquals("2 你们好", spanned.toString())
            val underline = spanned.getSpans(0, spanned.length, DashedUnderlineSpan::class.java).single()
            assertEquals(2, spanned.getSpanStart(underline))
            assertEquals(spanned.length, spanned.getSpanEnd(underline))
            val paint = TextPaint()
            spanned.getSpans(2, 3, CharacterStyle::class.java).forEach { it.updateDrawState(paint) }
            assertEquals(if (active) theme.genericActiveForegroundColor else theme.candidateTextColor, paint.color)
        }
        ui.update(word.copy(comment = "comment"), false)
        val spanned = ui.root.text as Spanned
        assertTrue(spanned.getSpans(0, spanned.length, DashedUnderlineSpan::class.java).isEmpty())
    }

    @Test fun secondCandidateRendersTextAndBadgeWithoutAnAnimationChild() = fixture { ui, text ->
        ui.setIndexBadge("2", CandidateIndexBadgePosition.TopLeft)
        ui.updateCandidate(CandidateWord("2", "你好", "纠错 · nihao"))

        val content = ui.root.getChildAt(0) as ViewGroup
        assertEquals(1, content.childCount)
        assertEquals("你好", text.text.toString())
        assertEquals(View.VISIBLE, text.visibility)
        assertEquals(View.VISIBLE, ui.root.getChildAt(1).visibility)
    }

    private fun fixture(block: (CandidateItemUi, AutoScaleTextView) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val ui = CandidateItemUi(controller.get(), ThemePreset.MaterialLight)
            controller.get().setContentView(ui.root)
            val text = (ui.root.getChildAt(0) as ViewGroup).getChildAt(0) as AutoScaleTextView
            block(ui, text)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun layout(ui: CandidateItemUi) {
        ui.root.measure(View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        ui.root.layout(0, 0, 500, 100)
    }

    private fun paintAt(text: AutoScaleTextView, position: Int): TextPaint = TextPaint(text.paint).apply {
        // Robolectric legacy Paint copies omit its shadow-held typeface.
        typeface = text.typeface
        color = text.currentTextColor
        (text.text as? Spanned)?.getSpans(position, position + 1, CharacterStyle::class.java)?.forEach {
            it.updateDrawState(this)
        }
    }
}
