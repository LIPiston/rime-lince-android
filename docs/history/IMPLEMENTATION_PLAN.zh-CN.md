# 猞猁拼音 Android 初始实施计划与交接（历史）

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [阶段计划](REFINEMENT_PLAN.zh-CN.md) · [实测记录](IMPLEMENTATION_STATUS.zh-CN.md)

编制日期：2026-12-18。本文是交给本仓库实施代理的任务书，尚不表示功能已经实现或通过设备测试。

**历史范围：** 本文保留初始基线、设计要求及当时的实施授权，不再作为重复执行 M0–M5 的指令。当前规则见 [RULES.zh-CN.md](../RULES.zh-CN.md)，当前功能见 [README.md](../../README.md)，实测及未完成项见 [状态记录](IMPLEMENTATION_STATUS.zh-CN.md) 和 [发行检查单](../RELEASE_CHECKLIST.zh-CN.md)。下文的“当前”、远端、图标建议和临时路径均指编制时；2026-12-19 的分支及文档整理见 [整理记录](REPOSITORY_CLEANUP.zh-CN.md)。

## 1. 目标与已经确定的边界

建立独立维护的 `rime-lince-android`：继承中州鹅的 Android 输入法前端和直连 librime 后端，把猞猁拼音作为 Git 子模块，构建 APK 时自动纳入固定版本的方案、词库、Lua 与 OpenCC。用户安装后即可离线部署、输入中文，不需要另行下载方案。

用户已授权建立本地仓库、完成计划并交给新代理实际实现。实施目录为 `/home/lipiston/Documents/codes/rime-lince-android`。原配置仓库 `/home/lipiston/Documents/codes/rime-lince` 保持不变。当前没有创建 GitHub 仓库、推送、PR、公开上传或发布 APK 的授权；本地实现和常规构建测试可以继续。

- 首版采用全拼 `lince` 和七种双拼，默认选中 `lince`。英文和部件拆字作为依赖随包提供。
- 用户已说明九键是 CyIME 用途，本项目首版不适配 `t9`，也不纳入 `lince_14jian`。筛选发生在 Android 构建副本中。
- 沿用现有锁定的 Rime SDK，不重建 Fcitx 后端，不增加独立 Rime 插件 APK，不为接入方案先改引擎。
- APK 与猞猁资源分别记录版本；更新应用不覆盖个人短语、学习记录和自定义配置。
- 产品名采用“猞猁拼音”，初始 applicationId 采用 `io.github.lipiston.rimelince`，Debug 保留 `.debug` 后缀。这是本地实施默认值，在第一次正式签名发行前固定。
- 本轮首要交付为可审查实现、构建和验证记录；涉及外部分发的具体许可缺口见第 8 节，不把本地开发完成写成发行审查已完成。

## 2. 已核对的基线与实际架构

| 部件 | 已调查并选用的基线 |
| --- | --- |
| Android 上游 | [SandyYuR/Zhongzhou-Goose](https://github.com/SandyYuR/Zhongzhou-Goose)，`8c724066c963fcf5399062450066ae16a4d46f5b` |
| 猞猁资源 | [LIPiston/rime-lince](https://github.com/LIPiston/rime-lince)，`168e44e1459f8a357e8c1b0739c4725c9b29039b` |
| Rime SDK 锁 | `native/rime-sdk.lock.json`，`SandyYuR/librime` 的 `android-sdk-20261211-1` |
| SDK 归档 SHA-256 | `c42cdc2276715a50526de926d2259c84de714800221c8da6562d045d500c4da3` |
| SDK librime 提交 | `a0d695cce223efb8ee21b8f14cf08fbbb507bcbe`；记录的 librime 原始上游提交为 `7dc0efbcd7b920affda3f922822dd46cdbdc6b03` |
| rime-prelude 子模块 | `native/rime-prelude`，`082425ea0684bca36474415d4a0e8db9b016487e` |

当前中州鹅已移除 Fcitx 引擎后端，保留 Fcitx5 Android 衍生的键盘、候选、设置及兼容包名。实际链路是 Kotlin → 单一引擎 owner → JNI → librime；源码包名保留 `org.fcitx.fcitx5.android` 不妨碍使用自己的 applicationId。`settings.gradle.kts` 默认包含 `app`、`codegen`、`lib:common`，诊断 `direct-rime` 模块按需启用，引擎源码直接并入 app。

```mermaid
flowchart TB
  subgraph Build[构建阶段]
    S["rime/rime-lince 子模块：固定提交"] --> G["资源筛选、Android 覆盖、依赖与许可校验"]
    G --> B["生成资源目录、逐文件 hash 与来源清单"]
    K["中州鹅 Android 前端"] --> A["独立猞猁 APK"]
    R["锁定 Rime SDK + rime-prelude"] --> A
    B --> A
  end
  subgraph Run[设备运行阶段]
    A --> I["首次安装或资源升级事务"]
    I --> U["当前 profile 用户目录：猞猁配置 + 用户数据"]
    U --> D["部署与方案选择"]
    D --> E["键盘 / 候选 / 设置 → Kotlin owner → JNI → librime"]
  end
```

关键复用入口：

| 位置 | 当前职责与实施方向 |
| --- | --- |
| `app/build.gradle.kts` | `prepareDirectRimeAssets` 生成 APK assets，`generateDataDescriptor` 管理共享数据；增加猞猁资源生成任务及依赖 |
| `app/src/main/java/org/fcitx/fcitx5/android/core/DirectRimeBackend.kt` | 引擎启动、唯一 native owner、维护与输入顺序；在正确时机接入内置资源准备 |
| 同目录 `DirectRimeConfig.kt` | profile 与用户目录解析、受保护存储与 Direct Boot；使用解析后的真实目标 |
| 同目录 `DirectRimeMaintenanceCoordinator.kt`、`DirectRimeMaintenanceFiles.kt` | 沿用维护协调、关闭与恢复边界，不另造可独立运行的引擎状态 |
| `core/data/DataManager.kt`、`AssetMigration.kt` | 同步 APK 共享数据；不能直接当作个人目录的强制覆盖器 |
| `data/RimeProfileUpdateInstaller.kt` | 已有准备更新、停止引擎、事务安装、重启／恢复路径 |
| `data/WanxiangUpdateTransaction.kt` | 研究并复用安全文件事务能力；猞猁的文件管理策略另行明确 |
| `data/BundledPresets.kt` | 可参考旧 hash 保护用户修改的做法，不和主题／键盘预设状态混用 |
| `data/RimeSchemeTask.kt` | 通用下载解压能力；首版内置包不需要依赖网络 |

已抽查上游 2026-12-16 arm64 APK（约 10.3 MiB）：含 `libdirect-rime.so`、`libc++_shared.so`、`libquickjs.so`，没有可直接使用的中文方案。此大小不包含猞猁资源，不能用作本项目包体估算。猞猁中文词库源文本约 61 MB，首包大小和部署时间须实际测量。

## 3. 仓库与固定输入

初始建立仓库时，保留 Android 上游完整 Git 历史，检出上述提交到 `main`；当时上游远端名为 `zhongzhou-goose`，未设置发行仓库 `origin`。该远端及跟踪分支现已本地归档并清理，详见整理记录。独立 GitHub 仓库是否显示为 fork 不改变源码和素材的许可义务，也不要求删除来源历史。

目标目录如下；标为“新增”的项目由实施代理创建：

```text
rime-lince-android/
├── app/、direct-rime/、lib/、build-logic/    # 沿用 Android 主体
├── native/
│   ├── rime-sdk.lock.json                  # 保留锁定 SDK
│   └── rime-prelude/                       # 保留现有子模块
├── rime/                                  # 新增
│   ├── rime-lince/                         # 子模块，远端为 LIPiston/rime-lince
│   ├── android/                           # 构建覆盖规则与 Android 专用说明
│   └── bundle-policy.json                 # 资源范围、升级策略、许可分类
├── tools/                                 # 新增资源生成、检查与来源归档入口
├── app/build/generated/lince-assets/       # 生成目录，不提交
├── IMPLEMENTATION_PLAN.zh-CN.md            # 本任务书
└── IMPLEMENTATION_STATUS.zh-CN.md          # 实施代理填写结果、证据和剩余阻塞
```

实施要求：

1. 新增 HTTPS 子模块 `https://github.com/LIPiston/rime-lince.git` 到 `rime/rime-lince`，固定到表中提交。不得使用本机绝对路径、`file://` 或依赖同级原仓库才能构建的配置。
2. Gitlink 是资源版本的唯一取值依据。普通构建不执行 `git pull`、`submodule update --remote`，不自动追踪资源分支最新提交。
3. 子模块缺失、Gitlink 不匹配或必需文件缺失时，构建明确失败并给出初始化命令。Release 拒绝 dirty 子模块；Debug 若允许本地修改，必须标记来源为 dirty，不能沿用干净版本 hash 冒充发行包。
4. 自动资源升级以后通过独立变更更新 Gitlink，再跑资源、部署和许可检查。Android 上游更新与猞猁更新分开审查。
5. 不改写猞猁子模块的词条和方案来适配 Android；所有过滤、清单改写与覆盖都输出到生成目录。不运行 CyIME 专用打包脚本。
6. 初始接入时要求将根 `AGENTS.md` 的中州鹅说明改为本项目身份，并保留有效的 owner、数据与验证约束；此项已落实，现行规约在规则总表。当时约定任务书放在根目录；2026-12-19 按用户新要求迁入 `docs/history/`，现行目录约定见[文档索引](../DOCUMENTATION.zh-CN.md)。

## 4. APK 资源生成

建议新增一个有显式输入／输出的资源生成任务，例如 `prepareLinceBundle`；任务名可随现有构建约定调整。先实现命令行可独立运行的生成与验证入口，再接入 Gradle，避免只能从 IDE 触发。

### 4.1 文件范围和依赖闭包

默认可选方案严格为以下八个：

```text
lince
double_pinyin
double_pinyin_abc
double_pinyin_mspy
double_pinyin_sogou
double_pinyin_flypy
double_pinyin_ziguang
double_pinyin_jiajia
```

资源包括这些 `.schema.yaml`，以及其依赖所需的 `melt_eng.schema.yaml`、`melt_eng.dict.yaml`、`radical_pinyin` 方案／词典／配置、`lince.dict.yaml`、中文词库、英文词库和混输表、符号配置、Lua 模块与数据、OpenCC 配置与映射。`default.yaml` 在生成副本中改为上述 schema_list，`lince` 排第一。不得用覆盖用户 `default.custom.yaml` 的方式实现默认方案。

- 根据 `schema/dependencies`、词典 `import_tables`、`dictionary`、`__include`／`__patch`、Lua `require`／数据文件、OpenCC 配置引用检查闭包。初版可使用显式白名单加验证器，不要求发明通用 Rime 解析器。
- `melt_eng`、`radical_pinyin` 作为依赖提供，不额外加入默认方案菜单。七种双拼逐一验证，不能只靠全拼部署成功。
- Lua 目录保留运行所需的数据文件，如 `lua/lunar.db`。模块动态加载不能仅凭 `.schema.yaml` 搜到的名称裁剪。未使用的可写功能若保留，须明确其状态文件策略。
- 主词典的 CPD、热词、萌娘、Minecraft 等引用均须出现在资源和许可清单中。默认沿用猞猁完整资源用于本地验证；发行范围有调整时在构建策略中显式记录，不能静默删除词条。
- `custom_phrase.txt` 仅首次补种。双拼使用的 `custom_phrase_double.txt` 若源仓库没有，则允许用户日后创建；不要伪造空文件覆盖个人内容。
- 排除 `t9.schema.yaml`、`lince_14jian.schema.yaml`、CyIME 转换副本、桌面 `weasel`／`squirrel` 配置、`.git`、workflow、脚本、演示、缓存、日志、用户数据库、`build/` 和同步目录。许可与来源资料通过单独目录随包提供。
- 不打入现成 `user.yaml`、`installation.yaml`、个人 `*.custom.yaml`、`*.userdb`、用户模型或宿主机器路径。Rime 生成的部署产物首版由设备本地生成。

### 4.2 资源位置与构建接入

生成到 `app/build/generated/lince-assets/bundled/rime-lince/`，其中 `data/` 保持 Rime 用户目录的相对路径，另有 `manifest.json` 和 `licenses/`。再由 `prepareDirectRimeAssets` 收集进入 APK。`bundled` 不参与 `DataManager` 的共享目录自动同步，由内置方案安装器读取。

保留共享目录的基础 prelude 和 SDK OpenCC。现有 descriptor 将 `usr/share/rime-data/opencc` 链接到 `usr/share/opencc`；猞猁 `opencc/` 安装到所管理 profile 用户目录，避免覆盖这条共享链接。必须在实际部署中验证 OpenCC 配置相对路径及 SDK 标准字典的解析。

Gradle 输入至少包含子模块文件内容、Gitlink、Android 覆盖规则、资源策略和生成脚本；输出目录由任务独占，重复运行清理已经移除的旧文件。任务依赖是“生成猞猁包 → 收集 direct assets → descriptor／merge assets → APK”。不能依赖配置阶段读取尚未生成的文件，不能让两个任务相互擦除输出。`clean` 后可重建，改变子模块内容会使资源任务失效，资源未变不重复复制整包。

`manifest.json` 至少记录：

- 格式版本、Android 适配策略版本、资源发行标识与包内容摘要。
- 猞猁仓库 URL 和完整提交、Android 来源提交、覆盖规则摘要、SDK 锁摘要；实际 Android 构建提交可放现有 build metadata，避免将自引用提交写死在生成器。
- 八个可选 schema、默认 schema、依赖 schema。
- 每个资源相对路径、SHA-256、字节数、原始来源路径、安装策略和许可记录 ID。清单自身不参与自身 hash；内容摘要使用稳定排序和约定序列化。
- 来源／许可记录及生成时是否 dirty。内容摘要不使用绝对路径、文件 mtime 或不稳定时间戳。

APK 审计须验证 manifest 与实际资源一致、依赖齐全、无排除文件、无专有授权素材残留。生成的字典包不应再用额外 ZIP 包裹一次，除非实测证明它在读取和体积上更合适。

## 5. 首次部署与安全升级

### 5.1 首次启动

接入 `DirectRimeBackend` 的真实初始化／维护流程：解析 profile → 检查资源版本与恢复日志 → 暂存和校验 → 安装 → 启动 librime → 等待部署成功 → 初次选择 `lince` → 接收输入。耗时 IO 不阻塞主线程，复用唯一 owner 和现有输入门控，不让引擎读取写到一半的词库。

只对应用管理的默认 profile 自动补种。用户导入、外部路径或已有第三方方案的 profile 不得仅因目录非空／未记录版本就自动混入猞猁；新建猞猁 profile 时可以显式使用内置包。状态按 profile 身份和实际目录绑定，路径切换、导入或恢复备份后重新核对。

首次部署可能较慢，界面提供“正在准备／部署方案”、失败原因、重试或恢复入口。安装资源成功不等于部署成功，只有部署和可用 schema 检查都通过才写入可用版本。失败或进程退出后可重试，不把部分成功状态记作完成。

Direct Boot 解锁前沿用上游隔离的临时 profile，不访问受保护目录、不往临时 profile 安装完整猞猁包，也不写正式 profile 的完成标记；首次解锁后再准备正式数据。

### 5.2 文件策略

新增内置资源安装／升级组件，具体类名由实施代理决定。尽量复用 `RimeProfileUpdateInstaller` 的 owner 调度、事务和恢复能力，避免复制一套互不协调的关闭／重启逻辑。旧清单和事务日志存放在应用管理的元数据位置，与 Rime 的 `user.yaml`、数据库分离。

| 当前情况 | 默认动作 |
| --- | --- |
| 新 profile、目标文件不存在 | 安装包内文件；用户种子文件仅执行这一次 |
| 受管理文件当前 hash 等于上次安装 hash | 可替换为新版；新版已移除则可删除该未修改文件 |
| 目标已经等于新版 hash | 核对后登记，不重复写入 |
| 当前文件与旧版、新版都不同 | 保留个人文件，记录冲突并把发行副本暂存在 Rime 扫描目录之外 |
| 旧清单中有记录但当前文件消失 | 视为可能的用户删除，保留删除状态；可通过明确的修复入口恢复 |
| 首次遇到的同名现有文件 | 不覆盖；确认是否相同，否则记录冲突 |
| `custom_phrase*.txt`、`*.custom.yaml`、userdb、模型、sync、安装标识 | 始终按用户文件保护，不参与普通资源覆盖和清理 |

Lua 中的写入文件也属于用户状态。例如 `cold_word_drop` 可写 `lua/cold_word_drop/*_words.lua`；若将其纳入资源，须单独标为仅补种／可变文件，不能作为普通 Lua 代码升级覆盖。`input_statistics` 的数据库不能被资源重装清空。

新增资源可在受管理 profile 中补齐，但不能通过“文件不存在”反复复活用户已删除的老文件。若删除或个人改动造成所选方案缺依赖，保留数据，提供可理解的修复提示；不要用“恢复默认”偷偷抹掉修改。

### 5.3 事务、部署和失败恢复

1. 在目标文件系统准备临时区，校验路径无逃逸、清单完整、文件 hash 一致，并生成确定的写入／保留／删除／冲突计划。跟随链接前确认目标仍在允许目录中。
2. 通过现有维护调度取得 owner、停止引擎写入并确认关闭；不在另一个 IO 任务中直接改正在使用的 profile。
3. 保存将被替换／删除的受管理旧文件及旧元数据，记录可恢复日志，分步落盘。用户数据库不纳入强制替换。
4. 启动并部署，验证默认或此前选中的 schema 可用。已有用户选择仍有效时保留选择，不因 APK 更新强制切回全拼。
5. 成功后提交新版本标记并清理临时文件；文件替换、部署、重启或取消失败时恢复旧资源和旧标记，走既有失败恢复路径。
6. 下次进程启动识别中断日志并完成恢复；覆盖下载、复制中断、磁盘不足、维护取消、部署失败与重启失败。禁止删除数据库或 `LOCK` 来绕过锁问题。

不必做整份 profile 的破坏性目录交换。也不能只回滚资源却留下与其不匹配的部署缓存：记录受影响生成产物，沿现有维护契约恢复／重建，保持 userdb 和自定义文件完好。应用降级遇到新版资源状态时拒绝自动倒灌，给出恢复入口；资源回滚沿同一事务执行。

## 6. 产品身份与上游专用功能

- 修改 applicationId、应用名、IME 描述、关于页面、仓库链接及错误报告链接，检查 Manifest provider authorities、FileProvider、权限、备份／导入导出和 instrumentation 目标。保留源码 namespace 以减少无关重命名。
- 制作简单的自有猞猁图标或使用有明确许可的现成图形；不照搬中州鹅／Foxy 的品牌身份。保留源文件与作者声明。
- 关于页面保留 Fcitx5 Android、中州鹅、librime、雾凇及猞猁来源、组件版本和许可；继承文件中的版权头保留。
- 万象高级设置和更新逻辑有 schema 限定，不能只换 URL。首版移除／隐藏万象专用入口，保留通用方案管理、备份、恢复和重新部署。
- 原有网络、语音等通用功能没有必要为首包全面重写；不得让普通中文输入依赖它们。
- 第 8 节已识别的 Foxy 授权素材从发行 assets 中移除，并同步处理其入口、manifest、`verifyAssistantAssets`、同步工具和相应测试。不能仅删除目录让 preBuild 必然失败，也不能留下一个打开即报“资源缺失”的功能入口。
- 本轮不同时更换 Gradle、Kotlin、AGP、SDK、NDK 或引擎 SDK。当前基线要求 Java 17、Android SDK 36、minSdk 23、NDK 28.0.13004108、CMake 3.31.6，最终以仓库 `Versions.kt` 和锁文件为准。

## 7. 构建、CI 与分发准备

先做 arm64-v8a 的 Debug 与 Release 本地验证，保留多 ABI 能力。后续需要四 ABI 时使用现有 SDK 及矩阵验证，不因首轮省略其他 ABI 就声称全部支持已测。

基础构建入口沿用 Gradle Wrapper，例如：

```sh
git submodule update --init --recursive
./prepare_personal_build.sh
./gradlew -PbuildABI=arm64-v8a :app:assembleFxDebug
./gradlew -PbuildABI=arm64-v8a :app:testFxDebugUnitTest
python3 tools/check-junit-results.py
```

实施代理应核对 `prepare_personal_build.sh` 的副作用并更新其子模块准备逻辑，确保它不会复写新身份。未设置签名密钥时，不生成声称具有正式发行签名的 APK。SDK、Gradle 等首次准备需要网络；输入法首次部署和日常输入不应需要网络。依赖缓存齐全后的离线构建另行验证。

CI 改造要求：

1. 普通 push／PR 初始化固定子模块，运行资源生成与依赖／来源校验、受影响 JVM 测试和 arm64 Debug 构建。缓存 key 包含构建依赖锁、SDK 锁和资源策略；子模块更新不能误复用旧字典包。
2. 保留 `tools/verify-direct-rime-apk.py`、`tools/audit-direct-rime-link.py` 的 native 白名单、16 KiB 对齐和链接审计；按新增资源扩展检查，不通过删掉门禁处理失败。
3. 移植 CI 时先移除旧项目 nightly、Tag、机器人通知、发布地址和性能上传目的地；实现本仓库可独立运行的构建流程。对不可信 PR 不注入签名 secrets，不用 `pull_request_target` 执行其构建脚本。
4. 为人工触发发行预留 workflow，完成构建、许可检查、签名验证、APK 审计和源码归档后才可发布。配置文件可以实现，当前不实际触发公开上传／发布；后续由用户授权远端操作。
5. 输出 APK、SHA-256、来源 manifest、许可清单和完整对应来源归档；本地结果先保留在本地。GitHub 自动生成的 source.zip 不展开子模块，不能直接当作完整来源归档。
6. 来源归档包含 app 修改源码、展开后的固定子模块、Android 覆盖层、构建／安装脚本，以及所分发 SDK 和其他组件按各自条款要求的对应源码、补丁、锁定信息与构建材料。大依赖可按合规方式单独提供，但不能只给一个未来可能失效的上游主页。
7. 签名密钥属于发行方，不进入源码归档、日志和仓库；提供用户使用自有密钥重建、签名及安装的步骤。记录同一 applicationId 升级需要相同发行签名。

## 8. 许可判断与实际待解决项

独立非 fork 仓库本身可行；决定能否分发的是所包含代码和内容的授权、修改和对应源码义务。免费并不自动等于非商业，也不自动获得再分发权。保留各组件许可边界，不用根目录的一份许可证概括所有词库、字体和素材。

### 8.1 代码及依赖

- Android 前端来源含 LGPL-2.1-or-later，保留原许可及版权，公开修改及对应构建材料，按最终组合方式履行条款。
- 猞猁／雾凇主体为 GPL-3.0-only；方案、Lua、词库等另有逐项来源。将资源与应用分开列明许可，不据此直接断言所有 Android 代码和所有素材一律变成 GPL 或 LGPL。
- 锁定 SDK 的 librime、librime-lua、octagram、predict 源码许可须按实际提交核对。调研已纠正一个具体不一致：`app/licenses/libraries/librime-octagram.json` 使用旧版本信息并标作 GPL-3.0-only；实际 SDK 锁定 `lotem/librime-octagram` 的 `57d18b9f58e5284bd891d559f6bdd16cf60341e9`，该提交的 [LICENSE](https://github.com/lotem/librime-octagram/blob/57d18b9f58e5284bd891d559f6bdd16cf60341e9/LICENSE) 为 BSD-3-Clause。更新展示元数据前再次与本次下载的 SDK 来源清单核对，不能因旧元数据推断整个引擎 GPL-only。
- 同样保留 OpenCC、Lua、LevelDB、QuickJS、Android 依赖等实际随包组件的声明。`tools/stroke-data/NOTICE.md` 已记录 rime-stroke 等来源；笔画数据和生成材料随实际分发范围保留。

### 8.2 已发现的素材授权缺口

上游 `app/src/main/assets/assistants/rime/foxy/knowledge/SOURCES.md` 明写：

> Bundled with the author's permission for distribution inside the Foxy APK.

相邻 `source-manifest.json` 又写：

> its Foxy-specific authorization statement is not a grant to this project.

调研 APK 确实包含该材料。目前没有本项目使用它的授权依据。首版排除这套导入知识、提示词及相关 schema 测试素材，检查所有打包与运行入口；可另用自行撰写内容替代。不要把“上游提供下载”或根 LGPL 当作这套素材的再授权。

主题、图标和字体也有外部移植来源，尚未逐一审完。按实际文件建立来源清单，优先保留许可明确的默认资源；不明素材不进入发行包，保留原始历史不等于必须把所有资源装进 APK。

### 8.3 猞猁数据的发行范围

以子模块 `others/docs/Credits.md` 和 `others/docs/licenses/` 为初始来源，至少逐项处理：

| 内容 | 当前已知条件／待办 |
| --- | --- |
| CPD | CC BY-SA 4.0；保留转换、去重和来源说明及相同方式共享义务 |
| 萌娘百科词库 | CC BY-NC-SA 4.0；遵守非商业、署名、修改与相同方式共享条件 |
| Minecraft 中文 Wiki 词库 | CC BY-NC-SA 3.0；构建代码 Unlicense 不替代数据许可 |
| 农历数据库 | 香港天文台资料的非商业条件与指定声明；代码许可不能替代数据授权 |
| 英文主词表 | Google 万亿语料子集有教育、个人、研究等使用说明，公开再分发范围仍待核实；不能凭 Norvig 部分 MIT 或 rime-ice 根许可直接放行 |
| 搜狗网络新词 | 来源网站使用及再分发条件待核实，记录具体依据 |
| 其他字表、混输、Unicode、脚本 | 保留对应署名、许可正文／链接和修改说明，按实际包清单核对 |

实施资源策略区分“已核实可按相应条件分发”“有明确使用限制”“授权依据待确认”，并映射到实际文件。Release 分发检查遇到未确认项应给出具体阻塞，不伪造通过结果。解决方式是取得授权、确认适用条件，或由维护者选择并公开说明不包含该数据的发行范围；不能擅改原配置仓库或默默裁剪成另一个词库。若构建一个明确裁剪的发行 profile，必须同步其词典引用、功能说明、来源清单和部署测试。

本地实现、资源管线及开发验证可在上述许可核查并行进行。是否公开分发完整包，需要针对最终产物和实际使用场景完成这几项核查。

## 9. 实施顺序与验收

| 阶段 | 主要变更 | 完成条件 |
| --- | --- | --- |
| M0 仓库身份 | 接入 `rime/rime-lince`；项目名、包名、图标、关于和上游说明；收敛上游专用入口与授权素材 | 子模块固定可还原；和中州鹅可并存安装；无旧发布／报告目的地误用 |
| M1 资源管线 | 资源策略、生成器、manifest、Android 覆盖、Gradle 接入、资源审计 | clean 构建 APK 包含完整八方案依赖；生成确定；改变资源会重建；子模块保持未修改 |
| M2 首次可用 | 内置包安装器、启动接入、部署状态／重试、默认选择 | 新 profile 在断网条件下部署后能输入中文；Lua、OpenCC 和依赖真实可用 |
| M3 升级保护 | 旧 hash、个人冲突、可变文件、事务日志、失败恢复、多 profile 与 Direct Boot | 保护个人数据；升级／中断／失败不会把 profile 留在不可恢复的半更新状态 |
| M4 工程验证 | 精确 JVM 测试、arm64 Debug／Release、APK／link audit、来源归档、CI 改造 | 记录通过证据、失败原因和未测范围；普通构建无需维护者私有文件 |
| M5 发行准备 | 补全最终资源许可清单、签名方案、源码对应材料、设备验收记录 | 所有发行阻塞有结论；准备好待用户授权的远端与发布操作 |

优先顺序为先得到可构建的资源闭包，再实现首次安装和用户保护；不能只改应用名和 GitHub workflow 就宣称接入完成。若受环境限制无法跑 APK 或设备验证，应继续完成可做的实现与主机验证，并明确记录阻塞，不把配置检查当作运行成功。

有价值的测试放在资源依赖和文件事务这些容易造成实质问题的边界；应用改名、普通文案不额外写机械测试。

| 场景 | 必须核验的结果 |
| --- | --- |
| 干净 clone／空构建目录 | 仅凭本仓库、固定子模块和公开锁定依赖可构建；缺子模块提示准确 |
| 重复资源生成／移除文件／更新 Gitlink | 清单与内容稳定，无幽灵文件或缓存旧包 |
| 初次离线运行 | 显示部署进度，成功进入 `lince`，中文候选与上屏正常 |
| 七种双拼 | 均能部署、切换与输入；英文混输和拆字依赖不会只适用于全拼 |
| 猞猁功能 | `uhelp`、`uvv`、日期／时间、农历、计算器、Unicode、拆字反查、英文、简繁和 Emoji；触发词从当前 Feature-Reference 与配置读取 |
| 个人配置与学习数据 | 修改 `custom_phrase.txt`、新建 `.custom.yaml`、造词、统计、用户模型及删除受管理文件后升级，个人状态保留 |
| 正常资源升级 | 未修改的管理文件升级，新增／移除依赖一致，旧方案选择保留，冲突可查看 |
| 异常恢复 | hash 不符、磁盘不足、文件写入中断、部署失败、取消／重启失败后恢复旧版本且可重试 |
| profile／恢复 | 新建、切换、外部目录、第三方 profile、导入备份不误套同一完成标记或覆盖已有方案 |
| Direct Boot | 解锁前无受保护目录访问，解锁后正式初始化正确 |
| APK 内容与签名 | 自己的 applicationId／图标；资源清单匹配；不含排除素材和用户数据；native／链接审计通过；同签名升级保留数据 |
| 来源归档 | 子模块已展开，许可和锁文件完整；随机解包后按文档能定位重建输入 |

实机／模拟器测试须使用明确的测试目标并保护数据。当前会话未在设备上安装或验证猞猁 Android。无可用设备就把相关项目记作“未验证”，不得写“通过”。记录首次部署耗时、APK 体积与运行兼容性实测，不预先承诺性能。

## 10. 初始交接指令（历史，不重复执行）

读取本任务书、根 `AGENTS.md` 和相关上游正确性契约；UI 改动再读 `DESIGN.md`。现在开始在本仓库实际实施 M0–M4，准备 M5 所需材料，不要停在再次生成计划。依赖版本保持基线，遇到常规实现选择自行决策并记录。

允许修改 Android 仓库、添加既定子模块和本地构建测试；不要修改同级原始 `rime-lince` 仓库，不要随手更新上游依赖，不要创建 GitHub 远端或推送／提交／发布／上传产物。提交仍遵循根协作规则，待明确授权；本轮可以保留可审查的未提交修改。

继续查证现有源码而不是盲信任务书里的建议类名。使用现有引擎 owner、维护协调、profile 及恢复协议；相关契约见根 `AGENTS.md` 链接。必要时在上游 `docs` 分支或文档站读取契约，不把上游文档站结构搬进当前代码分支。

把实施结果写入 `IMPLEMENTATION_STATUS.zh-CN.md`：实际文件与设计取舍、构建／测试命令和结果、APK／来源归档本地路径及 SHA-256、许可核查结论、设备未测范围、剩余阻塞。若外部分发许可尚有疑问，继续完成其他工作，明确标注阻塞对应哪项数据，不能给出已可公开发布的结论。

后续再考虑在线方案更新、预编译词库优化、额外 ABI 的正式发行和移动九键；这些不阻挡首版八方案与安全部署实现。

## 调研证据入口

- Android 上游固定源码：<https://github.com/SandyYuR/Zhongzhou-Goose/tree/8c724066c963fcf5399062450066ae16a4d46f5b>
- 上游资源任务：<https://github.com/SandyYuR/Zhongzhou-Goose/blob/8c724066c963fcf5399062450066ae16a4d46f5b/app/build.gradle.kts>
- SDK 锁：<https://github.com/SandyYuR/Zhongzhou-Goose/blob/8c724066c963fcf5399062450066ae16a4d46f5b/native/rime-sdk.lock.json>
- 上游 CI：<https://github.com/SandyYuR/Zhongzhou-Goose/blob/8c724066c963fcf5399062450066ae16a4d46f5b/.github/workflows/ci.yml>
- Foxy 知识来源声明：<https://github.com/SandyYuR/Zhongzhou-Goose/blob/8c724066c963fcf5399062450066ae16a4d46f5b/app/src/main/assets/assistants/rime/foxy/knowledge/SOURCES.md>
- 猞猁固定来源及许可：<https://github.com/LIPiston/rime-lince/blob/168e44e1459f8a357e8c1b0739c4725c9b29039b/others/docs/Credits.md>
- 猞猁功能说明：<https://github.com/LIPiston/rime-lince/blob/168e44e1459f8a357e8c1b0739c4725c9b29039b/others/docs/Feature-Reference.md>
- 上游正确性契约：<https://sandyyur.github.io/Zhongzhou-Goose/maintainer/implementation/correctness-contracts>
