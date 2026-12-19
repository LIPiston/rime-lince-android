# 猞猁图标

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [许可总览](../CREDITS.zh-CN.md)

当前应用图标由用户提供，使用 Gemini 生成。原始图片为 [lince-gemini-original.png](../../branding/lince-gemini-original.png)，SHA-256 为 `bd00ed5b013c15f94cb6fddaa1f5b6a3c3c158b2f10c6796c7378bc986ed5ff5`。

Android 适配只提取图中的猞猁与文字，去除原图外围灰角，补充绿色背景、安全区留白与单色遮罩。用 `python3 branding/generate_icons.py`（需要 Pillow）可重新生成已入库的各密度图标；普通 Gradle 构建不需要 Pillow。`ic_brand_goose` 仅保留资源标识兼容。

Gemini 生成图不沿用旧图标的 CC0 声明。旧几何图标源 [lynx.svg](../../branding/lynx.svg) 是 2026-12-18 本项目绘制的历史素材，仍以 [CC0-1.0](https://creativecommons.org/publicdomain/zero/1.0/) 提供，当前应用不再使用。

## Gemini 条款依据与适用范围

维护者确认原图由其使用 Gemini 生成。本轮于 2026-12-19 核对的 [Google 服务条款](https://policies.google.com/terms?hl=zh-cn)在“Google 服务中的内容 → 您的内容”中写明：“我们的部分服务允许您生成原创内容。Google 不会对这类内容声明所有权。”官方[图像生成帮助](https://support.google.com/gemini/answer/14286560?hl=zh-Hans)也介绍了生成、编辑、下载和分享图像的功能。现有材料未显示仅因图像由 Gemini 生成就不能将其用于本应用；无需仅以生成来源为由替换图标。

Google 不主张所有权不等于保证生成内容具有独占著作权，或保证没有第三方版权、商标及隐私权问题。使用仍须遵守实际适用的服务条款和[生成式 AI 使用政策](https://policies.google.com/terms/generative-ai/use-policy?hl=zh-cn)。[原生成式 AI 附加条款页面](https://policies.google.com/terms/generative-ai?hl=zh-cn)说明相关内容已自 2024-05-22 纳入总条款，特定协议引用的例外按该协议处理。

原图的具体生成日期、当时适用地区及使用普通 Gemini 应用还是 API／Vertex AI 尚未记录；本次读到的现行网页不冒充生成时的合同版本，若实际使用 API／Vertex AI，还需按对应服务条款核对。用户提供的 AI 条款概括只作查询线索，不作为 Google 原文或额外授权。

总条款对 Google 服务内容中的品牌、徽标和法律声明有保护要求，但不能由此一概推导为所有生成图片均禁止裁剪或调整尺寸。本项目保留上述原图摘要和 Android 适配说明，不据这条概括认定既有适配违规，也不宣称已经核实原图中可见标识或 SynthID 的状态。Google 的服务条款不作为本图标的开源许可证。

## 其他来源待核实的图形

本轮非词库审计还检查了 Android drawable。`ic_language_switch_zh.xml`／`ic_language_switch_ascii.xml` 的文件头仅记载用户提供的中／英 SVG，目前由默认图标槽实际使用；仓库没有保存这些源图的作者和许可证明。`ic_logo_unicode.xml` 由 Unicode 按键使用，也没有单独的图形来源声明。数据文件的 Unicode License V3 不能自动当作标志或商标授权。

`ic_zdic_24.xml`、`ic_baidu_baike_24.xml`、`ic_today_24.xml`、`ic_bilibili_24.xml`、`ic_youdao_24.xml` 是继承的工具栏图形，头部仅记载用户提供／源 SVG 路径或商标名称。当前没有直接生产引用，但 Debug 未开启资源裁剪，仍进入 APK；仅排除 `bundled/icon_sources/` 不会排除转换后的 drawable。已有布局也能按资源名请求图形，因此本轮没有擅自删除这些兼容资源。

以上共八份图形文件，并非八位用户。文件头的“用户提供”是继承的来源注释，未记录提供者身份，不能据此认定由当前维护者提供。它们与上文 Gemini 原图分开记录；Google 对生成内容的条款不能为它们提供授权。公开分发前需要补充可核验来源及适用授权，或明确替换／移除方案并验证兼容布局；本说明不新增或推定许可，也不宣称获得相应品牌方认可。其余交付条件见[许可审计](../LICENSE_AUDIT.zh-CN.md)。
