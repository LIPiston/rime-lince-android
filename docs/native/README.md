# 本地构建与 Android Rime SDK

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [项目介绍](../../README.md) · [发行规则](../RULES.zh-CN.md#许可签名与发行)

本文件维护应用本地构建、初始化、固定 SDK、开发 SDK、原生打包和审计入口。通用构建与授权规则见 [规则总表](../RULES.zh-CN.md)，完整声明位置见 [致谢与许可](../CREDITS.zh-CN.md)。

## 构建环境

运行与编译使用 Java 17。Android SDK、NDK、CMake、Build Tools 和 ABI 以 [Versions.kt](../../build-logic/convention/src/main/kotlin/Versions.kt) 为准；Gradle 及其分发校验见 [Wrapper 配置](../../gradle/wrapper/gradle-wrapper.properties)，AGP／Kotlin／KSP 及依赖见 [版本目录](../../gradle/libs.versions.toml)。

非空 `BUILD_ABI` 环境变量优先于 `-PbuildABI`，均未设置时构建全部受支持 ABI。输出在 `app/build/outputs/apk/`；Debug 的包内版本号和 APK 文件名使用当前源码 commit 的前9位，Release 使用发行版本配置。Release 未提供自己的签名密钥时为 unsigned。

## 固定来源与准备

[rime-sdk.lock.json](../../native/rime-sdk.lock.json) 固定 [SandyYuR/librime](https://github.com/SandyYuR/librime) 的不可变 tag、源码提交及 SDK SHA-256。根任务 `prepareRimeSdk` 下载、校验并解包到忽略目录 `native/rime-sdk/`；原生配置和 OpenCC 资产准备自动依赖它，准备应用资产的 JVM 构建也可能触发下载。

`native/rime-prelude` 提供共享标点及按键预设。资源子模块 `rime/rime-lince` 通过生成包提供四个中文方案及词典／Lua／OpenCC，范围见 [bundle-policy.json](../../rime/bundle-policy.json)。英语主词库由固定 SCOWL 输出生成，来源、参数、完整声明和重建命令见资源中的 [English-Dictionary.md](../../rime/rime-lince/others/docs/English-Dictionary.md)；该文档和 `SCOWL-Copyright.txt` 会进入 Android 包内 `bundled/rime-lince/licenses/`。

Android 基线资源序号为 11，本次资源基线为 `3155ce2589dde44c9ba00a908304937c4abca3e4`。普通构建和 CI／发行均按下述规则派生实际序号。`excludedFiles` 明确排除搜狗热词数据，生成副本同时移除 `lince.dict.yaml` 对它的导入；上游已移除此导入时保留原样；格式不兼容或重复导入时失败。[Wiki 词库注释](../../rime/android/notices)补充非商业用途、数据许可、修改说明和页面链接示例，只改生成文件头，保留词条、注音、权重及顺序。香港天文台在指定非商业用途及完整声明范围内已审查，Wiki 词库的来源链接覆盖仍由策略分别记录。Android 源码归档省略搜狗数据，并在 `SOURCE_ARCHIVE.json` 的 `omittedFiles` 记录路径、大小、摘要和原因；其余固定子模块文件保持原字节，归档另含覆盖脚本及注释，可重建相同资源。此范围不修改上游仓库或 Git 历史。

CI 自动获取 `rime-lince/main`。发行在 identity 阶段只获取一次，生成 `resource-selection.json`；CI 检查、四个 ABI 和源码归档复用该快照，构建中途 main 更新不影响本轮。快照工具仅在构建 checkout 中更新资源子模块、索引 Gitlink 和策略文件，不创建提交、不推送，也不改资源文件。所有构建的包内实际序号统一为基线 `resourceEpoch × 1,000,000 + 基线之后的提交数`；普通固定基线构建的提交数为 0，例如基线 11 写入 `11000000`，可升级此前基线 9 的 `9000001` 快照。已固定快照的派生序号直接使用，不再次相乘；清单中的策略摘要也按实际序号计算，确保同一基线提交的普通构建与快照构建内容身份相同。Android 覆盖、声明或基线变更须递增基线序号。只接受基线的后继提交；网络失败、历史改写、资源脏工作区和不兼容覆盖均停止。

普通本地构建仍用仓库基线并联网检查 main 是否一致。需要与 CI 一样获取最新资源时，先在无个人资源／策略修改的 checkout 运行：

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

应用版本或资源变更时，安装器完整替换受管理 profile 的方案树，并清理旧 custom、词典、脚本和编译缓存；用户编辑过的内置文件也以新版为准。userdb、同步词库快照、短语、统计、模型文件与安装标识保留，模型启用／模糊音等 custom 设置需要重新配置。相同版本与资源不重复替换。新备份不携带方案树，内部恢复后部署当前资源；外部自管方案不自动替换。

设备安装前核对包名、签名、目标及数据影响；不用卸载或清数据处理问题。四方案输入、升级保护及界面验收按[规则总表](../RULES.zh-CN.md)的设备门禁执行，具体手测材料保存在本地 `docs/testing/`；当前发行条件见 [规则总表](../RULES.zh-CN.md#许可签名与发行)与[许可审计](../LICENSE_AUDIT.zh-CN.md)。

## 输入纠错

全拼由 `PinyinCorrection` 按合法音节组合有界的拼写变体，再由 `Engine::buildCorrection` 在既有 owner 上建立临时、不学习的 Rime 会话查询实际词典。排序综合音节数、邻键替换、漏打、多打、重复及相邻字母颠倒的代价；多打的邻键和重复按键使用较低代价，避免 `mekiyou` 优先探测 `mekuyou` 等三音节拼写而错过 `meiyou`。删除与补字母的代价须与替换接近；颠倒字母也应优先于丢弃有效韵母，回归覆盖 `nihoa → nihao`。全拼和双拼分别维护代价，双拼保留原有完整编码对与排序规则。

拼写列表只用于探测；实际纠错词必须覆盖全部未确认输入，选择时在真实会话重新核对并通过 Rime 选词提交。原始首选保留，纠错词及加载状态沿现有候选版本和过期校验交付；输入长度、编辑次数、变体数量及 native 查询时限继续由代码中的上限约束。

native 继续对已读取的原始候选去重：若纠正后的文字已在该范围中出现，不会再次插入同名纠错词，也不会提升原候选的位置。因此拼写探测排第一不保证该词出现在第 2 位，例如 `meiykou` 的“没有”可能已经是较后的原始候选。

本轮参考调研的 [ComebackGooglePinyinInput](https://github.com/huaxianyan/ComebackGooglePinyinInput/tree/a1187c60179a89eebf0c4f46610813ef8c4d6875) 基于 Google 拼音 4.5.2；其[工程说明](https://github.com/huaxianyan/ComebackGooglePinyinInput/blob/a1187c60179a89eebf0c4f46610813ef8c4d6875/docs/ENGINEERING.md)明确保留原版 native 黑箱，未提供可移植的中文纠错实现。此处拼写代价和回归在猞猁现有实现上维护，未引入 Google 的二进制、词典或模型；不能据此宣称复现其完整解码算法。

## 离线联想资源

SDK 已含 predictor，Android 生成覆盖为四方案追加 `lince_prediction:/patch` 并默认打开联想。覆盖将英文输入和联想加入 `switcher/save_options`，移除联想与 Emoji 的强制 `reset`；native 在创建会话前只为没有保存值的 `switcher/initial_options` 补写默认值到 librime 的 user config，已有关闭选择优先，外部未声明的方案不受影响。受校验的 [prediction 资产](../../rime/android/prediction/manifest.json)提供 `predict.db` 与逆查索引；索引安装为 `lince-prediction-resources/keys.bin`。来源清单、词对、逐句署名压缩表及完整声明放在 APK 的 `bundled/rime-lince/licenses/prediction/`，不复制进用户词库。

当前数据是公开语料试验库：Tatoeba 中文冻结快照统计，加 LufsX 手工会话接续的已审查子集及猞猁原创通用兜底；含8,162个上下文、18,802个去重词对，不使用私人输入。它不代表高质量语言模型。关闭联想、隐私模式或禁止学习时不提供联想；连续选择最多四次。

重建使用固定子模块内的来源锁、原始快照和工具；需要宿主 C++／librime 开发环境及 OpenCC Python binding，普通 APK 构建只校验并使用已登记资产：

```sh
python3 -B rime/rime-lince/others/scripts/prepare_prediction_native.py --work build/lince/prediction-native
python3 -B rime/rime-lince/others/scripts/build_prediction_public.py --native-tool build/lince/prediction-native/native_tool --output build/lince/prediction-rebuilt
```

输出目录须不存在；产物在其 `bundle/` 下。更新 `rime/android/prediction/` 时一并保留 manifest、词对与署名／许可材料，核对全部摘要并递增资源序号。来源和许可见[致谢](../CREDITS.zh-CN.md)。

## 资源与 JVM 验证

从仓库根执行，按实际改动选择测试类：

```sh
python3 -m unittest discover -s tools/lince -p 'test_*.py' -v
./gradlew -PbuildABI=arm64-v8a :app:testDebugUnitTest --tests '*LinceBundleInstallerTest' --tests '*DirectRimeEngineOperationsTest' --tests '*DirectRimeConfigTest'
python3 tools/check-junit-results.py
```

检查器默认拒绝任何跳过，现有 CI 使用此模式。本地验证存在预期不适用的用例时，可用 UTF-8 JSON 文件逐项登记精确的 `类名#用例名` 和原因，例如：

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
