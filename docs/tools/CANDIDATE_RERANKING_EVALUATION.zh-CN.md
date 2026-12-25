# 候选重排对照评测

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [候选重排实施计划](../CANDIDATE_RERANKING_PLAN.zh-CN.md) · [整段拼音纠错评测](CORRECTION_EVALUATION.zh-CN.md)

`tools/candidate-rerank-eval/evaluate.py` 只比较从真实 Android／native 链路捕获的候选顺序，不实现排序模型，也不接入产品代码。Android 测试 `DirectRimeFrontendTest.captureCandidateRerankCorpus` 可用内置合成开发集生成捕获文件；它通过真实 owner 读取候选，并对唯一目标候选做提交映射探测。2026-12-24 在 OnePlus 7 GM1901、Android 16/API 36、arm64-v8a 上捕获 42 个开发样本，候选均可用且 42/42 个映射探测匹配。2026-12-24 对上下文采集改动再次运行时，设备在测试完成前断开，未收到有效报告；该次失败不覆盖此前成功捕获。2026-12-25 关闭自动纠错并固定构建时间后，同一对 app／AndroidTest APK 两次捕获的 42 个样本与映射结果完全一致。此前未固定纠错配置的重复捕获曾出现 2/42 个候选集合差异；旧报告不带配置身份，不能与新报告混配，也不能把其差异直接归因于上下文。采集器每例只检查一个候选，未覆盖所有显示位置、分页或删除；该公开开发集不能作为独立验收集，最终默认关闭宿主采集的版本另行捕获后，42 个样本候选与前述受控捕获一致，42/42 映射探测匹配。采集器直接走 owner API，不读取宿主前文；宿主采集的正确性须另用触摸／编辑器测试验证。当前没有重排器，因此没有质量提升结论；已有独立的按键 API 冒烟耗时诊断，尚无配对性能或直接能耗验收结论。

## 捕获格式

输入是一个 JSON 文件：

```json
{
  "manifest": {
    "formatVersion": 1,
    "datasetId": "candidate-rerank-validation-v1",
    "datasetSha256": "<冻结语料的 SHA-256>",
    "device": {"tag": "device-a", "api": 35, "model": "example", "abi": "arm64-v8a"},
    "configuration": {"autoCorrection": false},
    "source": "<APK、源码、资源、模型和采集工具摘要>"
  },
  "cases": [
    {
      "id": "context-0001",
      "unitId": "intent-0001",
      "split": "validation",
      "kind": "target",
      "input": "nihao",
      "target": "目标词",
      "candidates": [
        {"text": "目标词", "nativeIndex": 4},
        {"text": "另一个词", "nativeIndex": 1}
      ],
      "fallback": null,
      "mappingChecks": [
        {
          "displayIndex": 0,
          "expectedNativeIndex": 4,
          "requestedNativeIndex": 4,
          "committedText": "目标词",
          "status": "matched"
        }
      ]
    }
  ]
}
```

冻结数据集文件需包含 `datasetId` 和 `cases`，每个 case 固定 `id`、`unitId`、`split`、`kind`、`target`，以及采集所需的 `input` 和可选 `targetNativeIndices`。比较命令会核对文件 SHA-256、数据集 ID、完整 case ID 集合和这些标签，避免只在两份捕获间声明相同 hash。目标字符串数组按集合语义核对，数组顺序不代表优先级。`unitId` 表示统计上相互独立的任务单元；同一意图、同一来源或轻微改写的一组样本应共用一个 ID。每个样本彼此独立时才给每项单独 ID。

`nativeIndex` 是真实 Rime 候选的全局序号，不能用显示位置代替。`target` 可为字符串、字符串数组或 `null`；需要消除同文字候选歧义时可增加 `targetNativeIndices`。提供 `targetNativeIndices` 后只按原生序号判定目标，即使候选文字重复也不会误判。目标为 `null` 且没有目标原生序号的样本只用于行为稳定性检查，不进入质量指标分母。候选数组允许为空，以保留真实“无候选”失败。`kind` 使用 `normal` 和 `protected` 时，工具会额外报告首选变化率。`fallback` 只有在采集器能观测该次回退时才填布尔值；缺少观察时为 `null`／省略，不冒充零回退。

捕获中的 `input` 必须与冻结数据集的输入逐项一致；这条校验防止测试参数与报告标签错位。捕获 manifest 可带 `device` 对象，至少固定 API、型号、ABI 和由测试运行者提供的稳定 `tag`。两份捕获都带设备身份时，比较器要求完全一致；只有单元测试夹具可以省略该字段，真实验收报告应带上它。

`manifest.configuration` 记录本次运行明确冻结的行为配置；当前要求 `autoCorrection` 为布尔值。比较器拒绝两边配置不同或只有一边带配置；两边都是历史无配置捕获时仍可比较，但报告 `configurationComparable=false`，不能据此证明配置已受控。不得给旧报告事后补配置以伪装可比。

每个候选的原生序号必须唯一且非负。每项映射检查的 `displayIndex` 是捕获顺序中的显示位置；`expectedNativeIndex` 必须与该位置候选的 `nativeIndex` 相同。采集器在重新读取的候选仍处于原显示位置、文字和序号均一致时，才调用受版本保护的选择 API。`requestedNativeIndex` 记录传给 API 的序号；`committedText` 记录实际收到的提交。`matched` 表示提交文字与该位置唯一候选相同，`mismatch` 表示实际提交文字不同，`unobservable` 表示候选变化、选择被拒或提交超时等情况使检查无法得出结论。重复文字候选也标为不可观测，因为提交文字无法区分同文候选。比较器分开报告已匹配、明确不符和不可观测数；不可观测不冒充映射错误，但只要存在不可观测项，就不能宣称完整映射验收通过。该探测验证真实选择调用路径与提交文字的一致性，不提供独立 native 序号读数。当前采集器对每个样本最多探测一个可区分候选；目标未出现在候选中时只由候选可用率体现，不构成映射通过。它不覆盖重排后每个显示位置、分页、删除或候选操作，因此不能单独作为完整交互映射验收。候选捕获发生在所有选择探测之前，探测造成的学习不会改变同一份捕获中的质量顺序。捕获文件只能使用冻结测试集，不得来自用户日志或个人输入记录。`manifest.source` 应写明源码、APK、资源、模型（如有）和采集器的固定身份与摘要，不写宿主机私人路径。

## 对照命令

```sh
python3 tools/candidate-rerank-eval/evaluate.py \
  build/candidate-rerank/baseline.json \
  build/candidate-rerank/context.json \
  --dataset app/src/androidTest/assets/candidate-rerank/seed-v1.json \
  --output build/candidate-rerank/context-report.json
```

当前只随仓库提供开发集和基线采集器，没有候选重排实现；采集器只生成 `candidate-rerank-baseline.json`，不会伪装成阶段版本。独立验证集尚未建立，因此现有捕获不能用于质量验收。设备测试结束时 Gradle 会清理测试应用；用仓库脚本在测试运行期间轮询并取回报告：

```sh
python3 tools/candidate-rerank-eval/capture_android.py \
  --device-tag gm1901-api36 \
  --correction off \
  --output build/candidate-rerank/baseline.json
```

脚本运行实机 AndroidTest 并在 Gradle 清理应用前取回报告；取回文件后仍等待 Gradle 正常完成，超时或非零退出不接受报告。`--serial` 同时约束 adb 和 Gradle 的 `ANDROID_SERIAL`。`--correction off|on` 默认 `off`，测试在 `finally` 中恢复原自动纠错设置；普通 Rime 菜单比较先使用 `off`，另行比较开启纠错时的结果。脚本在未提供 `BUILD_TIMESTAMP` 时使用 HEAD 提交时间，避免重复构建仅因当前时间产生不同 APK；源码、参数或其他输入变化仍会改变 APK，须核对实际摘要。测试记录应用 APK 与 AndroidTest APK 的 SHA-256。`--device-tag` 是不包含序列号等设备隐私的稳定手工标签；之后所有配对捕获须使用同一设备和标签。本次捕获标签为 `gm1901-api36`。BuildConfig 的提交号不表示未提交工作区内容已提交；存在修改时另存本轮 diff 摘要及 SHA-256，与 APK 和资源身份一起登记。同一版本互比只验证重复性；真实前后比较须在基线和阶段代码上使用相同采集工具与配置重新捕获。

报告包含目标标注样本数、候选可用率、Top-1、Top-3、MRR、配对 Top-1 差值及 95% bootstrap 区间、独立 `unitId` 数、候选集合变化率、正常和保护样本首选变化率、已观测回退率，以及映射检查、匹配、不符和不可观测数。少于 30 个独立统计单元时工具不输出区间；这只是防止极少样本制造虚假精度的最低限制，不表示 30 个样本足以支持阶段结论。没有目标标注的分组会输出空质量值，不会伪造为零分。区间只表示这组冻结样本上的配对不确定性；样本量和分层仍须在解码前登记。它也不能替代设备时延、CPU、内存、唤醒和直接能耗测量。明确映射不符或隐私隔离错误为零是保留阶段的硬条件；不可观测项必须单独解释，且不能被当成已通过。

工具测试：

```sh
python3 -m unittest discover -s tools/candidate-rerank-eval -p 'test_*.py' -v
```

## 只读上下文计数审计

`tools/candidate-rerank-eval/context_scores.py` 是离线的分数来源审计和合成开发输入评分器。它不接入 Android，不产生重排后的捕获文件，也不验证 Rime 候选的输入覆盖。源码为本项目独立实现，不依赖 CfIME／CyIME。使用仓库已有、带逐句署名的公开语料资源，不增加模型、运行库或 APK 资产：

```sh
python3 tools/candidate-rerank-eval/context_scores.py \
  --bundle rime/android/prediction \
  --output build/candidate-rerank/context-count-audit.json
```

输出目录须已存在，输出文件须不存在；工具拒绝覆盖旧实验。它检查 manifest 对 `entries.json`、`sources.json`、`attribution.tsv.bz2` 和来源声明登记的字节数／SHA-256，并检查语料来源和构建契约。校验以仓库固定 manifest 为信任起点，不代表任意外来 manifest 自带可信来源。报告另记工具、manifest、词对表及署名表摘要。

只接受整个上下文组均来自 `tatoeba-cmn-20261219` 的原始统计值，排除人工接续、混合来源和 `$` 通用兜底。当前固定资源有 7,881 个纯语料上下文、11,669 个词对，1,999 个上下文有至少两个候选。人工／混合／通用组分别为 264／17／1 个。计数表示规范化去重训练句中出现该词对的句数，构建时上限裁到 100,000；**不是普通 Rime 权重或校准概率**，不可与其他量纲相加，也不跨上下文、输入覆盖范围比较。Top4 裁剪意味着词对缺失是未知，不能当作零概率或负证据。

可用 `--requests <JSON文件>` 附加合成开发输入：

```json
{
  "purpose": "synthetic-development",
  "requests": [{
    "id": "example-1",
    "allowed": true,
    "context": "来接",
    "candidates": [
      {"text": "我们", "nativeIndex": 2},
      {"text": "我", "nativeIndex": 8},
      {"text": "未知", "nativeIndex": 9}
    ]
  }]
}
```

示例序号和菜单为合成输入；实际使用须保存请求来源及摘要。不要输入产品会话、私人日志或个人学习数据。每组至多 32 个候选，每文件至多 1,000 组；仅查询至多16个连续汉字的**完整精确上下文**，不自行取词尾或跨标点匹配。`allowed` 缺省为拒绝；它只是离线夹具字段，不能取代 Android 的原生许可。没有许可、上下文不匹配、来源被排除或缺少词对时，`clippedSentenceCount` 为 `null`。同文字候选仍分别保留原始序号，不据此证明选择映射或覆盖正确。

输出保留请求中的候选顺序和 `nativeIndex`，不生成显示顺序、质量指标或映射通过记录；`candidateOrderChanged`、`nativeCoverageVerified`、`qualityEvaluated` 均为 false。此格式会被真实候选比较器拒绝，不能冒充已运行的重排版本。当前先完成输入覆盖和自然上下文覆盖率核对，再决定是否进入产品影子评分。

## 0.4B 模型辅助开发实验（计划中）

执行状态（2026-12-25）：按用户决定仅更新计划，暂不下载模型或安装推理环境，不运行句子生成、候选评分和蒸馏。以下为后续恢复实施时的评测协议，不代表已有实验产物或通过结论。

此节是尚未运行的研究协议。第一候选为 [Qwen2.5-0.5B-Instruct](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct)，官方模型卡标注 0.49B 参数、中文在内的多语言支持和 Apache-2.0；精确 0.4B [ChunMengDie-1.0-0.4B](https://huggingface.co/XingChina/ChunMengDie-1.0-0.4b) 模型卡自述输出不稳定并不建议生产，仅可作弱模型对照。模型家族、权重、Tokenizer、量化和运行环境确定后，仍须登记文件摘要、核对实际许可证及数据来源；参数量不说明中文能力、推理速度或派生资产可分发性。尚未下载或运行这些权重。教师在离线机器运行，不增加 Android 运行库，不加载产品会话，也不读取个人日志。

### 合成句子与搭配表

生成请求按提示模板／主题／语体冻结，保存提示版本、参数、种子、模型摘要和逐条来源。去除精确及近重复句，按提示／主题来源组隔离 train/dev；审查异常文本和可能记忆复现。只从通过筛查的训练句构建有明确 `synthetic-model` 来源标记的上下文搭配表。评测报告至少给出句子数、重复率、人工抽查错误率、可用 Rime 候选组数、完整覆盖率、同音可比较组数、计数命中及未知／回退原因。该表用于开发探索，不能与自然语料计数混成同一分布，也不能证明用户意图。

### 真实菜单候选评分与蒸馏

从固定真实菜单捕获请求，保留 `input`、独立提供的上下文、候选文字和 `nativeIndex`，不可让教师添加或改写候选。对同一组候选做顺序置换和重复评分，以测位置偏见、稳定性和模板敏感性；另包括误导／无关上下文及保护样本。保存教师版本、完整模板、分数／软标签和所有回放结果，再只用 train 生成小型蒸馏表或轻量评分器，dev 只用于冻结选择与阈值。报告教师耗时不等于手机耗时；另测最终资产大小、查询复杂度、未知回退和候选映射。

两项产物分开保存和标注来源，禁止把合成句当真实用户目标、把教师分数当独立标签，或在两个实验之间循环生成证据。真实 Rime 候选请求能证明菜单可用性，不自动证明哪个候选符合用户意图。质量验收仍要求此前未参与生成、提示、蒸馏或调参的独立目标集和真实基线捕获；已揭盲的 Tatoeba test 不可复用。所有原始／派生资产放在被忽略的 `build/candidate-rerank/`，仓库只保留工具、协议和不含样本正文的摘要。

完成一项重排后，先在开发集冻结候选身份、参数和模型，再以独立验证集分别采集基线和阶段版本。只有目标切片的配对区间下界高于零、整体质量和保护切片过门槛，并且同一 Android 设备上的延迟、CPU、内存、唤醒和直接能耗证据均通过，才把该项作为下一阶段基线。设备没有直接能耗测量能力时，能耗状态必须保持“未测”，阶段不能标为低功耗已验收。当前 GM1901 捕获只用于校验真实候选链路和采集格式；将其与自身比较所得零差值不是重排质量结果。

## 完整输入覆盖审计（C1-A）

`Native.auditCorrectionCoverage(generation, revision, timeoutMs)` 是仅供测试／诊断使用的有界入口，不接入普通候选更新、选择映射、偏好或学习数据库。诊断开关默认关闭；未显式调用 `Native.setCoverageAuditEnabled(true)` 时，审计在读取会话、输入或修订前直接返回 `status=unavailable`、`reason=diagnostic-disabled`，普通调用不能创建探测会话。测试应用中的诊断开关只在本轮隔离审计期间打开，结束前关闭。

审计在唯一 owner 下串行运行，读取真实菜单前 32 项（多读一项判断截断），并保留每项真实原生全局序号、文字、注释及前后状态。私密探测会话设置 `private_mode`、`_no_learning` 和 `_lince_correction_probe`；独立 oracle 会话只设置私密／不学习、关闭 LC1 过滤，用于重放同一原始输入。探测／oracle 菜单各最多扫描 256 项；超过即标记截断，截断菜单中的同文唯一或缺失都保持未知。当前只接受 `lince`、`double_pinyin`、`double_pinyin_flypy`；其他方案返回 `unsupported`，不创建探测会话。

`LC1:start:end:weight` 的 `start`／`end` 是**原始输入的 UTF-8 字节跨度**，`start` 必须为 0，完整覆盖要求 `end` 等于本次原始输入的字节长度；码点数与 UTF-16 单元数是独立身份统计，不代替字节跨度。RimeComposition 的长度是 preedit 字节跨度（例如 `ni hao` 为 6），不能与原始输入（`nihao` 为 5）假定等长；资格检查分别核对 raw input 的 caret 字节数与 composition 的选中／光标跨度。生产纠错的 24 字节输入预算保持不变，25 字节直接返回 `unsupported/input-too-long`。权重只沿用既有合法范围检查，不做上下文评分或概率解释。

真实候选与私密探测只按**同一原生序号上的菜单前缀对齐**关联：在输入、方案和选项状态一致的前提下，从序号 0 起逐项核对原生序号与文字，任何位置不一致都使该例所有行保持 `unavailable/probe-correspondence`。同文候选、仅文字相等但位置不同、同文不同覆盖、前缀与完整冲突、缺少 LC1、格式／权重非法、超时、过期、选项不一致和扫描截断分别记录，不推断为已关联；探测序号只作为单独列记录，不冒充真实序号。oracle 同样要求菜单前缀对齐，并在每个候选重放前清理 composition／待读 commit，重新输入原始串；通过 `highlight_candidate` 和 `get_candidate_preview` 读取选中项文字与 `text_after_selection` 原始后缀，核对 LC1 跨度，再在临时会话中选取对应原生序号。完整覆盖要求实际提交等于候选文字且剩余输入为空；前缀要求无提交、composition 仍存在、输入未变且预览后缀与 LC1 `end` 一致。原会话只调用读取 API，不调用选择、输入、选项或提交 API；前后比较输入、光标、菜单、选中位置、修订和状态，任一变化记为 `stale` 并保留。临时探测／oracle 会话在结束时销毁。

原始流格式版本为 `C1A format=1`，每例包含 `#CASE`、`COV1` 头、固定 14 列 `R<TAB>...` 候选行；无行拒绝例记录 `#UNSUPPORTED`，诊断门控拒绝记录 `#GATE disabled`。汇总器生成带 `formatVersion=1` 的逐候选 JSON 报告，保留 `casesDetail` 中的每行真实序号、种类、LC1 跨度／权重、oracle 状态、提交／剩余输入和原因，同时按方案统计完整、前缀、缺失、歧义、缺失／非法元数据、截断、超时、过期、不可观测、假阳性（oracle 矛盾）、未知、截断和超时例数。未知和不可观测不计为通过；`fullContradictedCount` 是完整覆盖声明的假阳性数，`partialContradictedCount` 是前缀声明的矛盾数，`fullUnobservableCount` 是不可观测数，截断分别按真实菜单 32 项、探测／oracle 256 项和超时例报告。

可复现命令：

```sh
python3 tools/candidate-rerank-eval/capture_coverage_android.py \
  --serial <设备序列号> \
  --output-dir build/candidate-rerank/c1-a --timeout 1200

python3 tools/candidate-rerank-eval/coverage_audit.py \
  build/candidate-rerank/c1-a/lines.tsv \
  --dataset app/src/androidTest/assets/candidate-rerank/seed-v1.json \
  --output build/candidate-rerank/c1-a/coverage-report-v1.json
```

`capture_coverage_android.py` 在 Gradle 清理测试应用前取回 `lines.tsv`、`identity.txt`、APK 摘要、设备身份、源码 diff／未跟踪文件摘要和测试日志；测试使用隔离 profile，不读取用户日志、个人词库或私人输入，不卸载、清空或重置个人应用。固定配置为关闭自动纠错、不配置 Qwen 模型、不下载模型；不改变普通候选顺序、学习、词汇联想、`select_character`／以词定字或 SDK／资源子模块。审计成本仅记录本轮实际设备运行时间与方法；功能通过不等于时延、低功耗或直接能耗通过，直接能耗未测。

## 自然上下文覆盖与离线影子评分（C1-B）

与计数工具同属源码独立实现的离线工具，不接入 Android 候选显示路径，不改写普通顺序。既有 `build/candidate-rerank/public-context-requests-v1.json` 的 `contextSelection` 明确写着“查看捕获菜单后选匹配数最多的前文”，属于反向挑选最有利前文的开发实验；它不能作为 C1-B 自然上下文覆盖或验收证据，本阶段不采用。

C1-B 先用提前写好的 42 个自然中文前文（按冻结的公开开发目标手写，不看菜单和计数命中）与冻结候选捕获生成固定请求文件；候选身份只取自既有冻结捕获的前 32 项，覆盖证据随后由 C1-A 报告独立关联。请求文件必须以独占方式创建并记录 SHA-256，首次评分后不得修改。离线影子快照使用 `generation`、`revision`、`candidateVersion`、`schema`、每个候选的 `nativeIndex`／`text`，离线夹具的身份值不是产品发布的实际版本号。

```sh
python3 tools/candidate-rerank-eval/c1b_prefixed_requests.py \
  --seed app/src/androidTest/assets/candidate-rerank/seed-v1.json \
  --capture build/candidate-rerank/context-gated-capture.json \
  --output build/candidate-rerank/c1-b/pre-fixed-requests-v1.json

python3 tools/candidate-rerank-eval/c1b_context_audit.py \
  --bundle rime/android/prediction \
  --requests build/candidate-rerank/c1-b/pre-fixed-requests-v1.json \
  --coverage build/candidate-rerank/c1-a/coverage-report-v1.json \
  --output build/candidate-rerank/c1-b/c1b-context-shadow-report-v1.json
```

`c1b_context_audit.py` 只在 C1-A 例状态为 `ok`、输入和方案一致、真实序号与文字同时匹配、候选行 `kind=complete`、`oracleStatus=verified-complete`、`probeStart=0` 且 `probeEnd` 等于输入 UTF-8 字节长度时计入完整覆盖；前缀、截断、缺失或身份不符都保持输入覆盖未知。上下文只接受完整精确的连续汉字（至多 16 字）；人工、混合、通用来源排除，未知上下文、缺失词对和隐私拒绝保持未知，不当作零分或负证据。报告分别给出自然上下文组数、同源纯语料组数、完整覆盖候选数、计数命中数、可比较候选组数，以及缺失／隐私拒绝／来源排除／输入覆盖未知和扫描截断的候选数。至少两个**同上下文、同来源量纲、身份明确且独立完整覆盖**的候选才构成可比较组；否则 `blocking.dataInsufficient=true`、`blocking.canAdvanceToC1C=false`，保持离线。

`context_scores.py` 增加仅测试／离线可用的影子评分函数 `ContextCountSource.shadow_score(...)` 与 `apply_shadow_result(...)`。结果回带不可变快照身份和逐候选计数；许可拒绝、上下文无效或来源排除、候选少于两个、缺词对、提供方结果长度不符或含 NaN／越界值、超时、评分后快照代次／修订／候选版本／方案变化、候选集合或顺序变化、许可撤销或修订变化，全部丢弃并返回当前快照原顺序。相同分数按原 Rime 顺序稳定保持，不产生产品换序。离线报告只记录影子尝试和回退原因，`candidateOrderChanged`、`productIntegrated`、`qualityEvaluated`、`directEnergyMeasured` 均为 false。

本轮 42 组手写自然前文均未在公开 Top4 计数组中出现（`unknownContextGroups=42`），因此 `sameSourceCorpusGroups=0`、`countHits=0`、`comparableCandidateGroups=0`；42 组菜单均超过 32 项，请求只保留前 32 项并记录 6,214 个未扫描候选；1,344 个候选槽中 177 个有完整覆盖证据，1,167 个保持覆盖未知（前缀 751、截断 416）。影子评分 42 次全部因未知上下文回退，0 次应用。该结果只证明当前公开计数表与自然前文需求、完整覆盖和菜单窗口之间存在数据缺口，不能用于质量、时延或能耗结论；不进入 C1-C。

### 语料同音请求生成与完整计数审计（C1-B-v2）

`tools/candidate-rerank-eval/c1b_v2_corpus_requests.py` 仅从仓库内已固定、逐句署名的 `tools/lince/prediction/resources/data/tatoeba-cmn-20261219.tsv.bz2`（CC-BY-2.0-FR）`train` 切分构建非 Top4 截断的同句相邻词对计数表（严格隔离 `dev`／`test` 句桶与上下文桶），并与只读 `rime/rime-lince/cn_dicts/{base,ext}.dict.yaml` 拼音表交叉生成“同上下文 + 同拼音 + ≥2 个不同候选”的冻结请求集。生成过程不读取任何真实 Rime 菜单、不使用违规后缀匹配、不混入 `lufsx-overrides.tsv` 或通用兜底，并以独占方式写出文件。工具同时输出与公开 Top4 `entries.json` 的截断对照，以及词典相对 `rime/android/prediction/manifest.json` 的 SHA-256 漂移标记；若提供 `--coverage <c1a-report.json>`，则按 `complete` + `verified-complete` + `probeStart=0` + `probeEnd=inputBytes` + 唯一文字精确关联。

```sh
python3 tools/candidate-rerank-eval/c1b_v2_corpus_requests.py \
  --corpus tools/lince/prediction/resources/data/tatoeba-cmn-20261219.tsv.bz2 \
  --lock tools/lince/prediction/resources/data/sources.lock.json \
  --dict rime/rime-lince/cn_dicts/base.dict.yaml \
  --dict rime/rime-lince/cn_dicts/ext.dict.yaml \
  --manifest rime/android/prediction/manifest.json \
  --top4-entries rime/android/prediction/entries.json \
  --requests-output build/candidate-rerank/c1-b-v2/tatoeba-train-homophone-requests-v2.json \
  --audit-output build/candidate-rerank/c1-b-v2/c1b-v2-audit-report.json
```

25 组冻结 C1-B-v2 请求已完成 GM1901 隔离 C1-A 覆盖审计：通过 `capture_coverage_android.py --requests-v2` 与 `CandidateCoverageAuditDeviceTest#auditedInjectedRequestsCoveragePreservesTheRealSession` 纯 ASCII 参数注入，得到 `coverageCasesMatched=25`、`completeCoverageCandidates=31/51`、`comparableCandidateGroups=15/25`、`oracleCoveragePending=false`（10 组因 probe/oracle 256 项触顶保持未知）。完整词对计数仍是规范化去重训练句的出现次数，不是校准概率，也不接入生产排序；因样本来自 `train` 且规模有限，**`canAdvanceToC1C` 仍为 `false`**。

### 严格 Held-Out 评测协议（`train`/`dev`/`test`）

`tools/candidate-rerank-eval/heldout_eval.py` 按规范化唯一句子 SHA-256 切分 `tatoeba-cmn-20261219.tsv.bz2`（`test` 0..9、`dev` 10..19、`train` 20..99），显式校验 `sentenceLeakageCount=0` 并统计作者重叠；候选请求与排序权重仅由 `train`（`min_count=2`）与只读拼音词典生成，不读真实 Rime 菜单，也不因 `dev`/`test` 缺失观测而丢弃分组。未接入真实 Rime 候选顺序时，基线明确标为 `alphabetical-placeholder-no-rime-capture`。配对 cluster bootstrap 估计量为 **`equal-weight-context-mean-paired-delta`**（先求每个独立 `context` 的组内平均配对差值，再对各 `context` 等权有放回抽样），独立观测上下文少于 30 时输出 `null`。已揭盲的 Tatoeba `test` 仅作探索性协议验证，不得重新包装或改阈值重跑。

```sh
# 1. 仅跑 dev 并冻结请求集
python3 tools/candidate-rerank-eval/heldout_eval.py \
  --corpus tools/lince/prediction/resources/data/tatoeba-cmn-20261219.tsv.bz2 \
  --lock tools/lince/prediction/resources/data/sources.lock.json \
  --dict rime/rime-lince/cn_dicts/base.dict.yaml \
  --dict rime/rime-lince/cn_dicts/ext.dict.yaml \
  --requests-output build/candidate-rerank/heldout-v1/requests-heldout-protocol-v1.json \
  --report-output build/candidate-rerank/heldout-v1/dev-report-v1.json

```

Tatoeba 这份 test 已按冻结请求运行并揭盲，不能再执行 `--run-test`、更换阈值重跑或把它重新标记为新验收集。对尚未揭盲的新语料，应先固定语料及哈希、作者／来源切分、请求集哈希和开发参数，再将 `--run-test` 用于一次性验收；请求与报告必须写入新的独占目录。30 个独立上下文只是 bootstrap 输出区间的最低门槛，不代表样本量已满足统计功效或产品质量验收。

### 独立中文验收语料准入校验（Intake Validator）

`tools/candidate-rerank-eval/corpus_intake.py` 是供未来接收外部许可语料（如 Common Voice `zh-CN`、AISHELL-1、`zhwiki` 或用户原创语料）使用的离线准入校验器，**不下载外部数据、不读取真实 Rime 菜单、不宣称质量通过**。外部语料的实际来源与许可须由用户／维护者提供并确认；已揭盲的 Tatoeba `test` 不可重新包装为新验收数据。

- **输入格式**：UTF-8 TSV（含表头）。必填列：`sentence_id`、`text`、`source_group`、`license`；可选列：`source_url`、`split`。
- **切分与拒收规则**：默认不信任外部 `split`，工具统一按 `sha256(source_group)[:8] % 100` 重算（`acceptance` 0..19、`development` 20..99），并保留原始 1-indexed 行号拒收空文本、缺 `sentence_id`／`source_group`／`license`、非中文目标句、重复 `sentence_id`、重复规范化句子，以及显式 `split` 中出现的跨切分句子泄漏与 `source_group` 跨 `acceptance`/`development` 重叠。
- **门槛语义**：输出的 manifest JSON 仅报告数据侧检查；`30` 个独立 `source_group` 只是 **bootstrap 最低门槛，不是充分样本量**。C1-B 独立验收还要求至少 30 个可观测上下文组、每组至少两个同音候选经真实 Rime 菜单与隔离 C1-A oracle 验证完整覆盖。

```sh
python3 tools/candidate-rerank-eval/corpus_intake.py \
  --input <外部语料intake.tsv> \
  --source-url <官方来源与许可URL> \
  --output build/candidate-rerank/intake-manifest.json
```
