# 文档索引

导航：[项目说明](../README.md) · [工作入口](../AGENTS.md) · [规则总表](RULES.zh-CN.md) · [架构节点](architecture/README.md)

本页列出仓库内受版本控制的自维护 Markdown 及其职责；精确字段、协议与版本只在其唯一来源文件维护。

## 核心入口与架构

| 文档 | 职责 |
| --- | --- |
| [RULES.zh-CN.md](RULES.zh-CN.md) | 通用协作、身份、引擎、数据、构建、验证、发行与文档规则 |
| [architecture/README.md](architecture/README.md) | 前端／后端节点与专题总览 |
| [architecture/frontend/](architecture/frontend/README.md) | 设置页、候选展开动画、主题与样式节点 |
| [architecture/backend/](architecture/backend/README.md) | 运行时、候选上下文重排、方案与资源基线节点 |
| [architecture/updates.md](architecture/updates.md) | 更新检查与 `DownloadManager` 链路 |
| [native/README.md](native/README.md) | 本地构建、SDK 锁、初始化、输入纠错、离线联想与 APK 审计 |
| [RELEASING.zh-CN.md](RELEASING.zh-CN.md) | GitHub CI、签名配置、版本触发与发行产物 |
| [development/DESIGN.md](development/DESIGN.md) | Material 3 Expressive 配色、组件、页面分类与交互边界 |
| [development/PREDICTION.zh-CN.md](development/PREDICTION.zh-CN.md) | 上屏后联想开关的资源归属、行为验证与性能边界 |
| [development/BUNDLED_FIXTURES.md](development/BUNDLED_FIXTURES.md) | 随包资源夹具的来源、字节与摘要 |

## 布局规范

[layout/README.md](layout/README.md) 汇总布局 JSON、键型、动作、配置与排错（仓库内文档，不随 APK 打包）：

- [format.md](layout/references/format.md) · [keys.md](layout/references/keys.md) · [actions.md](layout/references/actions.md) · [configuration.md](layout/references/configuration.md)
- [special-layouts.md](layout/references/special-layouts.md) · [troubleshooting.md](layout/references/troubleshooting.md) · [sources.md](layout/references/sources.md) · [verification.md](layout/references/verification.md)

## 工具与评测

| 文档 | 职责 |
| --- | --- |
| [tools/CORRECTION_EVALUATION.zh-CN.md](tools/CORRECTION_EVALUATION.zh-CN.md) | 纠错评测语料、诊断与宿主重放入口 |
| [tools/CANDIDATE_RERANKING_EVALUATION.zh-CN.md](tools/CANDIDATE_RERANKING_EVALUATION.zh-CN.md) | 候选重排配对捕获、指标与比较器 |
| [tools/input-perf/P4_README.md](tools/input-perf/P4_README.md) / [P4_PROTOCOL.md](tools/input-perf/P4_PROTOCOL.md) | 离线输入性能分析器与完整采样协议 |
| [tools/screen-perf/README.md](tools/screen-perf/README.md) | 历史触摸／录屏工具说明 |
| [tools/candidate-perf/README.md](tools/candidate-perf/README.md) | 历史首次候选对照 |
| [tools/foxy-perf/README.md](tools/foxy-perf/README.md) | 历史外部 APK 对照 |
| [tools/settings-ui-palettes/README.md](tools/settings-ui-palettes/README.md) | 设置配色生成器与再生成参数 |
| [tools/stroke-data/VALIDATION.md](tools/stroke-data/VALIDATION.md) / [NOTICE.md](tools/stroke-data/NOTICE.md) | 笔画数据验证与来源声明 |

## 许可、隐私与随包声明

| 文档 | 职责 |
| --- | --- |
| [CREDITS.zh-CN.md](CREDITS.zh-CN.md) | 组件作者、许可范围与声明放置总览 |
| [LICENSE_AUDIT.zh-CN.md](LICENSE_AUDIT.zh-CN.md) | 许可实证、排除范围与待办 |
| [PRIVACY.zh-CN.md](PRIVACY.zh-CN.md) | 离线隐私政策 |
| [branding/NOTICE.md](branding/NOTICE.md) | 应用图标与历史素材出处 |
| [notices/SOURCE_DELIVERY.md](notices/SOURCE_DELIVERY.md) | 对应源码交付状态与核对方式 |
| [notices/long-sentence-model/NOTICE.md](notices/long-sentence-model/NOTICE.md) | Qwen 长句模型来源、摘要与上游许可 |
| [notices/spdx/README.md](notices/spdx/README.md) | APK 离线 SPDX 正文来源与 SHA-256 |
| [notices/material-icons/NOTICE.md](notices/material-icons/NOTICE.md) · [notices/ndk/NOTICE.md](notices/ndk/NOTICE.md) · [notices/desugar/NOTICE.md](notices/desugar/NOTICE.md) · [notices/native-headers/NOTICE.md](notices/native-headers/NOTICE.md) · [notices/okhttp/NOTICE.md](notices/okhttp/NOTICE.md) · [notices/clearurls/NOTICE.md](notices/clearurls/NOTICE.md) | 随包第三方组件 NOTICE |

## 可执行配置

- 工具版本：[gradle-wrapper.properties](../gradle/wrapper/gradle-wrapper.properties) · [Versions.kt](../build-logic/convention/src/main/kotlin/Versions.kt) · [libs.versions.toml](../gradle/libs.versions.toml)
- SDK 与资源：[native/rime-sdk.lock.json](../native/rime-sdk.lock.json) · [rime/bundle-policy.json](../rime/bundle-policy.json) · [.gitmodules](../.gitmodules)
- CI 与发行：[ci.yml](../.github/workflows/ci.yml) · [release-prepare.yml](../.github/workflows/release-prepare.yml) · [release.yml](../.github/workflows/release.yml) · [pre-release.yml](../.github/workflows/pre-release.yml)
