# 候选重排架构与实测文档

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [候选重排评测](tools/CANDIDATE_RERANKING_EVALUATION.zh-CN.md) · [整段拼音纠错方案](CORRECTION_RESEARCH.zh-CN.md) · [隐私政策](PRIVACY.zh-CN.md) · [致谢与许可](CREDITS.zh-CN.md)

更新日期：2026-12-26。候选重排的四个既定阶段（宿主上下文许可管道、`LCP1` 词对重排、个人上下文偏好、离线神经教师蒸馏与可选端侧 ONNX 神经重排）均已完成并经过真机验证；本文作为现行实现与实测记录维护，不再作为待办计划。原始报告与过程日志位于被忽略的 `build/candidate-rerank/` 与 `docs/testing/`。

## 实现总览

| 层次 | 能力 | 默认状态与入口 |
| --- | --- | --- |
| 上下文许可管道 | 宿主短前文（最多 16 个连续汉字）与隐私许可 | **默认拒绝隐私会话**。`DirectRimeBackend` 唯一 owner 校验 `generation` / `candidateVersion` / 原生 `hostContextAllowed`；密码、敏感框、禁止学习、方案隐私模式和 Direct Boot 均拒绝读取。 |
| 静态词对重排（`LCP1`） | 离线 `Qwen2.5-1.5B` 教师蒸馏 + 精确竞争闭包裁剪 | **默认开启**（`AppPrefs.Internal.contextPairRerankEnabled = true`）。位于「输入与候选 → 长句相关 → 上下文候选重排」，可随时关闭。 |
| 个人上下文偏好 | 本地确认上屏短前文词对记忆（30 天半衰期） | **默认关闭**（`AppPrefs.Internal.personalContextPreferenceEnabled = false`）。同组提供开关与「清空个人上下文偏好」。 |
| 可选端侧 ONNX 神经重排 | `LCP1` 未命中时的异步混合回退（`bge-small-zh-v1.5` / `minirbt-h256`） | **默认关闭**（`AppPrefs.Internal.neuralRerankEnabled = false`）。独立设置页 [NeuralRerankSettingsFragment.kt](../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/NeuralRerankSettingsFragment.kt)（`SettingsRoute.NeuralRerankSettings`，API 24+ 可见）。 |

## 核心设计约束

1. **单一 owner 与索引映射**：沿用 Kotlin → `DirectRimeBackend` → JNI → 锁定 `librime` SDK。重排绑定 `generation` 与 `publicationState.candidateVersion`（不绑每次按键抬起都会变的 `revision`）；显示位置通过 `activeRerankMap` 映射回真实 `nativeIndex`，绝不将显示序号直接交给 Rime。
2. **隐私与隔离**：密码／敏感编辑器、`IME_FLAG_NO_PERSONALIZED_LEARNING`、方案 `private_mode`／`_no_learning`、内部面板和 Direct Boot 拒绝读取宿主前文、拒绝读写个人偏好、拒绝触发神经重排。
3. **保守回退与同字长保护**：只在 `lince`、`page == 0`、无纠错覆盖、非直接转发、候选与 Top-1 同字长且存在严格正证据时调整 Top-5；防止短前缀候选（如 `在哪`）越级抢过完整词（如 `在哪里`）。未知、超时、失效或异常立即保持原始 Rime 顺序。
4. **分层职责**：
   - `rime-lince` 方案侧保留 `contextual_suggestions` 交互开关；
   - Android 锁定 SDK 当前**无** `clear_commit_history` C API，普通会话复用会残留上一输入框的 `commit_history`，因此 Android 端**不默认开启** Rime 原生 `contextual_suggestions: true`。

## 静态 `LCP1` 词对重排（含离线神经教师蒸馏）

### 现行资产与热路径

- **表文件**：[lince-context-pairs.bin](../app/src/main/assets/candidate-rerank/lince-context-pairs.bin)（**`768,717` B**，APK 内 deflate 压缩后 **`330,805` B**，`19,630` 前文 / `40,751` 词对；SHA-256 `83efc1efca0008dffddc22bf93ebc8e267a9b44853d6a57b5a85cf49e51b7148`）。相比早期纯计数版 A2 `LCP1`（`786,913` B / APK deflate `384,170` B，`17,380` 前文 / `48,118` 词对），体积更小（APK deflate `-53,365` B / `-13.9%`）。仅含 `AISHELL-1 dev`、`KdConv train`、`CrossWOZ train`（均为 `Apache-2.0`）的相邻词整数共现计数与离线蒸馏权重，零测试集、零原文；声明见 [NOTICE.md](../app/src/main/assets/candidate-rerank/NOTICE.md)。
- **加载与查找**：[ConservativePairTable.kt](../app/src/main/java/org/fcitx/fcitx5/android/core/ConservativePairTable.kt) 通过 `loadFromStream` 用 16 KB 临时缓冲直接读入堆外 `ByteBuffer.allocateDirect`（保持 APK 压缩、消除 Java 堆驻留）；查找为无分配 UTF-8 直接比对，Top-5 为无装箱插入排序。

### 离线蒸馏流程（零运行库）

在桌面 RTX 5060 GPU 上使用 Apache-2.0 离线教师模型，严格只从训练／开发切分（`AISHELL-1 dev`、`KdConv train`、`CrossWOZ train`，剔除内部 5% `train-tune` 及全部验收／测试／验证切分，零泄漏）挖掘 `500,391` 条中文分句：

- **教师选择（内部 `train-tune` 3,000 组，词典 Top-1 基线 `78.63%`）**：
  - `Qwen/Qwen2.5-0.5B-Instruct`（`period` 前缀）：Top-1 `88.90%`，`tau=3.0` 精确率 `95.0%`；
  - `Qwen/Qwen2.5-0.5B` 基座：Top-1 `89.07%`，`tau=4.0` 精确率 `96.7%`；
  - **`Qwen/Qwen2.5-1.5B` 基座**（rev `8faed761d45a263340a0528343f099c05c9a4323`）：Top-1 **`89.53%`**，`tau=3.0` 精确率 **`96.0%`**、`tau=4.0` **`97.9%`**。
- **全量打分与规则**（`distill_to_lcp1.py --mode rival_pruned`）：
  1. 打分 `184,527` 个观测同音竞争组（`668,806` 条唯一序列）及 `1,200 × 600` 高频上下文 × 易混同音网格（`713,293` 组）；
  2. 保留全部 `emp >= 2`（含 4 字词，`63,443` 条），**绝不让教师覆盖实证词对**（避免把领域词 `什么 景点` 改成 `什么 经典`）；
  3. 验证并保留 `emp == 1`（`gap <= 2.0`，`144,692` 条），仅对无实证观测的 `(ctx, pinyin, len)` 合入 `5,037` 条超高置信非默认优胜项（`margin >= 4.5`、`condLL >= -9.0`）；
  4. **精确竞争闭包裁剪**：移除同一上下文下无任何同音竞争对手的冗余词典 Top-1 项（`213,172 → 40,751` 条，剔除 `80.9%`，行为零损失）。

### 真机质量与映射（OnePlus 7 `GM1901`，锁定 `librime` SDK）

| 数据集（300 组） | 基线 Top-1 | 旧 A2 `LCP1` | **现行蒸馏 `LCP1`** | 救回 / 回退（vs 基线） | 聚类 95% CI | `action=11` 映射 |
| --- | --- | --- | --- | --- | --- | --- |
| `AISHELL-1`（新闻朗读） | `244/300` (`81.33%`) | `249/300` | **`254/300` (`84.67%`)** | `+10 / 0` | 说话人 `[+1.42, +5.30]` pp / 上下文 `[+1.38, +5.52]` pp | `60 + 10` 项，`0` mismatch |
| `KdConv + CrossWOZ`（`test`） | `233/300` (`77.67%`) | `262/300` | **`275/300` (`91.67%`)** | `+42 / 0` | 对话 `[+10.33, +18.00]` pp / 上下文 `[+9.44, +17.22]` pp | `224 + 10` 项，`0` mismatch |
| `KdConv-dev + CrossWOZ-val`（`val`） | `227/300` (`75.67%`) | `268/300` | **`273/300` (`91.00%`)** | `+46 / 0` | 对话 `[+11.33, +19.67]` pp / 上下文 `[+8.81, +16.80]` pp | `239 + 10` 项，`0` mismatch |

- **对照参考**：`Qwen .gram` + `contextual_suggestions: true` 在 `AISHELL-1` 300 组上实测为 `244 → 246/300`（`+7 / -5`，95% CI 跨 0，未显著）；内部 `train-tune`（3,000 组）上现行蒸馏 `LCP1` 为 `+244 / -4`（`98.4%` 精确率）。
- **早期失败留档**：纯新闻域表在日常对话上零样本为 `0/300`（0 误改）；未加同字长保护前曾出现 1 例短前缀越级回退（`总部|在哪里呢→在哪里`）。

## 个人上下文偏好

- **实现**：[PersonalContextPreferenceStore.kt](../app/src/main/java/org/fcitx/fcitx5/android/core/PersonalContextPreferenceStore.kt)。
- **存储与策略**：`noBackupFilesDir/personal-context-prefs/pairs.tsv`（排除 Android 备份、Rime userdb、WebDAV），异步单线程原子写；上限 `2,000` 条、30 天半衰期时间衰减、单项分上限 `12.0`、确认次数 ≥ 2 且衰减分 ≥ 1.5 才生效、严格同字长保护。
- **接入与优先级**：仅在 `DirectRimeBackend` 确认整段上屏（`result.ready && result.generation == inputSession && result.commit == pending.chosen && result.preedit.isEmpty()`）且非隐私会话时记录；与静态 `LCP1` 开关独立，个人严格证据优先，未命中回退 `LCP1`。
- **持久化验证**：开关均写入应用偏好存储，长按重置恢复各自默认值，清空词对记录不影响开关；`PersonalContextPreferenceStoreTest` 与 `SettingsEntryNavigationTest` 通过。长期真实用户回放验收前保持默认关闭。

## 可选端侧 ONNX 神经重排

### 架构与模型包

- **运行库**：`com.microsoft.onnxruntime:onnxruntime-android:1.22.0`（MIT，`arm64-v8a` / `x86_64` 全 16 KiB 对齐，`minSdk 23` 保留并按运行时 `API 24+` 保护）。不引入任何端侧 LLM。
- **独立设置页**：[NeuralRerankSettingsFragment.kt](../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/NeuralRerankSettingsFragment.kt)（`SettingsRoute.NeuralRerankSettings`，入口位于「输入与候选 → 长句相关 → 神经上下文重排（实验）」），支持开关持久化、模型选择、从官方 Release 下载并校验 SHA-256、本地 `.zip` 导入、删除及来源／许可跳转。
- **可选模型包**（不随 APK 打包、不改 `rime-lince` 子模块，保存在 `noBackupFilesDir/neural-rerank/`，固定发行 [`chinese-ime-tiny-rerank` `v1.0.0`](https://github.com/LIPiston/chinese-ime-tiny-rerank/releases/tag/v1.0.0)）：
  - `BAAI/bge-small-zh-v1.5`（MIT，裁剪词表 `INT8-full`，`12.93 MB` zip，推荐 2 线程）：GM1901 `batch=5, seq=10` 延迟 `p50` `15.7/9.8/6.4 ms`（1/2/4T），叠加 `LCP1` `m>=2.0` 达到 **`838/900`**（`+37/-1`）。
  - `hfl/minirbt-h256`（Apache-2.0，裁剪词表 `INT8`，`9.67 MB` zip，推荐 1 线程）：GM1901 `p50` `8.6/6.5/5.0 ms`（1/2/4T），叠加 `LCP1` `m>=2.0` 达到 **`829/900`**（`+30/-3`）。
- **混合异步路径**：仅在 `LCP1` 未命中且非隐私 `lince` 会话时由 `NeuralContextReranker` 单守护线程异步推理，回填前严格复核 `generation`、`candidateVersion`、`permissionRevision`、`context` 与候选集。

### 900 组真机 Top-5 基准对照

| 方案 | 体积（raw / gz） | TOTAL（900 组） | vs 基线 | vs 现行 `LCP1` | `AISHELL` | `KdConv+CrossWOZ test` | `val` |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Rime 基线 | — | `704/900` (`78.22%`) | — | — | `244` | `233` | `227` |
| 旧 A2 `LCP1` | `768 KB / 341 KB` | `779/900` (`86.56%`) | `+75 / -0` | — | `249` | `262` | `268` |
| 仅 `emp>=2` 竞争裁剪 | `155 KB / 67 KB` | `792/900` (`88.00%`) | `+88 / -0` | — | `249` | `272` | `271` |
| **现行蒸馏 `LCP1`（默认）** | **`751 KB / 303 KB`** | **`802/900` (`89.11%`)** | **`+98 / -0`** | — | **`254`** | **`275`** | **`273`** |
| `LCP1` + `minirbt-h256`（`m>=2.0`） | `+9.67 MB` 可选包 | **`829/900` (`92.11%`)** | — | **`+30 / -3`** | — | — | — |
| `LCP1` + `bge-small-zh-v1.5`（`m>=2.0`） | `+12.93 MB` 可选包 | **`838/900` (`93.11%`)** | — | **`+37 / -1`** | — | — | — |
| 离线参考：独立 `Qwen2.5-0.5B`（`m>=2.0`） | 未接入（~300–500 MB） | `787/900` (`87.44%`) | `+90 / -7` | `-15` | `269` | `261` | `257` |

## 真机验证与多场景功耗矩阵（2026-12-26，GM1901）

### 功能与日志核验

- **JVM 与许可**：`SettingsEntryNavigationTest` + `NeuralRerankTest` 共 `57/57` 通过；`:app:verifyMavenLicenseCatalog`（140/138）与 `:app:verifyPackagedLicenseLinks`（36 notices / 268 links）通过。
- **设备端回归**：`NeuralRerankDeviceTest` 通过（`1.869s`）；`ContextPairRerankDeviceTest#verifyLcp1LoadAndAllInteractivePaths` 在补齐对 `personalContextPreferenceEnabled` / `neuralRerankEnabled` 的隔离保存与恢复后通过（`OK (1 test)`，`66.581s`）。未隔离前的一次运行在关闭 `LCP1` 后由实时 `bge-small-zh-v15` 接管 `不动产|dengji → 登记`，且隐私用例（`noLearning=true`）严格拦截并返回 `等级`。
- **实机应用内下载与日志**：用户在 OnePlus 7 内直接从 `v1.0.0` 下载 `bge-small-zh-v15` 后，ADB 核验 `model.onnx`（`16,025,051 B`，SHA-256 `cbc6fce4…0d9c`）与 `vocab-pruned.txt`（`21,808 B`，SHA-256 `79996a12…55eb`）完全匹配；`libonnxruntime4j_jni.so` 加载正常，`personal-context-prefs/pairs.tsv` 正常写入；日志无神经重排／ONNX 错误、OOM 或崩溃。

### 多场景 root BMS 放电功耗实测

测试条件：全程放电（`AC=false, USB=false`），亮度固定 `43`，电量 `27% → 26%`，机身温度 **`30.9–31.1°C`**；传感器 `/sys/class/power_supply/bms/{charge_counter,current_now,voltage_now}`；单进程一次拷贝 18 阶段交错测试（核心 4 档正反两轮），临时脚本见 [RerankPowerMatrixDeviceTest.kt](../app/src/androidTest/java/org/fcitx/fcitx5/android/core/RerankPowerMatrixDeviceTest.kt)。

#### 日常输入节奏（`80ms/键`，每轮 30 组词）

| 模式 | BMS 均值功耗 | vs `all_off` | 每词能耗 | 进程 CPU/词 | 神经线程 CPU | 按键 P50/P95 | PSS 内存 | 救回 (`LCP1`+神经) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `all_off`（2 轮） | `1,501 mW` | — | `928 mJ` | `106 ms` | `0 ms` | `11.1 / 16.1 ms` | `224 MB` | `0 + 0` |
| **`lcp1_only`（默认，2 轮）** | **`1,449 mW`** | **`-3.5%`（噪声带）** | **`888 mJ`** | **`105 ms`** | **`0 ms`** | **`11.1 / 15.9 ms`** | **`232 MB`** | **`12 + 0`** |
| `lcp1_personal`（1 轮） | `1,511 mW` | `+0.7%`（噪声带） | `928 mJ` | `110 ms` | `0 ms` | `11.0 / 14.1 ms` | `212 MB` | `12 + 0` |
| **`lcp1_minirbt`（1T，2 轮）** | **`1,605 mW`** | **`+104 mW (+6.9%)`** | **`980 mJ`** | **`183 ms`** | **`2,375 ms`** | **`11.1 / 15.7 ms`** | **`255 MB`** | **`12 + 6`** |
| **`lcp1_bge`（2T，2 轮）** | **`1,681 mW`** | **`+180 mW (+12.0%)`** | **`1,045 mJ`** | **`356 ms`** | **`7,605 ms`** | **`11.2 / 16.3 ms`** | **`268 MB`** | **`12 + 6`** |
| `minirbt_only`（关 `LCP1`，1 轮） | `1,572 mW` | `+71 mW (+4.7%)` | `967 mJ` | `202 ms` | `2,930 ms` | `10.8 / 14.7 ms` | `252 MB` | `6 + 6` |
| `bge_only`（关 `LCP1`，1 轮） | `1,704 mW` | `+203 mW (+13.5%)` | `1,051 mJ` | `415 ms` | `9,240 ms` | `11.0 / 16.4 ms` | `270 MB` | `9 + 6` |

#### 快速连打压力（`10ms/键`，60 组词，每轮约 `7.5–7.8s`）

| 模式 | BMS 均值功耗 | vs `all_off` | 每词能耗 | 进程 CPU/词 | 神经线程 CPU | 按键 P50/P95 | PSS 内存 | 救回 (`LCP1`+神经) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `all_off` | `1,607 mW` | — | `203 mJ` | `81 ms` | `0 ms` | `8.9 / 11.1 ms` | `234 MB` | `0 + 0` |
| `lcp1_only` | `1,609 mW` | `+0.1%` | `190 mJ` | `79 ms` | `0 ms` | `8.8 / 12.1 ms` | `234 MB` | `24 + 0` |
| **`lcp1_minirbt`（1T）** | **`2,014 mW`** | **`+407 mW (+25.3%)`** | **`234 mJ`** | **`142 ms`** | **`3,960 ms`** | **`8.7 / 12.3 ms`** | **`252 MB`** | **`24 + 9`** |
| `lcp1_bge`（2T） | `2,415 mW` | `+808 mW (+50.3%)` | `280 mJ` | `232 ms` | `9,780 ms` | `7.8 / 13.6 ms` | `269 MB` | `24 + 3` |

#### 静置待机（`12s`，模型常驻内存、无按键）

| 模式 | BMS 均值功耗 | 进程 CPU | 神经线程 CPU | GC | PSS 内存 |
| --- | ---: | ---: | ---: | ---: | ---: |
| `idle_off` | `1,478 mW` | `19 ms` | `0 ms` | `0 / 0 ms` | `241 MB` |
| `idle_bge` | `1,496 mW` | `108 ms`\* | `0 ms` | `1 / 59 ms` | `263 MB` |
| `idle_mini` | `1,442 mW` | `18 ms` | `0 ms` | `0 / 0 ms` | `254 MB` |

*\*`idle_bge` 多出的 `108 ms` 来自 1 次 ART 后台 GC（`59 ms`），神经线程 CPU 为 `0 ms`。*

#### 功耗与选型结论

1. **默认 `LCP1` 与个人偏好**：日常与快打下 CPU、功耗、GC、延迟均与全关持平（零额外功耗）。
2. **待机零损耗**：两个神经模型常驻内存后静置期间神经线程 CPU 均为 `0 ms`，内存驻留增量约 `+22 MB`（`minirbt-h256`） / `+35–44 MB`（`bge-small-zh-v15`）。
3. **异步隔离不卡按键**：即使快打时后台线程跑满，`key P50/P95` 仍稳定在 `7.8–8.9 / 11.1–13.6 ms`。
4. **`LCP1` 混合短路省电**：相比关掉 `LCP1` 纯跑神经，`LCP1` 命中即跳过神经推理可省约 **`18%–19%`** 的神经线程 CPU。
5. **模型取舍**：`bge-small-zh-v1.5` 准确率最高（`838/900`），日常 `+180 mW`；`minirbt-h256` 日常仅 `+104 mW`，快打额外功耗仅 `bge` 的一半（`+407 mW`）且快打时救回更多候选（`9/12` vs `3/12`），更适合移动续航与快速打字。

（历史早期 R1/R2 优化前版本参考：R1 `readBytes`/装箱实现曾出现 `+6.1%` wall、`+7.2%` CPU、`+7.1%` 能耗及 `+1 GC`，经去装箱与堆外直接缓冲后收敛至噪声带。）

## 已知边界与后续可能方向

- **A1 / SDK 升级**：补 `clear_commit_history(RimeSessionId)` C API 后再评估默认开启 Rime 原生 `contextual_suggestions: true`。
- **整句重排**：取决于锁定 `librime` SDK 是否具备足够的完整句候选与稳定全局身份，不在本轮范围内。
- **相关功能**：中文上屏后的接续词预测见 [PREDICTION.zh-CN.md](development/PREDICTION.zh-CN.md)；短时确认上屏日志（S1）见 [CORRECTION_RESEARCH.zh-CN.md](CORRECTION_RESEARCH.zh-CN.md#可选使用样本)。

## 评测与工具入口

- 离线评估与语料审计命令：[CANDIDATE_RERANKING_EVALUATION.zh-CN.md](tools/CANDIDATE_RERANKING_EVALUATION.zh-CN.md)
- 离线神经蒸馏与 `LCP1` 导出：[mine_distill_candidates.py](../tools/candidate-rerank-eval/mine_distill_candidates.py)、[neural_teacher_score.py](../tools/candidate-rerank-eval/neural_teacher_score.py)、[neural_teacher_grid.py](../tools/candidate-rerank-eval/neural_teacher_grid.py)、[distill_to_lcp1.py](../tools/candidate-rerank-eval/distill_to_lcp1.py)、[export_lcp1.py](../tools/candidate-rerank-eval/export_lcp1.py)
- 轻量重排训练与 ONNX 导出：[train_tiny_reranker.py](../tools/candidate-rerank-eval/train_tiny_reranker.py)、[export_tiny_reranker_onnx.py](../tools/candidate-rerank-eval/export_tiny_reranker_onnx.py)
- 真机影子与功耗脚本：[run_a2_device.py](../tools/candidate-rerank-eval/run_a2_device.py)、[run_root_power_perf.py](../tools/candidate-rerank-eval/run_root_power_perf.py)
