# 方案联想功能维护与验证

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [资源与许可](../CREDITS.zh-CN.md) · [候选重排计划](../CANDIDATE_RERANKING_PLAN.zh-CN.md) · [资源构建说明](../native/README.md#离线联想资源)

方案开关“联想”控制中文上屏后的接续词预测。它读取最近一次合法中文提交并显示有限数量的后续候选；选择接续词后可继续预测。联想候选仍由 Rime 生成，并通过现有 Direct Rime owner 的候选选择路径提交。

Android 仓库维护联想运行副本、数据构建工具、冻结资源和来源／许可材料。运行源码位于 `rime/android/prediction/runtime/`，构建与离线测试工具位于 `tools/lince/prediction/`，二进制及署名清单位于 `rime/android/prediction/manifest.json`。历史来源提交、原始摘要和迁移目标见[迁移清单](../../rime/android/prediction/source-migration.json)；迁移范围说明见[Android-MIGRATION.md](../../rime/android/prediction/Android-MIGRATION.md)。Android 构建从这些副本生成资源，不再读取子模块中的对应联想运行文件。

以词定字是独立的方案功能，继续由 `lua/select_character.lua` 实现。上游文件不保留联想专属通知属性；Android 只在生成副本时注入联想需要的提交通知，不改写或移除以词定字的候选、取字和长句处理逻辑。长句 `.gram` 模型与本联想功能分别维护。

`tools/lince/test_bundle.py` 覆盖联想开关资源、会话状态、退格、手工接续和来源隔离。Android 功能验证使用随包真实 Rime 资源和实际 owner 选词路径：

```sh
./gradlew -PbuildABI=x86_64 \
  '-Pandroid.testInstrumentationRunnerArguments.class=org.fcitx.fcitx5.android.core.DirectRimeFrontendTest#compactKeyboardsTypeUsingFullBundledResources' \
  :app:connectedDebugAndroidTest
```

模拟器与实机用例都验证关闭联想后上屏中文不产生接续候选、开启后上屏“好”可显示“的”。2026-12-24 在 OnePlus 7 GM1901、Android 16/API 36、arm64-v8a 上运行 `DirectRimeFrontendTest.compactKeyboardsTypeUsingFullBundledResources`，真实加载完整内置 Rime 资源并通过（1 项、0 失败；JUnit 用例耗时约 150 秒）。这只证明该功能链路通过实机 instrumentation，不代表手工交互、输入时延或整机能耗测量。模拟器不作为实际功耗和输入时延证据；用户后续在实机测量候选延迟、CPU、内存、空闲唤醒和可直接取得的功耗数据。未完成这些测量前，不能声称联想或后续候选重排阶段已通过性能、低功耗门槛。
