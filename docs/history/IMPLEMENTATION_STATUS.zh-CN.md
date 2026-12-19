# 猞猁拼音 Android 实施状态

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [手测清单](../testing/MANUAL_TEST.zh-CN.md) · [整理记录](REPOSITORY_CLEANUP.zh-CN.md)

本文件按日期保存每轮源码、产物和实际验证，旧结果不代表当前 HEAD。当前功能见 [README.md](../../README.md)，规则和全部文档见 [规则总表](../RULES.zh-CN.md)／[文档索引](../DOCUMENTATION.zh-CN.md)，许可及设备待办见 [发行检查单](../RELEASE_CHECKLIST.zh-CN.md)。报告内的临时脚本、绝对路径和旧 APK 仅为当轮证据入口，不是通用构建前提。2026-12-19 的文档与本地分支整理单独记录于 [整理记录](REPOSITORY_CLEANUP.zh-CN.md)，没有重用下列测试数作为本轮结果。

## 2026-12-19：合入 feat/userdb-importer（0.1.5-dev）

按用户授权，将 `feat/userdb-importer` 的独立提交 `cf328c059` 应用到 `main` 的 `5780999d8450dd1329ce8a58273ae3888e9e75cd` 之上，以一条英文前缀提交保持线性历史。三处文档冲突已合并，保留近期工具栏、主题、关于页、候选侧栏和悬浮拖动改动；版本保持 **0.1.5-dev／162（ARM64 Debug）**。未改依赖、工具链、SDK 锁和两个子模块，未操作其他 worktree，未推送或发布。

### 合入内容与数据边界

- “数据备份与词库同步 → 用户词库同步”新增“userdb.txt导入”，位于 WebDAV 前；设置搜索可直达。选择 Rime 同步快照后展示词库、词条数和工作目录，确认后才合并，旋转保留当前选择。
- 文件先有界复制到私有缓存，限制128MiB／单行64Ki字符，严格检查UTF-8、元数据、词条和词库名称，拒绝导出的TSV、空词库与路径名称。导入前重新检查文件和选定的profile／真实目录，防止切换工作目录后导入到新目标。
- 使用既有唯一 native owner 与维护协调器；JNI 调用 librime levers 的 `restore_user_dict`。释放会话和Lua持有的数据库后合并，恢复当前输入绑定，旧输入票据保持失效。Android 不直接打开运行中的LevelDB，不删除数据库或LOCK。
- 进入原生合并后等待其返回，**不提供中途取消或整库回滚**；合并规则沿用Rime。操作结束清理私有暂存，备份／恢复和Direct Boot边界保持。真实存储耗尽、进程被杀及设备输入仍须手测。
- README与手测清单已同步。下方来源分支的0.1.3模拟器记录仅为历史证据，没有计入本次合入后的设备验证。

### 本次实际验证

证据目录：`build/lince-userdb-merge/evidence/`。沿用Java17、ARM64、单worker、Kotlin in-process；最终构建用本地init脚本按类隔离测试，将Java临时目录放到 `build/lince-userdb-merge/tmp/`。

| 检查 | 结果与证据 |
| --- | --- |
| 目标JVM | **6类100项通过，失败／错误／跳过均0**。覆盖快照校验／清理、维护门控与恢复、协调器、设置导航／关于页、工具栏配置和保存重开。`final-junit.zip`、`test-summary.json`、`junit-check.log` |
| ARM64构建 | `:app:assembleFxDebug`、`:app:assembleFxDebugAndroidTest` 均通过；最终Gradle执行5分33秒。AndroidTest仅编译，未在设备执行。`build-and-tests.log` |
| 原生契约 | CMake以 `-Wall -Wextra -Werror` 构建；CTest **3/3通过**，包含userdb释放／恢复／API兼容以及现有候选、统计、笔画契约。使用fake API，不替代真实SDK输入。`native-configure.log`、`native-build.log`、`native-tests.log` |
| APK资源与链接 | 资源清单、DEX／native白名单、16KiB对齐、链接输入与实际APK匹配审计均通过；仍为72项、67,031,799字节，资源摘要 `9ab67cb5f1bb45cccb16c312de0b67fe8ceeff2ab6a8f92be511d42bf77daa5b`。`apk-resource-audit.log`、`apk-gate.log`、`apk-link-audit.log` |
| 版本与签名 | 实际包名 `io.github.lipiston.rimelince.debug`、版本0.1.5-dev／162、仅arm64-v8a；v1／v2签名通过，Debug证书SHA-256仍为 `9f3ddb3ab5104cded877b71c189a51f02c27b432199f4dd8d450ebbc2f41fc6f`。`apk-badging.log`、`apk-signature.log` |
| 对应来源 | 展开两个固定子模块后 **1948文件**，包含5个新增导入源文件／测试；独立解包逐文件校验通过，无Git重建并审计72项方案资源，摘要不变。`source-create.log`、`source-roundtrip.log` |
| 公开分发门禁 | 按预期拒绝原五项许可阻塞：`moegirl`、`minecraft`、`hko`、`english-corpus`、`sogou-hotwords`；完整词库未裁剪，未放宽门禁。`apk-distribution-gate.log` |

首轮执行100项测试时有3项工具栏界面用例失败，日志包含Robolectric加载字体与创建测试文件时的 `Disk quota exceeded`。保留 `build-and-tests-initial.log` 和 `initial-junit.zip`；将临时文件放到仓库构建目录并按类隔离后，完整复跑上述100项全部通过，没有修改业务或测试断言规避失败。

### 本地产物与未验证范围

- 手测APK：`app/build/outputs/apk/fx/debug/io.github.lipiston.rimelince-0.1.5-dev-fx-arm64-v8a-debug.apk`，**52,110,877字节**；SHA-256 **`2e7bed2a53931b73e65e6b8b14fc135dbcf0a671ca3360e1e836f5f0cc19b85d`**。
- 对应Android来源：`build/lince-userdb-merge/android-sources.tar.gz`，**32,174,859字节**；SHA-256 **`6f1f42b0e5127024b017cdb374cd00e947cf4ec8d1ecc64e0e576fff6e0f03b0`**。归档记录main基线及实际工作树内容，报告单独保留以免摘要自引用；SDK及依赖来源沿用历史固定材料。
- 摘要另存 `build/lince-userdb-merge/SHA256SUMS`；输入提交、版本、测试与产物元数据见 `evidence/merge-inputs.json`、`artifacts.json`、`audit-exits.json`。
- 合入前的0.1.5 APK已保存在 `build/lince-optional-input-settings/`，其原始hash见下节，避免覆盖历史证据。

本次未连接设备／模拟器，未安装、卸载、清数据或修改个人profile。真实导入、重复导入、候选排序、升级保护、文件提供方和界面／触摸交给用户按 `rime/android/MANUAL_TEST.zh-CN.md` 验收；构建成功不代表设备通过。本次未重跑全量JVM、Release、其他ABI、远端CI或性能采样。公开分发仍有上述五项许可阻塞。

---

## 2026-12-19：输入法设置按钮默认隐藏并支持自定义（0.1.5-dev）

本节为合入词库导入分支前的历史验证，产物已备份。

本节记录基于 `a96b63071c42826d9e1bbeb813176eb1a208965f` 工作树的实现与构建，包含下节已验证的悬浮拖动修复；按用户后续授权，两项改动一并纳入本次本地提交，未推送或发布。应用仍为 **0.1.5-dev／162（ARM64 Debug）**，工具链、SDK、依赖与两个子模块均未变更。

- 移除状态区末尾强制追加的 `input_method_options`，默认顶行和状态区均不显示“输入法设置”。
- 自定义页面的“可用按钮”和两处添加菜单共用既有动作目录，现已开放该按钮；可添加到顶行／状态区、编辑文字或图标、排序、跨区移动、加入文件夹和移除。
- 移除运行时固定按钮过滤和编辑器保留ID限制。配置文件明确保存该按钮时尊重其位置与外观；没有迁移或重置个人布局，移除保存后不会自动补回。点击沿用当前方案设置入口。
- README、手测步骤同步。设备由用户手测，未连接、安装或清理设备。目标JVM覆盖默认隐藏、文件夹首项绑定、真实自定义Activity中的添加／编辑／排序／跨区移动／移除和多次保存重开。既有日夜按钮测试改为先显式配置该按钮，再验证移除，避免依赖已改变的默认布局。

### 验证与产物

本轮证据目录为 `build/lince-optional-input-settings/evidence/`。沿既有Java17、单worker、Kotlin in-process和ARM64配置执行 `:app:testFxDebugUnitTest --tests '*ButtonsLayoutConfigTest' --tests '*ButtonsCustomizerPersistenceTest' :app:assembleFxDebug`，**1分26秒成功**。悬浮拖动的50项测试证据保留在下节，未作为本次按钮测试的执行数。

| 检查 | 结果与证据 |
| --- | --- |
| 目标JVM | **2类14项通过，失败／错误／跳过均0**；Activity测试在API23／35执行，覆盖默认隐藏、添加菜单、编辑确认、排序、跨区移动、移除与保存重开。`build-and-tests.log`、`final-junit.zip`、`test-summary.json`、`junit-check.log` |
| ARM64 Debug | 成功；实际包名 `io.github.lipiston.rimelince.debug`、versionName `0.1.5-dev`、versionCode `162`，仅 `arm64-v8a`。`build-and-tests.log`、`apk-badging.log` |
| APK与链接 | 资源、DEX／native白名单、16KiB对齐、SDK链接审计均通过。方案仍为72项、67,031,799字节，资源摘要 `9ab67cb5f1bb45cccb16c312de0b67fe8ceeff2ab6a8f92be511d42bf77daa5b`。`apk-resource-audit.log`、`apk-gate.log`、`apk-link-audit.log` |
| 签名 | v1／v2验证通过；Debug证书SHA-256仍为 `9f3ddb3ab5104cded877b71c189a51f02c27b432199f4dd8d450ebbc2f41fc6f`。`apk-signature.log` |
| 对应来源 | 展开固定子模块后1943个文件，独立解包逐文件摘要核对通过；无Git重新生成和审计72项资源通过，资源摘要一致。`source-roundtrip.log` |
| 分发门禁 | 按预期拒绝原五项未解决的数据许可：`moegirl`、`minecraft`、`hko`、`english-corpus`、`sogou-hotwords`。`apk-distribution-gate.log` |

- 当时手测APK（合入导入分支前的备份）：`build/lince-optional-input-settings/io.github.lipiston.rimelince-0.1.5-dev-fx-arm64-v8a-debug.apk`，**52,089,887字节**；SHA-256 **`605c633ca2d2ba6f9d1b6b63cdf2691720b1dd56a94b98f93277aed9c6a14666`**。包含本次按钮改动与下节悬浮拖动修复。
- 对应Android来源：`build/lince-optional-input-settings/android-sources.tar.gz`，**32,168,019字节**；SHA-256 **`37fcd2a090ba3a71c1de69d49081c2374d430e4d5e1f6ce0e86f53ebb7906a29`**。报告独立保留以免摘要自引用；SDK及依赖来源沿用历史固定材料。
- 摘要另存 `build/lince-optional-input-settings/SHA256SUMS`，版本与许可门禁状态另见 `evidence/artifacts.json`。

公开分发仍受原五项词库许可核实阻塞；未更改或裁剪词库。真实IME点击／触摸与视觉、覆盖升级、Release、其他ABI、全量JVM、AndroidTest和远端CI未验证。

---

## 2026-12-19：悬浮键盘连续拖动修复（0.1.5-dev）

本节为加入可选按钮之前的构建证据。原APK已另存下述历史目录；当前输出路径由上节新构建使用。

上一批工具栏、主题、候选与关于页改动已按用户授权提交为 `a96b63071`（`feat(app): refine toolbar, themes, candidates and about page`）。本节对应此提交之上的悬浮拖动修复工作树，按用户后续授权与上节按钮改动一并本地提交；未推送或发布，未操作其他 worktree。应用版本递增为 **0.1.5-dev／162（ARM64 Debug）**，工具链、SDK、依赖和两个子模块 Gitlink 保持不变。

### 定位与实现

- `onFloatingWindowShown()`、布局变化及 `onApplyWindowInsets()` 会按帧安排窗口适配。旧回调直接调用 `fitFloatingKeyboardToWindow()`，其中的 `finishFloatingGesture()` 会清除 `floatingGestureActive`。如果回调在拖动开始后执行，第一次位置已经提交，后续 MOVE 则被 `onMove()` 拒绝，与“移动一小段后停住，再次拖动还能移动”一致。
- 挂到 Activity 窗口的真实 `InputView` 回归在旧生产代码上复现此问题：Android 9／15 两环境都在“排队适配不能终止拖动”处失败；见 `build/lince-floating-drag/evidence/baseline-regression.log`、`baseline-junit.zip`。不以未附着窗口的早期测试代替该证据。
- 修复后，回调遇到拖动／缩放中的手势时只登记待适配请求；UP／CANCEL 刷入最终几何并完成既有保存后，再安排一次适配。正常平移仍只按帧提交 translation，不重建键盘或刷新工具栏。隐藏、切回停靠和 detach 会清除待适配状态，防止旧回调残留。
- 手测入口与覆盖安装说明更新到 `rime/android/MANUAL_TEST.zh-CN.md`，重点包括初次显示即拖动、长距离与反向拖动、缩放、窗口变化、取消／隐藏和重新显示。

### 本轮验证与产物

证据目录：`build/lince-floating-drag/evidence/`。

| 检查 | 结果与证据 |
| --- | --- |
| 修复前回归 | 旧生产代码下，两项测试均在延迟适配终止手势处失败；分别为 API28、35。`baseline-regression.log`、`baseline-junit.zip` |
| 修复后目标 JVM | **3类、50项通过，失败／错误／跳过均0**。真实窗口附着后的多帧拖动与反向、延迟适配、缩放取消和隐藏清理通过；另保留原有移动、尺寸、重置及控件契约。`build-and-tests.log`、`final-junit.zip`、`test-summary.json`、`junit-check.log` |
| ARM64 Debug | `:app:assembleFxDebug` 通过；实际包名 `io.github.lipiston.rimelince.debug`、versionName `0.1.5-dev`、versionCode `162`，仅 `arm64-v8a`。`build-and-tests.log`、`apk-badging.log` |
| APK资源与链接 | `bundle.py audit`、`verify-direct-rime-apk.py`、`audit-direct-rime-link.py` 均通过，含72项方案资源、DEX／native白名单与16KiB对齐；native摘要与上一包一致。MonetDark摘要保持用户提供的原始值。`apk-resource-audit.log`、`apk-gate.log`、`apk-link-audit.log` |
| 签名 | v1／v2验证通过，Debug证书SHA-256仍为 `9f3ddb3ab5104cded877b71c189a51f02c27b432199f4dd8d450ebbc2f41fc6f`。`apk-signature.log` |
| 分发门禁 | 本次APK仍按预期报告原五项数据许可阻塞，未绕过。`apk-distribution-gate.log` |
| 对应来源 | **1943文件**，独立解包逐项摘要核对通过；展开固定子模块后，无Git重建72项方案资源并审计通过，资源摘要仍为 `9ab67cb5f1bb45cccb16c312de0b67fe8ceeff2ab6a8f92be511d42bf77daa5b`。`source-roundtrip.log` |

- 当时手测APK：`build/lince-floating-drag/io.github.lipiston.rimelince-0.1.5-dev-fx-arm64-v8a-debug.apk`，**52,090,132字节**；SHA-256 **`05b684f6e292cb224c151d9204c3613a54c14a5136b06afd134f407dd9a3533c`**。
- 对应 Android 来源归档：`build/lince-floating-drag/android-sources.tar.gz`，**32,167,294字节**，SHA-256 **`a257845ceed769bd5844f8fd724e36984be160355c432b21a6f131a3d7306eb0`**。状态报告单独保留以免摘要自引用；未改SDK，对应来源沿用历史材料。
- 摘要集中保存在 `build/lince-floating-drag/SHA256SUMS`，版本、ABI和许可门禁状态见 `evidence/artifacts.json`。

构建沿既有 Java17、ARM64、单worker及Kotlin in-process配置。最初的测试触摸未超过系统slop，随后补足触摸距离；进一步发现早期用例未附着窗口，已替换为实际附着的 `InputView`。以上“修复前／后”只采用附着窗口后的最终回归证据，没有把早期44项结果当成本次最终验收。

设备由用户手动测试。本轮未连接设备／模拟器，未安装、卸载、清数据或修改个人配置。Robolectric 窗口回归不代替真实 IME 触摸验收；Release、其他 ABI、全量 JVM、AndroidTest 与远端 CI 未验证，未修改JNI或重跑原生契约测试。完整词库未裁剪，原五项公开分发许可阻塞仍适用，见下方历史记录。

---

## 2026-12-19：工具栏、主题清理、候选侧栏与关于页

以下为已提交 `a96b63071` 的0.1.4历史构建记录；其中“本轮／当前／未提交”指当时状态。旧APK另存 `build/lince-toolbar-theme-cleanup/io.github.lipiston.rimelince-0.1.4-dev-fx-arm64-v8a-debug.apk`，避免后续构建清理输出目录后丢失历史产物。

当时版本 **0.1.4-dev／152（ARM64 Debug）**。本轮基于 `6531bc1cfa08278b0f46cdffc9834e1f1ca808f0` 加未提交工作树修改；尚未提交、推送、建立远端或发布。本轮未操作其他 worktree，两个固定子模块保持原 Gitlink。使用既有 Java17、Gradle／Kotlin／AGP／SDK／NDK，仅递增应用版本；资源序号保持3。

### 实际修改

- 去掉 Debug 启动器图标蓝点，与正式图标共用用户提供的 Gemini 图案；仍保留 `.debug` 包名和兼容资源名。原图与 README 的 Gemini 来源声明保留。
- 新默认工具栏为“撤销、重做、文本编辑、剪贴板”，按现有均分规则排列；状态区为“主题、浮动键盘、单手键盘、重新载入配置”，原自动追加的输入法选项继续保留。不会覆盖已保存的个人按钮顺序。
- 内置八个 schema 不再发布 SDK 提供的额外拼音／编码 tab，包含 source0 的音节和 source1 的词典编码。上轮只过滤 source1，仍可能露出可选 `ni’hao`。SDK 的 `get_input_tabs` 是本次定位到的扩展来源；拆字表 `radical_pinyin.dict.yaml:16087` 也有 `𱙜 ni'hao 1`，collector 绕过 translator tag 会误收。未证实这是万象 Lua 在修改候选，因此没有按“万象”名称删除共用事务或配置类。正常预编辑分隔、普通候选与 `uU` 反查保留；第三方方案的有效侧栏保留。内置方案的 `uU` 也不再显示额外侧栏，通过普通候选选择。
- 新增用户提供的 `MonetDark#ffccbdff.json`，从构建 staging 到 APK、解锁后安装与主题刷新完整接入。仅白名单纳入这一个配色，不启用旧可选主题／字体／布局包；安装沿既有不覆盖个人文件的规则，升级不自动切换当前主题。原文件与 APK 内主题已核对逐字节一致，SHA-256 为 `928d10737e16bcb9ab510af88249c0b18ec64446f824c28b2da3ef001dbf12ee`；来源为用户指定的 Downloads 文件，不推定其采用旧素材许可。
- 完整移除随机主题生成器、评分、工具栏动作、宏／布局助手选项、编辑器特殊模式和每次唤起换肤开关。普通主题编辑、配色、背景、明暗配对、字体、导入导出、重命名与删除保持。旧按钮隐藏且文件夹点击不重定向；旧最后配色在解锁后一次性保留为名为“随机主题”的普通自定义主题，同名用户文件不覆盖，删除后不复活，异常原始偏好保留供恢复。
- 关于页采用88dp彩色图标，输入引擎摘要新增一行说明前往 librime GitHub 仓库；作者 LIPiston 链接主页。移除使用手册、常见问题与相关搜索入口，猞猁拼音与雾凇／rime-ice 源码分行；隐私政策显示“维护中”，暂时指向 `LIPiston/rime-lince`。独立致谢组包括 Fcitx5Android、fxliang、中州鹅作者 SandyYuR 和所有相关社区维护者。未虚构尚不存在的 Android 发行仓库地址。
- README、手测步骤、APK 门禁和来源归档清单同步。新主题校验精确字节摘要，其他待审可选素材仍拒绝打包；移除功能的类和资源继续由 APK 门禁核查。

### 本轮验证

证据目录为 `build/lince-toolbar-theme-cleanup/evidence/`。以下为本轮实际执行结果，不替代设备验收。

| 检查 | 结果与证据 |
| --- | --- |
| 目标 JVM | **18类、166项通过，失败／错误／跳过均0**。覆盖旧主题迁移和普通主题编辑、工具栏、关于页跳转、候选分发与目标校验。`final-build.log`、`final-junit.zip`、`test-summary.json`、`junit-check.log` |
| ARM64 Debug | `:app:assembleFxDebug` 通过。修正 `gradle.properties` 的旧版本名覆盖后再次出包，实际包名 `io.github.lipiston.rimelince.debug`、versionName `0.1.4-dev`、versionCode `152`，仅 `arm64-v8a`。`versioned-build.log`、`apk-badging.log` |
| 原生契约 | **3/3通过**，含八方案所有来源tab隐藏、无效索引拒绝、第三方侧栏保留及统计／笔画契约；使用 fake API，未声称真实输入通过。`native-tests.log` |
| Python资源与材料 | **15项通过**，含隐私统计Lua快照、完整依赖、生成确定性、来源边界，以及仅允许用户主题的摘要门禁。`python-tests.log` |
| APK与链接 | 资源清单、DEX／native白名单、16KiB对齐与实际链接审计均通过。72项方案资源摘要仍为 `9ab67cb5f1bb45cccb16c312de0b67fe8ceeff2ab6a8f92be511d42bf77daa5b`；native仅 `libdirect-rime.so` 和 `libc++_shared.so`，移除功能类检查无残留。`apk-resource-audit.log`、`apk-gate.log`、`apk-link-audit.log` |
| 签名 | v1／v2验证通过，Debug证书SHA-256为 `9f3ddb3ab5104cded877b71c189a51f02c27b432199f4dd8d450ebbc2f41fc6f`，与初版一致。`apk-signature.log` |
| 公开分发门禁 | 按预期拒绝，准确报告下述五项数据许可阻塞；未裁剪词库或绕过检查。`apk-distribution-gate.log` |
| 图标 | 本地静态预览已检查，无蓝点；`icon-preview.png`。真实启动器和设备遮罩待手测 |
| 对应来源 | 1943文件，两个子模块已展开；独立解包逐文件hash通过，含新主题／迁移／关于布局；无Git重建72项方案资源，摘要仍为 `9ab67cb5f1bb45cccb16c312de0b67fe8ceeff2ab6a8f92be511d42bf77daa5b`。`source-roundtrip.log` |

保留了中间失败与修复记录：布局助手动作文档摘要更新后同步 manifest；清理遗留Kotlin／测试引用后重新编译；native测试修正无效操作后的revision推进。源码归档首次校验因执行提取脚本自动生成 `__pycache__` 而触发严格清单拒绝，重提取并用 `python3 -B` 校验通过，没有放宽清单。首次成功构建仍被 `gradle.properties` 覆盖为旧版本名，统一为0.1.4-dev后再次构建并重新核验对应来源归档。早期失败日志在 `gradle.log` 及 `source-roundtrip.log`，最终验收以随后成功结果为准。

### 产物

- 手测APK：`app/build/outputs/apk/fx/debug/io.github.lipiston.rimelince-0.1.4-dev-fx-arm64-v8a-debug.apk`，**52,089,837字节**；SHA-256 **`46dfb27339f626e28fea78c20e3f2735433463725974a48f9086b1bf92a89591`**。
- 对应Android源码：`build/lince-toolbar-theme-cleanup/android-sources.tar.gz`，**32,166,128字节**，SHA-256 **`af37fd732797471e0f34550ebef1e9bb1ab39c7a11e41e726ae6b75d76bd77cf`**。报告另交付以免摘要自引用；SDK及依赖对应来源沿用下方固定版本材料，本轮未升级。
- 产物摘要另存 `build/lince-toolbar-theme-cleanup/SHA256SUMS`；版本、ABI与主题摘要见 `evidence/artifacts.json`。

复验入口沿根 `AGENTS.md`，本机使用 `/tmp/lince-toolchain/jdk-17.0.21.1+2` 和 `/home/lipiston/Android/Sdk`。JVM按类单独进程、最多一个worker，隔离脚本为 `evidence/test-targets.init.gradle`；完整测试类见最终JUnit归档。源码归档在独立临时目录解包后执行 `python3 -B tools/lince/source_archive.py verify`，再执行 `python3 -B tools/lince/bundle.py generate --release --output <临时目录>` 及资源审计，避免在清单目录内生成缓存文件。

### 许可与未验证范围

原有五项公开分发阻塞仍为 `moegirl`、`minecraft`、`hko`、`english-corpus`、`sogou-hotwords`，本轮未获得新的数据授权结论；完整词库未裁剪。新增配色为用户指定输入，不替旧素材补作授权。完整记录与依据见下方历史记录和根发行检查单。

未连接设备或模拟器，未安装、卸载、清数据或改个人目录；设备输入、升级保护、主题视觉／触摸、工具栏排布和关于页跳转交由用户按 `rime/android/MANUAL_TEST.zh-CN.md` 手测。构建与fake API测试不能证明真实SDK下八方案输入／`uU`候选均已通过。本轮未跑全量JVM、AndroidTest、Release、其他ABI或远端CI，也未做设备性能采样。

---

## 2026-12-19：userdb.txt 单独导入分支历史记录

以下为 `feat/userdb-importer` 的来源提交 `cf328c059` 原始验证记录，基于0.1.3。其“本轮／最终／未提交”均指当时状态；模拟器测试未在本次合入后重跑。历史证据和产物位于该分支独立 worktree 的 `build/userdb-import/`，不是本次主工作区产物。

源码基于 `6531bc1cfa08278b0f46cdffc9834e1f1ca808f0` 加本轮工作树修改，未提交／推送。沿用 Java 17、固定 SDK 与两个资源 Gitlink，未修改依赖、SDK 锁或子模块内容。

- “数据备份与词库同步 → 用户词库同步”新增“userdb.txt导入”，位于 WebDAV 前，支持设置搜索直达。单独页面选择文件，展示词库名、文件词条数和目标工作目录，明确点击后才导入；状态跨旋转保留。
- 文档提供方文件先复制到私有缓存，限制 128 MiB／单行 64 Ki 字符，检查 UTF-8、同步快照元数据、词频记录和目标词库名；拒绝导出 TSV、空词库、路径及保留临时库名。保留原始字节，真正导入前再次检查；完成或失败后清理暂存文件。
- 由现有 owner／维护协调器调用 librime levers 的 `restore_user_dict`，按快照元数据合并同名用户词库。先释放含 Lua 引用的引擎会话与数据库，再由维护路径恢复当前绑定；不从 Android 打开运行中的 LevelDB。导入时阻止旧输入票据，工作目录改变时要求重新选择，控制面租约排除备份／恢复并发。进入原生合并后操作继续至返回，不提供中途取消或整库回滚；合并规则沿用 Rime。

本轮验证：

| 检查 | 结果 |
| --- | --- |
| JVM | 4 类 **86 项通过**，失败／错误／跳过均 0；覆盖快照格式与缓存清理、目录变化、导入成功／失败后的门控与会话恢复、维护协调器、设置导航和搜索 |
| 原生契约 | CMake／CTest **3 项通过**，覆盖 Lua 持有数据库的释放、旧会话失效、恢复失败与不支持该 API 的引擎 |
| Debug 构建 | ARM64、x86_64 应用与 AndroidTest 编译通过；版本仍为 `0.1.3-dev`／142 |
| APK／资源／链接 | 两种 ABI 的资源审计、APK 白名单和链接审计全部通过；72 项方案资源的摘要仍为 `9ab67cb5f1bb45cccb16c312de0b67fe8ceeff2ab6a8f92be511d42bf77daa5b` |
| 模拟器功能 | 新建 API 36／x86_64 隔离模拟器，导入用例通过；使用专用 UUID 工作目录，验证原有学习记录保留、导入影响候选排序、重复导入不累加词频、旋转保留选择和实际按钮触发。结束恢复原工作目录并删除测试工作目录；未操作用户已有设备或数据 |
| 页面检查 | 最终 APK 在浅色常规尺寸、深色 320 dp 窄屏／1.3 倍字号下各执行一次导入用例并通过；截图检查浅色就绪态、深色读取态，窄屏操作区正常换行 |

证据位于 `build/userdb-import/evidence/`，包括最终构建日志、JUnit、原生日志、两种 ABI 的 APK 审计和模拟器日志。复现主机验证使用 `:app:testFxDebugUnitTest` 的 `RimeUserDictionarySnapshotTest`、`MaintenanceSaveTest`、`DirectRimeMaintenanceCoordinatorTest`、`SettingsEntryNavigationTest`，随后运行 `tools/check-junit-results.py`。设备用例为 `org.fcitx.fcitx5.android.core.UserDictionaryImportTest`。

最终 ARM64 Debug APK：`app/build/outputs/apk/fx/debug/io.github.lipiston.rimelince-0.1.3-dev-fx-arm64-v8a-debug.apk`，52,149,045 字节，SHA-256 `b63d84cdd96470ff4c8f39a62e4b4a8d937841922a2cf660960233b3de743ded`。x86_64 APK SHA-256 为 `63345aee1b65c162aa646c9941b22bd10857ba693fbc0108710a8d508ebddd9c`。

未验证物理设备、第三方云文档提供方、存储耗尽、进程被系统杀死、RTL／横屏完整视觉、全量 JVM／Release／其余 ABI 和远端 CI；真实设备补验步骤已加入 `rime/android/MANUAL_TEST.zh-CN.md`。本记录不扩展历史功能的设备验收结论。

---

## 0.1.3-dev 历史记录

以下为已提交 `6531bc1cf` 的历史记录，其中“当前／本轮”仅适用于当时版本。

## 2026-12-19：独立滑动方向、中州韵分组与 Gemini 图标

当前版本 **0.1.3-dev／142（ARM64 Debug）**，本轮构建及来源归档基于本地提交 `717a7ab2fe20c8167f0f0b0fc4a709034b21e52f` 加本轮工作树修改。上一轮工作已提交为 `feat(app): build standalone Lince Pinyin Android app`；本轮已获用户授权本地提交，未创建远端、推送或发布。两个固定子模块保持干净。

### 实际修改

- 普通文字键和图标键的快捷副符号只按 `swipeSymbolDirection` 判断，不再读取标签几何布局。顶部／底部／侧边／隐藏、短键高回退和显示开关均不改变手势。默认值由 `Auto` 改为 `Down`；已有偏好保持，旧 `Auto` 存储值仍为双向，界面明确显示“上滑或下滑”。设置项改名为“快捷符号滑动方向”。
- 布局明确配置的上下滑宏保留物理方向及既有优先级。旧单槽布局迁移、运行时解析、编辑器和布局管理器统一只读方向设置；双向／禁用没有唯一方向时固定落下滑槽，不再看主题。符号位置变更只刷新标签，避免重建键盘。没有恢复退格上滑全选删除。
- 两个中州韵入口位于高级页最底部的“中州韵设置”分组，开发者入口在其前。组名下使用12sp可换行辅助文字显示：
  “如果你希望自己导入方案的话请慎重，该 App 是配合猞猁拼音制作的，不保证兼容，出现 bug 的话不好意思。”
  使用带 summary 视图的分组布局，保证说明实际可见；搜索路径同步包含该组。
- 应用图标采用用户提供的 Gemini 图片，原图完整保存为 `branding/lince-gemini-original.png`，SHA-256 `bd00ed5b013c15f94cb6fddaa1f5b6a3c3c158b2f10c6796c7378bc986ed5ff5`。提取猞猁与文字、去除外围灰角，生成绿色背景的自适应前景、五档旧版密度图标、圆形和单色版本；Debug 添加蓝色标记。移除旧图标的夜间覆盖，设置／关于图标和通知遮罩同步来源。README 顶部预览及文字明确声明“Gemini 生成”，新图不套用旧几何图标的 CC0 声明。
- `branding/generate_icons.py` 可复现全部图标；仅重生成时使用本机 Pillow，普通构建直接使用入库 PNG，不增加 Gradle／运行时依赖。已检查26个生成图像重复生成摘要一致。源码归档允许列表纳入新密度资源和分组布局，README、手测清单与反馈记录同步。

### 本轮验证

固定工具链／SDK／资源子模块版本未改；仅递增应用版本以区分手测安装包。使用 Java17、现有 SDK，Gradle 单进程串行构建，Robolectric 按类独立进程，未连接设备或模拟器。

| 检查 | 结果与证据 |
| --- | --- |
| 首轮10类 JVM | **166项通过，失败／错误／跳过均0**。覆盖副标签显示与手势、左右位置、方向、旧布局编辑保存、文本编辑、设置导航／搜索和 NinePatch 主题。`build/lince-independent-swipes/evidence/target-tests.log`、`target-junit.zip` |
| 最终导航／手势 JVM | **54项通过，失败／错误／跳过均0**。最后补充可读说明绑定后复验导航，并核空格及通用手势。`final-build.log`、`final-junit.zip` |
| 汇总 | 两轮共220次执行，去重 **186项**；JUnit检查脚本两轮通过。`test-summary.json` |
| ARM64 Debug | `:app:assembleFxDebug` 通过。APK 实际 versionName `0.1.3-dev`、versionCode `142`，仅 `arm64-v8a` |
| APK／资源／链接 | `tools/lince/bundle.py audit`、`tools/verify-direct-rime-apk.py`、`tools/audit-direct-rime-link.py` 均通过；72项方案资源，摘要仍为 `9ab67cb5f1bb45cccb16c312de0b67fe8ceeff2ab6a8f92be511d42bf77daa5b`。native仅 `libdirect-rime.so` 和 `libc++_shared.so`，无移除功能残留 |
| 签名 | apksigner通过；Debug证书 SHA-256仍为 `9f3ddb3ab5104cded877b71c189a51f02c27b432199f4dd8d450ebbc2f41fc6f`，与0.1.2一致 |
| 图标 | 本地静态圆形／调试／单色预览已检查，见 `evidence/icon-preview.png`；APK中旧版和自适应资源均存在；26个PNG重生成确定。真实启动器遮罩／系统主题图标待手测 |
| 来源归档 | 展开两个固定子模块，1946个来源文件；独立解包逐文件hash、27个新资源／原图、无Git重新生成资源均通过，见 `source-roundtrip.log`。报告另交付以免摘要自引用 |
| 发行门禁 | 仍按预期阻塞 `moegirl`、`minecraft`、`hko`、`english-corpus`、`sogou-hotwords` 五项，`debug-distribution.log`；完整资源未裁词，未公开分发 |

### 产物

- 可供手测的 APK：`app/build/outputs/apk/fx/debug/io.github.lipiston.rimelince-0.1.3-dev-fx-arm64-v8a-debug.apk`，**52,128,010字节**；SHA-256 **`4811a53f30f0d9cde7940d1b70793a6b60e6dedd51ae44a1c0372394ebd95c7f`**。
- Android对应来源：`build/lince-independent-swipes/android-sources.tar.gz`，**32,287,766字节**；SHA-256 **`5987a3948cbddb5ecbf637845308bf373284025ee462becabb054749dee33fd9`**。SDK及依赖来源材料沿用下述历史记录中的固定版本，本轮未变。
- 证据目录：`build/lince-independent-swipes/evidence/`。APK／来源归档摘要另存 `build/lince-independent-swipes/SHA256SUMS`。

本机复核构建入口（测试类见两份JUnit归档，进程隔离脚本也保存在证据目录）：

```sh
export JAVA_HOME=/tmp/lince-toolchain/jdk-17.0.21.1+2
export ANDROID_HOME=/home/lipiston/Android/Sdk
./gradlew --no-daemon --no-parallel --max-workers=1 \
  '-Dorg.gradle.jvmargs=-Xmx4096m -Dfile.encoding=UTF-8 -XX:+UseParallelGC' \
  -Pkotlin.compiler.execution.strategy=in-process -PbuildABI=arm64-v8a :app:assembleFxDebug
python3 tools/check-junit-results.py app/build/test-results/testFxDebugUnitTest/
python3 tools/lince/bundle.py audit app/build/outputs/apk/fx/debug/io.github.lipiston.rimelince-0.1.3-dev-fx-arm64-v8a-debug.apk
python3 tools/verify-direct-rime-apk.py app/build/outputs/apk/fx/debug/io.github.lipiston.rimelince-0.1.3-dev-fx-arm64-v8a-debug.apk
python3 tools/audit-direct-rime-link.py app/build/outputs/apk/fx/debug/io.github.lipiston.rimelince-0.1.3-dev-fx-arm64-v8a-debug.apk --build-root app/.cxx --prebuilt native/rime-sdk
```

### 未验证范围

用户手测后反馈“没什么大问题”，并授权提交；尚未提供逐场景设备记录，不能据此将完整设备验收标为通过。设备触摸、真实启动器、深浅色／大字号完整视觉和覆盖升级仍按 `rime/android/MANUAL_TEST.zh-CN.md` 核对；构建和图形测试不代替设备验收。新安装默认下滑；升级保留用户曾保存的方向，若旧值为 Auto，界面会显示“上滑或下滑”，可自行改成下滑。代理未卸载、清数据或操作设备。本次未跑全量 JVM、AndroidTest、Release、其他ABI或远端CI，也未重复验收历史功能的真实输入／数据升级。原有五项许可与设备／发行准备阻塞继续保留。

---

## 0.1.2-dev 历史记录

以下为上一轮报告原文；其中“本轮／当前／未提交”描述当时的0.1.2工作，不代表上方0.1.3的状态、产物或验证。

2026-12-18～19。本轮按第二轮反馈恢复外观和 uvv 统计页面、修复候选侧栏与文本编辑入口、减少切换布局的重复工作，并删除长按退格后上滑全选清空手势。当前版本 **0.1.2-dev／132（ARM64）**。设备验收交由用户执行；本轮没有连接设备、安装、操作或清理数据。

全部修改未提交；未创建发行远端、推送、PR、公开上传或发布。唯一远端为 `zhongzhou-goose`，无 `origin`。两个固定子模块和同级原配置仓库只读。完整词库继续用于本地验证，五项发行许可阻塞见下。

## 本轮修复与原因

| 反馈 | 当前实现 |
| --- | --- |
| 长按退格上滑误触全选删除 | 从 `BaseKeyboard` 删除清空弹窗、定位／命中检测、全选覆写、重复手势回调与相关生命周期状态；删除提示文案和旧功能测试。普通点击、长按连删、横向滑删和原退格边界保护保留。 |
| 键盘外观自定义入口消失 | 外观分组恢复原 `Theme` 入口，使用原主题编辑器；按键形状、圆角、间距、配色和字体仍可编辑。独立图标主题功能继续删除，默认图标保留。 |
| 原统计页面消失 | 恢复设置／搜索／工具栏入口与 Material 数值卡片、方案筛选、今日／3天／30天和每日字数趋势；六个源字段均来自猞猁 uvv。Android 不独立采集，不恢复无数据来源的击键、纠错、词云或热力图。均速按 Lua 的15秒门槛及四舍五入规则，峰速取区间最大值。 |
| `nihao` 展开出现可选 `ni’hao` | 截图定位为左侧词典编码 tab。锁定 SDK 的 `CollectTableTabs` 未过滤 translator tag；拆字词典 `radical_pinyin.dict.yaml:16087` 的 `𱙜 ni'hao 1` 被误收。Android native 按八个猞猁 schema 与来源标识过滤普通拼音时的 table-code tab，保留 `uU` 拆字反查和第三方方案；不按候选正文删除或重排普通候选。正常预编辑音节分隔保留。 |
| 首次符号滑页停顿 | ViewPager2 提前布局相邻页，字体仅在 `fontGeneration` 变化时更新，移除重复字体绑定。实际帧时长与体验待用户手测。 |
| 中英文切换停顿 | 修正内置键盘没有自定义布局时仍被判断为依赖子模式的问题，避免每次切换重新建键；含中英文专用布局的自定义文件仍按原规则刷新。实际性能待手测。 |
| 文本编辑入口跳到普通键盘、编辑层不可选 | 入口定位显式或自动识别的真实编辑条目；使用内置面板时仅在内存创建完整4行5列草稿，明确保存后写入并选中。补上只有命名层、无主布局行的列表解析；手动切换布局文件时移除原入口目标，避免把原文件的草稿植入另一文件。放弃不改磁盘／选择。 |
| 下滑副符号是否被 Foxy 清理改变 | 没有更改该手势链路。`swipeSymbolDirection=Auto`、副符号默认 `Bottom` 对应下滑；上方对应上滑。用户已保存的方向／位置不重置。 |

统计读取使用现有唯一 native owner，向原 Lua 会话按需请求属性快照；没有会话时临时创建并销毁，不开始输入 epoch、不消费 commit 或修改 composition，不在 Android 另开运行中的 LevelDB。只读取已有近30个自然日记录，兼容5／6字段旧格式，限制大小／条目数并拒绝坏日期、重复记录或溢出；读取失败清空快照，页面刷新失败移除旧数值。

前轮已经实施的 JS／QuickJS 完整删除、Foxy 专用素材与入口删除、中州韵两个入口移高级、Fcitx5 Android 分页符号面板、单手几何与触摸修正继续保留。原生布局助手沿用历史偏好名与 KeyStore alias 读取旧凭据，不含 JS 执行能力。用户磁盘上的旧数据库／图标包不主动删除。

展开候选右侧闪现的前轮修复包括零偏移请求、过期请求、窗口重入、嵌入键盘生命周期与过渡动画；固定上翻／下翻／退格／回车仍是面板的一部分，实际视觉效果待设备确认。

## 固定输入与阶段

M0 身份、M1 资源管线、M2 离线补种／部署、M3 hash 升级保护及 M4 主机实现已完成；初版有用户整体可用反馈，逐项设备验收不能据此视为完成。M5 检查单、归档工具、签名说明与人工发行工作流已准备；正式发行仍受许可与设备验收限制。

| 输入 | 值 |
| --- | --- |
| Android 基线 HEAD | `8c724066c963fcf5399062450066ae16a4d46f5b`，本次为其上未提交工作树；实际来源以逐文件归档清单为准 |
| 猞猁子模块 | `https://github.com/LIPiston/rime-lince.git`，`168e44e1459f8a357e8c1b0739c4725c9b29039b` |
| rime-prelude | `082425ea0684bca36474415d4a0e8db9b016487e` |
| SDK | `android-sdk-20261211-1`，librime `a0d695cce223efb8ee21b8f14cf08fbbb507bcbe` |
| SDK 归档 SHA-256 | `c42cdc2276715a50526de926d2259c84de714800221c8da6562d045d500c4da3` |
| SDK 锁 SHA-256 | `0ccb7e4d957daf622037e1d14bdc210c09ccf8f28a146acfe6df5e0a1ad99dd0` |
| 工具链 | Java17、Gradle9.9.3、AGP9.5.3、Kotlin2.4.21、KSP2.3.14、SDK36、NDK28.0.13004108、CMake3.31.6；未升级 |
| 应用 | Release `io.github.lipiston.rimelince`；Debug `io.github.lipiston.rimelince.debug`；0.1.2-dev，ARM64版本码132 |

本机默认 Java25，构建显式使用 `JAVA_HOME=/tmp/lince-toolchain/jdk-17.0.21.1+2` 和 `ANDROID_HOME=/home/lipiston/Android/Sdk`。SDK 与 Wrapper 仍按原锁校验。

## 资源和升级边界

内置八个方案：默认全拼 `lince`，以及自然码、智能ABC、微软、搜狗、小鹤、紫光、拼音加加；`melt_eng` 和 `radical_pinyin` 随依赖提供。排除九键、14键、桌面／CyIME 配置、用户库及部署缓存。所有覆盖只写生成副本，子模块不改。

本轮 `resourceEpoch`／`overrides.version` 为 **3**。保留前轮 `_no_learning`／`private_mode` 统计保护，新增按需只读统计接口。资源共 **72文件、67,031,799字节**，内容摘要：

```text
9ab67cb5f1bb45cccb16c312de0b67fe8ceeff2ab6a8f92be511d42bf77daa5b
```

沿用单一 owner、关闭／维护事务、暂存校验／回滚与部署成功后提交版本。初次仅接管空的内部默认 profile；Direct Boot、外部目录和未追踪的非空 profile 不自动混入资源。升级按旧 hash 保护个人 custom、短语、删除状态、userdb、uvv、模型、sync 与方案选择；若用户修改统计 Lua，则保护它并留下新版冲突副本，用户合并后重新部署前统计页应提示接口不可用。元数据通常在 `config/lince-bundles/<路径摘要>/`，含 `installed.json`、`conflicts/<版本>/` 和 `last-error.txt`；不删除数据库或LOCK绕过问题。

## 本轮验证证据

本轮证据位于 `build/lince-ui-restoration/evidence/`。前轮证据保留在 `build/lince-refinement/`，初版为 `build/lince-review/`，旧结果不替代本轮验证。

| 检查 | 结果 |
| --- | --- |
| 目标 JVM | 13份报告、122项，失败／错误／跳过均为0；覆盖 uvv模型／页面、键盘实例保持、退格、设置路由、命名编辑层、主题、手势、候选、符号页与安装器。`regressions-junit-summary.json`、`regressions-junit-reports.zip` |
| Python／Lua 资源契约 | 14/14通过，含确定性、闭包、Gitlink、篡改、路径、许可门禁、敏感输入保护、只读快照按需与旧格式；`bundle-tests-final.log` |
| Native 主机契约 | ASAN／UBSAN，engine、input-statistics、stroke-filter 3/3通过；含表码过滤／过期tab／第三方与uU保留、统计临时／运行会话只读与超长拒绝。`native-tests-final.log` |
| 全量 JVM | 399份报告、3481项；12个失败集中于两个主题类，原因见下。未标为全量通过；`full-isolated-junit.json`／`.zip` |
| 最终隔离重跑 | 9份报告、100项，失败／错误／跳过均为0；覆盖前述两个主题类与本轮修复。`final-junit.json`／`.zip` |
| Debug／AndroidTest | 最终Java17串行构建成功，5分40秒，131任务；AndroidTest仅编译出包，未在设备执行。`debug-final.log` |
| Release | Java17串行构建成功，6分17秒，109任务；含 R8、资源压缩和 lintVital。`release-final.log` |
| Debug／Release APK审计 | 两包资源、DEX／native白名单、16KiB对齐和链接审计均通过；Debug签名通过，Release按预期未签名。发行门禁均准确报告下述五项许可阻塞。`debug-audits.json`、`release-audits.json`及各项日志 |
| 来源归档 | 1928文件独立解包逐项校验通过，无Git重建得到相同资源摘要；`source-roundtrip.log`。最后核对归档与当前来源文件一致，报告单独交付 |

已保留失败样本：第一次同时编译 Debug／Release 导致 Kotlin `OutOfMemoryError: Java heap space`，见 `build-and-tests.log`。改为单worker、Java17、4GiB、Kotlin in-process 串行构建，不改依赖。首次全量测试3482项有96个失败记录：包括已删除清空提示的旧断言，以及 Robolectric native 图形加载时 `FileSystemAlreadyExistsException`、后续 ColorSpace／RenderNode／Paint 初始化连锁失败；完整XML在 `full-first-reports.zip`。旧断言已删除；上述图形类在新进程的目标回归通过。随后每64个测试类重启 JVM 的完整回归执行了399份报告、3481项，12个失败集中于 NinePatchThemeTest（11）和 ThemeBundleArchiveTest（1），仍由同一处原生图形加载失败引起；完整XML见 `full-isolated-junit.zip`。最终将上述两类与本轮目标测试逐类放进独立进程重跑，不跳过SDK或图形检查；结果见表。未将单进程全量标为通过。隔离脚本初稿曾误对included build查找 `:app`，配置阶段即失败，已修正为遍历现有project；`debug-final-init-error.log`保留，此次没有执行测试或改动构建输入。

## 本轮产物

可覆盖安装的ARM64 Debug：

```text
app/build/outputs/apk/fx/debug/io.github.lipiston.rimelince-0.1.2-dev-fx-arm64-v8a-debug.apk
52,116,809字节
SHA-256 196eb7a3391a961339bd7cbcd2e5f677ed96718d2448ed89d1f758bd7a716f78
```

APK资源、DEX／native白名单、16KiB对齐和链接审计均通过；v1／v2签名验证通过，证书与初版一致。`output-metadata.json`核对包名 `io.github.lipiston.rimelince.debug`、0.1.2-dev、132；可直接覆盖同签名的旧Debug包，保留数据。

ARM64 Release审查包：

```text
app/build/outputs/apk/fx/release/io.github.lipiston.rimelince-0.1.2-dev-fx-arm64-v8a-release-unsigned.apk
32,987,389字节
SHA-256 211d71ed631a64603bb3620a4b5c6fd2bb39048459c0cb2b468ef6de5e1f2b32
```

Release元数据核对包名 `io.github.lipiston.rimelince`、0.1.2-dev、132；未签名，`apksigner`按预期报缺少签名，不能直接安装。两包仅含 `libdirect-rime.so` 和 `libc++_shared.so`，无QuickJS、Foxy专用素材、独立图标包管理或旧Android统计采集器。

仅编译、未执行的AndroidTest包：`app/build/outputs/apk/androidTest/fx/debug/io.github.lipiston.rimelince-0.1.2-dev-fx-debug-androidTest.apk`，1,252,927字节，SHA-256 `a15131e18b2d167dfb742ba42aeedb4f5b87f352cba6fc8956b24f8a38f9d738`。这是测试包，不是供日常输入安装的主应用。

对应Android来源归档 `build/lince-ui-restoration/android-sources.tar.gz`：1928个来源文件，29,290,200字节，SHA-256 `4b7defef2fc9d1e70ee1a620bea045f01094a1c3b7b675803de1ebc358622894`。独立解包逐文件校验、无Git重新生成资源摘要均通过，见 `source-roundtrip.log`。

Debug证书SHA-256已验证为 `9f3ddb3ab5104cded877b71c189a51f02c27b432199f4dd8d450ebbc2f41fc6f`。Release无正式签名配置，仅生成未签名审查包。

来源归档展开两个固定子模块，记录 dirty 状态、逐文件hash和模式；不含 Git、SDK二进制、缓存、签名或凭据。状态文件另交付以避免归档hash自引用。锁定SDK对应源码沿用 `build/lince-review/native-sources/`：固定librime、10项依赖及补丁／构建材料，共125,009,098字节，索引摘要 `7f2ee6f90c1c5e49e5f77513978626a591dcf13fd99861ee85039f89af6b055e`。SDK未改；Maven传递依赖的完整材料与组合条款仍待核查。

本机构建和复核入口如下；Debug与Release分别执行，避免并发编译的内存峰值：

```sh
export JAVA_HOME=/tmp/lince-toolchain/jdk-17.0.21.1+2
export ANDROID_HOME=/home/lipiston/Android/Sdk
./gradlew --no-daemon --no-parallel --max-workers=1 \
  '-Dorg.gradle.jvmargs=-Xmx4096m -Dfile.encoding=UTF-8 -XX:+UseParallelGC' \
  -Pkotlin.compiler.execution.strategy=in-process -PbuildABI=arm64-v8a :app:assembleFxDebug
./gradlew --no-daemon --no-parallel --max-workers=1 \
  '-Dorg.gradle.jvmargs=-Xmx4096m -Dfile.encoding=UTF-8 -XX:+UseParallelGC' \
  -Pkotlin.compiler.execution.strategy=in-process -PbuildABI=arm64-v8a :app:assembleFxRelease
python3 tools/check-junit-results.py app/build/test-results/testFxDebugUnitTest/
python3 build/lince-ui-restoration/evidence/audit-apk.py debug
python3 build/lince-ui-restoration/evidence/audit-apk.py release
```

最后的100项测试使用 `evidence/test-final-targets.init.gradle` 逐类启动独立测试进程；具体九类可由 `final-junit.zip` 的报告名定位，未跳过失败断言。所有交付文件摘要另见 `build/lince-ui-restoration/SHA256SUMS`。最终 `git diff --check` 通过，两个子模块及同级原配置仓库均干净；暂存仍仅为原有 `.gitmodules` 和固定资源gitlink，未提交。

## 许可与发行阻塞

实际锁定 octagram `57d18b9f58e5284bd891d559f6bdd16cf60341e9` 为BSD-3-Clause，旧GPL元数据已修正。Foxy知识只声称对Foxy APK的授权，相关素材和入口已删除。完整猞猁词库保留，本轮未静默裁词。

| 数据ID | 待核实 |
| --- | --- |
| `moegirl` | CC-BY-NC-SA-4.0的发行场景与条件 |
| `minecraft` | CC-BY-NC-SA-3.0；构建代码Unlicense不替代数据许可 |
| `hko` | 香港天文台非商业和指定声明条件 |
| `english-corpus` | Google Web Trillion Word Corpus子集公开再分发依据 |
| `sogou-hotwords` | 来源网站使用／再分发条件 |

CPD的CC-BY-SA-4.0和其他来源声明随策略及notices保留。免费不表示发行条件自动满足；发行门禁继续阻塞上述五项。另需正式签名、完整对应来源、设备验收及发行授权。

## 未验证范围与手测

本轮未连接设备或模拟器、未安装或清理用户数据。用户按 `rime/android/MANUAL_TEST.zh-CN.md` 覆盖安装验收：外观编辑、uvv页面对照、首次符号翻页与中英文切换、下滑符号、nihao侧栏／uU、文本编辑保存／放弃／旋转／切换文件、退格误触和右侧固定键。性能优化没有实机帧时长或触摸采样，不能宣称卡顿完全消失。

八方案、Lua／OpenCC、Direct Boot、多profile、备份恢复、中断／空间不足／回滚仍缺本轮逐项设备证据。仅构建ARM64，其他ABI、Android6／7实机、远端CI、空缓存全新机器和完整Gradle离线重建未验证。无专用可视化冲突解决页；不承诺APK逐位可复现。

## 历史记录

前轮0.1.1-dev／122完整报告留在 `build/lince-ui-restoration/evidence/previous-0.1.1-status.md`，其APK、3465项全量JVM和资源epoch2均仅供历史对照。
初版0.1.0-dev／112证据在 `build/lince-review/`，包含后来移除的QuickJS，不能替代本轮审计。初版Debug摘要 `798bdc761c4db7bb86976f7a7ab6ab906c468e4571f31df460eeebc9e00f8a1a`。

## 2026-12-19：文档、遗留分支与许可声明整理

本轮源码基线为 `7fcd589ac2585b021f1834085b78609c15e999b3`，结果来自未提交工作树，不以本文件前述历史测试作证。未提交、推送、上传、发布或触发远端 CI；工具链、依赖、SDK 锁与两个固定子模块未改。

### 整理内容

- [规则总表](../RULES.zh-CN.md) 集中100条编号规则；[文档索引](../DOCUMENTATION.zh-CN.md) 覆盖36份自维护 Markdown。通用规则统一维护，专项字段及协议链接唯一来源，历史报告保留原始失败与未测范围。
- 本地 `Zhongzhou-Goose` 已被 main 完整包含，归档后删除；移除本地上游远端配置及跟踪引用，没有操作服务器分支。归档清理前121个引用，bundle 校验通过。`feat/associated-words` 虽已合入，但独立 worktree 含未跟踪文件，保留。完整提交、归档摘要与恢复入口见[整理记录](REPOSITORY_CLEANUP.zh-CN.md)。
- [致谢与许可](../CREDITS.zh-CN.md) 参考指定 Credits；保留第三方署名、正文及原件。修复生成 Credits 的打包链接，APK 补入项目／素材许可并提供离线查看入口；按实际 SDK 来源修正展示版本，不升级组件。
- 声明变化会改变资源清单摘要，因此 `resourceEpoch` 从3递增到4；72个资源文件、67,031,799字节的范围不变。新增只变声明的升级回归，验证相同序号拒绝及个人修改、用户词库、删除状态保留。

### 本轮实际验证

证据保存在 `build/lince-review/2026-12-19-documentation/evidence/`；构建使用 Java 17、离线、ARM64。此表只记录本轮执行结果。

| 检查 | 结果及证据 |
| --- | --- |
| Python／Lua 资源契约 | 16项通过，包含生成声明链接、许可正文逐字节一致及敏感输入／只读快照边界；`lince-doc-resource-tests.log` |
| 定向 JVM | 5类124项，失败／错误／跳过均为0；覆盖布局 JSON、变体解析、助手工作区／补丁、资源安装器。`junit-check.log`、`junit-reports.zip` |
| 随包资产／Debug | `:app:verifyAssistantAssets`、`:app:assembleFxDebug` 通过；5份示例严格 JSON 解析通过。`lince-doc-cleanup-gradle.log` |
| 实际 APK | 资源清单、native 白名单／压缩／16 KiB 对齐、静态链接输入审计通过；6份新增项目声明及 SDK 许可正文逐字节一致，11项原生组件展示元数据符合本轮输入。`lince-doc-apk-audit.json`、`lince-doc-link-audit.json` |
| 公开分发门禁 | 按预期退出1，保留 `moegirl`、`minecraft`、`hko`、`english-corpus`、`sogou-hotwords` 五项阻塞；没有裁词或放宽许可状态。这不是发行许可通过 |
| 来源归档 | 1947文件，独立解包后逐文件校验通过；新文档／字符串及固定子模块收录正确，排除状态报告、Git备份、SDK二进制、构建物和签名／本地输入。`lince-doc-source-verification.json` |
| 文档／工作树 | 36份 Markdown 的本地文件／章节链接和索引覆盖检查、`git diff --check` 通过；没有请求远端链接。最终工作区无暂存，两个固定子模块干净 |

可复核的主要构建命令如下；Java 17须已设置，SDK须已按锁成功准备后才能离线运行：

```sh
./gradlew --offline -PbuildABI=arm64-v8a \
  :app:verifyAssistantAssets :app:testFxDebugUnitTest \
  --tests '*LayoutJsonUtilsTest' --tests '*LayoutVariantResolverTest' \
  --tests '*LayoutAssistantWorkspaceTest' --tests '*LayoutAssistantPatchTest' \
  --tests '*LinceBundleInstallerTest' :app:assembleFxDebug
python3 tools/check-junit-results.py app/build/test-results/testFxDebugUnitTest/
```

### 本轮产物身份与范围

ARM64 Debug APK：

```text
app/build/outputs/apk/fx/debug/io.github.lipiston.rimelince-0.1.5-dev-fx-arm64-v8a-debug.apk
SHA-256 dbde1c892dd97f4c6525730ea1e0c6fd6b6dd106943dcca09b1ac299fc4b3ee7
resourceEpoch 4
manifest contentSha256 d5561fa580adddeff71c31973c40147b0faaa093f87df77d89346582880ec259
```

Android 来源归档：

```text
build/lince-review/2026-12-19-documentation/android-sources.tar.gz
32,200,900字节；1947个来源文件
SHA-256 0ebe0790d3ba87f4b235a91eae8d5c43a381b89a0441b32a8a0b2895ec6ea23a
native/rime-prelude 082425ea0684bca36474415d4a0e8db9b016487e
rime/rime-lince 168e44e1459f8a357e8c1b0739c4725c9b29039b
```

来源归档不包含本状态文件，以避免摘要自引用；SDK／Maven完整对应源码仍是另外的发行材料。最终检查另见 `.idea/` 五份配置及 `.vscode/tasks.json` 处于删除状态，本轮收尾保留该现场，没有恢复或改写它们；归档反映当前文件范围。

本轮没有设备／模拟器操作，许可页滚动、视觉和实际输入未验收；没有四 ABI Release、正式签名发行、远端 CI、公开链接完整性或空缓存重建证据。补入声明不代表已解决五项资源授权、图标可分发依据、Maven对应源码及组合分发义务，仍须按发行检查单逐项核对。

## docs migration 2026-12-19

这是后续“集中到 `docs/`”迁移的独立记录，不修改上方历史报告。迁移后根目录保留 `AGENTS.md` 作为工作入口和 `README.md` 作为项目入口；34份专项自维护 Markdown、布局助手协议／参考／示例及声明源文件集中到 `docs/`，所有相对链接按新位置重算。构建从 `docs/` 的唯一维护源复制布局资料、Credits、图标、笔画和 ClearURLs 声明，APK 内的既有路径保持不变。

| 检查 | 结果 |
| --- | --- |
| 文档链接与索引 | 36份 Markdown、477个本地链接、50个外链计数；本地文件／章节链接和文档索引覆盖均通过，外链未请求 |
| Python 回归 | 53项通过：资源16、笔画15、布局同步16、CI选择器6；失败／错误／跳过均为0 |
| 布局资产 | 14份布局 skill 资产 SHA-256 校验通过；5份示例仍按严格 JSON 解析 |
| JVM／Debug | `LayoutAssistantWorkspaceTest` 15项通过；`verifyAssistantAssets` 与 ARM64 `assembleFxDebug` 通过 |
| APK 与资源 | 资源审计、native 白名单／压缩／16 KiB 对齐和静态链接审计通过；16个布局文件及4份迁移声明与 `docs/` 源文件逐字节一致；资源摘要仍为 `d5561fa580adddeff71c31973c40147b0faaa093f87df77d89346582880ec259`，`resourceEpoch` 仍为4 |
| 公开分发门禁 | 按预期退出1，仍阻塞 `moegirl`、`minecraft`、`hko`、`english-corpus`、`sogou-hotwords` 五项 |
| 来源归档 | 1947个来源文件，`build/lince-review/2026-12-19-docs-migration/android-sources.tar.gz`，32,196,658字节，SHA-256 `5453e313d8ffce92eb8b8005608d0fe52d372945ae0cfa56eb045c624480638a`；独立解包校验通过，状态文件、Git备份、SDK二进制、构建物和本地签名输入均排除 |

迁移后的 ARM64 Debug APK 仍为 `app/build/outputs/apk/fx/debug/io.github.lipiston.rimelince-0.1.5-dev-fx-arm64-v8a-debug.apk`，本次重建 SHA-256 为 `50fd7071cee330edd794bcd1d9258f71c895a6efab313c9cb8861a04cef088ce`。本轮没有设备／模拟器操作、四 ABI Release、正式签名发行、远端 CI 或公开链接完整性检查；许可页视觉和实际输入仍未验收。归档验证命令会忽略执行校验器产生的 Python `__pycache__`，其他额外文件仍会导致清单失败。

## README cleanup 2026-12-19

按用户后续要求，根 `README.md` 精简为15行，只介绍项目、主要功能及文档／许可入口。构建环境、Windows、初始化、验证与 APK 审计说明统一由 `docs/native/README.md` 维护，AGENTS、规则与文档索引同步修正职责及引用。本次收尾仅修改说明文件，未重跑业务构建或设备验证。

36份自维护 Markdown 的470个本地文件／章节链接、文档索引覆盖、100条规则的唯一编号及 `git diff --cached --check` 通过；48个外链仅计数，未请求。复核本轮先前归档的 JUnit XML：首次整理124项、迁移后15项，失败／错误／跳过仍为0；这属于既有报告核对，不是本节重新执行测试。

重新生成 `build/lince-review/2026-12-19-readme-cleanup/android-sources.tar.gz`，32,193,537字节，SHA-256 `c11863a02ed02907a1d5e01623160ed8f185f92e01812cc2abba33731e4d3673`。1947个来源文件由解包内校验器独立核验通过，并逐项比对本次工作树内容；仍以 `7fcd589ac2585b021f1834085b78609c15e999b3` 加未提交覆盖标识来源，状态报告另交付以避免自引用。两个固定子模块不变；本归档保留本轮工作树的实际范围，不含现场已删除的 IDE 配置。

用户已授权本地提交整组文档、许可及构建适配。`.idea/` 五份配置及 `.vscode/tasks.json` 的既有删除不纳入提交，保留工作区现场；未推送、发布或触发远端 CI。

## 非词库许可证审计与 IDE 清理 2026-12-19

按用户明确要求删除 `.idea/` 五份项目配置及 `.vscode/tasks.json`，忽略规则同步覆盖 `.idea/`、`.vscode/`、`*.iml`、`*.ipr`、`*.iws`。完整审计细节、证据和未闭环义务见[许可审计](../LICENSE_AUDIT.zh-CN.md)。本次没有复查 Rime 词库，既有五项发行阻塞不变。

- Java 17 Gradle runtime 的 `:app:verifyMavenLicenseCatalog`、ARM64 `:app:assembleFxDebug` 和 common POM 生成通过；Debug／Release 各核对139个 artifact 记录，Maven 原始文本共64份。AboutLibraries 包内名为 `License.class` 的字节码曾被误收，本次排除并重建，最终 APK 不含该项。
- 两项离线 `LicensesFragmentTest` 通过；JUnit 失败／错误／跳过均为0。AboutLibraries 的 JVM 类为 class file 65，单独将测试 worker 设为系统 Java 25；Gradle 和编译仍为 Java 17。Build logic convention 测试24项通过，失败／错误／跳过均为0。
- APK 门禁及 native 链接审计通过。10份 SPDX／Classpath 文本、64份 Maven 原始声明、14份本次项目 notice 与本地原文逐字节一致。ARM64 APK `app/build/outputs/apk/fx/debug/io.github.lipiston.rimelince-0.1.5-dev-fx-arm64-v8a-debug.apk` SHA-256 `ac88fa3beb5da6b210d54aca3314d20bf42f3b36bbe6c33262257fc35ea75757`；native ELF build ID `950ec7938f5eb70a1643aef2866b4d7d23c10a84`。
- 43份 Markdown 的531个本地链接、101条规则编号、索引覆盖、元数据 JSON、`git diff --check` 和源码归档器2项目标测试通过。外部链接未请求。
- 最终来源归档 `build/lince-review/2026-12-19-license-audit/android-sources.tar.gz`：1990个源码文件、32,263,953字节，SHA-256 `46684c39d42ea4d61f4e7df91eba53fe8efa9ce2d34b9e3a0526e45778c6dfc5`。解包清单校验及与当前工作树逐文件摘要比对通过。此状态文件按归档器规则排除，避免自引用。

没有设备／模拟器、四 ABI Release、正式签名／发行、远端 CI 或外链可达性验证。测试通过不代表图形权利、对应源码交付、LGPL 安装／重链接条件或整体公开发行义务已闭环。

## 自动纠错合入与分支清理 2026-12-19

按用户授权，将 `LIPiston/纠错实现` 的15个未提交文件收为本地提交，线性对齐许可审计后的主线，再快进合入 `main`。本轮验证的代码提交为 `0f5e9d7351d167e4b62c7db6a03bc0eb048353a2`；本节及分支整理记录随后补入，不改变已验证的产品代码。纠错开关、全拼／七种双拼候选与 CyIME 致谢的行为说明见 README 和[手测清单](../testing/MANUAL_TEST.zh-CN.md)。SDK、依赖及两个子模块 Gitlink 未改。

- 12类 JVM 共120项最终通过，失败／错误／跳过均为0，已用 `tools/check-junit-results.py` 核对。纠错、输入队列、候选分发／渲染、实际后端交互、发布和设置相关118项使用 Java 17 测试进程。
- 首轮额外的两项许可页测试因 AboutLibraries 的 class file 65 无法由 Java 17 加载而失败；保留初次失败日志与 XML，沿既有许可审计配置仅将这两项的测试进程设为 Java 25 后通过。Gradle 运行和应用编译全程使用 Java 17，没有修改业务代码或测试断言。
- 原生代码以 `-Wall -Wextra -Werror` 和 AddressSanitizer／UndefinedBehaviorSanitizer 编译，CTest 3/3通过。现有 fake API 契约不替代真实纠错输入验收。
- `:app:verifyAssistantAssets`、ARM64 `:app:assembleFxDebug`、实际 APK 资源清单、native 白名单／压缩／16 KiB 对齐及静态链接审计均通过。资源仍为72项，摘要 `d5561fa580adddeff71c31973c40147b0faaa093f87df77d89346582880ec259`。
- README、许可总览与手测清单共39个本地文件链接存在，新增记录的3个文件链接也已核对；合入 diff 检查通过。分支、worktree 及未提交计划的保留与恢复见[整理记录](REPOSITORY_CLEANUP.zh-CN.md)。

产物及证据保存在 `build/pinyin-correction-merge/`，包含首次与最终 JUnit、构建／审计日志及测试进程配置。ARM64 Debug APK 为 `io.github.lipiston.rimelince-0.1.5-dev-fx-arm64-v8a-debug.apk`，52,530,123字节，SHA-256 `670cc0fbe102f8e133f42911580a0a578a5c32160f77dd7ccbc5aa96cb2e00b8`。

本轮没有设备／模拟器操作，纠错排序、连续输入、学习、切换开关及敏感编辑器行为仍待手测；未执行全量 JVM、其他 ABI、Release、性能采样或远端 CI，未推送或发布。
