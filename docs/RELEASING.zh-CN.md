# GitHub CI 与发行

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [本地构建](native/README.md) · [许可与交付](CREDITS.zh-CN.md)

## CI

发行只使用 GitHub Actions。本地可更新版本、运行测试、检查工作流和构建 Debug／AndroidTest，禁止本地构建 Release（含未签名试包）。下文 Release 构建命令仅说明工作流内部步骤；历史本地验证记录不作为现行操作指引。仅准备材料时使用已有标签手动运行 `release-prepare.yml`；没有标签时先报告，不能为此推送会触发公开发布的版本标签。见[规则总表 BUILD-07](RULES.zh-CN.md#构建与最低验证)。

[ci.yml](../.github/workflows/ci.yml) 在 `main` 推送、PR 和手动运行时执行，也供发行准备复用。使用 Java 17，运行资源与发行工具的 Python 测试、build-logic 全量测试、workflow 中列出的应用 JVM 测试、原生契约、ARM64 Debug 和 AndroidTest 编译，以及资源、APK 和链接审计。普通 CI 在准备阶段自动选择资源 main 并冻结到本轮，APK 输出为 `app/build/outputs/apk/debug/` 或 `release/`，构建命令为 `:app:assembleDebug`／`:app:assembleRelease`。普通 CI 只上传测试报告，不接触签名密钥、不上传 APK。AndroidTest 编译不表示已在设备上运行。

## 首次配置

在自有 GitHub 仓库的 Actions secrets 中配置已有正式密钥：

| 名称 | 内容 |
| --- | --- |
| `SIGNING_KEY` | 仓库外保存的 keystore 文件的 Base64 内容 |
| `KEY_ALIAS` | keystore 中的签名别名 |
| `KEY_PASSWORD` | keystore 与该别名共用的密码（当前 Gradle 签名接口要求） |

Actions variable `RELEASE_CERT_SHA256` 填正式签名证书的 SHA-256，可含冒号。它是公开证书指纹，不是 keystore 文件摘要。工作流拒绝未签名、Debug 证书或与此指纹不符的 APK；不会创建或更换正式密钥。后续版本继续使用同一签名身份。

### 生成与备份签名密钥

首次发行使用 P-521（`secp521r1`）长期签名密钥，无需购买证书。以下命令使用 Java 17，在 Linux 终端交互执行；如果已有正式发行使用的密钥，继续使用原密钥。

```sh
umask 077
mkdir -p "$HOME/.local/share/rime-lince-signing"
keytool -genkeypair -v -storetype JKS \
  -keystore "$HOME/.local/share/rime-lince-signing/lince-release.jks" \
  -alias lince-release -keyalg EC -groupname secp521r1 \
  -sigalg SHA512withECDSA -validity 10000 \
  -dname "CN=LIPiston"
```

按提示设置 keystore 密码；询问别名密码时直接回车，使用同一密码。`CN=LIPiston` 是公开证书署名，可在生成前改成自己的署名。密码只在终端输入，不放进命令、源码或聊天。预发布、正式版及后续升级共用此密钥。

`SHA512withECDSA` 指自签名证书的签名算法，APK 签名由构建工具选择；`RELEASE_CERT_SHA256` 仍填写证书的 SHA-256 指纹。现有 Gradle 和 Actions 签名接口可接入该 EC 密钥，无需修改 secret 名称。

将 JKS 保存两份独立备份，密码存入密码管理器。对备份执行下列命令，确认密码可用、别名正确，并记录输出中的 **SHA256 证书指纹**：

```sh
keytool -list -v \
  -keystore "$HOME/.local/share/rime-lince-signing/lince-release.jks" \
  -alias lince-release
```

这里的路径可替换为备份文件路径。私钥丢失会影响现有安装的后续升级；JKS 和密码都应长期保存。[Android 官方签名说明](https://developer.android.com/build/building-cmdline#sign_cmdline)介绍了生成与签名流程。

### 接入 GitHub Actions

在仓库 **Settings → Secrets and variables → Actions** 配置上表的三个 Repository secrets 和一个 Repository variable。`KEY_ALIAS` 为 `lince-release`，`KEY_PASSWORD` 为刚才设置的共用密码。可在本机生成单行 Base64 文件，打开后将其内容填入 `SIGNING_KEY`：

```sh
umask 077
base64 -w 0 "$HOME/.local/share/rime-lince-signing/lince-release.jks" \
  > "$HOME/.local/share/rime-lince-signing/lince-release.base64"
```

Base64 只是编码，该文件与私钥同样保密；配置后删除这份中转文件即可，保留 JKS 及备份。`RELEASE_CERT_SHA256` 填 `keytool -list -v` 输出的证书指纹。配置完成后先使用“仅准备材料”入口构建和核对四 ABI 签名 APK，再进行对应版本的设备验收；公开发布另走下文入口。

`SIGNING_KEY` 只能包含 Base64 内容，复制时不要带上终端提示符（例如 zsh 末尾显示的 `%`）。若提示 `Cannot load SIGN_KEY_BASE64/signKeyBase64`，重新从原 keystore 编码并更新 Secret；无需重新生成密钥或修改证书指纹。解码或写入失败会立即终止构建。

## 版本与触发

版本号在 [Versions.kt](../build-logic/convention/src/main/kotlin/Versions.kt)：`baseVersionName` 是显示版本，`baseVersionCode` 控制升级顺序，每个公开版本（包括预发布升为正式版）都递增 code。先在 `main` 更新并完成验证，再创建指向该提交的标签。标签不带 `v` 前缀，必须属于远端 `main` 的历史；预发布和正式版的标签主体须与 `baseVersionName` 一致。`X.Y.Z-hotfix.N`（N 为正整数）作为正式修复版，完整写入 `baseVersionName`，发布为 Latest；仅 alpha／beta／rc 后缀属于预发布。

| 入口 | 标签示例 | 行为 |
| --- | --- | --- |
| [release-prepare.yml](../.github/workflows/release-prepare.yml) 手动运行 | 已存在的 `0.2.0-rc.1` 或 `0.2.0`，选择对应 channel | 检查、签名、审计和归档；只上传 Actions artifact |
| [pre-release.yml](../.github/workflows/pre-release.yml) 标签推送／手动运行 | `0.2.0-alpha.1`、`0.2.0-beta.1`、`0.2.0-rc.1` | 准备完成后公开 GitHub pre-release，不标为 Latest |
| [release.yml](../.github/workflows/release.yml) 标签推送／手动运行 | `0.2.0`、`0.2.2-hotfix.1` | 准备完成后公开正式 Release，标为 Latest |

手动发布入口接收已存在的标签，不自动建标签。推送上述标签会触发公开发布，应在设备验收及该版本的来源／交付检查完成后操作。工作流文件的本地编辑不会触发这些动作。

更新日志直接读取 Git 提交标题，逐条附提交链接。准备阶段从本仓库已公开的正式 Release 中，选择版本号低于本次、且提交为本次祖先的最高版本，列出 `上版提交..本次提交` 的全部作者提交；同一 X.Y.Z 内按原版、hotfix.1、hotfix.2 等数字顺序比较，修复版也可作后续版本的起点。草稿、预发布和只有标签而未发布的版本均不作起点。Android 提交日志之外，还读取本次已选 `resource-selection.json` 中的 rime-lince 提交，并优先用上一稳定版 Release 附件里的同名快照确定资源范围；附件不可用时回退到上一稳定版标签记录的 gitlink。新增资源提交单独列在 `CONTRIBUTORS` 作者段之前，并附 commit 与 compare 链接；资源历史缺失或不连续时保留 Android 更新日志并说明无法列出明细。生成结果同时进入 `CHANGELOG.md` 与 `RELEASE_NOTES.md`。日志只生成一次，后续作为 artifact 传递，不调用 GitHub 的自动 PR 日志生成器。仓库内不另行维护手写版本摘要或更新日志，见[规则总表 DOC-11](RULES.zh-CN.md#文档维护)。

正式版和预发布版均在 APK 下载表正上方列出「本次更新贡献者」。名单按 Android 仓库提交日志的同一提交范围，匹配作者和 `Co-authored-by` 共同作者的 GitHub 账号；资源提交作者单独保留在资源提交列表中。头像横排，头像和用户名均链接到个人主页，同一账号只列一次。查询失败或没有关联账号时显示 Git 姓名，不列邮箱。没有新增 Android 提交、日志回退或名单统计失败时省略该段，保留下载表。

自动日志因查询失败、比较标签缺失或没有上一正式版等原因无法生成时，在 Actions 日志记录失败原因，更新日志正文统一写为「请自行添加本版本的更新内容。」，继续发行流程，由维护者发布后编辑 Release。所有版本使用同一回退规则，不展开全部上游历史；本次标签与检出提交的一致性、签名、资源及附件校验仍须通过。

可在完整历史、已检出目标标签的仓库中预览自动日志及回退结果：

```sh
GITHUB_REPOSITORY=LIPiston/rime-lince-android \
  python3 -B tools/release.py changelog --tag 0.3.0 \
  --output build/task-tmp/CHANGELOG.md
```

自动查询需要 `gh` 已登录；`0.3.0` 替换为实际检出的版本。发行工作流先固定并保存本次资源快照，再生成日志；本地命令也会读取存在的快照，没有快照时回退到当前 checkout 的 `rime/rime-lince` gitlink。

## 产物与失败处理

[共用准备流程](../.github/workflows/release-prepare.yml)先验证标签并固定 Android 提交、版本和构建时间，自动拉取 `rime-lince/main` 并生成一次资源快照，将快照作为 artifact 保存后再生成双仓库更新日志，然后运行 CI，随后分别构建 `armeabi-v7a`、`arm64-v8a`、`x86`、`x86_64`。每个 APK 检查包名、版本、单 ABI、签名证书、固定词库及原生链接；汇总时要求四个 ABI 使用相同签名和资源清单。CI、四 ABI 和源码任务只取该快照的 SHA，构建中途不再追逐 main。构建 checkout 自动调整索引 Gitlink 和资源序号，不提交或推送；快照、临时调整和实际来源写入发行附件。资源序号规则及本地复现见[构建说明](native/README.md)。

最终 artifact `lince-release-<tag>` 包含四个 APK、逐 ABI 审计记录和资源清单、`android-sources.tar.gz`、`native-sources.tar.gz`、`maven-sources.tar.gz`、`source-coverage.json`、`resource-selection.json`、`release-manifest.json`、`version.json`、`CHANGELOG.md`、`RELEASE_NOTES.md` 和覆盖全部其他附件的 `SHA256SUMS`。其中 `version.json` 由 `tools/release.py finalize` 生成，供客户端通过固定地址 `releases/latest/download/version.json`（可选 `gh-proxy.com` 镜像加速，不依赖 GitHub API）检查正式版更新；字段含 `tagName`、`releaseName`、`releaseBody`、`publishedAt`、`draft`、`prerelease` 及四个 ABI 的 APK 链接、大小与 SHA-256。正式版和预发布版都使用 `RELEASE_NOTES.md` 作为发布正文。汇总时在提交日志、构建、资源及源码交付说明之后，向正文末尾追加 APK 下载表，按适用设备列出四个架构，优先展示 `arm64-v8a`。直链使用 `GITHUB_REPOSITORY`、本次完整标签和通过审计的 APK 文件名，发布后可用。

Android 来源展开实际选定的资源及固定预设子模块并按策略省略搜狗热词；SDK 归集固定来源、补丁和许可；Maven 任务按实际 Release／desugaring 坐标收集已发布的 source JAR，并记录二进制及源码摘要。未取得的 source JAR 逐项写入覆盖清单，不宣称已取得全部对应源码；其他交付边界见[源码说明](notices/SOURCE_DELIVERY.md)。

[共用发布流程](../.github/workflows/release-publish.yml)再次核对附件、校验和及标签提交，先创建带全量附件的 draft，上传完成后公开。不覆盖已有 Release；上传或公开步骤失败时可能留下 draft，检查后手动处理。设备测试与来源授权不由流水线自动判定，测试报告和来源覆盖清单应与实际版本一起审阅。

本地核查工作流可运行 `actionlint`；发行工具测试为：

```sh
python3 -B -m unittest discover -s tools -p 'test_release.py' -v
```

2026-12-19 本地验证：actionlint、7项发行工具测试、27项资源／声明测试通过；Maven 和 SDK 源码收集、Android 归档生成与展开核验、随包声明及本地链接检查通过。未触发 GitHub CI，未执行本次四 ABI 正式签名构建、公开发布或设备验收。

2026-12-20 自动资源与目录补验：33项资源测试、8项发行工具测试、24项 build-logic 测试和13项安装器测试通过。隔离 checkout 实际获取资源 `45d50affa4f3f00f516ea7f39e6bafd9e1a7513a`，派生序号 `8000002`；展开源码重建的资源清单逐字节一致。ARM64 Debug、AndroidTest 和未签名 Release 构建成功，APK 分别输出到 `apk/debug/`、`apk/androidTest/debug/`、`apk/release/`，资源、原生白名单及链接审计通过。actionlint 和随包声明／链接检查通过，Maven source JAR 仍为136／138项。未执行本轮四 ABI 正式签名、设备验收或远端 CI／发布。

2026-12-20 分支合入补验：`feat/ngram` 原提交 `6efedc93fa5086dac3ecc4645213e4eea2c533c9` 已线性移植到 `b4158d08e` 并合入 main，本地分支及工作树已清理。资源基线为 `45d50affa4f3f00f516ea7f39e6bafd9e1a7513a`，基线序号递增为9；保留主线许可处理并补入 Qwen 按需模型声明。54项 Python 测试、90项 Java 17 JVM 测试通过，失败／错误／跳过均为0；ARM64 Debug、68项资源分发、36份实际 APK 声明及链接、原生白名单／16 KiB 与链接审计通过。初次 JVM 运行遇到临时目录配额耗尽，迁移测试临时目录后复测；另修正关于页旧名称断言并通过。CI 纳入模糊音、下载校验和配置事务测试，修正不存在的配置测试类名。尚未验证合入后的四 ABI Release、正式签名或设备，未触发远端 CI／发布。

2026-12-20 P-521 补验：Java 17 与当前 Build Tools 使用一次性 EC `secp521r1` 密钥，对上述 ARM64 Debug APK 的副本签名；apksigner 的 v1／v2／v3 验签及单独 API 23 验签通过。测试私钥与签名副本已删除，公开验证记录位于本地忽略目录 `build/task-tmp/p521-signing-check/`；这不是正式密钥、Release 构建或设备安装验证。

2026-12-20 发行入口补验：标签统一不带 `v` 前缀，证书指纹从 Actions variable `RELEASE_CERT_SHA256` 读取。actionlint 1.7.12、8项发行工具测试、`0.2.0` 标签身份检查及12个本地链接、4段 shell 示例检查通过。尚未执行四 ABI 正式签名构建或设备验收。

2026-12-20 后续版本日志补验：13项发行工具测试、actionlint 1.7.12、12个本地链接及5段 shell 示例检查通过。临时 Git 仓库验证正式版范围、分页、排除草稿／预发布／无 Release 标签、非祖先分支、API 失败及 Markdown 转义；实际 `0.2.0` 的28条维护者提交已导出供手工整理。未移动 `0.2.0` 标签，未用新日志流程触发发行。

2026-12-20 日志回退补验：19项发行工具测试、actionlint 和67个文档本地链接检查通过。实际查询空的正式版列表后成功生成统一占位提示；测试覆盖后续版本、查询失败、比较标签缺失、正文传递和附件校验，标签身份或产物写入失败仍会停止。
