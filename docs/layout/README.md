# 猞猁拼音键盘布局

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [界面约定](../development/DESIGN.md)

本文档说明本地布局编辑、JSON 格式、按键动作及手机与网页编辑器的差异。修改前确认目标 profile、条目及普通／分体排列，保留未知字段；预览、保存文件和启用 profile 是不同操作。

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

示例见 [最小布局](examples/00-minimal.json)、[QWERTY](examples/01-qwerty.json)、[层与分体](examples/02-layers-split.json)、[按键字段](examples/03-key-features.json)和[编辑网格](examples/04-editing-grid.json)。普通编辑器保存和撤销重做均在本机完成。

实现与后续验收见[内置九键与 14 键实施计划](BUILTIN_COMPACT_LAYOUTS_PLAN.zh-CN.md)，包含固定上游来源、CyIME 实现取材、资源／键位适配及验证安排。

当前自然码、微软、小鹤的编码采样、兼容边界和分期建议见[双拼与紧凑布局兼容性评估](DOUBLE_PINYIN_COMPACT_COMPATIBILITY.zh-CN.md)。
