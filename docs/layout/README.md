# 猞猁拼音键盘布局

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [界面约定](../development/DESIGN.md)

当前版本已移除键盘自定义组、搜索及快捷动作入口，保留布局加载、管理与编辑器实现和用户数据。文本编辑面板固定使用原生内置界面。本文档记录保留实现的 JSON 格式、按键动作及手机与网页编辑器的差异，不能据此推断这些编辑入口当前开放。修改前确认目标 profile、条目及普通／分体排列，保留未知字段；预览、保存文件和启用 profile 是不同操作。

| 内容 | 维护入口 |
| --- | --- |
| 根结构、方案、层、分体与辅助栏 | [格式](references/format.md) |
| 键型、显示、颜色、权重与合成覆盖 | [按键](references/keys.md) |
| 手势、宏、KeyRef 与层切换 | [动作](references/actions.md) |
| 导入、保存、启用及网页差异 | [配置](references/configuration.md) |
| 编辑网格、工具栏与长按菜单 | [特殊布局](references/special-layouts.md) |
| 报错与局部修改 | [排错](references/troubleshooting.md) |
| 源码与固定历史来源 | [来源](references/sources.md) |
| 自动化与设备检查 | [验证](references/verification.md) |

示例见 [最小布局](examples/00-minimal.json)、[QWERTY](examples/01-qwerty.json)、[层与分体](examples/02-layers-split.json)和[按键字段](examples/03-key-features.json)。保留的普通编辑器实现在本机保存和撤销重做。

当前方案与双拼预编辑适配节点见[方案与资源节点](../architecture/backend/schemas.md)。
