# 猞猁拼音 Android 规则总表

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [工作入口](../AGENTS.md) · [致谢与许可](CREDITS.zh-CN.md)

更新：2026-12-27。本表定义通用规则；编号删除后不重排，便于追溯。字段、尺寸、协议与版本以各自来源文件和实际构建／测试为准，历史报告不代表当前通过。

## AI 工作与授权

| 编号 | 规则 |
| --- | --- |
| AI-01 | 修改前读 [AGENTS.md](../AGENTS.md)、本表及对应专项文档；遵循当前用户授权。 |
| AI-02 | 先查 `git status --short --branch`、`branch -vv`、`submodule status`、`worktree list`、`remote -v`，保留已有修改与未知文件。 |
| AI-03 | 找符号同时查生产调用与测试；从真实 API／服务入口定位职责类再改。 |
| AI-04 | 常规本地编辑与验证按授权执行；提交、推送、PR、发布、依赖变更、上传须明确授权，互不连带。 |
| AI-05 | 仅暂存明确文件；密钥、凭据、个人数据和私人日志不入源码、命令参数或归档。 |
| AI-06 | 不删断言、不跳过失败、不软化门禁或手改锁／生成物绕过校验；失败与阻塞如实报告。 |
| AI-07 | 构建、测试、设备、性能结论分开陈述，附本次实际证据与未测范围。 |
| AI-08 | 收尾复查 diff、路径、链接和 Git 状态；行为／协议变化同步现行文档；临时测试记录放 `docs/testing/`，计划／草稿放 `docs/testing/plans/`，均不提交。 |

## 分支与远端

| 编号 | 规则 |
| --- | --- |
| GIT-01 | 主线为 `main`；分支、远端和 worktree 以现场为准。 |
| GIT-02 | `origin` 仅指向用户自有仓库，不向中州鹅或其他上游推送。子模块 URL 与主仓远端分开管理。 |
| GIT-03 | 删分支前核对独有提交、合并状态、worktree 和未提交文件；必要历史先归档验证。 |
| GIT-04 | 清理远端跟踪引用不等于删服务器分支；记录清理对象、提交与恢复入口。 |
| GIT-05 | 提交使用 Conventional Commits：`type(scope): description`（type 小写英文，中文可作描述／正文，破坏性变更用 `!` 或 `BREAKING CHANGE:`）。强推须明确授权且用 `--force-with-lease`。 |
| GIT-06 | 拉取更新用 `git fetch --no-recurse-submodules --prune origin`；不为文档整理追踪子模块远端。 |
| GIT-07 | 按 `.gitignore` 应忽略的文件不得提交，禁用 `git add -f`；提交前核对 `git ls-files -ci --exclude-standard`。 |

## 项目身份与功能范围

| 编号 | 规则 |
| --- | --- |
| APP-01 | 产品名“猞猁拼音”，`applicationId` 为 `io.github.lipiston.rimelince`（Debug 为 `.debug`／“猞猁拼音测试版”）。命名迁移前核对调用、JNI／反射、外部服务与备份连续性。 |
| APP-02 | 不设产品 flavor，架构为 `Kotlin → 单一 owner → JNI → librime`。 |
| APP-03 | `rime/rime-lince` Gitlink 是可审查更新的资源基线，更新时递增 [bundle-policy.json](../rime/bundle-policy.json) 的 `resourceEpoch`。完整方案 ID 与范围以策略文件为准（含全拼、自然码／小鹤／首道双拼及 14／9 键变体，`melt_eng`／`radical_pinyin` 作依赖）。 |
| APP-04 | 不依赖 CyIME `t9_processor`；九键用标准 librime 拼写代数与音节 tabs，14 键用生成 schema 与内置布局。五笔与双拼九键暂不包含。 |
| APP-05 | Android 覆盖只写 `app/build/generated/lince-assets/`，不改子模块。本地 Debug 用固定 Gitlink 基线，不因上游前移或断网阻断；CI／发行选一次上游 `main` 快照（须为 Gitlink 后继）并冻结，不提交或推送。Release 拒绝 dirty 子模块。 |
| APP-06 | 保留通用导入、备份恢复、主题／布局编辑、重新部署和外部语音服务；普通中文输入不依赖网络。 |
| APP-08 | 源码与发行仓库为 [LIPiston/rime-lince-android](https://github.com/LIPiston/rime-lince-android)；开放通用 Rime 方案更新，不编造下载、隐私或反馈网址。 |
| APP-09 | 保留上游组件来源、版权头与许可；历史出处中的旧名／提交／标签不可批量替换。图标来源见 [branding/NOTICE.md](branding/NOTICE.md)。 |

## 引擎、输入与候选

| 编号 | 规则 |
| --- | --- |
| ENG-01 | `DirectRimeBackend` 是唯一 native owner（实时 Binding／Snapshot／started、输入 epoch、keyGate、事件交付）；`DirectRimePublicationState` 持有展示缓存与发布版本。 |
| ENG-02 | 沿用既有 owner、dispatcher、scope；职责类只动态读取实时状态，不建独立绑定／快照／门控／线程副本。 |
| ENG-03 | 输入入队前取 ticket，串行执行；提交、删除、按键和生命周期事件保序保全；只合并相邻展示，不跨副作用边界；owner 不等待 UI 消费。 |
| ENG-04 | 保留 generation、native revision、candidateVersion、tabsRevision 各自语义与校验时点；维护、取消、停机和迟到回调不得复活旧会话。 |
| ENG-05 | 分页候选经 `InputBroadcaster` 按 `PagedCandidateReceiver` 能力为每个接收方分发一种表示；兼容列表接收方，不用超时猜模式；组合变化取消分页。 |
| ENG-06 | 普通候选绑定不拆字形簇，仅上滑选字时解析；字体引用变化清理测量／绘制缓存并重排。 |
| ENG-07 | 区分 UTF-16、Unicode 码点、UTF-8 字节偏移与 X11 keysym；刷新不重放提交，不借缓存恢复旧会话。 |
| ENG-08 | 维护沿既有屏障、Mutex、owner 及取消恢复顺序；恢复读取当前绑定与代次，取消继续传播，恢复异常不遮盖原失败。 |
| ENG-09 | 同步须确认本次完成结果；同步／停机后不复用旧句柄；备份复制前停写；禁删 LevelDB 或 `LOCK`。 |
| ENG-10 | 内置 SDK 锁与运行时引擎变体分开管理；变体走 `RimeEngineStore`／`DirectRimeEngineOperations` 的授权、校验、ELF／隔离探测、绑定、重启与回退。 |
| ENG-11 | 敏感编辑器、禁学和 Direct Boot 保留隔离边界，策略变化重建会话并维护 `private_mode` 与 `_no_learning`。个人上下文候选定序读取宿主上下文前检查隐私许可（异常默认拒绝），仅作用于非隐私第一页无纠错候选并保留真实 `nativeIndex`；敏感日志不记正文。 |
| ENG-12 | 笔画筛选走公开候选接口，保留原绝对序号与过期校验（最多扫前 2000 项）；细则见 [VALIDATION.md](tools/stroke-data/VALIDATION.md)。 |

## 资源、个人数据与恢复

| 编号 | 规则 |
| --- | --- |
| DATA-01 | 资源包按策略方案及依赖闭包生成；紧凑 schema 由 `tools/lince/compact_schemas.py` 生成，不写回子模块；缺必需文件明确失败，Release 拒绝 dirty 子模块。 |
| DATA-02 | 生成清单逐文件记路径、大小、SHA-256、来源、安装策略与许可；摘要不含绝对路径、mtime 或自引用 hash。 |
| DATA-03 | 不打入桌面配置、个人 custom、userdb、模型、日志、缓存、sync 或宿主路径；生成输出由任务独占。 |
| DATA-04 | 首次仅自动接管空内部 profile 或仅含个人数据／安装标识的恢复目录；不自动混入第三方／外部／Direct Boot 目录；管理状态置于 Rime 扫描目录外。 |
| DATA-05 | 解锁前不访问受保护数据、不部署完整包、不写完成标记；恢复、迁移与路径切换后重核身份。 |
| DATA-06 | 版本或资源变化时完整替换受管方案树与过时部署缓存；仅暂留仍有当前词典源的 table／reverse 二进制供 Rime 校验；按方案保留 Qwen 长句模型开关与可识别模糊音差异并重建 custom；保留 userdb、短语、模型、统计、安装标识及 sync 中的个人数据；失败回滚。 |
| DATA-07 | 实际资源序号 = 基线 `resourceEpoch × 1,000,000 + 基线后提交数`（固定基线构建提交数为 0）；清单策略摘要与之一致；改覆盖、声明或前移基线须递增基线序号；旧 APK 拒自动降级；预设升级同步 `BundledPresets.assetSizes`。 |
| DATA-08 | 资源更新同文件系统暂存并校验 hash，经 owner 停写后应用，可用性检查通过才提交版本；中断／失败按事务日志恢复。 |
| DATA-09 | 方案更新用不可变任务和目标，整批暂存后应用；外部链接、归档与恢复根目录不得逃逸允许目录。 |
| DATA-10 | 备份（v3）只导应用设置、外观和个人学习数据，排除 Rime 方案与部署缓存。导入各版本备份时统一过滤，Rime 仅接受有效 `*.userdb.txt` 快照，正常启用时由 owner 按原词库名合并；完整恢复进入隔离恢复进程，恢复锁先于普通偏好／数据库初始化。详见[恢复说明](native/README.md#安装与首次初始化)。 |
| DATA-11 | 恢复日志 `STAGING` 留原数据、`REPLACING` 逆序回滚、`COMMITTED` 留导入结果；同文件系统暂存，不跟随外来链接。 |
| DATA-12 | 偏好恢复尊重 `.xml.bak` 并校验启动字段类型；剪贴板先恢复自身 WAL，不靠清整个应用解决恢复。 |
| DATA-13 | 用户统计仅经 owner 向 Lua 请求只读 30 天汇总，Android 不直开运行中 LevelDB。“帮帮猞猁”纠错样本默认关闭、排除隐私会话、独立有界存储、仅手动导出；范围见[输入纠错](native/README.md#输入纠错)。 |
| DATA-14 | `*.userdb.txt` 导入先有界暂存并校验 UTF-8／元数据／词条／词库名，确认后经 owner 合并；合并中不承诺取消或整库回滚。 |

## 界面、语音与布局

| 编号 | 规则及入口 |
| --- | --- |
| UI-01 | 设置、编辑器、对话框、辅助面板复用 Material 3 Expressive 主题与组件；参数统一在 [DESIGN.md](development/DESIGN.md) 维护。 |
| UI-02 | 兼容窄屏、大字号、RTL、短窗口滚动、错误草稿与持续关闭入口；视觉调整保持焦点、输入连接、代次和保存顺序。 |
| UI-03 | 迁移保护已保存配置；单手／浮动／分体沿当前窗口状态，不建独立几何源。手测记录放 `docs/testing/`。 |
| VOICE-01 | 外部语音遵循所选服务授权；失效编辑器拒写，过长选区不靠截断覆盖原文。 |
| VOICE-02 | 包可见性、Action、Binder descriptor、PCM 与回调以[语音 AIDL](../lib/common/src/main/aidl/org/fcitx/fcitx5/android/common/ipc/)和现行调用为准。 |
| LAYOUT-01 | 修改先定位 profile／entry／普通或分体／行列，最小改动并保留未知字段；输出标准 UTF-8 JSON。见 [布局说明](layout/README.md)。 |
| LAYOUT-05 | 保留的通用编辑网格解析支持 12 键型（最多 32 行／512 键），运行时文本编辑固定原生内置面板，见 [special-layouts.md](layout/references/special-layouts.md)；普通键盘 14 键型见 [keys.md](layout/references/keys.md)。 |
| LAYOUT-06 | 局部修改不重建整行；普通／分体 rows 独立，高度元数据共享。见 [format.md](layout/references/format.md) 与 [special-layouts.md](layout/references/special-layouts.md)。 |
| LAYOUT-07 | 格式只在 [format.md](layout/references/format.md)、键型只在 [keys.md](layout/references/keys.md)、动作只在 [actions.md](layout/references/actions.md) 维护。 |
| LAYOUT-10 | 编辑网格／ButtonsLayout／弹窗／工具栏文件夹各自独立格式；排错见 [troubleshooting.md](layout/references/troubleshooting.md)。 |

## 构建与最低验证

| 编号 | 规则 |
| --- | --- |
| BUILD-01 | 使用 Gradle Wrapper 与 Java 17。版本唯一来源：[gradle-wrapper.properties](../gradle/wrapper/gradle-wrapper.properties)、[libs.versions.toml](../gradle/libs.versions.toml)、[Versions.kt](../build-logic/convention/src/main/kotlin/Versions.kt)。 |
| BUILD-02 | 工具链、依赖与 SDK 仅按任务范围变更，不顺带升级。 |
| BUILD-03 | `BUILD_ABI` 优先于 `-PbuildABI`，均未设则构建全部受支持 ABI。单 ABI 不能宣称四 ABI 已验证。 |
| BUILD-04 | SDK 按 [rime-sdk.lock.json](../native/rime-sdk.lock.json) 下载校验到 `native/rime-sdk/`；初始化与审计见 [native/README.md](native/README.md)。 |
| BUILD-05 | SDK 升级用已发布的不可变版本；开发 SDK 仅经 `localRimeSdkDir` 用于 Debug，Release 拒绝。 |
| BUILD-06 | 保留 native 白名单、压缩、16 KiB 对齐及链接审计；`librime.a` 静态链接到 `libdirect-rime.so`。 |
| BUILD-07 | 本地限 Debug／AndroidTest，**禁止本地构建 Release**（含未签名、试构建及间接聚合任务）；发行只走 [GitHub Actions](RELEASING.zh-CN.md)。 |
| CHECK-01 | 按下表选最低验证；JUnit 运行后用 `tools/check-junit-results.py` 核对（默认拒绝跳过；本地可用 `--expected-skips` 登记精确理由，CI 严格检查）。 |
| CHECK-02 | 设备操作先核对目标、授权与数据影响，不擅自卸载、清空或重置个人数据。 |
| CHECK-03 | 普通 CI 以 [ci.yml](../.github/workflows/ci.yml) 为准（无签名、不上传 APK）；发行准备与发布见 [RELEASING.zh-CN.md](RELEASING.zh-CN.md)。 |

| 改动 | 最低验证 |
| --- | --- |
| 说明文档 | diff、路径、链接；随包文档另查资产清单 |
| Kotlin | 相关 JVM 测试 |
| UI／IME／协程／输入 | 目标 JVM + Debug；行为／视觉变化加设备验证 |
| 候选分发／字体 | `CandidateBroadcastTest`、`CandidateRenderingStateTest`；设备门禁 `tools/test-direct-rime-frontend.sh` |
| 语音行为 | 相关 JVM + Debug；授权／回填需设备验收 |
| JNI／native | 原生契约、出包、APK 白名单及链接审计 |
| 性能工具 | `python3 -m unittest discover -s tools/input-perf -p 'test_*.py' -v` |
| 构建逻辑／工具链 | 受影响 convention 测试（共用变动跑全量 `:convention:test`）+ JVM／Debug；Release 变更走 CI |
| SDK 锁／下载器 | `./gradlew --no-daemon -p build-logic :convention:test --tests RimeSdkArchiveTest` |

## 性能与证据

| 编号 | 规则 |
| --- | --- |
| PERF-01 | 固定源码 SHA／覆盖、APK hash／签名、SDK／方案／模型／配置与协议，先冻结身份再采集，保留失败与不利样本。 |
| PERF-02 | 固定节拍触摸至少按住 20ms，分开记录计划／注入／派发／接收时间；探针仅放 AndroidTest。 |
| PERF-03 | 首轮、热态、重入与 trace／无 trace 分开；CPU 缺失记未知而非零。 |
| PERF-04 | P4 采样与报告按 [P4_PROTOCOL.md](tools/input-perf/P4_PROTOCOL.md) 与 [P4_README.md](tools/input-perf/P4_README.md) 执行。 |
| PERF-05 | p95 至少 20 个观测、p99 至少 100 个；不相加阶段分位数。 |
| PERF-06 | 录屏／`onDraw`／`FrameMetrics` 不等于真实 GPU 呈现或光子延迟。 |
| PERF-08 | 测试包名显式匹配；历史 APK 保留原包名与来源；私人日志／APK 不入功能分支。 |

## 许可、签名与发行

| 编号 | 规则 |
| --- | --- |
| RELEASE-01 | 本地构建完成不代表分发许可已解决；范围与状态由 [bundle-policy.json](../rime/bundle-policy.json) 管理，见 [CREDITS.zh-CN.md](CREDITS.zh-CN.md) 与 [LICENSE_AUDIT.zh-CN.md](LICENSE_AUDIT.zh-CN.md)。 |
| RELEASE-02 | 萌娘／Minecraft 按非商业分发与代表性页面链接标 `reviewed`；香港天文台按同一范围审查通过；搜狗热词已排除于资源和源码归档；SCOWL 保留原条款。 |
| RELEASE-03 | 裁剪发行范围需同步改策略／依赖／说明；恢复被排除素材须重审许可。 |
| RELEASE-04 | 对应源码含实际 Android 工作树、两子模块、SDK 源码／补丁／构建材料及 Maven 源码，排除凭据与生成物。 |
| RELEASE-05 | 新增未跟踪文档是否入归档须实核。 |
| RELEASE-06 | 正式发行使用仓库外固定签名身份，同包名升级保持签名；Debug 证书不是正式身份。 |
| RELEASE-07 | 仅准备材料用已有标签手动跑 `release-prepare.yml`；推送版本标签会触发公开发布，须按授权执行。 |
| RELEASE-08 | 每轮验证记设备／API／ABI、源码／APK hash、SDK／资源／证书、断网条件、耗时与错误。 |
| RELEASE-09 | 组件署名、许可范围与声明放置由 [CREDITS.zh-CN.md](CREDITS.zh-CN.md) 统一索引；离线可读，不将根 LICENSE 当作第三方授权。 |
| RELEASE-10 | 所有运行时 Maven 组件（含 Desugaring）须有已审查 SPDX ID 与离线原文，JAR／AAR 原 LICENSE／NOTICE 随 APK；未知许可构建失败。 |
| RELEASE-11 | **发版前文档整理**：创建并推送 tag 触发 Release（含预发布／hotfix）前，必须对照本版改动文件逐项判断现行文档是否需修改、修正或新增（如新功能／架构节点／规则／配置／许可／过时说明）；保持精简且不维护手工更新日志，核对链接与 `git diff --check` 后再打标推送。 |

## 文档维护

| 编号 | 规则 |
| --- | --- |
| DOC-01 | [DOCUMENTATION.zh-CN.md](DOCUMENTATION.zh-CN.md) 是受版本控制自维护 Markdown 总目录；专门协议只在唯一来源文件维护，通过相对链接互引。 |
| DOC-02 | 专项文档放 `docs/` 随 `main` 维护；根目录留 `AGENTS.md` 与 `README.md`。 |
| DOC-03 | README 面向人类介绍功能与快速开始；AGENTS 面向助手导航；细则放 `docs/`。 |
| DOC-04 | 过时计划与报告可删并清理引用，历史追溯用 Git；保留的历史证据不改写成当前通过。 |
| DOC-05 | 区分“猞猁拼音／中州韵／中州鹅／Fcitx5 Android”；保留真实出处。 |
| DOC-06 | 维护命令从仓库根执行，不依赖私有脚本、固定盘符或同级 checkout。 |
| DOC-07 | 内部文件用相对链接与稳定锚点；源码引用指文件／符号；链接与命令须在当前工作树核对。 |
| DOC-08 | 纯文档改动查 diff、路径、链接及随包摘要，说明未运行的业务／设备检查。 |
| DOC-09 | 随包 NOTICE／LICENSE 保持真实；品牌调整不改写第三方许可。 |
| DOC-10 | 后续实施计划、交接方案和设计草稿统一放 `docs/testing/plans/`；手测清单、记录、截图与日志放 `docs/testing/`（`.gitignore` 排除，除 `.gitkeep` 外不提交）。 |
| DOC-11 | 版本更新以 Git commit 为准，不在源码树维护手工更新日志或 `release/` 目录；临时日志按 [发行流程](RELEASING.zh-CN.md) 生成。 |
