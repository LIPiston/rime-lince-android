# 后端节点

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [架构总览](../README.md) · [运行时与上下文](runtime.md) · [候选上下文重排](rerank.md) · [方案与资源](schemas.md) · [更新链路](../updates.md)

| 主题 | 入口 | 细节 |
| --- | --- | --- |
| owner 与展示 | `DirectRimeBackend`、`DirectRimePresentation` | [运行时与上下文](runtime.md) |
| 宿主上下文 | `HostContextCollector` | [运行时与上下文](runtime.md) |
| 可选上下文重排 | `ConservativePairReranker`、`ConservativePairTable`、`PersonalContextPreferenceStore` | [候选上下文重排](rerank.md) |
| 个人联想学习 | `DirectRimeBackend`、`lince_prediction_learning.lua` | [学习与验证](../../development/PREDICTION.zh-CN.md) |
| 双拼方案与资源 | `rime/android/double_pinyin_preedit.lua`、`tools/lince/bundle.py` | [方案与资源](schemas.md) |
| APK 更新 | `UpdateRepository`、`UpdatePrefs`、`tools/release.py` | [更新链路](../updates.md) |

后端的实时 binding、snapshot、epoch、keyGate 和事件顺序只由 `DirectRimeBackend` 持有；职责类读取状态并返回结果。
