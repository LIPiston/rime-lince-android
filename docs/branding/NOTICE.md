# 猞猁图标

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [许可总览](../CREDITS.zh-CN.md)

当前应用图标由用户提供，使用 Gemini 生成。原始图片为 [lince-gemini-original.png](../../branding/lince-gemini-original.png)，SHA-256 为 `bd00ed5b013c15f94cb6fddaa1f5b6a3c3c158b2f10c6796c7378bc986ed5ff5`。

Android 适配只提取图中的猞猁与文字，去除原图外围灰角，补充背景、安全区留白与单色遮罩。Release 图标保留绿色背景，Debug 图标使用暖杏陶土橙色背景（`#E89D71`）；两者共用猞猁与文字图案，自适应图标和各密度 PNG 使用各自的背景色。用 `python3 branding/generate_icons.py`（需要 Pillow）可重新生成已入库的各密度图标；普通 Gradle 构建不需要 Pillow。`ic_brand_goose` 仅保留资源标识兼容。

Gemini 生成图不沿用旧图标的 CC0 声明。旧几何图标源 [lynx.svg](../../branding/lynx.svg) 是 2026-12-18 本项目绘制的历史素材，仍以 [CC0-1.0](https://creativecommons.org/publicdomain/zero/1.0/) 提供，当前应用不再使用。

## Gemini 条款依据与适用范围

维护者确认原图由其使用 Gemini 生成。本轮于 2026-12-19 核对的 [Google 服务条款](https://policies.google.com/terms?hl=zh-cn)在“Google 服务中的内容 → 您的内容”中写明：“我们的部分服务允许您生成原创内容。Google 不会对这类内容声明所有权。”官方[图像生成帮助](https://support.google.com/gemini/answer/14286560?hl=zh-Hans)也介绍了生成、编辑、下载和分享图像的功能。现有材料未显示仅因图像由 Gemini 生成就不能将其用于本应用；无需仅以生成来源为由替换图标。

Google 不主张所有权不等于保证生成内容具有独占著作权，或保证没有第三方版权、商标及隐私权问题。使用仍须遵守实际适用的服务条款和[生成式 AI 使用政策](https://policies.google.com/terms/generative-ai/use-policy?hl=zh-cn)。[原生成式 AI 附加条款页面](https://policies.google.com/terms/generative-ai?hl=zh-cn)说明相关内容已自 2024-05-22 纳入总条款，特定协议引用的例外按该协议处理。

原图的具体生成日期、当时适用地区及使用普通 Gemini 应用还是 API／Vertex AI 尚未记录；本次读到的现行网页不冒充生成时的合同版本，若实际使用 API／Vertex AI，还需按对应服务条款核对。用户提供的 AI 条款概括只作查询线索，不作为 Google 原文或额外授权。

总条款对 Google 服务内容中的品牌、徽标和法律声明有保护要求，但不能由此一概推导为所有生成图片均禁止裁剪或调整尺寸。本项目保留上述原图摘要和 Android 适配说明，不据这条概括认定既有适配违规，也不宣称已经核实原图中可见标识或 SynthID 的状态。Google 的服务条款不作为本图标的开源许可证。

## 中／英切换图标

键盘和工具栏使用地球图标 [ic_baseline_language_24.xml](../../app/src/main/res/drawable/ic_baseline_language_24.xml)，继承自 Fcitx5 Android 的 [bca91c06](https://github.com/fcitx5-android/fcitx5-android/commit/bca91c06c9aef9f2aac0972898268598f17fcf11) 提交，颜色由调用方控制。

图形来自 Google Material Icons 的 [language SVG](https://github.com/google/material-design-icons/blob/10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7/src/action/language/materialicons/24px.svg)，按该项目的 [Apache-2.0 许可](https://github.com/google/material-design-icons/blob/10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7/LICENSE)使用；[完整正文](../notices/spdx/Apache-2.0.txt)随 APK 离线提供。该许可与旧电话图形的 CC BY 4.0 文件头分别记录。
