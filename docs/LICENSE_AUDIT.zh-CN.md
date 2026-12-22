# 非词库许可证审计

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [致谢与许可位置](CREDITS.zh-CN.md) · [规则 RELEASE-01–10](RULES.zh-CN.md)

审计日期：2026-12-19。范围为 Android 前端及历史素材、实际 Android 运行时 Maven／desugaring 依赖、固定原生 SDK、NDK 链接运行库和 APK 随包声明。本文件是当时的非词库审计记录；其后资源 Gitlink 已更新并将英语主词库替换为 SCOWL。当前英语来源、资源策略和剩余阻塞以[致谢与许可](CREDITS.zh-CN.md)、资源中的 [English-Dictionary.md](../rime/rime-lince/others/docs/English-Dictionary.md) 和 [bundle-policy.json](../rime/bundle-policy.json) 为准，不用本文件原先的五项词库数量代表当前状态。

基线结论：当时已补齐发现的许可分类、署名和离线文本遗漏，并增加构建期清单校验；**尚不能判定最终 APK 已满足公开分发条件**。准确对应源码及其交付方式、LGPL 的安装／替换或重链接材料仍未闭环。以下原审计、待办与验证数字以所列 Git 基线和 ARM64 Debug 为限，不作为后续工作树或正式 Release 已通过的证明。

## 后续来源补充（2026-12-19）

维护者决定保留从 rime-ice 继承的现有方案、`base`／`ext` 和 CPD 补充词库，不切换完整 CPD 主词库。新增查询已确认维基词典相关页面的 CC BY-SA 4.0、Easy English 带 Patrick 署名的 LGPLv3 公开版本，以及长词过滤原作的 Apache-2.0 依据；早期抓取脚本、逐词来源和更早个人仓库缺失不一概作为禁止发行的理由。北语字频的研究用途说明、统计事实与汇编的权利边界按维护者决定如实披露，不直接推断为当前 APK 禁止发行，也不为它补写未找到的 CC／GPL 授权。具体固定来源及许可边界统一记在[致谢与许可](CREDITS.zh-CN.md)。

Gemini 原图由维护者生成，已核对 Google 总条款中不对原创生成内容声明所有权的原文及相关政策；不再笼统记为完全未查到适用依据。生成日期、地区和具体服务渠道尚未记录，不能将现行网页当作生成时合同。

资源已替换 SCOWL 并显式排除搜狗热词；序号 8 为两份 Wiki 标题词库加入许可、来源、修改说明和代表性页面链接，文件同时披露未建立逐词页面映射。按维护者选定的署名方式，当前资源策略中萌娘、Minecraft 和香港天文台均为 `reviewed`，不是已知的词库发行门禁。北语字频的来源说明和权利边界已披露，不推断未证实的授权，也不将其列为确定侵权。下文原基线的“五项阻塞”、旧 APK 摘要与测试结果保留为历史证据；这些后续来源补充不表示已有正式签名 APK，也不表示源码交付与安装／重链接待办已经完成。

## 检查基线与证据

- Git 基线为 `1778ff6037e465e0a2bb3c8a0a8ada4e14905d52`。本次没有改变依赖版本、SDK 锁或两个固定子模块：prelude `082425ea0684bca36474415d4a0e8db9b016487e`、猞猁资源 `168e44e1459f8a357e8c1b0739c4725c9b29039b`。
- 本次 APK：`app/build/outputs/apk/fx/debug/io.github.lipiston.rimelince-0.1.5-dev-fx-arm64-v8a-debug.apk`，SHA-256 `ac88fa3beb5da6b210d54aca3314d20bf42f3b36bbe6c33262257fc35ea75757`。这是本地 ARM64 Debug 包。
- Debug／Release 各实际解析136个 runtime Maven 坐标、139个 artifact 记录。AboutLibraries 各有149条：137条 Maven 坐标元数据、11条原生／共享预设及1条单列的 Public Suffix List 数据声明。特殊 configuration 的 desugaring 主库另行登记，configuration 元数据不算产品组件。
- `verifyMavenLicenseCatalog` 对照两个变体的真实坐标、版本、许可和离线文本；严格模式接受经过本次登记的许可标识。当前提供九份 SPDX 标准正文和一份含 Classpath 例外的上游完整 LICENSE。
- `packageMavenLicenseNotices` 从两变体及 desugaring 合计149个不同 artifact 中保留64份原始 LICENSE／NOTICE／COPYING／版权文本。清单记录坐标、版本、archive／entry、目标路径与 SHA-256；同一组件字节相同的文件去重。首次检查发现 AboutLibraries 有一个名为 `License.class` 的字节码被宽泛文件名模式误收；现已排除 `.class` 并重建，最终 APK 的清单没有字节码条目。它保留原文，不把标准 SPDX 文本当作组件署名替代品。
- 原生链接与 APK 门禁针对上述同一包执行。实际静态库为 librime、LevelDB、Lua、Marisa、OpenCC、yaml-cpp；NDK 有 libunwind 和 compiler-rt 输入，APK 另含 `libc++_shared.so`。头文件实现另按固定来源检查，不能以 linkmap 无独立 archive 为由排除。

## 已修正的缺口

| 对象 | 本次处理及证据 |
| --- | --- |
| AboutLibraries 元数据 | 恢复开发者、组织、SCM 字段，打开严格许可模式；仍排除重复 `content`，许可正文来自仓库固定副本。在线抓取不作为声明完整的前提。 |
| 运行库清单遗漏与版本偏差 | 补录12个 Splitties Android 变体；按实际解析结果将 `androidx.annotation:annotation-experimental` 的旧缓存 `1.4.1` 更正为 `1.5.0`。`lifecycle-viewmodel:2.11.1` 仅在 AAR 不含 `.class` 且真实 `lifecycle-viewmodel-android` 同版本已登记时允许作为空兼容别名；其原始 LICENSE 仍收集。 |
| Java API desugaring | POM 明确为 GPLv2＋Classpath 例外，修正为 `GPL-2.0-only WITH Classpath-exception-2.0`。从版本文件为2.1.5的固定上游提交保留 LICENSE、ADDITIONAL_LICENSE_INFO、ASSEMBLY_EXCEPTION，并离线显示完整例外。见[原文与来源](notices/desugar/NOTICE.md)。不能将其误标为 Apache-2.0，也不能忽略库自身的源码义务。 |
| OkHttp 内 Public Suffix List | 原始 NOTICE 明确 MPL-2.0；单列数据声明并补入完整 MPL 正文，保留原 NOTICE。它独立于 OkHttp 代码的 Apache-2.0。源码源形式／交付通知仍是待办，见[范围说明](notices/okhttp/NOTICE.md)。 |
| 原生头文件实现 | librime `prism.h` 使用 Darts，OpenCC `DartsDict.cpp` 使用另一版本 Darts；补齐两份不同 BSD 原文。OpenCC `Config.cpp` 使用 RapidJSON，补齐完整上游文本及后加入 URI 头的 IBM 2021 署名。见[固定来源与使用位置](notices/native-headers/NOTICE.md)。 |
| Marisa 许可选择 | 原文为 BSD-2-Clause **或** LGPL-2.1-or-later，本发行采用 BSD 两条款选项，许可目录不再暗示必须同时接受两种；完整双许可文本仍保留。 |
| NDK 运行库 | 从本次 NDK `28.0.13004108` 原样保留 LLVM NOTICE，覆盖实际链接的 libc++／libunwind／compiler-rt 范围。见[说明](notices/ndk/NOTICE.md)。这不表示 NDK 所有开发工具随 APK 发行。 |
| 旧电话图形 | `ic_baseline_call_24.xml` 有 Google 2014／CC-BY-4.0 文件头；补齐单独署名、适配说明和完整 CC BY 4.0 正文。该图形仍用于剪贴板拨号菜单。见[声明](notices/material-icons/NOTICE.md)。 |
| 应用内许可页 | 组件许可正文和对应 JAR／AAR 原始 NOTICE 均可离线打开；保留已有项目、native、资源声明入口。 |
| 发布配置 | common module 的 POM 正确生成 LGPL-2.1-or-later license 节点；移除 common 与 build-logic 指向中州鹅 GitHub Packages 的发布目标。未执行发布。 |
| IDE 配置 | 删除原6份 IntelliJ／VS Code 项目文件；忽略 `.idea/`、`.vscode/`、`*.iml`、`*.ipr`、`*.iws`，避免再次提交。 |

## 其他范围判断

前端及修改保留 LGPL-2.1-or-later 和原版权头；ClearURLs／共享预设继续保留各自 LGPLv3 与 GPLv3 条款。SDK 既有 librime、插件和各库完整声明随包保留；Boost 头代码由其 Boost 1.0 正文覆盖。固定 OpenCC 归档内的 googletest、benchmark、pybind11、Jieba 等源码不因存在就全部算作 Android 运行组件。测试、Python、命令行和未启用插件范围应按实际构建区分；本次没有改动它们的源码或条款。

Emoji 和笔画数据的既有版权声明保持原样，未重复审核其数据来源权利，也未借此改变 Rime 词库的五项阻塞。

## 尚未闭环的分发条件

- [ ] 按[资源策略](../rime/bundle-policy.json)保留原有五项词库／外部数据阻塞，本审计未复核也未解除。
- [ ] 为前端、ClearURLs、共享预设、desugaring 等实际随包组件准备准确对应源码、下游修改、构建说明，并按适用条款提供可用的源码交付／通知。现有 Android 与 SDK 来源归档尚不包含全部 Maven source JAR，不能宣称对应源码已经齐全。
- [ ] 为 MPL Public Suffix List 确认源形式、转换输入与 APK 实际字节的对应关系及其交付方式；原始 NOTICE 的上游链接不自动证明发行方已经履行通知义务。
- [ ] 按最终组合和分发方式核实 LGPL 前端及其他 LGPL 组件的安装／替换或重链接条件。Marisa 已选 BSD 选项，不再将其当作强制 LGPL 组件。
- [ ] 对正式签名、实际 Release 产物及其他 ABI 重复声明、源代码和链接检查。本次没有设备实测、四 ABI Release 或公开发行证据。
- [ ] SDK／NDK 或依赖升级时重新核对声明；当前 NDK NOTICE 只对应记录的固定版本，不能沿用为未来版本的证明。

## 本轮验证

验证结果：

- Java 17 Gradle runtime 执行 `verifyMavenLicenseCatalog`、`:app:assembleFxDebug` 和 `:lib:common:generatePomFileForReleasePublication` 成功；清单覆盖 Debug／Release 各139个解析 artifact 记录，Maven 文本收集结果64份。
- 两项 `LicensesFragmentTest` 通过，JUnit 为2项、失败／错误／跳过均为0；覆盖 desugaring 完整 GPLv2 Classpath 例外、OkHttp 原始 Public Suffix NOTICE、独立 MPL 正文及离线显示。AboutLibraries 14.2.1 的 JVM 类为 class file 65（Java 21），因此本次仅把测试 worker 临时设为系统 Java 25；Gradle、Kotlin／Java 编译仍使用 Java 17。直接以 Java 17 启动测试 worker 会因该依赖字节码版本失败，此限制已保留记录。
- `python3 tools/check-junit-results.py app/build/test-results/testFxDebugUnitTest/` 确认上述测试实际执行且无失败、错误或跳过。Build logic convention 全量测试24项同样通过且无失败／错误／跳过。
- APK 白名单、16 KiB 对齐和链接审计通过。最终 APK 中10份 SPDX／Classpath 文本、64份 Maven 原始声明及14份本次项目 notice 与仓库来源逐字节一致；不存在 `License.class` 许可条目。静态链接审计匹配本次 ELF build ID `950ec7938f5eb70a1643aef2866b4d7d23c10a84` 与 linkmap SHA-256 `f0294f657c8739adedcc41c55ecac04785eb08f81ab832c410028cca895a0763`。
- 源码归档器的2项相关测试、43份 Markdown 的531个本地链接／索引覆盖、101条规则编号及 `git diff --check` 通过。外链未请求；没有设备／模拟器、四 ABI Release、正式签名／公开发行验证。
- 本次没有修改 Rime 词库，也未复核其来源权利；原发行检查单所列五项词库分发阻塞保持原样。

声明原文、来源定位、构建通过与发行许可条件分别记录。后续只有补齐对应证据后才能勾选待办，不因测试成功、许可宽松或存在一个源码网址就记为全部完成。

## 2026-12-20 后续范围变更

以下两节保留 `feat/ngram` 合入前的分支记录，包含当时的资源序号、门禁状态和验证；当前状态以本文开头的来源补充、资源策略和合入补验为准。

此节更新当前工作树的资源范围，不改写上文 2026-12-19 的历史审计结论。固定 `rime-lince` GitLink 更新到 `d4ec98f902f4813b5923ce5811c5dacf906ed0b3`，资源 `resourceEpoch` 从 5 增至 6。新版本将旧 Google/Norvig 英语主词库整体替换为固定 SCOWL/ESDB 词表；其完整原始版权条款随资源生成包逐字节保留，策略按独立 `english-scowl` 条目记录。英语主词库不再是当前分发阻塞，仍有四项数据阻塞，见当前 [资源策略](../rime/bundle-policy.json)。

长句模型来源按当前 helper 更新到 lotem/rime-octagram-data 的 `20260712` 发布。发布资产 `zh-hans-t-essay-bgw.gram` 为 206,396,460 字节，SHA-256 为 `b91e4be2d9fee62bfda0aa0d87df94ef95c8d7ffd7302365b90a3e888dc60773`；与发布页摘要及 HEAD 响应大小相符。应用固定校验大小和摘要，并在目标目录检查已安装文件。上游该版本 README 指向 `LICENSE`，其原文为 GNU LGPL Version 3；应用按 tag 原样附带，SHA-256 为 `da7eabb7bafdf7d3ae5e9f223aa5bdc1eece45ac569dc21b3b037520b4464768`。模型二进制仍由用户按需下载，不进入 APK 或应用资源包。

## 2026-12-20 Qwen 模型与资源再次更新

上节保留同日较早的 Octagram 接入记录；当前固定资源进一步更新到 `45d50affa4f3f00f516ea7f39e6bafd9e1a7513a`，`resourceEpoch` 从 6 增至 7。已审查两个新增提交：移除搜狗热词及词典引用、补充既有资源来源说明，以及 helper 默认使用 Qwen 蒸馏版。Android 未引入 helper 的华宇双版本菜单、教师权重、训练语料或 Lua 重排器。当前资源策略已删除不存在的 `sogou-hotwords` 条目，萌娘、Minecraft、香港天文台三项数据阻塞保留。

应用模型入口改为 `qwen-zh-hans.gram`，固定取自 LufsX/rime 提交 `01f2125a13f0d8feb22c2582d2e2582c133ba320`。本轮实际下载文件为 21,443,628 字节，SHA-256 为 `a8f3b5ca80dd1754b103bb760b24472a022bf45bc6d2f5f3f9bd60c1726ab173`，与固定 helper 和模型 NOTICE 一致。应用按此大小和摘要校验，旧模型文件不会自动删除，只有用户启用时才写入 Qwen 参数。

上游该提交的根 LICENSE 为 GNU GPL 第3版，实际取得的原文字节 SHA-256 为 `3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986`，已替换模型入口原先附带的 LGPL 文本并原样随包保留。未见单独 `.gram` 授权；教师权重和训练语料的完整许可与冻结清单仍有缺项，不把仓库 GPL 声明视为对全部底层输入的重新授权，也不宣称已独立重建模型。完整来源、免责和对应源码义务见[当前模型声明](notices/long-sentence-model/NOTICE.md)。此变更不解除其他组件的分发待办。

本轮验证：资源与许可 Python 测试26项、APK 笔画资产测试8项、ClearURLs 资产测试4项通过；定向 JVM 共46项，失败／错误／跳过均为0，覆盖 Qwen 与旧模型切换后的参数恢复、设置分组与 Qwen／千问搜索、下载摘要失败、owner 配置事务及资源升级保护。Gradle 和 Kotlin／Java 编译使用 Java 17；因既有 AboutLibraries 字节码要求，仅测试 worker 仍按上文说明使用 Java 25。

验证过程保留以下修正记录：首轮新增恢复测试因追加重复 YAML 键失败，已改为修改既有参数后复测通过。额外 APK 审计首次因旧脚本把转换链接后的笔画声明与源码直接比较而失败；现复用打包器的确定性链接转换，从源码推导准确预期字节，第三方许可仍逐字节校验，并增加正文／链接篡改拒绝用例。ClearURLs 的旧 ZIP 夹具漏掉已移至 docs 的声明，首轮有2项失败，已按当前打包来源补齐并复测4项全过，没有取消原有断言。

本轮 ARM64 Debug 构建、实际 APK 的68项资源清单、36份声明及本地链接、Qwen GPL 原文、模型二进制排除、native 白名单／压缩与16 KiB 对齐、实际链接输入审计通过。源码归档器也已登记本次4个新增代码／资源／测试文件及模型声明，实际导出核对其存在和清单摘要。完整 SDK 锁与原生来源仍由既有锁文件及构建材料记录；本次未升级 SDK／Maven 依赖，未安装应用，未做真机输入、视觉／性能、其他 ABI 或 Release 验收，也未提交、推送或公开发布。

## 离线联想与方案开关补充（2026-12-20）

本节记录后续工作树，保留以上历史结果。资源固定到 `3155ce2589dde44c9ba00a908304937c4abca3e4`，基线 `resourceEpoch` 为11，Android 覆盖版本8。新增离线联想二进制和逆查索引来自公开语料快照，未使用私人输入记录；构建校验 [prediction 清单](../rime/android/prediction/manifest.json)中的字节数和摘要。Tatoeba 原句来源、固定查询范围、筛选／聚合说明与完整逐句署名表随 APK 放入 `bundled/rime-lince/licenses/prediction/`，同时保留 LufsX 原始声明与 GPL 第3版全文；源码归档包含词对、构建输入、逐句署名及声明。

本次不新增 Maven 或原生 SDK 依赖。生成覆盖仅修改四方案的联想启用、开关保存及首次默认值，不改上游资源文件或许可正文。备份 v3 的范围改为软件设置、外观资源及个人学习数据；这项备份不承担源码交付职责，完整源码仍使用独立源码归档流程。分发审查范围和剩余义务仍见[致谢与许可](CREDITS.zh-CN.md)，不能用资源审计通过代替正式发行验收。

本次资源／归档 Python 测试35项、定向 JVM 测试219项、native 契约3组通过；ARM64 Debug 与 AndroidTest 编译通过。实际 APK 的70项资源清单、分发策略、随包声明与本地链接、native 白名单及链接输入完成核验。主机真实 librime 验证四方案联想以及开关在方案切换、编辑器重建和进程重启后的保存；主机 librime 与锁定 Android SDK 分别记录，尚无本次设备输入、触摸、视觉或性能验收。实际 APK 摘要和最终验证范围另存于本地 `docs/testing/` 手测记录，不纳入源码提交。

## 整段纠错研究的来源范围（2026-12-21）

本轮 CHIME、KNPTC、ACL 2014 Joint Graph 与 libime 仅作研究思路参考，未复制其代码、论文正文、词库或模型，不新增这些项目的代码许可义务或发行阻塞。新增实现沿用现有文件许可；Android 新增 Lua 资源标注 GPL-3.0-only，由现有资源许可清单与 GPLv3 正文覆盖。研究出处、具体不自然案例、模型对照和验证身份见[纠错研究说明](CORRECTION_RESEARCH.zh-CN.md)。

本轮没有新增 Maven、原生 SDK、模型或语料依赖；既有可选模型的来源说明仍在[长句模型声明](notices/long-sentence-model/NOTICE.md)维护。本文历史分发待办不应被误读为本轮研究参考缺少许可；本次也没有重新验证全部历史组件的发行条件。

## 纠错搜索优化许可核对（2026-12-22）

范围为本次未提交纠错优化及现有 Debug APK，不重做全部历史组件的发行审查：

- 新增 Kotlin、Python、宿主 C++ 工具及测试均有 LGPL-2.1-or-later 标识；Fcitx5 Android／libime、CJIME、CyIME、清简与论文仅用于设计参考，没有复制其代码、数据或模型。固定来源见[研究说明](CORRECTION_RESEARCH.zh-CN.md#研究来源)，未新增 Maven 或原生 SDK 依赖。
- 拼音搭配表由包内 `base.dict.yaml` 的拼音和词频派生，沿用基础词库的 GPLv3 与可识别第三方条款。现有 ARM64 Debug APK 的清单将其登记为 `lince` 许可类别，包含生成器路径、来源与摘要；资源 Credits 已附派生说明及原词库作者、来源和历史缺口，未将派生表改标为 LGPL。
- 核对现有 APK 中的前端 LGPL 和资源 GPL 原文，均与仓库对应许可证逐字节一致；包内不含 `.gram`。可选模型继续适用[既有独立声明](notices/long-sentence-model/NOTICE.md)，本轮未新增模型或训练数据。

本次未发现新增的代码许可标识或随包声明缺项；基础词库的历史取用修订／合并映射、可选模型底层来源和最终对应源码交付等既有边界继续保留，不能据此宣称整个 APK 已满足全部公开分发条件。当前新增文件尚未提交，现有源码归档器也不会自动包含全部新文件，交付前须核对实际归档清单。文档整理未重建 APK，当前包内说明仍为构建时版本。
