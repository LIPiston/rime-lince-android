# Android Core Library Desugaring

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [许可总览](../../CREDITS.zh-CN.md) · [审计](../../LICENSE_AUDIT.zh-CN.md)

应用通过特殊 Gradle configuration 使用 `com.android.tools:desugar_jdk_libs:2.1.5`。该版本 POM 声明 **GPLv2 with the Classpath Exception**；当前表达式为 `GPL-2.0-only WITH Classpath-exception-2.0`。它不是 Apache-2.0。Classpath 例外不取消库自身的源码和声明义务，也不改变其他独立模块各自的许可。

原文逐字节取自 Google 维护的 [desugar_jdk_libs 固定提交](https://github.com/google/desugar_jdk_libs/tree/73170c345e6a762fc6a1f0301bb15218850023ef)，该提交的 `VERSION_JDK11.txt` 为 `2.1.5`：

| 原文 | SHA-256 |
| --- | --- |
| [LICENSE](LICENSE)（含完整 GPLv2 和 Classpath 例外） | `4b9abebc4338048a7c2dc184e9f800deb349366bdf28eb23c2677a77b4c87726` |
| [ADDITIONAL_LICENSE_INFO](ADDITIONAL_LICENSE_INFO) | `a69bce275ba7a3570af6579cb0f55682cd75fedfcd49e0e8e9022270c447c916` |
| [ASSEMBLY_EXCEPTION](ASSEMBLY_EXCEPTION) | `a44eb7b5caf5534c6ef536b21edb40b4d6babf91bf97d9d45596868618b2c6fb` |

三份原文和本说明随包放在 `bundled/project-licenses/desugar/`；许可对话框还可离线打开相同的完整 LICENSE。组件源码不是本仓库根 LICENSE 的一部分。固定提交为来源定位证据，尚未通过从此提交重建、逐字节对照 Google Maven JAR；最终发行仍须交付该库准确对应的源码及构建材料。
