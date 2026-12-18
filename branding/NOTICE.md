# 猞猁图标

当前应用图标由用户提供，使用 Gemini 生成。原始图片为 [lince-gemini-original.png](lince-gemini-original.png)，SHA-256 为 `bd00ed5b013c15f94cb6fddaa1f5b6a3c3c158b2f10c6796c7378bc986ed5ff5`。

Android 适配只提取图中的猞猁与文字，去除原图外围灰角，补充绿色背景、安全区留白、单色遮罩与调试标记。用 `python3 branding/generate_icons.py`（需要 Pillow）可重新生成已入库的各密度图标；普通 Gradle 构建不需要 Pillow。`ic_brand_goose` 仅保留资源标识兼容。

Gemini 生成图不沿用旧图标的 CC0 声明。旧几何图标源 [lynx.svg](lynx.svg) 是 2026-12-18 本项目绘制的历史素材，仍以 [CC0-1.0](https://creativecommons.org/publicdomain/zero/1.0/) 提供，当前应用不再使用。
