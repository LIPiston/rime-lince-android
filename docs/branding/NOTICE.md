# 猞猁图标

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [许可总览](../CREDITS.zh-CN.md)

当前应用图标由用户提供，使用 Gemini 生成。原始图片为 [lince-gemini-original.png](../../branding/lince-gemini-original.png)，SHA-256 为 `bd00ed5b013c15f94cb6fddaa1f5b6a3c3c158b2f10c6796c7378bc986ed5ff5`。

Android 适配只提取图中的猞猁与文字，去除原图外围灰角，补充绿色背景、安全区留白与单色遮罩。用 `python3 branding/generate_icons.py`（需要 Pillow）可重新生成已入库的各密度图标；普通 Gradle 构建不需要 Pillow。`ic_brand_goose` 仅保留资源标识兼容。

Gemini 生成图不沿用旧图标的 CC0 声明。旧几何图标源 [lynx.svg](../../branding/lynx.svg) 是 2026-12-18 本项目绘制的历史素材，仍以 [CC0-1.0](https://creativecommons.org/publicdomain/zero/1.0/) 提供，当前应用不再使用。

## 其他用户提供或来源待核实的图形

本轮非词库审计还检查了 Android drawable。`ic_language_switch_zh.xml`／`ic_language_switch_ascii.xml` 的文件头仅记载用户提供的中／英 SVG，目前由默认图标槽实际使用；仓库没有保存这些源图的作者和许可证明。`ic_logo_unicode.xml` 由 Unicode 按键使用，也没有单独的图形来源声明。数据文件的 Unicode License V3 不能自动当作标志或商标授权。

`ic_zdic_24.xml`、`ic_baidu_baike_24.xml`、`ic_today_24.xml`、`ic_bilibili_24.xml`、`ic_youdao_24.xml` 是继承的工具栏图形，头部仅记载用户提供／源 SVG 路径或商标名称。当前没有直接生产引用，但 Debug 未开启资源裁剪，仍进入 APK；仅排除 `bundled/icon_sources/` 不会排除转换后的 drawable。已有布局也能按资源名请求图形，因此本轮没有擅自删除这些兼容资源。

以上条目不新增或推定许可，不宣称获得相应品牌方认可。公开分发前需要补充可核验来源及适用授权，或明确替换／移除方案并验证兼容布局。Gemini 图标的适用服务条款与拟发行场景也仍待核实；详见[许可审计](../LICENSE_AUDIT.zh-CN.md)。
