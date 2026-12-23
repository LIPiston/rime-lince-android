# 移除微软双拼子模块交接计划

本计划最初供资源子模块 agent 执行。子模块现已完成并推送，当前 GitHub `main` 为 `b8d3997e6e25e1bf1488ad2cc6b120b61b50d416`；文档保留完整步骤和验收证据，便于交接复核。Android 主仓已移除 `double_pinyin_mspy` 的展示、纠错支持和清单入口。

## 目标

删除微软双拼方案及其专属 algebra、默认方案列表、联想／预测引用、测试样例和仅服务于该方案的文档说明。保留自然码 `double_pinyin` 与小鹤 `double_pinyin_flypy` 的完整能力和许可来源。

## 执行步骤

1. 在子模块当前分支先检查 `git status --short --branch`、`git log -1`、`git submodule status`，阅读子模块 `AGENTS.md`。
2. 从 `default.yaml` 的默认 schema 列表和方案说明中删除 `double_pinyin_mspy`，删除专属方案文件（通常是 `double_pinyin_mspy.schema.yaml`）及仅由它引用的配置段。
3. 检查 `melt_eng.schema.yaml`、`radical_pinyin.schema.yaml`、预测／联想补丁、Plum 配方和同步脚本，删除微软专属引用；不要删除自然码、小鹤仍共用的 algebra、词典或 Lua 资源。
4. 用 `rg -n 'double_pinyin_mspy|微软双拼|algebra_double_pinyin_mspy'` 扫描生产配置、脚本、测试和维护文档。历史评估可以保留事实，但要标为历史或更新当前范围。
5. 更新资源清单及资源策略的 schema 列表和数量，递增资源版本／epoch，重新生成 Android 资源副本；不得把个人配置、userdb、缓存或生成目录写进提交。
6. 运行子模块自己的 schema 解析、部署、预测引用和许可检查；用自然码、小鹤、全拼各一组实际输入回归，确认默认方案列表无微软项。
7. 将提交 SHA、删除文件清单、资源清单摘要、测试命令和未覆盖范围回传给 Android agent。Android 侧随后更新 Gitlink、`bundle-policy.json`、设备迁移测试和文档，并重新运行 Debug 资源检查。

## 验收条件

- 子模块生产文件和默认方案列表不再引用微软双拼。
- 自然码、小鹤及全拼可部署、可切换、可输入。
- 资源清单、策略版本、许可证索引和测试结果相互一致。
- 旧设备升级后若当前选择是微软双拼，应用能回退到仍可用的内置方案，并在迁移证据中记录该回退。
