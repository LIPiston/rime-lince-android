# 本地构建与 Android Rime SDK

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [项目介绍](../../README.md) · [发行规则](../RULES.zh-CN.md#许可签名与发行)

本文件维护应用本地构建、初始化、固定 SDK、开发 SDK、原生打包和审计入口。通用构建与授权规则见 [规则总表](../RULES.zh-CN.md)，完整声明位置见 [致谢与许可](../CREDITS.zh-CN.md)。

## 构建环境

运行与编译使用 Java 17。Android SDK、NDK、CMake、Build Tools 和 ABI 以 [Versions.kt](../../build-logic/convention/src/main/kotlin/Versions.kt) 为准；Gradle 及其分发校验见 [Wrapper 配置](../../gradle/wrapper/gradle-wrapper.properties)，AGP／Kotlin／KSP 及依赖见 [版本目录](../../gradle/libs.versions.toml)。

非空 `BUILD_ABI` 环境变量优先于 `-PbuildABI`，均未设置时构建全部受支持 ABI。输出在 `app/build/outputs/apk/`；Debug 的包内版本号和 APK 文件名使用当前源码 commit 的前9位，Release 使用发行版本配置。本地只构建 Debug／AndroidTest；禁止本地构建 Release，包括未签名包。发行使用 [GitHub Actions](../RELEASING.zh-CN.md)。

## 固定来源与准备

[rime-sdk.lock.json](../../native/rime-sdk.lock.json) 固定 [SandyYuR/librime](https://github.com/SandyYuR/librime) 的不可变 tag、源码提交及 SDK SHA-256。根任务 `prepareRimeSdk` 下载、校验并解包到忽略目录 `native/rime-sdk/`；原生配置和 OpenCC 资产准备自动依赖它，准备应用资产的 JVM 构建也可能触发下载。

`native/rime-prelude` 提供共享标点及按键预设。资源子模块 `rime/rime-lince` 通过生成包提供七个中文方案及词典／Lua／OpenCC，范围见 [bundle-policy.json](../../rime/bundle-policy.json)。英语主词库由固定 SCOWL 输出生成，来源、参数、完整声明和重建命令见资源中的 [English-Dictionary.md](../../rime/rime-lince/others/docs/English-Dictionary.md)；该文档和 `SCOWL-Copyright.txt` 会进入 Android 包内 `bundled/rime-lince/licenses/`。

Android 资源基线由 [bundle-policy.json](../../rime/bundle-policy.json) 和 `rime/rime-lince` Gitlink 共同固定；当前 Gitlink 为 `ea66db38b8fb1e78cafc8ccb80380d0c886adbf7`，基线资源序号为 25。Gitlink 是便于复现和追溯的当前基线，可按维护需要更新到经审查的上游提交；更新时核对资源内容、覆盖兼容性和历史关系，并递增 `rime/bundle-policy.json` 中的 `resourceEpoch`，确保更新后的资源序号高于既有版本。该资源提交移除已迁移至 Android 的上屏后联想运行时；Android 侧生成全拼九键／14 键、自然码与小鹤双拼 14 键，微软双拼适配已从主仓移除；接入见[实施计划](../layout/BUILTIN_COMPACT_LAYOUTS_PLAN.zh-CN.md)。联想运行时与生成工具由 Android 仓库维护，来源迁移见 APK 的 `licenses/prediction/Android-MIGRATION.md`。普通构建和 CI／发行均按下述规则派生实际序号。`excludedFiles` 明确排除搜狗热词数据，生成副本同时移除 `lince.dict.yaml` 对它的导入；上游已移除此导入时保留原样；格式不兼容或重复导入时失败。[Wiki 词库注释](../../rime/android/notices)补充非商业用途、数据许可、修改说明和页面链接示例，只改生成文件头，保留词条、注音、权重及顺序。香港天文台在指定非商业用途及完整声明范围内已审查，Wiki 词库的来源链接覆盖仍由策略分别记录。Android 源码归档省略搜狗数据，并在 `SOURCE_ARCHIVE.json` 的 `omittedFiles` 记录路径、大小、摘要和原因；其余固定子模块文件保持原字节，归档另含覆盖脚本及注释，可重建相同资源。此范围不修改上游仓库或 Git 历史。

Android 生成副本为自然码与小鹤双拼的 26／14 键追加 `double_pinyin_preedit` 共享开关，并纳入 `switcher/save_options`；未保存时默认关闭。最后一个展示滤镜仅修改主词典 Phrase／Sentence 的预编辑：关闭时按真实音节边界截取原始输入，开启时从候选词典编码解出全拼；14 键的合并码也使用真实候选读音。保留上游 `preedit_format` 供既有滤镜使用，不替换候选、不改变学习目标，也不处理英文词典或符号。设置入口及语义见[设计约定](../development/DESIGN.md)。

CI 自动获取 `rime-lince/main`。发行在 identity 阶段只获取一次，生成 `resource-selection.json`；CI 检查、四个 ABI 和源码归档复用该快照，构建中途 main 更新不影响本轮。快照工具仅在构建 checkout 中更新资源子模块、索引 Gitlink 和策略文件，不创建提交、不推送，也不改资源文件。所有构建的包内实际序号统一为基线 `resourceEpoch × 1,000,000 + 基线之后的提交数`；普通固定基线构建的提交数为 0，例如基线 18 写入 `18000000`，可升级此前基线 17 的 `17000000` 快照。已固定快照的派生序号直接使用，不再次相乘；清单中的策略摘要也按实际序号计算，确保同一基线提交的普通构建与快照构建内容身份相同。Android 覆盖、声明或基线变更须递增基线序号。只接受基线的后继提交；网络失败、历史改写、资源脏工作区和不兼容覆盖均停止。

本地 Debug 构建使用仓库固定基线；来源检查确认子模块 HEAD 与 Gitlink 一致，不因上游 `main` 前移或暂时无法联网而阻断。CI 和发行仍在开始阶段选择 `main`，允许新的 `main` 沿着 Gitlink 基线前进，校验来源与历史并冻结本轮快照；若 Gitlink 提交尚不是当前 `main` 的祖先（例如基线领先于 `main`，或提交来自不连续历史），快照选择会停止，待上游 `main` 包含该提交后再选择。发行构建继续严格校验该快照。需要在本地显式更新基线并检查上游时，在无个人资源／策略修改的 checkout 运行：

```sh
python3 tools/lince/update_source.py select
```

这会在本地暂存资源 Gitlink、调整策略序号，并写入忽略目录 `build/lince/resource-selection.json`；不要把自动派生序号当作下次基线提交。后续 `prepare_personal_build.sh` 和 Gradle 验证该快照；配套展开源码包从 `SOURCE_ARCHIVE.json` 恢复同一资源身份和序号，不重新获取 main。重新选择会取当时的 main；移除本地快照前须还原本轮自动调整的 Gitlink 和策略。

从仓库根使用 Java 17 执行：

```sh
git submodule update --init native/rime-prelude rime/rime-lince
./prepare_personal_build.sh
./gradlew -PbuildABI=arm64-v8a :app:assembleDebug
python3 tools/lince/bundle.py audit app/build/outputs/apk/debug/*.apk
python3 tools/verify-direct-rime-apk.py app/build/outputs/apk/debug/*.apk
python3 tools/audit-direct-rime-link.py app/build/outputs/apk/debug/*.apk --build-root app/.cxx --prebuilt native/rime-sdk
```

Windows 使用 `gradlew.bat` 和 Python 3；无 Bash 时，初始化两个子模块后运行 `gradlew.bat prepareRimeSdk`，再执行构建与审计命令。SDK 下载由 Java 完成，不要求 Python，资源生成与审计仍需要 Python。归档缓存在 `GRADLE_USER_HOME/caches/rime-sdk/<sha256>.zip`；首次在线准备成功后才可用 `--offline`。缓存缺失、摘要不符或源码版本错误均失败；解包内容被修改时 Gradle 从已验证归档恢复，不手改生成物绕过校验。

SDK 提供四 ABI 的 librime、Lua／octagram／predict、依赖静态库、公共头、OpenCC 数据、许可及来源清单。带日志 facade 的 SDK 仍可能附带兼容 `libspdlog.a`；Boost 用于构建引擎。原生源码、固定依赖、回归与发包步骤见锁定 librime 提交内的 `downstream/android/README.zh-CN.md`，对应声明位置及来源义务见 [许可总览](../CREDITS.zh-CN.md)。当前构建不使用旧 prebuilder／prebuilt checkout；历史性能比较须读取各历史版本自己的 Gitlink。

## 安装与首次初始化

applicationId 为 `io.github.lipiston.rimelince`，Debug 为 `io.github.lipiston.rimelince.debug`，与中州鹅数据独立。启用并选中“猞猁拼音”后，首次解锁会为空的内部 profile 或仅含个人数据的内部恢复目录离线安装、部署内置方案。准备状态及失败原因保留在面板／日志，可经通用引擎设置重新部署。

Manifest 保留 `${applicationId}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` 的签名权限声明和请求，供 AndroidX 在 API 23–32 上注册非导出广播接收器使用。启动初始化与自动同步均依赖它；不可当作未使用权限裁掉。该权限由安装时授予，不需要用户手动授权。`BroadcastReceiverCompatibilityTest` 核对合并后的声明与跨版本注册路径。

应用版本或资源变更时，安装器完整替换受管理 profile 的方案树，并清理旧 custom、词典、脚本及过时编译缓存；用户编辑过的内置文件也以新版为准。暂留的 table／reverse 二进制仅来自仍有当前词典源文件的词典，Rime 在部署时核对源摘要，不匹配就重新编译；schema、prism 和其他旧缓存仍清理。事务日志保留完整旧 build，供失败时回滚。userdb、同步词库快照、短语、统计、模型文件与安装标识保留。内置四方案的 Qwen 长句模型启用状态分别保留，安装器在同一升级事务中重新生成 custom；之后关闭模型会恢复新版方案默认值。若旧 `speller/algebra` 与旧方案的非模糊音规则及顺序一致，仅将已知模糊音的增删应用到新版拼写列表。缺少可编辑列表或含额外改写时不迁移拼写；其他旧 custom 需要重新配置。相同版本与资源不重复替换。

新备份不携带方案树。导入新旧备份时均只恢复软件设置、外观、剪贴板等应用数据，以及各工作目录中的 `*.userdb.txt` 同步快照；不复制旧方案、custom、模型或二进制 Rime 数据库。目标已有的方案和数据库保留，新的内部目录部署当前资源，外部新目录需自行安装匹配方案。

完整用户数据导出的默认文件名为 `rime-lince_<UTC 时间>.zip`；选择密码保护时为 `rime-lince_<UTC 时间>.fcbak`。导入按文件内容和包内元数据识别，不依赖外部文件名；旧 `Zhongzhou-Goose_…` 名称或用户自行重命名的备份仍可恢复，包内用于兼容旧备份的标识保持不变。

词库快照先校验并单独暂存，在对应工作目录正常启用、绑定输入前，由同一 native owner 按快照原词库名合并；不会把万象等词库改名为猞猁词库。失败保留未完成快照，下次启用时重试；尚未启用的目录再次备份时仍携带待合并快照。只有二进制词库而没有同步快照的旧包只能恢复应用数据，无法恢复学习记录。

设备安装前核对包名、签名、目标及数据影响；不用卸载或清数据处理问题。七方案输入、升级保护及界面验收按[规则总表](../RULES.zh-CN.md)的设备门禁执行，具体手测材料保存在本地 `docs/testing/`；当前发行条件见 [规则总表](../RULES.zh-CN.md#许可签名与发行)与[许可审计](../LICENSE_AUDIT.zh-CN.md)。

## 输入纠错

全拼由 `PinyinCorrection` 按合法音节组合有界的拼写变体，再由 `Engine::buildCorrection` 在既有 owner 上建立临时、不学习的 Rime 会话查询实际词典。排序综合音节数、邻键替换、漏打、多打、重复及相邻字母颠倒的代价；多打的邻键和重复按键使用较低代价，避免 `mekiyou` 优先探测 `mekuyou` 等三音节拼写而错过 `meiyou`。删除与补字母的代价须与替换接近；颠倒字母也应优先于丢弃有效韵母，回归覆盖 `nihoa → nihao`。全拼和双拼分别维护代价，双拼保留原有完整编码对与排序规则。

全拼的局部编辑直接匹配按长度分组的合法音节，减少生成后又被丢弃的无效字符串；保留原有编辑代价、单字母音节、显式分隔符和最终排序。音节之间仍通过有界路径组合，允许同一句中存在多处误触。

全拼在同一批最多 96 条拼写内，保留原键盘搜索最优路径作为首次探测，其余路径按 `编辑代价 + 0.1 × (音节搭配负对数代价 − 3 × 拼写长度)` 排列。[生成器](../../tools/lince/correction_prior.py)从基础词典的多音节词提取音节单项／相邻搭配，以词频平方根计数、1000 个按单项分布分配的伪计数平滑，将 `−ln P × 256` 量化为 LCP1 搜索表；不读取个人历史或评测答案。APK 内的 `bundled/rime-lince/data/lince-correction-prior.bin` 受清单摘要、来源和资源序号管理。`PinyinCorrectionSearch` 仅在首次全拼搜索时于 `Dispatchers.Default` 打开并解析先验表，缓存加载结果，`PinyinCorrectionPrior` 对保留显式边界的完整音节切分求最小搭配代价；表不可用时回退原顺序，双拼保持原顺序。此先验不参与最终中文分数，也不增加变体数量、24 字符长度上限或 24ms 查询软预算。

每次编辑立即启动可取消的纠错任务，纯拼写搜索在 `Dispatchers.Default` 执行；返回既有 native owner 后重核输入代次、方案、原始拼写和光标，再查询 Rime。后续输入取消过时任务，不等待停打计时器，也不在第二候选位插入加载占位。原有 `CorrectionLoadingView` 保留供以后复用，候选视图不再挂载它。

拼写列表只用于探测；实际纠错词必须覆盖全部未确认输入。仅 26 键全拼、自然码和小鹤双拼发起纠错探测。生成覆盖在七方案的 `uniquifier` 之后追加 `lince_correction_score.lua`：仅当临时会话同时启用专用探测标记、`private_mode` 和 `_no_learning` 时，通过候选注释传出覆盖范围与底层 Phrase／Sentence 的词句权重，不修改原候选或学习数据库。`quality` 对自动组句常为零，不能直接充当跨拼写分数。native 校验元数据后使用 `weight − 6 × 键盘编辑代价` 排序；全拼通过有界加权编辑距离保留邻键、重复、多打、漏打及相邻颠倒的差别，不包含音节数惩罚；最终评分将重复字母和邻键多打使用相同代价，搜索阶段仍较早探测重复字母。双拼沿用其原有编辑代价；旧版纯拼写协议回退为将相邻颠倒计为一次的编辑次数。音节与邻键加权仍决定有限探测列表的生成顺序。该分数是启发式，不是校准过的正确概率。

原拼写和纠错拼写共用临时私密／不学习会话的词句权重；原拼写编辑代价为零，纠错分数为 `weight − 6 × 键盘编辑代价`。同文解释取最高分，最多保留 3 个纠错词；不设纠错专用分差窗口或通用首位保护，短原始菜单也允许 3 个纠错词。原始候选顶部若是完整覆盖输入的明确 ASCII 词库项（忽略大小写、移除空白后比较），本次跳过纠错覆盖；靠后的明确匹配词保留原生位置，并阻止纠错插到它之前。匹配还须有私密探测会话的同文完整 `LC1` Phrase 元数据，以覆盖小写词库词并排除 raw-code 回显；非 ASCII 候选和不完整匹配不触发该保护，因此中文候选竞争仍使用原有权重规则。分数相同优先原词。前缀候选仅解释部分输入，不能把其短词权重当作整句分数；有有效覆盖元数据时，完整解释优先于前缀解释。

native 在共享的 24ms 软预算内先读取原拼写前 32 项的评分，再探测变体，以分数稳定归并纠错词与这段原始菜单；其后的原词保持原样。原始候选之间保留 Rime 的顺序，以尊重用户词和方案滤镜；没有有效分数的原始项保留原生优先级，不凭序号伪造分数。没有评分元数据的外部 profile 保留原始菜单。私密探测可能与真实会话的用户词顺序不同，因此按文字匹配评分，不能直接套用临时会话序号。

前 32 项内的同文原词只有在完整纠错分数更高时才被替代；原位置隐藏，其余项保留原始绝对序号映射，供分页、选择和删除使用。首位、数字键、空格及候选预览均跟随竞争后的菜单；纠错词沿现有候选版本和过期校验交付。

普通、展开及浮动候选中的纠错正文使用虚线下划线，线条跟随正文前景色；候选序号不加线，也不追加文字标记或展示内部纠错注释。预输入栏按最佳纠错拼写对齐原始输入，仅把涉及替换、多打或颠倒的已输入字母显示为斜体；漏字母处标记左邻字母，开头漏字母标记首字母。样式不改拼音正文、光标或选词目标；预输入已转换为汉字、带声调或不能严格对齐时保持原样。

选择纠错词时，在真实会话重新组成纠正后的拼写、核对完整覆盖和文字，再通过 Rime 选词提交，保留引擎的正常学习流程。即使文字已出现在原始候选中也须重组：例如 `meiykou` 下较后的“没有”可能只覆盖部分输入，直接选择该原始序号不能保证完整提交。提升项的原始序号只用于排除重复、过期文字校验和删除；其余原始项继续按映射选择。输入长度、编辑次数、变体数量及 native 查询时限继续由代码中的上限约束，查询时限为探测循环的软预算。

研究来源、失败方案与质量结果在[纠错说明](../CORRECTION_RESEARCH.zh-CN.md)统一维护。本实现仍只探测每种拼写的第一条完整中文候选，词句权重来自当前 Rime 方案的词典／组句；未实现联合图解码或神经模型；除明确完整匹配的 ASCII 词库项外，纠错词仍可依分数成为首选，空格确认当前高亮项。

可选“帮帮猞猁”记录由 `DirectRimeBackend` 在 native owner 上读取 generation／revision 绑定的原始输入、所选候选和纠错上下文；JNI 候选观察返回原拼音、提交文字、所选纠错拼写、绝对序号、纠错是否展示、首条纠错拼写／文字和原生首选。Enter 观察只在无快捷键修饰且最终提交文字与原输入完全相同时记录，不把 Enter 触发的其他文字或非提交动作计为原始上屏；普通选词只在提交文字与观察到的候选相同后交给异步有界存储，提交后的空 preedit 记为 `whole`，仍有 preedit 记为 `partial`。隐私会话、禁止学习、Direct Boot、过期代次和非完整 ASCII 拼音编码不采集。Android 导出字段、迁移及淘汰边界见[纠错说明](../CORRECTION_RESEARCH.zh-CN.md#可选使用样本)。

已在当前方案启用的离线 `.gram` 长句模型也会参与临时会话的组句，其影响随 Sentence 权重进入纠错排序，无须另建模型会话。它帮助比较词句搭配，键盘编辑代价仍负责约束误触解释；当前探测没有带入正在输入句子之外的编辑器上下文。启用模型会改变分数分布及有限时间内能探测的数量，须分别核对短句、长句、正常输入和耗时，不能假定一定提高准确率。

Android 生成方案的顶层 `__patch` 显式追加联想补丁及对应的可选 `<schema>.custom:/patch?`，保持用户设置最后生效。Rime 遇到显式顶层补丁会跳过自动 custom 补丁；漏掉 custom 项会使长句模型、模糊音等用户设置无法进入部署结果。包内不附带用户 custom 或模型文件。

候选上下文重排已落地（宿主许可管道、默认开启的离线蒸馏 `LCP1` 词对重排、默认关闭的个人上下文偏好及默认关闭的可选端侧 ONNX 神经重排）；隐私边界、设置入口、真机质量与多场景功耗实测见[候选重排文档](../CANDIDATE_RERANKING.zh-CN.md)。

## 离线联想资源

SDK 已含 predictor，Android 生成覆盖为七方案追加 `lince_prediction:/patch` 并默认打开联想。覆盖将英文输入和联想加入 `switcher/save_options`，移除联想与 Emoji 的强制 `reset`；native 在创建会话前只为没有保存值的 `switcher/initial_options` 补写默认值到 librime 的 user config，已有关闭选择优先，外部未声明的方案不受影响。受校验的 [prediction 资产](../../rime/android/prediction/manifest.json)提供 `predict.db` 与逆查索引；索引安装为 `lince-prediction-resources/keys.bin`。来源清单、词对、逐句署名压缩表及完整声明放在 APK 的 `bundled/rime-lince/licenses/prediction/`，不复制进用户词库。

当前数据是公开语料试验库：Tatoeba 中文冻结快照统计，加 LufsX 手工会话接续的已审查子集及猞猁原创通用兜底；含8,162个上下文、18,802个去重词对，不使用私人输入。它不代表高质量语言模型。关闭联想、隐私模式或禁止学习时不提供联想；连续选择最多四次。在简体、非个人、完整命中且已有候选时，生成的 `lua/lince_prediction_filter.lua` 对「好、收到、可以、等我、一起」使用维护在 Android 仓库联想运行目录中的手工接续。候选栏无需展开时可点叉号收起联想。有联想时退格会收起当前联想并交由编辑器直接删字，候选清空后工具栏恢复，可使用收起键盘入口；新的中文上屏仍可触发联想。不再提供退格直接删字开关。退格行为由 Android 维护的生成运行副本处理，保留联想开关和 Delete 的既有语义。

重建使用固定子模块内的来源锁、原始快照和工具；需要宿主 C++／librime 开发环境及 OpenCC Python binding，普通 APK 构建只校验并使用已登记资产：

```sh
python3 -B tools/lince/prediction/prepare_prediction_native.py --work build/lince/prediction-native
python3 -B tools/lince/prediction/build_prediction_public.py --native-tool build/lince/prediction-native/native_tool --output build/lince/prediction-rebuilt
```

输出目录须不存在；产物在其 `bundle/` 下。更新 `rime/android/prediction/` 时一并保留 manifest、词对与署名／许可材料，核对全部摘要并递增资源序号。来源和许可见[致谢](../CREDITS.zh-CN.md)。

## 资源与 JVM 验证

从仓库根执行，按实际改动选择测试类：

```sh
python3 -m unittest discover -s tools/lince -p 'test_*.py' -v
./gradlew -PbuildABI=arm64-v8a :app:testDebugUnitTest --tests '*LinceBundleInstallerTest' --tests '*DirectRimeEngineOperationsTest' --tests '*DirectRimeConfigTest'
python3 tools/check-junit-results.py
```

检查器支持 JVM 的单个 `testsuite` 和 AndroidTest 的嵌套 `testsuites`，按实际用例计数，并核对每层声明的汇总，避免重复计数或漏掉失败。默认拒绝任何跳过，现有 CI 使用此模式。本地验证存在预期不适用的用例时，可用 UTF-8 JSON 文件逐项登记精确的 `类名#用例名` 和原因，例如：

```json
{
  "example.DeviceOnlyTest#requiresDevice": "示例：本轮只有主机环境，设备用例另行验证"
}
```

运行 `python3 tools/check-junit-results.py <结果目录> --expected-skips <登记文件>`；检查器输出登记项及理由。未登记跳过、未实际发生的登记、全部跳过和任意失败／错误均不通过。关键门禁不得跳过；通过结果仅涵盖实际执行部分，不能据此声称设备验收完成。

其他改动的最低验证见 [规则总表](../RULES.zh-CN.md#构建与最低验证)。实际 CI 范围以 [ci.yml](../../.github/workflows/ci.yml) 为准；签名、四 ABI 准备、预发布及正式发布见[发行说明](../RELEASING.zh-CN.md)。测试结果注明日期与适用版本，不以旧报告代表本次通过。

## 升级、回退与开发 SDK

升级先在已获授权的引擎仓库发布并验证新的不可变 `android-sdk-*` 版本，再更新本项目锁文件；不覆盖已发布归档或跟随移动分支。回退恢复此前锁文件，不清除用户数据。按规则总表运行锁文件／工具链所要求的验证，并同步实际组件许可元数据。

引擎仓库的 `downstream/android/build.py --development` 可在不改真实索引／HEAD 的前提下快照本地修改；其打包工具导出带开发标记、源码树、ABI 和逐文件摘要的 SDK。具体参数以所用固定源码中的帮助和文档为准，本仓库不要求维护者的私人 PowerShell 脚本。

Debug 构建传入 `-PlocalRimeSdkDir=/absolute/path/to/development-sdk` 及所需 `-PbuildABI`。缺 ABI、来源无效或文件被改均拒绝；Release 拒绝开发 SDK。省略此参数恢复锁定 SDK，开发目录和正式下载缓存分别管理，Debug 保留 `.debug` 后缀。

## APK 与链接审计

`jniLibs.useLegacyPackaging = true` 使 APK 中 `.so` 采用 ZIP 压缩，Android 安装时提取；减少下载量不代表减少加载后的内存。`verify-direct-rime-apk.py` 核对压缩、native 白名单和 ELF 对齐，并拒绝多余 Commons Codec 音码规则、退休资产及类。比较包体须固定 ABI、Release shrinking 设置并使用干净构建。

`librime.a` 直接链接到 `libdirect-rime.so`，链接器生成 `direct-rime.linkmap`。审计核对实际 ELF build ID、map／库摘要，以及 librime、LevelDB、Lua、Marisa、OpenCC、yaml-cpp 和 NDK runtime 贡献。带 `RimeSetLogHandler` 的 SDK 走 Android liblog；旧 SDK 还要求 spdlog。意外静态库或 Fcitx C++ 符号会失败。直连是唯一后端，Fcitx 对照只能来自独立历史 checkout。

## 运行时变体与敏感输入

锁和静态链接描述常驻内置引擎。用户授权的运行时变体是完整 Android DSO，经 ELF 校验和隔离 UID 探测后，通过同一 Rime C API 加载；它不替换 SDK 锁，也不恢复另一后端。Provider APK 的负载先复制到按 hash 寻址的只读快照，主进程再加载。保持现有授权、profile 绑定、重启与回退流程。

密码／PIN 沿用密码键盘偏好。Rime 处理敏感编辑器或 `IME_FLAG_NO_PERSONALIZED_LEARNING` 时，同时设置 `private_mode` 和 `_no_learning`；隐私策略双向变化均创建新会话，即使 editor generation 不变。普通编辑器保留方案自己的 `private_mode`。内置 commit 学习自上游 `d5fbb877` 起遵守该选项，第三方引擎／Lua 的学习策略仍须独立核对。

内置日志回调写入 logcat 和应用日志，标签为 `rime.direct-android`；开发设置在应用重启后包含 INFO／WARNING。敏感输入期间抑制正文，FATAL 用固定消息。导出 `RimeSetLogHandler` 的外部引擎可接同一回调；仅提供其它或无法识别 API 表的引擎保留自己的日志路由。
