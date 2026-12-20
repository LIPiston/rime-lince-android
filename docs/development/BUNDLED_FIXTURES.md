# 历史随包资源夹具

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [资源升级规则](../RULES.zh-CN.md)

[google-icon-theme-before-20261117.json](../../app/src/test/resources/bundled/google-icon-theme-before-20261117.json)
保留了本仓库 `967f9b153` 中未经修改的 `谷歌.json`，历史路径为
`app/src/main/assets/bundled/icon_themes/谷歌.json`。这是移除语言切换图标槽位前的版本，曾用于模拟已安装的旧版资源，验证升级替换与用户修改保护。

该夹具为 68,073 字节，SHA-256 为
`1428a57ea4d63793f0331ead33ca36a48346333321e1a4dc07616b838e671cb6`。
保留原始 LF 字节，不重新格式化或转换换行符。

当前状态：谷歌图标主题的相关升级用例已在 `717a7ab2f` 移除，现行生产代码和测试不再读取此夹具。文件及本说明保留用于来源追溯，不代表当前仍有对应回归覆盖；若后续清理闲置夹具，应同步删除本说明及索引、源码归档清单中的入口。
