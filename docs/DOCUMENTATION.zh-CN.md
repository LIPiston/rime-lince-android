# 猞猁拼音 Android 文档索引

导航：[工作入口](../AGENTS.md) · [项目说明](../README.md) · [架构总览](architecture/README.md) · [规则总表](RULES.zh-CN.md)

更新日期：2026-12-27。专项自维护文档集中在本目录，随代码在 `main` 维护；根目录保留 [AGENTS.md](../AGENTS.md) 引导工作和 [README.md](../README.md) 项目入口。设备手测清单和临时记录属于本地材料，放在被忽略的 `docs/testing/`，不纳入本索引、提交或源码归档。没有独立的猞猁文档站或本地 `docs` 分支。中州鹅手册只供理解继承实现，现行功能以本仓库代码、规则和本次验证为准。

## 先读哪里

| 目的 | 维护入口 | 内容职责 |
| --- | --- | --- |
| 了解项目 | [README.md](../README.md) | 项目简介与主要功能 |
| 隐私与数据处理 | [PRIVACY.zh-CN.md](PRIVACY.zh-CN.md) | 应用内离线政策的维护源；输入、剪贴板、语音、同步、备份和权限 |
| 查看／逐条修改全部规则 | [RULES.zh-CN.md](RULES.zh-CN.md) | AI、分支、项目、数据、验证、发行和文档规则编号；专门规则直接链接原文 |
| AI 开始开发 | [AGENTS.md](../AGENTS.md) | 必读文件和现行职责类定位 |
| 界面设计 | [DESIGN.md](development/DESIGN.md) | 唯一的界面颜色、尺寸、组件和视觉验收规范 |
| 本地构建／开发引擎 | [native/README.md](native/README.md) | 环境与初始化、应用构建、固定 SDK、开发 SDK、打包和审计 |
| GitHub CI／预发布／正式发布 | [RELEASING.zh-CN.md](RELEASING.zh-CN.md) | 签名配置、标签、四 ABI 准备、附件和失败处理 |
| 核对署名与许可放置 | [CREDITS.zh-CN.md](CREDITS.zh-CN.md) | 作者、组件、条款及源码／APK 位置；分发待核实项 |
| 查看本次许可审计 | [LICENSE_AUDIT.zh-CN.md](LICENSE_AUDIT.zh-CN.md) | 非词库组件的来源、APK 声明、当前修复及未解决的分发条件 |

通用规则只在规则总表维护；UI、布局字段及协议继续在各自专项文件维护。README 介绍项目并可提供必要的快速开始，详细构建与维护说明放在本目录。

## 架构与更新节点

| 主题 | 入口 | 覆盖 |
| --- | --- | --- |
| 架构地图 | [architecture/README.md](architecture/README.md) | Kotlin 设置／输入前端、单一 owner、JNI、librime 和资源边界 |
| 前端设置 | [frontend/settings.md](architecture/frontend/settings.md) | MD3E 设置首页、方案／开关、输入与纠错、智能增强、语音输入、搜索 |
| 前端候选 | [frontend/candidates.md](architecture/frontend/candidates.md) | 候选抽屉、26 键／九键按钮、硬件层与动画偏好 |
| 前端主题 | [frontend/themes.md](architecture/frontend/themes.md) | MaterialLight／MaterialDark 默认值及已保存选择 |
| 后端运行时 | [backend/runtime.md](architecture/backend/runtime.md) | `DirectRimeBackend`、展示转换、宿主上下文和负光标保护 |
| 后端重排 | [backend/rerank.md](architecture/backend/rerank.md) | ONNX 模型、tokenizer、直接 `LongBuffer` 和进程熔断 |
| 后端方案 | [backend/schemas.md](architecture/backend/schemas.md) | 双拼预编辑、首道方案、资源 Gitlink 与 `resourceEpoch` |
| 更新链路 | [architecture/updates.md](architecture/updates.md) | 固定 `version.json`、ETag／304、DownloadManager、镜像与校验和 |

架构页面只写当前实现入口；行为规则、布局字段、发行授权和许可仍回到下方对应专项文档。

## 布局文档

[布局说明](layout/README.md)集中维护本地编辑、JSON 格式、键型、动作、导入保存、网页差异和验证入口，示例位于 `docs/layout/examples/`。这些是仓库内的格式说明，不随 APK 打包为模型提示词或技能。

[内置九键与 14 键实施计划](layout/BUILTIN_COMPACT_LAYOUTS_PLAN.zh-CN.md)记录已拉取的中州鹅／猞猁资源基线、CyIME 实现取材、现有接入差异、实施顺序和验收条件；范围为全拼 26／14／9 键、自然码与小鹤双拼 26／14 键，记录实现及未测边界。

[双拼与紧凑布局兼容性评估](layout/DOUBLE_PINYIN_COMPACT_COMPATIBILITY.zh-CN.md)记录自然码／小鹤的真实规则、414 种读音静态采样、CyIME 双拼变体取材、各层改动面及分期门槛；自然码与小鹤双拼 14 键已接入，双拼九键仍不在本轮范围。

## 工具、素材与专项约定

| 文件 | 状态与职责 |
| --- | --- |
| [tools/input-perf/P4_README.md](tools/input-perf/P4_README.md) | 当前可独立运行的离线分析器说明 |
| [tools/input-perf/P4_PROTOCOL.md](tools/input-perf/P4_PROTOCOL.md) | 完整采样、身份、统计、时钟和覆盖协议 |
| [tools/screen-perf/README.md](tools/screen-perf/README.md) | 历史触摸／录屏工具及当时矩阵；规则仅用于对应历史实验，历史工作流未随本仓库保留 |
| [tools/candidate-perf/README.md](tools/candidate-perf/README.md) | 历史首次候选对照；来源身份等约束仅用于对应历史实验 |
| [tools/foxy-perf/README.md](tools/foxy-perf/README.md) | 历史外部 APK 对照；现有包名白名单尚不支持猞猁，不能直接用于本项目验收 |
| [tools/settings-ui-palettes/README.md](tools/settings-ui-palettes/README.md) | 固定配色生成器、依赖来源和再生成参数 |
| [tools/stroke-data/VALIDATION.md](tools/stroke-data/VALIDATION.md) | 笔画数据、候选映射、触摸与专项验证 |
| [tools/stroke-data/NOTICE.md](tools/stroke-data/NOTICE.md) | 笔画来源和条款 |
| [branding/NOTICE.md](branding/NOTICE.md) | Gemini 图标、Android 适配和历史素材出处 |
| [notices/material-icons/NOTICE.md](notices/material-icons/NOTICE.md) | 随包旧版 Material Icons 电话图形的 CC BY 4.0 署名及许可 |
| [notices/ndk/NOTICE.md](notices/ndk/NOTICE.md) | NDK C++／编译运行库的实际链接范围和原始 NOTICE |
| [notices/spdx/README.md](notices/spdx/README.md) | APK 离线许可正文的固定来源和 SHA-256 |
| [notices/desugar/NOTICE.md](notices/desugar/NOTICE.md) | Java API desugaring 的 GPLv2、Classpath 例外及固定来源 |
| [notices/native-headers/NOTICE.md](notices/native-headers/NOTICE.md) | Darts Clone／RapidJSON 头文件代码的原始声明 |
| [notices/okhttp/NOTICE.md](notices/okhttp/NOTICE.md) | OkHttp 内 Public Suffix List 的 MPL 2.0 范围及待办 |
| [notices/long-sentence-model/NOTICE.md](notices/long-sentence-model/NOTICE.md) | Qwen 长句模型固定下载文件的来源、摘要、上游许可原文及教师／语料范围 |
| [SOURCE_DELIVERY.md](notices/SOURCE_DELIVERY.md) | 本次 Android 修改及组件对应源码的交付状态、获取与核对说明 |
| [CORRECTION_RESEARCH.zh-CN.md](CORRECTION_RESEARCH.zh-CN.md) | 当前纠错方案、候选竞争与模型取舍、质量结果、可选使用样本及研究来源 |
| [tools/CORRECTION_EVALUATION.zh-CN.md](tools/CORRECTION_EVALUATION.zh-CN.md) | 纠错评测的语料、冻结门槛、隔离 profile、模型加载核验、只读使用样本诊断与宿主竞争重放入口 |
| [CANDIDATE_RERANKING.zh-CN.md](CANDIDATE_RERANKING.zh-CN.md) | 候选重排现行文档：上下文许可管道、离线 `Qwen2.5-1.5B` 蒸馏 `LCP1`、个人偏好、可选端侧 ONNX 神经重排与多场景功耗实测 |
| [tools/CANDIDATE_RERANKING_EVALUATION.zh-CN.md](tools/CANDIDATE_RERANKING_EVALUATION.zh-CN.md) | 候选重排配对捕获格式、质量指标、映射检查、本地比较器及公开语料只读计数审计入口 |
| [development/PREDICTION.zh-CN.md](development/PREDICTION.zh-CN.md) | 方案“联想”开关的 Android 资源归属、行为验证和性能验收边界 |
| [clearurls/NOTICE.md](notices/clearurls/NOTICE.md) | ClearURLs 随包数据来源与许可 |
| [development/BUNDLED_FIXTURES.md](development/BUNDLED_FIXTURES.md) | 历史随包资源夹具的来源、固定字节、摘要及当前使用状态 |
| [development/UI_IMPROVEMENT_PLAN.zh-CN.md](development/UI_IMPROVEMENT_PLAN.zh-CN.md) | Gboard 主题／方案页面参考下的 UI 改进实施设计：入口、页面组织、代码落点与分阶段验收 |

## 可执行配置与第三方资料

工具版本由 [Wrapper](../gradle/wrapper/gradle-wrapper.properties)、[Versions.kt](../build-logic/convention/src/main/kotlin/Versions.kt)、[libs.versions.toml](../gradle/libs.versions.toml) 维护。SDK 来源见 [rime-sdk.lock.json](../native/rime-sdk.lock.json)，资源范围／许可分类见 [bundle-policy.json](../rime/bundle-policy.json)，子模块地址见 [.gitmodules](../.gitmodules)。`rime-lince` Gitlink 基线、自动资源快照和上游检查流程见 [本地构建说明](native/README.md)。

CI 实际执行范围见 [ci.yml](../.github/workflows/ci.yml)，发行入口及共用流程见[发行说明](RELEASING.zh-CN.md)。[Android 准备 action](../.github/actions/android-setup/action.yml)供 CI 和发行复用；普通 CI 的 JVM 范围以 workflow 中的命令为准。Issue 表单见 [.github/ISSUE_TEMPLATE](../.github/ISSUE_TEMPLATE)，Transifex 翻译配置见 [transifex.yml](../transifex.yml)。

[LICENSE](../LICENSE)、各组件的许可证正文、两个固定子模块自身的 Markdown 保留原位，不属于本项目可统一改写的规约；保留它们自己的语言、结构和署名。子模块文档须按 Gitlink 对应版本阅读。

## 维护和核对

先按规则总表的 DOC 条目确认改动落点，随后检查 `git diff --check`、本地文件／章节链接、当前命令入口及事实来源。随包声明的维护源也在本目录，由构建复制到既有 APK 路径；声明位置见[许可总览](CREDITS.zh-CN.md)。旧源码目录不保留说明副本或跳转文件。随包文档还须核对实际生成资产和链接清单。实际构建运行使用 Java 17；不调用历史私人脚本。新增日期报告要区分本轮验证与引用的历史结果。

过时的自维护文档和闲置夹具可按规则总表 DOC-04／DOC-09 清理，并同步本索引、链接和源码归档清单。未来若建立自有文档站，先明确代码版本映射、维护源、构建和部署流程，再加入导航、搜索及发布检查。
