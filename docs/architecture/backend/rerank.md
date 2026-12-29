# 候选上下文重排

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [后端总览](README.md) · [架构总览](../README.md) · [运行时与上下文](runtime.md) · [方案与资源](schemas.md)

Android 运行时只保留静态词对和可选个人偏好重排。原神经重排运行库、模型下载／导入、设置与异步刷新链路已移除；旧偏好 XML 中的遗留键被忽略，不影响升级。旧版本下载的模型缓存不再读取，不在升级时主动删除。

| 节点 | 责任 |
| --- | --- |
| `DirectRimeBackend.computeActiveContextPermutation` | 唯一 owner 在当前非隐私 `lince` 会话第一页、无纠错覆盖与笔画筛选时计算展示顺序。 |
| `ConservativePairTable` | 按需读取 `lince-context-pairs.bin` 的 LCP1 紧凑词对权重。 |
| `ConservativePairReranker` | Top-5 内仅为与首选同字长的候选计分；须满足最小计数并严格胜过原首选，同分稳定保留原序。 |
| `PersonalContextPreferenceStore` | 默认关闭的个人上下文偏好，确认次数和衰减分数达标后参与；独立有界存储。 |
| `ActiveRerankMap` | 保留真实 native 序号，并校验 generation、candidateVersion、页码和方案，点选仍回到原生候选。 |

上下文词对重排与个人上下文偏好均默认关闭，保留已保存的用户选择。启用任一项时才按权限读取当前编辑器的短前文；权限异常默认拒绝。个人偏好先尝试命中，再回退静态词对；没有足够证据时保留 Rime 顺序。此路径同步计算，无第二次神经推理刷新；性能仍须按设备门禁验证。

`lince-correction-prior.bin` 虽也使用 LCP1 魔数，却是 `PinyinCorrectionPrior` 的音节搭配先验，用于纠错变体探测顺序；不是上述词对表，也不受上下文重排开关控制。Qwen `.gram` 长句模型和 `translator/contextual_suggestions` 属于 Rime 模型配置，见[方案与资源](schemas.md)。

个人联想学习补充空编码时的接续词，不重排正在输入的候选；设置、提交确认与隐私边界见[方案联想维护](../../development/PREDICTION.zh-CN.md)。离线训练／蒸馏工具及其来源许可仍保留，不构成 Android 运行时依赖。

回归入口：`ConservativePairRerankerTest`、`PersonalContextPreferenceStoreTest`、`HostContextInputServiceTest`、`DirectRimePublicationStateTest`；设备入口保留 `ContextPairRerankDeviceTest` 和 `RerankPowerMatrixDeviceTest` 的静态词对／个人偏好场景。
