# 内置九键与 14 键实施方案

导航：[布局说明](README.md) · [文档索引](../DOCUMENTATION.zh-CN.md) · [资源与构建](../native/README.md)

更新日期：2026-12-21。本轮范围：全拼 26／14／9 键，自然码与小鹤双拼 26／14 键、微软双拼 26 键，共八个可选 schema。微软双拼 14 键经评估后暂不加入；五笔与双拼九键暂不加入。

## 来源与拉取结果

| 来源 | 固定提交 | 本次取得的内容与结论 |
| --- | --- | --- |
| [中州鹅](https://github.com/SandyYuR/Zhongzhou-Goose/tree/3f613198af3d6a969596c76b581c3485dcdb8c1f) | `3f613198af3d6a969596c76b581c3485dcdb8c1f` | 已 fetch 到本地引用 `refs/remotes/zhongzhou-goose/Zhongzhou-Goose`。提取键盘预设、T9 配置／排列实现及相关测试；现有九键预设绑定 `wanxiang_t9`，该提交没有现成的 14 键布局。 |
| [猞猁当前资源](https://github.com/LIPiston/rime-lince/tree/31f952ae835f9a36c53f806bc5cfc09c00227f60) | `31f952ae835f9a36c53f806bc5cfc09c00227f60` | 本轮更新后的资源基线。已删除 `lince_14jian.schema.yaml`、`lua/cyime_punct.lua` 和 CyIME 打包脚本；`t9` 更新到 3.2.0，三套双拼规则不变。 |
| [猞猁历史取材](https://github.com/LIPiston/rime-lince/tree/3155ce2589dde44c9ba00a908304937c4abca3e4) | `3155ce2589dde44c9ba00a908304937c4abca3e4` | 更新前的 Android 基线。保留两份紧凑 schema、基础方案与出处说明作历史材料；14 键不再来自当前资源树。 |
| [CyIME 当前源码](https://github.com/Cyletix/CyIME/tree/0ff9003595212b67739f705707e5c8be073d3648) | `0ff9003595212b67739f705707e5c8be073d3648` | 通过 Git 取得源码，核对 `xime.yaml`、14 键手势／编码、九键控制器与原生插件、音节选择和对应测试。 |
| [CyIME 资源出处](https://github.com/Cyletix/CyIME/tree/6ed9d3bda951e6226933b1d933a03bc106e5c6d3) | `6ed9d3bda951e6226933b1d933a03bc106e5c6d3` | 取得资源 Credits 引用的历史提交，提取两份 schema、布局配置与键盘实现作对照；两版 14 键均以左右滑选精确字母。 |
| [锁定引擎源码](https://github.com/SandyYuR/librime/blob/a0d695cce223efb8ee21b8f14cf08fbbb507bcbe/downstream/android/sources.lock.json) | `a0d695cce223efb8ee21b8f14cf08fbbb507bcbe` | 已读取插件来源锁。列出的引擎插件是 Lua、octagram、predict，没有独立的 librime-t9 依赖；不能据此假定支持 CyIME 的 `t9_processor` 或 `cyime_*` 扩展。 |


## 职责与生成方式

CyIME 的 14 键基础编码由 Rime 拼写代数处理：点击双字母组发送大写代表码，左右滑分别发送两个小写精确字母；Android 负责布局、手势和事件传递。CyIME 完整九键另有 `librime-t9` 插件和 JNI 状态机。本项目使用锁定 SDK 的标准 `speller`、拼写代数与现有 `get_input_tabs/select_tab`，没有移植其独立状态机或更换 SDK。

[compact_schemas.py](../../tools/lince/compact_schemas.py) 从固定资源的全拼、自然码、小鹤规则生成四个 Android schema；微软双拼沿用现有 26 键方案。[bundle.py](../../tools/lince/bundle.py) 将八个可选方案纳入现有清单、联想覆盖、隐私保护及依赖审计。资源基线为 `31f952a`，基线 `resourceEpoch` 为 14，覆盖版本为 10。生成器只写构建目录，不修改资源子模块，不执行 CyIME 打包脚本。

| schema | 名称与布局 | “你好”点按码 |
| --- | --- | --- |
| `lince` | 猞猁全拼 26 键 | `nihao` |
| `lince_14` | 猞猁全拼 14 键 | `BUGAO` |
| `lince_9` | 猞猁全拼九键 | `64426` |
| `double_pinyin` | 自然码 26 键 | `nihk` |
| `double_pinyin_14` | 自然码 14 键 | `BUGJ` |
| `double_pinyin_mspy` | 微软 26 键 | `nihk` |
| `double_pinyin_flypy` | 小鹤 26 键 | `nihc` |
| `double_pinyin_flypy_14` | 小鹤 14 键 | `BUGC` |

每个紧凑方案使用独立 prism，主词典仍为 `lince`。双拼先应用原有转换，再对两个位置派生合并码；全拼保留简拼及 u/v 兼容，去除 QWERTY 换位纠错，再逐位置派生。九键保留字面拼音分支，以大写派生分支映射数字，供 SDK 音节筛选约束使用。三套双拼采样与微软零声母见[专项评估](DOUBLE_PINYIN_COMPACT_COMPATIBILITY.zh-CN.md)。

## 键盘接入

[BuiltinCompactLayouts](../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/BuiltinCompactLayouts.kt) 显式登记全拼九键／14 键、自然码与小鹤 14 键；不会通过名称中是否包含 `9`／`14` 猜布局。微软双拼保留原 26 键。显式层、密码默认链和已配置的输入法 Rows 优先，紧凑布局在全局通用 `default` 回退之前使用。用户已有 `rime` 通用 Rows 仍优先，需要自行使用默认内置布局或配置匹配方案的行；应用不重写其文件。

14 键按 CyIME 的排列显示小写键面：`qw er ty ui op / as df gh jk l / ⇧ zx cv bn m ⌫`，不设独立分号键。第二排保留 5% 左缩进，AS、DF、GH、JK 同宽，各占 20%，L 占 15% 并延伸到右边缘。第三排大小写键和退格各占 15%，三个双字母键各占 20%，M 占 10%。底行依次为符号、数字、逗号、空格、句号、语言和回车；语言键仍尊重显示偏好。14 键使用完整键盘宽度，不预留左侧辅助栏；常规 QWERTY 标准排列保持不变。14 键与九键的主字号见[设计约定](../development/DESIGN.md)。

双字母点按发送大写代表码，左滑发送第一个小写字母，右滑发送第二个；上下滑直接提交键面对应的数字或符号，角标使用现有主题样式。第一、二排沿 CyIME 14 键约定显示数字 1–0 及半角常用符号；第三排显示 `、`／`……`、`：`／`～`、`！`／`《`、`？`／`》`。大小写键沿用单击 Shift、双击／长按锁定的行为，英文模式使用普通 QWERTY；中文紧凑编码仍以精确 keysym 绕过 Shift／Caps 改写，避免破坏大写代表码与小写精确码的区别。取消不输入，同次触摸只发一个动作。微软双拼仅提供 26 键，分号仍按其原方案规则输入。

九键主键面显示分词和 ABC–WXYZ，数字 1–9 作角标；点击 2–9 送数字编码，长按直接提交数字，1 点击送分词号、长按输入 1。右列从上到下为退格、重输、0；底行依次为地球、空格、`?123`、回车，地球和 `?123` 各为 PQRS 键宽的 2/3（主区宽的 18%），回车保持主区宽的 19%，空格自动填满剩余宽度。`?123` 复用现有数字／符号面板入口。重输经现有带输入 ticket 的串行按键队列调用引擎 `reset()`，只清当前未上屏组合输入，不删除已提交正文。

只有九键保留左侧 17% 的辅助栏，符号／音节列表连续贯通全部四行，不在栏底保留功能键；无编码时显示可滚动符号列表，四项可见，有编码时显示引擎音节。底行地球键在此内置布局始终显示，短按切换中英、长按打开方案菜单。复用现有音节目标、generation 和 tabsRevision 校验，不增加 owner、实时快照或前端数字缓冲。英文模式自动回到 QWERTY，密码按既有默认链处理；常规 QWERTY 的排列和语言键偏好不变。

在“基础 → 方案选择”直接点击方案条目，当前方案显示勾选标记。列表复用当前展示会话提交切换，避免选择弹框关闭时重建输入连接干扰切换；仍保留 owner 的输入代次及方案校验。

## 本轮保留与限制

紧凑方案保留中文词典、学习路径、简繁、表情、离线联想与统计 Lua 的敏感输入保护。原 26 键的四个 schema 不改写。紧凑模式未挂载英文混输、个人短语表、部件反查、Unicode／计算器等字面命令，避免大写代表码与原识别器冲突；英文使用中英切换。个人短语及 userdb 文件仍受现有安装／恢复规则保护。

模糊音／模型配置页和 QWERTY 邻键纠错仍只编辑原四方案，不能直接把紧凑方案加入名单而覆盖编码尾部。当前紧凑布局由内置代码定义，尚未提供保留左右动作的布局编辑副本；普通自定义布局编辑继续使用现行格式。分体沿通用行切分，没有专门的紧凑分体排列。

## 验证与后续验收

资源 Python 测试覆盖八方案清单、依赖闭包、许可、隐私、联想和确定性；JVM 覆盖默认／自定义／密码优先级、英文和方案切换、预览隔离、第二排键序、宽度与对齐、真实点击／左右滑／取消链及旧手势回归。完整资源触摸用例覆盖四个紧凑方案。锁定 SDK 的 `CompactLayoutsSdkTest` 使用生产生成 schema 和小词典验证四个紧凑方案部署、中文候选与提交、分词、混合精确输入、退格及九键音节选择。小词典结果不能替代完整词库与真实手机验收。

可复现入口（Java 17）：

```sh
python3 -m unittest discover -s tools/lince -p 'test_*.py' -v
./gradlew -PbuildABI=arm64-v8a :app:testDebugUnitTest --tests '*BuiltinCompactLayoutsTest' --tests '*LinceKeyboardRegressionTest' --tests '*CustomGestureViewSwipeTest' --tests '*TextKeyboardT9SourceTest' --tests '*AuxiliaryT9ModeTest'
python3 tools/check-junit-results.py
./gradlew -PbuildABI=arm64-v8a :app:assembleDebug
python3 tools/lince/bundle.py audit app/build/outputs/apk/debug/*.apk
python3 tools/verify-direct-rime-apk.py app/build/outputs/apk/debug/*.apk
python3 tools/lince/compact_sdk_fixture.py app/build/generated/lince-assets/bundled/rime-lince build/compact-sdk.zip
adb push build/compact-sdk.zip /data/local/tmp/lince-compact-sdk.zip
./gradlew -PdirectRimePrototype=true -PbuildABI=x86_64 :direct-rime:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=org.fcitx.directrime.CompactLayoutsSdkTest -Pandroid.testInstrumentationRunnerArguments.compactProfile=/data/local/tmp/lince-compact-sdk.zip
```

真实手机的窄屏、横屏、单手、浮动、分体、Direct Boot、升级数据保留和性能仍需单独验收；本轮 Debug 不是这部分证据。临时结果放在忽略的 `docs/testing/`，不以旧报告代替本次检查。
