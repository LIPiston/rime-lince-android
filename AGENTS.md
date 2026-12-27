# AGENTS.md — 猞猁拼音 Android

导航：[文档索引](docs/DOCUMENTATION.zh-CN.md) · [架构节点](docs/architecture/README.md) · [规则总表](docs/RULES.zh-CN.md) · [项目说明](README.md)

供本仓库及 fork 的 AI 编程助手使用。路径相对仓库根；遵循当前授权与目录指令。开始修改前必须阅读 [规则总表](docs/RULES.zh-CN.md)，全部现行文档及其职责见 [文档索引](docs/DOCUMENTATION.zh-CN.md)，产品介绍见 [项目说明](README.md)。事实以代码、构建和本次验证为先，历史报告不代表当前通过。

本项目为中州鹅衍生的独立猞猁拼音 Android 应用；保留上游历史和组件许可。
`rime/rime-lince` 的 Gitlink 是可按需调整的资源基线；更新时审查所选上游提交，并递增 `rime/bundle-policy.json` 的 `resourceEpoch`。CI／发行自动选择上游 main 并固定本次快照，覆盖只写生成副本。当前代码主线为 `main`；分支和远端以现场检查及当前授权为准。

## 项目与入口

架构为 Kotlin → 单一 owner → JNI → librime，不设产品 flavor。现有 Fcitx namespace、类名、IPC/AIDL 和布局字段可按实际需要迁移；修改前核对调用、外部使用方及已有数据，配套更新实现、迁移和验证。

| 位置 | 内容 |
| --- | --- |
| `app/src/main/` | 输入、键盘／候选、设置、布局／主题、语音／AI、数据与更新 |
| `app/src/main/java/org/fcitx/fcitx5/android/core/engine/` | 运行时引擎来源、授权、探测与配置绑定 |
| `direct-rime/src/engine/java/`、`direct-rime/src/main/cpp/` | 引擎接口、快照和 JNI，主应用与诊断模块共用 |
| `native/rime-sdk.lock.json`、`native/rime-prelude` | 固定引擎 SDK 来源及共享预设子模块 |

直连后端位于 `app/src/main/java/org/fcitx/fcitx5/android/core/`。`DirectRimeBackend` 保留唯一 native owner、实时 Binding／Snapshot／started、输入 epoch、keyGate 与事件交付；展示缓存及发布版本由 `DirectRimePublicationState` 持有。

前端／后端节点的当前入口、设置页、候选抽屉、双拼方案和更新链路见[架构节点](docs/architecture/README.md)，修改时先进入对应专题页再定位代码和测试。

| 职责 | 当前入口 |
| --- | --- |
| 管理命令解码／profile 操作 | `DirectRimeManagementCommands`、`DirectRimeProfileOperations` |
| 展示转换／菜单／发布缓存／提示 | `DirectRimePresentation`、`DirectRimeStatusMenu`、`DirectRimePublicationState`、`DirectRimeStatusHintScheduler` |
| 引擎激活／槽切换 | `DirectRimeEngineOperations` |
| 更新准备／维护与绑定恢复 | `DirectRimeMaintenanceFiles`、`DirectRimeMaintenanceCoordinator` |
| 候选／音节目标与光标校验 | `DirectRimeInteractionTargets` |

改动先从真实 API／服务调用定位职责类与测试，沿用既有 owner、dispatcher 和 scope。职责类不得建立可独立更新的实时绑定、native 快照或输入门控副本；保留动态状态读取、generation／native revision／candidateVersion／tabsRevision 各自的校验、取消恢复及事件交付顺序。

专项文档集中于 `docs/`，随代码在 `main` 维护；**后续所有计划、交接方案与临时设计草稿统一放在本地忽略目录 `docs/testing/plans/`**，不纳入 Git 提交。根目录保留本文件作为工作导航，并保留 `README.md` 作为项目入口。上游文档站只作历史架构参考，不作为本项目的现行规约或验证证据。本仓库不依赖维护者私有脚本。

## 开始修改前

先查 `git status --short --branch`、`git branch -vv`、`git submodule status`、`git worktree list` 和 `git remote -v`，保留已有修改与暂存。分支和远端以现场为准。

有 `origin` 且需要更新时用 `git fetch --no-recurse-submodules --prune origin`；按构建需要初始化子模块。资源 Gitlink 可按审查结果更新；本地 Debug 使用固定基线并检查子模块 HEAD 与 Gitlink 一致，不因上游 main 前移或暂时无法联网阻断；显式选择快照时仍校验快照与 Gitlink。CI／发行则按资源快照流程选择 main，并要求其为 Gitlink 基线的后继提交。找符号同时查生产调用和测试，文件存在不等于仍在使用。

按改动阅读相关契约：

| 改动 | 必读 |
| --- | --- |
| 输入、候选、生命周期、Direct Boot、配置、同步、统计与方案更新 | 规则总表 ENG／DATA 条目及对应生产调用和测试 |
| 设置、布局、主题、辅助面板 | [DESIGN.md](docs/development/DESIGN.md)、[布局说明](docs/layout/README.md)、规则总表 UI／LAYOUT 条目 |
| 外部语音服务、授权与回填 | [语音 AIDL](lib/common/src/main/aidl/org/fcitx/fcitx5/android/common/ipc/)、语音生产调用与测试、规则总表 VOICE／LAYOUT 条目 |
| SDK、引擎变体与依赖 | [native/README.md](docs/native/README.md)、规则总表 BUILD／ENG 条目 |
| 备份与恢复 | 规则总表 DATA 条目及 `UserDataRestore*`／`ProtectedBackup*` 生产实现和测试 |
| 文档、历史和分支整理 | [文档索引](docs/DOCUMENTATION.zh-CN.md)、规则总表 DOC／GIT 条目 |

## 构建与收尾

本地只构建 Debug／AndroidTest 并运行测试。**禁止本地构建 Release**，包括未签名包、试构建和会间接构建 Release 的任务。发行准备、签名和发布只走 [GitHub Actions 发行流程](docs/RELEASING.zh-CN.md)。仅准备时手动运行 `release-prepare.yml`，使用已有标签；推送版本标签会公开发布，须按规则总表 AI-04、BUILD-07、RELEASE-07 核对授权。

基本命令从仓库根执行，运行和编译使用 Java 17：

```sh
./prepare_personal_build.sh
./gradlew -PbuildABI=arm64-v8a :app:assembleDebug
./gradlew -PbuildABI=arm64-v8a :app:testDebugUnitTest --tests 'org.fcitx.fcitx5.android.core.InputEventQueueTest'
python3 tools/check-junit-results.py
```

工具版本、输入与数据边界、按改动选择的最低验证、设备和性能证据要求、提交及发行授权统一见 [规则总表](docs/RULES.zh-CN.md)。[构建说明](docs/native/README.md)提供初始化、Windows 和 APK 审计入口；许可状态见 [致谢与许可](docs/CREDITS.zh-CN.md)。

完成后检查 diff 和 Git 状态，报告本次实际检查及未验证范围；涉及行为或构建协议时同步对应现行文档。日期报告保留失败与历史范围，不用旧结果代表本次验证。
