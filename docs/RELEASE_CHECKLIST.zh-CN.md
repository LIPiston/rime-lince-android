# 发行准备与设备验收

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [许可来源](CREDITS.zh-CN.md) · [许可审计](LICENSE_AUDIT.zh-CN.md) · [手测清单](testing/MANUAL_TEST.zh-CN.md)

更新日期：2026-12-19。本文件维护当前发行待办与操作说明，勾选必须有实际证据。本文件本身不授予创建远端、提交、推送、CI 触发、上传或公开发行的权限；按当前用户授权执行。通用规则见 [规则总表](RULES.zh-CN.md)，历次实测见 [状态记录](history/IMPLEMENTATION_STATUS.zh-CN.md)。

## 分发阻塞

- [ ] 按 [致谢与许可](CREDITS.zh-CN.md) 核对实际 APK 的声明、许可正文与离线查看入口；图标的可分发依据和组合方式一并核对。
- [ ] 对照 [本次许可审计](LICENSE_AUDIT.zh-CN.md) 的 APK、依赖和原生链接证据复核本次发行产物；审计未覆盖词库权利，也不代替完整对应源码、安装／重链接材料及法律判断。
- [ ] 核实萌娘 CC-BY-NC-SA-4.0、Minecraft CC-BY-NC-SA-3.0 对最终发行场景的条件，并完整履行署名、修改及相同方式共享义务。
- [ ] 核实香港天文台农历数据库的非商业与指定声明条件。
- [ ] 取得 Google Web Trillion Word Corpus 英文子集和搜狗网络新词的实际再分发依据。
- [ ] 对实际 APK 的所有组件、资源和组合方式完成最终许可／对应源码核查。不得直接把这些记录改为 reviewed 来跳过问题；若选裁剪发行范围，要显式改策略、依赖、说明并重做部署测试。
- [ ] Maven 及其他实际随包组件的 source JAR、原生源码、补丁和构建材料完成归集，逐一核对版本与条款。QuickJS 已从本轮应用移除。
- [ ] 单独核对 [desugaring](notices/desugar/NOTICE.md) 的 GPLv2＋Classpath 例外来源义务和 [Public Suffix List](notices/okhttp/NOTICE.md) 的 MPL 2.0 源形式／交付通知；补齐[图形来源记录](branding/NOTICE.md)中的待核实素材授权或经验证替换方案。
- [ ] 建立并授权自己的 Android 发行仓库、版本策略与签名保管；更新应用内来源／更新地址后重新验证。

`python3 tools/lince/bundle.py audit APK --distribution` 当前应列出五项数据阻塞。Foxy 专用知识已移除；额外主题／字体／皮肤／布局仍排除，若恢复需另行核查。

## 对应来源与重建

```sh
python3 tools/lince/source_archive.py create build/lince-review/android-sources.tar.gz
python3 tools/lince/collect_native_sources.py build/lince-review/native-sources
```

第一个归档记录当前 Android 工作树完整清单和 hash，展开两个固定子模块，不含 Git、SDK 二进制、缓存、密钥或本机路径。未提交状态如实标记，不能仅用基线 HEAD 声称代表本次源码；APK 与来源包 hash 必须一并保存。它包含源仓库历史保留的非 APK 可选资源，因此本地归档也不要跳过许可门禁直接公开上传。

`docs/history/IMPLEMENTATION_STATUS.zh-CN.md` 单独交付，避免报告记录归档 hash 又被归档造成自引用；它不参与构建。

归档器对未跟踪文件使用显式白名单，本次已纳入规则总表、文档索引、致谢与整理记录；其他新文件仍须核对实际 `SOURCE_ARCHIVE.json`，不能假设任意新增文档自动收录。不要为收录文件擅自暂存或提交。

第二个命令按实际 SDK 的 `source-manifest.json` 下载依赖归档并验证 SHA-256，保存锁、插件、库源码，以及 librime 固定提交内的下游脚本、补丁与构建材料。librime 归档按提交定位，再核内嵌 source lock 和全部 patch hash。Maven 等是独立待办，以上两个产物合在一起仍不能自动宣称完成全部许可义务。

随机目录解包后运行：

```sh
python3 tools/lince/source_archive.py verify /path/to/clean/rime-lince-android
cd /path/to/clean/rime-lince-android
export BUILD_COMMIT_HASH=<SOURCE_ARCHIVE.json中的androidHead>
export BUILD_VERSION_NAME=<本次明确版本>
./prepare_personal_build.sh
./gradlew -PbuildABI=arm64-v8a :app:assembleFxDebug
```

无 `.git` 时资源生成器验证展开子模块与归档记录一致，准备脚本不尝试拉取子模块。构建仍需公开锁定 SDK、Gradle、Android/Maven 依赖或已验证缓存。原生重建见收集的 librime `downstream/android/README.zh-CN.md`，先按其锁定工具链构建，再按[原生 SDK 说明](native/README.md)使用开发 SDK 做 Debug 对照。二进制逐位可复现尚未承诺，签名、时间和版本输入需固定。

## 自有签名

签名身份在首次正式发行前固定，密钥存仓库外，密码不放命令参数／日志／源码归档。可用 BuildTools `apksigner` 对 zipalign 后的 unsigned Release 签名，或向现有构建注入：

```sh
export SIGN_KEY_FILE=/secure/path/release.keystore
export SIGN_KEY_ALIAS=<自己的alias>
read -rs SIGN_KEY_PWD
export SIGN_KEY_PWD
./gradlew -PbuildABI=arm64-v8a :app:assembleFxRelease
unset SIGN_KEY_PWD
"$ANDROID_HOME/build-tools/36.1.0/apksigner" verify --verbose --print-certs app/build/outputs/apk/fx/release/*.apk
```

同一 applicationId 升级必须使用相同签名。Debug 签名不能作为正式发行身份。安装、升级由维护者在明确测试目标上进行，不清空已有数据。CI 的手动准备流程仅收集审查材料；正式发布仍是单独授权动作。

## 设备验收记录表

每轮记录设备型号、Android/API、ABI、完整源码清单／APK SHA-256、SDK／资源清单 hash、签名证书摘要、断网条件、耗时及失败日志。测试使用专用 profile 和有备份的明确设备。

| 场景 | 当前状态及所需证据 |
| --- | --- |
| 新装、断网首次解锁 | 未测；首次部署耗时、默认 lince、候选与中文上屏 |
| 全拼及七双拼 | 未测；逐一切换与输入，不只检查 schema 文件存在 |
| Lua／OpenCC／依赖 | 未测；按子模块 Feature-Reference 实测 uhelp、uvv、日期时间、农历、计算器、Unicode、反查、英文、简繁、Emoji |
| 个人数据升级 | 未测；短语、custom、造词、统计、模型、删除状态与原方案选择保持 |
| 故障和中断 | 主机事务测试覆盖，但设备未测；复制中断、空间不足、部署失败、取消、重启失败和冷启动恢复 |
| profile／备份 | 未测；外部／第三方不自动混入，恢复后 hash 重新校验；目录改名采用保守不接管，需明确资源升级后续入口 |
| Direct Boot | 未测；解锁前不访问 CE，不安装正式包；解锁后正常部署 |
| UI 和兼容性 | 未测；Android 6/7 图标、IME 交互、部署失败提示、重试及冲突查看路径 |
| 签名升级／多 ABI | 未测；本轮只编译 arm64，不代表四 ABI 验收 |

配置元数据通常位于应用外部文件根 `config/lince-bundles/<profile路径摘要>/`；状态 `installed.json`、冲突 `conflicts/<版本>/`、回退错误 `last-error.txt`。不要手工删除事务、数据库或 LOCK 绕过错误。当前没有专用可视化冲突解决／资源修复页；使用通用备份、文件管理与重新部署入口，发行前应验证操作可理解且可恢复。
