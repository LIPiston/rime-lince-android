# 设置页节点

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [前端总览](README.md) · [架构总览](../README.md) · [候选抽屉](candidates.md) · [主题](themes.md)

## 首页

`SettingsPage` 为 `MainFragment` 注入 `SettingsHomeHeader`。`SoftBurstDrawable` 用 12 个波瓣裁剪启动图背景；`SoftBurstIconView` 和启动图资源约定正式版绿色 `#76B897`、Debug 暖杏橙 `#E89D71`。标题随滚动收拢，副标题显示当前布局与方案。

`MainFragment` 的首页分为三组：

| 分组 | 入口 |
| --- | --- |
| 日常输入 | 方案与开关、输入与纠错、智能增强、语音输入 |
| 键盘与外观 | 虚拟键盘、外观、效率工具 |
| 系统与数据 | 备份与同步、输入统计、高级、关于 |

`SettingsPage` 调用 `KeyboardTestMenu.attach`，右上角保留重新部署入口；点击 `SettingsHomeHeader` 的猞猁图标，在允许发行更新时强制检查清单，发现新版本后由设置首页更新卡片提供下载与安装操作。

## 子页

| UI 名称 | 实际入口 | 要点 |
| --- | --- | --- |
| 方案与开关 | `SettingsGroupFragment(ID_SCHEME)`、`SchemeSelectionPreferences`、`RimeSwitchPreferences` | 顶部横向键盘模式 carousel；下方方案卡片；动态开关由共享 `RimeSettingsState` 渲染。 |
| 输入与纠错 | `SettingsGroupFragment(ID_INPUT)`、`SettingsGroupSpecs.ID_FUZZY`、`LinceInputSettingsFragment` | 样式、预编辑、自动纠错、模糊音与旧时拼写。 |
| 智能增强 | `SettingsGroupFragment(ID_AI)`、`LinceInputSettingsFragment("grammar")` | 长句模型、默认启用且无开关的个人上下文偏好及默认关闭的个人联想学习；提供确认后清空两类个人数据的入口。 |
| 语音输入 | `KeyboardGroupFragment(GROUP_VOICE)`、`VoiceInputProviderManager` | 选择外部 Android 语音服务。 |
| 效率工具 | `SettingsGroupFragment(ID_CONVENIENCE)` | 剪贴板、剪贴板同步、文本编辑、符号与表情四个独立入口。 |
| 剪贴板同步 | `ClipboardSyncSettingsActivity` | 仅 SyncClipboard；筛选子页回同步页，再返回效率工具；`SettingsSearchIndex` 使用效率工具路径并直接启动 Activity。 |
| 文本编辑 | `TextEditingSettingsFragment`、`TextEditingWindow` | 设置只说明原生内置面板，不提供自定义布局或编辑器入口。 |

`double_pinyin_preedit` 由“方案开关”显示为“**双拼显示拼音编码”，`RimeSwitchPreferences` 负责读写；`SettingsSearchIndex` 同步提供搜索入口和滚动定位。


智能增强页提供默认开启的「个性化触控热区」开关及确认清空入口。开关只控制 26 键 spatial learning；隐私许可仍由 `DirectRimeBackend` 独立判定。清空通过 owner 接口立即撤权并移除内存模型，再等待有界 IO actor 完成 `noBackupFilesDir/keyboard-spatial/model-v1` 删除后反馈结果。

键盘页只提供布局与形态、交互与反馈两组。“键盘布局自定义”组及布局编辑／管理／数字布局／网页编辑器搜索项已移除；底层实现和既有布局配置继续保留，快捷动作也不再提供这些入口。
