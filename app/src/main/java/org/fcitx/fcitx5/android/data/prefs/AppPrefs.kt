/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.prefs

import android.content.SharedPreferences
import android.os.Build
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.HapticAmplitudeAvailability
import org.fcitx.fcitx5.android.data.InputFeedbacks.InputFeedbackMode
import org.fcitx.fcitx5.android.input.candidates.CandidateIndexBadgeContent
import org.fcitx.fcitx5.android.input.candidates.CandidateIndexBadgePosition
import org.fcitx.fcitx5.android.input.candidates.expanded.ExpandedCandidateStyle
import org.fcitx.fcitx5.android.input.candidates.floating.FloatingCandidatesMode
import org.fcitx.fcitx5.android.input.candidates.floating.FloatingCandidatesOrientation
import org.fcitx.fcitx5.android.input.candidates.floating.FloatingCandidatesPosition
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateMode
import org.fcitx.fcitx5.android.input.keyboard.KeyboardHeightPercentBase
import org.fcitx.fcitx5.android.input.keyboard.SpaceKeyLabelMode
import org.fcitx.fcitx5.android.input.keyboard.SpaceLongPressBehavior
import org.fcitx.fcitx5.android.input.keyboard.StrokeGestureSensitivity
import org.fcitx.fcitx5.android.input.keyboard.StrokeGestureSensitivityLevel
import org.fcitx.fcitx5.android.input.keyboard.SwipeSymbolDirection
import org.fcitx.fcitx5.android.input.config.UserConfigFiles
import org.fcitx.fcitx5.android.input.picker.PickerWindow
import org.fcitx.fcitx5.android.input.picker.SymbolCatalogType
import org.fcitx.fcitx5.android.input.popup.EmojiModifier
import org.fcitx.fcitx5.android.utils.DeviceUtil
import org.fcitx.fcitx5.android.utils.appContext

class AppPrefs(private val sharedPreferences: SharedPreferences) {

    inner class Internal : ManagedPreferenceInternal(sharedPreferences) {
        val firstRun = bool("first_run", true)
        // The old hide_keyboard_guide_version was written on display, without acknowledgement.
        val hideKeyboardGuideAcknowledgedVersion = int("hide_keyboard_guide_acknowledged_version", 0)
        val hideKeyboardGuideDismissed = bool("hide_keyboard_guide_dismissed", false)
        val toolbarOrder = string("toolbar_order", "")
        val lastSymbolLayout = string("last_symbol_layout", PickerWindow.Key.Symbol.name)
        val lastPickerType = string("last_picker_type", PickerWindow.Key.Emoji.name)
        val verboseLog = bool("verbose_log", false)
        // Owner-authorized local prediction bigrams; never enabled by a resource update.
        val spatialTouchEnabled = bool("spatial_touch_enabled", true)
        val predictionLearningEnabled = bool("prediction_learning_enabled", false)
        // Experimental opt-in; the settings entry requires the active engine's private ABI.
        // Debug builds ship a local neural reranker (model stays out of the APK); Release is lean.
        val scoredLatticeEnabled = bool("scored_lattice_enabled", BuildConfig.DEBUG)
        // librime reads its min_log_level once per process; see DirectRimeEngineLog.
        val rimeEngineLog = bool("rime_engine_log", false)
        val pid = int("pid", 0)
        val editorInfoInspector = bool("editor_info_inspector", false)
        val rimeUserSyncIntervalHours = int("rime_user_sync_interval_hours", 6)
        val rimeUserSyncLastSuccess = string("rime_user_sync_last_success", "")
        val needNotifications = bool("need_notifications", true)
        val notificationPermissionCardDismissed = bool("notification_permission_card_dismissed", false)
        val notificationPermissionRequested = bool("notification_permission_requested", false)
        val floatingKeyboardWidthPortraitRatio = float("floating_keyboard_width_portrait_ratio", 0f)
        val floatingKeyboardWidthLandscapeRatio = float("floating_keyboard_width_landscape_ratio", 0f)
        val floatingKeyboardHeightPortraitRatio = float("floating_keyboard_height_portrait_ratio", 0f)
        val floatingKeyboardHeightLandscapeRatio = float("floating_keyboard_height_landscape_ratio", 0f)
        // legacy single (orientation-agnostic) ratio prefs kept for one-time migration
        val floatingKeyboardWidthRatio = float("floating_keyboard_width_ratio", 0f)
        val floatingKeyboardHeightRatio = float("floating_keyboard_height_ratio", 0f)
        // legacy px prefs kept for one-time migration to the ratio-based values above
        val floatingKeyboardWidthLegacy = int("floating_keyboard_width", 0)
        val floatingKeyboardHeightLegacy = int("floating_keyboard_height", 0)
        val floatingKeyboardXPortraitRatio = float("floating_keyboard_x_portrait_ratio", -1f)
        val floatingKeyboardYPortraitRatio = float("floating_keyboard_y_portrait_ratio", -1f)
        val floatingKeyboardXLandscapeRatio = float("floating_keyboard_x_landscape_ratio", -1f)
        val floatingKeyboardYLandscapeRatio = float("floating_keyboard_y_landscape_ratio", -1f)
        // legacy px prefs kept for one-time migration to the ratio-based values above
        val floatingKeyboardXPortrait = int("floating_keyboard_x_portrait", -1)
        val floatingKeyboardYPortrait = int("floating_keyboard_y_portrait", -1)
        val floatingKeyboardXLandscape = int("floating_keyboard_x_landscape", -1)
        val floatingKeyboardYLandscape = int("floating_keyboard_y_landscape", -1)
        val oneHandOnRightPortrait = bool("one_hand_on_right_portrait", true)
        val oneHandOnRightLandscape = bool("one_hand_on_right_landscape", true)
        val floatingModeEnabled = bool("floating_mode_enabled", false)
        val autoHideFloatingMoveHandle = bool("auto_hide_floating_move_handle", false)
        val oneHandModeEnabled = bool("one_hand_mode_enabled", false)

        /**
         * 横屏时自动使用浮动键盘（竖屏恢复停靠），默认开启。
         *
         * 与 [floatingModeEnabled] 是两回事：后者记录**用户手动**选择的键盘形态，
         * 前者只是一个「横屏自动切过去」的规则。因此自动切换只改运行时的 `isFloating`，
         * 不写回 [floatingModeEnabled]——否则一次横屏就把用户的选择永久改写成浮动，
         * 转回竖屏再也恢复不了停靠。用户开启分体键盘时自动浮动让位，保留分体选择。
         */
        val autoFloatingLandscape = bool("auto_floating_landscape", true)
        val oneHandKeyboardWidthPortraitRatio = float("one_hand_keyboard_width_portrait_ratio", 0f)
        val oneHandKeyboardWidthLandscapeRatio = float("one_hand_keyboard_width_landscape_ratio", 0f)
        // legacy single (orientation-agnostic) ratio pref kept for one-time migration
        val oneHandKeyboardWidthRatio = float("one_hand_keyboard_width_ratio", 0f)
        // legacy px pref kept for one-time migration to the ratio-based value above
        val oneHandKeyboardWidthLegacy = int("one_hand_keyboard_width", 0)

        // Settings initialization flag
        val settingsInitialized = bool("settings_initialized", false)
        val splitKeyboardMigrated = bool("split_keyboard_migrated", false)
        val lastShareReceiveDirectory = string("last_share_receive_directory", "")
        val lastShareReceiveDirectoryRemembered = bool("last_share_receive_directory_remembered", false)
        // A single provider/app pair keeps selection atomic and stays in the existing app backup.
    }

    inner class Advanced : ManagedPreferenceCategory(R.string.advanced, sharedPreferences) {
        val ignoreSystemCursor = switch(R.string.ignore_sys_cursor, "ignore_system_cursor", false)
        val disableAnimation = switch(R.string.disable_animation, "disable_animation", false)
        val vivoKeypressWorkaround = switch(
            R.string.vivo_keypress_workaround,
            "vivo_keypress_workaround",
            // Some vivo and Xiaomi input windows can dispatch a key gesture more than once.
            DeviceUtil.isVivoOriginOS || DeviceUtil.isMIUI
        )
        val ignoreSystemWindowInsets = switch(
            R.string.ignore_system_window_insets, "ignore_system_window_insets", false
        )
        val keyboardHeightPercentBase = enumList(
            R.string.keyboard_height_percent_base,
            "keyboard_height_percent_base",
            // Base the height percent on the real screen size (Display.getRealSize)
            // instead of Resources.getDisplayMetrics, so the same percentage yields
            // a keyboard height that matches the physical screen.
            KeyboardHeightPercentBase.RealSize
        )
    }

    inner class Keyboard : ManagedPreferenceCategory(R.string.virtual_keyboard, sharedPreferences) {
        val autoCorrection = switch(
            R.string.pinyin_auto_correction, "pinyin_auto_correction", true,
            R.string.pinyin_auto_correction_summary
        )
        val hapticOnKeyPress =
            enumList(
                R.string.button_haptic_feedback,
                "haptic_on_keypress",
                InputFeedbackMode.Disabled
            )
        val hapticOnKeyUp = switch(
            R.string.button_up_haptic_feedback,
            "haptic_on_keyup",
            false
        ) { hapticOnKeyPress.getValue() != InputFeedbackMode.Disabled }
        val hapticOnRepeat = switch(R.string.haptic_on_repeat, "haptic_on_repeat", false)

        val buttonPressVibrationMilliseconds: ManagedPreference.PInt
        val buttonLongPressVibrationMilliseconds: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.button_vibration_milliseconds,
                R.string.button_press,
                "button_vibration_press_milliseconds",
                0,
                R.string.button_long_press,
                "button_vibration_long_press_milliseconds",
                0,
                0,
                100,
                "ms",
                defaultLabel = R.string.system_default
            ) { hapticOnKeyPress.getValue() != InputFeedbackMode.Disabled }
            buttonPressVibrationMilliseconds = primary
            buttonLongPressVibrationMilliseconds = secondary
        }

        val buttonPressVibrationAmplitude: ManagedPreference.PInt
        val buttonLongPressVibrationAmplitude: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.button_vibration_amplitude,
                R.string.button_press,
                "button_vibration_press_amplitude",
                0,
                R.string.button_long_press,
                "button_vibration_long_press_amplitude",
                0,
                0,
                255,
                defaultLabel = R.string.system_default
            ) {
                HapticAmplitudeAvailability.blocker(
                    hapticEnabled = hapticOnKeyPress.getValue() != InputFeedbackMode.Disabled,
                    pressDurationMs = buttonPressVibrationMilliseconds.getValue(),
                    longPressDurationMs = buttonLongPressVibrationMilliseconds.getValue(),
                    supportsAmplitudeControl = HapticAmplitudeAvailability.deviceSupportsAmplitudeControl(),
                ) == null
            }
            buttonPressVibrationAmplitude = primary
            buttonLongPressVibrationAmplitude = secondary
        }

        val soundOnKeyPress = enumList(
            R.string.button_sound,
            "sound_on_keypress",
            InputFeedbackMode.FollowingSystem
        )
        val soundOnKeyPressVolume = int(
            R.string.button_sound_volume,
            "button_sound_volume",
            0,
            0,
            100,
            "%",
            defaultLabel = R.string.system_default
        ) {
            soundOnKeyPress.getValue() != InputFeedbackMode.Disabled
        }
        val customKeySound = ManagedPreference.PString(
            sharedPreferences,
            "custom_key_sound",
            ""
        ).apply { register() }
        val focusChangeResetKeyboard =
            switch(R.string.reset_keyboard_on_focus_change, "reset_keyboard_on_focus_change", true)
        val inlineSuggestions = switch(R.string.inline_suggestions, "inline_suggestions", true)
        val toolbarNumRowOnPassword =
            switch(R.string.toolbar_num_row_on_password, "toolbar_num_row_on_password", true)
        // 默认开启：普通输入框跨应用复用同一个 Rime 会话，保留方案和开关状态；
        // 密码等敏感输入仍始终重建隔离会话。
        val useSingleRimeSession = switch(
            R.string.use_single_rime_session,
            "use_single_rime_session",
            true,
            R.string.use_single_rime_session_summary
        )
        // 默认关闭以保留 Rime 的中英文恢复结果；开启后每次开始输入都切回中文，
        // 包括跨应用复用会话以及 Rime 从 user.yaml 恢复的 ascii_mode。
        val startInChineseMode = switch(
            R.string.start_in_chinese_mode,
            "start_in_chinese_mode",
            false,
            R.string.start_in_chinese_mode_summary
        )
        // 默认关闭：密码框只把按键直录给编辑器，不进 Rime，因而无法切到中文等方案。
        // 开启后密码框的按键交给 Rime，但该输入框仍然不学习、不计统计、不开放语音输入。
        val allowImeInPasswordFields = switch(
            R.string.allow_ime_in_password_fields,
            "allow_ime_in_password_fields",
            false,
            R.string.allow_ime_in_password_fields_summary
        )
        val popupOnKeyPress = switch(R.string.popup_on_key_press, "popup_on_key_press", true)
        val keepLettersUppercase = switch(
            R.string.keep_keyboard_letters_uppercase,
            "keep_keyboard_letters_uppercase",
            false
        )

        // 长按空格也会使用首选语音输入，不依赖工具栏按钮是否显示。
        val preferredVoiceInput = voiceInputPreference(
            R.string.preferred_voice_input, "preferred_voice_input", ""
        )

        val expandKeypressArea =
            switch(R.string.expand_keypress_area, "expand_keypress_area", false)
        val swipeSymbolDirection = enumList(
            R.string.swipe_symbol_behavior,
            "swipe_symbol_behavior",
            SwipeSymbolDirection.Down
        )
        val strokeGestureEnabled = switch(
            R.string.stroke_gesture_enabled,
            "stroke_gesture_enabled",
            false
        )
        val strokeGestureSensitivity = enumList(
            R.string.stroke_gesture_sensitivity,
            "stroke_gesture_sensitivity",
            StrokeGestureSensitivity.DEFAULT_VALUE,
            listOf(
                StrokeGestureSensitivityLevel.LOW,
                StrokeGestureSensitivityLevel.MEDIUM,
                StrokeGestureSensitivityLevel.HIGH
            )
        ) {
            strokeGestureEnabled.getValue()
        }
        val longPressDelay = int(
            R.string.keyboard_long_press_delay,
            "keyboard_long_press_delay",
            300,
            100,
            700,
            "ms",
            10
        )
        val spaceKeyLongPressBehavior = enumList(
            R.string.space_long_press_behavior,
            "space_long_press_behavior",
            SpaceLongPressBehavior.None
        )
        val spaceKeyLabelMode = enumList(
            R.string.space_key_label_mode,
            "space_key_label_mode",
            SpaceKeyLabelMode.Default
        )
        val spaceSwipeMoveCursor =
            switch(R.string.space_swipe_move_cursor, "space_swipe_move_cursor", true)
        val showLangSwitchKey =
            switch(R.string.show_lang_switch_key, "show_lang_switch_key", true)
        val textKeyboardLayoutProfile = ManagedPreference.PString(
            sharedPreferences,
            "text_keyboard_layout_profile",
            "default"
        ).apply { register() }
        /**
         * 数字输入框使用的键盘布局。
         *
         * 留空表示自动：优先当前布局文件里自带的数字层（__layer__:数字 / 数字 / 123 / ?123
         * 这类层子布局），没有才回落到内置数字键盘；换成套主题后自动跟随。
         * [org.fcitx.fcitx5.android.input.keyboard.NumericLayoutResolver.BUILTIN] 表示强制内置键盘，
         * 其他值按布局键（rime:__layer__:数字）或裸层名（数字）解析。
         */
        val numericLayoutOverride = ManagedPreference.PString(
            sharedPreferences,
            "numeric_layout_override",
            ""
        ).apply { register() }

        val keyboardHeightPercent: ManagedPreference.PInt
        val keyboardHeightPercentLandscape: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.keyboard_height,
                R.string.portrait,
                "keyboard_height_percent",
                30,
                R.string.landscape,
                "keyboard_height_percent_landscape",
                49,
                10,
                90,
                "%"
            )
            keyboardHeightPercent = primary
            keyboardHeightPercentLandscape = secondary
        }

        val keyboardSidePadding: ManagedPreference.PInt
        val keyboardSidePaddingLandscape: ManagedPreference.PInt

        init {
            val dm = appContext.resources.displayMetrics
            val shortEdgeDp = (minOf(dm.widthPixels, dm.heightPixels) / dm.density).toInt()
            val longEdgeDp = (maxOf(dm.widthPixels, dm.heightPixels) / dm.density).toInt()
            // Keep keyboard width >= 1/2 screen width: sidePadding <= width/4.
            val portraitMaxPaddingDp = (shortEdgeDp / 4).coerceAtLeast(0)
            val landscapeMaxPaddingDp = (longEdgeDp / 4).coerceAtLeast(0)
            val sidePaddingMaxDp = maxOf(portraitMaxPaddingDp, landscapeMaxPaddingDp)
            val (primary, secondary) = twinInt(
                R.string.keyboard_side_padding,
                R.string.portrait,
                "keyboard_side_padding",
                0,
                R.string.landscape,
                "keyboard_side_padding_landscape",
                0,
                0,
                sidePaddingMaxDp,
                "dp"
            )
            keyboardSidePadding = primary
            keyboardSidePaddingLandscape = secondary
        }

        val keyboardBottomPadding: ManagedPreference.PInt
        val keyboardBottomPaddingLandscape: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.keyboard_bottom_padding,
                R.string.portrait,
                "keyboard_bottom_padding",
                0,
                R.string.landscape,
                "keyboard_bottom_padding_landscape",
                0,
                0,
                100,
                "dp"
            )
            keyboardBottomPadding = primary
            keyboardBottomPaddingLandscape = secondary
        }

        /**
         * 工具栏（Kawaii Bar）自身尺寸百分比：栏高、图标、栏内按钮与文字标签一起缩放。
         *
         * 工具栏高度长期写死 40dp，用户无法让它更高更醒目，这个百分比就是把高度交出去。
         *
         * 候选项字号独立于工具栏尺寸，工具栏百分比只调整栏和按钮。
         *
         * 换算逻辑在 [org.fcitx.fcitx5.android.input.bar.ToolbarMetrics]（纯函数，有单测）。
         * 下限 80% 而不是更小：工具栏同时承载状态区/隐藏键盘等按钮，再小图标就不可点了。
         */
        val toolbarHeightPercent = int(
            R.string.toolbar_height_percent,
            "toolbar_height_percent",
            100,
            80,
            200,
            "%",
            10
        )

        val toolbarCandidateAnimation = switch(
            R.string.toolbar_candidate_animation,
            "toolbar_candidate_animation",
            true,
            summary = R.string.toolbar_candidate_animation_summary,
        )

        // 非编辑模式下，在工具栏空白处或工具栏按钮上向下滑动是否收起输入法。
        // 编辑工具栏时手势始终停用；开启「工具栏显示收起键盘按钮」时按钮点击不受影响。
        val toolbarSwipeDownToHideKeyboard = switch(
            R.string.toolbar_swipe_down_hide_keyboard,
            "toolbar_swipe_down_hide_keyboard",
            true,
            summary = R.string.toolbar_swipe_down_hide_keyboard_summary,
        )

        // 是否在空闲工具栏右侧显示独立的收起键盘按钮（适合非全面屏机型）。
        // 默认关闭；仅在工具栏空闲态显示，不与候选栏展开按钮同时出现。
        val toolbarShowHideKeyboardButton = switch(
            R.string.toolbar_show_hide_keyboard_button,
            "toolbar_show_hide_keyboard_button",
            false,
            summary = R.string.toolbar_show_hide_keyboard_button_summary,
        )

        // ===== Split keyboard settings =====
        // Note: Threshold and gap are managed exclusively via SplitKeyboardCalibrationActivity
        // They are stored in Keyboard category to trigger InputView refresh when changed
        val splitKeyboardEnabled = switch(
            R.string.split_keyboard_enabled,
            "split_keyboard_enabled",
            false  // Default disabled; first install enables it for tablets/foldables only
        )

        // The shared values seed both orientations for older preferences and on first install.
        val splitKeyboardThreshold = ManagedPreference.PInt(
            sharedPreferences, "split_keyboard_threshold", SplitKeyboardStateManager.DEFAULT_THRESHOLD
        ).apply { register() }
        val splitKeyboardGapPercent = ManagedPreference.PInt(
            sharedPreferences, "split_keyboard_gap_percent", SplitKeyboardStateManager.DEFAULT_GAP
        ).apply { register() }

        // Zero inherits the shared value until this orientation is calibrated.
        val splitKeyboardThresholdPortrait = ManagedPreference.PInt(
            sharedPreferences, "split_keyboard_threshold_portrait", 0
        ).apply { register() }
        val splitKeyboardThresholdLandscape = ManagedPreference.PInt(
            sharedPreferences, "split_keyboard_threshold_landscape", 0
        ).apply { register() }
        val splitKeyboardGapPercentPortrait = ManagedPreference.PInt(
            sharedPreferences, "split_keyboard_gap_percent_portrait", 0
        ).apply { register() }
        val splitKeyboardGapPercentLandscape = ManagedPreference.PInt(
            sharedPreferences, "split_keyboard_gap_percent_landscape", 0
        ).apply { register() }
        val splitKeyboardCalibrationPrefs = listOf(
            splitKeyboardThreshold,
            splitKeyboardGapPercent,
            splitKeyboardThresholdPortrait,
            splitKeyboardThresholdLandscape,
            splitKeyboardGapPercentPortrait,
            splitKeyboardGapPercentLandscape
        )

        // When enabled, use landscape layout parameters (height/padding/etc.) while split keyboard is active
        val splitKeyboardUseLandscapeLayout = switch(
            R.string.split_keyboard_use_landscape_layout,
            "split_keyboard_use_landscape_layout",
            false
        )

        // 默认每个字母只保留一枚；可手动复制奇数行的中间字母，供两侧拇指使用。
        val splitKeyboardDuplicateMiddleKey = switch(
            R.string.split_keyboard_duplicate_middle,
            "split_keyboard_duplicate_middle",
            false,
            R.string.split_keyboard_duplicate_middle_summary
        )

        // 默认按原键宽统一缩放并保留短行错位；可手动强制两侧等宽、中缝居中。
        val splitKeyboardAlignHalves = switch(
            R.string.split_keyboard_align_halves,
            "split_keyboard_align_halves",
            false,
            R.string.split_keyboard_align_halves_summary
        )

        val horizontalCandidateStyle = enumList(
            R.string.horizontal_candidate_style,
            "horizontal_candidate_style",
            HorizontalCandidateMode.NeverFillWidth
        )
        val horizontalCandidateOverflowScroll = switch(
            R.string.horizontal_candidate_overflow_scroll,
            "horizontal_candidate_overflow_scroll",
            true,
            R.string.horizontal_candidate_overflow_scroll_summary
        )
        val highlightFirstCandidate = switch(
            R.string.highlight_first_candidate,
            "highlight_first_candidate",
            false,
            R.string.highlight_first_candidate_summary
        )
        val showCandidateIndexBadge = switch(
            R.string.show_candidate_index_badge,
            "show_candidate_index_badge",
            false
        )
        val candidateIndexBadgePosition = enumList(
            R.string.candidate_index_badge_position,
            "candidate_index_badge_position",
            CandidateIndexBadgePosition.TopLeft,
            enableUiOn = { showCandidateIndexBadge.getValue() }
        )
        val candidateIndexBadgeContent = enumList(
            R.string.candidate_index_badge_content,
            "candidate_index_badge_content",
            CandidateIndexBadgeContent.EngineLabel,
            enableUiOn = { showCandidateIndexBadge.getValue() }
        )
        val expandedCandidateStyle = enumList(
            R.string.expanded_candidate_style,
            "expanded_candidate_style",
            ExpandedCandidateStyle.Grid
        )

        val expandedCandidateGridSpanCount: ManagedPreference.PInt
        val expandedCandidateGridSpanCountLandscape: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.expanded_candidate_grid_span_count,
                R.string.portrait,
                "expanded_candidate_grid_span_count_portrait",
                6,
                R.string.landscape,
                "expanded_candidate_grid_span_count_landscape",
                8,
                4,
                12,
            )
            expandedCandidateGridSpanCount = primary
            expandedCandidateGridSpanCountLandscape = secondary
        }

    }

    inner class TextEditing :
        ManagedPreferenceCategory(R.string.text_editing, sharedPreferences) {
        // Retain legacy values for backups and generic layout tools; the panel always uses @builtin.
        val layoutOverride = ManagedPreference.PString(
            sharedPreferences,
            "text_editing_layout_override",
            "@builtin"
        ).apply { register() }


    }

    inner class Candidates : ManagedPreferenceCategory(R.string.candidates_window, sharedPreferences) {
        val mode = enumList(
            R.string.show_candidates_window,
            "show_candidates_window",
            FloatingCandidatesMode.InputDevice
        )

        val physicalKeyboardHorizontalCandidateBar = switch(
            R.string.physical_keyboard_horizontal_candidate_bar,
            "physical_keyboard_horizontal_candidate_bar",
            false,
            R.string.physical_keyboard_horizontal_candidate_bar_summary
        )

        val orientation = enumList(
            R.string.candidates_orientation,
            "candidates_window_orientation",
            FloatingCandidatesOrientation.Automatic
        )

        val virtualKeyboardPosition = enumList(
            R.string.candidates_position,
            "virtual_keyboard_candidates_position",
            FloatingCandidatesPosition.TopLeft,
            entryValues = FloatingCandidatesPosition.entries.filterNot { it == FloatingCandidatesPosition.Default }
        ) {
            mode.getValue() == FloatingCandidatesMode.Always
        }

        val physicalKeyboardPosition = enumList(
            R.string.physical_keyboard_candidates_position,
            "physical_keyboard_candidates_position",
            FloatingCandidatesPosition.Default,
            entryValues = listOf(FloatingCandidatesPosition.Default) +
                FloatingCandidatesPosition.entries.filterNot { it == FloatingCandidatesPosition.Default }
        ) {
            mode.getValue() == FloatingCandidatesMode.InputDevice &&
                !physicalKeyboardHorizontalCandidateBar.getValue()
        }

        internal fun windowPosition(
            mode: FloatingCandidatesMode,
            virtualKeyboard: Boolean
        ): FloatingCandidatesPosition? = when (mode) {
            FloatingCandidatesMode.Always -> virtualKeyboardPosition.getValue()
            FloatingCandidatesMode.InputDevice ->
                if (!virtualKeyboard && !physicalKeyboardHorizontalCandidateBar.getValue()) {
                    physicalKeyboardPosition.getValue().takeUnless { it == FloatingCandidatesPosition.Default }
                } else null
            else -> null
        }

        val windowMinWidth = int(
            R.string.candidates_window_min_width,
            "candidates_window_min_width",
            0,
            0,
            640,
            "dp",
            10
        )

        val windowPadding =
            int(R.string.candidates_window_padding, "candidates_window_padding", 4, 0, 32, "dp")

        val fontSize =
            int(R.string.candidates_font_size, "candidates_window_font_size", 20, 4, 64, "sp")

        val windowRadius =
            int(R.string.candidates_window_radius, "candidates_window_radius", 0, 0, 48, "dp")

        val candidateHighlightRadius =
            int(R.string.candidate_highlight_radius, "candidate_highlight_radius", 2, 0, 48, "dp")

        val candidateJellyEnabled = switch(
            R.string.candidate_jelly_enabled,
            "candidate_jelly_enabled",
            false,
            R.string.candidate_jelly_enabled_summary
        )

        val candidateJellyMoveEnabled = switch(
            R.string.candidate_jelly_move_enabled,
            "candidate_jelly_move_enabled",
            false,
            R.string.candidate_jelly_move_enabled_summary
        )

        val candidateJellyStrength = int(
            R.string.candidate_jelly_strength,
            "candidate_jelly_strength",
            100,
            10,
            200,
            "%",
            10
        ) { candidateJellyEnabled.getValue() || candidateJellyMoveEnabled.getValue() }

        val candidateJellyDuration = int(
            R.string.candidate_jelly_duration,
            "candidate_jelly_duration",
            420,
            150,
            900,
            "ms",
            30
        ) { candidateJellyEnabled.getValue() || candidateJellyMoveEnabled.getValue() }

        val itemPaddingVertical: ManagedPreference.PInt
        val itemPaddingHorizontal: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.candidates_padding,
                R.string.vertical,
                "candidates_item_padding_vertical",
                2,
                R.string.horizontal,
                "candidates_item_padding_horizontal",
                4,
                0,
                64,
                "dp"
            )
            itemPaddingVertical = primary
            itemPaddingHorizontal = secondary
        }
    }

    inner class Clipboard : ManagedPreferenceCategory(R.string.clipboard, sharedPreferences) {
        init {
            val legacyKey = "clipboard_limit"
            val localKey = "clipboard_limit_local"
            val remoteKey = "clipboard_limit_remote"
            val mediaKey = "clipboard_limit_media"
            if (!sharedPreferences.contains(localKey) ||
                !sharedPreferences.contains(remoteKey) ||
                !sharedPreferences.contains(mediaKey)
            ) {
                val legacyValue = if (sharedPreferences.contains(legacyKey)) {
                    sharedPreferences.getInt(legacyKey, 100)
                } else {
                    100
                }
                sharedPreferences.edit {
                    if (!sharedPreferences.contains(localKey)) putInt(localKey, legacyValue)
                    if (!sharedPreferences.contains(remoteKey)) putInt(remoteKey, legacyValue)
                    if (!sharedPreferences.contains(mediaKey)) putInt(mediaKey, legacyValue)
                    remove(legacyKey)
                }
            }
            val timeoutKey = "clipboard_item_timeout"
            val timeoutValue = sharedPreferences.getInt(timeoutKey, 30)
            if (timeoutValue < 0) {
                sharedPreferences.edit {
                    putInt(timeoutKey, 0)
                }
            }
        }

        val clipboardListening = switch(R.string.clipboard_listening, "clipboard_enable", false)
        val clipboardHistoryLimitLocal = int(
            R.string.clipboard_limit_local,
            "clipboard_limit_local",
            100,
            0,
            1000,
            step = 10,
        ) { clipboardListening.getValue() }
        val clipboardHistoryLimitRemote = int(
            R.string.clipboard_limit_remote,
            "clipboard_limit_remote",
            100,
            0,
            1000,
            step = 10,
        ) { clipboardListening.getValue() }
        val clipboardHistoryLimitMedia = int(
            R.string.clipboard_limit_media,
            "clipboard_limit_media",
            100,
            0,
            1000,
            step = 10,
        ) { clipboardListening.getValue() }
        val clipboardSuggestion = switch(
            R.string.clipboard_suggestion, "clipboard_suggestion", true
        ) { clipboardListening.getValue() }
        val clipboardItemTimeout = int(
            R.string.clipboard_suggestion_timeout,
            "clipboard_item_timeout",
            30,
            0,
            600,
            "s",
            step = 5
        ) { clipboardListening.getValue() && clipboardSuggestion.getValue() }
        val clipboardReturnAfterPaste = switch(
            R.string.clipboard_return_after_paste, "clipboard_return_after_paste", false
        ) { clipboardListening.getValue() }
        val clipboardHideFavoritesInAll = switch(
            R.string.clipboard_hide_favorites_in_all, "clipboard_hide_favorites_in_all", false
        )
        val clipboardMaskSensitive = switch(
            R.string.clipboard_mask_sensitive, "clipboard_mask_sensitive", true
        ) { clipboardListening.getValue() }
        val clipboardExtractUrl = switch(
            R.string.clipboard_extract_url, "clipboard_extract_url", false,
            R.string.clipboard_extract_summary
        ) { clipboardListening.getValue() }
        val clipboardExtractEmail = switch(
            R.string.clipboard_extract_email, "clipboard_extract_email", false,
            R.string.clipboard_extract_summary
        ) { clipboardListening.getValue() }
    }

    inner class Symbols : ManagedPreferenceCategory(R.string.emoji_and_symbols, sharedPreferences) {
        val hideUnsupportedEmojis = switch(
            R.string.hide_unsupported_emojis,
            "hide_unsupported_emojis",
            true
        )

        val defaultEmojiSkinTone = enumList(
            R.string.default_emoji_skin_tone,
            "default_emoji_skin_tone",
            EmojiModifier.SkinTone.Default,
        )

        /**
         * 三份符号 catalog 当前选中的文件；[UserConfigFiles.SYMBOL_CATALOG_BUILTIN]
         * 表示使用 APK 内置数据，否则是用户自备 catalog 的文件名。
         *
         * 这里不注册 UI：选项来自目录扫描，用 [ManagedPreference.PString] + 自定义入口。
         */
        val symbolCatalogSymbols = ManagedPreference.PString(
            sharedPreferences, "symbol_catalog_symbols", UserConfigFiles.SYMBOL_CATALOG_BUILTIN
        ).apply { register() }

        val symbolCatalogEmoji = ManagedPreference.PString(
            sharedPreferences, "symbol_catalog_emoji", UserConfigFiles.SYMBOL_CATALOG_BUILTIN
        ).apply { register() }

        val symbolCatalogKaomoji = ManagedPreference.PString(
            sharedPreferences, "symbol_catalog_kaomoji", UserConfigFiles.SYMBOL_CATALOG_BUILTIN
        ).apply { register() }

        /** 按 catalog 种类取对应的选择偏好。 */
        fun catalogPreference(type: SymbolCatalogType): ManagedPreference.PString = when (type) {
            SymbolCatalogType.Symbols -> symbolCatalogSymbols
            SymbolCatalogType.Emoji -> symbolCatalogEmoji
            SymbolCatalogType.Kaomoji -> symbolCatalogKaomoji
        }
    }

    private val providers = mutableListOf<ManagedPreferenceProvider>()

    fun <T : ManagedPreferenceProvider> registerProvider(
        providerF: (SharedPreferences) -> T
    ): T {
        val provider = providerF(sharedPreferences)
        providers.add(provider)
        return provider
    }

    private fun <T : ManagedPreferenceProvider> T.register() = this.apply {
        registerProvider { this }
    }

    val internal = Internal().register()
    val keyboard = Keyboard().register()
    val textEditing = TextEditing().register()
    val candidates = Candidates().register()
    val clipboard = Clipboard().register()
    val symbols = Symbols().register()
    val advanced = Advanced().register()

    @Keep
    private val onSharedPreferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null) return@OnSharedPreferenceChangeListener
            providers.forEach {
                it.fireChange(key)
            }
        }

    @RequiresApi(Build.VERSION_CODES.N)
    fun syncToDeviceEncryptedStorage() {
        val ctx = appContext.createDeviceProtectedStorageContext()
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        sp.edit {
            listOf(
                internal.verboseLog,
                internal.editorInfoInspector,
                advanced.ignoreSystemCursor,
                advanced.disableAnimation,
                advanced.vivoKeypressWorkaround,
                internal.floatingKeyboardWidthPortraitRatio,
                internal.floatingKeyboardWidthLandscapeRatio,
                internal.floatingKeyboardHeightPortraitRatio,
                internal.floatingKeyboardHeightLandscapeRatio,
                internal.floatingKeyboardXPortraitRatio,
                internal.floatingKeyboardYPortraitRatio,
                internal.floatingKeyboardXLandscapeRatio,
                internal.floatingKeyboardYLandscapeRatio,
                internal.oneHandOnRightPortrait,
                internal.oneHandOnRightLandscape,
                internal.floatingModeEnabled,
                internal.oneHandModeEnabled,
                internal.oneHandKeyboardWidthPortraitRatio,
                internal.oneHandKeyboardWidthLandscapeRatio
            ).forEach {
                it.putValueTo(this@edit)
            }
            listOf(
                keyboard,
                textEditing,
                candidates,
                clipboard
            ).forEach { category ->
                category.managedPreferences.forEach {
                    it.value.putValueTo(this@edit)
                }
            }
        }
    }

    companion object {
        private var instance: AppPrefs? = null

        /**
         * MUST call before use
         */
        fun init(sharedPreferences: SharedPreferences) {
            if (instance != null)
                return
            instance = AppPrefs(sharedPreferences)
            sharedPreferences.registerOnSharedPreferenceChangeListener(getInstance().onSharedPreferenceChangeListener)
        }

        fun getInstance() = instance!!

        /** False before [init]; code reachable from tests or early startup must not assume preferences exist. */
        fun isInitialized() = instance != null
    }
}
