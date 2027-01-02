# 方案与资源节点

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [后端总览](README.md) · [架构总览](../README.md) · [运行时与上下文](runtime.md) · [个人上下文候选定序](rerank.md) · [更新链路](../updates.md)

## 资源基线

当前 `rime/rime-lince` Gitlink 为 `72c0560`，`rime/bundle-policy.json` 的 `resourceEpoch` 为 `31`。本地生成以 Gitlink 固定基线为准，CI／发行另按资源快照流程固定提交。SDK 锁摘要也参与资源清单摘要，切换锁定 SDK 时须递增资源序号以保留升级顺序。

`LinceInputSettings` 启用 Qwen 长句模型时采用上游 `helper.sh` 的模型参数及默认开启的 `translator/contextual_suggestions`。方案设置按当前 Rime profile-manager 的工作目录检查 `qwen-zh-hans.gram` 文件大小与固定 SHA-256，因此可识别从旧版本继承的有效模型；模型已就绪时下载项灰显但仍可点，2.5 秒内连续点击 5 次会进入现有覆盖下载与校验流程。Android 个人上下文偏好在解锁后默认启用，个人联想学习默认关闭；个人偏好只在隐私许可有效时读取独立本机记录，并用[个人上下文候选定序](rerank.md)中的分差与同码长度规则调整候选。纠错搜索的 `lince-correction-prior.bin` 是独立音节搭配先验。模型仍由方案设置下载，资源包不内置 `.gram` 文件。

资源策略包含 `double_pinyin_shoudao`，以及其依赖 `melt_eng_shoudao`、`radical_pinyin_shoudao`。`double_pinyin_shoudao.schema.yaml` 组合首道英文派生和部件拆字辅码。

## Android 双拼预编辑

`rime/android/double_pinyin_preedit.lua` 使用共享选项 `double_pinyin_preedit`：关闭时保留实际按键原码，开启时用当前候选词典编码解码为全拼。`tools/lince/bundle.py` 将 Lua overlay 和保存开关注入自然码／小鹤 26、14 键及首道双拼 schema；默认不写入该选项，因此默认显示原码。

前端与后端节点必须同步：

| 节点 | 作用 |
| --- | --- |
| `DirectRimePresentation` | 统一双拼方案的候选展示策略，首道也隐藏候选注释。 |
| `PinyinCorrection` | 将首道纳入双拼纠错支持，并保持成对按键约束。 |
| `LinceInputSettings` | 方案设置、首道模型和规则入口。 |
| `DoublePinyinKeyboardHints` | 首道声母／韵母提示映射。 |
| `TextKeyboard` | 仅对已支持的双拼 schema 刷新键盘提示。 |
| `SchemeSelectionPreferences` | 将首道作为独立方案卡片展示。 |
