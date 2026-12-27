# 默认主题

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [前端总览](README.md) · [架构总览](../README.md) · [设置页](settings.md) · [候选抽屉](candidates.md)

`ThemeManager.DefaultTheme` 使用 `ThemePreset.MaterialLight`，`DefaultDarkTheme` 使用 `ThemePreset.MaterialDark`。`ThemePrefs` 将它们分别作为普通、浅色和深色选择的默认值；已有 `normalModeTheme`、`lightModeTheme`、`darkModeTheme` 由 `ManagedThemePreference` 读取，升级不会覆盖已保存选择。

跟随系统时由 `lightModeTheme`／`darkModeTheme` 选择当前主题；固定模式使用 `normalModeTheme`。主题编辑和重命名通过 `ThemeManager` 同步选择引用，避免已保存主题失效。
