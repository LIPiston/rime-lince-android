/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.group

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceViewHolder
import com.google.android.material.card.MaterialCardView
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.config.UserConfigFiles
import org.fcitx.fcitx5.android.input.keyboard.BuiltinCompactLayouts
import org.fcitx.fcitx5.android.ui.main.settings.RimeSettingsState
import org.fcitx.fcitx5.android.ui.main.settings.theme.KeyboardPreviewUi
import org.fcitx.fcitx5.android.utils.settingsColor
import splitties.dimensions.dp

/** A single scrolling preference list; only its header owns a real keyboard preview. */
internal class SchemeSelectionPreferences(
    private val category: PreferenceGroup,
    private val model: RimeSettingsState,
) {
    private val context = category.context
    private var preview: KeyboardPreviewUi? = null
    private var currentLabel: TextView? = null
    private var statusLabel: TextView? = null
    private var retryButton: MaterialButton? = null
    private var grid: LinearLayout? = null
    private var columns = 0
    private var shownState: RimeSettingsState.State? = null
    private var state = model.state.value
    private val header = ContentPreference(context, "rime_schema_preview") { buildHeader() }
    private val cards = ContentPreference(context, "rime_schema_selection") {
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            grid = this
            addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
                val next = if (right - left >= context.dp((280 * context.resources.configuration.fontScale).toInt())) 2 else 1
                if (columns != next) { columns = next; renderCards() }
            }
            post { renderCards() }
        }
    }

    init {
        // Own only the preview and scheme cards. The same screen also contains the
        // current schema's switch category, populated from the shared owner readback.
        category.addPreference(header)
        category.addPreference(cards)
    }

    fun bind(owner: LifecycleOwner) {
        model.start()
        model.ensureLoaded()
        owner.lifecycleScope.launch {
            model.state.collect {
                state = it
                renderLabels()
                if (shownState != it) renderCards()
            }
        }
    }

    private fun buildHeader(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        currentLabel = label(18f).also { addView(it) }
        val layout = UserConfigFiles.normalizeTextKeyboardLayoutProfile(
            AppPrefs.getInstance().keyboard.textKeyboardLayoutProfile.getValue())
            ?: UserConfigFiles.DEFAULT_TEXT_KEYBOARD_LAYOUT_PROFILE
        addView(label(14f).apply { text = context.getString(R.string.ui_current_layout,
            if (layout == UserConfigFiles.DEFAULT_TEXT_KEYBOARD_LAYOUT_PROFILE) context.getString(R.string.default_) else layout) })
        preview = KeyboardPreviewUi(context, ThemeManager.activeTheme).also { keyboard ->
            keyboard.root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(keyboard.root, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(16) })
            val fullWidth = keyboard.intrinsicWidth.coerceAtLeast(1)
            val fullHeight = keyboard.intrinsicHeight.coerceAtLeast(1)
            addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
                val width = (right - left).coerceAtLeast(1)
                val heightLimit = context.dp((context.resources.configuration.screenHeightDp * .35f).toInt())
                val scale = minOf(width.toFloat() / fullWidth,
                    heightLimit.toFloat() / fullHeight, 1f)
                keyboard.setSizeScale(scale)
            }
        }
        statusLabel = label(14f).also { addView(it) }
        retryButton = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setText(R.string.ui_retry)
            minimumHeight = context.dp(48)
            setOnClickListener { model.ensureLoaded() }
        }.also { addView(it, LinearLayout.LayoutParams(-1, -2)) }
        addView(label(14f).apply {
            setText(R.string.ui_scheme_explanation)
            setPadding(0, context.dp(16), 0, 0)
        })
        renderLabels()
    }

    private fun label(size: Float) = TextView(context).apply {
        textSize = size
        setTextColor(context.settingsColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
    }

    private fun schemas() = state.settings?.actions?.firstOrNull { it.name == "rime" }?.menu.orEmpty()
        .filter { it.isCheckable && it.name != "ascii_mode" }

    private fun renderLabels() {
        retryButton?.visibility = if (!state.available && !state.loading && !state.busy) View.VISIBLE else View.GONE
        currentLabel?.text = context.getString(R.string.ui_current_scheme,
            schemas().firstOrNull { it.isChecked }?.shortText ?: context.getString(R.string.rime_switch_unavailable))
        val message = state.error ?: when {
            state.rejected -> context.getString(R.string.rime_switch_stale)
            state.busy -> context.getString(R.string.ui_scheme_switching)
            state.loading -> context.getString(R.string.loading)
            !state.available || schemas().isEmpty() -> context.getString(R.string.rime_switch_unavailable)
            else -> ""
        }
        statusLabel?.apply {
            text = message
            visibility = if (message.isBlank()) View.GONE else View.VISIBLE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
    }

    private fun renderCards() {
        val grid = grid ?: return
        shownState = state
        val focusedTag = grid.findFocus()?.tag
        grid.removeAllViews()
        val columnCount = columns.coerceAtLeast(1)
        val builtins = setOf("lince", "double_pinyin", "double_pinyin_flypy")
        val groups = schemas().partition { it.name in builtins || BuiltinCompactLayouts.supports(it.name) }
        listOf(groups.first, groups.second).filter { it.isNotEmpty() }.forEach { group ->
            if (group === groups.second) grid.addView(label(14f).apply {
                setText(R.string.ui_other_schemes)
                setPadding(0, context.dp(8), 0, context.dp(12))
            })
            group.chunked(columnCount).forEach { row ->
                grid.addView(LinearLayout(context).apply {
                    row.forEachIndexed { index, action ->
                        val selected = action.isChecked
                        val enabled = state.available && !state.busy && !state.loading
                        val session = state.settings!!.inputSession
                        addView(MaterialCardView(context).apply {
                            tag = "scheme:${action.name}"
                            radius = context.dp(20).toFloat()
                            cardElevation = 0f
                            strokeWidth = context.dp(if (selected) 2 else 1)
                            strokeColor = context.settingsColor(if (selected) android.R.attr.colorAccent
                                else com.google.android.material.R.attr.colorOutlineVariant)
                            setCardBackgroundColor(context.settingsColor(if (selected)
                                com.google.android.material.R.attr.colorSecondaryContainer
                                else com.google.android.material.R.attr.colorSurfaceContainerHigh))
                            isSelected = selected
                            isEnabled = enabled
                            alpha = if (enabled) 1f else .55f
                            isFocusable = true
                            ViewCompat.setStateDescription(this, if (selected) context.getString(R.string.ui_selected) else null)
                            val text = label(16f).apply {
                                setTextColor(context.settingsColor(if (selected) com.google.android.material.R.attr.colorOnSecondaryContainer
                                    else com.google.android.material.R.attr.colorOnSurface))
                                val detail = when (action.name) {
                                    "lince", "lince_14", "lince_9" -> context.getString(R.string.ui_full_pinyin)
                                    "double_pinyin", "double_pinyin_14" -> context.getString(R.string.ui_natural_pinyin)
                                    "double_pinyin_flypy", "double_pinyin_flypy_14" -> context.getString(R.string.ui_flypy_pinyin)
                                    else -> ""
                                }
                                val hint = when (action.name) {
                                    "lince_9" -> R.string.compact_hint_nine
                                    "lince_14", "double_pinyin_14", "double_pinyin_flypy_14" -> R.string.compact_hint_fourteen
                                    else -> null
                                }
                                text = (if (selected) "✓ " else "") + action.shortText + if (detail.isEmpty()) "" else "\n$detail"
                                if (hint != null) append("\n" + context.getString(hint))
                                setPadding(context.dp(16), context.dp(24), context.dp(16), context.dp(24))
                                minimumHeight = context.dp(88)
                            }
                            addView(text)
                            setOnClickListener { if (enabled && !selected) model.selectSchema(action.name, session) }
                        }, LinearLayout.LayoutParams(0, -2, 1f).apply {
                            marginEnd = if (index < columnCount - 1) context.dp(12) else 0
                            bottomMargin = context.dp(12)
                        })
                    }
                    if (row.size < columnCount) addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                }, LinearLayout.LayoutParams(-1, -2))
            }
        }
        if (focusedTag != null) grid.findViewWithTag<View>(focusedTag)?.requestFocus()
    }

    fun dispose() {
        preview?.dispose()
        preview = null
        currentLabel = null
        statusLabel = null
        retryButton = null
        grid = null
        shownState = null
        columns = 0
        header.clear()
        cards.clear()
    }

    private class ContentPreference(context: Context, key: String, val factory: () -> View) : Preference(context) {
        private var content: View? = null
        init {
            this.key = key
            layoutResource = R.layout.preference_settings_content
            isSelectable = false
            isPersistent = false
        }
        override fun onBindViewHolder(holder: PreferenceViewHolder) {
            super.onBindViewHolder(holder)
            val parent = holder.itemView as FrameLayout
            val child = content ?: factory().also { content = it }
            (child.parent as? ViewGroup)?.removeView(child)
            parent.removeAllViews()
            parent.addView(child, FrameLayout.LayoutParams(-1, -2))
        }
        fun clear() { content = null }
    }
}
