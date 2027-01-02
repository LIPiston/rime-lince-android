# GitHub CI 与发行

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [本地构建](native/README.md) · [许可与交付](CREDITS.zh-CN.md)

发行只使用 GitHub Actions。**禁止本地构建 Release**（含未签名试包）。仅准备材料时用已有标签手动运行 `release-prepare.yml`；没有标签时先报告，不为准备材料推送版本标签。见[规则总表 BUILD-07](RULES.zh-CN.md#构建与最低验证)。

## CI（`ci.yml`）

在 `main` 推送、PR 和手动触发，也被发行准备复用（Java 17）：
- 自动选择一次资源 `main` 快照并冻结；
- 运行 Python（资源与发行）、build-logic 全量、应用 JVM、原生契约测试；
- 构建 ARM64 Debug 与 AndroidTest 编译，并执行资源、APK 与链接审计。
- 不接触签名密钥、不上传 APK；仅上传测试报告。

## 签名与 Actions 配置

仓库 **Settings → Secrets and variables → Actions** 配置：

| 类型 | 名称 | 内容 |
| --- | --- | --- |
| Secret | `SIGNING_KEY` | keystore 文件的单行 Base64（勿含终端 `%` 等多余字符） |
| Secret | `KEY_ALIAS` | 签名别名（如 `lince-release`） |
| Secret | `KEY_PASSWORD` | keystore 与别名共用的密码 |
| Variable | `RELEASE_CERT_SHA256` | 正式证书 SHA-256 指纹（可含冒号） |

首次生成长期 EC P-521 签名密钥（Java 17，密码仅在终端输入，JKS 至少两份独立备份）：

```sh
umask 077
mkdir -p "$HOME/.local/share/rime-lince-signing"
keytool -genkeypair -v -storetype JKS \
  -keystore "$HOME/.local/share/rime-lince-signing/lince-release.jks" \
  -alias lince-release -keyalg EC -groupname secp521r1 \
  -sigalg SHA512withECDSA -validity 10000 -dname "CN=LIPiston"
keytool -list -v -keystore "$HOME/.local/share/rime-lince-signing/lince-release.jks" -alias lince-release
base64 -w 0 "$HOME/.local/share/rime-lince-signing/lince-release.jks" > "$HOME/.local/share/rime-lince-signing/lince-release.base64"
```

配置完毕后删除 `.base64` 中转文件，保留 JKS 备份。工作流拒绝未签名、Debug 证书或指纹不符的 APK。

## 版本与触发

版本号在 [Versions.kt](../build-logic/convention/src/main/kotlin/Versions.kt)：`baseVersionName` 显示版本，`baseVersionCode` 每次公开版本均须递增。标签不带 `v` 前缀，须在远端 `main` 历史上且与 `baseVersionName` 一致；`X.Y.Z-hotfix.N` 为正式修复版（Latest），仅 `alpha`/`beta`/`rc` 后缀为预发布。

**发版前必做**：打标并推送触发 Release 前，对照本版改动文件做一次文档整理，判断是否需修改、修正或新增文档并核对链接（不写手工更新日志），详见 [RELEASE-11](RULES.zh-CN.md#许可签名与发行)。

涉及实验性 scored decoder 时，发行准备还需核对四 ABI 的 CI 结果、能力不支持时设置开关保持隐藏且旧纠错路径可用；确认 APK／应用资源包及发行附件不含 GRU、`.gram` 权重或可选 `U1` `u1-lm.bin` 模型（`u1-lm.bin` 仅由用户放入应用私有 `files/scored-lm/`，不随包），并保留 Qwen `.gram` 的可选下载来源、大小／SHA-256 校验和许可声明。

| 工作流 | 触发方式 | 标签示例 | 行为 |
| --- | --- | --- | --- |
| [release-prepare.yml](../.github/workflows/release-prepare.yml) | 手动运行 | 已有 `0.3.1` | 检查、四 ABI 签名、审计、归档；仅上传 Actions artifact |
| [pre-release.yml](../.github/workflows/pre-release.yml) | 推送标签／手动 | `0.3.2-rc.1` | 公开 GitHub pre-release（非 Latest） |
| [release.yml](../.github/workflows/release.yml) | 推送标签／手动 | `0.3.1`、`0.3.1-hotfix.1` | 公开正式 Release（Latest） |

## 更新日志与贡献者

- 自动读取上一公开正式版至本次标签的 Android 提交及 `rime-lince` 新增提交，写入 `CHANGELOG.md` 与 `RELEASE_NOTES.md`（不维护手工更新日志，见 [DOC-11](RULES.zh-CN.md#文档维护)）。
- 正式版／预发布版在下载表上方展示「本次更新贡献者」（按作者与 `Co-authored-by` 匹配 GitHub 账号，不列邮箱）。
- 自动查询失败或无上一正式版时统一回退提示「请自行添加本版本的更新内容。」，不阻断发行。
- 本地预览：`GITHUB_REPOSITORY=LIPiston/rime-lince-android python3 -B tools/release.py changelog --tag 0.3.0 --output build/task-tmp/CHANGELOG.md`（需 `gh` 登录）。

## 产物与验证

`lince-release-<tag>` artifact 包含：
- 四个单 ABI 签名 APK（`armeabi-v7a`、`arm64-v8a`、`x86`、`x86_64`）与逐 ABI 审计记录／资源清单；
- `android-sources.tar.gz`、`native-sources.tar.gz`、`maven-sources.tar.gz`、`source-coverage.json`、`resource-selection.json`、`release-manifest.json`；
- `version.json`（由 `tools/release.py finalize` 生成，供客户端经 `releases/latest/download/version.json` 检查正式版更新）、`CHANGELOG.md`、`RELEASE_NOTES.md`、`SHA256SUMS`。

来源 job 逐组件收集实际 Maven 二进制／POM／source JAR，补入固定上游 desugar 主库和 PSL 输入／转换器／许可；原生包包含完整构建／替换脚本。签名 job 仅在来源校验通过后运行。finalize 与 `release-publish.yml` 的 verify 都重新核对归档内每个文件、可信上游摘要、Android 提交、资源 Git 对象、全部 ABI SDK 来源及 APK 的实际 Maven 组件清单；不是只验证文件存在或自报覆盖数。

**来源门禁现状**：desugar 2.1.5 配置包的 R8 来源已补齐并由来源校验器强制验证：固定 R8 修订 `c331a820ddae7dea41f41a04375b784486d0f705`、全部 29 个 class 的源文件、转换归档、实现归档、Android 33／34 及 R8 release JAR，逐项摘要见 [SOURCE_DELIVERY](notices/SOURCE_DELIVERY.md)。`desugar.json` 因 R8 并行输出顺序／前缀别名非确定，不声称逐字节重建；已证明规范语义等价且两份 lint 文件逐字节一致。不得删检查或以 JSON／豁免替代。普通离线 Debug 不执行这些来源任务。真实 Release 导出、四 ABI 重建、签名与安装仍须获授权后由 CI 验收。

通过后 `release-publish.yml` 再复核附件内容、校验和与标签，先建 draft 上传、再公开（不覆盖已有 Release）。可在本地运行纯 Python 检查；下列命令不构建 Release：

```sh
actionlint
python3 -B -m unittest discover -s tools -p 'test_release.py' -v
python3 -B -m unittest discover -s tools -p 'test_source_delivery.py' -v
```
