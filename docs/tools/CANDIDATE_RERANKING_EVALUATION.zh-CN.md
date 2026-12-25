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

完成一项重排后，先在开发集冻结候选身份、参数和模型，再以独立验证集分别采集基线和阶段版本。只有目标切片的配对区间下界高于零、整体质量和保护切片过门槛，并且同一 Android 设备上的延迟、CPU、内存、唤醒和直接能耗证据均通过，才把该项作为下一阶段基线。设备没有直接能耗测量能力时，能耗状态必须保持“未测”，阶段不能标为低功耗已验收。当前 GM1901 捕获只用于校验真实候选链路和采集格式；将其与自身比较所得零差值不是重排质量结果。
