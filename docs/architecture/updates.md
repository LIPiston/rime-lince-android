# 应用更新链路

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [架构总览](README.md) · [前端总览](frontend/README.md) · [后端总览](backend/README.md) · [发行说明](../RELEASING.zh-CN.md)

## 运行时

| 节点 | 行为 |
| --- | --- |
| `MainFragment` / `AppUpdateCoordinator` | `onResume` 触发单飞自动检查；成功检查按 7 天节流，失败按 6 小时退避。`checkNow` 强制绕过节流和忽略版本，供“关于”和首页版本区域使用；只读 `isChecking: StateFlow<Boolean>` 覆盖手动与自动检查，并在检查结束或取消时复位。发现未忽略的新稳定版后，在设置首页显示应用内更新卡片。 |
| `InstalledApkAbiResolver` | 先读已安装 `sourceDir` APK 中的 `lib/<abi>/`，再读 `nativeLibraryDir`；单 ABI 精确匹配，多 ABI 优先 universal，再按设备 ABI 顺序。无匹配时使用并标示旧筛选器回退。 |
| `InAppUpdateManager` | 进程级单实例持有 `StateFlow<InAppUpdateState>` 与下载任务；切换页面或旋转时保留下载进度。通过配置 hosts 的 OkHttp 客户端流式写入私有缓存，节流发布进度；完成后核对大小和清单 SHA-256（若提供），再将 `.part` 改名为 `.apk`。 |
| `AppUpdateCardPreference` | 在设置首页卡片内显示发现更新、下载进度、校验、安装、失败重试和清理状态；下载源可在已配置镜像与 GitHub 原站间切换；尚无更新设置／缓存时默认 `gh-proxy.com`，不改写已保存镜像 ID。保存过规则或更新缓存但未选镜像的旧配置继续直连；手动直连以显式空字符串持久化，避免被缺省值覆盖。安装通过 FileProvider 临时授权交给 Android 系统确认。 |
| `AppUpdateDownloader` / `UpdateDownloadReceiver` | 接收旧版本留下的 DownloadManager 完成广播，按私有 ledger 校验并准备系统安装；通知在可安装时直接打开 APK 安装器，否则回到 `MainActivity`。新更新使用应用内下载流程。 |
| `UpdateRepository` | 只读固定 `releases/latest/download/version.json`；不走 GitHub REST API。并发请求 GitHub 原站与选中／配置镜像（无自定义规则时用 `gh-proxy.com`），任一路返回有效清单或该 URL 缓存支持的 `304` 即取消另一路；一路失败时继续等待，双路失败才报错。每条 URL 单独保存 `ETag` 和清单缓存，只接受 stable 语义版本。自动检查网络失败不把旧缓存当成功。 |
| `UpdatePrefs` | 保存清单、ETag、成功／尝试检查时间、忽略版本、镜像规则和选中镜像。 |

自动链路为：双路竞速 `version.json` → ETag／失败退避 → 已安装 APK ABI 探测 → 设置首页卡片 → 应用内流式下载 → 大小／SHA-256 校验 → “立即安装” → Android 系统确认。忽略记录只针对该发行 tag。`AboutFragment` 与首页版本区域的手动检查都走 `checkNow`，发现更新后回到设置首页即可操作卡片。

旧的 `UpdateCheckActivity` 更新页和专用 APK 列表布局已移除；Hosts 下载保留独立设置页，其完成通知返回 `MainActivity`。

## 下载位置与清理

安装包保存在 `cacheDir/app-updates/`，使用 `.part` 暂存、`.apk` 成品和小型 JSON 元数据记录 `tagName`、`assetName`、`sizeBytes`、`sha256`；进程重启后可从通过校验的元数据恢复“立即安装”卡片。公共 `Download/` 在 Android 10（API 29）及以上可通过 scoped storage 写入而无需传统存储权限，但 Android 9（API 28）及以下仍需要 `WRITE_EXTERNAL_STORAGE`；公共目录也会留下较难管理的旧安装包。应用私有缓存可覆盖项目 `minSdk 23` 的全部版本，不需要存储权限，系统安装时通过 `FileProvider` 的 `app_updates` cache path 临时授权读取。

每次设置首页绑定或自动检查时，更新管理器检查缓存。已完成安装或版本已不再高于当前版本的 APK，以及无活跃下载的临时残留，会在原位置显示清理卡片；更新版本仍高于当前版本时保留待安装文件。“暂不”按文件批次和当前版本记录，出现新文件或应用版本变化后再次提醒。“立即清理”删除更新缓存并报告释放空间。缓存可能被 Android 系统提前回收，若被回收则下次检查时重新下载。

## 发行端

`tools/release.py` 生成稳定发行的 `version.json`，为每个 APK 写入 `browserDownloadUrl`、大小和 `sha256`，并生成 `SHA256SUMS`。应用只消费固定清单地址，因此更新检查不依赖 GitHub API；发行脚本内部的资源连续性审查仍按发行流程读取所需元数据。

旧版本选择直连通过 `putString(null)` 删除选择键；若同时没有规则或更新缓存，历史直连选择与从未选择在存储上相同，无法恢复区分。采用保守策略：有规则或更新缓存的旧配置继续直连，无这些记录时才采用新的 gh-proxy 缺省值；首次清单请求写缓存前就持久化缺省值，后续缓存不会改变选择。自动检查在首次请求前写入尝试时间，因此不能用检查时间判断是否已有历史选择。清单原站／镜像并发检查策略保持不变；下载卡片选择决定实际 APK 下载链接。
