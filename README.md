# 猞猁拼音 Android

<img src="branding/lince-icon.png" alt="猞猁拼音" width="96" height="96">

猞猁拼音是一款 Android 中文输入法，基于[中州鹅](https://github.com/SandyYuR/Zhongzhou-Goose)与 [Fcitx5 Android](https://github.com/fcitx5-android/fcitx5-android)，内置 librime 引擎和[猞猁输入方案](https://github.com/LIPiston/rime-lince)，日常中文输入可离线使用。

- 全拼支持 26／14／9 键，自然码与小鹤双拼支持 26／14 键；在“基础 → 方案选择”切换。内置双拼的候选栏和展开列表均隐藏候选注释。
- 支持简繁转换和 Emoji；26 键方案另提供中英文混输和部件拆字反查。拼音状态下可配合大小写锁定输入「周五给 Alex 发 PDF」。紧凑布局的英文使用中英切换，具体范围见[布局说明](docs/layout/BUILTIN_COMPACT_LAYOUTS_PLAN.zh-CN.md)。
- 26 键方案默认开启自动纠错，可在设置中关闭。全拼支持整段多处误触、漏打、多打和字母颠倒（如 `mekiyou → meiyou`），纠错词按词句分数与编辑代价参与候选竞争，可进入首位，最多提供 3 个纠错词；纠错词以虚线下划线标记，预输入中涉及纠正的字母显示为斜体。实现思路与效果边界见[纠错说明](docs/CORRECTION_RESEARCH.zh-CN.md)。
- 默认使用 LIPiston 主题，可自定义键盘布局与配色，支持单手和悬浮键盘。
- 内置离线联想，中文上屏后提供接续词；有联想时退格收起联想并直接删除正文。候选栏无需展开时可点右侧叉号收起联想。
- 拼音显示在键盘上方时，可轻点拼音条定位到可映射的原码位置，再插字修改。
- 工具栏任意区域向下滑动可收起键盘；光标移入拼音串时，拼音条从 16sp 放大到 20sp，回到末尾或清空时恢复。
- 更新后需要部署方案或手动重新部署时，键盘上显示半透明遮罩和当前步骤。编译期间进度条滚动，结束后遮罩淡出并移除。
- 剪贴板历史默认关闭，可选“仅粘贴本次”或“开启历史记录”。系统标为敏感的内容不加入新历史。
- “基础 → 方案选择”切换输入方案；“输入与候选”内单列“方案开关”组，工具栏不再自动显示方案菜单及开关。设置页右上角常驻重新部署入口。
- “进阶 → 数据备份与数据同步 → 用户数据同步”提供独立同步按钮和可设置的自动间隔，默认每 6 小时到期后，连续熄屏满 5 分钟再执行。
- 提供词库导入与同步；备份软件设置、皮肤、布局和个人数据，不导出 Rime 方案配置。新旧备份导入时，Rime 仅恢复对应工作目录的 `userdb.txt` 同步快照，不混入旧方案或二进制数据库。升级统一部署新版内置方案。

[文档](docs/DOCUMENTATION.zh-CN.md) · [构建指南](docs/native/README.md) · [隐私政策](docs/PRIVACY.zh-CN.md) · [致谢与许可](docs/CREDITS.zh-CN.md)

前端许可证见 [LICENSE](LICENSE)，输入方案与第三方组件遵循各自许可。应用图标由 Gemini 生成，来源见[图标说明](docs/branding/NOTICE.md)。

<details>
<summary>APK 签名证书 SHA-256</summary>

```text
A5:86:21:A7:15:8A:50:8B:89:6D:C6:2A:B8:35:15:97:E0:59:C2:DD:1C:53:01:85:DA:D9:B3:DE:C2:B1:34:83
```

</details>

## 贡献者说明

本仓库保留了上游项目的提交历史，因此 GitHub 贡献者列表也包含上游历史贡献者。感谢上游作者及贡献者的工作。

本衍生项目的当前维护者与新增贡献者如下：

- [LIPiston](https://github.com/LIPiston)：当前维护者，负责猞猁拼音 Android 的后续开发与维护。

上游项目及第三方组件的作者、来源与许可见[致谢与许可](docs/CREDITS.zh-CN.md)。
