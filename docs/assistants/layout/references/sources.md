# 来源、版本与覆盖矩阵

## baseline

当前项目为猞猁拼音 Android，生产入口见下方当前仓库文件；旧技能和网页记录仅代表固定历史版本。源码定位不代表当前测试已运行，实际验证方法见 [verification.md](verification.md)。

长按菜单、文件夹及布局助手查询依据 `PopupProfiles`、`PopupCandidate`、`PopupComponent`、`TextKeyboard`、`LayoutJsonUtils`、`LayoutMenuCapabilities` 与 `LayoutAssistantPatch`。字段与回退顺序见 [弹出菜单配置](<special-layouts.md#popup-presets>)，自动化覆盖 `PopupProfilesTest`、`LayoutMenuCapabilitiesTest` 和 `LayoutAssistantPatchTest`。


2026-12-16 增量核对布局与 T9 辅助栏实现和助手可见上下文，并在 PR #119 合并后复核主线 `Zhongzhou-Goose`，代码固定在 `d024eac8c86a571bcc755ed42c1330c662329f86`。没有核对安装包、设备或网页视觉行为。

2026-12-16 增量核对 `f5a-see-me` 的 `site` 分支，HEAD `606393dc70e03149694d94e0054b05723cef2f4d`。该版本的网页辅助栏表单和合成预览仍使用普通自定义键与占位音节示例，不能代表 Android 当前 T9 显示。

本 skill 的初始核对基线（2026-12-03）：

- Android：`fx-rime-only`，分支 `Zhongzhou-Goose`，HEAD `ea4483e8f000c750c376439187e4953277fb19d6`。
- 网页编辑器：`f5a-see-me`，分支 `site`，HEAD `46c47d7d73b4b260f2d10e5accf48b3b16c1c445`。
- 手册：`docs-site-worktree`，分支 `docs`，HEAD `054f158a065cc33439effc2b8ae0d1c9ba2191f7`。
- 本 skill 以 Android parser/runtime 为行为权威；网页实现用于描述导入、归一化、预览、保存及其差异。报告和示例只在上述版本上核对，未宣称线上网页、浏览器视觉、APK 或设备验收。

## Android 当前源码定位

| 编号 | 事实 | 证据 |
| --- | --- | --- |
| <a id="p1"></a>P1 | JSON 字段解析、displayText、宏步骤/KeyRef、键型构造、颜色、composeOverride、行字段 | [LayoutJsonUtils.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/utils/LayoutJsonUtils.kt)、[LayoutJsonUtils.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/utils/LayoutJsonUtils.kt)、[LayoutJsonUtils.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/utils/LayoutJsonUtils.kt) |
| <a id="p2"></a>P2 | 当前 profile、forced layer、schema 子布局、主布局和窗口高度覆盖的选择与运行时回退 | [TextKeyboard.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/TextKeyboard.kt)、[TextKeyboard.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/TextKeyboard.kt)、[TextKeyboard.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/TextKeyboard.kt)、[InputView.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/InputView.kt) |
| <a id="p3"></a>P3 | Docked/Split 仅两种形态，分体回退与辅助栏 owner | [LayoutVariant.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/LayoutVariant.kt)、[LayoutVariantResolver.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/LayoutVariantResolver.kt) |
| <a id="p4"></a>P4 | 14 键型默认行为与动作槽消费范围 | [KeyDefPreset.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/KeyDefPreset.kt)、[LayoutJsonUtils.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/utils/LayoutJsonUtils.kt) |
| <a id="p5"></a>P5 | 静态颜色、theme: token 和 Android Monet 资源名 | [ColorLiteral.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/utils/ColorLiteral.kt)、[LayoutKeyColorResolver.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/LayoutKeyColorResolver.kt) |
| <a id="p6"></a>P6 | 行高、分体断点、合成覆盖运行时限制 | [KeyDef.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/KeyDef.kt)、[LayoutJsonUtils.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/utils/LayoutJsonUtils.kt)、[BaseKeyboard.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/BaseKeyboard.kt) |
| <a id="p7"></a>P7 | 宏执行、粘滞修饰与释放 | [KeyAction.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/KeyAction.kt)、[BaseKeyboard.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/BaseKeyboard.kt)、[StickyModifierController.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/StickyModifierController.kt)、[MacroInputController.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/MacroInputController.kt) |
| <a id="p8"></a>P8 | layer target 解析和特殊窗口行为 | [TextKeyboard.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/TextKeyboard.kt)、[KeyboardWindow.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/KeyboardWindow.kt) |
| <a id="p9"></a>P9 | 键盘宏可用 App action ID | [ButtonAction.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/action/ButtonAction.kt)、[ButtonAction.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/action/ButtonAction.kt) |
| <a id="p10"></a>P10 | profile 文件名、config 路径、监听与选用 | [UserConfigFiles.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/config/UserConfigFiles.kt)、[ConfigProvider.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/config/ConfigProvider.kt)、[TextKeyboardLayoutProfileManagerActivity.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/TextKeyboardLayoutProfileManagerActivity.kt) |
| <a id="p11"></a>P11 | 数字/编辑布局选择、编辑网格和 text_editor | [NumericLayoutResolver.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/NumericLayoutResolver.kt)、[TextEditingLayoutResolver.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/editing/TextEditingLayoutResolver.kt)、[TextEditingLayout.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/editing/TextEditingLayout.kt)、[ConfiguredTextEditingUi.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/editing/ConfiguredTextEditingUi.kt)、[TextEditingWindow.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/editing/TextEditingWindow.kt) |
| <a id="p12"></a>P12 | ButtonsLayout 数据形状与工具栏/状态区动作执行 | [ButtonsConfig.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/config/ButtonsConfig.kt)、[KeyAction.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/KeyAction.kt)、[CustomActionExecutor.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/action/CustomActionExecutor.kt) |
| <a id="p13"></a>P13 | 辅助栏/T9 配置解析与保存、普通/分体 owner 回退、可见项及功能键高度 | [AuxBarT9Config.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/AuxBarT9Config.kt)、[AuxBarT9Layout.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/AuxBarT9Layout.kt)、[TextKeyboard.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/TextKeyboard.kt)、[LayoutVariantResolver.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/LayoutVariantResolver.kt)、[LayoutDataManager.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/data/LayoutDataManager.kt)、[LayoutJsonUtils.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/utils/LayoutJsonUtils.kt); targeted suites `AuxBarT9ConfigTest`, `AuxBarT9LayoutTest`, `AuxBarT9JsonTest`, `LayoutAuxBarOptionsRoundTripTest`, `LayoutAuxBarSharingTest`, `VerticalAuxBarPinnedKeyTest`, `AuxiliaryT9ModeTest` |
| <a id="p14"></a>P14 | 应用内布局助手上下文和受限操作 | [LayoutAssistantWorkspace.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/assistant/layout/LayoutAssistantWorkspace.kt)、[LayoutAssistantPatch.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/assistant/layout/LayoutAssistantPatch.kt)、[LayoutAssistantWorkspaceTest.kt](../../../../app/src/test/java/org/fcitx/fcitx5/android/ui/main/settings/assistant/layout/LayoutAssistantWorkspaceTest.kt) |

## 外部网页历史来源

| 编号 | 事实 | 证据 |
| --- | --- | --- |
| <a id="e1"></a>E1 | 网页导入、草稿应用、归一化、分体/meta 与宏表单 | [app.js:3440-3962](https://github.com/SandyYuR/ZzG-see-me/blob/46c47d7d73b4b260f2d10e5accf48b3b16c1c445/js/app.js#L3440-L3962)、[app.js:7183-7255](https://github.com/SandyYuR/ZzG-see-me/blob/46c47d7d73b4b260f2d10e5accf48b3b16c1c445/js/app.js#L7183-L7255)、[app.js:7879-8038](https://github.com/SandyYuR/ZzG-see-me/blob/46c47d7d73b4b260f2d10e5accf48b3b16c1c445/js/app.js#L7879-L8038)、[app.js:9213-9297](https://github.com/SandyYuR/ZzG-see-me/blob/46c47d7d73b4b260f2d10e5accf48b3b16c1c445/js/app.js#L9213-L9297)、[app.js:9552-9581](https://github.com/SandyYuR/ZzG-see-me/blob/46c47d7d73b4b260f2d10e5accf48b3b16c1c445/js/app.js#L9552-L9581) |
| <a id="e2"></a>E2 | 网页到手机 bridge、profile 保存、QR 和系统分享差异 | [ImeWebEditorBridgeServer.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/webeditor/ImeWebEditorBridgeServer.kt)、[LayoutQrTransferCodec.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/share/LayoutQrTransferCodec.kt)、[TextKeyboardLayoutEditorActivity.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/TextKeyboardLayoutEditorActivity.kt)、[ShareReceiveManager.kt](../../../../app/src/main/java/org/fcitx/fcitx5/android/ui/main/ShareReceiveManager.kt) |
| <a id="e3"></a>E3 | 网页定向测试与 harness | [layout-parity.test.cjs](https://github.com/SandyYuR/ZzG-see-me/blob/46c47d7d73b4b260f2d10e5accf48b3b16c1c445/tests/layout-parity.test.cjs)、[editor-parity.test.cjs](https://github.com/SandyYuR/ZzG-see-me/blob/46c47d7d73b4b260f2d10e5accf48b3b16c1c445/tests/editor-parity.test.cjs)、[layout-ime-feedback.test.cjs](https://github.com/SandyYuR/ZzG-see-me/blob/46c47d7d73b4b260f2d10e5accf48b3b16c1c445/tests/layout-ime-feedback.test.cjs)、[layout-swipe-workspace.test.cjs](https://github.com/SandyYuR/ZzG-see-me/blob/46c47d7d73b4b260f2d10e5accf48b3b16c1c445/tests/layout-swipe-workspace.test.cjs)、[dom-app-harness.cjs](https://github.com/SandyYuR/ZzG-see-me/blob/46c47d7d73b4b260f2d10e5accf48b3b16c1c445/tests/dom-app-harness.cjs#L265-L316) |
| <a id="e4"></a>E4 | 网页布局归一化保留未知 aux 扩展，辅助栏表单只处理位置/尺寸/可见数/pin 和普通 keys；合成预览固定示例音节并可固定普通 aux keys 的末键 | [normalizeLayoutObject/validateAuxBarMeta](https://github.com/SandyYuR/ZzG-see-me/blob/606393dc70e03149694d94e0054b05723cef2f4d/js/app.js#L4055-L4085)、[normalizeAuxBarMeta/setAuxBarConfig](https://github.com/SandyYuR/ZzG-see-me/blob/606393dc70e03149694d94e0054b05723cef2f4d/js/app.js#L4318-L4444)、[resolveVerticalAuxBarPreview/buildAuxBarPreviewHtml](https://github.com/SandyYuR/ZzG-see-me/blob/606393dc70e03149694d94e0054b05723cef2f4d/js/app.js#L5885-L5931)、[layout-alignment.test.cjs](https://github.com/SandyYuR/ZzG-see-me/blob/606393dc70e03149694d94e0054b05723cef2f4d/tests/layout-alignment.test.cjs#L22-L130)、[regressions.test.cjs](https://github.com/SandyYuR/ZzG-see-me/blob/606393dc70e03149694d94e0054b05723cef2f4d/tests/regressions.test.cjs#L353-L368)、[Canvas 固定末键回归](https://github.com/SandyYuR/ZzG-see-me/blob/606393dc70e03149694d94e0054b05723cef2f4d/tests/regressions.test.cjs#L662-L685) |

## 覆盖矩阵

| 主题 | skill 落点 | 证据级别 |
| --- | --- | --- |
| 根结构/profile/命名 | [format.md](<format.md>)、[configuration.md](<configuration.md>) | 源码确认 |
| schema/layer/split/回退 | [format.md](<format.md#selection>)、[actions.md](<actions.md#layers>) | 源码确认 |
| 14 键型/默认宽度/字段 | [keys.md](<keys.md>) | 源码确认 |
| 宏/KeyRef/动作槽 | [actions.md](<actions.md>) | 源码确认；宏行为未设备实测 |
| 辅助栏/T9 与分体共享 owner | [format.md](<format.md#aux-bar>) | P13 的生产解析、绘制与回归源码已核对；历史核对记录；当前验证见整理报告 |
| 应用内布局助手上下文/操作边界 | [configuration.md](<configuration.md#assistant-scope>) | P14 的 context、patch 与回归源码已核对；历史核对记录；当前验证见整理报告 |
| Android T9 与网页辅助栏预览差异 | [configuration.md](<configuration.md#aux-preview-differences>) | P13/E4 生产源码与测试源码已核对；网页预览不验收 Android T9 |
| 颜色/尺寸/合成态 | [keys.md](<keys.md>) | 源码确认；视觉未设备实测 |
| 网页导入/保存/激活 | [configuration.md](<configuration.md>) | 源码确认；真实浏览器未运行 |
| 编辑网格/特殊布局/ButtonsLayout | [special-layouts.md](<special-layouts.md>) | 源码确认；设备未运行 |
| 报错定位 | [troubleshooting.md](<troubleshooting.md>) | 源码日志模板 |
| 示例解析与结构校验 | [verification.md](<verification.md>) | 当前仓库检查命令与设备边界；继承通过数量不作为本次证据 |
