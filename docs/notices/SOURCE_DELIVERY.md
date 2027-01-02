# 对应源码与交付说明

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [许可总览](../CREDITS.zh-CN.md) · [发行规则](../RULES.zh-CN.md#许可签名与发行)

本应用从中州鹅及 Fcitx5 Android 衍生，Android 前端修改由 [LIPiston](https://github.com/LIPiston) 维护，沿用 [LGPL-2.1-or-later](../../LICENSE)。输入方案及第三方组件遵循各自条款。原作者仓库提供上游来源，不能代替本次 Android 修改及实际构建的对应源码。

本次 Android 修改源码公开发布在 [LIPiston/rime-lince-android](https://github.com/LIPiston/rime-lince-android)。请从该仓库取得与 APK 关于页显示的 `Build Git Hash` 对应的 `main` 提交；提交号不能单独替代展开的子模块、SDK 原生源码、构建输入和其他对应材料。仓库地址是源码获取入口，不表示所有许可证义务已经自动完成。

## 如何取得和核对本次来源

当前内置 SDK 固定为 [LIPiston/librime 的 android-sdk-20270102-1](https://github.com/LIPiston/librime/releases/tag/android-sdk-20270102-1)，源码提交 `a8159a3abe5242fa28daaf99a108322b5c2f966e`，上游 librime 1.19.2 提交 `4e056fe1ee3bf55b92c53835f661919c499e98c2`；ZIP 摘要及四 ABI 列表见 [SDK 锁](../../native/rime-sdk.lock.json)。该 SDK 继承 [SandyYuR/librime](https://github.com/SandyYuR/librime) 的 Android 适配；实际原生组件来源仍须核对配套 `source-manifest.json` 与来源材料。

请从提供 APK 的同一发行渠道取得与该 APK 配套的来源材料，至少核对版本、Android 基线提交、未提交修改清单、资源／SDK 固定提交及 APK 和源码包 SHA-256。关于页显示版本与构建提交；提交号本身不能标识未提交改动。

需要的材料包括 Android 工作树与展开的实际资源快照、固定预设子模块、SDK 原生源码和补丁、构建输入与说明、实际随包 Maven 组件的对应来源，以及适用的安装／替换或重链接材料。发行来源不能用一个源码网址或“已收集”标记替代。

## 自动归集与拒绝条件

这些步骤只在 Actions 发行准备中运行；普通离线 Debug 不执行这些来源任务、不下载来源归档。禁止在本地执行 `exportReleaseSources` 或其他直接／间接 Release 任务。

- `:app:exportReleaseSources` 从实际 Release runtime 与 coreLibraryDesugaring 解析结果逐组件复制二进制、发布的 source JAR 与 POM，记录完整坐标和 SHA-256；源 JAR 缺失不会伪造替代品。
- [Maven 来源校验器](../../tools/source_delivery.py)补收下表固定上游归档，验证实际 ZIP／TAR 内容、源 JAR 与 POM 的组件／版本、二进制和源码摘要。无代码的 AndroidX 兼容 source JAR 仅在对应二进制也不含 class 时接受。MPL 原文、离线 PSL 转换／验证脚本同时归档。
- APK 的 `bundled/maven-licenses/runtime-components.json` 记录该次实际解析的全部 Maven／desugaring 二进制坐标与摘要（配置包也在内）。`tools/release.py finalize` 及最终 `verify` 都重新打开三份来源归档和 APK，逐项比较组件集合、版本、摘要、Android 提交、资源快照及全部 ABI 的锁定 SDK 清单；漏组件、空包、错件、仅更新自报清单均不能通过。
- Android 主仓文件与标签的 Git blob 对照，唯一构建调整是冻结资源的 Gitlink／resourceEpoch；展开子模块用原始 commit 对象及重算的 Git tree／blob 校验。原生来源绑定已校验 SDK ZIP 的 manifest、每 ABI source-manifest、源码锁、补丁及所有依赖归档；原始许可逐文件匹配该 SDK manifest。
- `source-coverage.json` 由实际通过验证的归档生成并绑定摘要；缺件直接失败，不输出可发行的“部分通过”清单。签名 APK job 依赖来源 job 通过，publish 再做相同内容验收。

| 组件 | 随 `maven-sources.tar.gz` 提供的对应形式与证据 |
| --- | --- |
| 其他实际 Maven runtime 组件 | 同一解析坐标的官方 `sources` classifier JAR、POM、实际二进制及逐文件摘要；不将第三方代码归属为本仓自有 |
| `com.android.tools:desugar_jdk_libs:2.1.5` | [上游提交 `73170c345e6a762fc6a1f0301bb15218850023ef`](https://github.com/google/desugar_jdk_libs/tree/73170c345e6a762fc6a1f0301bb15218850023ef)的完整源码、构建脚本及三份原始许可，归档 SHA-256 `4cd2faa88ecb2450522fd4f0dcd11d6df878d7197b2276fb35532c50267f7a64`；版本文件明确为 2.1.5，二进制／POM 摘要锁定于校验器；尚未声称逐字节重建 Google JAR |
| `com.android.tools:desugar_jdk_libs_configuration:2.1.5` | 固定 R8 提交 [`c331a820ddae7dea41f41a04375b784486d0f705`](https://r8.googlesource.com/r8/+/c331a820ddae7dea41f41a04375b784486d0f705) 的完整源归档（全树内容清单 SHA-256 `470929eb784cffc2acc63a49f42bd524fd75a23b401f063a63f7703ef945e5f7`；Gitiles tar 容器字节因时间戳／压缩不固定，按内容清单固定）、提交键配置归档 `aa367fea30dbb3ce2902399528997d2fedc1e505897aee506a092108bcc1615f`（内含与 Maven 完全相同的 JAR `7bc9051b3a1ec19806311dcb6aa9b9ba7ef9c22caa6f4810da55bde285fb7770` 与 POM `b2099735b93905d6f01b52e136d1364280cd6a72c6e7ea3be274a6c67703f2b4`）、转换归档 `d11d01adfb9852a3700dc9dfccf2414e06f4fe93407e138d74e0f0c7780e7615`（内含 `library_desugar_conversions.jar` `39c0b63eb271bfdb4d252fb0e5957b6ee5cc7822e39dd87ba30877e0637d34ca`，29 个 class 与配置包逐字节相同）、实现归档 `0f53560ac4d410f200c77bfa0adb881ac2171c4b5324e8355d43a49ed18fe17b`（`desugar_jdk_libs_hash=73170c345e6a762fc6a1f0301bb15218850023ef`）、Android 33／34 归档及 R8 release JAR `3f32e322d723c65e17b06e948d8c855c14e4939a2112e1e6c71b9fda128e7c87`（内嵌 `version.sha=c331a820ddae7dea41f41a04375b784486d0f705`）。配置包 33 个文件逐一固定：29 个 class 对应 `src/library_desugar/java/java/**` 的 17 个源文件，4 个资源为 LICENSE、`desugar.json` `b7710e2d17b8a93c7d95fd4754a305b98e3d1e93ccfedc3f2445f17303e80290` 与两份 lint 文件；两份 lint 已逐字节复现。`desugar.json` 的 R8 并行输出存在前缀别名与 `amend_library_method` 顺序差异，不声称逐字节重建，已证明规范语义等价。POM／LICENSE 为 BSD-3-Clause；不把 JSON 命名为 source JAR 或作豁免 |
| OkHttp 4.12.0 内的 PSL | [固定完整上游归档](https://github.com/square/okhttp/tree/4984568367caaf359b82c452bd28b5e192824d1c)，含 MPL 文本输入、原始 Java 转换器、生成资源及 NOTICE。校验实际 JAR 资源／NOTICE 与上游字节相同，并从输入重算解压后的规则／例外二进制载荷；gzip 头／压缩器差异不冒充内容差异。路径、摘要与离线命令见 [PSL 声明](okhttp/NOTICE.md) |

本轮本地已用真实缓存的 138 个组件验证：136 份发布 source JAR、主库上游源码及配置包固定 R8 来源均可用，全部组件具备对应来源形式。配置包按上述 29 个 class／4 个资源及固定生成输入验证，`desugar.json` 的非逐字节重建限制不冒充逐字节复现；两份 lint 文件已逐字节复现。主库／配置包／PSL／原生材料的正向核查不等于已完成签名发行；未触发 Actions，也没有本地 Release、四 ABI 重建或安装验收。

## LGPL 替换、重编译和重链接

前端及修改沿用 LGPL-2.1-or-later；共享预设、ClearURLs、rime-stroke 和资源 Credits 列出的英语方案／八股文／脚本等保留各自 LGPLv3 声明。SDK 中 Marisa 选择 BSD-2-Clause，不能将其双许可误解为本组合额外选用了 LGPL。完整组件归属见 [CREDITS](../CREDITS.zh-CN.md)，GPL 方案和各第三方条款独立保留。

`native-sources.tar.gz` 实际提供固定 librime 及 10 个依赖的完整源码归档、源码锁、下游构建器／补丁、全部 ABI 来源、原始许可、`REBUILD.md` 和可执行的 `REBUILD_NATIVE.py`。脚本的 `prepare` 验证递归 SHA256SUMS，展开所交付源码、预填依赖缓存，在接收者独立工作目录创建本地 Git 基线；该基线不冒称上游 commit。`build` 使用原始下游 `--development` 快照及 `package.py --development-output` 生成可替换 SDK。Android 归档包含 JNI、Gradle wrapper、版本与依赖配置、生成器及展开资源；从源码重编译即可提供新的链接输入，无需维护者的对象文件或签名私钥。

接收者先在新展开的 Android 源码树运行 `python3 -B tools/lince/rebuild_android.py prepare`：验证原包后创建独立 Git／子模块基线，以 `RECIPIENT_SOURCE.json` 保留原始来源与本地基线的区别，并将冻结资源序号恢复为已记录的基线序号。这样修改 LGPL 资源会走正常 Debug 的 dirty-source 路径，Release 仍拒绝该状态，不需删除或禁用摘要检查。随后按归档内 REBUILD.md 安装 Java 17、Python 3.12+、Lua 5.4 和锁定 Android／NDK／CMake 工具，修改组件后通过 `-PlocalRimeSdkDir=/absolute/path/to/replacement-sdk` 构建 Debug 并重链接。Debug 使用接收者自己的本地证书；REBUILD.md 另给出自建 keystore、重签已构建 APK 与验证签名的可执行命令。独立非 Debug 发行由接收者维护其 fork 自己的 SDK／源码／版本绑定和 Actions 签名身份，不能禁用检查或冒充原发行。不同证书不能覆盖原签名安装；这不限制接收者自行签名的能力。标准系统工具和构建工具依赖按交付的锁定版本及仓库地址取得；此交付不声称包含整个 Android 工具链的离线镜像。

原生来源归集和归档验收已本地运行；接收者脚本的真实编译、全部 ABI／签名／安装路径尚待 CI 或接收者实际验收。配置包来源已按固定 R8 提交与生成输入验证，不再作为缺件阻断；`desugar.json` 非逐字节重建限制见上。

Android 来源归档依据 `rime/bundle-policy.json` 的 `excludedFiles` 省略未随 APK 使用的搜狗热词 `cn_dicts/hotwords.dict.yaml`；`SOURCE_ARCHIVE.json` 中该子模块的 `omittedFiles` 记录原始文件路径、大小、SHA-256 及省略原因。归档不是固定子模块的完整镜像，其余展开文件仍按清单逐项核对。主词典保留资源源码原字节，资源生成器仅在副本仍有旧导入时移除它，因此从配套来源包重建不需要取回该词库。

自动发行的 `resource-selection.json` 记录资源基线、实际提交与派生序号，`SOURCE_ARCHIVE.json` 同时保存该选择和构建 checkout 的调整；只检出 Android 标签不能还原自动更新后的资源，须使用配套源码包或同一快照。

归集工具为 [Android 来源归档器](../../tools/lince/source_archive.py)、[SDK 原生来源收集器](../../tools/lince/collect_native_sources.py)、[Maven 来源校验器](../../tools/source_delivery.py)及 [发行归档工具](../../tools/release.py)，构建入口见[构建说明](../native/README.md)，自动流程见[发行说明](../RELEASING.zh-CN.md)。从发行仓库取得源码后，应按该次 APK 和材料重新核对版本、固定子模块、清单和 hash。

## 包内链接

许可页中的本地许可链接在 APK 内离线打开。只存在于源码树的文件链接会显示它在对应源码包中的路径；这是文件定位信息，不表示 APK 内含该源码，也不表示已有可访问的下载地址。外部网站链接需要浏览器与网络；章节链接目前打开目标文档全文。

第三方原始 LICENSE／NOTICE／COPYING 文件保持原字节。仅本项目自维护声明的生成副本调整相对链接，映射与摘要记录在 `assets/bundled/project-licenses/link-manifest.json`，不改写固定子模块或第三方许可正文。
