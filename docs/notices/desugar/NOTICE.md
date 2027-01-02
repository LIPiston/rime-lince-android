# Android Core Library Desugaring

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [许可总览](../../CREDITS.zh-CN.md) · [审计](../../LICENSE_AUDIT.zh-CN.md)

应用通过特殊 Gradle configuration 使用 `com.android.tools:desugar_jdk_libs:2.1.5`。该版本 POM 声明 **GPLv2 with the Classpath Exception**；当前表达式为 `GPL-2.0-only WITH Classpath-exception-2.0`。它不是 Apache-2.0。Classpath 例外不取消库自身的源码和声明义务，也不改变其他独立模块各自的许可。

原文逐字节取自 Google 维护的 [desugar_jdk_libs 固定提交](https://github.com/google/desugar_jdk_libs/tree/73170c345e6a762fc6a1f0301bb15218850023ef)，该提交的 `VERSION_JDK11.txt` 为 `2.1.5`：

| 原文 | SHA-256 |
| --- | --- |
| [LICENSE](LICENSE)（含完整 GPLv2 和 Classpath 例外） | `4b9abebc4338048a7c2dc184e9f800deb349366bdf28eb23c2677a77b4c87726` |
| [ADDITIONAL_LICENSE_INFO](ADDITIONAL_LICENSE_INFO) | `a69bce275ba7a3570af6579cb0f55682cd75fedfcd49e0e8e9022270c447c916` |
| [ASSEMBLY_EXCEPTION](ASSEMBLY_EXCEPTION) | `a44eb7b5caf5534c6ef536b21edb40b4d6babf91bf97d9d45596868618b2c6fb` |

三份原文和本说明随包放在 `bundled/project-licenses/desugar/`；许可对话框还可离线打开相同的完整 LICENSE。组件源码不是本仓库根 LICENSE 的一部分。发行收集器实际取得该固定提交的完整归档（含 `BUILD`、`jdk11/src/BUILD`、`tools/build_maven_artifact.py`），校验版本与三份原文，随 Maven 来源归档交付；归档摘要和二进制／POM 绑定见[源码交付说明](../SOURCE_DELIVERY.md)。此证据不是逐字节重建 Google JAR 的声明。

传递组件 `com.android.tools:desugar_jdk_libs_configuration:2.1.5` 的 POM 与包内 LICENSE 为 BSD-3-Clause，来自 R8。它除准确 JSON 配置外还有 29 个编译 class、`java/time/TimeConversions.class`、`java/util/OptionalConversions.class`、包装／转换 class 和 lint API 资料，不能用仅提取 JSON 的方式宣称其源码完整。官方 sources classifier 不可取得；现已以固定 R8 提交 `c331a820ddae7dea41f41a04375b784486d0f705` 的完整源归档、构建脚本与固定输入证明全部 29 个 class 对应 `src/library_desugar/java/java/**` 的 17 个源文件（JDK8 与 ASM 9.7.1 `CustomConversionAsmRewriteDescription` 转换后逐字节一致），`custom_conversion.tar.gz` 的 29 个 class 与配置包逐字节相同；两份 lint 文件由固定 `desugar.json`、实现归档、Android 34 与同修订 `r8.jar` 逐字节复现。配置生成输入 `custom_conversion.tar.gz`、`desugar_jdk_libs_11.tar.gz`、Android 33／34 与 `r8.jar` 均由校验器固定；`desugar.json` 的 R8 并行输出顺序／前缀别名非确定，不声称逐字节重建，只证明规范语义等价。详见[源码交付说明](../SOURCE_DELIVERY.md)。
