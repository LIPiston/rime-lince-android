# 猞猁拼音界面设计约定

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [规则](../RULES.zh-CN.md) · [配色生成](../tools/settings-ui-palettes/README.md)

适用于 Android 设置、编辑器、对话框和辅助面板，以现有 Material 3 Expressive 界面为基准。本文件统一维护界面参数及交互规范；输入、数据、授权和最低验证见 [规则总表](../RULES.zh-CN.md)，全部文档见 [文档索引](../DOCUMENTATION.zh-CN.md)。组件细节先核对下述现行类及调用，不依赖上游文档站的版本。

## 配色

通过 `SettingsUiPreferences.themedContext` 与 `settingsColor` 使用现有深浅模式、Monet、对比度、纯黑及键盘取色设置，不另建主题状态。

| 用途 | Material 角色 |
| --- | --- |
| 页面／分组卡片／浮动面板 | `colorSurfaceContainer` / `colorSurfaceBright` / `colorSurfaceContainerHigh` |
| 主操作 | `colorPrimary` / `colorOnPrimary` |
| 回复与次操作 | `colorSecondaryContainer` / `colorOnSecondaryContainer` |
| 正文／辅助信息／边框 | `colorOnSurface` / `colorOnSurfaceVariant` / `colorOutlineVariant` |
| 错误 | `colorErrorContainer` / `colorOnErrorContainer` |

背景与前景成对使用。输入框沿用容器底色，以描边、标签和焦点区分可编辑区域。层次与主操作优先，避免无目的的彩色描边、渐变和阴影。

## 布局与组件

- 间距以 4 dp 为基准，邻近控件 8–12 dp，面板内边距 16 dp，大段内容 20–24 dp。
- 输入框与下拉框 12 dp 圆角，分组卡片 20 dp，浮动面板 28 dp；沿用共用样式。
- 标题约 20 sp、正文 14–16 sp、辅助文字 12 sp。跟随系统字体与缩放。
- 普通操作按钮至少 48 dp 触摸高度。窄屏、大字号与 RTL 下完整换行；短窗口允许滚动到全部内容和操作。
- 复用 `SettingsUiActivity`、`EditorUi`、`MaterialSpinner`、`Widget.FcitxSettings.TextField`；操作区用 `WrappingActionRow`，AI 使用其封装 `PanelActionRow`。

## 交互边界

用户键盘画布由键盘主题和布局控制。主题卡片的预览展示主题自身外观，名称与操作使用设置色板，选中状态独立呈现。

面板按标题、输入、结果、操作组织；突出当前主要动作，关闭入口持续可用。错误留在当前界面并保留草稿，进度反映实际阶段。视觉调整保持原编辑器焦点、输入连接、请求代次及保存时序。

恢复进程只用 `restoreUiContext` 资源主题，不为外观读取正在替换的偏好或启动引擎。菜单、IME 附着面板与 Activity 文本表单各沿既有窗口策略；修改前核对 `NativePanelDialog`、相关 Activity 及窗口／输入连接测试。

## 键盘与面板预加载

文字、数字键盘在 `KeyboardWindow.onCreateView()` 中一同创建并缓存。符号、表情、颜文字沿用 `InputWindowManager` 的视图缓存，在输入视图显示后，逐帧等待主线程空闲再各准备一个步骤：先创建面板，再逐个准备至多三个分页的按键视图，放入该面板已有的回收池。预加载不挂载面板、不切换焦点，也不发布窗口切换事件；用户提前打开时仍可直接创建，后续复用同一缓存。

触摸期间及窗口隐藏时暂停预加载，输入视图销毁时移除回调。预加载后的内容在实际挂载／绑定时按现有版本和偏好刷新，字体使用系统默认。分步准备减少首次切换时的视图创建工作，但内存占用和实际帧耗时仍需设备采样，不能由构建或 JVM 测试推断。

## 视觉验收

检查浅色／深色、窄屏、大字号、RTL，以及加载、错误和长内容。图形单测用于组件检查；实际窗口、键盘、触摸及返回行为使用设备验证，分别记录来源和限制。截图通过不替代输入与保存功能测试。
