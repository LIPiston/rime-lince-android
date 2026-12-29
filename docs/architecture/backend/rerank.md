# 个人上下文候选定序

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [后端总览](README.md) · [架构总览](../README.md) · [运行时与上下文](runtime.md) · [方案与资源](schemas.md)

静态通用词对表已从 Android 运行时、资产和维护工具中移除。`PersonalContextPreferenceStore` 只在普通非隐私 `lince` 会话中，利用已获 native 许可的宿主短前文，对正在输入的同音同码候选做个人条件定序。原生 Rime 顺序仍是基础顺序，没有个人证据时完全保留。

| 节点 | 责任 |
| --- | --- |
| `DirectRimeBackend.computeActiveContextPermutation` | 唯一 owner 检查会话和宿主许可，在第一页、无纠错覆盖时计算个人候选顺序。 |
| `PersonalContextPreferenceStore` | 保存有界、按时间衰减的 `(context, candidate)` 证据；文件为 `noBackupFilesDir/personal-context-prefs/pairs.tsv`。 |
| `ActivePersonalOrderMap` | 绑定真实 native 序号、generation、candidateVersion、页码和方案，保证用户点选展示候选时仍提交正确的原生候选。 |
| `HostContextCollector` | 每个普通输入组合最多读取一次光标前连续汉字；native 隐私许可无效时不读取。 |

仅单字前文中的常见虚词不触发定序；至少两个有效汉字的尾部上下文仍可用。主动选择非首位候选每次加 `1.5`，接受首位每次加 `0.25`；对同一上下文中等码点长度的既有竞争首选乘 `0.6`。候选需达到至少两次选择和 `1.5` 分，且领先原 Top-1 至少 `0.5` 分才会翻转；长度按 Unicode 码点比较。容量上限为 2000 条，半衰期 30 天。

排序无用户可见开关，解锁后默认启用；“智能增强”保留清空入口。密码／PIN／敏感编辑器、`NO_PERSONALIZED_LEARNING`、Direct Boot、Rime `private_mode`／`_no_learning`、内部面板、纠错覆盖和无效宿主权限路径均不读取或写入。

`lince-correction-prior.bin` 与本功能无关：它是 `PinyinCorrectionPrior` 使用的音节搭配搜索先验，继续保留。Qwen `.gram` 长句模型及 `translator/contextual_suggestions` 属于 Rime 模型配置，见[方案与资源](schemas.md)。个人联想学习补充空编码时的接续词，不改正在输入的候选排序，见[方案联想维护](../../development/PREDICTION.zh-CN.md)。

回归入口：`PersonalContextPreferenceStoreTest`、`HostContextInputServiceTest`、`SettingsEntryNavigationTest`、`DirectRimePublicationContractTest`。
