# GitHub CI 与发行

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [本地构建](native/README.md) · [许可与交付](CREDITS.zh-CN.md)

## CI

[ci.yml](../.github/workflows/ci.yml) 在 `main` 推送、PR 和手动运行时执行，也供发行准备复用。使用 Java 17，运行资源与发行工具的 Python 测试、build-logic 全量测试、workflow 中列出的应用 JVM 测试、原生契约、ARM64 Debug 和 AndroidTest 编译，以及资源、APK 和链接审计。普通 CI 只上传测试报告，不接触签名密钥、不上传 APK。AndroidTest 编译不表示已在设备上运行。

## 首次配置

在自有 GitHub 仓库的 Actions secrets 中配置已有正式密钥：

| 名称 | 内容 |
| --- | --- |
| `SIGNING_KEY` | 仓库外保存的 keystore 文件的 Base64 内容 |
| `KEY_ALIAS` | keystore 中的签名别名 |
| `KEY_PASSWORD` | keystore 与该别名共用的密码（当前 Gradle 签名接口要求） |

Actions variable `RELEASE_CERT_SHA256` 填正式签名证书的 SHA-256，可含冒号。它是公开证书指纹，不是 keystore 文件摘要。工作流拒绝未签名、Debug 证书或与此指纹不符的 APK；不会创建或更换正式密钥。后续版本继续使用同一签名身份。

## 版本与触发

先在 `main` 更新 [Versions.kt](../build-logic/convention/src/main/kotlin/Versions.kt) 的 `baseVersionName` 和需要递增的 `baseVersionCode`，完成相应验证，再创建指向该提交的标签。标签必须属于远端 `main` 的历史；预发布和正式版的标签主体须与 `baseVersionName` 一致。

| 入口 | 标签示例 | 行为 |
| --- | --- | --- |
| [release-prepare.yml](../.github/workflows/release-prepare.yml) 手动运行 | 已存在的 `v0.1.5-rc.1` 或 `v0.1.5`，选择对应 channel | 检查、签名、审计和归档；只上传 Actions artifact |
| [pre-release.yml](../.github/workflows/pre-release.yml) 标签推送／手动运行 | `v0.1.5-alpha.1`、`v0.1.5-beta.1`、`v0.1.5-rc.1` | 准备完成后公开 GitHub pre-release，不标为 Latest |
| [release.yml](../.github/workflows/release.yml) 标签推送／手动运行 | `v0.1.5` | 准备完成后公开正式 Release，标为 Latest |

手动发布入口接收已存在的标签，不自动建标签。推送上述标签会触发公开发布，应在设备验收及该版本的来源／交付检查完成后操作。工作流文件的本地编辑不会触发这些动作。

## 产物与失败处理

[共用准备流程](../.github/workflows/release-prepare.yml)先验证标签并固定提交、版本和构建时间，再运行 CI，随后分别构建 `armeabi-v7a`、`arm64-v8a`、`x86`、`x86_64`。每个 APK 检查包名、版本、单 ABI、签名证书、固定词库及原生链接；汇总时要求四个 ABI 使用相同签名和资源清单。构建仍联网检查资源上游，不自动更新 Gitlink。

最终 artifact `lince-release-<tag>` 包含四个 APK、逐 ABI 审计记录和资源清单、`android-sources.tar.gz`、`native-sources.tar.gz`、`maven-sources.tar.gz`、`source-coverage.json`、`release-manifest.json`、`RELEASE_NOTES.md` 和覆盖全部其他附件的 `SHA256SUMS`。Android 来源展开两个固定子模块并按策略省略搜狗热词；SDK 归集固定来源、补丁和许可；Maven 任务按实际 Release／desugaring 坐标收集已发布的 source JAR，并记录二进制及源码摘要。未取得的 source JAR 逐项写入覆盖清单，不宣称已取得全部对应源码；其他交付边界见[源码说明](notices/SOURCE_DELIVERY.md)。

[共用发布流程](../.github/workflows/release-publish.yml)再次核对附件、校验和及标签提交，先创建带全量附件的 draft，上传完成后公开。不覆盖已有 Release；上传或公开步骤失败时可能留下 draft，检查后手动处理。设备测试与来源授权不由流水线自动判定，测试报告和来源覆盖清单应与实际版本一起审阅。

本地核查工作流可运行 `actionlint`；发行工具测试为：

```sh
python3 -B -m unittest discover -s tools -p 'test_release.py' -v
```

2026-12-19 本地验证：actionlint、7项发行工具测试、27项资源／声明测试通过；Maven 和 SDK 源码收集、Android 归档生成与展开核验、随包声明及本地链接检查通过。未触发 GitHub CI，未执行本次四 ABI 正式签名构建、公开发布或设备验收。
