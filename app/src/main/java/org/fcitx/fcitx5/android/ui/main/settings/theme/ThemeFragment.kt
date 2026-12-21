/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.theme

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.Keep
import androidx.appcompat.app.AlertDialog
import androidx.core.view.updateLayoutParams
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ConcatAdapter
import org.fcitx.fcitx5.android.utils.applyNavBarInsetsBottomPadding
import androidx.core.view.isVisible
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeBundleArchive
import org.fcitx.fcitx5.android.data.theme.ThemeFamily
import org.fcitx.fcitx5.android.data.theme.ThemeFilesManager
import org.fcitx.fcitx5.android.data.theme.ThemeKits
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.candidates.candidateSurface
import org.fcitx.fcitx5.android.input.font.ShellFonts
import org.fcitx.fcitx5.android.ui.common.WrappingActionRow
import org.fcitx.fcitx5.android.ui.common.withLoadingDialog
import org.fcitx.fcitx5.android.ui.main.withSettingsPage
import org.fcitx.fcitx5.android.utils.importErrorDialog
import org.fcitx.fcitx5.android.utils.isDarkMode
import org.fcitx.fcitx5.android.utils.queryFileName
import org.fcitx.fcitx5.android.utils.settingsColor
import org.fcitx.fcitx5.android.utils.toast
import splitties.dimensions.dp
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.wrapContent
import org.fcitx.fcitx5.android.ui.main.settings.theme.CustomThemeActivity.EditorInput

class ThemeFragment : Fragment() {

    private var libraryList: RecyclerView? = null
    private var userAdapter: ThemeFamilyAdapter? = null
    private var appearanceButtons: List<MaterialButton> = emptyList()
    private var previewExpanded = false
    private var sectionJob: kotlinx.coroutines.Job? = null
    private var previewUi: KeyboardPreviewUi? = null
    private var activeThemeLabel: TextView? = null
    private var sunButton: ImageView? = null
    private var moonButton: ImageView? = null

    private var horizontalAdapter: ThemeFamilyAdapter? = null
    private var allThemesDialog: AlertDialog? = null
    private var allThemesGridAdapter: ThemeFamilyAdapter? = null

    private var previewDarkMode: Boolean = false
    private var beingExported: Theme.Custom? = null
    private var beingExportedDark: Theme.Custom? = null
    private var exportAsFullBundle: Boolean = false

    private lateinit var customEditorLauncher: ActivityResultLauncher<EditorInput?>
    private lateinit var monetEditorLauncher: ActivityResultLauncher<Theme.Monet>
    private lateinit var importLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var exportLauncher: ActivityResultLauncher<String>
    private lateinit var exportBundleLauncher: ActivityResultLauncher<String>
    private lateinit var shareImportManager: ThemeShareImportManager

    @Keep
    private val onThemeChangeListener = ThemeManager.OnThemeChangeListener {
        viewLifecycleOwner.lifecycleScope.launch {
            refreshPreviewAndSelection()
        }
    }

    @Keep
    private val onThemeListChangeListener = ThemeManager.OnThemeListChangeListener {
        viewLifecycleOwner.lifecycleScope.launch {
            refreshFamilies()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // An upgraded process may restore the old embedded style fragment.
        childFragmentManager.fragments.filterIsInstance<ThemeSettingsFragment>().forEach {
            childFragmentManager.beginTransaction().remove(it).commitNow()
        }
        previewExpanded = savedInstanceState?.getBoolean("preview_expanded") ?: false
        previewDarkMode = savedInstanceState?.getBoolean(STATE_PREVIEW_DARK)
            ?: if (ThemeManager.prefs.followSystemDayNightTheme.getValue()) {
                resources.configuration.isDarkMode()
            } else {
                ThemeManager.prefs.fixedDarkMode.getValue()
            }
        // The system file picker can outlive this instance (rotation). The themes it will write
        // are resolved by name again, so an export does not silently produce nothing.
        savedInstanceState?.let { state ->
            beingExported = state.getString(STATE_EXPORT_LIGHT)?.let { ThemeManager.getTheme(it) as? Theme.Custom }
            beingExportedDark = state.getString(STATE_EXPORT_DARK)?.let { ThemeManager.getTheme(it) as? Theme.Custom }
        }

        shareImportManager = ThemeShareImportManager(
            fragment = this,
            previewViewProvider = {
                view?.findViewWithTag("theme_preview_capture")
            }
        ) { _, theme, migrated ->
            onThemeImported(theme, migrated)
        }

        customEditorLauncher = registerForActivityResult(CustomThemeActivity.Contract()) { result ->
            if (result == null) return@registerForActivityResult
            refreshFamilies()
        }

        monetEditorLauncher = registerForActivityResult(MonetThemeEditorActivity.Contract()) { result ->
            if (result == null) return@registerForActivityResult
            // refreshFamilies() touches views, so the refresh must not outlive the view.
            viewLifecycleOwner.lifecycleScope.launch {
                ThemeManager.refreshThemes()
                refreshFamilies()
            }
        }

        importLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) importThemes(uris.distinct())
        }

        exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            if (uri != null) writeExportedThemeToUri(uri, fullBundle = false)
        }
        exportBundleLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
            if (uri != null) writeExportedThemeToUri(uri, fullBundle = true)
        }
    }

    private fun importThemes(uris: List<Uri>) {
        val ctx = requireContext()
        val resolver = ctx.contentResolver
        viewLifecycleOwner.lifecycleScope.withLoadingDialog(ctx) {
            val (successes, failures) = withContext(Dispatchers.IO) {
                val successes = mutableListOf<String>()
                val failures = mutableListOf<String>()
                val reservedNames = mutableSetOf<String>()
                for (uri in uris) {
                    var name = uri.lastPathSegment.orEmpty()
                    try {
                        val displayName = resolver.queryFileName(uri)
                        name = displayName ?: name
                        val ext = displayName.orEmpty().substringAfterLast('.', "").lowercase()
                        require(ext.isEmpty() || ext == "zip" || ext == ThemeBundleArchive.FILE_EXTENSION) {
                            ctx.getString(R.string.exception_theme_filename, name)
                        }
                        val bytes = resolver.openInputStream(uri)?.use(ThemeBundleArchive::readArchive)
                            ?: error(ctx.getString(R.string.theme_import_file_unreadable))
                        val message = if (ThemeBundleArchive.containsBundleManifest(bytes)) {
                            val imported = ThemeBundleArchive.importBundle(bytes, reservedNames).getOrThrow()
                            reservedNames += imported.themes.map { it.name }
                            ctx.getString(R.string.theme_bundle_imported, imported.themes.first().name)
                        } else {
                            val (_, theme, migrated) = ThemeFilesManager.importTheme(bytes, reservedNames = reservedNames).getOrThrow()
                            reservedNames += theme.name
                            ctx.getString(if (migrated) R.string.theme_migrated else R.string.theme_zip_imported, theme.name)
                        }
                        successes += message
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failures += ctx.getString(R.string.theme_file_operation_error, name, e.localizedMessage ?: e.toString())
                    }
                }
                successes to failures
            }
            // A bundle can write resources before a later entry fails validation.
            ThemeManager.refreshThemes()
            refreshFamilies()
            val summary = ctx.getString(R.string.theme_batch_import_summary, successes.size, failures.size)
            when {
                failures.isNotEmpty() -> {
                    val details = failures.joinToString("\n")
                    ctx.importErrorDialog(if (uris.size == 1) details else "$summary\n\n$details")
                }
                uris.size == 1 -> ctx.toast(successes.single())
                else -> ctx.toast(summary)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("preview_expanded", previewExpanded)
        outState.putBoolean(STATE_PREVIEW_DARK, previewDarkMode)
        outState.putString(STATE_EXPORT_LIGHT, beingExported?.name)
        outState.putString(STATE_EXPORT_DARK, beingExportedDark?.name)
    }

    private fun fitPreviewWithin(maxWidth: Int, maxHeight: Int) {
        val ui = previewUi ?: return
        ui.setSizeScale(1f)
        val width = ui.intrinsicWidth
        val height = ui.intrinsicHeight
        if (width <= 0 || height <= 0 || maxWidth <= 0 || maxHeight <= 0) return
        ui.setSizeScale(minOf(maxWidth.toFloat() / width, maxHeight.toFloat() / height, 1f))
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = with(requireContext()) {
        val initialFamily = ThemeManager.activeThemeFamily()
        val initialTheme = initialFamily.themeFor(previewDarkMode)

        val previewUi = KeyboardPreviewUi(this, initialTheme)
            .also { this@ThemeFragment.previewUi = it }

        val previewClip = MaterialCardView(this).apply {
            radius = dp(12).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(Color.TRANSPARENT)
            addView(previewUi.root, FrameLayout.LayoutParams(matchParent, wrapContent))
        }

        val activeLabel = TextView(this).apply {
            textSize = 13.5f
            setTextColor(settingsColor(com.google.android.material.R.attr.colorOnSurface))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }.also { activeThemeLabel = it }

        val sunBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_baseline_light_mode_24)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(12), dp(6), dp(12), dp(6))
            contentDescription = getString(R.string.light_mode_theme)
            setOnClickListener { setPreviewMode(dark = false, userTapped = true) }
        }.also { sunButton = it }

        val moonBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_baseline_dark_mode_24)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(12), dp(6), dp(12), dp(6))
            contentDescription = getString(R.string.dark_mode_theme)
            setOnClickListener { setPreviewMode(dark = true, userTapped = true) }
        }.also { moonButton = it }

        val togglePill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(settingsColor(com.google.android.material.R.attr.colorSurfaceContainerHigh))
            }
            addView(sunBtn, LinearLayout.LayoutParams(dp(44), dp(32)))
            addView(moonBtn, LinearLayout.LayoutParams(dp(44), dp(32)))
        }

        val previewFooter = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(10), dp(2), dp(2))
            addView(activeLabel, LinearLayout.LayoutParams(0, wrapContent, 1f).apply {
                marginEnd = dp(8)
            })
            addView(togglePill, LinearLayout.LayoutParams(wrapContent, wrapContent))
        }

        val previewCard = MaterialCardView(this).apply {
            tag = "theme_preview_capture"
            radius = dp(18).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(settingsColor(com.google.android.material.R.attr.colorSurfaceContainerHigh))
            val inner = LinearLayout(this@with).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(12), dp(12), dp(12))
                addView(previewClip, LinearLayout.LayoutParams(matchParent, wrapContent))
                addView(previewFooter, LinearLayout.LayoutParams(matchParent, wrapContent))
            }
            addView(inner, FrameLayout.LayoutParams(matchParent, wrapContent))
        }

        previewCard.isVisible = previewExpanded
        val previewButton = themeActionButton(R.string.ui_theme_preview, R.drawable.ic_baseline_keyboard_24) {
            previewExpanded = !previewExpanded
            previewCard.isVisible = previewExpanded
            previewButtonState(previewExpanded)
        }
        previewButton.tag = "theme_preview_toggle"
        androidx.core.view.ViewCompat.setStateDescription(previewButton, getString(if (previewExpanded) R.string.ui_expanded else R.string.ui_collapsed))
        val current = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(activeLabel.apply { (parent as? ViewGroup)?.removeView(this); maxLines = Int.MAX_VALUE },
                LinearLayout.LayoutParams(0, wrapContent, 1f))
            addView(previewButton)
        }
        // The footer's switches only change the preview; actual appearance has its own row.
        previewFooter.addView(TextView(this).apply {
            setText(R.string.ui_preview_only); textSize = 14f
            setTextColor(settingsColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
        }, 0, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sunBtn.minimumHeight = dp(48)
        moonBtn.minimumHeight = dp(48)
        sunBtn.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        moonBtn.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))

        fun heading(title: Int) = TextView(this).apply {
            setText(title); textSize = 14f
            setTextColor(settingsColor(android.R.attr.colorAccent))
            setPadding(0, dp(24), 0, dp(12))
        }
        val appearance = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        appearanceButtons = listOf(R.string.ui_follow_system, R.string.theme_fixed_light, R.string.theme_fixed_dark)
            .mapIndexed { index, label ->
                MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    setText(label); minHeight = dp(48); isCheckable = true
                    insetTop = 0; insetBottom = 0
                    setPadding(dp(4), dp(8), dp(4), dp(8))
                    setOnClickListener {
                        val followsSystem = index == 0
                        if (!followsSystem) ThemeManager.prefs.fixedDarkMode.setValue(index == 2)
                        ThemeManager.applyFollowSystemChange(followsSystem)
                        // The old SwitchPreference persisted this after its change listener.
                        ThemeManager.prefs.followSystemDayNightTheme.setValue(followsSystem)
                        refreshPreviewAndSelection()
                    }
                    appearance.addView(this, LinearLayout.LayoutParams(0, wrapContent, 1f).apply {
                        marginEnd = if (index < 2) dp(4) else 0
                    })
                }
            }
        appearance.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val vertical = right - left < dp((280 * resources.configuration.fontScale).toInt())
            val orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            if (appearance.orientation != orientation) {
                appearance.orientation = orientation
                appearanceButtons.forEachIndexed { index, button ->
                    button.layoutParams = LinearLayout.LayoutParams(if (vertical) ViewGroup.LayoutParams.MATCH_PARENT else 0, ViewGroup.LayoutParams.WRAP_CONTENT,
                        if (vertical) 0f else 1f).apply { marginEnd = if (!vertical && index < 2) dp(4) else 0 }
                }
            }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(current)
            addView(previewCard)
            addView(heading(R.string.ui_keyboard_appearance))
            addView(appearance)
            addView(heading(R.string.ui_my_themes))
        }
        val mine = ThemeFamilyAdapter(false, ::onFamilySelected, { family, _ -> showFamilyMenu(family) }).apply {
                stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT
            }
            .also { userAdapter = it }
        val presets = ThemeFamilyAdapter(false, ::onFamilySelected, { family, _ -> showFamilyMenu(family) }).apply {
                stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT
            }
            .also { horizontalAdapter = it }
        val add = themeActionButton(R.string.new_theme, R.drawable.ic_baseline_plus_24) { showAddThemeDialog() }.apply {
            minimumHeight = dp(144)
            cornerRadius = dp(20)
        }
        val actions = WrappingActionRow(this).apply {
            gravity = Gravity.END
            addView(themeActionButton(R.string.import_from_file, R.drawable.ic_baseline_plus_24) {
                importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
            })
            addView(themeActionButton(R.string.ui_theme_manage, R.drawable.ic_baseline_more_horiz_24) {
                MaterialAlertDialogBuilder(this@with).setItems(arrayOf(
                    getString(R.string.theme_all_skins), getString(R.string.ui_theme_pair), getString(R.string.share)
                )) { _, which -> when (which) {
                    0 -> showAllThemesDialog()
                    1 -> showPairDialog()
                    2 -> shareImportManager.showMenu(view)
                } }.show()
            })
        }
        val style = themeActionButton(R.string.keyboard_style, R.drawable.ic_baseline_tune_24) {
            navigateWithAnim(SettingsRoute.KeyboardStyle)
        }
        val topAdapter = ThemeLibraryViewAdapter(top)
        val addAdapter = ThemeLibraryViewAdapter(add)
        val actionsAdapter = ThemeLibraryViewAdapter(actions)
        val headingAdapter = ThemeLibraryViewAdapter(heading(R.string.ui_builtin_themes))
        val styleAdapter = ThemeLibraryViewAdapter(style)
        val combined = ConcatAdapter(topAdapter, addAdapter, mine, actionsAdapter, headingAdapter, presets, styleAdapter)
        val grid = GridLayoutManager(this, 2).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    val adapter = combined.getWrappedAdapterAndPosition(position).first
                    return if (adapter === mine || adapter === presets || adapter === addAdapter) 1 else spanCount
                }
            }
        }
        val list = RecyclerView(this).apply {
            id = R.id.theme_library_list
            layoutManager = grid
            itemAnimator = null
            adapter = combined
            applyNavBarInsetsBottomPadding()
            clipToPadding = false
            setPadding(dp(10), dp(8), dp(10), dp(24))
            addItemDecoration(object : RecyclerView.ItemDecoration() {
                override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                    outRect.set(dp(6), 0, dp(6), dp(12))
                }
            })
            addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
                val minCard = dp((116 * resources.configuration.fontScale.coerceAtLeast(1f)).toInt())
                val spans = ((right - left - dp(20)) / minCard).coerceIn(1, 6)
                if (grid.spanCount != spans) grid.spanCount = spans
                v.post {
                    if (v.isAttachedToWindow) fitPreviewWithin((v.width - dp(56)).coerceAtLeast(1),
                        dp((resources.configuration.screenHeightDp * 0.42f).toInt()))
                }
            }
        }.also { libraryList = it }
        refreshPreviewAndSelection()
        withSettingsPage(list)
    }

    private fun previewButtonState(expanded: Boolean) {
        view?.findViewWithTag<View>("theme_preview_toggle")?.let {
            androidx.core.view.ViewCompat.setStateDescription(it, getString(if (expanded) R.string.ui_expanded else R.string.ui_collapsed))
        }
    }

    private fun themeActionButton(label: Int, icon: Int, onClick: () -> Unit) =
        MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            val ctx = requireContext()
            setText(label)
            setIconResource(icon)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconPadding = dp(6)
            iconSize = dp(18)
            cornerRadius = dp(12)
            insetTop = 0
            insetBottom = 0
            minimumHeight = dp(48)
            minHeight = dp(48)
            textSize = 13.5f
            backgroundTintList = ColorStateList.valueOf(ctx.settingsColor(com.google.android.material.R.attr.colorSurfaceContainerHigh))
            strokeColor = ColorStateList.valueOf(ctx.settingsColor(com.google.android.material.R.attr.colorOutlineVariant))
            strokeWidth = dp(1)
            setTextColor(ctx.settingsColor(com.google.android.material.R.attr.colorOnSurface))
            iconTint = ColorStateList.valueOf(ctx.settingsColor(android.R.attr.colorAccent))
            setOnClickListener { onClick() }
        }

    private fun setPreviewMode(dark: Boolean, userTapped: Boolean) {
        previewDarkMode = dark
        updateToggleVisuals()
        val family = ThemeManager.activeThemeFamily()
        if (userTapped && !family.isDualMode) {
            val onlyLabel = if (family.light != null) "浅色" else "深色"
            val missingLabel = if (family.light != null) "深色" else "浅色"
            requireContext().toast("当前主题仅含${onlyLabel}版本，点卡片右上角 ⋮ 可添加${missingLabel}版")
        }
        previewUi?.setTheme(family.themeFor(previewDarkMode))
    }

    private fun updateToggleVisuals() {
        val ctx = context ?: return
        val accent = ctx.settingsColor(android.R.attr.colorAccent)
        val muted = ctx.settingsColor(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val activeBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = ctx.dp(15).toFloat()
            setColor(ctx.settingsColor(com.google.android.material.R.attr.colorSurfaceContainerHigh))
        }
        sunButton?.apply {
            background = if (!previewDarkMode) activeBg else null
            imageTintList = ColorStateList.valueOf(if (!previewDarkMode) accent else muted)
        }
        moonButton?.apply {
            background = if (previewDarkMode) activeBg else null
            imageTintList = ColorStateList.valueOf(if (previewDarkMode) accent else muted)
        }
    }

    private fun refreshFamilies() {
        val owner = viewLifecycleOwnerLiveData.value ?: return
        val ctx = context ?: return
        sectionJob?.cancel()
        sectionJob = owner.lifecycleScope.launch {
            val families = ThemeManager.getAllThemeFamilies()
            val sections = withContext(Dispatchers.IO) { ThemeLibrarySections.load(ctx, families) }
            val active = ThemeManager.activeThemeFamily(families)
            userAdapter?.submit(sections.mine, active.id)
            horizontalAdapter?.submit(sections.presets, active.id)
            userAdapter?.stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.ALLOW
            horizontalAdapter?.stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.ALLOW
            allThemesGridAdapter?.submit(families, active.id)
            refreshPreviewAndSelection(active)
        }
    }

    private fun refreshPreviewAndSelection(familyOverride: ThemeFamily? = null) {
        val family = familyOverride ?: ThemeManager.activeThemeFamily()
        val prefs = ThemeManager.prefs
        val appearance = if (prefs.followSystemDayNightTheme.getValue()) 0 else if (prefs.fixedDarkMode.getValue()) 2 else 1
        appearanceButtons.forEachIndexed { index, button -> button.isChecked = index == appearance }
        activeThemeLabel?.text = getString(R.string.ui_theme_active, family.displayName)
        userAdapter?.updateActive(family.id)
        horizontalAdapter?.updateActive(family.id)
        allThemesGridAdapter?.updateActive(family.id)
        previewUi?.setTheme(family.themeFor(previewDarkMode))
        updateToggleVisuals()
    }

    private fun onFamilySelected(family: ThemeFamily) {

        ThemeManager.selectThemeFamily(family)
        refreshPreviewAndSelection()
    }

    private fun showAllThemesDialog() {
        val ctx = requireContext()
        allThemesDialog?.dismiss()
        val families = ThemeManager.getAllThemeFamilies()
        val active = ThemeManager.activeThemeFamily(families)
        var selection: Set<String>? = null
        lateinit var dialog: AlertDialog

        fun updateSelection(ids: Set<String>?) {
            selection = ids
            val current = ThemeManager.getAllThemeFamilies()
            val eligible = current.filter { it.deletableThemes.isNotEmpty() }.mapTo(mutableSetOf()) { it.id }
            allThemesGridAdapter?.updateDeletionSelection(ids)
            dialog.setTitle(
                if (ids == null) getString(R.string.theme_all_skins_count, current.size)
                else getString(R.string.theme_batch_delete_count, ids.size)
            )
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).apply {
                setText(when {
                    ids == null -> R.string.new_theme
                    ids == eligible -> R.string.theme_batch_clear_selection
                    else -> R.string.theme_batch_select_all
                })
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).apply {
                setText(if (ids == null) R.string.theme_library_batch_delete else android.R.string.cancel)
                isEnabled = ids != null || eligible.isNotEmpty()
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                setText(if (ids == null) android.R.string.ok else R.string.delete)
                isEnabled = ids == null || ids.isNotEmpty()
            }
        }

        val gridAdapter = ThemeFamilyAdapter(
            horizontal = false,
            onSelect = { family ->
                val ids = selection
                if (ids == null) {
                    onFamilySelected(family)
                    dialog.dismiss()
                } else if (family.deletableThemes.isNotEmpty()) {
                    updateSelection(if (family.id in ids) ids - family.id else ids + family.id)
                }
            },
            onMore = { family, _ -> showFamilyMenu(family) }
        ).also {
            it.submit(families, active.id)
            allThemesGridAdapter = it
        }

        val recycler = RecyclerView(ctx).apply {
            layoutManager = GridLayoutManager(ctx, 2)
            adapter = gridAdapter
            clipToPadding = false
            setPadding(ctx.dp(14), ctx.dp(10), ctx.dp(14), ctx.dp(14))
            addItemDecoration(object : RecyclerView.ItemDecoration() {
                override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                    val pos = parent.getChildAdapterPosition(view)
                    val col = pos % 2
                    val half = ctx.dp(6)
                    outRect.left = if (col == 0) 0 else half
                    outRect.right = if (col == 1) 0 else half
                    outRect.bottom = ctx.dp(14)
                }
            })
        }

        dialog = MaterialAlertDialogBuilder(ctx, R.style.ThemeOverlay_FcitxSettings_ThemeLibrary)
            .setBackgroundInsetTop(ctx.dp(16))
            .setBackgroundInsetBottom(ctx.dp(16))
            .setTitle(R.string.theme_all_skins)
            .setView(recycler)
            .setNeutralButton(R.string.new_theme, null)
            .setNegativeButton(R.string.theme_library_batch_delete, null)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener {
                if (allThemesDialog === dialog) {
                    allThemesDialog = null
                    allThemesGridAdapter = null
                }
            }
            .show()
        allThemesDialog = dialog
        for (action in listOf(AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE)) {
            dialog.getButton(action).updateLayoutParams<LinearLayout.LayoutParams> {
                width = 0
                weight = 1f
            }
        }
        updateSelection(null)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val ids = selection
            if (ids == null) {
                dialog.dismiss()
                showAddThemeDialog()
            } else {
                val all = ThemeManager.getAllThemeFamilies().filter { it.deletableThemes.isNotEmpty() }
                    .mapTo(mutableSetOf()) { it.id }
                updateSelection(if (ids == all) emptySet() else all)
            }
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            updateSelection(if (selection == null) emptySet() else null)
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val ids = selection
            if (ids == null) dialog.dismiss()
            else {
                val selectedFamilies = ThemeManager.getAllThemeFamilies()
                    .filter { it.id in ids && it.deletableThemes.isNotEmpty() }
                confirmBatchDelete(selectedFamilies) { updateSelection(null) }
            }
        }
    }

    private fun confirmBatchDelete(families: List<ThemeFamily>, onDeleted: () -> Unit) {
        if (families.isEmpty()) return
        val ctx = requireContext()
        val names = families.flatMap { family -> family.deletableThemes }.mapTo(mutableSetOf()) { it.name }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.theme_batch_delete)
            .setMessage(getString(R.string.theme_batch_delete_confirm_message, names.size))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                viewLifecycleOwner.lifecycleScope.withLoadingDialog(ctx) {
                    val failures = ThemeManager.deleteCustomThemes(names)
                    onDeleted()
                    refreshFamilies()
                    if (failures.isEmpty()) {
                        ctx.toast(getString(R.string.theme_batch_delete_done, families.size))
                    } else {
                        showThemeDeleteFailures(failures)
                    }
                }
            }
            .show()
    }

    private fun showThemeDeleteFailures(failures: Map<String, Throwable>) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.theme_batch_delete_failed)
            .setMessage(failures.entries.joinToString("\n") { (name, error) ->
                getString(R.string.theme_file_operation_error, name, error.localizedMessage ?: error.toString())
            })
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showFamilyMenu(family: ThemeFamily) {
        val ctx = requireContext()
        val options = mutableListOf<Pair<String, () -> Unit>>()

        val lightCustom = family.light as? Theme.Custom
        val darkCustom = family.dark as? Theme.Custom
        val lightMonet = family.light as? Theme.Monet
        val darkMonet = family.dark as? Theme.Monet

        ThemeKits.kitOf(family.primaryTheme)?.let { kit ->
            options += "使用配套布局「${kit.layoutProfile}」" to {
                ThemeKits.applyLayout(kit)
                onFamilySelected(family)
            }
        }
        when {
            lightMonet != null || darkMonet != null -> {
                lightMonet?.let { m ->
                    options += "编辑莫奈浅色" to { monetEditorLauncher.launch(m) }
                }
                darkMonet?.let { m ->
                    options += "编辑莫奈深色" to { monetEditorLauncher.launch(m) }
                }
            }
            lightCustom != null || darkCustom != null -> {
                if (lightCustom != null && darkCustom != null) {
                    options += "编辑浅色版「${lightCustom.name}」" to { customEditorLauncher.launch(EditorInput.Existing(lightCustom)) }
                    options += "编辑深色版「${darkCustom.name}」" to { customEditorLauncher.launch(EditorInput.Existing(darkCustom)) }
                    if (family.isPairGenerated) {
                        options += "解散皮肤对" to { confirmDissolvePair(family) }
                    }
                } else {
                    val only = lightCustom ?: darkCustom!!
                    options += "编辑主题「${only.name}」" to { customEditorLauncher.launch(EditorInput.Existing(only)) }
                    val addTitle = if (only.isDark) "添加浅色版" else "添加深色版"
                    options += addTitle to {
                        viewLifecycleOwner.lifecycleScope.launch {
                            try {
                                customEditorLauncher.launch(EditorInput.Draft(ThemeManager.createCounterpartDraft(only)))
                            } catch (error: IllegalArgumentException) {
                                ctx.toast(error)
                            }
                        }
                    }
                }
                if (!family.isDualMode || (lightCustom != null && darkCustom != null)) {
                    val title = if (family.isDualMode) "重命名亮/暗两套主题" else "重命名主题"
                    options += title to { askRenameFamily(family) }
                }
                options += "导出主题" to { showExportDialog(family, lightCustom, darkCustom) }
                val deleteTitle = if (lightCustom != null && darkCustom != null) "删除亮/暗两套主题" else "删除主题"
                options += deleteTitle to { confirmDeleteFamily(family) }
            }
            else -> {
                options += "基于此内置皮肤创建自定义" to {
                    val base = family.themeFor(previewDarkMode)
                    openCopyDraft(base)
                }
            }
        }

        if (options.isEmpty()) return
        MaterialAlertDialogBuilder(ctx)
            .setTitle(family.displayName)
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteFamily(family: ThemeFamily) {
        val ctx = requireContext()
        val targets = family.deletableThemes
        if (targets.isEmpty()) return
        MaterialAlertDialogBuilder(ctx)
            .setTitle("删除主题")
            .setMessage("确定删除「${family.displayName}」吗？")
            .setPositiveButton(R.string.delete) { _, _ ->
                targets.forEach { ThemeManager.deleteTheme(it.name) }
                refreshFamilies()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 把配对的亮/暗副本拆成两个独立皮肤留在列表里，不再删除。 */
    private fun confirmDissolvePair(family: ThemeFamily) {
        val ctx = requireContext()
        MaterialAlertDialogBuilder(ctx)
            .setTitle("解散皮肤对")
            .setMessage("确定解散「${family.displayName}」吗？亮/暗两块会保留为两个独立皮肤，配色内容不变。")
            .setPositiveButton("解散") { _, _ ->
                viewLifecycleOwner.lifecycleScope.withLoadingDialog(ctx) {
                    ThemeManager.dissolveThemePair(family)
                        .onSuccess { names ->
                            ctx.toast("已解散，生成独立皮肤：${names.joinToString(" / ")}")
                        }
                        .onFailure { error ->
                            ctx.toast("解散皮肤对失败：${error.localizedMessage ?: error}")
                        }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 重命名皮肤：双模皮肤会把亮/暗两块一起改名，仍保持为一个双模皮肤。 */
    private fun askRenameFamily(family: ThemeFamily) {
        val ctx = requireContext()
        val initial = if (family.isDualMode && family.light is Theme.Custom) {
            ThemeFamily.parseBase(family.light).first
        } else {
            family.displayName
        }
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = "输入新的皮肤名称"
            setText(initial)
            setSelection(text.length)
        }
        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle("重命名皮肤")
            .setMessage(
                if (family.isDualMode) "亮色和深色两块会一起改名，仍然合并为一个双模皮肤。"
                else "只修改名称，配色内容不变。"
            )
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        val saveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        saveButton.setOnClickListener {
            val name = input.text.toString().trim()
            if (name.isEmpty()) {
                input.error = "名称不能为空"
                return@setOnClickListener
            }
            input.error = null
            saveButton.isEnabled = false
            input.isEnabled = false
            viewLifecycleOwner.lifecycleScope.withLoadingDialog(ctx) {
                try {
                    val names = ThemeManager.renameThemeFamily(family, name).getOrThrow()
                    dialog.dismiss()
                    ctx.toast("已重命名为「${names.joinToString(" / ")}」")
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    val message = "重命名失败：${error.localizedMessage ?: error}"
                    if (dialog.isShowing) input.error = message else ctx.toast(message)
                } finally {
                    input.isEnabled = true
                    saveButton.isEnabled = true
                }
            }
        }
    }

    /**
     * 皮肤配对选择窗：与「全部皮肤」共用同一套双列缩略图网格，
     * 每个已导入皮肤一张卡片，选中即回调。
     */
    private fun showThemeGridPicker(
        title: String,
        themes: List<Theme.Custom>,
        onPick: (Theme.Custom) -> Unit,
    ) {
        val ctx = requireContext()
        lateinit var dialog: AlertDialog
        val adapter = ThemeFamilyAdapter(
            horizontal = false,
            onSelect = { family ->
                val picked = (family.light ?: family.dark) as? Theme.Custom
                    ?: return@ThemeFamilyAdapter
                dialog.dismiss()
                onPick(picked)
            },
            onMore = { _, _ -> },
            showMore = false,
        )
        adapter.submit(
            themes.map { theme ->
                ThemeFamily(
                    id = "pair:${theme.name}",
                    displayName = theme.name,
                    light = if (theme.isDark) null else theme,
                    dark = if (theme.isDark) theme else null,
                )
            },
            null,
        )
        val recycler = ThemeGridRecyclerView(ctx, themeGridMaxHeight(ctx)).apply {
            layoutManager = GridLayoutManager(ctx, 2)
            this.adapter = adapter
            clipToPadding = false
            setPadding(ctx.dp(14), ctx.dp(10), ctx.dp(14), ctx.dp(14))
            addItemDecoration(object : RecyclerView.ItemDecoration() {
                override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                    val pos = parent.getChildAdapterPosition(view)
                    val col = pos % 2
                    val half = ctx.dp(6)
                    outRect.left = if (col == 0) 0 else half
                    outRect.right = if (col == 1) 0 else half
                    outRect.bottom = ctx.dp(14)
                }
            })
        }
        dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(title)
            .setView(recycler)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showPairDialog() {
        val ctx = requireContext()
        // 只列出已导入的自定义皮肤作为配对素材
        val sources = ThemeManager.getAllThemes()
            .filterIsInstance<Theme.Custom>()
            .distinctBy { it.name }
        if (sources.size < 2) {
            ctx.toast("至少需要两个已导入的皮肤才能配对")
            return
        }

        fun chooseDark(light: Theme.Custom) {
            showThemeGridPicker(
                "选择暗色皮肤（与「${light.name}」配对）",
                sources.filter { it.name != light.name },
            ) { dark -> askPairName(light, dark) }
        }

        showThemeGridPicker("选择亮色皮肤（第 1 步 / 共 2 步）", sources) { light ->
            chooseDark(light)
        }
    }

    private fun askPairName(light: Theme.Custom, dark: Theme.Custom) {
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = "给皮肤对起个名字"
            setText(ThemeFamily.DEFAULT_PAIR_NAME)
            setSelection(text.length)
        }
        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle("命名皮肤对")
            .setMessage("会按指定名称生成浅色和深色两个独立副本，原来的两个皮肤仍保留。")
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        val saveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        saveButton.setOnClickListener {
            val name = try {
                ThemeFamily.validatePairName(input.text.toString())
            } catch (_: IllegalArgumentException) {
                input.error = getString(R.string.theme_pair_invalid_name)
                return@setOnClickListener
            }
            input.error = null
            saveButton.isEnabled = false
            input.isEnabled = false
            viewLifecycleOwner.lifecycleScope.withLoadingDialog(ctx) {
                try {
                    val family = ThemeManager.createThemePair(light, dark, name)
                    dialog.dismiss()
                    ctx.toast("已生成皮肤对「${family.displayName}」")
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    val message = getString(R.string.theme_pair_save_failed, error.localizedMessage ?: error.toString())
                    if (dialog.isShowing) input.error = message else ctx.toast(message)
                } finally {
                    input.isEnabled = true
                    saveButton.isEnabled = true
                }
            }
        }
    }

    private fun showAddThemeDialog() {
        val ctx = requireContext()
        val labels = arrayOf(
            getString(R.string.choose_image),
            getString(R.string.import_from_file),
            getString(R.string.duplicate_builtin_theme),
        )
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.new_theme)
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> customEditorLauncher.launch(null)
                    1 -> importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                    2 -> {
                        val all = ThemeManager.getAllThemes()
                        MaterialAlertDialogBuilder(ctx)
                            .setTitle(R.string.duplicate_builtin_theme)
                            .setItems(all.map { it.name }.toTypedArray()) { _, index -> openCopyDraft(all[index]) }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showExportDialog(family: ThemeFamily, light: Theme.Custom?, dark: Theme.Custom?) {
        val ctx = requireContext()
        val primary = light ?: dark ?: return
        val secondary = if (light != null && dark != null) dark else null
        beingExported = primary
        beingExportedDark = secondary
        val bundleLabel = if (secondary != null) "亮/暗双模主题集合包 (.tgskin)" else "主题集合包 (.tgskin)"
        MaterialAlertDialogBuilder(ctx)
            .setTitle("选择导出方式")
            .setItems(arrayOf("单主题 ZIP（配色、背景与贴图）", bundleLabel)) { _, which ->
                if (which == 0) {
                    val single = if (previewDarkMode) dark ?: light!! else light ?: dark!!
                    beingExported = single
                    beingExportedDark = null
                    exportAsFullBundle = false
                    exportLauncher.launch("${single.name}.zip")
                } else {
                    exportAsFullBundle = true
                    exportBundleLauncher.launch("${family.displayName}.${ThemeBundleArchive.FILE_EXTENSION}")
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun writeExportedThemeToUri(uri: android.net.Uri, fullBundle: Boolean) {
        val ctx = requireContext()
        val exported = beingExported ?: return
        val exportedDark = beingExportedDark
        beingExported = null
        beingExportedDark = null
        lifecycleScope.withLoadingDialog(ctx) {
            try {
                withContext(Dispatchers.IO) {
                    ctx.contentResolver.openOutputStream(uri)?.use { out ->
                        if (fullBundle) {
                            ThemeBundleArchive.exportBundle(listOfNotNull(exported, exportedDark), out).getOrThrow()
                        } else {
                            ThemeFilesManager.exportTheme(exported, out).getOrThrow()
                        }
                    } ?: error("无法打开输出文件")
                }
                ctx.toast(if (fullBundle) "已导出主题集合包" else "已导出主题")
            } catch (e: Exception) {
                ctx.toast("导出失败：${e.message ?: "未知错误"}")
            }
        }
    }

    private fun openCopyDraft(base: Theme) {
        viewLifecycleOwner.lifecycleScope.launch {
            customEditorLauncher.launch(EditorInput.Draft(deriveCustomFrom(base, ThemeManager.newCopyName(base))))
        }
    }

    private fun deriveCustomFrom(base: Theme, name: String): Theme.Custom = when (base) {
        is Theme.Builtin -> base.deriveCustomNoBackground(name)
        is Theme.Custom -> base.copy(name = name, backgroundImage = null)
        is Theme.Monet -> Theme.Custom(
            name = name,
            backgroundImage = null,
            isDark = base.isDark,
            backgroundColor = base.backgroundColor,
            barColor = base.barColor,
            keyboardColor = base.keyboardColor,
            keyBackgroundColor = base.keyBackgroundColor,
            keyTextColor = base.keyTextColor,
            candidateTextColor = base.candidateTextColor,
            candidateLabelColor = base.candidateLabelColor,
            candidateCommentColor = base.candidateCommentColor,
            altKeyBackgroundColor = base.altKeyBackgroundColor,
            altKeyTextColor = base.altKeyTextColor,
            accentKeyBackgroundColor = base.accentKeyBackgroundColor,
            accentKeyTextColor = base.accentKeyTextColor,
            keyPressHighlightColor = base.keyPressHighlightColor,
            keyShadowColor = base.keyShadowColor,
            popupBackgroundColor = base.popupBackgroundColor,
            popupTextColor = base.popupTextColor,
            spaceBarColor = base.spaceBarColor,
            dividerColor = base.dividerColor,
            clipboardEntryColor = base.clipboardEntryColor,
            genericActiveBackgroundColor = base.genericActiveBackgroundColor,
            genericActiveForegroundColor = base.genericActiveForegroundColor,
        )
    }

    private fun onThemeImported(theme: Theme.Custom, migrated: Boolean) {
        refreshFamilies()
        requireContext().toast(if (migrated) "已导入主题（已迁移旧版格式）" else "已导入主题")
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        refreshFamilies()
        ThemeManager.addOnChangedListener(onThemeChangeListener)
        ThemeManager.addOnThemeListChangedListener(onThemeListChangeListener)
    }

    override fun onStop() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ThemeManager.syncToDeviceEncryptedStorage()
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshFamilies()
    }

    override fun onDestroyView() {
        ThemeManager.removeOnChangedListener(onThemeChangeListener)
        ThemeManager.removeOnThemeListChangedListener(onThemeListChangeListener)
        allThemesDialog?.dismiss()
        allThemesDialog = null
        allThemesGridAdapter = null
        previewUi?.dispose()
        previewUi = null
        activeThemeLabel = null
        sunButton = null
        moonButton = null
        sectionJob?.cancel()
        sectionJob = null
        userAdapter = null
        appearanceButtons = emptyList()
        horizontalAdapter = null
        libraryList = null
        super.onDestroyView()
    }

    companion object {
        private const val STATE_PREVIEW_DARK = "preview_dark_mode"
        private const val STATE_EXPORT_LIGHT = "export_light"
        private const val STATE_EXPORT_DARK = "export_dark"
        internal const val REQUEST_THEME_ACTION = "theme_library_action"
        internal const val THEME_ACTION = "action"
        internal const val ACTION_ADD = "add"
        internal const val ACTION_SHARE = "share"
    }
}

internal fun bindFloatingCandidatePreview(container: LinearLayout, theme: Theme) {
    val ctx = container.context
    val prefs = AppPrefs.getInstance().candidates
    val winPadding = ctx.dp(prefs.windowPadding.getValue())
    val winRadius = ctx.dp(prefs.windowRadius.getValue()).toFloat()
    val hiRadius = ctx.dp(prefs.candidateHighlightRadius.getValue()).toFloat()
    val itemH = ctx.dp(prefs.itemPaddingHorizontal.getValue())
    val itemV = ctx.dp(prefs.itemPaddingVertical.getValue())
    val useNinePatch = (theme as? Theme.Custom)?.floatingCandidatesUseNinePatch != false

    container.removeAllViews()
    org.fcitx.fcitx5.android.input.candidates.applyFloatingCandidateWindowStyle(
        container,
        theme,
        winPadding,
        winRadius,
    )

    val items = listOf(
        ctx.getString(R.string.text_keyboard_layout_preview),
        ctx.getString(R.string.custom_theme_preview_candidate)
    )
    items.forEachIndexed { index, word ->
        val active = index == 0
        val labelFg = if (active) theme.genericActiveForegroundColor else theme.candidateLabelColor
        val wordFg = if (active) theme.genericActiveForegroundColor else theme.candidateTextColor
        val tv = TextView(ctx).apply {
            ShellFonts.apply(this, 16f)
            isSingleLine = true
            setPadding(itemH, itemV, itemH, itemV)
            text = buildSpannedString {
                color(labelFg) { append("${index + 1}. ") }
                color(wordFg) { append(word) }
            }
            val surface = theme.candidateSurface(hiRadius, useNinePatch)
            if (surface != null) {
                background = surface
                isSelected = active
            } else {
                background = GradientDrawable().apply {
                    setColor(if (active) theme.genericActiveBackgroundColor else Color.TRANSPARENT)
                    cornerRadius = hiRadius
                }
            }
        }
        container.addView(
            tv,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }
}
