# 对应源码与交付说明

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [许可总览](../CREDITS.zh-CN.md) · [发行规则](../RULES.zh-CN.md#许可签名与发行)

本应用从中州鹅及 Fcitx5 Android 衍生，Android 前端修改由 [LIPiston](https://github.com/LIPiston) 维护，沿用 [LGPL-2.1-or-later](../../LICENSE)。输入方案及第三方组件遵循各自条款。原作者仓库提供上游来源，不能代替本次 Android 修改及实际构建的对应源码。

本次 Android 修改源码公开发布在 [LIPiston/rime-lince-android](https://github.com/LIPiston/rime-lince-android)。请从该仓库取得与 APK 关于页显示的 `Build Git Hash` 对应的 `main` 提交；提交号不能单独替代展开的子模块、SDK 原生源码、构建输入和其他对应材料。仓库地址是源码获取入口，不表示所有许可证义务已经自动完成。

## 如何取得和核对本次来源

当前内置 SDK 固定为 [LIPiston/librime 的 android-sdk-20270102-1](https://github.com/LIPiston/librime/releases/tag/android-sdk-20270102-1)，源码提交 `a8159a3abe5242fa28daaf99a108322b5c2f966e`，上游 librime 1.19.2 提交 `4e056fe1ee3bf55b92c53835f661919c499e98c2`；ZIP 摘要及四 ABI 列表见 [SDK 锁](../../native/rime-sdk.lock.json)。该 SDK 继承 [SandyYuR/librime](https://github.com/SandyYuR/librime) 的 Android 适配；实际原生组件来源仍须核对配套 `source-manifest.json` 与来源材料。

请从提供 APK 的同一发行渠道取得与该 APK 配套的来源材料，至少核对版本、Android 基线提交、未提交修改清单、资源／SDK 固定提交及 APK 和源码包 SHA-256。关于页显示版本与构建提交；提交号本身不能标识未提交改动。

需要的材料包括 Android 工作树与展开的实际资源快照、固定预设子模块、SDK 原生源码和补丁、构建输入与说明、实际随包 Maven 等组件的对应来源，以及按最终组合核实的安装／替换或重链接材料。Android 归档器本身不包含 Maven source JAR；发行准备另行调用 `:app:exportReleaseSources`，按实际 Release runtime 与 desugaring 组件收集可取得的 source JAR，记录二进制及源码 SHA-256，随 `maven-sources.tar.gz` 提供。未取得的组件列入 `source-coverage.json`，不以任务成功推定材料完整。本地本轮取得136／138项，缺少 desugaring 主库及配置包；其固定源码线索见 [desugaring 声明](desugar/NOTICE.md)。PSL 的源形式核验及最终安装／替换或重链接材料仍须按实际版本处理。

Android 来源归档依据 `rime/bundle-policy.json` 的 `excludedFiles` 省略未随 APK 使用的搜狗热词 `cn_dicts/hotwords.dict.yaml`；`SOURCE_ARCHIVE.json` 中该子模块的 `omittedFiles` 记录原始文件路径、大小、SHA-256 及省略原因。归档不是固定子模块的完整镜像，其余展开文件仍按清单逐项核对。主词典保留资源源码原字节，资源生成器仅在副本仍有旧导入时移除它，因此从配套来源包重建不需要取回该词库。

自动发行的 `resource-selection.json` 记录资源基线、实际提交与派生序号，`SOURCE_ARCHIVE.json` 同时保存该选择和构建 checkout 的调整；只检出 Android 标签不能还原自动更新后的资源，须使用配套源码包或同一快照。

归集工具为 [Android 来源归档器](../../tools/lince/source_archive.py)、[SDK 原生来源收集器](../../tools/lince/collect_native_sources.py)及 [发行归档工具](../../tools/release.py)，构建入口见[构建说明](../native/README.md)，自动流程见[发行说明](../RELEASING.zh-CN.md)。从发行仓库取得源码后，应按该次 APK 和材料重新核对版本、固定子模块、清单和 hash。

## 包内链接

许可页中的本地许可链接在 APK 内离线打开。只存在于源码树的文件链接会显示它在对应源码包中的路径；这是文件定位信息，不表示 APK 内含该源码，也不表示已有可访问的下载地址。外部网站链接需要浏览器与网络；章节链接目前打开目标文档全文。

第三方原始 LICENSE／NOTICE／COPYING 文件保持原字节。仅本项目自维护声明的生成副本调整相对链接，映射与摘要记录在 `assets/bundled/project-licenses/link-manifest.json`，不改写固定子模块或第三方许可正文。
