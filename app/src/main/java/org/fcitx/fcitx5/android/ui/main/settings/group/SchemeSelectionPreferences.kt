/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.group

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.config.UserConfigFiles
import org.fcitx.fcitx5.android.ui.main.settings.RimeSettingsState
import org.fcitx.fcitx5.android.utils.settingsColor
import splitties.dimensions.dp

/** A lightweight mode carousel, native-owner-backed selection, and concise scheme cards. */
internal class SchemeSelectionPreferences(
    private val category: PreferenceGroup,
    private val model: RimeSettingsState,
) {
    private data class SchemeFamily(
        val defaultSchema: String,
        val title: Int,
        val encoding: Int,
        val schemas: List<String>,
    )

    private data class Mode(val schema: String, val title: Int, val encoding: Int)

    private data class SchemeCard(
        val key: String,
        val schema: String,
        val title: CharSequence,
        val encoding: Int,
        val selected: Boolean,
    )

    private val families = listOf(
        SchemeFamily("lince", R.string.ui_scheme_card_lince, R.string.ui_scheme_encoding_full,
            listOf("lince", "lince_14", "lince_9")),
        SchemeFamily("double_pinyin", R.string.ui_scheme_card_natural, R.string.ui_scheme_encoding_double,
            listOf("double_pinyin", "double_pinyin_14")),
        SchemeFamily("double_pinyin_flypy", R.string.ui_scheme_card_flypy, R.string.ui_scheme_encoding_double,
            listOf("double_pinyin_flypy", "double_pinyin_flypy_14")),
        SchemeFamily("double_pinyin_shoudao", R.string.ui_scheme_card_shoudao, R.string.ui_scheme_encoding_double,
            listOf("double_pinyin_shoudao")),
    )

    private val context = category.context
    private var currentLabel: TextView? = null
    private var statusLabel: TextView? = null
    private var modeFallback: TextView? = null
    private var retryButton: MaterialButton? = null
    private var modeRecycler: RecyclerView? = null
    private var modeLayout: LinearLayoutManager? = null
    private var lastAlignedKey: String? = null
    private var grid: LinearLayout? = null
    private var columns = 0
    private var lastGridWidth = 0
    private var pendingSchema: String? = null
    private var shownState: RimeSettingsState.State? = null
    private var state = model.state.value
    private val modeAdapter = ModeAdapter()
    private val header = ContentPreference(context, "rime_schema_preview") { buildHeader() }
    private val cards = ContentPreference(context, "rime_schema_selection") {
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(context.settingsColor(com.google.android.material.R.attr.colorSurfaceContainer))
            }
            setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(16))
            grid = this
            addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
                val width = right - left
                val nextColumns = if (width >= context.dp((280 * context.resources.configuration.fontScale).toInt())) 2 else 1
                if (columns != nextColumns || lastGridWidth != width) {
                    columns = nextColumns
                    lastGridWidth = width
                    renderCards()
                }
            }
            post { renderCards() }
        }
    }

    init {
        category.addPreference(header)
        category.addPreference(cards)
    }

    fun bind(owner: LifecycleOwner) {
        model.start()
        model.ensureLoaded()
        owner.lifecycleScope.launch {
            model.state.collect { next ->
                state = next
                val pending = pendingSchema
                if (pending != null && !next.busy && (
                        selectedSchema(next) == pending || next.rejected || next.error != null ||
                            (!next.available && !next.loading)
                        )) {
                    pendingSchema = null
                }
                renderLabels()
                renderModes()
                if (shownState != next) renderCards()
            }
        }
    }

    private fun buildHeader(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(context.settingsColor(com.google.android.material.R.attr.colorSurfaceContainer))
        }
        setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(12))
        currentLabel = label(18f).also { addView(it) }
        val layout = UserConfigFiles.normalizeTextKeyboardLayoutProfile(
            AppPrefs.getInstance().keyboard.textKeyboardLayoutProfile.getValue())
            ?: UserConfigFiles.DEFAULT_TEXT_KEYBOARD_LAYOUT_PROFILE
        addView(label(14f).apply {
            text = context.getString(R.string.ui_current_layout,
                if (layout == UserConfigFiles.DEFAULT_TEXT_KEYBOARD_LAYOUT_PROFILE) context.getString(R.string.default_) else layout)
        })

        addView(label(14f).apply {
            setText(R.string.ui_scheme_mode_title)
            setTextColor(context.settingsColor(com.google.android.material.R.attr.colorOnSurface))
            setPadding(0, context.dp(12), 0, context.dp(4))
        })
        modeRecycler = RecyclerView(context).apply {
            tag = "scheme-mode-carousel"
            layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false).also { modeLayout = it }
            adapter = modeAdapter
            itemAnimator = null
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
                val width = right - left
                if (width > 0) {
                    post {
                        setPadding(0, 0, 0, 0)
                        modeAdapter.setItemWidth((width * .44f).toInt())
                    }
                }
            }
        }.also {
            it.background = roundedSurface(com.google.android.material.R.attr.colorSurfaceContainerHigh, 24)
            it.setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
            addView(it, LinearLayout.LayoutParams(-1, context.dp(176)))
        }
        modeFallback = label(13f).apply {
            tag = "scheme-mode-fallback"
            setPadding(0, context.dp(4), 0, context.dp(4))
            visibility = View.GONE
        }.also { addView(it) }

        statusLabel = label(14f).also { addView(it) }
        retryButton = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setText(R.string.ui_retry)
            minimumHeight = context.dp(48)
            setOnClickListener { model.ensureLoaded() }
        }.also { addView(it, LinearLayout.LayoutParams(-1, -2)) }
        renderLabels()
        renderModes()
    }

    private fun label(size: Float) = TextView(context).apply {
        textSize = size
        setTextColor(context.settingsColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
    }

    private fun schemas(snapshot: RimeSettingsState.State = state) =
        snapshot.settings?.actions?.firstOrNull { it.name == "rime" }?.menu.orEmpty()
            .filter { it.isCheckable && it.name != "ascii_mode" }

    private fun selectedSchema(snapshot: RimeSettingsState.State = state): String? =
        schemas(snapshot).firstOrNull { it.isChecked }?.name

    private fun renderLabels() {
        retryButton?.visibility = if (!state.available && !state.loading && !state.busy) View.VISIBLE else View.GONE
        val current = selectedSchema()
        currentLabel?.text = context.getString(R.string.ui_current_scheme,
            schemas().firstOrNull { it.name == current }?.shortText ?: context.getString(R.string.rime_switch_unavailable))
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

    private fun modesFor(schema: String?): List<Mode> {
        val family = families.firstOrNull { schema != null && schema in it.schemas } ?: return emptyList()
        val available = schemas().mapTo(HashSet()) { it.name }
        return family.schemas.filter { it in available }.map { id ->
            val title = when {
                id.endsWith("_14") -> R.string.ui_scheme_mode_fourteen
                id == "lince_9" -> R.string.ui_scheme_mode_nine
                else -> R.string.ui_scheme_mode_twenty_six
            }
            Mode(id, title, family.encoding)
        }
    }

    private fun modeInputEnabled() = state.available && !state.loading && !state.busy && pendingSchema == null

    private fun renderModes() {
        val selected = selectedSchema()
        val modes = modesFor(selected)
        modeAdapter.submit(modes, selected)
        val enabled = modeInputEnabled() && modes.isNotEmpty()
        modeRecycler?.apply {
            visibility = if (modes.isEmpty()) View.GONE else View.VISIBLE
            isEnabled = enabled
            alpha = if (enabled) 1f else .55f
        }
        modeFallback?.apply {
            visibility = if (selected != null && modes.isEmpty()) View.VISIBLE else View.GONE
            if (selected != null && modes.isEmpty()) setText(R.string.ui_scheme_mode_custom_layout)
        }
        if (pendingSchema == null && modes.isNotEmpty()) {
            val alignKey = "$selected|${modes.joinToString(",") { it.schema }}"
            if (alignKey != lastAlignedKey) {
                lastAlignedKey = alignKey
                alignMode(modes.indexOfFirst { it.schema == selected })
            }
        }
    }

    private fun alignMode(position: Int) {
        if (position < 0) return
        modeRecycler?.post {
            if (pendingSchema != null) return@post
            val layout = modeLayout ?: return@post
            val recycler = modeRecycler ?: return@post
            val targetView = layout.findViewByPosition(position)
            if (targetView != null && targetView.left >= recycler.paddingLeft &&
                targetView.right <= recycler.width - recycler.paddingRight
            ) {
                return@post
            }
            layout.scrollToPositionWithOffset(position, recycler.paddingLeft)
        }
    }

    private fun requestSchema(schema: String) {
        if (!modeInputEnabled() || schemas().none { it.name == schema } || schema == selectedSchema()) return
        val session = state.settings?.inputSession ?: return
        pendingSchema = schema
        renderModes()
        renderCards()
        model.selectSchema(schema, session)
    }

    private fun renderCards() {
        val grid = grid ?: return
        shownState = state
        val focusedTag = grid.findFocus()?.tag
        grid.removeAllViews()
        val columnCount = columns.coerceAtLeast(1)
        val actions = schemas()
        val actionByName = actions.associateBy { it.name }
        val current = selectedSchema()
        val enabled = state.available && !state.busy && !state.loading
        grid.addView(label(16f).apply {
            text = context.getString(R.string.ui_scheme_card_section_title)
            setTextColor(context.settingsColor(com.google.android.material.R.attr.colorOnSurface))
            setPadding(0, 0, 0, context.dp(10))
        })

        val allCards = mutableListOf<MaterialCardView>()
        val familyCards = families.mapNotNull { family ->
            val available = family.schemas.filter { actionByName.containsKey(it) }
            if (available.isEmpty()) return@mapNotNull null
            val selected = current != null && current in family.schemas
            val target = if (selected) current!! else available.first()
            SchemeCard(family.defaultSchema, target, context.getString(family.title), family.encoding, selected)
        }
        addCardRows(grid, familyCards, columnCount, enabled, allCards)

        val familySchemaIds = families.flatMapTo(HashSet()) { it.schemas }
        val extraCards = actions.filterNot { it.name in familySchemaIds }.map { action ->
            SchemeCard("extra:${action.name}", action.name, action.shortText,
                R.string.ui_scheme_encoding_other, action.name == current)
        }
        if (extraCards.isNotEmpty()) {
            grid.addView(label(14f).apply {
                setText(R.string.ui_other_schemes)
                setPadding(0, context.dp(12), 0, context.dp(8))
            })
            addCardRows(grid, extraCards, columnCount, enabled, allCards)
        }

        grid.post {
            if (allCards.isNotEmpty()) {
                allCards.forEach { card ->
                    val width = card.width
                    if (width > 0) {
                        card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    }
                }
                val uniformHeight = allCards.maxOfOrNull { it.measuredHeight } ?: context.dp(88)
                allCards.forEach { card ->
                    card.layoutParams = card.layoutParams.apply { height = uniformHeight }
                }
            }
            if (focusedTag != null) grid.findViewWithTag<View>(focusedTag)?.requestFocus()
        }
    }

    private fun addCardRows(
        grid: LinearLayout,
        cards: List<SchemeCard>,
        columns: Int,
        enabled: Boolean,
        allCards: MutableList<MaterialCardView>,
    ) {
        cards.chunked(columns).forEach { row ->
            grid.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                row.forEachIndexed { index, item ->
                    val card = makeSchemeCard(item, enabled)
                    allCards += card
                    addView(card, LinearLayout.LayoutParams(0, -2, 1f).apply {
                        if (index < row.lastIndex) marginEnd = context.dp(8)
                        bottomMargin = context.dp(8)
                    })
                }
                if (row.size < columns) addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun makeSchemeCard(item: SchemeCard, enabled: Boolean) = MaterialCardView(context).apply {
        tag = "scheme:${item.key}"
        radius = context.dp(18).toFloat()
        cardElevation = 0f
        strokeWidth = context.dp(if (item.selected) 2 else 1)
        strokeColor = context.settingsColor(if (item.selected) android.R.attr.colorAccent
            else com.google.android.material.R.attr.colorOutlineVariant)
        setCardBackgroundColor(context.settingsColor(if (item.selected)
            com.google.android.material.R.attr.colorSecondaryContainer
            else com.google.android.material.R.attr.colorSurfaceContainerHigh))
        isSelected = item.selected
        isEnabled = enabled
        isFocusable = true
        alpha = if (enabled) 1f else .55f
        ViewCompat.setStateDescription(this, if (item.selected) context.getString(R.string.ui_selected) else null)
        contentDescription = "${item.title}, ${context.getString(item.encoding)}"
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(TextView(context).apply {
                    text = item.title
                    textSize = 15f
                    setTextColor(context.settingsColor(if (item.selected)
                        com.google.android.material.R.attr.colorOnSecondaryContainer
                        else com.google.android.material.R.attr.colorOnSurface))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                if (item.selected) addView(TextView(context).apply {
                    text = "✓"
                    textSize = 18f
                    setTextColor(context.settingsColor(com.google.android.material.R.attr.colorOnSecondaryContainer))
                    contentDescription = context.getString(R.string.ui_selected)
                })
            })
            addView(TextView(context).apply {
                text = context.getString(item.encoding)
                textSize = 12f
                setTextColor(context.settingsColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
                val fill = context.settingsColor(if (item.selected)
                    com.google.android.material.R.attr.colorSecondaryContainer
                    else com.google.android.material.R.attr.colorSurfaceContainerHighest)
                background = GradientDrawable().apply {
                    setColor(fill)
                    cornerRadius = context.dp(9).toFloat()
                }
                setPadding(context.dp(8), context.dp(3), context.dp(8), context.dp(3))
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = context.dp(6) }
            })
        })
        setOnClickListener { if (enabled && !item.selected) requestSchema(item.schema) }
    }

    fun dispose() {
        currentLabel = null
        statusLabel = null
        modeFallback = null
        retryButton = null
        modeRecycler = null
        modeLayout = null
        lastAlignedKey = null
        grid = null
        pendingSchema = null
        shownState = null
        columns = 0
        lastGridWidth = 0
        header.clear()
        cards.clear()
    }

    private inner class ModeAdapter : RecyclerView.Adapter<ModeHolder>() {
        private var modes = emptyList<Mode>()
        private var selected: String? = null
        private var itemWidth = 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ModeHolder {
            val card = MaterialCardView(context).apply {
                radius = context.dp(20).toFloat()
                cardElevation = 0f
                strokeWidth = 0
                isFocusable = true
            }
            return ModeHolder(card)
        }

        override fun onBindViewHolder(holder: ModeHolder, position: Int) {
            val mode = modes[position]
            val checked = mode.schema == selected
            holder.card.apply {
                tag = "scheme-mode:${mode.schema}"
                isSelected = checked
                isEnabled = modeInputEnabled()
                strokeColor = context.settingsColor(com.google.android.material.R.attr.colorOutlineVariant)
                setCardBackgroundColor(context.settingsColor(com.google.android.material.R.attr.colorSurfaceContainerHighest))
                contentDescription = context.getString(mode.title)
                ViewCompat.setStateDescription(this, if (checked) context.getString(R.string.ui_selected) else null)
                setOnClickListener {
                    if (!modeInputEnabled()) return@setOnClickListener
                    val index = holder.bindingAdapterPosition
                    if (index == RecyclerView.NO_POSITION) return@setOnClickListener
                    modeRecycler?.smoothScrollToPosition(index)
                    requestSchema(mode.schema)
                }
                removeAllViews()
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = android.view.Gravity.CENTER
                    setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
                    addView(KeyboardModeThumbnail(context, mode.schema), LinearLayout.LayoutParams(-1, 0, 1f))
                    addView(MaterialButton(context, null, if (checked)
                        com.google.android.material.R.attr.materialButtonStyle
                        else com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                        tag = "scheme-mode-pill:${mode.schema}"
                        text = if (checked) "✓  ${context.getString(mode.title)}" else context.getString(mode.title)
                        isCheckable = true
                        isChecked = checked
                        minimumHeight = context.dp(40)
                        insetTop = 0
                        insetBottom = 0
                        setPadding(context.dp(12), 0, context.dp(12), 0)
                        setOnClickListener {
                            if (!modeInputEnabled()) return@setOnClickListener
                            val index = holder.bindingAdapterPosition
                            if (index == RecyclerView.NO_POSITION) return@setOnClickListener
                            modeRecycler?.smoothScrollToPosition(index)
                            requestSchema(mode.schema)
                        }
                    }, LinearLayout.LayoutParams(-2, context.dp(40)).apply { topMargin = context.dp(6) })
                }, FrameLayout.LayoutParams(-1, -1))
                setOnClickListener {
                    if (modeInputEnabled()) {
                        val index = holder.bindingAdapterPosition
                        if (index != RecyclerView.NO_POSITION) {
                            modeRecycler?.smoothScrollToPosition(index)
                            requestSchema(mode.schema)
                        }
                    }
                }
            }
            holder.card.layoutParams = RecyclerView.LayoutParams(
                if (itemWidth > 0) itemWidth else context.dp(156), context.dp(160)).apply {
                marginEnd = context.dp(8)
            }
        }

        override fun getItemCount() = modes.size

        fun modeAt(position: Int) = modes.getOrNull(position)

        fun setItemWidth(width: Int) {
            if (width <= 0 || width == itemWidth) return
            itemWidth = width
            notifyDataSetChanged()
        }

        fun submit(next: List<Mode>, selectedSchema: String?) {
            if (modes == next && selected == selectedSchema) return
            val modesChanged = modes != next
            modes = next
            selected = selectedSchema
            if (modesChanged) notifyDataSetChanged() else notifyItemRangeChanged(0, modes.size)
        }
    }

    private class ModeHolder(val card: MaterialCardView) : RecyclerView.ViewHolder(card)

    private fun roundedSurface(colorAttr: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(context.settingsColor(colorAttr))
        cornerRadius = context.dp(radiusDp).toFloat()
    }

    private class KeyboardModeThumbnail(context: Context, private val schema: String) : View(context) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = context.settingsColor(androidx.appcompat.R.attr.colorPrimary)
        }
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = context.settingsColor(com.google.android.material.R.attr.colorOnSurfaceVariant)
            style = Paint.Style.STROKE
            strokeWidth = context.dp(1).toFloat()
        }
        private val keyFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = context.settingsColor(com.google.android.material.R.attr.colorSurfaceContainerHigh)
        }
        private val rows = when {
            schema.endsWith("_9") -> listOf(3, 3, 3)
            schema.endsWith("_14") -> listOf(4, 5, 5)
            else -> listOf(10, 9, 7)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val area = RectF(paddingLeft.toFloat(), paddingTop.toFloat(),
                (width - paddingRight).toFloat(), (height - paddingBottom).toFloat())
            val gap = context.dp(3).toFloat()
            val keyHeight = ((area.height() - gap * (rows.size - 1)) / rows.size).coerceAtLeast(1f)
            rows.forEachIndexed { rowIndex, count ->
                val keyWidth = (area.width() - gap * (count - 1)) / count
                val rowWidth = keyWidth * count + gap * (count - 1)
                val left = area.left + (area.width() - rowWidth) / 2f
                repeat(count) { column ->
                    val top = area.top + rowIndex * (keyHeight + gap)
                    val rect = RectF(left + column * (keyWidth + gap), top,
                        left + column * (keyWidth + gap) + keyWidth, top + keyHeight)
                    canvas.drawRoundRect(rect, context.dp(3).toFloat(), context.dp(3).toFloat(), keyFill)
                    canvas.drawRoundRect(rect, context.dp(3).toFloat(), context.dp(3).toFloat(), ink)
                    if (rowIndex == 0 && column == 0) canvas.drawCircle(rect.centerX(), rect.centerY(),
                        context.dp(2).toFloat(), fill)
                }
            }
        }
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
