# 整段拼音纠错：方案与验证

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [实现契约](native/README.md#输入纠错) · [评测方法](tools/CORRECTION_EVALUATION.zh-CN.md) · [致谢与许可](CREDITS.zh-CN.md)

更新日期：2026-12-22。本文保留当前方案、关键取舍及按版本区分的验证结论。完整实验过程、产物摘要和失败日志保存在本地忽略的 `docs/testing/` 与 `build/correction-study/`。

## 当前方案

全拼用音节与 QWERTY 键盘代价搜索邻键替换、漏打、多打和相邻颠倒，允许整段多处误触。输入最长 24 字符、最多 3 次搜索编辑、96 个拼写解释；native 查询使用 24ms 软预算，单次已启动的 Rime 调用仍可能超时。

此前的搜索优化保留：从包内基础词典提取拼音搭配统计，保留原键盘搜索最优路径为首次探测，再用搭配先验排列其余路径。拼写集合和最终编辑代价不变；表缺失或损坏时回退原顺序，双拼沿用原搜索。生成格式、排序公式及加载入口见[实现契约](native/README.md#输入纠错)。

最终中文分数为 `Rime 词句权重 − 6 × 键盘编辑代价`，不是正确概率。原拼写按零编辑代价参加竞争；同文取最高分，最多显示 3 个纠错词，不再固定第 2／第 7 位，也不按纠错专用分差裁剪。纠错词可成为首选，空格确认当前高亮候选。原始候选顶部若有完整覆盖输入的英文／ASCII 词库词（忽略大小写并移除候选空白后匹配，例如 `github` 对应 `GitHub`、`gists` 对应小写词库词），本次不生成纠错覆盖；还须在私密探测会话找到同文候选的完整 `LC1` Phrase 覆盖元数据；单纯 raw-code 回显没有该元数据，非 ASCII 候选和前缀匹配也不触发保护。较靠后的明确英文词保留原生顺序，并阻止纠错插到它之前。此规则只保护词库明确匹配，不按“拼音可切分”跳过纠错，因此“我们在聊一会／我们再聊一会”的中文竞争仍按原分数处理。

评分从同一私密／不学习探测会话取得，前 32 个原词保留原生相对顺序并按分数归并纠错词；同分优先原词，完整解释优先于有明确覆盖信息的前缀解释。无评分的外部方案保留原菜单。选择纠错时仍校验输入代次、完整覆盖和文字，再由真实 Rime 会话重组选词、提交与学习。分页、预览和绝对序号映射见[实现契约](native/README.md#输入纠错)。

## 拼音合法性与长句模型

**拼音可完整切分，不额外加分或放宽判断。** 合法拼音也可能来自误触，正确拼写还可能需要同音选字；例如“我们在聊一会／我们再聊一会”不能靠改拼写解决。此前分差策略曾把正确的“这题要怎么做”替换为“这条怎么做”，该失败仍是回归风险；当前竞争使用词句权重和编辑代价，没有单独的合法拼音抢首选规则。

**长句模型保持可选，并分别比较开／关。** 可选 Qwen `.gram` 是 librime-octagram 的离线搭配表，不是运行时大语言模型推理。当前样本开启模型后覆盖更好，但历史上有“这题→这提”的退化；`woxihunxuexi` 的“我细菌学习”也曾因编辑代价更低而排在“我喜欢学习”之前。净收益不表示每条输入都改善，不默认开启模型，候选竞争仍计入键盘编辑代价。

## 搜索优化的历史质量结果

以下为已提交搜索优化 `6427b460` 的历史结果，使用原固定候选位置；不代表本次候选竞争的质量。

保护首条键盘路径后，在解码前冻结实现及参数，再使用 [heldout-v4.json](../tools/correction-eval/heldout-v4.json)：40 条原创正常短语、160 条确定性合成错例、32 条保护输入，共 232 条，与此前输入隔离。100 条错例在 24 字符限制内，60 条超长错例另列；两种模型分别采集正序、反序各一轮。

以下分母均为 **100 条长度内错例**，口径为宿主 librime 1.16.1 的 24ms 预算重放；宿主与 Android 锁定 SDK 分别验证。

| 模型 | 原搜索前三命中 | 当前前三命中 | 原搜索前八命中 | 当前前八命中 |
| --- | --- | --- | --- | --- |
| 关闭 | 31 | 正序 36／反序 35 | 31 | 正序 38／反序 37 |
| 开启 | 52 | 63 | 正序 53／反序 54 | 66 |

两种模型的首选命中分别保持 2/100、5/100；每轮每种模型的 72 条正常／保护输入均无新增首选变化。60 条超长错例未获本轮新增纠错。

预设门槛要求两种模型各至少增加 8 个前三命中、首选与前八不降、正常／保护首选零新增变化。开启组增加 11 条，关闭组仅增加 4–5 条，故两轮报告均为 **`ranking_gate=false`，未完整通过质量门槛**。修复前旧先验的较大增益不代表当前实现，不合并两种模型或两轮数字来宣称通过。

这些结果表示合成样本中可点击候选的覆盖改善；不代表真实用户准确率、手机误触率或端到端时延。合法输入、同音选择、漏键和超长输入仍有局限。

## 本轮候选竞争与采集验证

本轮未提交覆盖在 Android API 35／x86_64 KVM 模拟器通过候选竞争回归，分别使用内置资源与开启 Qwen 长句模型的固定夹具；后者核对实际 `.gram` 映射、文件摘要和部署参数。覆盖最多三个纠错词、完整句子重组选词、持续输入、旧显示菜单点击及新组合拒绝过期目标。这是行为回归，尚未重做候选竞争的独立质量评测，也没有实体手机性能结论。

“帮帮猞猁”通过普通候选／空格／数字选择记数、纠错拼音来源、关闭停止采集、隐私／敏感／禁止学习排除、过期选择不记录和 JSON 导出的真实引擎链路验证；界面验证开启确认、关闭、取消文档导出与离线致谢／许可。SQLite 聚合、上限淘汰、清空重开、合法拼音语法及相关候选／设置 JVM 测试共 76 项通过，ASAN／UBSAN 原生契约 3 项通过，Debug 构建及 APK／链接审计覆盖 ARM64 和 x86_64。

另有 6 项现有许可页面 JVM 测试因 AboutLibraries 14.2.1 的 Java 21 字节码无法在规定的 Java 17 环境加载而失败，未计入上述 76 项；Android 上的许可页面及离线正文已单独通过。期间失败及最终证据保留在本地 `build/candidate-competition/`，不把历史固定位置的质量数字用于本轮竞争结论。

## 搜索优化的历史实现验证

以下为候选竞争之前的验证范围。

以下记录对应 Android 基线 `9beb4fcaf05eb24f6e8692ea7f6fb9f58c8def98` 加未提交实现，固定资源 `b8d3997e6e25e1bf1488ad2cc6b120b61b50d416`、基线资源序号 17；SDK 身份以[锁文件](../native/rime-sdk.lock.json)及本地产物记录为准。

| 检查 | 已有结果与实际范围 |
| --- | --- |
| JVM | 47 项目标测试通过，失败／错误／跳过均为 0，经 JUnit 检查器核对 |
| Python 工具 | 资源工具 45 项、评测工具 29 项通过 |
| 构建与审计 | ARM64、x86_64 Debug 及 AndroidTest 构建通过；实际 APK 的 75 项资源、先验、签名、native 白名单、16 KiB 对齐和锁定 SDK 静态链接核对通过 |
| Android | API 35 x86_64 KVM 模拟器上，先验资产、无模型前端、实际加载模型前端三项仪器各执行一次并通过；覆盖原始首选、纠错位置、完整选词提交、持续输入与过期目标拒绝 |
| 模型身份 | 有模型核对固定文件大小、SHA-256、全部部署参数和进程 `.gram` 映射；无模型确认未加载模型 |

当时 Debug APK 的 SHA-256：

| ABI | SHA-256 |
| --- | --- |
| arm64-v8a | `80b6b656691fbce10fd5b85c0106562f7894d26835536a9c206dd3d48f9375ca` |
| x86_64 | `560410e0981aa30565d9b69407c7ee3d41fdbb02770835c6848f4bede8878212` |

上述 APK 构建早于本次文档整理。原始证据在本地 `docs/testing/correction-round3-2026-12-21/REPORT.zh-CN.md` 与 `build/correction-study/round3/head-preserved-*`；未验证实体手机触摸、功耗或端到端时延，未构建 Release。

## 关键失败与后续方向

| 尝试或问题 | 保留的结论 |
| --- | --- |
| 早期按分差抢首选、将弱纠错后移 | 曾出现正常首选误改和前三命中损失；不能用当时的固定位置结果证明本次竞争有效 |
| 降低音节惩罚、每拼写检查四条中文 | 第二轮独立集在 24ms 下没有新增命中；完整枚举才有小收益，不能用扩大预算替代优化 |
| 初版先验重排全部路径 | Android 开模型时，`wijinyianqulebeijinf → 我今天去了北京` 的目标拼写被延到第八条，预算先用尽；修复为保留原键盘最优路径第一，保留原断言的回归通过 |
| 测试后的证据汇总误报 | 三项仪器均通过，但汇总器将 YAML `"-14"` 与整数比较而失败；保留原失败 JSON，由严格整数校验器复核原始输出，另存成功证据 |

后续优先研究预算内的漏键覆盖和受限多整句解码，核对候选竞争的正常输入误改。再次改算法时，已看过的 v4 只能用于开发／回归；须另建独立语料、预先冻结门槛，并分别验证模型开关及真实 Android 选词契约。

## 研究来源

以下来源用于设计比较，没有复制其代码、模型、词库或论文正文；外部准确率不作为本项目结果。

| 来源 | 采用的启发与边界 |
| --- | --- |
| [CHIME（IJCAI 2011）](https://www.ijcai.org/Abstract/11/424)、[ACL 2014 联合图模型](https://aclanthology.org/P14-1142/)、[KNPTC](https://arxiv.org/abs/1805.00741) | 联合考虑键盘噪声、拼音切分与中文解释；未移植模型或数据 |
| [LatinIME AutoCorrectionUtils](https://github.com/LineageOS/android_packages_inputmethods_LatinIME/blob/lineage-20.0/java/src/com/android/inputmethod/latin/utils/AutoCorrectionUtils.java) | 展示建议与自动接受分别决策；英文阈值不能直接用于中文 |
| [Fcitx5 Android `c190bae9`](https://github.com/fcitx5-android/fcitx5-android/tree/c190bae9ffa250d74c7689dd685793f60d1a627d)／[libime `7bb7094b`](https://github.com/fcitx/libime/tree/7bb7094b6eab4e716a33f0830a2975aa3c65fcff) | 固定 Chinese addons `eee44d8c55f6cc4ce01fdb1fda4b67a89bce289f` 的拼音调用链使用音节邻键映射，libime 在解码路径保留纠错标记；不是 UI 枚举整句直接提交 |
| [CJIME `c1606532`](https://github.com/onlyjco/CJIME/tree/c16065325c451675c210bc27d15c36abbb471508) | `RimeDictionary.patch` 区分原始、模糊和纠错读音，保护完整原始路径；邻键几何由 JNI 传入，并限制工作量 |
| [CyIME `0ff90035`](https://github.com/Cyletix/CyIME/tree/0ff9003595212b67739f705707e5c8be073d3648) | 主线 `TypoCorrection.kt` 是直接输入路径的非中文纠正；中文对照使用 CJIME 补丁 |
| [清简 `f076ce3f`](https://github.com/qingjian-team/qingjian/tree/f076ce3feff531726c18486e8624277ebf05d9d4) | `engine/correcting.rs`、`correction/costs.rs` 联合比较解码与编辑代价，分别处理合法拼音保护与原始路径；其分数尺度不能照搬 |

## 许可范围

新增 Kotlin、Python、宿主 C++ 工具及测试沿用 LGPL-2.1-or-later；既有 Android 纠错 Lua 为 GPL-3.0-only。拼音搭配表由包内 `base.dict.yaml` 派生，沿用基础词库的 GPLv3 与可识别第三方条款，保留来源、修改说明及原有来源缺口。可选模型、词库与 SDK 继续适用各自声明，详见[许可总览](CREDITS.zh-CN.md)和[本轮许可核对](LICENSE_AUDIT.zh-CN.md#纠错搜索优化许可核对2026-12-22)。

## 可选使用样本

开发者页面的“帮帮猞猁”组提供默认关闭的候选使用记录、独立 JSON 导出和清空操作。开启需明确确认；开关和数据库放在 `noBackupFilesDir/correction-usage`，不随设置恢复、备份或 Rime 同步传播。由唯一引擎 owner 在选择前核对原生 generation／revision 与隐私选项，选择后只把文字匹配的成功提交交给有界 IO 队列；关闭时不读取原始拼音。支持中文、英文／ASCII 和混合候选、Enter 原始拼音上屏，以及整段或部分选词提交；保留普通候选以比较纠错接受率，不只采集纠错词。

导出格式 `lince-correction-usage-v2` 按方案、原拼音、所选词、纠错拼音、候选绝对序号（从 0 开始）、选择方式、拼音切分状态、自动纠错开关、纠错是否展示、纠错结果分类、首条纠错拼写／文字、原生首选、提交范围、文字脚本类型和忽略大小写的原拼音精确匹配状态分组累计。`correctionOutcome` 区分 `accepted_correction`、`kept_original_over_correction`、`raw_enter_over_correction`、`raw_enter` 和 `no_correction_offered`；`commitScope` 为 `whole`／`partial`；`chosenScript` 为 `cjk`／`ascii`／`mixed`／`other`。`pinyinSyntax` 的 `segmentable`／`not_segmentable` 只表示全拼音节表能否完整切分；双拼记 `unknown_double_pinyin`，全部样本的意图正确性均未知，不能把普通词当作正确标签或把合法拼音当作没有误触。最多 5000 组，淘汰最久未使用组并累计 `evictedSelections`；IO／队列失败累计本进程 `droppedThisProcess`。v1 数据库在本地事务迁移并保留已有统计计数；旧数据没有的纠错上下文以空值或基于旧纠错字段的默认分类回填。导出不含日期、编辑器信息或逐键轨迹；排除密码、敏感、隐私、禁止学习和 Direct Boot 会话。数据及用户选择的导出目的地见[隐私政策](PRIVACY.zh-CN.md)。

同组的「记录确认上屏日志」（S1）与上述聚合记录完全分离：独立目录 `noBackupFilesDir/short-session-capture`、独立开关文件 `consent`、独立 SQLite 文件 `sessions.db` 与导出格式 `lince-short-session-capture-v1`。默认关闭，开启需用户明确确认；开启后持续记录直到手动关闭，切换输入框后继续生效，不设倒计时自动停止。仍沿用 `DirectRimeBackend` 唯一 owner 的默认拒绝门控与确认上屏校验（`result.ready && result.generation == inputSession && result.commit == chosen`），仅记录单调递增序号、墙钟时间、方案 ID、原始拼音组合、确认上屏文字、选择方式及必要候选序号，不读取宿主前文、其他应用内容、剪贴板、未提交按键流、包名或删除前正文；密码、敏感字段、`IME_FLAG_NO_PERSONALIZED_LEARNING`、方案 `private_mode`／`_no_learning`、内部输入面板和 Direct Boot 零写入。默认保留 7 天、最多 1000 条、内容上限 512 KiB（数据库文件上限 1 MiB），支持按会话查看、单独删除、导出前隐私风险确认（提示可能含个人聊天／隐私内容）与一键关闭并彻底删除；不自动上传，不进入 Android 备份、Rime userdb 或 WebDAV。
