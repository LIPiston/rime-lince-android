# 猞猁拼音界面设计约定

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [规则](../RULES.zh-CN.md) · [前端节点](../architecture/frontend/README.md) · [配色生成](../tools/settings-ui-palettes/README.md)

适用于设置、编辑器、对话框与辅助面板，以 Material 3 Expressive 为基准。

## 配色与组件

通过 `SettingsUiPreferences.themedContext` 与 `settingsColor` 复用现有深浅模式、Monet、对比度、纯黑与键盘取色，不另建主题状态。

| 用途 | Material 角色 |
| --- | --- |
| 页面／列表卡片／浮动面板 | `colorSurfaceContainer` / `colorSurfaceContainerLowest` / `colorSurfaceContainerHigh` |
| 搜索胶囊／图标容器 | `colorSurfaceContainerHigh` / `colorPrimaryContainer`（前景 `colorOnPrimaryContainer`） |
| 主操作／次操作 | `colorPrimary` / `colorSecondaryContainer`（配对应 `on*`） |
| 正文／辅助／边框／错误 | `colorOnSurface` / `colorOnSurfaceVariant` / `colorOutlineVariant` / `colorErrorContainer` |

- **间距／圆角**：基准 4 dp，控件间距 8–12 dp，面板内边距 16 dp，大段 20–24 dp；输入／下拉 12 dp，分段列表外角 22 dp／内角 6 dp／行距 4 dp，搜索胶囊与浮动面板 28 dp，图标容器 14 dp。
- **字号／触摸**：标题 20 sp、正文 14–16 sp、辅助 12 sp（随系统缩放）；偏好行 ≥ 72 dp，操作按钮 ≥ 48 dp；内置 14 键／九键主键面 20 sp。
- **复用组件**：`SettingsUiActivity`、`EditorUi`、`MaterialSpinner`、`Widget.FcitxSettings.TextField`、`WrappingActionRow`／`PanelActionRow`。

## 交互边界

- **键盘与设置主题分离**：主题预览展示主题自身外观，名称与操作用设置色板，选中态独立呈现。
- **适配与恢复**：兼容窄屏、大字号、RTL、短窗口滚动、错误草稿与持续关闭入口；视觉调整保持焦点、输入连接、代次和保存时序。恢复进程仅用 `restoreUiContext`，不读待替换偏好或启动引擎。
- **窗口与弹窗**：方案选择弹窗附着 IME 窗口且不抢焦点，Android 13+ 用 IME Back dispatcher 消费返回键；关闭或会话结束注销回调。

## 首页与页面分类

| 分组 | 入口 |
| --- | --- |
| 日常输入 | 方案与开关、输入与纠错、智能增强、语音输入 |
| 键盘与外观 | 键盘（布局与形态／交互与反馈／自定义）、外观（主题／键盘样式／设置界面）、效率工具（剪贴板／文本编辑／表情／符号） |
| 系统与数据 | 备份与同步（顶部状态卡 + 词库与同步 + 文件与词库工具）、输入统计、引擎与高级、关于 |

- **首页头部**：12 瓣 Soft Burst 裁切当前构建启动图标背景（Release `#76B897`、Debug `#E89D71`），叠放真实图标前景；点击图标可手动检查更新。AppBar 偏移联动轻转、缩小、副标题渐隐与标题收拢。右上角常驻重新部署图标（位于测试键盘图标左侧）。Android 13+ 缺少通知权限且用户未关闭提示时，在搜索栏正下方显示权限卡片；搜索期间隐藏，授予权限或选择“暂不需要”后收起。
- **关于页**：同款 Soft Burst 头部、正式版检查更新入口（`releases/latest/download/version.json`，每周自动检查一次，手动点击强制刷新，`DownloadManager` + `gh-proxy.com`）、构建／SDK 信息与离线 SPDX／NOTICE。

## 方案与开关／输入与纠错

- **顶部模式卡片**：圆角容器横向滑动静态绘制的 26／14／9 键卡片（约 44% 宽），只列 owner 实际启用的模式；下方以卡片选方案（竖屏两列、窄屏／大字号一列），维护或切换时禁用操作，失败保留 owner 回读。
- **方案开关组**：按当前方案声明动态生成 Switch／互斥组，跳过 `ascii_mode`；双拼 26／14 键及首道提供共享“双拼显示拼音编码”开关（默认关，显示原码）。设置页无编辑器时在 owner 内用专用设置会话读写，不改输入代次／门控。
- **预读与缓存**：进入设置 Activity 时 ViewModel 共享方案与开关预读结果，IO 线程准备有界 YAML 快照（≤128 文件、单文件 ≤256 KiB、合计 ≤2 MiB），保存后重读并取消未完成校验；模型完整性仅在模型页／下载完成／启用时校验。
- **输入与纠错**：候选样式、编辑器内预编辑（三档单一可写入口）、物理键盘候选窗口、自动纠错、“模糊音与旧时拼写”。
- **智能增强／语音**：Qwen 长句模型、默认开启的个人上下文偏好及个人联想学习／清空；语音独立入口复用 `KeyboardGroup(GROUP_VOICE)` 与 AIDL。
- **本地同步**：`备份与同步 → 词库与同步` 提供手动同步按钮与自动间隔（1–168 小时，默认 6；自动触发需同时满足连续熄屏 5 分钟）。

## 候选展开与主题网格

- **展开候选**：顶部栏按实际宽度保留连续前缀，放不下即入下方面板分页，不挤压文字；长候选可在词项内横向查看。
- **展开／收起动画**：`InputWindowManager` 直接驱动，底层键盘全程不渐隐。左侧不透明抽屉启用硬件层自左滑入（展开 `240 ms`，收起 `210 ms`，RTL 镜像，160 ms 空列表兜底）。26 键退格与回车锚定、翻页按钮自退格向上弹出；九键（`lince_9`）右侧列 `0.18f`，退格带着翻页键自第 0 行落至回车上方。禁用动画时立即切换，取消／切窗立即复原。
- **主题页**：单一纵向 RecyclerView（当前主题与默认收起预览、键盘明暗、我的主题、内置与预设、键盘样式）。网格列宽预算 `116 dp × max(1, fontScale)`（1–6 列），方案卡片 `280 dp × fontScale` 切换两列；预览分别限高 42%／35%。选主题仅调 `ThemeManager`，不自动改配套布局；键盘明暗策略仅在此编辑。

## 键盘与面板预加载

- 文字／数字键盘随 `KeyboardWindow.onCreateView()` 创建缓存；符号／表情／颜文字在输入视图显示后逐帧空闲分步预加载（先面板，再至多 3 页按键回收池）。
- 不挂载、不抢焦点、不发切换事件；触摸／隐藏时暂停，销毁时移除回调。

## 视觉验收

检查浅／深色、窄屏、大字号、RTL 及加载／错误／长内容。截图单测不替代真机输入、触摸、窗口与返回行为验收。
