# 本地构建与 Android Rime SDK

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [项目介绍](../../README.md) · [发行规则](../RULES.zh-CN.md#许可签名与发行)

本文件维护应用本地构建、初始化、固定 SDK、开发 SDK、原生打包和审计入口。通用构建与授权规则见 [规则总表](../RULES.zh-CN.md)，完整声明位置见 [致谢与许可](../CREDITS.zh-CN.md)。

## 构建环境

运行与编译使用 Java 17。Android SDK、NDK、CMake、Build Tools 和 ABI 以 [Versions.kt](../../build-logic/convention/src/main/kotlin/Versions.kt) 为准；Gradle 及其分发校验见 [Wrapper 配置](../../gradle/wrapper/gradle-wrapper.properties)，AGP／Kotlin／KSP 及依赖见 [版本目录](../../gradle/libs.versions.toml)。

非空 `BUILD_ABI` 环境变量优先于 `-PbuildABI`，均未设置时构建全部受支持 ABI。输出在 `app/build/outputs/apk/fx/`；Release 未提供自己的签名密钥时为 unsigned。

## 固定来源与准备

[rime-sdk.lock.json](../../native/rime-sdk.lock.json) 固定 [SandyYuR/librime](https://github.com/SandyYuR/librime) 的不可变 tag、源码提交及 SDK SHA-256。根任务 `prepareRimeSdk` 下载、校验并解包到忽略目录 `native/rime-sdk/`；原生配置和 OpenCC 资产准备自动依赖它，准备应用资产的 JVM 构建也可能触发下载。

`native/rime-prelude` 提供共享标点及按键预设。另一个固定子模块 `rime/rime-lince` 通过生成包提供四个中文方案及词典／Lua／OpenCC，范围见 [bundle-policy.json](../../rime/bundle-policy.json)。英语主词库由固定 SCOWL 输出生成，来源、参数、完整声明和重建命令见资源中的 [English-Dictionary.md](../../rime/rime-lince/others/docs/English-Dictionary.md)；该文档和 `SCOWL-Copyright.txt` 会进入 Android 包内 `bundled/rime-lince/licenses/`。

Android 资源序号为 8。`excludedFiles` 明确排除搜狗热词数据，生成副本同时移除 `lince.dict.yaml` 对它的导入；上游目标变化时覆盖明确失败。[Wiki 词库注释](../../rime/android/notices)补充非商业用途、数据许可、修改说明和页面链接示例，只改生成文件头，保留词条、注音、权重及顺序。香港天文台在指定非商业用途及完整声明范围内已审查，Wiki 词库的来源链接覆盖仍由策略分别记录。Android 源码归档省略搜狗数据，并在 `SOURCE_ARCHIVE.json` 的 `omittedFiles` 记录路径、大小、摘要和原因；其余固定子模块文件保持原字节，归档另含覆盖脚本及注释，可重建相同资源。此范围不修改上游仓库或 Git 历史。

每次构建都会先运行 `tools/lince/check_source.py --check-upstream`，使用 `git ls-remote` 查询 `rime-lince` 的 `main`。查询失败、返回无效或上游提交不同于当前 Gitlink 时，构建在资源打包前停止；构建不会自动拉取、切换子模块或更新策略文件。审查上游变更后，固定新的 Gitlink，按实际资源变化更新策略／`resourceEpoch`，再重新生成和审计资源。手动单独检查可从仓库根执行：

```sh
python3 tools/lince/check_source.py --check-upstream
```

`prepare_personal_build.sh`、Gradle 的 `validateLinceSource` 以及 CI 和手动发行 workflow 都执行同一检查。这样网络不可用时会明确失败，避免在未确认上游状态下产出旧资源包。

从仓库根使用 Java 17 执行：

```sh
git submodule update --init native/rime-prelude rime/rime-lince
./prepare_personal_build.sh
./gradlew -PbuildABI=arm64-v8a :app:assembleFxDebug
python3 tools/lince/bundle.py audit app/build/outputs/apk/fx/debug/*.apk
python3 tools/verify-direct-rime-apk.py app/build/outputs/apk/fx/debug/*.apk
python3 tools/audit-direct-rime-link.py app/build/outputs/apk/fx/debug/*.apk --build-root app/.cxx --prebuilt native/rime-sdk
```

Windows 使用 `gradlew.bat` 和 Python 3；无 Bash 时，初始化两个子模块后运行 `gradlew.bat prepareRimeSdk`，再执行构建与审计命令。SDK 下载由 Java 完成，不要求 Python，资源生成与审计仍需要 Python。归档缓存在 `GRADLE_USER_HOME/caches/rime-sdk/<sha256>.zip`；首次在线准备成功后才可用 `--offline`。缓存缺失、摘要不符或源码版本错误均失败；解包内容被修改时 Gradle 从已验证归档恢复，不手改生成物绕过校验。

SDK 提供四 ABI 的 librime、Lua／octagram／predict、依赖静态库、公共头、OpenCC 数据、许可及来源清单。带日志 facade 的 SDK 仍可能附带兼容 `libspdlog.a`；Boost 用于构建引擎。原生源码、固定依赖、回归与发包步骤见锁定 librime 提交内的 `downstream/android/README.zh-CN.md`，对应声明位置及来源义务见 [许可总览](../CREDITS.zh-CN.md)。当前构建不使用旧 prebuilder／prebuilt checkout；历史性能比较须读取各历史版本自己的 Gitlink。

## 安装与首次初始化

applicationId 为 `io.github.lipiston.rimelince`，Debug 为 `io.github.lipiston.rimelince.debug`，与中州鹅数据独立。启用并选中“猞猁拼音”后，首次解锁会为新的空白内部默认 profile 离线安装、部署内置方案。准备状态及失败原因保留在面板／日志，可经通用引擎设置重新部署。

设备安装前核对包名、签名、目标及数据影响；升级保留个人数据，不用卸载或清数据处理问题。四方案输入、升级保护及界面验收见 [手测清单](../testing/MANUAL_TEST.zh-CN.md)，当前发行条件见 [规则总表](../RULES.zh-CN.md#许可签名与发行)与[许可审计](../LICENSE_AUDIT.zh-CN.md)。

## 资源与 JVM 验证

从仓库根执行，按实际改动选择测试类：

```sh
python3 -m unittest discover -s tools/lince -p 'test_*.py' -v
./gradlew -PbuildABI=arm64-v8a :app:testFxDebugUnitTest --tests '*LinceBundleInstallerTest' --tests '*DirectRimeEngineOperationsTest' --tests '*DirectRimeConfigTest'
python3 tools/check-junit-results.py
```

其他改动的最低验证见 [规则总表](../RULES.zh-CN.md#构建与最低验证)。实际 CI 范围以 [ci.yml](../../.github/workflows/ci.yml) 为准；手动发行准备另见 [release-prepare.yml](../../.github/workflows/release-prepare.yml)。测试结果注明日期与适用版本，不以旧报告代表本次通过。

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
