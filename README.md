# 猞猁拼音 Android

<img src="branding/lince-icon.png" alt="猞猁拼音，Gemini 生成图标" width="96" height="96">

基于[中州鹅](https://github.com/SandyYuR/Zhongzhou-Goose)的独立 Android 输入法，保留 Fcitx5 Android 前端，直接调用内置 librime。固定的 [LIPiston/rime-lince](https://github.com/LIPiston/rime-lince) 子模块随构建纳入 APK，首次解锁后为新的默认 profile 离线安装、部署；日常中文输入无需下载方案。

首版菜单为全拼 `lince`（默认）及自然码、智能 ABC、微软、搜狗、小鹤、紫光、拼音加加七种双拼。英文混输与部件拆字作为依赖。排除 CyIME 九键和 14 键方案。八方案的真实设备输入仍待验收，当前本地结果见 [IMPLEMENTATION_STATUS.zh-CN.md](IMPLEMENTATION_STATUS.zh-CN.md)。

目前只有本地实施仓库，尚无正式下载或 Android 发行仓库。**完整资源包的公开分发许可尚未解决。** 详见[发行检查单](RELEASE_CHECKLIST.zh-CN.md)，请勿把本地验证包当成已获发行许可的版本。

## 本地构建

Java 17、SDK 36、NDK `28.0.13004108`、CMake `3.31.6`。Gradle、AGP、Kotlin、KSP 和 SDK 都按仓库固定版本，首次准备需要网络，随后可使用已验证缓存。

```sh
git submodule update --init native/rime-prelude rime/rime-lince
./prepare_personal_build.sh
./gradlew -PbuildABI=arm64-v8a :app:assembleFxDebug
python3 tools/lince/bundle.py audit app/build/outputs/apk/fx/debug/*.apk
python3 tools/verify-direct-rime-apk.py app/build/outputs/apk/fx/debug/*.apk
python3 tools/audit-direct-rime-link.py app/build/outputs/apk/fx/debug/*.apk --build-root app/.cxx --prebuilt native/rime-sdk
```

Windows 使用 `gradlew.bat` 和 Python 3；无 Bash 时初始化两个子模块后运行 `gradlew.bat prepareRimeSdk`。非空 `BUILD_ABI` 环境变量优先于 `-PbuildABI`。输出在 `app/build/outputs/apk/fx/`。Release 未提供自己的签名密钥时为 unsigned。

applicationId 为 `io.github.lipiston.rimelince`，Debug 为 `io.github.lipiston.rimelince.debug`，与中州鹅数据独立。启用并选中“猞猁拼音”后，首次部署显示准备提示，失败原因保留在面板／日志，可经通用引擎设置重新部署。请先用专用测试设备验证，保留已有输入法及备份。

## 资源和个人数据

`rime/rime-lince` 的 Gitlink 是唯一资源版本依据，构建不追踪远端最新分支。Android 覆盖只写入 `app/build/generated/lince-assets/`。资源选择、许可分类在 `rime/bundle-policy.json`，逐文件 SHA-256、字节数、来源及策略记录于 APK 的 `assets/bundled/rime-lince/manifest.json`。

安装与升级由现有引擎 owner 串行执行，停止 native 后才改 profile。仅空的内部默认 profile 自动补种；已有第三方、外部目录和 Direct Boot 临时 profile 不混入资源。管理状态按真实目录绑定，放在 Rime 扫描目录之外。升级比较旧 hash，保留个人修改、删除状态、短语、userdb、模型、统计和 sync；冲突发行副本放在配置元数据下。资源内容改变时维护者必须递增 `resourceEpoch`，旧 APK 拒绝自动降级资源。

事务保存受影响旧资源、部署缓存与 native 标识；部署可用性检查通过才提交版本。失败先关闭引擎再恢复，已有版本可回退；无法关闭时保留日志供下次启动恢复。目录改名／迁移后的非空 profile 采取保守策略，不重新自动接管，见发行检查单。

保留通用导入、备份、恢复、配色主题编辑和重新部署。“中州韵引擎设置”“中州韵方案更新”位于高级设置最底部的“中州韵设置”组，组名下说明自行导入方案的兼容性限制。快捷符号滑动方向独立于键面符号位置，新安装默认下滑；可选上滑、双向或禁用，布局明确设置的上下滑动作保留物理方向。JS 插件、QuickJS、图标主题和 Foxy 专用功能已删除；键盘功能图标统一使用内置默认资源。原生布局助手与外部 Android 语音服务保留，联网功能仍需各自授权及账号。首版禁用万象专用管理，排除待核许可的额外皮肤、字体与布局。应用自动更新入口在独立 Android 发行仓库建立前关闭。

新安装工具栏默认为撤销、重做、文本编辑、剪贴板，均匀分布；状态区默认为主题、浮动键盘、单手键盘、重新载入配置。“输入法设置”默认隐藏，可在工具栏自定义中添加到顶行或状态区、排序、编辑图标及移除。升级保留用户已保存的按钮顺序。新增用户提供的 `MonetDark#ffccbdff` 配色，可在主题列表选择和编辑，不自动切换当前皮肤。随机主题生成、评分、按钮和唤起换肤功能已移除；旧版最后一套随机配色在解锁后保留为普通自定义主题，已有同名文件不覆盖，删除后不重建。

“关于”放大应用图标，展示作者和独立致谢组；猞猁、雾凇源码分行。输入引擎入口指向 librime 源码仓库，并注明点击去向；隐私政策维护中，暂时指向猞猁仓库。旧使用手册和常见问题入口已移除。

内置八方案不再显示上游 SDK 的额外拼音／编码选择侧栏，避免展开候选时出现可选的 `ni’hao`；正常预编辑分隔、候选与 `uU` 反查保留，导入的第三方方案仍可使用其合法侧栏。

“数据备份与词库同步 → 用户词库同步 → userdb.txt导入”可单独导入 Rime 同步生成的 `*.userdb.txt` 快照。选择文件后确认词库名、文件词条数和目标工作目录，再点击“导入词库”；Rime 按快照内的词库名合并同名词库的词条与学习记录。文件须与使用的输入方案匹配，不支持将导出的 TSV 词表当作同步快照。选择文件后若切换了工作目录，需要重新选择；导入期间沿用引擎维护门控并在完成后恢复当前输入会话。

符号／表情／颜文字恢复 Fcitx5 Android 的顶部分组、横向分页和底部按键。单手手柄点按换边、拖动调宽、长按恢复全宽，取消或多指中断不保存未完成尺寸；宽度按当前窗口计算，保留横竖屏偏好。输入统计页与猞猁 `uvv` 共用最近30天数据，支持方案和今日／近三天／近30天筛选；没有 Android 独立采集器。生成副本提供按需只读接口和敏感输入保护，资源序号为 `resourceEpoch=3`，不修改子模块。外观分组可继续自定义键盘配色、字体与按键样式。退格键只保留点击／长按连删及横向滑删，移除长按后上滑清空手势。手测步骤见 [MANUAL_TEST.zh-CN.md](rime/android/MANUAL_TEST.zh-CN.md)。

## 验证与维护

```sh
python3 -m unittest discover -s tools/lince -p 'test_*.py' -v
./gradlew -PbuildABI=arm64-v8a :app:testFxDebugUnitTest --tests '*LinceBundleInstallerTest' --tests '*DirectRimeEngineOperationsTest' --tests '*DirectRimeConfigTest'
python3 tools/check-junit-results.py
```

CI 初始化固定子模块，运行资源／JVM／native 契约、ARM64 Debug 和 APK／链接门禁。普通 CI 不注入签名密钥、不上传 APK。手动 `Prepare Lince release` 先执行许可门禁，之后才构建签名包并归档供审查；当前许可门禁会明确失败，不创建 Release。尚未授权或实际触发远端 CI。

开发前读 [AGENTS.md](AGENTS.md)、[任务书](IMPLEMENTATION_PLAN.zh-CN.md)，UI 改动再读 [DESIGN.md](DESIGN.md)。上游[维护手册](https://sandyyur.github.io/Zhongzhou-Goose/maintainer/DIRECT_RIME_MAINTAINER_GUIDE_zh-CN)仅作架构参考，本项目的功能与验证记录以当前源码和状态文件为准。

## 来源与许可

保留中州鹅、[Fcitx5 Android](https://github.com/fcitx5-android/fcitx5-android)、[fxliang](https://github.com/fxliang/fcitx5-android)、librime、OpenCC、猞猁和雾凇的来源及版权。Android 前端见 [LICENSE](LICENSE)；猞猁主体 GPL-3.0-only，词库、Lua 数据及组件分别遵循自己的声明。SDK 的 octagram 实际锁定版本为 BSD-3-Clause，已按附带 LICENSE 修正元数据。

应用图标由 **Gemini 生成**，由用户提供原图并适配 Android 图标。原图与适配说明见 [branding/NOTICE.md](branding/NOTICE.md)。

萌娘、Minecraft、香港天文台数据有明确限制，Google 英文语料与搜狗热词再分发范围待核实。免费不能自动解决这些条件。完整本地资源未静默裁词，发行门禁据实际包清单阻止外部分发。源码归档、签名与设备验收步骤见[发行检查单](RELEASE_CHECKLIST.zh-CN.md)。
