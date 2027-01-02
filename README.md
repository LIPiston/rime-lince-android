# 猞猁拼音 Android

导航：[文档索引](docs/DOCUMENTATION.zh-CN.md) · [架构节点](docs/architecture/README.md) · [构建指南](docs/native/README.md) · [隐私政策](docs/PRIVACY.zh-CN.md) · [致谢与许可](docs/CREDITS.zh-CN.md)

<img src="branding/lince-icon.png" alt="猞猁拼音" width="96" height="96">

猞猁拼音是一款 Android 中文输入法，基于[中州鹅](https://github.com/SandyYuR/Zhongzhou-Goose)与 [Fcitx5 Android](https://github.com/fcitx5-android/fcitx5-android)，内置 librime 引擎和[猞猁输入方案](https://github.com/LIPiston/rime-lince)，日常中文输入可离线使用。

## 主要功能

- **多方案与紧凑布局**：全拼支持 26／14／9 键，自然码与小鹤双拼支持 26／14 键，另有首道双拼（含英文与部件拆字辅码）；在“日常输入 → 方案与开关”切换，方案节点见[方案与资源节点](docs/architecture/backend/schemas.md)。内置双拼候选栏和展开列表均隐藏候选注释。
- **双拼预编辑开关**：双拼默认显示实际按键原码（如 `yr ui bm ma`）；在“日常输入 → 方案与开关 → 方案开关”开启“双拼显示拼音编码”后显示对应全拼（`yuan shi bian ma`）。共享选择，仅影响双拼内容。
- **混输、反查与符号**：支持简繁转换和 Emoji；26 键方案提供中英文混输和部件拆字反查，拼音状态下可配合大小写锁定输入「周五给 Alex 发 PDF」。紧凑布局的英文使用中英切换。
- **整段自动纠错**：26 键全拼与双拼默认开启自动纠错（可在设置中关闭）。支持误触、漏打、多打与字母颠倒（如 `mekiyou → meiyou`），纠错词按词句分数与编辑代价参与候选竞争，最多 3 个；候选以虚线下划线标记，预输入涉及纠正的字母显示斜体。实现边界见[输入纠错](docs/native/README.md#输入纠错)。
- **实验性增强纠错**：由 [LIPiston/librime](https://github.com/LIPiston/librime) 正式四 ABI SDK（`android-sdk-20270102-1`）提供 scored decoder，活动引擎在“输入与纠错”中显示“增强纠错（实验性）”开关；`scored_lattice_enabled` 在 Release 默认关闭、Debug 默认开启，引擎不支持时开关隐藏并回退现有纠错路径。可选纯 C++ `U1` 神经重排（`u1-lm.bin`，4.15 MB，零 `libonnxruntime.so`）不随 APK 打包，放入应用私有 `files/scored-lm/u1-lm.bin` 才加载，缺失时无缝回退 `.gram`；模型见 [lince-ime-models v2.2.0](https://github.com/LIPiston/lince-ime-models/releases/tag/v2.2.0)（SHA-256 `4ca5ee2d8e2b9c6e5f09e3dce394b7dc05561edfa588a515795c557df6c71b9d`）。Qwen 长句 `.gram` 模型继续按需下载，不随 APK 内置。
- **离线联想与个人上下文偏好**：内置离线联想，中文上屏后提供接续词，退格可收起联想并直接删字，右侧叉号可收起联想。支持默认关闭的个人联想学习、默认开启且仅在同音同码候选间生效的本机个人上下文偏好（可在“智能增强”中清空；见[个人上下文候选定序](docs/architecture/backend/rerank.md)）与按需下载的 Qwen 长句模型。
- **候选展开动画**：展开／收起采用右／左箭头，左侧滑入不透明抽屉覆盖键盘、底层键盘不渐隐；26 键翻页按钮自退格／回车处向上弹出，九键退格键带翻页键自顶部同步落至回车上方。
- **主题与布局**：默认使用 Material 主题（浅色／深色跟随系统，不覆盖已有用户的选择），支持自定义键盘布局与配色、单手与悬浮键盘。
- **拼音条与快捷手势**：轻点拼音条可定位到可映射的原码位置插字修改；工具栏向下滑动可收起键盘；光标移入拼音串时拼音条从 16sp 放大至 20sp，回到末尾或清空时恢复。
- **部署进度遮罩**：更新后需要部署或手动重新部署时，键盘上显示半透明遮罩、滚动进度条与当前步骤，结束后淡出。
- **正式版更新检查**：仅检查正式 Release（排除 pre-release／draft），读取固定地址 `releases/latest/download/version.json`（不依赖 GitHub API），每周自动检查一次，也可点击首页图标手动触发；支持应用内下载、校验、安装与更新后清理卡片，内置 `gh-proxy.com` 镜像加速。
- **剪贴板与隐私**：剪贴板历史默认关闭，可选“仅粘贴本次”或“开启历史记录”，系统标为敏感的内容不加入新历史。点击历史条目置顶时按 id 稳定排序，不再抖动或错列。
- **Material 3 Expressive 设置界面**：首页采用三组分段列表与随滚动收拢的 12 瓣柔边炸开图标（正式版绿、测试版暖杏橙），右上角常驻重新部署入口；“方案与开关”提供顶部横向滑动键盘模式卡片、下方精简方案卡片及同页“方案开关”组；“输入与纠错”汇集样式、预编辑、纠错与模糊音；“智能增强”与“语音输入”独立为首页入口；按键振动幅度不可用时在键盘反馈中显示具体原因。
- **备份与同步**：提供独立手动同步按钮与可调自动间隔（默认每 6 小时到期后，连续熄屏满 5 分钟执行）。备份软件设置、皮肤、布局和个人数据，不导出 Rime 方案配置；导入新旧备份时 Rime 仅恢复 `userdb.txt` 同步快照，不混入旧方案或二进制数据库。

## 构建与开发

本仓库的构建、SDK 锁、开发 SDK、资源与 APK 审计步骤统一维护在 [docs/native/README.md](docs/native/README.md)；发行只通过 [GitHub Actions](docs/RELEASING.zh-CN.md) 执行，禁止本地构建 Release。

## 文档与许可

[文档索引](docs/DOCUMENTATION.zh-CN.md) · [架构节点](docs/architecture/README.md) · [构建指南](docs/native/README.md) · [规则总表](docs/RULES.zh-CN.md) · [隐私政策](docs/PRIVACY.zh-CN.md) · [致谢与许可](docs/CREDITS.zh-CN.md)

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

## ios版本（？

- [LeslieKeys/rime-lince-ios](https://github.com/LeslieKeys/rime-lince-ios)
