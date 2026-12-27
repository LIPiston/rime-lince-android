# AGENTS.md — 猞猁拼音 Android

导航：[文档索引](docs/DOCUMENTATION.zh-CN.md) · [架构节点](docs/architecture/README.md) · [规则总表](docs/RULES.zh-CN.md) · [项目说明](README.md)

修改前必读 [规则总表](docs/RULES.zh-CN.md)。事实以代码、构建和本次验证为准，历史报告不代表当前通过。

本项目为中州鹅衍生的独立猞猁拼音 Android 应用，保留上游历史与组件许可。主线为 `main`；分支、远端和子模块状态以现场检查为准。

## 关键路径

架构：`Kotlin → 单一 owner → JNI → librime`，不设产品 flavor。

| 位置 | 职责 |
| --- | --- |
| `app/src/main/` | 输入、键盘／候选、设置、布局／主题、语音／AI、数据与更新 |
| `app/src/main/java/org/fcitx/fcitx5/android/core/engine/` | 运行时引擎来源、授权、探测与配置绑定 |
| `direct-rime/src/engine/java/`、`direct-rime/src/main/cpp/` | 引擎接口、快照与 JNI |
| `native/rime-sdk.lock.json`、`native/rime-prelude` | 固定 SDK 锁与共享预设子模块 |
| `rime/rime-lince`、`rime/bundle-policy.json` | 资源基线 Gitlink 与策略（更新基线需递增 `resourceEpoch`） |

直连后端：`DirectRimeBackend` 是唯一 native owner，持有实时 Binding／Snapshot／started、输入 epoch、keyGate 与事件交付；`DirectRimePublicationState` 持有展示缓存与发布版本。

| 职责 | 入口 |
| --- | --- |
| 管理命令／profile | `DirectRimeManagementCommands`、`DirectRimeProfileOperations` |
| 展示／菜单／发布／提示 | `DirectRimePresentation`、`DirectRimeStatusMenu`、`DirectRimePublicationState`、`DirectRimeStatusHintScheduler` |
| 引擎激活／槽切换 | `DirectRimeEngineOperations` |
| 更新准备／维护恢复 | `DirectRimeMaintenanceFiles`、`DirectRimeMaintenanceCoordinator` |
| 候选／音节目标校验 | `DirectRimeInteractionTargets` |

职责类不得建立可独立更新的绑定、native 快照或门控副本；沿用既有 owner、dispatcher 和 scope，保留 generation／native revision／candidateVersion／tabsRevision 校验与交付顺序。

## 改动前必读

先查 `git status --short --branch`、`git branch -vv`、`git submodule status`、`git worktree list`、`git remote -v`，保留已有修改。找符号同时查生产调用与测试。

| 改动领域 | 必读 |
| --- | --- |
| 前后端节点／设置／候选／双拼／更新 | [架构节点](docs/architecture/README.md) 对应专题 |
| 输入、候选、生命周期、Direct Boot、同步、备份 | 规则总表 `ENG`／`DATA` 条目及对应代码与测试 |
| 设置、布局、主题、辅助面板 | [DESIGN.md](docs/development/DESIGN.md)、[布局说明](docs/layout/README.md)、规则总表 `UI`／`LAYOUT` |
| 外部语音 AIDL／授权／回填 | [语音 AIDL](lib/common/src/main/aidl/org/fcitx/fcitx5/android/common/ipc/)、规则总表 `VOICE` |
| SDK、引擎变体、依赖 | [native/README.md](docs/native/README.md)、规则总表 `BUILD`／`ENG` |
| 文档与目录整理 | [文档索引](docs/DOCUMENTATION.zh-CN.md)、规则总表 `DOC`／`GIT` |

**计划与草稿约定**：所有实施计划、交接方案和临时设计草稿统一放在本地忽略目录 `docs/testing/plans/`，不纳入 Git 提交。

## 构建与收尾

**禁止本地构建 Release**（含未签名包、试构建及间接构建任务）。发行只走 [GitHub Actions](docs/RELEASING.zh-CN.md)。准备创建并推送 tag 触发 Release 前，先对照改动文件整理文档（判断修改／修正／新增），详见规则总表 `RELEASE-11`。

使用 Java 17，从仓库根执行：

```sh
./prepare_personal_build.sh
./gradlew -PbuildABI=arm64-v8a :app:assembleDebug
./gradlew -PbuildABI=arm64-v8a :app:testDebugUnitTest --tests 'org.fcitx.fcitx5.android.core.InputEventQueueTest'
python3 tools/check-junit-results.py
```

本地 Debug 使用固定 Gitlink 基线，不因上游 `main` 前移或断网阻断。收尾检查 diff 与 Git 状态，如实报告实际验证与未测范围。
