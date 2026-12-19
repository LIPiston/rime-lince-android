# 分支、文档与许可整理记录

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [规则](../RULES.zh-CN.md) · [实测记录](IMPLEMENTATION_STATUS.zh-CN.md)

日期：2026-12-19。工作目录为猞猁拼音 Android 仓库，整理基线 `7fcd589ac2585b021f1834085b78609c15e999b3`。首次整理时未提交；文档收尾时用户已授权本地提交。未推送、创建 PR、触发远端 CI 或上传发行物；没有修改第三方仓库和固定子模块。

## 分支与引用

| 对象 | 检查与处理 |
| --- | --- |
| `main` | 当前主线，保留；清理开始时工作树干净 |
| 本地 `Zhongzhou-Goose` | 指向 `8c724066c963fcf5399062450066ae16a4d46f5b`，全部提交已被 main 包含，先归档再用 `git branch -d` 删除 |
| `feat/associated-words` | 指向 `6531bc1cfa08278b0f46cdffc9834e1f1ca808f0`，也已被 main 包含；但独立 worktree 正在使用且含未跟踪 `ASSOCIATED_WORDS_PLAN.zh-CN.md`，保留分支、目录及该文件 |
| 本地远端 `zhongzhou-goose` | 原地址 `https://github.com/SandyYuR/Zhongzhou-Goose.git`；归档其全部引用后移除本地配置和跟踪引用，未删除服务器分支 |
| `origin` | 原本不存在；没有编造自有地址或创建远端 |
| `branch.main.vscode-merge-base` | 删除已失效的 `zhongzhou-goose/Zhongzhou-Goose` 本地配置 |
| 历史标签、Orca 检查点 | 保留，不将工具内部引用当产品分支删除 |

保留 worktree：主目录的 `main`，以及 `/home/lipiston/orca/workspaces/rime-lince-android/feat-associated-words`。这条绝对路径仅记录本次现场，不是后续操作前提。

归档前的上游远端跟踪引用如下，`HEAD` 与主分支指向同一提交：

| 引用（原 `refs/remotes/zhongzhou-goose/` 下） | 完整提交 |
| --- | --- |
| `HEAD`／`Zhongzhou-Goose` | `0ccc14f92e399a7b6fb484721d4a73b3ddb31b77` |
| `doc/builtin-evo-pr95` | `34b5adc73dc02f19ec400b7f2aea9250d9a83ab7` |
| `docs` | `959816ac813025409170afab43baa228c6b9aabb` |
| `fix/devcontainer-api37-platform` | `dd71c0ee396ffebde8e422a8c36e81ec30699cf7` |
| `fix/evo-engine-compat` | `a0a97bcdd0388a2a15a12f43c2a6e23d22aff8d9` |
| `fx` | `85e36f4b7529027046d0449e9bf4dc7b33e41f3a` |
| `trae/agent-HvWz4n` | `25936b5a9c0483bcd045f89912c63b669ea4bf72` |
| `trae/agent-V62Cqu` | `f744576215b9bfc919378c4894539519b6642b09` |

## 本地归档与恢复

Git 私有目录中保存 `branch-archives/2026-12-19-upstream-cleanup/refs.bundle` 及 `refs-before.json`。bundle 包含清理前 121 个引用的完整可达历史，`git bundle verify` 通过。它不包含本轮未提交工作树，也不会进入普通源码归档；需要保留清理前引用时须单独备份该目录。

bundle SHA-256：`df18d11c3e02b856dff0132e12f05c168b8435eb0299c55ef70d18d9fcc25327`。

从仓库根检查或恢复指定分支到新名字（不改现有 main）：

```sh
git bundle verify "$(git rev-parse --git-common-dir)/branch-archives/2026-12-19-upstream-cleanup/refs.bundle"
git bundle list-heads "$(git rev-parse --git-common-dir)/branch-archives/2026-12-19-upstream-cleanup/refs.bundle"
git fetch --no-recurse-submodules "$(git rev-parse --git-common-dir)/branch-archives/2026-12-19-upstream-cleanup/refs.bundle" refs/heads/Zhongzhou-Goose:refs/heads/archive/Zhongzhou-Goose
```

恢复归档的上游文档分支时，最后一条改为 `refs/remotes/zhongzhou-goose/docs:refs/heads/archive/upstream-docs`。恢复是按需操作，本轮没有执行。归档是本地 Git 历史备份，不是向上游推送的授权。

## 文档整理

- [规则总表](../RULES.zh-CN.md) 集中编号 AI、Git、项目、引擎、数据、UI／语音／布局、构建验证、性能、发行和文档规则。完整字段和协议通过专项文件维护，便于按编号精确修改。
- [文档索引](../DOCUMENTATION.zh-CN.md) 区分当前说明、随包 AI 文档、历史工具、历史规划及组件声明。当前文档随 main 维护，没有自有文档站，不再依赖本地不存在的 docs 分支。
- AGENTS 缩为入口和职责定位；README、设计约定、AIDL 接入、原生 SDK 说明与当前产品保持一致。原始任务书和日期报告标明历史范围，保留过去失败、未测和来源身份。
- 随包布局文档修复同级私人 checkout 链接，当前 Android 引用指本仓库文件；外部网页引用指固定历史提交。移除对不存在检查器和私人报告的依赖，更新资产摘要。
- 历史性能工具标明工作流缺失及包名限制；Issue 表单不再把中州鹅手册称为猞猁手册；翻译配置移除已删除原生后端的 PO 路径。

## 许可整理

新增 [致谢与许可](../CREDITS.zh-CN.md)，参考用户指定的猞猁资源 Credits 结构，按来源、范围和放置位置组织。指定独立工作区文件与固定子模块文件均为 SHA-256 `31759c3755e34d06c3671400fd0e80315214cd96c177c35093fa6a3e2c201666`；未修改这两个原件。

资源 Credits 的生成副本保留署名、原文和修改说明，只修正打包后的链接；许可正文继续原样复制。APK 补入前端许可、rime-prelude 许可、图标声明、Material 素材／配色条款；许可页增加离线查看入口，Lua 的既有 HTML 声明显示为可读正文。按锁定 SDK 清单修正旧原生组件展示版本，未升级依赖或改锁。

声明变更同样改变资源清单摘要，因此将 `resourceEpoch` 从3递增到4，满足安装器的升级顺序检查；资源内容和固定子模块不变。新增只变声明的3→4升级回归，覆盖相同序号拒绝、个人修改、用户词库和删除状态保留。

源码归档器显式收录本轮新文档及许可页字符串；未知未跟踪文件仍不自动收入。分发门禁未放宽，五项资源授权阻塞和 Maven 对应源码等待办继续保留在[发行检查单](../RELEASE_CHECKLIST.zh-CN.md)。

## 本轮验证

- Python 资源／Lua／归档边界测试：16 项通过，包含新增的生成 Credits 链接和许可正文逐字节核对；失败、错误、跳过均为 0。
- Java 17、离线、ARM64：随包资产校验与 Debug 构建通过；5 个定向 JVM suite 共124项，失败／错误／跳过均为0，包含只变声明的升级用例；JUnit XML 已用仓库工具核对。
- 实际 APK 的资源清单、native 白名单／压缩／16 KiB 对齐及静态链接审计通过；6 项新增项目声明与 SDK 许可正文逐字节核对，11 项原生组件展示元数据匹配本轮输入。
- `audit --distribution` 按预期以退出码1列出萌娘、Minecraft、天文台、英文语料、搜狗热词五项；这表示门禁有效，不是发行许可通过。
- 全部36份自维护 Markdown 纳入文档索引；本地文件／章节链接、5份示例严格 JSON 解析及 `git diff --check` 通过。未请求远端链接，未建立或构建文档站。
- 已运行来源包生成及清单校验，核对新文档／字符串收录、固定子模块展开和秘密／生成物排除；最终来源包及 APK 摘要单独写入不参与归档的状态记录，避免自引用。

本轮未操作设备，未验证许可页的实际滚动与视觉；未做四 ABI Release、签名发行、远端 CI 或公开链接完整性检查。补齐声明不等于已经取得完整资源的公开分发许可。

## 2026-12-19 后续：集中到 docs

按用户后续要求，全部34份专项自维护文档及布局示例迁入 `docs/`；根目录保留 [AGENTS.md](../../AGENTS.md) 作为工作导航和 [README.md](../../README.md) 作为项目入口。上文记录的是首次整理，当前目录规则以[规则总表 DOC 条目](../RULES.zh-CN.md#文档维护)为准。

| 目录 | 维护内容与关联 |
| --- | --- |
| `docs/` | [项目说明](../../README.md)、[文档索引](../DOCUMENTATION.zh-CN.md)、[规则总表](../RULES.zh-CN.md)、[许可总览](../CREDITS.zh-CN.md)、[发行检查单](../RELEASE_CHECKLIST.zh-CN.md) |
| `docs/development/`、`docs/native/` | [界面约定](../development/DESIGN.md)、[语音接入](../development/ASR_VOICE_INPUT_AIDL_INTEGRATION.md)、[SDK 与构建](../native/README.md) |
| `docs/testing/`、`docs/history/` | [手测清单](../testing/MANUAL_TEST.zh-CN.md)、[升级夹具说明](../testing/BUNDLED_FIXTURES.md)、历史规划与[日期实测](IMPLEMENTATION_STATUS.zh-CN.md) |
| `docs/assistants/layout/` | [布局技能](../assistants/layout/SKILL.md)、[宿主协议](../assistants/layout/system.md)、语法参考、5份示例及资产清单 |
| `docs/tools/`、`docs/branding/`、`docs/notices/` | 工具说明／验证、[图标来源](../branding/NOTICE.md)、[字体来源](../notices/FONT_ORIGIN.md)与[ClearURLs 声明](../notices/clearurls/NOTICE.md) |

普通页面增加返回文档索引及相关专题的导航，所有本地链接按新位置重算。协议与语法文件沿既有关系互引，不复制字段规范；源码、固定子模块、许可正文和测试夹具保留其实际位置及内容。

构建从 docs 的唯一维护源复制布局资料、图标／笔画／ClearURLs 声明和 Credits，APK 内路径保持原有协议。同步工具、APK 核验器、对应测试、手动发行材料路径和源码归档白名单同步更新。CI 范围选择器仍对随包 docs 启用应用检查，避免将其误判为普通说明改动。

本次迁移没有修改资源策略、epoch、SDK 或依赖，没有继续删除分支。构建、APK、来源包及链接的本次验证与摘要单独记入[日期实测](IMPLEMENTATION_STATUS.zh-CN.md#docs-migration-2026-12-19)，不以首次整理结果替代迁移后验证。

## README 与提交收尾

根 README 精简为项目简介、主要功能、文档入口与许可链接。初始化、Windows、构建及审计命令统一移至[构建说明](../native/README.md)，规则与索引同步修正引用；README 不再承载维护流程、实现细节或日期测试报告。

本次文档、许可及构建适配按用户授权一并本地提交；现场 `.idea/` 五份配置及 `.vscode/tasks.json` 的删除来源未确认，保留工作区状态并排除在本次提交之外。没有推送授权。

## 2026-12-19 后续：IDE 配置与非词库许可审计

用户明确要求删除 IDE 配置后，将上述5份 `.idea/` 文件及 `.vscode/tasks.json` 一并删除；`.gitignore` 忽略 `.idea/`、`.vscode/`、`*.iml`、`*.ipr`、`*.iws`。此前“保留工作区现场”的状态仅描述 README 清理提交，不代表当前仍保留这些文件。

非词库许可证审计与来源、实际 APK 摘要、未闭环分发义务及逐项验证见[许可审计](../LICENSE_AUDIT.zh-CN.md)。审计没有重新检查 Rime 词库，也没有改变已有五项分发阻塞。清理后的本地分支与引用以 Git 现场为准：保留 `main` 及占用其他 worktree 的功能分支；中州鹅遗留引用此前已本地归档并清理，没有删除远端服务器分支，也未推送。

## 2026-12-19 后续：合入纠错并清理两个功能分支

用户授权合入并清理 `LIPiston/纠错实现`，随后追加处理 `feat/associated-words`。本轮结果如下，上文保留功能分支的描述仅代表此前现场。

| 分支 | 本次处理与恢复入口 |
| --- | --- |
| `LIPiston/纠错实现` | 收录工作区15个未提交文件，原提交 `b2e971d921a1ce3b6ba1b871decc504dc96672c9`；对齐主线后为 `0f5e9d7351d167e4b62c7db6a03bc0eb048353a2`，快进合入 `main` 后删除分支。可用 `git branch 'LIPiston/纠错实现' 0f5e9d7351d167e4b62c7db6a03bc0eb048353a2` 恢复引用 |
| `feat/associated-words` | 指向 `6531bc1cfa08278b0f46cdffc9834e1f1ca808f0`，全部提交已在 `main`，`merge --ff-only` 确认无新增提交；归档唯一未跟踪的计划文件后删除分支。可用 `git branch feat/associated-words 6531bc1cfa08278b0f46cdffc9834e1f1ca808f0` 恢复引用 |

Git 私有目录的 `branch-archives/2026-12-19-pinyin-correction/` 保存原纠错提交的增量 `branch.bundle`、引用元数据、首次失败和最终通过的验证记录；`git bundle verify` 已通过，其前置提交仍在 `main` 历史内。`branch-archives/2026-12-19-associated-words/` 保存 `ASSOCIATED_WORDS_PLAN.zh-CN.md` 原件及其 SHA-256／恢复元数据，复制后已逐字节核对。两处归档仅存在于本地 Git 私有目录，不随普通源码克隆分发。

删除前均核对独有提交、合并关系及工作区状态；纠错工作区的两个子模块也均干净，忽略文件仅为已核对的构建产物、SDK 和缓存。本轮 APK 与证据先保存至主目录的 `build/pinyin-correction-merge/`，再移除两个独立 worktree。清理后只保留 `main` 分支和主工作区；两个固定子模块及远端配置不变，没有推送或删除服务器分支。关联的构建、测试、失败与未测范围见[本轮实测记录](IMPLEMENTATION_STATUS.zh-CN.md)。
