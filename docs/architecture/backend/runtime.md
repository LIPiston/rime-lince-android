# 运行时与宿主上下文

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [后端总览](README.md) · [架构总览](../README.md) · [个人上下文候选定序](rerank.md) · [方案与资源](schemas.md)

## owner 与展示

`DirectRimeBackend` 在 `rime-main` 单线程 owner 上串行运行 native 调用、binding、输入 epoch、`keyGate` 和事件发布；`DirectRimePublicationState` 持有展示缓存与 candidate version。`DirectRimePresentation` 是无状态转换层，负责 preedit、候选、tabs、状态提示和双拼候选注释隐藏。

## 宿主上下文

`HostContextCollector.capture` 只保留光标前最多 16 个汉字，并按 input session、editor session、connection、selection 和权限 revision 去重。`cursorStart < 0 || cursorEnd < 0` 时立即返回 `null`，不读取编辑器；`HostContextCollectorTest` 覆盖负光标场景。

上下文进入后端前仍需通过 snapshot 的 permission、generation、composition 和 clearing 校验；失效时清空上下文与绑定当前候选版本的个人排序映射。


### 个性化触控热区学习

`DirectRimeBackend` 是唯一许可 owner：只在普通、已解锁、非敏感编辑器且原生 `hostContextAllowed`/policy revision 允许时发布包含 generation、input epoch、policy revision、consent token 的 `SpatialLearningPermit`。触摸来源由输入 FIFO 在对应 `sendKey` 前提交；owner 只对原生已处理且 raw/caret 证明为末尾 ASCII 字母真实删除、随后相邻字母重新输入的序列产生 `STRONG` 样本（仅更新混淆计数；聚合混淆计数仅用于空间边界重定向评分中的有界软先验），并在无退格历史、无纠错覆盖、无重定向触点且 raw 与观察基线逐键一致的干净非空提交时产生 `WEAK` 样本（按计数均值更新偏移）。`DirectRimeSpatialLearning` 只持有短暂对齐账本和有界空间聚合，异步使用现有 owner scope 落盘到 `noBackupFilesDir/keyboard-spatial/model-v1`；撤权同步清内存与账本，设置页确认清空后异步擦除文件。已授权且加载完成的 owner 仅在无退格历史、与 raw 逐字符对齐且全部触点为 `BASELINE` 时，通过 `currentBaselineResiduals` 返回只读归一化残差供当次纠错评分；不消费账本、不落盘、不入日志，其余情况返回空并回退静态几何。
