# 整段拼音纠错：方案与验证

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [实现契约](native/README.md#输入纠错) · [评测方法](tools/CORRECTION_EVALUATION.zh-CN.md) · [致谢与许可](CREDITS.zh-CN.md)

更新日期：2026-12-26。本文只保留现行方案、关键验证结论与待办；原始日志位于被忽略的 `docs/testing/` 与 `build/correction-study/`。

## 当前方案

- **搜索范围**：全拼按音节与 QWERTY 邻键代价搜索替换、漏打、多打与相邻颠倒；最长 24 字符、最多 3 次编辑、96 条拼写解释、native 24ms 软预算。双拼沿用原搜索。
- **搭配先验**：由包内基础词典派生的拼音搭配表仅重排后续探测顺序，保留原键盘搜索最优路径为首条探测；表缺失或损坏时回退原顺序。格式见[实现契约](native/README.md#输入纠错)。
- **竞争与打分**：中文分数为 `Rime 词句权重 − 6 × 键盘编辑代价`（非概率）。原拼写以零代价竞争；同文取最高分，最多展示 3 个纠错词，不固定第 2／第 7 位。
- **英文保护**：原生首选若为完整覆盖输入的明确英文／ASCII 词库词（忽略大小写去空白）且具备完整 `LC1` Phrase 覆盖元数据，则跳过纠错；较靠后的明确英文词阻止纠错插到它之前。单纯 raw-code 回显和前缀匹配不触发保护。
- **合法拼音与长句模型**：拼音可完整切分**不**额外加分或跳过纠错。可选 Qwen `.gram`（librime-octagram 搭配表）默认关闭，分别比较开／关。
- **一致性与提交**：评分来自同一私密／不学习探测会话（前 32 个原词按分数归并），选中时校验输入代次、完整覆盖与文字后再由真实 Rime 会话重组提交。

## 历史搜索优化基准（`heldout-v4`，232 条，100 条长度内错例）

对应已提交 `6427b460`（原固定位置口径，不代表当前候选竞争质量；宿主 librime 1.16.1，24ms 预算）：

| 模型 | 原前三命中 | 当前前三命中 | 原前八命中 | 当前前八命中 |
| --- | --- | --- | --- | --- |
| 关闭 | 31 | 正序 36／反序 35 | 31 | 正序 38／反序 37 |
| 开启 | 52 | 63 | 正序 53／反序 54 | 66 |

两种模型首选命中保持 2/100、5/100；72 条正常／保护输入零新增首选变化；60 条超长错例无新增纠错。因关闭组增量未达 `+8` 门槛，历史报告为 `ranking_gate=false`。

## 使用样本诊断（2026-12-25，`lince-correction-usage-v2`）

已曝光样本，仅作机制定位，不作验收真值（1,578 次选择 / 1,094 行 / 972 唯一拼音）：

| 口径（按 `count` 加权） | 结果 |
| --- | --- |
| `correctionOffered=true` | 1,229（77.9%；含菜单任意位置有纠错，不等于进入首屏） |
| `accepted_correction` | 65（占 offered 5.3%；文字改变 54，同文提升 11） |
| `kept_original_over_correction` | 1,101（89.6%；991 条选序号 0 原首选） |
| `raw_enter_over_correction` / `raw_enter` | 63 / 38（均为精确 ASCII 输入） |
| `no_correction_offered` | 311（299 条低于最小搜索长度） |
| 前缀删尾纠错 | 296（18.8%；accepted 15 中 10 条同文提升、5 条改字） |

宿主重放（`engine-replay-v1`）关键结论：
- 首个纠错词在序号 10 及以后的有 294 条、序号 3 及以后共 708 条；“高显示、低接受”主要是统计口径所致，暂不支持改权重或加合法拼音门控。
- `action(19)` 单次耗时接近软预算（均值 ~25.5ms，972 次中 ~880 次超过 24ms）。
- 前缀删尾是主要噪声类，但缺少意图标签无法安全一刀切抑制。

## 可选使用样本

开发者页“帮帮猞猁”提供两项完全独立、默认关闭、不参与备份与同步的本地诊断（排除密码、敏感、隐私、禁止学习和 Direct Boot 会话）：

1. **记录候选使用数据（`lince-correction-usage-v2`）**：`noBackupFilesDir/correction-usage`，上限 5,000 组，LRU 淘汰；按方案、原拼音、所选词、纠错拼音、序号、方式、切分状态、`correctionOutcome`、`commitScope`、`chosenScript` 等聚合累计；支持清空与手动导出 JSON。
2. **记录确认上屏日志（S1，`lince-short-session-capture-v1`）**：`noBackupFilesDir/short-session-capture/sessions.db`，手动持续开关（无自动倒计时），仅记单调序号、时间、方案、原拼音、确认文字、方式与序号（不读宿主前文或按键流）；默认保留 7 天、1,000 条、内容 512 KiB（库上限 1 MiB）；支持按会话查看、删除、隐私提示后导出与一键彻底删除。

## 后续方向

1. 在新导出协议中补记录**首个纠错位置／是否进入首屏**（不改写 v2 语义）。
2. 建立与已曝光样本隔离、带真实意图标签（额外按键、缩写、英文原样）的评测集，再评估前缀删尾噪声与 24ms 预算内的漏键／整句覆盖。

## 许可与研究来源

新增 Kotlin、Python、宿主 C++ 工具及测试沿用 `LGPL-2.1-or-later`；`lince_correction_score.lua` 为 `GPL-3.0-only`；拼音搭配表派生自包内 `base.dict.yaml`，沿用 GPLv3 及第三方条款（见[许可总览](CREDITS.zh-CN.md)与[许可审计](LICENSE_AUDIT.zh-CN.md#纠错搜索优化许可核对2026-12-22)）。

设计参考（未复制代码、模型或词库）：[CHIME](https://www.ijcai.org/Abstract/11/424)、[ACL 2014 联合图模型](https://aclanthology.org/P14-1142/)、[KNPTC](https://arxiv.org/abs/1805.00741)、[LatinIME AutoCorrectionUtils](https://github.com/LineageOS/android_packages_inputmethods_LatinIME/blob/lineage-20.0/java/src/com/android/inputmethod/latin/utils/AutoCorrectionUtils.java)、[Fcitx5 Android](https://github.com/fcitx5-android/fcitx5-android/tree/c190bae9ffa250d74c7689dd685793f60d1a627d)、[CJIME](https://github.com/onlyjco/CJIME/tree/c16065325c451675c210bc27d15c36abbb471508)、[CyIME](https://github.com/Cyletix/CyIME/tree/0ff9003595212b67739f705707e5c8be073d3648)、[清简](https://github.com/qingjian-team/qingjian/tree/f076ce3feff531726c18486e8624277ebf05d9d4)。
