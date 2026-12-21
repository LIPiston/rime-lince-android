# 双拼与紧凑布局兼容性评估

导航：[布局说明](README.md) · [实施计划](BUILTIN_COMPACT_LAYOUTS_PLAN.zh-CN.md) · [文档索引](../DOCUMENTATION.zh-CN.md)

更新日期：2026-12-21。状态：自然码与小鹤双拼 14 键已实施；微软双拼保留 26 键，暂不生成其 14 键变体。全拼／双拼方案和资源清单已按此收敛；双拼九键不在本轮范围。

## 结论与范围

自然码与小鹤双拼保留各自拼写规则并派生 14 键合并编码。微软规则中的分号会让键面和输入编码承担额外例外；按产品范围决定微软继续使用原有 26 键，先不加入微软 14 键。资源中的 `t9` 和历史 `lince_14jian` 都是全拼方案，不能通过切换键面让它们自动变成双拼；最新资源已移除 14 键，因此 Android 构建生成全拼九键／14 键及两套双拼 14 键。

14 键派生沿用原双拼转换，对两位编码分别增加合并键派生，同时保留小写精确输入；只为自然码与小鹤生成紧凑变体。紧凑键盘不设独立分号键，分号不进入拼写字母表；微软原 26 键规则仍可通过其既有键位输入自己的分号编码。九键需要独立的双拼读音消歧协议，留待后续。

原四方案保持不变。本轮资源规模为原四方案、全拼九键／14 键和自然码／小鹤双拼 14 键，共八个可选 schema；完整覆盖双拼九键会再增加三项，五笔按用户规划另行设计。

## 来源与资源刷新

Android 调查基线为 `ad3713712b5ee55ab3b965b5abe9aa7f4153900f`。本轮已将资源基线从 `3155ce2589dde44c9ba00a908304937c4abca3e4` 更新到 `31f952ae835f9a36c53f806bc5cfc09c00227f60`；移除微软 14 键后，当前资源序号为 14，两个固定子模块均已初始化。新提交删除 CyIME 14 键和打包适配，但三套双拼及采样字表字节不变，以下采样已按新提交重新执行；旧紧凑资源保存在历史取材目录。

三份真实来源为固定资源提交中的 [自然码](https://github.com/LIPiston/rime-lince/blob/31f952ae835f9a36c53f806bc5cfc09c00227f60/double_pinyin.schema.yaml)、[微软](https://github.com/LIPiston/rime-lince/blob/31f952ae835f9a36c53f806bc5cfc09c00227f60/double_pinyin_mspy.schema.yaml)、[小鹤](https://github.com/LIPiston/rime-lince/blob/31f952ae835f9a36c53f806bc5cfc09c00227f60/double_pinyin_flypy.schema.yaml)。CyIME 对照固定为 `0ff9003595212b67739f705707e5c8be073d3648`；SDK 固定提交及材料清单见[主计划](BUILTIN_COMPACT_LAYOUTS_PLAN.zh-CN.md)。后续资源 main 前移时，应重新比较这三份 algebra、紧凑方案及依赖，再重跑采样和资源工具检查。

## 现有编码的具体差异

三套主翻译器均使用 `dictionary: lince`，但各自使用独立 prism。方案头都声明 `input_scheme: double_pinyin`。双拼身份、字典身份与键盘排列需要分开表示，不能凭文件名后缀或中文名称决定所有能力。

| 检查项 | 自然码 `double_pinyin` | 微软 `double_pinyin_mspy` | 小鹤 `double_pinyin_flypy` |
| --- | --- | --- | --- |
| “你好”原码 | `nihk` | `nihk` | `nihc` |
| “你好”14 键纯点按（静态推导） | `BUGJ` | `BUGJ`（未随包） | `BUGC` |
| `qing` 原码 → 14 键静态推导 | `qy → QT` | `q; → Q;`（未随包） | `qk → QJ` |
| `ai` 的现有合法拼写 | `ai`、`al` | `al`、`ol` | `ai`、`ad` |
| `a` 的现有合法拼写 | `aa` | `aa`、`oa` | `aa` |
| `o` 的现有合法拼写 | `oo` | **`o`、`oo`** | `oo` |
| `ju` 的现有合法拼写 | `ju`、`jv` | `ju`、`jy` | `ju`、`jv` |
| `lv`／`lve` | `lv`／`lt` | `ly`／`lt`、`lv` | `lv`／`lt` |

这些样例按当前文件的规则顺序静态推导，表示拼写可达性，不表示候选存在、首选命中或输入延迟。全拼“你好”的 `64426`／`BUGAO` 与表中双拼编码长度不同，不能混用验收用例。

微软原规则派生 `o` 开头的零声母拼写，同时保留部分非 `o` 起始写法；自然码／小鹤也保留零声母原写与转换写法。因此不直接使用 CyIME 的自然码／微软键位表替换本项目 algebra。特别是“每个字固定两键”的原生或展示算法，必须覆盖微软单键 `o`，不能静默删除该拼写以迁就算法。

## 静态采样结果与局限

以下为实施前的静态调查，包含未采用的双拼九键和微软分号别名。采样读取固定资源中的 `cn_dicts/8105.dict.yaml`：8,757 条有效字音记录，去重为 414 种读音。研究脚本依序模拟三份原始 algebra 实际使用的 `erase`、`derive`、`xform`、`xlit`；保留派生分支，再分别映射到 14 键或电话数字分组。微软分号按 CyIME 做法试算为 `l`／`5`，**生产生成器没有采用这个别名，表中微软合并码统计不是本轮产品统计**。

| 方案 | 原始两键码数 | 14 键纯点按码数 | 14 键歧义码数／单码最多读音 | 九键两位码数 | 九键歧义码数／单码最多读音 |
| --- | --- | --- | --- | --- | --- |
| 自然码 | 423 | 182 | 140／4 | 64 | 64／11 |
| 微软 | 434 | 180 | 149／4 | 64 | 64／11 |
| 小鹤 | 423 | 178 | 140／4 | 64 | 64／11 |

“码数”按不同输入串计数；同一读音可有多码，故原码数可以超过读音数。该表只统计完整两位拼写，微软另有单键 `o`，没有并入表中。未启用模糊音，未按字频加权；不同分组的最大值也不表示整句候选数量。

具体歧义包括：三套 14 键的 `BU` 都可来自 `bi/bu/ni/nu`；小鹤 `GC` 可来自 `gao/gui/hao/hui`。自然码九键 `57` 对应 11 种读音。九键需要实用的读音筛选，不能仅验证“数字能出字”就验收。

另外按每一位“原小写／合并大写”的所有组合，对三套各 414 种读音的合法两位拼写进行集合比较；两位置派生与组合枚举一致。这个检查只证明研究模型中的映射完整性，不证明 librime 编译规则、拼写类型、分段、用户学习、模型排序或 Android 事件链正确。

本地可复核材料位于忽略目录 `build/upstream-keyboard/`：`sample-double-pinyin.py`、`double-pinyin-sampling.json` 及登记摘要的 `source-manifest.json`。在材料仍存在时可运行：

```sh
python3 build/upstream-keyboard/sample-double-pinyin.py
```

研究脚本不作为产品生成器；必要样例已转入 [CompactLayoutsSdkTest](../../direct-rime/src/androidTest/java/org/fcitx/directrime/CompactLayoutsSdkTest.kt)。414 种读音只是该字表覆盖范围，不能代表所有扩展词典、中英混合码、字母项或自定义码。

## CyIME 的可借鉴部分与不能直接套用的部分

| 证据 | 核对结果及本地适用范围 |
| --- | --- |
| [DoublePinyinScheme.kt](https://github.com/Cyletix/CyIME/blob/0ff9003595212b67739f705707e5c8be073d3648/app/src/main/java/com/kingzcheung/xime/settings/DoublePinyinScheme.kt) 的 `k14Schema()` | 在方案自身 algebra 之后派生第 0、1 两个位置；保留独立 prism、大写合并／小写精确约定。可借鉴生成顺序，基础规则必须换成本项目原规则。单个大写字母项先排除，避免与合并码冲突。 |
| 同文件 `semicolonOnL()`、`t9Digits()` | 当前实现支持分号方案，分别增加 `; → l` 与 `; → 5`。顶部“分号不生成九键／14 键”注释与当前调用及测试不一致，不能引用该注释作为不支持的结论。 |
| [DoublePinyinSchemes.kt](https://github.com/Cyletix/CyIME/blob/0ff9003595212b67739f705707e5c8be073d3648/app/src/main/java/com/kingzcheung/xime/settings/DoublePinyinSchemes.kt) 的 `writeSchema()` | 实际为普通双拼生成九键和 14 键变体；自带特殊布局的方案另走分支。当前项目只需明确登记三套，不必引入其整套动态方案编辑器和启动时生成机制。 |
| `t9Schema()`、[t9_processor.cc](https://github.com/Cyletix/CyIME/blob/0ff9003595212b67739f705707e5c8be073d3648/app/src/main/jni/librime-t9/src/t9_processor.cc) | `t9/double_pinyin: true` 改变字母约束、读音转双拼码和候选消费跨度。其整句解码路径与全拼不同，但仍使用 `t9_processor`、`t9_filter` 等组件；“只用拼写规则”不表示无插件依赖。 |
| [NineKeyFuzzyReadings.kt](https://github.com/Cyletix/CyIME/blob/0ff9003595212b67739f705707e5c8be073d3648/app/src/main/java/com/kingzcheung/xime/settings/NineKeyFuzzyReadings.kt) | 左栏按当前双拼的两码反查读音，不能直接复用全拼数字长度。此处仅作为交互与测试对照；本项目优先核实 SDK 的图约束，不在 Kotlin 另建一份引擎状态或用直接提交文本替代选择。 |
| [小鹤 14 键资产](https://github.com/Cyletix/CyIME/blob/0ff9003595212b67739f705707e5c8be073d3648/app/src/main/assets/rime_chinese/double_pinyin_flypy_14jian.schema.yaml) | `preedit_format` 只处理代表码显示，候选读音另有引擎／展示支持；不能把原 26 键的逆转换直接套到合并输入。其词模型、混输和专用纠错组件也不等于锁定 SDK 的能力。 |
| [DoublePinyinSchemeTest.kt](https://github.com/Cyletix/CyIME/blob/0ff9003595212b67739f705707e5c8be073d3648/app/src/test/java/com/kingzcheung/xime/settings/DoublePinyinSchemeTest.kt) | 已阅读逐音节、精确／合并混用、微软分号和九键分词用例。本轮未执行 CyIME 测试，也不将其结果转述为本项目通过。 |

微软分号别名有明确代价：`b;`（bing）与 `bl`（bai）在 `; → l` 后都会接受 `bl`，即使第一位滑为精确 `b` 也不能排除这类同码。因此本项目不生成微软 14 键、不设置分号别名；紧凑布局不设独立分号键，分号也已从紧凑方案的拼写字母表排除。

双拼一般仅两位需要合并派生，比把全拼多位置规则照搬过来范围更小；实际 prism 大小、部署耗时和输入延迟仍需测量。CyIME 在注释中给出的其他方案编译膨胀数据不属于本项目证据。

## Android 各层采样与落地

| 层面与入口 | 本轮处理与边界 |
| --- | --- |
| [资源生成器](../../tools/lince/compact_schemas.py)、[策略](../../rime/bundle-policy.json) | 明确登记八方案，四份紧凑 YAML 由固定资源生成；纳入依赖、隐私、联想和清单审计。微软双拼沿用原 26 键；旧 `t9`、`lince_14jian` 不入包。 |
| [TextKeyboard](../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/TextKeyboard.kt)、[内置排列](../../app/src/main/java/org/fcitx/fcitx5/android/input/keyboard/BuiltinCompactLayouts.kt) | 明确 schema → 排列映射，缓存身份包含紧凑 schema；ASCII 回普通键盘。保留强制层、密码和显式用户 Rows 优先级，内置紧凑键暂不提供可编辑 JSON 副本。 |
| [方案设置](../../app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/group/RimeSwitchPreferences.kt) | 沿引擎菜单按 ID 选择，名称标明码制与键数，八方案自动可选。 |
| [LinceInputSettings](../../app/src/main/java/org/fcitx/fcitx5/android/data/LinceInputSettings.kt) | 模糊音与模型编辑仍限定原四方案，避免写回整段 algebra 破坏紧凑编码尾部；紧凑变体暂不开放这些设置。 |
| [PinyinCorrection](../../app/src/main/java/org/fcitx/fcitx5/android/core/PinyinCorrection.kt)、[engine-correction.cpp](../../direct-rime/src/main/cpp/engine-correction.cpp) | QWERTY 邻键纠错仍限定原四方案，紧凑变体不沿用旧几何。 |
| [engine.cpp](../../direct-rime/src/main/cpp/engine.cpp)、`DirectRimeInteractionTargets` | 不把紧凑 schema 加入原四方案隐藏 tabs 的名单；沿现有读音目标与过期校验。真实 SDK 验证九键 `64` 可选 `ni` 且不提前上屏。 |
| [DirectRimeBackend](../../app/src/main/java/org/fcitx/fcitx5/android/core/DirectRimeBackend.kt) | T9 探测显式接受 `lince_9`，保留代次、敏感输入和学习隔离门控，不扩大到任意数字方案。 |
| [RimePersonalData](../../app/src/main/java/org/fcitx/fcitx5/android/data/RimePersonalData.kt)、安装／备份恢复 | 保留现有 userdb、个人短语、模型和统计保护；紧凑变体未挂载个人短语表，不重写原文件。 |
| [UvvStatistics](../../app/src/main/java/org/fcitx/fcitx5/android/data/stats/UvvStatistics.kt) | 原解析器接受新 schema ID；沿既有 Lua 记录与隐私覆盖，不新增 Android 采集器。 |

全部引擎动作沿用现有串行队列、唯一 native owner、dispatcher／scope；未另建实时快照、数字缓冲或前端选字状态机。

## 附属功能的实际范围

紧凑变体保留中文词典、学习路径、简繁、表情、联想和统计隐私保护，使用独立 prism。中文紧凑模式未挂载英文混输词表和个人短语表：这些表有自身编码，主 script translator 的 algebra 不会自动转换它们；原文本及学习数据仍受安装／恢复保护。

`U[a-f0-9]+`、`uU...`、`cC...` 与合并大写或混合精确码冲突，原 autocap、pin 等过滤器也依赖原 preedit。因此紧凑变体使用独立最小处理链，暂不开放部件反查、Unicode、计算器及字面帮助／统计命令。英文经中英切换进入普通键盘。没有把原功能无条件复制后宣称全部可用。

后续若扩展模糊音，规则顺序必须保持“拼音模糊 → 原双拼 → 紧凑映射”；模型配置与个人短语也须按变体单独核对后开放。实际学习持久化、模型排序、prism 大小、首次部署和输入延迟仍须专题验证，不能用静态采样或 CyIME 的数据代替。

## 验证入口与后续

资源测试核对八方案清单及闭包；`BuiltinCompactLayoutsTest` 检查默认／用户 Rows／密码优先级、切换与点击／左右滑／取消。真实锁定 SDK 的 `CompactLayoutsSdkTest` 覆盖四个紧凑 schema 的“你好”、混合精确输入、分词、退格、候选提交及九键读音筛选。完整包触摸用例为 `DirectRimeFrontendTest#compactKeyboardsTypeUsingFullBundledResources`，操作命令见[实施说明](BUILTIN_COMPACT_LAYOUTS_PLAN.zh-CN.md)。

双拼九键与五笔均不在本轮范围。若后续实现双拼九键，需要按原双拼跨度约束读音、覆盖微软单键 `o` 和分号，并验证部分上屏及剩余输入；不能在前端按固定两位擅自切段。

## 本轮证据边界

已完成固定来源调查、414 读音静态采样、三套两位精确／合并组合校验，以及生产调用和现有测试的横向核对。资源已更新到 `31f952a` 并重跑采样，编码统计不变；14 键生成的资源归属已按新提交调整。资源工具验证结果与未完成项同步记录在[主计划](BUILTIN_COMPACT_LAYOUTS_PLAN.zh-CN.md)。

自然码与小鹤双拼 14 键 schema、内置布局和资源清单已实施；微软双拼保留 26 键。验证范围以本次测试记录为准。真实手机、学习持久化和性能测试尚未完成。双拼九键仍是后续工作，不能从本轮 14 键结果外推。
