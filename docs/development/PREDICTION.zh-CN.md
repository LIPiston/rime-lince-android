# 方案联想功能维护与验证

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [资源与许可](../CREDITS.zh-CN.md) · [个人上下文候选定序](../architecture/backend/rerank.md) · [资源构建说明](../native/README.md#离线联想资源)

方案开关“联想”控制中文上屏后的接续词预测。它读取最近一次合法中文提交并显示有限数量的后续候选；选择接续词后可继续预测。联想候选仍由 Rime 生成，并通过现有 Direct Rime owner 的候选选择路径提交。

Android 仓库维护联想运行副本、数据构建工具、冻结资源和来源／许可材料。运行源码位于 `rime/android/prediction/runtime/`，构建与离线测试工具位于 `tools/lince/prediction/`，二进制及署名清单位于 `rime/android/prediction/manifest.json`。历史来源提交、原始摘要和迁移目标见[迁移清单](../../rime/android/prediction/source-migration.json)；迁移范围说明见[Android-MIGRATION.md](../../rime/android/prediction/Android-MIGRATION.md)。Android 构建从这些副本生成资源，不再读取子模块中的对应联想运行文件。

以词定字是独立的方案功能，继续由 `lua/select_character.lua` 实现。上游文件不保留联想专属通知属性；Android 只在生成副本时注入联想需要的提交通知，不改写或移除以词定字的候选、取字和长句处理逻辑。长句 `.gram` 模型与本联想功能分别维护。

## 可选个人联想学习

「智能增强 → 学习个人联想」由 `AppPrefs.internal.predictionLearningEnabled` 控制，默认关闭，保留已保存选择。Android overlay 装载 `lince_prediction_learning.lua`，但 `experimental_learning: true` 仅表示装载模块：没有 owner 的会话令牌与 `prediction_learning` 授权时不构造或打开数据库，不读旧记录。无需修改 `rime/rime-lince` 子模块。

`DirectRimeBackend` 在现有 owner 上为每个输入 generation 授予随机 session token；Native 再检查会话、`private_mode`、`_no_learning` 与禁学策略。Lua 只暂存本次中文提交，真实 `CommitStringEvent` 携带事件 token。IME 仅在主编辑器、普通会话且 `dispatchCommitText` 返回 `REQUEST_ACCEPTED` 时经原 FIFO 返回确认；迟到、重复、错误 token 与代次均拒绝。接受请求不证明屏幕已显示；未确认时保守丢样。Direct Boot、密码／PIN／敏感、`NO_PERSONALIZED_LEARNING`、内部面板及方案隐私下无历史查询与学习。

仅记录同一输入会话内、30 秒内相邻的 1–16 个连续汉字，不采集宿主前文、应用名、逐键轨迹或网络数据。切换编辑器（包括复用 native session）、未匹配预期的光标更新、删除／回车／取消、失败提交与开关撤销都会切断邻接；重置后重新读取展示，旧候选版本失效。确认返回较晚时可丢弃样本，不跨未确认提交拼接上下文。

存储复用 Lua `LevelDb("lince_prediction")`，是当前 Rime 方案目录下的独立个人数据库 `lince_prediction.userdb`，公共 `predict.db` 只读不变，不接触 Android 默认 `databases`。按哈希固定 2500 槽，每上下文最多 8 条、每 value 最多 1152 字节，冲突时替换该槽；计数有界、分数按周衰减。这是逻辑数据限额，非 LevelDB 物理文件硬上限。方案更新沿既有个人数据库保留规则；外部目录、备份与同步沿各自数据规则，不承诺独立于 profile 的隔离。

至少三次手动提交、跨两次输入会话才成为成熟证据；点选联想仅累加弱证据，最多展示一条未成熟个人词和四条个人词。个人候选与原生公共联想一起排序，不替换公共库。Enter、空格和普通数字仍先收起联想再交回正常输入；只有点选或明确的反引号加数字选词才提交联想词，随后按本次提交重建公共／个人上下文。

「清空个人联想」需确认，由 owner 在允许的会话中请求 Lua 删除全部学习槽；即使学习开关关闭也可明确删除，不影响公共联想或普通 userdb。不能在隐私会话中清空；未包含 overlay 的第三方方案报告不可清空。关闭开关只停止读取与新增，不自动删除旧记录。

回归入口：`tools/lince/test_prediction_learning.lua`（授权、隐私零 IO、确认、过期 token、容量、清空）、`test_prediction_backspace.lua`（含 Enter）、`test_bundle.py`（真实生成 overlay）、Native `testPredictionLearningOwnerContract`、JVM `SettingsEntryNavigationTest` 与联想提交交付测试。

`tools/lince/test_bundle.py` 覆盖联想开关资源、会话状态、退格、手工接续和来源隔离。Android 功能验证使用随包真实 Rime 资源和实际 owner 选词路径：

```sh
./gradlew -PbuildABI=x86_64 \
  '-Pandroid.testInstrumentationRunnerArguments.class=org.fcitx.fcitx5.android.core.DirectRimeFrontendTest#compactKeyboardsTypeUsingFullBundledResources' \
  :app:connectedDebugAndroidTest
```

模拟器与实机用例都验证关闭联想后上屏中文不产生接续候选、开启后上屏“好”可显示“的”。2026-12-24 在 OnePlus 7 GM1901、Android 16/API 36、arm64-v8a 上运行 `DirectRimeFrontendTest.compactKeyboardsTypeUsingFullBundledResources`，真实加载完整内置 Rime 资源并通过（1 项、0 失败；JUnit 用例耗时约 150 秒）。这只证明该功能链路通过实机 instrumentation，不代表手工交互、输入时延或整机能耗测量。模拟器不作为实际功耗和输入时延证据；用户后续在实机测量候选延迟、CPU、内存、空闲唤醒和可直接取得的功耗数据。未完成这些测量前，不能声称联想或后续候选重排阶段已通过性能、低功耗门槛。
