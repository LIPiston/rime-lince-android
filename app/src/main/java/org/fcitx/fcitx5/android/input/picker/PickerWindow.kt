/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.picker

import androidx.core.content.ContextCompat
import androidx.transition.Transition
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.DefaultIcons
import org.fcitx.fcitx5.android.input.broadcast.ReturnKeyDrawableComponent
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.font.FontProviders
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyAction
import org.fcitx.fcitx5.android.input.keyboard.KeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyDef
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.popup.PopupAction
import org.fcitx.fcitx5.android.input.popup.PopupActionListener
import org.fcitx.fcitx5.android.input.popup.PopupComponent
import org.fcitx.fcitx5.android.input.wm.EssentialWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.mechdancer.dependency.manager.must

class PickerWindow(
    override val key: Key,
    private val data: () -> List<Pair<PickerData.Category, Array<String>>>,
    private val density: PickerPageUi.Density,
    private val switchKey: KeyDef,
    private val popupPreview: Boolean = true,
    private val followKeyBorder: Boolean = true,
    private val policy: PickerPolicy = DefaultPickerPolicy()
) : InputWindow.ExtendedInputWindow<PickerWindow>(PickerWindow::class), EssentialWindow {

    companion object {
        // Current page plus the two neighbours retained by offscreenPageLimit = 1.
        internal const val PRELOAD_PAGE_COUNT = 3
    }

    enum class Key : EssentialWindow.Key {
        Symbol,
        Emoji,
        Kaomoji;

        companion object {
            /**
             * 颜文字面板的旧名。
             *
             * 2026-09-28 之前这个枚举叫 `Emoticon`，该名字**已经写进用户数据**：
             * 布局按键的 `subLabel`、宏的切层 `target`、`lastPickerType` 偏好。
             * 改名后必须继续能解析，否则存量用户的按键会变成「无效目标」而静默失效。
             */
            private const val LEGACY_KAOMOJI = "Emoticon"

            /**
             * 把布局文件 / 宏里保存的目标名解析成面板 [Key]。
             *
             * 命名沿用枚举名（`Symbol` / `Emoji` / `Kaomoji`），大小写不敏感；
             * 旧名 `Emoticon` 作为别名一并接受（见 [LEGACY_KAOMOJI]）。
             *
             * 返回 null 表示该目标不是符号面板，调用方应继续按文本层处理。
             */
            fun ofName(raw: String?): Key? {
                if (raw.isNullOrBlank()) return null
                val trimmed = raw.trim()
                if (trimmed.equals(LEGACY_KAOMOJI, ignoreCase = true)) return Kaomoji
                return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
            }

            /**
             * 三个面板的层目标名，供宏编辑器的「切层目标」候选列表使用。
             *
             * 这几个名字同时是 [KeyAction.LayoutSwitchAction] 与
             * [KeyAction.LayerSwitchAction] 的合法目标（见 [KeyboardWindow.switchLayout]
             * 和 `handleLayerSwitchAction` 的 picker 路由），因此布局编辑器与宏编辑器
             * 共用同一份定义，避免两处漂移。
             */
            val layerTargetNames: List<String> = entries.map { it.name }
        }
    }

    private val theme by manager.theme()
    private val windowManager: InputWindowManager by manager.must()
    private val commonKeyActionListener: CommonKeyActionListener by manager.must()
    private val popup: PopupComponent by manager.must()
    private val returnKeyDrawable: ReturnKeyDrawableComponent by manager.must()

    private val keyBorder by ThemeManager.prefs.keyBorder

    private lateinit var pickerLayout: PickerLayout
    private lateinit var pickerPagesAdapter: PickerPagesAdapter
    private var hasBeenAttached = false
    private var embeddedFontGeneration = -1L

    /** Prepare one page's key views in the pager's existing pool, without binding actions. */
    internal fun preloadNextPage() {
        if (!::pickerLayout.isInitialized || hasBeenAttached) return
        val recyclerView = pickerLayout.pager.getChildAt(0) as? RecyclerView ?: return
        val pool = recyclerView.recycledViewPool
        val pageCount = minOf(PRELOAD_PAGE_COUNT, pickerPagesAdapter.itemCount)
        if (pool.getRecycledViewCount(0) >= pageCount) return
        val holder = pickerPagesAdapter.createViewHolder(recyclerView, 0)
        pool.putRecycledView(holder)
    }

    private fun refreshIconTheme() {
        if (!::pickerLayout.isInitialized || !::pickerPagesAdapter.isInitialized) return
        pickerLayout.embeddedKeyboard.refreshIconTheme()
        (pickerLayout.pager.getChildAt(0) as? RecyclerView)?.let {
            pickerPagesAdapter.refreshIconTheme(it)
        }
    }

    override fun enterAnimation(lastWindow: InputWindow): Transition? = null

    override fun exitAnimation(nextWindow: InputWindow): Transition? = null

    private val keyActionListener = KeyActionListener { it, source ->
        when (it) {
            is KeyAction.LayoutSwitchAction -> {
                val pickerKey = Key.ofName(it.act)
                if (pickerKey != null) {
                    windowManager.attachWindow(pickerKey)
                } else {
                    // Text/number switching is posted by KeyboardWindow; attach after it.
                    (windowManager.getEssentialWindow(KeyboardWindow) as KeyboardWindow)
                        .switchLayout(it.act, fromUserKey = true)
                    ContextCompat.getMainExecutor(context).execute {
                        windowManager.attachWindow(KeyboardWindow)
                    }
                }
            }

            is KeyAction.FcitxKeyAction -> {
                // we want the behavior of CommitAction (commit the character as-is),
                // but don't want to include it in recently used list
                commonKeyActionListener.listener.onKeyAction(KeyAction.CommitAction(it.act), source)
            }

            else -> {
                if (it is KeyAction.CommitAction) {
                    pickerPagesAdapter.insertRecent(it.text)
                }
                commonKeyActionListener.listener.onKeyAction(it, source)
            }
        }
    }

    private val popupActionListener: PopupActionListener by lazy {
        PopupActionListener {
            when (it) {
                is PopupAction.PreviewAction -> {
                    if (!popupPreview) return@PopupActionListener
                }
                is PopupAction.ShowKeyboardAction -> {
                    // prevent ViewPager from consuming swipe gesture when popup keyboard shown
                    pickerLayout.pager.isUserInputEnabled = false
                }
                is PopupAction.DismissAction -> {
                    // restore ViewPager scrolling
                    pickerLayout.pager.isUserInputEnabled = true
                }
                else -> {}
            }
            popup.listener.onPopupAction(it)
        }
    }

    override fun onCreateView() = PickerLayout(context, theme, switchKey).apply {
        pickerLayout = this
        embeddedFontGeneration = FontProviders.fontGeneration
        val bordered = followKeyBorder && keyBorder
        pickerPagesAdapter = PickerPagesAdapter(
            theme, keyActionListener, popupActionListener, data(),
            density, if (key == Key.Kaomoji) "Emoticon" else key.name, bordered, policy
        )
        tabsUi.apply {
            setTabs(pickerPagesAdapter.getCategoryList())
            setOnTabClickListener { i ->
                pager.setCurrentItem(pickerPagesAdapter.getRangeOfCategoryIndex(i).first, false)
            }
        }
        pager.apply {
            // Lay out the adjacent page before the first drag needs its key views.
            offscreenPageLimit = 1
            adapter = pickerPagesAdapter
            // show first symbol category by default, rather than recently used
            val firstCategory = if (pickerPagesAdapter.getCategoryList().size > 1) 1 else 0
            val range = pickerPagesAdapter.getRangeOfCategoryIndex(firstCategory)
            setCurrentItem(range.first, false)
            // update initial tab and page manually to avoid
            // "Adding or removing callbacks during dispatch to callbacks"
            tabsUi.activateTab(firstCategory)
            paginationUi.updatePageCount(range.run { last - first + 1 })
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageScrolled(
                    position: Int,
                    positionOffset: Float,
                    positionOffsetPixels: Int
                ) {
                    val range = pickerPagesAdapter.getCategoryRangeOfPage(position)
                    paginationUi.updatePageCount(range.run { last - first + 1 })
                    paginationUi.updateScrollProgress(position - range.first, positionOffset)
                }

                override fun onPageSelected(position: Int) {
                    tabsUi.activateTab(pickerPagesAdapter.getCategoryIndexOfPage(position))
                    popup.dismissAll()
                }
            })
        }
    }

    override fun onCreateBarExtension() = pickerLayout.tabsUi.root

    override fun onAttached() {
        hasBeenAttached = true
        pickerLayout.embeddedKeyboard.also {
            if (pickerPagesAdapter.refreshIfNeeded(data())) {
                val current = pickerLayout.pager.currentItem.coerceIn(0, pickerPagesAdapter.itemCount - 1)
                pickerLayout.tabsUi.setTabs(pickerPagesAdapter.getCategoryList())
                pickerLayout.pager.setCurrentItem(current, false)
                pickerLayout.tabsUi.activateTab(pickerPagesAdapter.getCategoryIndexOfPage(current))
                val range = pickerPagesAdapter.getCategoryRangeOfPage(current)
                pickerLayout.paginationUi.updatePageCount(range.last - range.first + 1)
            }
            pickerPagesAdapter.refreshRecents()
            refreshIconTheme()
            it.onReturnDrawableUpdate(returnKeyDrawable.resourceId)
            it.onReturnDrawableOverride(returnKeyDrawable.iconThemeDrawable)
            it.keyActionListener = keyActionListener
            it.onAttach()
            it.reapplyTextScale()
            it.requestLayout()
            it.invalidate()
        }
        val fontGeneration = FontProviders.fontGeneration
        if (FontProviders.checkAndClearRefreshFlag() || embeddedFontGeneration != fontGeneration) {
            embeddedFontGeneration = fontGeneration
            pickerLayout.embeddedKeyboard.refreshStyle()
            pickerPagesAdapter.notifyDataSetChanged()
        }
    }

    override fun onDetached() {
        popup.dismissAll()
        pickerLayout.embeddedKeyboard.also {
            it.onDetach()
            it.keyActionListener = null
        }
    }

    override val showTitle = false
}
