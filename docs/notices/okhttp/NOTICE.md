# OkHttp 内的 Public Suffix List

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [许可总览](../../CREDITS.zh-CN.md) · [审计](../../LICENSE_AUDIT.zh-CN.md)

`com.squareup.okhttp3:okhttp:4.12.0` 的 `okhttp3/internal/publicsuffix/publicsuffixes.gz` 来自 [Public Suffix List](https://publicsuffix.org/)，其 JAR 内的原始 NOTICE 明确适用 **MPL-2.0**，不能只用 OkHttp 代码的 Apache-2.0 覆盖。

原始 NOTICE 随实际 JAR 自动收集到 `bundled/maven-licenses/com/squareup/okhttp3/okhttp/4.12.0/`，由 OkHttp 的许可页打开。完整 MPL 2.0 正文随包放在 `bundled/spdx-licenses/MPL-2.0.txt`，并为该数据单列许可入口。本说明在 `bundled/project-licenses/okhttp/`。

对应 MPL 源形式随发行附件 `maven-sources.tar.gz` 的 `upstream/okhttp-4984568367caaf359b82c452bd28b5e192824d1c.tar.gz` 提供；该附件与 APK 从同一发行渠道取得，见[对应源码交付说明](../SOURCE_DELIVERY.md)。上游为 [OkHttp 固定提交](https://github.com/square/okhttp/tree/4984568367caaf359b82c452bd28b5e192824d1c)，完整归档 SHA-256 为 `47f24864600a6e601b76a4e051cbc32f0b976ed537173ac36f9eda8ce88f726f`。保留原始 MPL 通知、输入和转换器，不将数据重新授权为 Apache 或 LGPL。

| 上游路径（相对该提交） | SHA-256 |
| --- | --- |
| `okhttp/src/test/resources/okhttp3/internal/publicsuffix/public_suffix_list.dat` | `e8b273972eb5a70e888bd3e7d7c5b9b04e600a59d69def9136a74d70ae6fcdd3` |
| `okhttp/src/test/java/okhttp3/internal/publicsuffix/PublicSuffixListGenerator.java` | `f2017cf7d4479b591529ba39cc8b08b2d92928cfc93add6589b326cb33dd2719` |
| `okhttp/src/main/resources/okhttp3/internal/publicsuffix/publicsuffixes.gz` | `9af43e9995ec749e7a30eec4e5a87770d7e2027847084a07cca82060eff0c791` |
| 同目录 `NOTICE` | `8a9c58fbded5ea3474315e4a9824ca8b1486098a1a03e897e0b19419d5e1876a` |

[Maven 校验器](../../../tools/source_delivery.py)锁定实际 Maven JAR／POM 摘要，确认 JAR 中资源和 NOTICE 与此提交逐字节相同；同时按原 Java 转换器的 UTF-8 排序、正常规则／例外分区和大端长度编码，从 `.dat` 重算载荷，与解压 gzip 内容对照。随来源归档提供同一离线转换／验证脚本和完整 MPL 文本；无需执行上游生成器中抓取最新列表的网络步骤。展开上游源码后可运行：

```sh
python3 tools/source_delivery.py psl \
  --input /path/to/okhttp/okhttp/src/test/resources/okhttp3/internal/publicsuffix/public_suffix_list.dat \
  --output /tmp/publicsuffixes.gz
```

比较解压后字节；gzip 元数据／压缩器版本可能不同。发行 prepare／publish 均执行此验证，输入、版本或实际资源错配会失败。本轮已用真实 4.12.0 JAR 完成该核对；desugar 配置包来源已按固定 R8 提交与生成输入验证，`desugar.json` 非逐字节重建限制见 [SOURCE_DELIVERY](../SOURCE_DELIVERY.md)。本资料是网络依赖中的域名后缀规则，不是 Rime 词库。
