# 应用更新链路

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [架构总览](README.md) · [前端总览](frontend/README.md) · [后端总览](backend/README.md) · [发行说明](../RELEASING.zh-CN.md)

## 运行时

| 节点 | 行为 |
| --- | --- |
| `MainFragment` | `onResume` 按 7 天间隔自动检查；首页 `SettingsHomeHeader` 图标和 `AboutFragment` 的“检查更新”传入强制刷新。 |
| `UpdateCheckActivity` | 展示稳定发行、过滤 draft／pre-release、按 ABI 过滤 APK；下载由系统 `DownloadManager` 负责，完成后核对大小与 SHA-256。 |
| `UpdateRepository` | 只读固定 `releases/latest/download/version.json`；不走 GitHub REST API。支持 `ETag`／`If-None-Match`，收到 `304` 使用本地清单缓存。 |
| `UpdatePrefs` | 保存清单、ETag、上次自动检查时间、镜像规则和选中镜像；初始规则集提供 `gh-proxy.com`。 |

下载 URL 可按所选镜像规则替换；默认镜像规则为 `https://gh-proxy.com/https://github.com/`，原站仍可在更新页选择。

## 发行端

`tools/release.py` 生成稳定发行的 `version.json`，为每个 APK 写入 `browserDownloadUrl`、大小和 `sha256`，并生成 `SHA256SUMS`。应用只消费固定清单地址，因此更新检查不依赖 GitHub API；发行脚本内部的资源连续性审查仍按发行流程读取所需元数据。
