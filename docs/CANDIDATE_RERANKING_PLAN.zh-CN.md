# 候选重排实施与评测计划

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [候选重排评测](tools/CANDIDATE_RERANKING_EVALUATION.zh-CN.md) · [整段拼音纠错方案](CORRECTION_RESEARCH.zh-CN.md) · [隐私政策](PRIVACY.zh-CN.md) · [致谢与许可](CREDITS.zh-CN.md)

更新日期：2026-12-26。本文只保留现行架构、实测结论、约束和待办；原始报告与过程日志位于被忽略的 `build/candidate-rerank/` 与 `docs/testing/`。

## 当前状态总览

| 阶段 | 功能 | 状态与开关 |
| --- | --- | --- |
| 1 | 宿主上下文与隐私许可管道 | **已完成**。`DirectRimeBackend` 唯一 owner 校验 `generation` / `candidateVersion` / 原生 `hostContextAllowed`；密码、敏感框、禁止学习、方案隐私模式和 Direct Boot 默认拒绝。 |
| 2 | A2 保守 Top-5 上下文词对重排（`LCP1`） | **已完成，默认开启**（`AppPrefs.Internal.contextPairRerankEnabled = true`）。位于「输入与候选 → 长句相关 → 上下文候选重排」，可随时关闭。 |
| 3 | 个人上下文偏好 | **已完成，默认关闭**（`AppPrefs.Internal.personalContextPreferenceEnabled = false`）。同组提供开关与「清空个人上下文偏好」。 |
| 4 | 神经重排（离线教师蒸馏 + 可选端侧 ONNX 模型） | **已完成**。离线 `Qwen2.5-1.5B` 教师蒸馏已扩充默认 `LCP1`（零运行库、零端侧功耗）；可选端侧 ONNX 神经重排（`NeuralRerankSettingsFragment` 独立设置页，`chinese-ime-tiny-rerank` `v1.0.0`）已接入并完成真机验证，默认关闭。 |
| 5 | 整句重排 | **后续独立评估**（超出本轮范围）。取决于锁定 `librime` SDK 是否具备足够的完整句候选与稳定全局身份。 |

## 核心设计约束

1. **单一 owner 与索引映射**：沿用 Kotlin → `DirectRimeBackend` → JNI → 锁定 `librime` SDK。重排绑定 `generation` 与 `publicationState.candidateVersion`（不绑每次按键抬起都会变的 `revision`）；显示位置通过 `activeRerankMap` 映射回真实 `nativeIndex`，绝不将显示序号直接交给 Rime。
2. **隐私与隔离**：密码／敏感编辑器、`IME_FLAG_NO_PERSONALIZED_LEARNING`、方案 `private_mode`／`_no_learning`、内部面板和 Direct Boot 拒绝读取宿主前文、拒绝读写个人偏好。
3. **保守回退**：只在 `lince`、`page == 0`、无纠错覆盖、非直接转发、同字长且存在严格正证据时调整 Top-5；未知、超时、失效或异常立即保持原始 Rime 顺序。
4. **分层职责（A1 结论）**：
   - `rime-lince` 方案侧保留 `contextual_suggestions` 交互开关；
   - Android 锁定 SDK 当前**无** `clear_commit_history` C API，普通会话复用会残留上一输入框的 `commit_history`。**TODO `[A1 / rime-sdk 升级]`**：下次升级 `rime-sdk` 时补原生 `clear_commit_history(RimeSessionId)` 并在 `Engine::clearSession()` 调用；在此之前 Android 端**不默认开启** Rime 原生 `contextual_suggestions: true`。

## A2 `LCP1` 实测结果

### 资产与实现

- **表文件**：[lince-context-pairs.bin](../app/src/main/assets/candidate-rerank/lince-context-pairs.bin)（旧 A2 基线为 `786,913` B / APK deflate `384,170` B，`17,380` 前文 / `48,118` 词对；现行版本已由阶段 4 离线蒸馏扩充并裁剪为 `768,717` B / APK deflate `330,805` B，`19,630` 前文 / `40,751` 词对，详见下方阶段 4）。仅含 `AISHELL-1 dev`、`KdConv train`、`CrossWOZ train`（均为 `Apache-2.0`）的相邻词整数共现计数与离线蒸馏权重，零测试集、零原文；声明见 [NOTICE.md](../app/src/main/assets/candidate-rerank/NOTICE.md)。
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

## 阶段 4：离线神经教师蒸馏扩充 `LCP1`（零运行库）

在桌面 RTX 5060 GPU 上使用 Apache-2.0 离线教师模型，严格只从训练／开发切分（`AISHELL-1 dev`、`KdConv train`、`CrossWOZ train`，剔除内部 5% `train-tune` 及全部验收／测试／验证切分，零泄漏）挖掘 `500,391` 条中文分句：

- **教师选择（内部 `train-tune` 3,000 组，词典 Top-1 基线 `78.63%`）**：
  - `Qwen/Qwen2.5-0.5B-Instruct`（`period` 前缀）：Top-1 `88.90%`，`tau=3.0` 精确率 `95.0%`；
  - `Qwen/Qwen2.5-0.5B` 基座：Top-1 `89.07%`，`tau=4.0` 精确率 `96.7%`；
  - **`Qwen/Qwen2.5-1.5B` 基座**（rev `8faed761d45a263340a0528343f099c05c9a4323`）：Top-1 **`89.53%`**，`tau=3.0` 精确率 **`96.0%`**、`tau=4.0` **`97.9%`**。
- **全量打分**：
  1. `184,527` 个观测同音竞争组（`668,806` 条唯一序列，含 `151,015` 组 `count=1` 稀疏组）：`6m56s`（`1,908 strs/s`）。
  2. `1,200 × 600` 高频上下文 × 易混同音网格（`713,293` 组，KV 缓存 + 边界合并精确回退）：`5m34s`（`3.9 ctx/s`）。
- **蒸馏与精确竞争闭包裁剪**（`distill_to_lcp1.py --mode rival_pruned`）：
  1. 保留全部 `emp >= 2`（含 4 字词，`63,443` 条），**绝不让教师覆盖实证词对**（避免把 `CrossWOZ` 领域词 `什么 景点` 改成 `什么 经典`）；
  2. 用 `Qwen2.5-1.5B` 验证并保留 `emp == 1` 词对（`gap <= 2.0`，`144,692` 条），过滤错字噪声；
  3. 仅对无实证观测的 `(ctx, pinyin, len)` 合入 `5,037` 条超高置信非默认同音优胜项（`margin >= 4.5`、`condLL >= -9.0`）；
  4. **精确竞争闭包裁剪**：移除同一上下文下无任何同音竞争对手的冗余词典 Top-1 项（`213,172 → 40,751` 条，剔除 `172,421` 条 / `80.9%`，行为零损失）。
- **现行资产**：[lince-context-pairs.bin](../app/src/main/assets/candidate-rerank/lince-context-pairs.bin)（**`768,717` B**，APK 内 deflate 压缩后 **`330,805` B**，`19,630` 前文 / `40,751` 词对；SHA-256 `83efc1efca0008dffddc22bf93ebc8e267a9b44853d6a57b5a85cf49e51b7148`），相比旧 A2 `LCP1`（`786,913` B / APK deflate `384,170` B）**体积更小（APK deflate `-53,365` B / `-13.9%`）**、零 Kotlin/JNI 改动。
- **GM1901 真机实测（`ConservativePairShadowDeviceTest`，锁定 `librime` SDK，APK SHA-256 `7c3e277c…32f3`）**：
  - `AISHELL-1`：`244 → 254/300`（`+10 / -0`，`+3.33 pp`），说话人 95% CI `[+1.42, +5.30]` pp / 上下文 `[+1.38, +5.52]` pp，`action=11` 映射 `60 + 10` 项 `0` mismatch / `0` unobservable，隐私与回退 `5/5` 通过。
  - `KdConv + CrossWOZ test`：`233 → 275/300`（`+42 / -0`，`+14.00 pp`），对话 95% CI `[+10.33, +18.00]` pp / 上下文 `[+9.44, +17.22]` pp，映射 `224 + 10` 项 `0` mismatch / `0` unobservable，隐私与回退 `5/5` 通过。
  - `KdConv-dev + CrossWOZ-val`：`227 → 273/300`（`+46 / -0`，`+15.33 pp`），对话 95% CI `[+11.33, +19.67]` pp / 上下文 `[+8.81, +16.80]` pp，映射 `239 + 10` 项 `0` mismatch / `0` unobservable，隐私与回退 `5/5` 通过。
- **全交互回归与实机验收（2026-12-26，OnePlus 7 `GM1901`）**：
  - 独立设置页 `NeuralRerankSettingsFragment`（`SettingsRoute.NeuralRerankSettings`）与 `SettingsEntryNavigationTest` / `NeuralRerankTest` 共 `57/57` 通过。
  - 用户侧应用内下载官方 `v1.0.0` `bge-small-zh-v15` 模型后，ADB 核验 `no_backup/neural-rerank/bge-small-zh-v15/{model.onnx,vocab-pruned.txt}` SHA-256 与目录完全一致，`libonnxruntime4j_jni.so` 加载正常，`personal-context-prefs/pairs.tsv` 正常写入，日志无神经重排 / ONNX 错误、OOM 或崩溃。
  - `ContextPairRerankDeviceTest#verifyLcp1LoadAndAllInteractivePaths` 在补齐对 `personalContextPreferenceEnabled` / `neuralRerankEnabled` 的隔离保存与恢复后通过（`OK (1 test)`，`66.581s`）；未隔离前一次运行在关闭 `LCP1` 后由实时 `bge-small-zh-v15` 接管 `不动产|dengji → 登记`，且隐私用例（`noLearning=true`）严格拦截并返回 `等级`。
  - 未测范围：新版蒸馏 `LCP1` 与启用端侧神经重排时的 root BMS 直接功耗对比尚未重跑（静态 `LCP1` 体积更小且沿用零运行库堆外缓冲实现）。

### 900 组真机 Top-5 基准对照（离线模拟 `ConservativePairReranker`）

| 方案 | 体积（raw / gz） | TOTAL（900 组） | vs 基线 | vs 旧 A2 | `AISHELL` | `KdConv+CrossWOZ test` | `val` |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Rime 基线 | — | `704/900` (`78.22%`) | — | — | `244` | `233` | `227` |
| 旧 A2 `LCP1` | `768 KB / 341 KB` | `779/900` (`86.56%`) | `+75 / -0` | — | `249` | `262` | `268` |
| 仅 `emp>=2` 竞争裁剪 | `155 KB / 67 KB` | `792/900` (`88.00%`) | `+88 / -0` | `+13 / -0` | `249` | `272` | `271` |
| **新版蒸馏 `LCP1`（现行）** | **`751 KB / 303 KB`** | **`802/900` (`89.11%`)** | **`+98 / -0`** | **`+23 / -0`** | **`254`** | **`275`** | **`273`** |
| 独立实时 `Qwen2.5-0.5B`（上界，`m>=2.0`） | ~300–500 MB + 4 ABI `.so` | `787/900` (`87.44%`) | `+90 / -7` | `+8`（含 7 回退） | `269` | `261` | `257` |
| 混合上界：新版 `LCP1` + 实时 `0.5B` 回退（`m>=2.0`） | `751 KB` + 端侧大模型 | `834/900` (`92.67%`) | — | `+39 / -7` vs 新 `LCP1` | — | — | — |

- **内部 `train-tune`（3,000 组）**：新版蒸馏 `LCP1` 为 `+244 / -4`（`98.4%` 精确率），比仅 `emp>=2`（`+198 / -4`，`98.0%`）多救回 `46` 例且零新增错误；比无 `exp` 的 `rp_g1`（`+240 / -4`）多救回 `4` 例且零新增错误。
- **关键结论**：单独端侧运行 `0.5B`/`1.5B` LLM 在保守阈值（`m>=2.0`）下**不如**零运行库的蒸馏 `LCP1`（`787` vs `802`）；但 **混合模式**（`LCP1` 未命中时回退轻量模型）在未覆盖的跨领域上下文上仍有显著收益。本项目不引入端侧 LLM，改为接入两个显式许可的微型 Cross-Encoder Transformer（`bge-small-zh-v1.5` MIT / `minirbt-h256` Apache-2.0，见下）。

## 阶段 4B：可选端侧 ONNX 神经重排（已完成，默认关闭）

- **运行库与设置页**：接入 `com.microsoft.onnxruntime:onnxruntime-android:1.22.0`（MIT，`arm64-v8a` / `x86_64` 全 16 KiB 对齐，`minSdk 23` 保留并按运行时 `API 24+` 保护）。参照 `Qwen 长句模型` 提供独立设置页 [NeuralRerankSettingsFragment.kt](../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/NeuralRerankSettingsFragment.kt)（`SettingsRoute.NeuralRerankSettings`，入口位于「输入与候选 → 长句相关 → 神经上下文重排（实验）」），支持开关持久化、模型选择、远程下载、本地 `.zip` 导入、删除与来源/许可跳转。
- **可选模型包**（不随 APK 打包、不改 `rime-lince` 子模块，保存在 `noBackupFilesDir/neural-rerank/`，固定发行 [`chinese-ime-tiny-rerank` `v1.0.0`](https://github.com/LIPiston/chinese-ime-tiny-rerank/releases/tag/v1.0.0)，严格字节数与 SHA-256 校验）：
  - `BAAI/bge-small-zh-v1.5`（MIT，裁剪词表 `INT8-full`，`12.93 MB` zip，GM1901 `9.8 ms` 2T / `6.4 ms` 4T，叠加 `LCP1` `m>=2.0` `838/900` `+37/-1`）
  - `hfl/minirbt-h256`（Apache-2.0，裁剪词表 `INT8`，`9.67 MB` zip，GM1901 `8.6 ms` 1T / `8.5 ms` CPU，叠加 `LCP1` `m>=2.0` `829/900` `+30/-3`）
- **混合异步路径**：仅在 `LCP1` 未命中且非隐私 `lince` 会话时异步推理，回填严格校验 `generation` / `candidateVersion` / `permissionRevision` / `context` / 候选集；`NeuralRerankDeviceTest` 在 GM1901 通过（`1.869s`）。

## 后续方向（本计划外）

- **A1 / SDK 升级**：补 `clear_commit_history(RimeSessionId)` C API 后再评估默认开启 Rime 原生 `contextual_suggestions: true`。
- **现有方案“联想”功能**：中文上屏后的接续词预测属于独立 Rime 资源功能，见 [PREDICTION.zh-CN.md](development/PREDICTION.zh-CN.md)。
- **短时确认上屏日志（S1）**：位于开发者“帮帮猞猁”组，默认关闭、手动持续开关、独立 `noBackupFilesDir/short-session-capture/sessions.db`，见 [CORRECTION_RESEARCH.zh-CN.md](CORRECTION_RESEARCH.zh-CN.md#可选使用样本)。

## 评测与工具入口

- 离线评估与语料审计命令：[CANDIDATE_RERANKING_EVALUATION.zh-CN.md](tools/CANDIDATE_RERANKING_EVALUATION.zh-CN.md)
- 离线神经蒸馏与 `LCP1` 导出：[mine_distill_candidates.py](../tools/candidate-rerank-eval/mine_distill_candidates.py)、[neural_teacher_score.py](../tools/candidate-rerank-eval/neural_teacher_score.py)、[neural_teacher_grid.py](../tools/candidate-rerank-eval/neural_teacher_grid.py)、[distill_to_lcp1.py](../tools/candidate-rerank-eval/distill_to_lcp1.py)、[export_lcp1.py](../tools/candidate-rerank-eval/export_lcp1.py)
- 真机影子与功耗脚本：[run_a2_device.py](../tools/candidate-rerank-eval/run_a2_device.py)、[run_root_power_perf.py](../tools/candidate-rerank-eval/run_root_power_perf.py)
