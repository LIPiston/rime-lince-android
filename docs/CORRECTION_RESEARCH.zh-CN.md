# 整段拼音纠错：方案与验证

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [实现契约](native/README.md#输入纠错) · [评测方法](tools/CORRECTION_EVALUATION.zh-CN.md) · [致谢与许可](CREDITS.zh-CN.md)

更新日期：2026-12-22。本文保留当前方案、关键取舍及已有验证结论；本次文档整理未重跑业务测试。完整实验过程、产物摘要和失败日志保存在本地忽略的 `docs/testing/` 与 `build/correction-study/`。

## 当前方案

全拼用音节与 QWERTY 键盘代价搜索邻键替换、漏打、多打和相邻颠倒，允许整段多处误触。输入最长 24 字符、最多 3 次搜索编辑、96 个拼写解释；native 查询使用 24ms 软预算，单次已启动的 Rime 调用仍可能超时。

本轮仅优化预算内的探测顺序：从包内基础词典提取拼音搭配统计，保留原键盘搜索最优路径为首次探测，再用搭配先验排列其余路径。拼写集合和最终编辑代价不变；表缺失或损坏时回退原顺序，双拼沿用原搜索。生成格式、排序公式及加载入口见[实现契约](native/README.md#输入纠错)。

最终中文分数仍为 `Rime 词句权重 − 6 × 键盘编辑代价`，不是正确概率。同文保留最高分，过滤比最佳低超过 3 分的解释，最多显示 3 个纠错词；保留原始首选，最佳纠错在第 2 位，其余从第 7 位开始。选择时沿唯一 native owner 校验输入代次和完整覆盖，再交给 Rime 真实选词提交、学习。

## 拼音合法性与长句模型

**拼音可完整切分，不足以放宽抢首选。** 合法拼音也可能来自误触，正确拼写还可能需要同音选字；例如“我们在聊一会／我们再聊一会”不能靠改拼写解决。此前分差策略曾把正确的“这题要怎么做”替换为“这条怎么做”，因此继续把纠错作为可点击建议。

**长句模型保持可选，并分别比较开／关。** 可选 Qwen `.gram` 是 librime-octagram 的离线搭配表，不是运行时大语言模型推理。当前样本开启模型后覆盖更好，但历史上有“这题→这提”的退化；`woxihunxuexi` 的“我细菌学习”也曾因编辑代价更低而排在“我喜欢学习”之前。净收益不表示每条输入都改善，不默认开启模型，也不让模型独立决定首位。

## 最新质量结果

保护首条键盘路径后，在解码前冻结实现及参数，再使用 [heldout-v4.json](../tools/correction-eval/heldout-v4.json)：40 条原创正常短语、160 条确定性合成错例、32 条保护输入，共 232 条，与此前输入隔离。100 条错例在 24 字符限制内，60 条超长错例另列；两种模型分别采集正序、反序各一轮。

以下分母均为 **100 条长度内错例**，口径为宿主 librime 1.16.1 的 24ms 预算重放；宿主与 Android 锁定 SDK 分别验证。

| 模型 | 原搜索前三命中 | 当前前三命中 | 原搜索前八命中 | 当前前八命中 |
| --- | --- | --- | --- | --- |
| 关闭 | 31 | 正序 36／反序 35 | 31 | 正序 38／反序 37 |
| 开启 | 52 | 63 | 正序 53／反序 54 | 66 |

两种模型的首选命中分别保持 2/100、5/100；每轮每种模型的 72 条正常／保护输入均无新增首选变化。60 条超长错例未获本轮新增纠错。

预设门槛要求两种模型各至少增加 8 个前三命中、首选与前八不降、正常／保护首选零新增变化。开启组增加 11 条，关闭组仅增加 4–5 条，故两轮报告均为 **`ranking_gate=false`，未完整通过质量门槛**。修复前旧先验的较大增益不代表当前实现，不合并两种模型或两轮数字来宣称通过。

这些结果表示合成样本中可点击候选的覆盖改善；不代表真实用户准确率、手机误触率或端到端时延。合法输入、同音选择、漏键和超长输入仍有局限。

## 已有实现验证

以下记录对应 Android 基线 `9beb4fcaf05eb24f6e8692ea7f6fb9f58c8def98` 加未提交实现，固定资源 `31f952ae835f9a36c53f806bc5cfc09c00227f60`、基线资源序号 17；SDK 身份以[锁文件](../native/rime-sdk.lock.json)及本地产物记录为准。

| 检查 | 已有结果与实际范围 |
| --- | --- |
| JVM | 47 项目标测试通过，失败／错误／跳过均为 0，经 JUnit 检查器核对 |
| Python 工具 | 资源工具 45 项、评测工具 29 项通过 |
| 构建与审计 | ARM64、x86_64 Debug 及 AndroidTest 构建通过；实际 APK 的 75 项资源、先验、签名、native 白名单、16 KiB 对齐和锁定 SDK 静态链接核对通过 |
| Android | API 35 x86_64 KVM 模拟器上，先验资产、无模型前端、实际加载模型前端三项仪器各执行一次并通过；覆盖原始首选、纠错位置、完整选词提交、持续输入与过期目标拒绝 |
| 模型身份 | 有模型核对固定文件大小、SHA-256、全部部署参数和进程 `.gram` 映射；无模型确认未加载模型 |

最新 Debug APK 的 SHA-256：

| ABI | SHA-256 |
| --- | --- |
| arm64-v8a | `80b6b656691fbce10fd5b85c0106562f7894d26835536a9c206dd3d48f9375ca` |
| x86_64 | `560410e0981aa30565d9b69407c7ee3d41fdbb02770835c6848f4bede8878212` |

上述 APK 构建早于本次文档整理。原始证据在本地 `docs/testing/correction-round3-2026-12-21/REPORT.zh-CN.md` 与 `build/correction-study/round3/head-preserved-*`；未验证实体手机触摸、功耗或端到端时延，未构建 Release。

## 关键失败与后续方向

| 尝试或问题 | 保留的结论 |
| --- | --- |
| 按分差抢首选、将弱纠错后移 | 出现正常首选误改和前三命中损失，未采用；候选数量消融也未证明固定只留一条更好 |
| 降低音节惩罚、每拼写检查四条中文 | 第二轮独立集在 24ms 下没有新增命中；完整枚举才有小收益，不能用扩大预算替代优化 |
| 初版先验重排全部路径 | Android 开模型时，`wijinyianqulebeijinf → 我今天去了北京` 的目标拼写被延到第八条，预算先用尽；修复为保留原键盘最优路径第一，保留原断言的回归通过 |
| 测试后的证据汇总误报 | 三项仪器均通过，但汇总器将 YAML `"-14"` 与整数比较而失败；保留原失败 JSON，由严格整数校验器复核原始输出，另存成功证据 |

后续优先研究预算内的漏键覆盖和受限多整句解码，继续保护原始首选。再次改算法时，已看过的 v4 只能用于开发／回归；须另建独立语料、预先冻结门槛，并分别验证模型开关及真实 Android 选词契约。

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
