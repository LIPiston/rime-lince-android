# 神经候选重排

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [后端总览](README.md) · [架构总览](../README.md) · [运行时与上下文](runtime.md) · [方案与资源](schemas.md)

| 节点 | 责任 |
| --- | --- |
| `NeuralContextReranker` | 单线程、懒加载 ONNX Runtime；按 generation、candidate version、页码、方案和权限 revision 校验结果。 |
| `NeuralRerankModelStore` | 模型放在 `noBackupFilesDir/neural-rerank/<modelId>/`，导入／下载均校验大小与 SHA-256 后原子替换。 |
| `NeuralRerankTokenizer` | 无额外依赖的单字符 tokenizer；生成 `[CLS] context [SEP] candidate [SEP]` 的 token、mask 和 type 数组。 |
| `NeuralContextReranker.computePermutation` | 用直接 `LongBuffer` 创建 ONNX 输入，保持不符合同字长条件的候选槽位。 |
| `app/proguard-rules.pro` | 保留 `ai.onnxruntime.**`，避免 Java／JNI bridge 被裁剪。 |

`LinkageError` 或 `OutOfMemoryError` 会关闭当前进程内的神经重排 circuit breaker；输入主链继续使用原候选顺序。重排结果回到 `DirectRimeBackend` owner 后再次校验，不建立独立实时绑定或 native snapshot。
