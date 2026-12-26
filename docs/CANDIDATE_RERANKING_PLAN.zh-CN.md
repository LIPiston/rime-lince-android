# 候选重排实施与评测计划

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [候选重排评测](tools/CANDIDATE_RERANKING_EVALUATION.zh-CN.md) · [整段拼音纠错方案](CORRECTION_RESEARCH.zh-CN.md) · [隐私政策](PRIVACY.zh-CN.md) · [致谢与许可](CREDITS.zh-CN.md)

更新日期：2026-12-26。本文只保留现行架构、实测结论、约束和待办；原始报告与过程日志位于被忽略的 `build/candidate-rerank/` 与 `docs/testing/`。

## 当前状态总览

| 阶段 | 功能 | 状态与开关 |
| --- | --- | --- |
| 1 | 宿主上下文与隐私许可管道 | **已完成**。`DirectRimeBackend` 唯一 owner 校验 `generation` / `candidateVersion` / 原生 `hostContextAllowed`；密码、敏感框、禁止学习、方案隐私模式和 Direct Boot 默认拒绝。 |
| 2 | A2 保守 Top-5 上下文词对重排（`LCP1`） | **已落地，默认开启**（`AppPrefs.Internal.contextPairRerankEnabled = true`）。位于「输入与候选 → 长句相关 → 上下文候选重排」，可随时关闭。 |
| 3 | 个人上下文偏好 | **已落地，默认关闭**（`AppPrefs.Internal.personalContextPreferenceEnabled = false`）。同组提供开关与「清空个人上下文偏好」。 |
| 4 | 神经重排 | **已挂起为待办 TODO**。暂不上端侧推理框架；重启时优先评估电脑离线小模型蒸馏扩充 `LCP1` 静态表。 |
| 5 | 整句重排 | **待评估**。取决于锁定 `librime` SDK 是否具备足够的完整句候选与稳定全局身份。 |

## 核心设计约束

1. **单一 owner 与索引映射**：沿用 Kotlin → `DirectRimeBackend` → JNI → 锁定 `librime` SDK。重排绑定 `generation` 与 `publicationState.candidateVersion`（不绑每次按键抬起都会变的 `revision`）；显示位置通过 `activeRerankMap` 映射回真实 `nativeIndex`，绝不将显示序号直接交给 Rime。
2. **隐私与隔离**：密码／敏感编辑器、`IME_FLAG_NO_PERSONALIZED_LEARNING`、方案 `private_mode`／`_no_learning`、内部面板和 Direct Boot 拒绝读取宿主前文、拒绝读写个人偏好。
3. **保守回退**：只在 `lince`、`page == 0`、无纠错覆盖、非直接转发、同字长且存在严格正证据时调整 Top-5；未知、超时、失效或异常立即保持原始 Rime 顺序。
4. **分层职责（A1 结论）**：
   - `rime-lince` 方案侧保留 `contextual_suggestions` 交互开关；
   - Android 锁定 SDK 当前**无** `clear_commit_history` C API，普通会话复用会残留上一输入框的 `commit_history`。**TODO `[A1 / rime-sdk 升级]`**：下次升级 `rime-sdk` 时补原生 `clear_commit_history(RimeSessionId)` 并在 `Engine::clearSession()` 调用；在此之前 Android 端**不默认开启** Rime 原生 `contextual_suggestions: true`。

## A2 `LCP1` 实测结果

### 资产与实现

- **表文件**：[lince-context-pairs.bin](../app/src/main/assets/candidate-rerank/lince-context-pairs.bin)（`786,913` B，APK 内 deflate 压缩后 **`384,170` B**；`17,380` 前文 / `48,118` 词对 / `min_count=2`）。仅含 `AISHELL-1 dev`、`KdConv train`、`CrossWOZ train`（均为 `Apache-2.0`）的相邻词整数共现计数，零测试集、零原文；声明见 [NOTICE.md](../app/src/main/assets/candidate-rerank/NOTICE.md)。
- **加载与热路径**：[ConservativePairTable.kt](../app/src/main/java/org/fcitx/fcitx5/android/core/ConservativePairTable.kt) 通过 `loadFromStream` 用 16 KB 临时缓冲直接读入堆外 `ByteBuffer.allocateDirect`（保持 APK 压缩、消除 `input.readBytes()` 扩容及 Java 堆驻留）；查找为无分配 UTF-8 直接比对，Top-5 为无装箱插入排序。
- **同字长保护**：只比较与 Top-1 字长相同的候选，防止短前缀候选（如 `在哪`）越级抢过更长完整词（如 `在哪里`）。

### 真机质量与映射（OnePlus 7 `GM1901`，锁定 `librime` SDK）

| 数据集（300 组） | 基线 Top-1 | A2 `min_count=2` | 救回 / 回退 | 聚类 95% CI | 真实 `action=11` 映射 |
| --- | --- | --- | --- | --- | --- |
| `AISHELL-1`（新闻朗读） | `244/300` (`81.33%`) | `249/300` (`83.00%`) | `+5 / 0` | 说话人 `[+0.28, +2.84]` pp / 上下文 `[+0.34, +3.45]` pp | `35 + 10` 项，`0` mismatch |
| `KdConv + CrossWOZ`（`test`） | `233/300` (`77.67%`) | `262/300` (`87.33%`) | `+29 / 0` | 对话 `[+6.33, +13.00]` pp / 上下文 `[+6.11, +12.96]` pp | `155 + 10` 项，`0` mismatch |
| `KdConv-dev + CrossWOZ-val`（未触碰 `val`） | `227/300` (`75.67%`) | `268/300` (`89.33%`) | `+41 / 0` | 对话 `[+10.00, +17.67]` pp / 上下文 `[+7.44, +15.02]` pp | `214 + 10` 项，`0` mismatch |

- **对照参考**：`Qwen .gram` + `contextual_suggestions: true` 在 `AISHELL-1` 300 组上实测为 `244 → 246/300`（`+7 / -5`，95% CI 跨 0，未显著）。
- **全交互回归**：[ContextPairRerankDeviceTest.kt](../app/src/androidTest/java/org/fcitx/fcitx5/android/core/ContextPairRerankDeviceTest.kt) 在 `GM1901` 通过（OFF/ON、点击、虚拟空格、数字键、展开／分页、取消、敏感排除、关回 OFF）。
- **早期失败留档**：纯新闻域表在日常对话上零样本为 `0/300`（0 误改）；未加同字长保护前曾出现 1 例短前缀越级回退（`总部|在哪里呢→在哪里`）。

### 真机功耗与性能（GM1901 root BMS 放电实测，R3 优化后）

条件：`OFF/ON/ON/OFF/OFF/ON` 交错 6 轮（每轮 200 组多领域输入）+ `OFF/ON` 各 15s 静置；传感器 `/sys/class/power_supply/bms/{charge_counter,current_now,voltage_now}`。

| 指标 | `OFF`（均值 ± SD） | `ON`（均值 ± SD） | 差异 |
| --- | --- | --- | --- |
| `rescuedCommits` | `0` | `80/80` | `+80` |
| `wallMs` | `44,834 ± 465` | `44,901 ± 313` | `+0.15%` |
| `processCpuMs` | `37,514 ± 396` | `37,557 ± 219` | `+0.12%` |
| `keyP50Ms / keyP95Ms` | `23.47 / 33.13` | `23.62 / 33.15` | `+0.15 / +0.02 ms` |
| `gcCount / gcTimeMs` | `1 / 50 ms` | `1 / 52 ms` | 零新增 GC |
| `pssAfterKb` | `210,586` | `209,424` | `-1.1 MB` |
| `meanPowerMw` | `1,762.0 ± 36.1` | `1,723.2 ± 39.7` | `-2.2%` |
| `energyPerCompMj` | `390.7 ± 12.7` | `383.7 ± 9.8` | `-1.8%` |
| `idle 15s` CPU / GC | `6 ms / 0` | `7 ms / 0` | 零待机损耗 |

（早期 R1 `readBytes`/装箱版本曾出现 `+6.1%` wall、`+7.2%` CPU、`+7.1%` 能耗及 `+1 GC`；经 R2 热路径去装箱与 R3 堆外直接缓冲后收敛至噪声带。）

## 阶段 3：个人上下文偏好

- **实现**：[PersonalContextPreferenceStore.kt](../app/src/main/java/org/fcitx/fcitx5/android/core/PersonalContextPreferenceStore.kt)。
- **存储与策略**：`noBackupFilesDir/personal-context-prefs/pairs.tsv`（排除 Android 备份、Rime userdb、WebDAV），异步单线程原子写；上限 `2,000` 条、30 天半衰期时间衰减、单项分上限 `12.0`、确认次数 ≥ 2 且衰减分 ≥ 1.5 才生效、严格同字长保护。
- **接入**：仅在 `DirectRimeBackend` 确认整段上屏（`result.ready && result.generation == inputSession && result.commit == pending.chosen && result.preedit.isEmpty()`）且非隐私会话时记录；与静态 `LCP1` 开关独立，个人严格证据优先，未命中回退 `LCP1`。
- **设置持久化**：个人偏好与静态重排开关均使用应用偏好存储；进入或重建设置页读取已保存的选择，页面初始化不以默认值覆盖它。长按重置分别恢复个人偏好默认关闭、静态重排默认开启；清空个人词对记录不改变开关。
- **验证**：`PersonalContextPreferenceStoreTest` 与 `SettingsEntryNavigationTest` 等 58/58 JVM 用例通过；长期真实用户回放验收前保持默认关闭。

## 阶段 4 待办与后续方向

- **阶段 4（神经重排）**：暂不引入端侧 ONNX/四 ABI `.so`。重启前提：先评估**电脑离线小模型蒸馏／挖掘词对扩充 `LCP1` 静态表**（零运行库、零端侧功耗）；若确需端侧模型，须先完成模型/教师/语料许可与四 ABI 审计、冷加载与直接功耗对比，证明相对 `A2 + 阶段 3` 有显著额外收益。
- **A1 / SDK 升级**：补 `clear_commit_history(RimeSessionId)` C API 后再评估默认开启 Rime 原生 `contextual_suggestions: true`。
- **现有方案“联想”功能**：中文上屏后的接续词预测属于独立 Rime 资源功能，见 [PREDICTION.zh-CN.md](development/PREDICTION.zh-CN.md)。
- **短时确认上屏日志（S1）**：位于开发者“帮帮猞猁”组，默认关闭、手动持续开关、独立 `noBackupFilesDir/short-session-capture/sessions.db`，见 [CORRECTION_RESEARCH.zh-CN.md](CORRECTION_RESEARCH.zh-CN.md#可选使用样本)。

## 评测与工具入口

- 离线评估与语料审计命令：[CANDIDATE_RERANKING_EVALUATION.zh-CN.md](tools/CANDIDATE_RERANKING_EVALUATION.zh-CN.md)
- `LCP1` 导出：[export_lcp1.py](../tools/candidate-rerank-eval/export_lcp1.py)
- 真机影子与功耗脚本：[run_a2_device.py](../tools/candidate-rerank-eval/run_a2_device.py)、[run_root_power_perf.py](../tools/candidate-rerank-eval/run_root_power_perf.py)
