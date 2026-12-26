/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.ui.main.settings.group

import android.app.Activity
import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.NeuralContextReranker
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.behavior.KeyboardGroupFragment
import org.fcitx.fcitx5.android.ui.main.settings.behavior.TextKeyboardLayoutProfileManagerActivity

/** 分组内一条目的跳转目标。 */
sealed interface SettingsGroupAction {
    data class Route(val route: SettingsRoute) : SettingsGroupAction
    data class Launch(val activityClass: Class<out Activity>) : SettingsGroupAction
}

/** 分组内一条设置入口。 */
data class SettingsGroupEntry(
    @StringRes val title: Int,
    @DrawableRes val icon: Int,
    @StringRes val summary: Int? = null,
    val action: SettingsGroupAction,
    @StringRes val sectionTitle: Int? = null,
    val singleLineSummary: Boolean = false
) {
    companion object {
        fun route(
            @StringRes title: Int,
            @DrawableRes icon: Int,
            route: SettingsRoute,
            @StringRes summary: Int? = null,
            @StringRes sectionTitle: Int? = null,
            singleLineSummary: Boolean = false
        ) = SettingsGroupEntry(title, icon, summary, SettingsGroupAction.Route(route), sectionTitle,
            singleLineSummary)

        fun activity(
            @StringRes title: Int,
            @DrawableRes icon: Int,
            activityClass: Class<out Activity>,
            @StringRes summary: Int? = null,
            @StringRes sectionTitle: Int? = null,
            singleLineSummary: Boolean = false
        ) = SettingsGroupEntry(title, icon, summary, SettingsGroupAction.Launch(activityClass),
            sectionTitle, singleLineSummary)
    }
}

/**
 * 设置首页的一级分组。
 *
 * 设计说明：分组页用**一张规格表 + 一个通用 Fragment** 实现，而不是为每个分组
 * 各写一个 Fragment——分组的全部内容就是「若干条带图标的跳转入口」，没有各自
 * 独有的状态或逻辑，建多个几乎相同的类只会增加维护面。
 *
 * 分组成立的标准是「用户想调某样东西时会怎么找」，而不是「代码里存在哪个类」。
 * 注意「键盘」一组没有出现在这里：它直接复用既有的 VirtualKeyboard 页
 * （那边已是五个子分组的列表），另建一个分组页只会产生两个重复入口。
 */
data class SettingsGroupSpec(
    val id: String,
    @StringRes val title: Int,
    @StringRes val summary: Int,
    @DrawableRes val icon: Int,
    /** 条目在页面上的显示顺序。需要 Context 是因为 rime 配置页的标题要参与路由参数。 */
    val entries: (Context) -> List<SettingsGroupEntry>
)

object SettingsGroupSpecs {

    /** Additional tool in the existing keyboard editors group; the quick selector stays. */
    val keyboardLayoutManager = SettingsGroupEntry.activity(
        R.string.text_keyboard_layout_manage_title,
        R.drawable.ic_baseline_keyboard_24,
        TextKeyboardLayoutProfileManagerActivity::class.java
    )

    const val ID_SCHEME = "scheme"
    const val ID_INPUT = "input"
    const val ID_FUZZY = "fuzzy"
    const val ID_AI = "ai"
    const val ID_APPEARANCE = "appearance"
    const val ID_CONVENIENCE = "convenience"
    const val ID_INTELLIGENCE = "intelligence"

    private val all: List<SettingsGroupSpec> = listOf(
        // Minimal bridge until the input/scheme redesign owns its dedicated enhancement page.
        // Reuse existing destinations and persisted controls; do not copy preference state here.
        SettingsGroupSpec(ID_INTELLIGENCE, R.string.settings_group_intelligence,
            R.string.settings_group_intelligence_summary, R.drawable.ic_baseline_auto_awesome_24, {
                buildList {
                    add(SettingsGroupEntry.route(R.string.lince_model_title, R.drawable.ic_settings_download,
                        SettingsRoute.LinceInputSettings("grammar")))
                    add(SettingsGroupEntry.route(R.string.context_pair_rerank_enabled,
                        R.drawable.ic_baseline_list_alt_24, SettingsRoute.SettingsGroup(ID_INPUT),
                        R.string.settings_home_context_location))
                    if (NeuralContextReranker.isRuntimeSupported()) {
                        add(SettingsGroupEntry.route(R.string.neural_rerank_page_title,
                            R.drawable.ic_baseline_auto_awesome_24, SettingsRoute.NeuralRerankSettings,
                            R.string.neural_rerank_entry_summary))
                    }
                }
            }),
        SettingsGroupSpec(ID_SCHEME, R.string.settings_group_scheme,
            R.string.settings_group_scheme_summary, R.drawable.ic_status_rime, { emptyList() }),
        SettingsGroupSpec(
            id = ID_INPUT,
            title = R.string.settings_group_input,
            summary = R.string.settings_group_input_summary,
            icon = R.drawable.ic_status_rime,
            entries = {
                buildList {
                    // 候选栏样式与候选窗口同属「候选」族，两处都留在本组；
                    // 键盘页不再重复挂这一项（同一目标两条路径会让用户怀疑哪个是真的）。
                    add(SettingsGroupEntry.route(
                        R.string.keyboard_category_candidate,
                        R.drawable.ic_baseline_list_alt_24,
                        SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_CANDIDATE),
                        sectionTitle = R.string.lince_input_style
                    ))
                    add(SettingsGroupEntry.route(
                        R.string.direct_rime_preedit_mode,
                        R.drawable.ic_baseline_tune_24,
                        SettingsRoute.PreeditMode,
                        summary = R.string.ui_preedit_summary
                    ))
                    add(SettingsGroupEntry.route(
                        R.string.candidates_window,
                        R.drawable.ic_baseline_tune_24,
                        SettingsRoute.CandidatesWindow,
                        summary = R.string.candidates_window_summary
                    ))
                    add(SettingsGroupEntry.route(
                        R.string.lince_fuzzy_settings, R.drawable.ic_baseline_tune_24,
                        SettingsRoute.SettingsGroup(ID_FUZZY),
                        summary = R.string.lince_fuzzy_settings_summary,
                        sectionTitle = R.string.lince_input_correction
                    ))
                }
            }
        ),
        SettingsGroupSpec(
            id = ID_FUZZY,
            title = R.string.lince_fuzzy_settings,
            summary = R.string.lince_fuzzy_settings_summary,
            icon = R.drawable.ic_baseline_tune_24,
            entries = {
                listOf(
                    SettingsGroupEntry.route(
                        R.string.lince_fuzzy_initials, R.drawable.ic_baseline_tune_24,
                        SettingsRoute.LinceInputSettings("initials"),
                        sectionTitle = R.string.lince_fuzzy_rules
                    ),
                    SettingsGroupEntry.route(
                        R.string.lince_fuzzy_finals, R.drawable.ic_baseline_tune_24,
                        SettingsRoute.LinceInputSettings("finals")
                    ),
                    SettingsGroupEntry.route(
                        R.string.lince_fuzzy_syllables, R.drawable.ic_baseline_tune_24,
                        SettingsRoute.LinceInputSettings("syllables")
                    ),
                    SettingsGroupEntry.route(
                        R.string.lince_fuzzy_legacy, R.drawable.ic_baseline_tune_24,
                        SettingsRoute.LinceInputSettings("legacy")
                    )
                )
            }
        ),
        SettingsGroupSpec(
            id = ID_AI,
            title = R.string.settings_group_ai,
            summary = R.string.settings_group_ai_summary,
            icon = R.drawable.ic_settings_download,
            entries = {
                buildList {
                    add(SettingsGroupEntry.route(
                        R.string.lince_model_title, R.drawable.ic_settings_download,
                        SettingsRoute.LinceInputSettings("grammar"),
                        sectionTitle = R.string.settings_section_language_model
                    ))
                    if (NeuralContextReranker.isRuntimeSupported()) {
                        add(SettingsGroupEntry.route(
                            R.string.neural_rerank_page_title, R.drawable.ic_settings_download,
                            SettingsRoute.NeuralRerankSettings,
                            summary = R.string.neural_rerank_entry_summary,
                            sectionTitle = R.string.settings_section_experimental
                        ))
                    }
                }
            }
        ),

        SettingsGroupSpec(
            id = ID_APPEARANCE,
            title = R.string.settings_group_appearance,
            summary = R.string.settings_group_appearance_summary,
            icon = R.drawable.ic_baseline_palette_24,
            entries = {
                listOf(
                    SettingsGroupEntry.route(
                        R.string.theme,
                        R.drawable.ic_baseline_palette_24,
                        SettingsRoute.Theme,
                        sectionTitle = R.string.settings_section_keyboard_appearance
                    ),

                    SettingsGroupEntry.route(
                        R.string.keyboard_style,
                        R.drawable.ic_baseline_tune_24,
                        SettingsRoute.KeyboardStyle,
                        summary = R.string.keyboard_style_entry_summary
                    ),
                    SettingsGroupEntry.route(
                        R.string.settings_ui_appearance,
                        R.drawable.ic_baseline_palette_24,
                        SettingsRoute.SettingsUiAppearance,
                        R.string.settings_ui_appearance_summary,
                        R.string.settings_section_settings_ui
                    )
                    // 2026-09-29：「弹出字符设定」改挂「键盘 → 键盘布局自定义」组
                    // （`KeyboardGroupFragment.GROUP_EDITORS`）——它改的是长按按键弹出的
                    // 字符映射，属于键盘的内容/定义，与外观无关；放在这里会让「外观」
                    // 的小字（主题、图标和字体）对不上内容。
                )
            }
        ),

        SettingsGroupSpec(
            id = ID_CONVENIENCE,
            title = R.string.settings_group_convenience,
            summary = R.string.settings_group_convenience_summary,
            icon = R.drawable.ic_clipboard,
            entries = {
                listOf(
                    SettingsGroupEntry.route(
                        R.string.clipboard,
                        R.drawable.ic_clipboard,
                        SettingsRoute.Clipboard,
                        summary = R.string.tools_clipboard_summary,
                        sectionTitle = R.string.tools_section_panels
                    ),
                    SettingsGroupEntry.route(
                        R.string.text_editing,
                        R.drawable.ic_cursor_move,
                        SettingsRoute.TextEditing,
                        summary = R.string.tools_text_editing_summary
                    ),
                    SettingsGroupEntry.route(
                        R.string.emoji_and_symbols,
                        R.drawable.ic_baseline_emoji_symbols_24,
                        SettingsRoute.Symbol,
                        summary = R.string.tools_symbols_summary
                    )
                )
            }
        )
    )

    fun find(id: String): SettingsGroupSpec? = all.firstOrNull { it.id == id }
}
