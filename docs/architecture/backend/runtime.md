# 运行时与宿主上下文

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [后端总览](README.md) · [架构总览](../README.md) · [候选上下文重排](rerank.md) · [方案与资源](schemas.md)

## owner 与展示

`DirectRimeBackend` 在 `rime-main` 单线程 owner 上串行运行 native 调用、binding、输入 epoch、`keyGate` 和事件发布；`DirectRimePublicationState` 持有展示缓存与 candidate version。`DirectRimePresentation` 是无状态转换层，负责 preedit、候选、tabs、状态提示和双拼候选注释隐藏。

## 宿主上下文

`HostContextCollector.capture` 只保留光标前最多 16 个汉字，并按 input session、editor session、connection、selection 和权限 revision 去重。`cursorStart < 0 || cursorEnd < 0` 时立即返回 `null`，不读取编辑器；`HostContextCollectorTest` 覆盖负光标场景。

上下文进入后端前仍需通过 snapshot 的 permission、generation、composition 和 clearing 校验；失效时清空上下文并取消待处理重排。
