# Android 联想来源与迁移

2026-12-24，LIPiston 将联想专用实现从 `LIPiston/rime-lince` 的固定提交
`ccd6f1d9128b4eb1638f396641ca434f972c7dcf` 提取到 `rime-lince-android`。
原文件、原始 SHA-256 和目标路径登记在 [迁移清单](source-migration.json)。

- `rime/android/prediction/runtime/` 维护可选补丁及四个 Lua 模块，包含已有 Android
  退格、持久开关和手工接续适配。运行仍使用现有 Rime predictor 和原生选择接口。
- `tools/lince/prediction/` 维护数据构建、固定来源、宿主测试及实验夹具；不进入运行目录。
- 以词定字 `lua/select_character.lua` 是基础方案功能，继续保留在 `rime-lince`。
  上游清理后不再含联想通知属性；Android 生成副本单独注入联想所需的提交通知，
  不删除或替换以词定字实现及其长句处理。
- 迁移时实验个人学习模块保持未启用；当前 Android overlay 已接入默认关闭的个人联想开关、owner 授权和编辑器提交确认，详见[学习与验证](../../../docs/development/PREDICTION.zh-CN.md)。迁移本身不等于通过设备性能验收。

原实现按 GPL-3.0-only 提供；其中历史适配和手工接续来自 LufsX 及其贡献者。
保留 [LufsX 原始归属与修改声明](LufsX-rime-NOTICE.txt)和
[GPL 第 3 版完整正文](LufsX-rime-GPL-3.0.txt)。原声明中的 `others/scripts/`、
`others/prediction/` 是原仓库路径，当前对应上述 Android 源码目录。
处理器原先文件头中 `others/docs/licenses/` 的许可现在随 APK 放在本目录。
以词定字的 BlindingDark／雾凇来源及 LGPL-3.0 声明继续随基础资源保留。

冻结公共统计库、来源摘要、逐句署名和二进制未因迁移重新生成，仍以本目录
`manifest.json` 为准。Tatoeba 数据按 [CC BY 2.0 France 声明](Tatoeba-NOTICE.txt)
保留各句作者、来源和修改记录；数据许可不由工具代码许可替代。
重建工具会记录迁移后的脚本摘要，不将新工具冒充旧构建身份。

这次迁移只改变维护归属，不证明候选质量、Android 时延或功耗提升。
