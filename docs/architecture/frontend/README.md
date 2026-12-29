# 前端节点

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [架构总览](../README.md) · [设置页](settings.md) · [候选抽屉](candidates.md) · [主题](themes.md) · [更新链路](../updates.md)

| 主题 | 入口 | 维护内容 |
| --- | --- | --- |
| 设置首页与子页 | `MainFragment`、`SettingsPage`、`SettingsGroupFragment` | [设置页](settings.md) |
| 候选展开／收起 | `InputWindowManager`、`ExpandedCandidateLayout` | [候选抽屉](candidates.md) |
| 默认主题 | `ThemePreset`、`ThemeManager`、`ThemePrefs` | [主题](themes.md) |
| 应用更新 | `AppUpdateCoordinator`、`InAppUpdateManager`、`MainFragment`、`AboutFragment` | [更新链路](../updates.md) |

前端通过 `DirectRimeBackend` 的已发布事件工作；不要在界面职责类复制实时 binding、native snapshot 或输入门控。
