# 应用更新链路

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [架构总览](README.md) · [前端总览](frontend/README.md) · [后端总览](backend/README.md) · [发行说明](../RELEASING.zh-CN.md)

## 运行时

| 节点 | 行为 |
| --- | --- |
| `MainFragment` / `AppUpdateCoordinator` | `onResume` 触发单飞自动检查；成功检查按 7 天节流，失败按 6 小时退避。发现未忽略的新稳定版后，在当前页显示确认对话框。 |
| `InstalledApkAbiResolver` | 先读已安装 `sourceDir` APK 中的 `lib/<abi>/`，再读 `nativeLibraryDir`；单 ABI 精确匹配，多 ABI 优先 universal，再按设备 ABI 顺序。无匹配时使用并标示旧筛选器回退。 |
| `UpdateCheckActivity` / `AppUpdateDownloader` | 手动入口和自动确认共用 DownloadManager 入队、安装包校验及 FileProvider 安装 Intent；按清单 SHA-256（若提供）和大小检查，安装仍由用户确认。 |
| `UpdateDownloadReceiver` | 仅处理私有 `UpdateDownloadStore` 中登记的 DownloadManager ID；`goAsync()` 后在后台校验并复制到应用私有目录，再发送手动安装通知。通知权限未授时保留已验证下载，更新页仍可安装。 |
| `UpdateRepository` | 只读固定 `releases/latest/download/version.json`；不走 GitHub REST API。支持 `ETag`／`If-None-Match`，收到 `304` 使用本地清单缓存，只接受 stable 语义版本。自动检查网络失败不把旧缓存当成功。 |
| `UpdatePrefs` | 保存清单、ETag、成功／尝试检查时间、忽略版本、镜像规则和选中镜像；初始规则集提供 `gh-proxy.com`。 |

下载 URL 可按所选镜像规则替换；默认镜像规则为 `https://gh-proxy.com/https://github.com/`，原站仍可在更新页选择。

自动链路为：`version.json` → ETag／失败退避 → 已安装 APK ABI 探测 → 确认版本、文件和镜像 → DownloadManager → `ACTION_DOWNLOAD_COMPLETE` → 大小／SHA-256 校验 → 通知栏点击后手动安装。DownloadManager 入队允许 Wi-Fi 与计费移动网络，默认不允许漫游；当前版本已忽略时不再弹窗，忽略记录只针对该发行 tag。

## 发行端

`tools/release.py` 生成稳定发行的 `version.json`，为每个 APK 写入 `browserDownloadUrl`、大小和 `sha256`，并生成 `SHA256SUMS`。应用只消费固定清单地址，因此更新检查不依赖 GitHub API；发行脚本内部的资源连续性审查仍按发行流程读取所需元数据。
