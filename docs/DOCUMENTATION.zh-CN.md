# 猞猁拼音 Android 文档索引

更新日期：2026-12-20。专项自维护文档集中在本目录，随代码在 `main` 维护；仓库根目录保留 [AGENTS.md](../AGENTS.md) 引导工作和 [README.md](../README.md) 项目入口。没有独立的猞猁文档站或本地 `docs` 分支。中州鹅手册只供理解继承实现，现行功能以本仓库代码、规则和本次验证为准。

## 先读哪里

| 目的 | 维护入口 | 内容职责 |
| --- | --- | --- |
| 了解项目 | [README.md](../README.md) | 项目简介与主要功能 |
| 查看／逐条修改全部规则 | [RULES.zh-CN.md](RULES.zh-CN.md) | AI、分支、项目、数据、验证、发行和文档规则编号；专门规则直接链接原文 |
| AI 开始开发 | [AGENTS.md](../AGENTS.md) | 必读文件和现行职责类定位 |
| 界面设计 | [DESIGN.md](development/DESIGN.md) | 唯一的界面颜色、尺寸、组件和视觉验收规范 |
| 本地构建／开发引擎 | [native/README.md](native/README.md) | 环境与初始化、应用构建、固定 SDK、开发 SDK、打包和审计 |
| GitHub CI／预发布／正式发布 | [RELEASING.zh-CN.md](RELEASING.zh-CN.md) | 签名配置、标签、四 ABI 准备、附件和失败处理 |
| 核对署名与许可放置 | [CREDITS.zh-CN.md](CREDITS.zh-CN.md) | 作者、组件、条款及源码／APK 位置；分发待核实项 |
| 查看本次许可审计 | [LICENSE_AUDIT.zh-CN.md](LICENSE_AUDIT.zh-CN.md) | 非词库组件的来源、APK 声明、当前修复及未解决的分发条件 |
| 真实设备补验 | [MANUAL_TEST.zh-CN.md](testing/MANUAL_TEST.zh-CN.md) | 指定版本手测步骤，安装前核对实际包和签名 |

通用规则只在规则总表维护；UI、布局字段及协议继续在各自专项文件维护。README 介绍项目并可提供必要的快速开始，详细构建与维护说明放在本目录。

## 随包 AI 文档

维护源文件位于 `docs/assistants/layout/`，连同示例及 `skill-manifest.json` 由构建复制至 APK 的 `assistants/layout/`，不维护第二份源文件。修改后须核对清单；这些不是外部编程助手必须自动执行的全局 skill。

| 文件 | 内容职责 |
| --- | --- |
| [layout/SKILL.md](assistants/layout/SKILL.md) | 外部布局 AI 流程、语法导航及示例 |
| [layout/system.md](assistants/layout/system.md) | 应用内助手的受限读取／提案协议、确认与保存边界 |
| [format.md](assistants/layout/references/format.md) | JSON 结构、entry、方案／层／分体回退、辅助栏 |
| [keys.md](assistants/layout/references/keys.md) | 键型、颜色、权重、行高、合成覆盖 |
| [actions.md](assistants/layout/references/actions.md) | 宏、KeyRef、动作槽、物理手势与层 |
| [configuration.md](assistants/layout/references/configuration.md) | 导入／保存／启用、上游网页差异、助手范围 |
| [special-layouts.md](assistants/layout/references/special-layouts.md) | 编辑网格、工具栏、ButtonsLayout、弹出菜单 |
| [troubleshooting.md](assistants/layout/references/troubleshooting.md) | 真实错误与定位 |
| [sources.md](assistants/layout/references/sources.md) | 当前源码定位、固定上游出处及覆盖范围 |
| [verification.md](assistants/layout/references/verification.md) | 本仓库可用的验证入口、历史证据限制 |

布局技能名为 `rime-lince-layout`，与宿主文档及同步工具一致。Fcitx namespace、Binder descriptor 和布局字段可按规则总表 APP-01 配套迁移；来源文档中的项目名保留实际归属。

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
| [clearurls/NOTICE.md](notices/clearurls/NOTICE.md) | ClearURLs 随包数据来源与许可 |
| [BUNDLED_FIXTURES.md](testing/BUNDLED_FIXTURES.md) | 历史升级夹具的固定字节和摘要约束 |

## 可执行配置与第三方资料

工具版本由 [Wrapper](../gradle/wrapper/gradle-wrapper.properties)、[Versions.kt](../build-logic/convention/src/main/kotlin/Versions.kt)、[libs.versions.toml](../gradle/libs.versions.toml) 维护。SDK 来源见 [rime-sdk.lock.json](../native/rime-sdk.lock.json)，资源范围／许可分类见 [bundle-policy.json](../rime/bundle-policy.json)，子模块地址见 [.gitmodules](../.gitmodules)。`rime-lince` Gitlink 基线、自动资源快照和上游检查流程见 [本地构建说明](native/README.md)。

CI 实际执行范围见 [ci.yml](../.github/workflows/ci.yml)，发行入口及共用流程见[发行说明](RELEASING.zh-CN.md)。[Android 准备 action](../.github/actions/android-setup/action.yml)供 CI 和发行复用；[旧 JVM composite action](../.github/actions/jvm-checks/action.yml)仍未被 workflow 调用，普通 CI 的 JVM 范围以 workflow 中的命令为准。Issue 表单见 [.github/ISSUE_TEMPLATE](../.github/ISSUE_TEMPLATE)，翻译路径见 [transifex.yml](../transifex.yml)。

[LICENSE](../LICENSE)、各组件的许可证正文、两个固定子模块自身的 Markdown 保留原位，不属于本项目可统一改写的规约；保留它们自己的语言、结构和署名。子模块文档须按 Gitlink 对应版本阅读。

## 维护和核对

先按规则总表的 DOC 条目确认改动落点，随后检查 `git diff --check`、本地文件／章节链接、当前命令入口及事实来源。随包声明的维护源也在本目录，由构建复制到既有 APK 路径；声明位置见[许可总览](CREDITS.zh-CN.md)。旧源码目录不保留说明副本或跳转文件。随包文档还须执行 `./gradlew -PbuildABI=arm64-v8a :app:verifyAssistantAssets`。实际构建运行使用 Java 17；不调用历史私人脚本。新增日期报告要区分本轮验证与引用的历史结果。

过时的自维护文档和闲置夹具可按规则总表 DOC-04／DOC-09 清理，并同步本索引、链接和源码归档清单。未来若建立自有文档站，先明确代码版本映射、维护源、构建和部署流程，再加入导航、搜索及发布检查。
