# 猞猁拼音架构导航

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [前端总览](frontend/README.md) · [后端总览](backend/README.md) · [更新链路](updates.md) · [方案与资源](backend/schemas.md)

只记录当前代码的节点、边界和入口；精确规则仍以[规则总表](../RULES.zh-CN.md)及各专项文档为准。

## 分层

| 层 | 主要入口 | 细节 |
| --- | --- | --- |
| 设置与界面 | `MainFragment`、`SettingsPage` | [设置页](frontend/settings.md)、[主题](frontend/themes.md) |
| 输入前端 | `InputWindowManager`、`ExpandedCandidateLayout`、`TextKeyboard` | [候选抽屉](frontend/candidates.md) |
| 单一后端 owner | `DirectRimeBackend` | [运行时与上下文](backend/runtime.md)、[个人上下文候选定序](backend/rerank.md) |
| 展示转换 | `DirectRimePresentation` | [运行时与上下文](backend/runtime.md)、[方案节点](backend/schemas.md) |
| JNI／资源 | `direct-rime/`、`rime/rime-lince`、`tools/lince/bundle.py` | [方案与资源](backend/schemas.md) |
| 更新 | `UpdateRepository`、`UpdateCheckActivity`、`tools/release.py` | [更新链路](updates.md) |

## 阅读顺序

1. 先看[前端总览](frontend/README.md)或[后端总览](backend/README.md)。
2. 修改设置、候选、主题时进入对应前端页面。
3. 修改 owner、上下文、模型或资源时进入对应后端页面。
4. 修改发行更新时同时核对[更新链路](updates.md)与[发行说明](../RELEASING.zh-CN.md)。
