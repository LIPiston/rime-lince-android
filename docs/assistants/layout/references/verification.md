# 验证方法与证据范围

更新日期：2026-12-19。以当前 Android parser/runtime 为行为依据；版本和源码定位见[来源](sources.md)。本页提供可在本仓库复核的入口，不把继承材料的历史通过数量视为本次验证。

## 仓库内检查

从本仓库根目录使用 Java 17：

```sh
./gradlew -PbuildABI=arm64-v8a :app:verifyAssistantAssets
./gradlew -PbuildABI=arm64-v8a :app:testDebugUnitTest --tests '*LayoutJsonUtilsTest' --tests '*LayoutVariantResolverTest' --tests '*LayoutAssistantWorkspaceTest' --tests '*LayoutAssistantPatchTest'
python3 tools/check-junit-results.py
```

资产任务核对清单 SHA-256 及标准 UTF-8/LF 内容，不代替布局 parser、设备或浏览器验证。修改清单内文档时同步 `skill-manifest.json`，使用本仓库的实际文件，不调用维护者私有脚本。五份示例还需严格 JSON 解析并按对应 schema/layer、键型、宏、grid 和 split 逐项检查。

辅助栏/T9 改动按范围增加 `AuxBarT9ConfigTest`、`AuxBarT9LayoutTest`、`AuxBarT9JsonTest`、`LayoutAuxBarOptionsRoundTripTest`、`LayoutAuxBarSharingTest`、`VerticalAuxBarPinnedKeyTest`、`AuxiliaryT9ModeTest`。宏与键型须验证当前不支持动作的整条拒绝行为，防止部分执行；支持范围变化时同步兼容处理和测试。

## 手机与外部编辑器

1. 原生编辑器导入并保存到明确的目标 profile；损坏原文件须保留提示和覆盖确认。
2. 在布局管理中勾选启用，再回到输入框核对实际 Rime 方案。网页保存目标 profile 不自动启用。
3. 逐项检查普通/分体、层切换、滑动方向、长按、合成态、辅助栏、数字键和编辑网格；核对上下文、触摸和实际提交，不用预览成功替代输入验收。
4. 若比较网页，先记录外部仓库完整 SHA，使用其随附测试；浏览器可视化、网页 harness 和 Android 结果分开报告。本仓库不包含网页源码或网页检查器。

## 历史材料的限制

继承说明曾报告私人临时脚手架下 Android 91 项、网页 21 项及示例检查通过；相应脚本、JUnit XML 和临时报告未纳入本仓库，不能在这里复现或据此宣称当前通过。历史 Android／网页源码 SHA 保留在[来源基线](sources.md#baseline)。2026-12-16 的 T9 增量说明只核对源码与测试源码，没有运行 Android、浏览器或设备。

当前仓库没有 `scripts/validate-examples.cjs`、`scripts/check-skill-links.cjs` 或私人 `run-native-tests.ps1`，也不要求固定盘符和同级 checkout。没有实际运行证据时，写“未测”，不引用已不存在的临时路径充作证据。

## 结果记录

每项记录命令、完整源码 SHA、未提交覆盖、示例文件和实际执行数量。网页 parser、Android parser、编辑器保存、profile 激活、设备输入分别写通过/失败/未测；JUnit 核对 failures/errors/skipped，本地预期跳过按[验证规则](../../../RULES.zh-CN.md#构建与最低验证)登记并披露，保留原始失败和未完成项。资产摘要检查、构建成功、网页能导入和真实输入正确分别陈述。
