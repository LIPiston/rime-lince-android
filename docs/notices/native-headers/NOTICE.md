# 原生头文件依赖补充声明

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [许可总览](../../CREDITS.zh-CN.md) · [审计](../../LICENSE_AUDIT.zh-CN.md)

头文件实现可以编入静态库，不能仅凭 linkmap 没有单独的库名就排除。以下声明补充固定 SDK 原有的组件 LICENSE，不修改生成的 SDK、锁文件或第三方正文。本目录全部文件随 APK 放在 `bundled/project-licenses/native-headers/`。

| 组件及使用位置 | 原始声明及来源 |
| --- | --- |
| Darts Clone，Susumu Yata，librime 的 `src/rime/dict/prism.h` 包含 `darts.h` | [COPYING.darts-librime](COPYING.darts-librime)，逐字节取自 [librime 固定提交](https://github.com/SandyYuR/librime/blob/a0d695cce223efb8ee21b8f14cf08fbbb507bcbe/include/COPYING.darts-clone)，BSD 三条款原文 |
| Darts Clone，Susumu Yata，OpenCC 的 `src/DartsDict.cpp` 包含 `darts.h` | [COPYING.darts-opencc](COPYING.darts-opencc)，逐字节取自 [OpenCC 固定提交](https://github.com/BYVoid/OpenCC/blob/025f371dc76b598d77384fbdab90c937471844d8/deps/darts-clone-0.32h/COPYING.md)，BSD 两条款原文 |
| RapidJSON，THL A29 Limited／Tencent、Milo Yip，OpenCC 的 `src/Config.cpp` 使用 `document.h`、`schema.h`、`stringbuffer.h` | [LICENSE.rapidjson](LICENSE.rapidjson)，逐字节取自 [RapidJSON v1.1.0 固定提交](https://github.com/Tencent/rapidjson/blob/f54b0e47a08782a6131cc3d60f94d038fa6e0a51/license.txt)；保留 MIT、Windows 兼容头和测试代码各自范围 |

SDK 的 OpenCC 源归档已含 RapidJSON 的原始头文件版权声明，但没有根 license.txt；因此补入上游完整文本。该目录含后来加入的 `uri.h`，其 IBM 2021 原始版权头另按固定 OpenCC 归档逐字节摘录为 [COPYRIGHT.rapidjson-uri](COPYRIGHT.rapidjson-uri)，适用 MIT。上游文本中的测试／Windows 专用代码不因此视为实际 Android 组件。Marisa 的原文同时提供 BSD-2-Clause 或 LGPL-2.1-or-later 选择；本发行采用 BSD 两条款选项，完整双许可原文仍保留在 SDK 声明中。
