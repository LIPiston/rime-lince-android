# 本地构建与 Android Rime SDK

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [项目介绍](../../README.md) · [发行规则](../RULES.zh-CN.md#许可签名与发行)

## 构建环境与常用命令

运行与编译使用 Java 17。版本唯一来源：[Versions.kt](../../build-logic/convention/src/main/kotlin/Versions.kt) · [gradle-wrapper.properties](../../gradle/wrapper/gradle-wrapper.properties) · [libs.versions.toml](../../gradle/libs.versions.toml)。

`BUILD_ABI` 优先于 `-PbuildABI`，均未设时构建全部受支持 ABI。本地只构建 Debug／AndroidTest，**禁止本地构建 Release**；发行走 [GitHub Actions](../RELEASING.zh-CN.md)。

```sh
git submodule update --init native/rime-prelude rime/rime-lince
./prepare_personal_build.sh
./gradlew -PbuildABI=arm64-v8a :app:assembleDebug
python3 tools/lince/bundle.py audit app/build/outputs/apk/debug/*.apk
python3 tools/verify-direct-rime-apk.py app/build/outputs/apk/debug/*.apk
python3 tools/audit-direct-rime-link.py app/build/outputs/apk/debug/*.apk --build-root app/.cxx --prebuilt native/rime-sdk
```

Windows 使用 `gradlew.bat` 与 Python 3；无 Bash 时先初始化子模块，再运行 `gradlew.bat prepareRimeSdk`。

## 固定来源与资源基线

| 资产 | 来源与说明 |
| --- | --- |
| SDK | [rime-sdk.lock.json](../../native/rime-sdk.lock.json) 固定 [LIPiston/librime](https://github.com/LIPiston/librime) 正式四 ABI 版本 `android-sdk-20270102-1`（`a8159a3abe5242fa28daaf99a108322b5c2f966e`，上游 librime 1.19.2 `4e056fe1ee3bf55b92c53835f661919c499e98c2`）与 ZIP SHA-256；`prepareRimeSdk` 校验解包至 `native/rime-sdk/`（缓存于 `GRADLE_USER_HOME/caches/rime-sdk/`）。Android 适配继承自 [SandyYuR/librime](https://github.com/SandyYuR/librime)。 |
| 预设 | `native/rime-prelude` 提供共享标点与按键预设。 |
| 方案资源 | `rime/rime-lince` Gitlink 当前为 `72c05601a6507b353da4dfb100721c7653b10a8a`，[bundle-policy.json](../../rime/bundle-policy.json) 基线 `resourceEpoch` 为 `31`；SDK 锁摘要参与资源清单摘要，切锁时同步递增序号。当前方案节点见[方案与资源节点](../architecture/backend/schemas.md)。 |
| 英语词库 | 固定 SCOWL 输出，见 `rime/rime-lince/others/docs/English-Dictionary.md`（与 `SCOWL-Copyright.txt` 随 APK 打包）。 |
| 排除项 | `excludedFiles` 排除搜狗热词数据；源码归档在 `SOURCE_ARCHIVE.json` 的 `omittedFiles` 记录详情。 |

**资源序号公式**：`resourceEpoch × 1,000,000 + 基线后提交数`（固定基线构建提交数为 0）。

- 本地 Debug 使用固定 Gitlink 基线，不因上游 `main` 前移或断网阻断。
- CI／发行在开始阶段拉取一次上游 `main` 快照（须为 Gitlink 后继），写入临时索引与 `resource-selection.json`，不提交或推送。
- 需在本地显式测试上游快照时运行 `python3 tools/lince/update_source.py select`（完成后记得还原临时调整的 Gitlink 与策略）。
- Android 覆盖为双拼 26／14 键及首道双拼追加共享 `double_pinyin_preedit` 开关（默认关闭显示按键原码，开启解出全拼），详见[方案与资源节点](../architecture/backend/schemas.md)。

## 安装与首次初始化

- 包名：`io.github.lipiston.rimelince`（Debug `.debug`），与中州鹅数据独立。
- 首次解锁为空内部 profile 或仅含个人数据的内部恢复目录离线部署内置方案；可经引擎设置重新部署。
- Manifest 保留 `${applicationId}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` 供 AndroidX（API 23–32）注册非导出广播接收器，**不可移除**。
- 版本或资源变更时完整替换受管理方案树与过时缓存；仅暂留仍有当前词典源的 table／reverse 二进制供 Rime 校验。保留 userdb、同步快照、短语、统计、模型与安装标识；按方案保留 Qwen 长句模型开关与可识别模糊音差异并重建 custom。失败按事务日志回滚。
- 备份默认名 `rime-lince_<UTC>.zip`（加密为 `.fcbak`），仅包含应用设置、外观、剪贴板与 `*.userdb.txt` 同步快照，不含方案树或二进制 Rime 数据库。恢复时统一过滤，快照在目录正常启用时由 owner 按原词库名合并（只有二进制词库的旧包无法恢复学习记录）。

## 输入纠错

- **搜索与触发**：仅 26 键全拼、自然码、小鹤（及策略允许的双拼）触发。`PinyinCorrection` 按合法音节与加权编辑代价（邻键、漏打、多打、重复、相邻颠倒，以及固定非邻键混淆 h→f、l→n、n→l）在 `Dispatchers.Default` 生成变体；全拼生成最多 48 条（非放宽路径仅发送前 32 条），双拼最多 96 条，邻键距离可读取当前 26 键静态键盘几何，双拼仅在 raw 含 `'` 分隔符时附加最多 16 条长度变化变体且不挤占等长配额。在 `spatialTouchEnabled` 开启且非隐私会话中，当前干净全 `BASELINE` 触点的归一化残差仅在该次评分内保守修正相邻替换代价（有界、下限不为零）；含退格、重定向、撤权、隐私会话或任何不匹配时严格回退静态几何，残差不落盘、不入日志。固定非邻键混淆仅按输入字母到目标字母单向生效，单次替换代价固定为 1.25，不依赖键盘几何且不受残差影响；键位距离不超过 2.0 时仍以键盘邻键代价（含残差修正）为准。全拼 `lince` 结合 `lince-correction-prior.bin`（`LCP1` 音节搭配先验，由 [correction_prior.py](../../tools/lince/correction_prior.py) 生成）在 DP 内增量累积 `O(1)` 音节目录／搭配代价（`priorWeight=0.1`），`Variant.editCost` 始终为纯键盘代价，最终排序仍使用精确 `prior.cost`，表不可用时回退原顺序。全拼生成使用 `maxEdits=4`、`maxFullVariants=48`；仅当 `modelActive && !isFullySegmentable(raw) && raw.length >= 8` 时对长坏串放宽：发送全部 `editCost <= 2.0` 候选并另加最多 16 条 `(2.0, 4.5]` 低代价候选、载荷首行加 `#relax-unsegmentable` 使 native 探测上限升至 4.5；否则只发送 `editCost <= 2.0` 的前 32 条且不加头。双拼维持原生成与透传行为，不套用该过滤、截断或头。
- **评分与竞争**：生成覆盖在 `uniquifier` 后追加 `lince_correction_score.lua`，仅在临时私密／不学习探测会话输出 `LC2` 覆盖范围、Phrase／Sentence 权重、候选类型与码点长度（解析同时兼容 `LC1`）。native 在 24ms 软预算内按实际生效状态评分并与原拼写前 32 项归并，最多保留 3 个纠错词：实时 schema 启用上下文语言模型（`translator/contextual_suggestions=true` 且 `grammar/language` 对应的 `<lang>.gram` 在 user/shared 目录实际存在）时使用 model-on 参数 `weight − 4.5 × 键盘编辑代价`、完整覆盖原拼写让位余量 2 分，并在完整首位权重有限时跳过低于 `originalTop − 6` 的候选；模型未启用、配置不可读或 `.gram` 缺失时严格回退 model-off base 参数 `weight − 6 × 键盘编辑代价`、让位余量 3 分且不启用丢分窗口；全拼对角斜率随同一状态取 0.5（base）或 0.15（model-on），双拼单键编辑代价不变。完整覆盖原输入的 `LC1`／`LC2` 候选（含同文提升）必须按上述余量严格领先才会让位，且在原菜单存在有效完整覆盖时每个剩余原候选前最多插入 1 个纠错词以避免连续顶飞前排（纯前缀覆盖仍可连续置前）；全拼 `lince` 输入含 `'` 时保护首位原候选不被任何纠错顶替（第 2 位起仍正常竞争，同文提升不隐藏首位），双拼不受该保护影响；原首位若为完整匹配 ASCII 词库项则跳过纠错覆盖。全拼 `lince` 在探测前默认跳过 `editCost > 2.0` 的变体（W11 `heldout-v5` validation 373 行实测降低无效候选与预算耗尽）；仅当载荷首行带 `#relax-unsegmentable` 且 native 判定 `modelActive`、全拼、原输入长度 `>= 8` 时上限放宽至 4.5，其余情况静默维持 2.0。该上限仅限全拼，双拼保留既有 `duplicate=2.0`／`deletion=3.0`／`insertion=3.5` 单键编辑能力，不套用 2.0/4.5 剪枝。每种拼写单遍探测 native 前 2 个完整中文候选（`K=2`）：rank-2（第二候选）固定扣 `2.0` 分后再参与去重与竞争；同拼写内若已有 rank-1 候选，rank-2 的排序分被钳制在其之下，跨拼写同文去重保留较高分、同分保留 primary；rank-2 不得替换或提升原首位，也不得占据菜单首位或插入原首位之前。`selectCorrection` 在构建成功的纠错菜单上记录探测宽度 `correctionScanLimit_`（`K=2`，`clearCorrection` 复位为 `1`），并在真实会话重组时按该宽度扫描候选：首选仍要求提交预览与目标文本一致，后续槽位要求 `targetIdx < correctionScanLimit_`（跨页全局索引，不依赖 `get_context` 当前页候选数），并以 `select_candidate` 返回值判定成功；任一校验失败均恢复原输入。独立盲测 `spatial-ambiguity-v1`（`model-on`／`model-off`）记录 top-3 增益 `+5`／`+7`、top-8 增益 `+8`／`+8`、零 `top-1` 回退（`lost_top1=0`），但预登记 `top-3 >= +8` 门槛未达（分别差 3／1 条），不夸大其达标状态。
- **展示与提交**：纠错候选正文加虚线下划线（跟随前景色），预输入涉及纠正的字母显示斜体。选中纠错词时在真实会话重组纠正拼写、核对覆盖，并按构建时的探测宽度 `correctionScanLimit_` 跨页扫描真实菜单验证目标槽位（index 0 以 `commitPreview` 校验，其余以 `select_candidate` 全局返回值校验）后提交，保留引擎正常学习。
- **能力边界**：每种拼写单遍探测前两个完整中文候选（`K=2`，rank-2 受固定罚分 2.0 与首位保护约束），未实现联合图解码；Debug 可选本地神经重排 U1（见下）。已启用的离线 `.gram` 长句模型会参与临时会话组句；native 读取实时 schema 配置与文件存在性判定其是否实际生效并据此切换纠错参数，判定失败时按 model-off 回退。
- **实验性 scored decode（Debug 默认开启、Release 默认关闭，按能力显示开关）**：支持该私有 ABI 的活动引擎才在“输入与纠错”设置中显示“增强纠错（实验性）”；不支持、未启动、维护中或 Direct Boot 时隐藏；`AppPrefs.Internal.scoredLatticeEnabled` 默认值取 `BuildConfig.DEBUG`。开启后，仅当 `AppPrefs.Internal.scoredLatticeEnabled` 为 true、`lince` schema 且 raw 为 3..24 位纯 `a-z` 时，Kotlin 编码 `LSD1` payload（尾部保留原 legacy payload）并调用独立 `Native.scoredCorrection`；native 绑定内建弱符号或外部引擎槽位同一 `handle` 的 `lince_scored_decode_*` 三个符号（绝不混用），缓存随 `Engine::stop()` 清空。符号缺失、ABI 版本不符、非 OK 状态码、返回/结果不一致、NaN/Inf/越界权重、非中文或非法编码、`grammar_active` 与 `contextualModelActive(schema)` 不一致、非法 payload、隐私/前置失败等会丢弃整包并原子回退现行 `buildCorrection`；成功空结果不回退。`prepareCorrectionOriginals()` 失败，以及 `Engine::scoredCorrection()` 外层 `catch (...)` 捕获异常时，仅清除纠错 overlay、保留原始候选，不重新运行 legacy 查询。scored 查询的 24ms 为软 deadline，单次不可中断的引擎调用可能使总耗时超过该值。诊断仅新增纯数值字段，不记录输入或候选文本。关闭开关或能力不可用时 `Native.scoredCorrection` 零调用，现行 `act(19)` 路径不变。
- **本地神经重排 U1（Debug 默认启用，模型不随 APK 打包）**：评分器为纯 C++ `RLU1`（`scored-lm.{h,cpp}`）；模型为应用私有 `files/scored-lm/u1-lm.bin`（RLU1 格式，4,151,924 字节／约 4.15 MB，SHA-256 `4ca5ee2d8e2b9c6e5f09e3dce394b7dc05561edfa588a515795c557df6c71b9d`，已发布于 [lince-ime-models v2.2.0](https://github.com/LIPiston/lince-ime-models/releases/tag/v2.2.0)），由 `tools/scored-lm/build_model.py` 从冻结的 `arm_general_u1_kl` 4 图 INT8 ONNX 与 `vocab-pruned.txt` 生成，通过 `adb push`／`run-as` 放入私有目录，**不进入 APK 资源**，Release 保持精简。`DirectRimeBackend` 在 owner 启动和“增强纠错”开关变化时调用 `Native.configureScoredLm`；仅当 scored decode 有效、模型已加载且 `grammar_active==1` 时，对去重后的候选文本按 per-level 批处理运行纯 C++ GRU 评分（beta=0.1、lambda_edit=0.5，Sentence 组内锚定；Phrase 不加 LM 分，沿用字典权重与统一编辑代价；保留 `include_raw`、secondary 位置保护与原拼写保护），结果与 legacy 竞争路径共用同一 `considerCorrectionCandidate`／`finalizeCorrection`。模型缺失（reason=2）、损坏、非有限值、超过 20ms 预算或结果非法时整批原子回退到 legacy `.gram` 总分；开关关闭时清空权重且 `Native.scoredCorrection` 零调用。仅 Debug 输出纯数值 `scored_lm event=configure|query` 日志（含 load_us、RSS、queries/applied/fallbacks、query_us/infer_us），不含路径、输入或候选文本。OnePlus 7（GM1901，Android 16，arm64-v8a）实测：模型加载 13.7 ms、RSS 增量 +4,376 KiB（约 +4.3 MiB，455172→459548 KiB）；56 次查询 `query_us` p50 5.25 ms、p95 14.11 ms，含 1 次 20 ms 预算回退。
- **帮帮猞猁（可选诊断）**：默认关闭，由 `DirectRimeBackend` 在 owner 上记录代次绑定的原拼音、提交文字、所选纠错与原生首选，以及第一页中首条纠错候选的零基显示位置；不在第一页时为空。隐私会话、禁学、Direct Boot、过期代次和非完整 ASCII 拼音不采集，仅手动导出。v3 数据库保留位置差异，v1／v2 数据迁移后位置未知。
- **个人上下文候选定序**：解锁后默认开启且不提供关闭开关，仅在普通非隐私 `lince` 会话中对等码点长度候选按本机个人证据保守定序；独立文件、有界记录、负反馈和分差门槛见[个人上下文候选定序](../architecture/backend/rerank.md)。它不使用静态通用词对资产；纠错搜索的 `lince-correction-prior.bin` 仍保留并独立运行。

## 离线联想资源

- 生成覆盖为七方案追加 `lince_prediction:/patch` 并默认开启联想；将英文输入和联想加入 `switcher/save_options`。
- 资产位于 [rime/android/prediction/manifest.json](../../rime/android/prediction/manifest.json)（`predict.db` 与 `keys.bin`），当前为公开语料试验库（Tatoeba 冻结快照 + LufsX 审查子集 + 兜底，共 8,162 上下文／18,802 词对）。
- 隐私模式、禁学或关闭联想时不触发；最多连续选 4 次；有联想时退格收起联想并交由编辑器删字。
- 重建命令（需宿主 C++／librime 开发环境及 OpenCC Python binding）：

```sh
python3 -B tools/lince/prediction/prepare_prediction_native.py --work build/lince/prediction-native
python3 -B tools/lince/prediction/build_prediction_public.py --native-tool build/lince/prediction-native/native_tool --output build/lince/prediction-rebuilt
```

## 验证与审计

```sh
python3 -m unittest discover -s tools/lince -p 'test_*.py' -v
./gradlew -PbuildABI=arm64-v8a :app:testDebugUnitTest --tests '*LinceBundleInstallerTest' --tests '*DirectRimeEngineOperationsTest' --tests '*DirectRimeConfigTest'
python3 tools/check-junit-results.py
```

- `check-junit-results.py` 默认拒绝任何跳过（CI 严格模式）；本地确需预期跳过时传 `--expected-skips <JSON>`（格式 `{"类名#用例名": "原因"}`）。
- **APK 审计**：`jniLibs.useLegacyPackaging = true` 压缩 `.so`；`verify-direct-rime-apk.py` 校验压缩、白名单、16 KiB 对齐与排除项；`audit-direct-rime-link.py` 核对 ELF build ID、`direct-rime.linkmap` 与静态库贡献。
- **开发 SDK**：Debug 可传 `-PlocalRimeSdkDir=/abs/path/to/dev-sdk`（Release 拒绝）；省略即恢复锁定 SDK。
- **运行时变体与敏感输入**：外部 DSO 经 ELF 校验与隔离 UID 探测后加载，不替换 SDK 锁。敏感编辑器／禁学同时设 `private_mode` 与 `_no_learning`；日志标签 `rime.direct-android`。敏感策略、实时 schema 的任一无痕选项及私有纠错探测生命周期均抑制日志正文；FATAL 仅转发固定脱敏提示。选项通知先关闭日志门控，再由 owner 读取有效策略，日志回调线程不调用 Rime API。
