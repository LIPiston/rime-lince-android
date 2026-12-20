# 猞猁拼音 Android 规则总表

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [工作入口](../AGENTS.md) · [致谢与许可](CREDITS.zh-CN.md)

整理日期：2026-12-19，资源升级与备份边界更新于2026-12-20。适用范围为本仓库的 AI 协作、项目边界、文档、构建、验证和发行。规则编号供讨论和精确修改使用，例如“将 GIT-03 改为……”。本次整理不表示设备验收或发行许可已经完成。

本表集中维护通用规则；界面尺寸、布局字段、IPC 和采样协议的完整细则仍由下列专门文件维护，表中直接链接其唯一维护入口。代码、锁文件、构建和实际测试是核对实现事实的依据；发现实现与规则不一致时记录差异，不用历史报告宣称当前通过。

## AI 工作与授权

| 编号 | 规则 |
| --- | --- |
| AI-01 | 修改前阅读 [AGENTS.md](../AGENTS.md)、本表和相关专项文档；遵循当前用户授权及适用的目录指令。已有授权继续有效，不因整理文档重新要求确认。 |
| AI-02 | 先检查状态、分支、子模块、worktree 和远端，保留已有修改、暂存及未知文件；不覆盖其他任务或工作区的内容。命令见下方。 |
| AI-03 | 找符号同时检查生产调用与测试；文件存在不等于仍被使用。先沿真实 API／服务调用定位职责类，再修改。 |
| AI-04 | 常规本地编辑、构建和适当验证沿当前授权完成。提交、推送、PR、发布、依赖变更和上传须有明确授权；授权某一项不自动授权其余项目。 |
| AI-05 | 仅暂存明确指定的文件；保护签名、凭据、个人数据和未知目录。不把密钥、密码或私人日志写入源码、命令参数或归档。 |
| AI-06 | 不为通过检查删除断言、跳过失败、软化门禁，或修改锁／生成物来绕过下载和校验问题。失败与阻塞如实报告。 |
| AI-07 | 构建、测试、设备和性能结论分别陈述，附本次实际证据及未测范围。不能把历史结果、组件图或构建成功当作设备验收。 |
| AI-08 | 收尾复查 diff、路径、链接和 Git 状态。行为变化同步现行说明，构建／协议变化同步专项文档，实测结果按日期记入状态记录。 |

```sh
git status --short --branch
git branch -vv
git submodule status
git worktree list
git remote -v
```

## 分支与远端

| 编号 | 规则 |
| --- | --- |
| GIT-01 | 当前代码主线为 `main`。分支、远端及 worktree 以现场检查为准，不沿用中州鹅默认分支名或维护者本机路径。 |
| GIT-02 | `origin` 只能指向用户明确指定的自有仓库；不存在时不假设已有 GitHub 项目，不向中州鹅或其他来源仓库推送。子模块 URL 与主仓库远端分别管理。 |
| GIT-03 | 删除分支前核对其独有提交、合并关系、占用 worktree 和未提交文件；需要保留的独有历史先归档并验证。当前已授权的遗留分支清理无需重复确认；实际远端删除须在授权范围内并核对仓库归属。 |
| GIT-04 | 清理远端跟踪引用不等于删除服务器分支；移除本地远端配置不改上游仓库。记录清理对象、完整提交和恢复入口。 |
| GIT-05 | 保持线性历史并沿用仓库身份；提交采用 Conventional Commits 格式：`type(scope): description`，scope 可省略，type 使用英文小写（如 `feat`、`fix`、`docs`）。摘要简洁说明变更；需要正文时，与摘要空一行。摘要和正文可使用中文，措辞参考近期提交记录；破坏性变更使用 `!` 或 `BREAKING CHANGE:` 标记。强推须明确授权并使用 `--force-with-lease`。 |
| GIT-06 | 有 `origin` 且需要更新时，使用 `git fetch --no-recurse-submodules --prune origin`。不为文档整理追踪子模块远端最新提交。 |

历史标签和工具内部检查点不作为产品开发分支使用。

## 项目身份与功能范围

| 编号 | 规则 |
| --- | --- |
| APP-01 | 产品名为“猞猁拼音”，applicationId 为 `io.github.lipiston.rimelince`；Debug 显示名称为“猞猁拼音测试版”，包名保留 `.debug`。Fcitx 源码 namespace、类名、IPC/AIDL、布局字段及必要资源标识用于兼容，不进行无关重命名。 |
| APP-02 | 不设产品 flavor，APK 按 Debug／Release 输出到常规目录，架构为 Kotlin → 单一 owner → JNI → librime；不恢复旧 Fcitx 原生后端／子模块、`app/src/main/cpp`、`mainline` 或后端开关。 |
| APP-03 | `rime/rime-lince` 的 Gitlink 是资源基线；CI 自动获取上游 main，发行在开始时选择一次资源快照，后续全部任务使用同一 SHA。默认全拼 `lince` 加自然码、微软、小鹤三种双拼，`melt_eng`、`radical_pinyin` 只作依赖；完整 ID 和范围以 [bundle-policy.json](../rime/bundle-policy.json) 为准。 |
| APP-04 | 首版不纳入 CyIME 九键 `t9` 和 `lince_14jian` 方案。现有布局辅助栏／T9 兼容字段的保留，不表示内置九键方案已适配。 |
| APP-05 | Android 覆盖只写 `app/build/generated/lince-assets/`，不改资源文件、不执行 CyIME 打包脚本。CI／发行在临时 checkout 拉取资源 main，更新临时索引中的 Gitlink 和策略序号，记录快照；不创建提交或推送。快照内检查不再追逐 main；普通本地构建仍检查基线与 main 是否一致。网络失败、改写历史、dirty 资源或覆盖／依赖不兼容时停止。 |
| APP-06 | 保留通用导入、备份、恢复、主题／布局编辑、重新部署、外部 Android 语音服务及原生布局助手；普通中文输入不依赖网络。 |
| APP-07 | JS 宿主、插件管理、QuickJS、独立图标主题、Foxy 专用功能及随机主题生成已经移除；旧插件宏整条拒绝，默认图标仍兼容既有槽名。不得根据上游手册恢复这些入口。 |
| APP-08 | 万象专用管理首版禁用；通用“中州韵设置”名称表示 Rime 功能，不是中州鹅品牌残留。Android 源码与发行仓库为 [LIPiston/rime-lince-android](https://github.com/LIPiston/rime-lince-android)；自动更新入口只有在真实签名发行流程配置后才启用，不编造下载、隐私政策或问题反馈网址。 |
| APP-09 | 保留中州鹅、Fcitx5 Android、librime、OpenCC、猞猁、雾凇及其他组件的来源、版权头和许可。历史出处中的旧名称、固定提交及标签不能批量替换成猞猁名称。图标来源见 [branding/NOTICE.md](branding/NOTICE.md)。 |

## 引擎、输入与候选

| 编号 | 规则 |
| --- | --- |
| ENG-01 | `DirectRimeBackend` 持有唯一 native owner、实时 Binding／Snapshot／started、输入 epoch、keyGate 及事件交付；`DirectRimePublicationState` 持有展示缓存和发布版本。职责分工见 [AGENTS.md](../AGENTS.md)。 |
| ENG-02 | 沿用现有 owner、dispatcher 和 scope。职责类只能动态读取实时状态，不建立可独立更新的绑定、native 快照、门控、线程或生命周期副本。 |
| ENG-03 | 输入入队前取 ticket，沿既有串行队列执行。提交、删除、按键转发和生命周期事件保序保全；只合并相邻展示，不跨副作用边界。owner 不等待 UI 消费。 |
| ENG-04 | 分别保留 generation、native revision、candidateVersion 和 tabsRevision 的语义及校验时点。候选／音节目标绑定实际显示代次；维护、取消、关机和迟到回调不能复活旧会话。 |
| ENG-05 | 分页候选经 `InputBroadcaster` 按 `PagedCandidateReceiver` 能力为每个接收方分发一种表示；兼容列表接收方，不用超时猜分发模式。分页遇组合变化取消。 |
| ENG-06 | 普通候选绑定不拆分字形簇，只在上滑选字时解析。字体引用变化清理测量／绘制变换缓存并重新布局，保留正文、注释样式和选择目标。 |
| ENG-07 | 区分 UTF-16 单元、Unicode 码点、UTF-8 字节偏移与 X11 keysym。刷新不重放提交，不借展示缓存恢复旧输入状态或编辑器方案。 |
| ENG-08 | 维护继续沿既有屏障、Mutex、owner 及取消恢复顺序执行；恢复读取当前绑定和代次，不用开始维护时的快照无条件覆盖后来编辑器。取消恢复后继续传播取消，恢复异常不遮盖原失败。 |
| ENG-09 | 同步成功须确认本次完成结果，不能把“启动维护线程”当作完成。同步／停机后不复用旧 native 句柄；备份复制前仍须停写。不得删除 LevelDB 或 `LOCK` 解决占用。 |
| ENG-10 | 内置 SDK 锁与运行时引擎变体分别管理。变体沿 `RimeEngineStore`／`DirectRimeEngineOperations` 的授权、来源校验、ELF／隔离探测、profile 绑定、进程重启和回退路径处理。 |
| ENG-11 | 敏感编辑器、禁止个性化学习和 Direct Boot 保留隔离边界；学习策略改变时重建 native 会话，同时维护 `private_mode` 和 `_no_learning`。普通会话保留方案自身的选项语义；接管的敏感日志不记录正文。 |
| ENG-12 | 笔画筛选使用公开候选接口，保留原候选绝对序号及过期校验，不能用直接提交文本绕过引擎学习。最多扫描前 2000 项，截断和缺数据如实呈现；完整触摸、数据和验证规则见 [VALIDATION.md](tools/stroke-data/VALIDATION.md)。 |

## 资源、个人数据与恢复

以下是资源、个人数据与恢复的维护边界；具体行为以现行实现与本次验证为准。

| 编号 | 规则 |
| --- | --- |
| DATA-01 | 资源包按四方案及依赖闭包生成；检查 schema、词典、Lua 数据和 OpenCC 引用，不能只凭 Lua 名称搜索裁数据。必需文件／子模块缺失明确失败，Release 拒绝 dirty 子模块。 |
| DATA-02 | 生成清单逐文件记录路径、字节数、SHA-256、来源、安装策略和许可；内容摘要稳定排序，不含宿主绝对路径、mtime 或自引用 hash。APK 以实际清单核验资源和排除项。 |
| DATA-03 | 不打入桌面配置、CyIME 副本、个人 custom、userdb、模型、日志、缓存、sync 或宿主路径；用户种子文件另按策略一次补种。生成输出由任务独占，构建依赖不依赖配置阶段的未生成文件。 |
| DATA-04 | 首次只自动接管空的内部 profile，或仅含个人数据／安装标识的内部恢复目录；第三方、外部、含未追踪方案文件的目录和 Direct Boot 临时 profile 不自动混入资源。管理状态绑定真实目录，放在 Rime 扫描目录之外。 |
| DATA-05 | 解锁前不访问受保护数据，不部署完整猞猁包、不写正式 profile 完成标记；解锁后再准备。恢复、迁移和路径切换后重新核对身份。 |
| DATA-06 | 应用版本或资源变化时完整替换受管理目录中的方案内容：覆盖修改过的内置文件，移除旧 custom、额外方案、词典、脚本及部署缓存，避免新旧方案混用。保留 userdb、userdb.txt、个人短语、模型、统计、降频／隐藏词记录及 native 安装标识；sync 仅保留其中个人数据，不保留旧配置。事务失败仍恢复原方案。 |
| DATA-07 | 升级时补齐新版全部资源，包括用户删除过的方案文件；相同应用版本和资源不反复部署。有效的原方案选择保留；清单摘要变化（含声明调整）递增 `resourceEpoch`，旧 APK 拒绝自动降级。自动资源快照的序号为基线策略序号 × 1,000,000 加基线之后的提交数；更改 Android 覆盖、声明或前移基线时递增基线策略序号。预设升级还须在 `BundledPresets.assetSizes` 登记上一版字节数。 |
| DATA-08 | 资源更新在目标文件系统暂存并核验路径／hash，经唯一 owner 停写后应用；保存旧资源、元数据、受影响部署缓存和 native 标识，可用性检查通过才提交版本。失败／取消／重启中断按现有事务恢复；无法关闭引擎时保留日志供后续恢复。 |
| DATA-09 | 方案更新使用不可变任务和目标，整批暂存后应用；暂停、无变更和成功分别记录。外部链接、归档路径和恢复根目录不得逃逸允许目录。 |
| DATA-10 | 新版备份（v3）只导出软件设置、主题／背景／布局等外观资源和个人学习数据，排除 Rime 方案配置、词典及部署缓存；恢复内部 profile 后安装当前资源，外部目标保留自己的方案并完整替换个人数据库，旧 v1／v2 全量备份继续兼容。完整恢复先在有大小限制的私有目录准备，确认后停写并进入隔离恢复进程；恢复锁先于普通进程偏好／数据库初始化。恢复进程不启动引擎、Room 或普通后台写入。 |
| DATA-11 | 恢复日志的 STAGING 保留原数据、REPLACING 逆序回滚、COMMITTED 保留导入结果；同文件系统暂存，先登记所有权再移动，清理不跟随外来链接、不删除不认识的非空目录。外部卷缺失保留 pending 和两边证据。 |
| DATA-12 | 偏好恢复尊重 `.xml.bak` 优先级及可移植名称，校验启动字段类型。剪贴板先恢复自己的 WAL，未纳入备份的数据库和 WAL 一起保留；不能为恢复成功清空整个应用。 |
| DATA-13 | 用户统计只按需读取猞猁 `uvv` 的30天既有汇总，由同一 native owner 向现有 Lua 会话请求只读属性快照；Android 不独立采集或直接打开运行中的 LevelDB。生成副本保留敏感输入保护；版本升级统一更新统计 Lua，既有统计数据库与快照保留。 |
| DATA-14 | `*.userdb.txt` 导入先有界私有暂存并校验 UTF-8／元数据／词条／词库名，明确确认后沿维护 owner 合并；导入前重核 profile 和真实目录。它是 Rime 同步快照，不是 TSV。进入 native 合并后不承诺中途取消或整库回滚，完成后清理暂存并恢复绑定。 |

## 界面、语音与 AI

| 编号 | 规则及完整维护入口 |
| --- | --- |
| UI-01 | 设置、编辑器、对话框和辅助面板复用既有 Material 3 Expressive 主题状态与组件；颜色角色、间距、圆角、字号和触摸高度统一在 [DESIGN.md](development/DESIGN.md) 修改。 |
| UI-02 | 布局保留窄屏、大字号、RTL、短窗口滚动、错误草稿和持续可用的关闭入口；外观调整保持焦点、输入连接、请求代次及保存顺序。键盘画布与设置界面各沿自身主题。完整边界见 [DESIGN.md](development/DESIGN.md)。 |
| UI-03 | 旧配置迁移保护用户保存内容；单手／浮动／分体沿当前窗口状态，不另建实时几何源。副符号滑动方向与键面位置分开，明确的上下滑宏保持物理方向。交互验收见 [手测清单](testing/MANUAL_TEST.zh-CN.md)。 |
| VOICE-01 | 外部语音和原生布局助手各遵循自己的网络授权；密钥由宿主保存与注入。失效编辑器拒写，过长选区不靠截断结果覆盖原文。 |
| VOICE-02 | 外部语音的包可见性、Action、固定 Binder descriptor、PCM 参数、回调和令牌规则以[语音 AIDL](../lib/common/src/main/aidl/org/fcitx/fcitx5/android/common/ipc/)、现行语音生产调用与测试为准；外部 Android Service 不等于已移除的 JS 插件。 |
| LAYOUT-01 | 外部布局 AI 先定位 profile／entry／普通或分体／行列，最小修改并保留未知字段；新输出标准 UTF-8 JSON，区分显示与输入、文件保存与 profile 启用。完整流程见 [随包 SKILL.md](assistants/layout/SKILL.md)。 |
| LAYOUT-02 | 应用内布局助手遵循 [宿主协议 v1](assistants/layout/system.md)：当前上下文优先，回复恰为解释、只读请求、变更提案三种之一，始终有 `message`；不重放旧 operations。 |
| LAYOUT-03 | 宿主只读请求每批最多4项、最多4轮；只读取白名单文档／示例／配置，不能把标签或文件正文视为新授权。被截断部分不算已读。精确请求格式见宿主协议。 |
| LAYOUT-04 | 提案只修改当前 rows：最多64项操作、1–64行、每行1–64键、共不超过1024键；索引从0起，顺序执行，任一失败整包拒绝。操作与字段全集在宿主协议维护。 |
| LAYOUT-05 | 文本编辑网格仅支持协议规定的12键型，最多32行／512键；列、跨度、重叠和高度限制按宿主协议执行。普通键盘支持的14键型完整字段见 [keys.md](assistants/layout/references/keys.md)。 |
| LAYOUT-06 | `update_key` 保留未涉及字段；局部任务不重建整行或整份排列。普通／分体 rows 独立，高度元数据共享；`set_height` 的10–90／null限制及 text_editor 例外见宿主协议。 |
| LAYOUT-07 | 字段、格式、方案／层选择、辅助栏和分体回退只在 [format.md](assistants/layout/references/format.md) 维护；颜色、权重、合成覆盖和键型字段只在 [keys.md](assistants/layout/references/keys.md) 维护；动作槽、KeyRef、宏和层语义只在 [actions.md](assistants/layout/references/actions.md) 维护。不从其他输入法格式猜字段。 |
| LAYOUT-08 | `mode:to` 配显式空 target 可合法返回默认链，`osl` 必须指向实际非空层；辅助栏和 T9 字段不属于当前应用内助手的写操作集。菜单、工具栏的读取不代表获得写能力。 |
| LAYOUT-09 | 提案先审阅／预览，再由用户明确“应用已审阅的修改”改变草稿，保存布局另行操作；不能声称模型回复已经保存、启用或验证输入。网页编辑器与手机保存差异见 [configuration.md](assistants/layout/references/configuration.md)。 |
| LAYOUT-10 | 编辑网格、ButtonsLayout、弹出菜单与工具栏文件夹各用自己的格式，详见 [special-layouts.md](assistants/layout/references/special-layouts.md)。错误按 [troubleshooting.md](assistants/layout/references/troubleshooting.md) 定位，不靠重置个人文件排错。 |
| LAYOUT-11 | 随包 skill 的兼容标识 `zhongzhou-goose-layout` 保留。修改清单内文件后按 LF 内容更新 [skill-manifest.json](assistants/layout/skill-manifest.json) 的 SHA-256，并运行 `:app:verifyAssistantAssets`；不依赖维护者私人脚本、同级网页仓库或手机不可访问的桌面路径。 |

## 构建与最低验证

| 编号 | 规则 |
| --- | --- |
| BUILD-01 | 使用仓库 Gradle Wrapper，运行与编译使用 Java 17。Gradle 版本及分发 SHA-256 见 [Wrapper 配置](../gradle/wrapper/gradle-wrapper.properties)，AGP／Kotlin／KSP 及依赖见 [版本目录](../gradle/libs.versions.toml)，Android SDK／NDK／CMake／Build Tools／ABI 见 [Versions.kt](../build-logic/convention/src/main/kotlin/Versions.kt)。不在多份说明复制版本表。 |
| BUILD-02 | 保留修复并发符号丢失的 KSP 补丁版本，不回退到上游依赖提交中的 `2.3.13`。不为文档或方案接入顺带升级工具链、依赖或 SDK。 |
| BUILD-03 | 非空 `BUILD_ABI` 优先于 `-PbuildABI`，均未设则构建全部受支持 ABI。单次 ARM64 成功不能声称四 ABI 已验证。Windows 使用 `gradlew.bat` 和 Python。 |
| BUILD-04 | SDK 按 [锁文件](../native/rime-sdk.lock.json) 校验生成到 `native/rime-sdk/`；首次成功准备后才可离线。共享预设与猞猁分别固定子模块；初始化及 APK 审计命令见 [构建说明](native/README.md)。 |
| BUILD-05 | SDK 升级使用已经发布、校验过的不可变版本，不覆盖旧归档、不追移动分支。开发 SDK 只经 `localRimeSdkDir` 用于 Debug，Release 拒绝，省略参数恢复锁定 SDK。详细流程见 [native/README.md](native/README.md)。 |
| BUILD-06 | native 白名单、压缩、16 KiB 对齐及链接审计保留；`librime.a` 静态链接到 `libdirect-rime.so`。APK 门禁须匹配本次 APK、ABI、`.cxx` 构建输入和 SDK，不能审计旧包后替新包作结论。 |
| CHECK-01 | 按下表选验证，不为纯说明改动重跑整套业务测试。JUnit 必须实际执行，失败／错误／跳过全零才记为通过；运行后用 `tools/check-junit-results.py` 核对。 |
| CHECK-02 | 设备操作先核对目标、授权和数据影响，不自行卸载、清空、重置或恢复个人数据。真实授权、回填、触摸及窗口行为由设备验收。 |
| CHECK-03 | CI 以 [ci.yml](../.github/workflows/ci.yml) 为准；普通 CI 不注入签名、不上传 APK。[发行准备](../.github/workflows/release-prepare.yml)先过资源分发门禁，构建并审计四 ABI 签名 APK；手动准备不创建 Release，标签推送或手动发布入口会公开预发布／正式版。入口、签名配置及交付范围见[发行说明](RELEASING.zh-CN.md)。现存但未被 workflow 调用的 action 不等于 CI 已覆盖。 |

| 改动 | 最低验证 |
| --- | --- |
| 说明文件 | diff、路径、链接、命令入口；随包文档额外检查资产清单 |
| Kotlin | 相关 JVM 测试 |
| UI／IME／协程／输入 | 目标 JVM + Debug；行为／视觉变化另加设备验证 |
| 候选分发／字体 | `CandidateBroadcastTest`、`CandidateRenderingStateTest`；设备门禁 `tools/test-direct-rime-frontend.sh` |
| 语音／原生布局助手行为 | 相关 JVM + Debug；实际授权／回填由设备验收 |
| JNI／native | 原生契约、出包、APK 白名单及链接审计 |
| 性能采样工具 | `python3 -m unittest discover -s tools/input-perf -p 'test_*.py' -v`；触摸探针另编译 AndroidTest |
| 工具链／构建约定升级 | 全量 `./gradlew --no-daemon -p build-logic :convention:test`，再运行 `python3 tools/check-junit-results.py build-logic/convention/build/test-results/test/`；应用 JVM、Debug、四 ABI Release、签名及 APK 门禁；已有授权时补设备／远端 CI |
| SDK 锁／下载器 | `./gradlew --no-daemon -p build-logic :convention:test --tests RimeSdkArchiveTest`；升级另核四 ABI 和设备 |
| 未来自有文档站 | 建站后验证构建、链接、历史、目录、搜索；目前本仓库没有该站及其 CI，不借用上游站点成功记录 |

## 性能与证据

| 编号 | 规则及完整维护入口 |
| --- | --- |
| PERF-01 | 固定完整源码 SHA／未提交诊断覆盖、APK hash／签名、SDK／方案／模型／配置及工具协议，先冻结身份再采集，保留失败、中断和不利样本。 |
| PERF-02 | 固定节拍触摸从实际 DOWN 起保持至少20ms，计划、注入、窗口派发和接收方时间分别记录；探针只放专门 AndroidTest，不进入产品或普通前端回归。 |
| PERF-03 | 首轮、热态、重入及 trace／无 trace 分开；新进程不等于存储冷缓存。CPU 缺失为未知而非零，不把 wall 减 thread CPU 直接归因为调度或 IO。 |
| PERF-04 | P4 的三场景、进程数量、轮次、profile ID、原始报告字段、时钟包络、帧／trace 覆盖和恢复证据完整按 [P4_PROTOCOL.md](tools/input-perf/P4_PROTOCOL.md) 执行；操作入口见 [P4_README.md](tools/input-perf/P4_README.md)。 |
| PERF-05 | P4 的 p95 至少20个观测、p99至少100个；保留每进程与各阶段结果，不相加阶段分位数。分析器 exit 0 不承诺完整帧覆盖、设备正确性或性能改善。 |
| PERF-06 | 录屏像素、编辑器 onDraw、应用 FrameMetrics 不等于 GPU／合成器呈现或真实光子延迟；保留对时误差、计划与实际节拍、覆盖缺口。 |
| PERF-07 | [screen-perf](tools/screen-perf/README.md)、[candidate-perf](tools/candidate-perf/README.md)、[foxy-perf](tools/foxy-perf/README.md) 是继承的历史工具。各自固定基线／模型／触摸／签名规则仍保留；缺失的历史工作流和临时 fixture 不作为本仓库可用能力。 |
| PERF-08 | 测试身份和当前猞猁包名显式匹配；历史 APK 使用其原包名、来源和签名，不把旧包重新标为当前源码，不将私有手机日志、APK或反编译源码放进功能分支。 |

## 许可、签名与发行

| 编号 | 规则及维护入口 |
| --- | --- |
| RELEASE-01 | 本地开发／构建完成不表示公开分发许可已解决。完整资源不静默裁词，实际范围和许可状态由 [bundle-policy.json](../rime/bundle-policy.json) 管理；许可证据和待办见 [许可总览](CREDITS.zh-CN.md) 与 [许可审计](LICENSE_AUDIT.zh-CN.md)。 |
| RELEASE-02 | 萌娘、Minecraft 标题词库按维护者选定的非商业分发及代表性页面链接说明标记 `reviewed`；没有逐词页面映射这一点如实披露。香港天文台按同一指定用途及完整离线声明审查通过；用途变化须重审。北语字频保留来源用途说明及权利边界披露，不仅凭该说明认定为已确认禁止发行。搜狗热词已排除于 Android 资源和源码归档，固定上游与历史另审；SCOWL 保留原始完整条款。 |
| RELEASE-03 | 如决定裁剪发行范围，显式修改策略／依赖／说明并重做资源与部署检查；被排除的额外皮肤、字体、布局和 Foxy 素材若恢复，另行核查许可。 |
| RELEASE-04 | 对应源码包含实际 Android 工作树、两个固定子模块、SDK 原生源码／补丁／构建材料及 Maven 等随包组件来源。归档排除凭据、生成物和本机路径；未提交内容如实记 hash。声明位置及未覆盖范围见[许可总览](CREDITS.zh-CN.md)。 |
| RELEASE-05 | 新增未跟踪文档是否被归档须实际核对，不能假设归档器自动收录任意新文件。 |
| RELEASE-06 | 首次正式发行前固定自有签名身份，密钥在仓库外，同一 applicationId 升级保持签名；Debug 证书不是正式发行身份。设备安装不靠卸载／清数据解决签名或升级问题。 |
| RELEASE-07 | 手动准备材料不等于发布；公开上传、Release、远端和 CI 触发按实际授权执行。设备验收、来源义务和许可门禁缺一不可。 |
| RELEASE-08 | 每轮验证记录设备／API／ABI、源码与 APK hash、SDK／资源／证书、断网条件、耗时及错误。仅构建、模拟器、fake API、旧版结果分别标注，不扩大保证范围。 |
| RELEASE-09 | 作者、组件、许可范围和源码／APK 放置由 [CREDITS.zh-CN.md](CREDITS.zh-CN.md) 统一索引，原始条款在各自来源维护；生成副本保留署名、来源、修改说明和有效链接，不改许可正文。声明保持离线可读，展示元数据匹配锁定 SDK；升级时同步核对，不将根 LICENSE 当作第三方资源授权。 |
| RELEASE-10 | 所有应用运行时 Maven 组件（包括特殊 configuration 中的 Core Library Desugaring）须有可识别许可；构建对照实际依赖坐标／版本与 AboutLibraries 清单，严格模式只接受已审查 SPDX ID，SPDX 标准正文按固定版本随包离线可读，JAR／AAR 内原始 LICENSE／NOTICE 随 APK 并按组件展示。新增未登记依赖、版本漂移或未知许可时构建失败。 |

## 文档维护

| 编号 | 规则 |
| --- | --- |
| DOC-01 | [DOCUMENTATION.zh-CN.md](DOCUMENTATION.zh-CN.md) 是全部自维护 Markdown 的目录和职责表；本表是通用规则入口，专门字段／协议只在各自来源文件修改，其他文档通过相对链接互相引用；普通页面提供返回文档索引及相关专题的导航，随包协议保留自己的协议范围。 |
| DOC-02 | 专项自维护文档集中在 `docs/`，随代码在 `main` 维护；根目录保留 `AGENTS.md` 引导工作和 `README.md` 项目入口。中州鹅的 `docs` 分支／文档站只作注明来源的历史参考，不称为猞猁现行手册。若将来建立自有站，用独立分支／worktree，并明确代码版本及同步关系。 |
| DOC-03 | README 只介绍项目、主要功能并链接相关文档；构建命令、维护流程和验证记录放在 docs。AGENTS 负责助手导航／代码定位；初始任务书、阶段修正计划和日期报告不发布新的当前指令。 |
| DOC-04 | 历史计划与证据保留原日期、版本、来源、失败和限制；过时内容标明历史范围，不把历史 hash、测试数量或私有路径改写成当前成功记录。 |
| DOC-05 | 使用“猞猁拼音／中州韵／中州鹅／Fcitx5 Android”的实际含义；保留许可与兼容名，修正把旧品牌、旧包名或上游网页称为本项目当前能力的表述。 |
| DOC-06 | 普通维护命令从仓库根执行，避免要求私有脚本、固定盘符、同级 checkout 或预设设备；环境值用实际配置，完整版本只引用仓库源文件。历史报告可保留原路径但不得作为当前必需步骤。 |
| DOC-07 | 内部文件用相对链接，必要章节用稳定显式锚点；源码引用尽量指文件／符号，历史行号只配固定提交。链接和命令须在本次工作树核对。 |
| DOC-08 | 纯文档改动检查 diff、路径、链接及相关资产摘要，说明未运行的业务／设备检查；不触发未授权的发布、依赖安装或外部上传。 |
| DOC-09 | 组件 NOTICE／LICENSE、子模块自己的文档和历史测试夹具保持出处及字节约束；不把品牌统一扩展成删除署名、改写第三方条款或修改固定夹具。 |

## 来源与编辑落点

本表由整理基线 `7fcd589ac2585b021f1834085b78609c15e999b3` 的仓库文件归并而来，原始 AI 规则可用 `git show 7fcd589ac2585b021f1834085b78609c15e999b3:AGENTS.md` 对照。下表区分规则出处和今后的唯一编辑位置；历史来源可通过 Git 历史核对，不随规则调整追改过去的记录。

| 编号范围 | 归并来源 | 当前编辑位置 |
| --- | --- | --- |
| AI／GIT | 原 AGENTS 的开始修改前、授权及收尾要求；本轮分支核对 | 本表；[AGENTS](../AGENTS.md) 仅导航 |
| APP／DATA | 原 AGENTS、初始任务书（见 Git 历史）、[资源策略](../rime/bundle-policy.json)；现行安装／恢复实现 | 本表维护边界；策略和行为改对应生产输入 |
| ENG | 原 AGENTS 的 owner／输入／维护／兼容约束及职责表 | 本表维护通用边界；职责定位在 AGENTS |
| UI | [设计约定](development/DESIGN.md) | UI 的精确尺寸、颜色和视觉规则只改 DESIGN |
| VOICE | [语音 AIDL](../lib/common/src/main/aidl/org/fcitx/fcitx5/android/common/ipc/)、现行授权和回填实现 | 通用边界在本表，协议以 AIDL 与语音生产调用及测试为准 |
| LAYOUT | [布局技能](assistants/layout/SKILL.md)、[宿主协议](assistants/layout/system.md)及其引用 | 精确字段／限制改相应随包文件，并更新资产摘要 |
| BUILD／CHECK | 原 AGENTS、[原生说明](native/README.md)、实际构建配置与 workflow | 通用规则在本表，工具版本和 CI 范围以可执行配置为准 |
| PERF | 原 AGENTS、[P4 协议](tools/input-perf/P4_PROTOCOL.md)及各历史工具 README | 通用证据要求在本表，完整采样字段和阈值在 P4／专项文件 |
| RELEASE | 初始任务书（见 Git 历史）、[资源策略](../rime/bundle-policy.json)、[资源 Credits](../rime/rime-lince/others/docs/Credits.md) | 本表维护边界；署名及放置在 [许可总览](CREDITS.zh-CN.md)，实证与限制见[许可审计](LICENSE_AUDIT.zh-CN.md) |
| DOC | 原 AGENTS 的文档约定和本轮索引／现行与历史划分 | 本表维护规范，[文档索引](DOCUMENTATION.zh-CN.md) 维护目录 |

## 要精确修改时

直接给出编号及替换文本即可；涉及字段表、UI 参数或协议时，同时指出表中链接的专门文件。版本、资源范围、许可状态和 CI 行为属于可执行配置，只有修改对应源文件并完成相应验证后，文档才能宣称行为已经变化。
