# 猞猁拼音 Android 致谢与许可

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [发行待办](RELEASE_CHECKLIST.zh-CN.md)

更新日期：2026-12-19。本文按“组件、来源、许可、声明位置”组织，参考猞猁资源仓库的 [Credits.md](../rime/rime-lince/others/docs/Credits.md)。所参考文件与用户指定的独立猞猁工作区文件 SHA-256 相同；构建始终读取本仓库固定子模块，不读取维护者的本机路径。

## 许可范围与修改署名

[LIPiston](https://github.com/LIPiston) 维护独立的猞猁拼音 Android。本项目从 [SandyYuR/Zhongzhou-Goose](https://github.com/SandyYuR/Zhongzhou-Goose) 衍生，继承 [Fcitx5 Android](https://github.com/fcitx5-android/fcitx5-android) 及 [fxliang 的实现](https://github.com/fxliang/fcitx5-android)。感谢原作者及全部贡献者；保留原始历史、版权头及组件声明。

Android 前端及其修改沿用 [LGPL-2.1-or-later](../LICENSE)。Android 侧主要修改包括独立应用身份与图标、固定猞猁资源生成和事务安装、方案范围、原生设置与交互调整，以及用户统计的按需读取。具体变更以源码、历史和生成清单为准。猞猁方案主体及其对雾凇的修改为 GPL-3.0-only；第三方词表、脚本、原生库、素材各自保留条款，根 LICENSE 不替代它们的许可，也不单独决定组合 APK 的分发条件。

## 声明放置

本文及项目自维护声明集中在 `docs/`，许可证正文和固定子模块原件保留来源位置；构建复制到下表的既有包内路径。源码中的相对链接用于仓库内阅读；APK 路径以 `assets/` 为根。许可页通过“关于 → 开源软件许可 → 项目与资源声明”离线显示原文；笔画资料另有既有入口。Maven 组件继续使用生成的第三方库列表。以下是来源与放置索引，不是对所有组件的重新授权。

| 范围 | 来源、许可与完整声明 | APK 内位置 |
| --- | --- | --- |
| Android 前端 | [根 LICENSE](../LICENSE)，LGPL-2.1-or-later；源码版权头保留 Fcitx5 Android／中州鹅／其他贡献者 | `bundled/project-licenses/LICENSE`，本说明在同目录 |
| 猞猁方案、词库、Lua、OpenCC 映射 | [资源 Credits](../rime/rime-lince/others/docs/Credits.md)、[GPLv3](../rime/rime-lince/LICENSE)、[补充条款正文](../rime/rime-lince/others/docs/licenses)；作者包括 LIPiston、Dvel 及其上游贡献者 | `bundled/rime-lince/licenses/`，清单为 `bundled/rime-lince/manifest.json` |
| 共享标点、按键及符号预设 | [rime/rime-prelude](https://github.com/rime/rime-prelude)，[LGPL-3.0](../native/rime-prelude/LICENSE)，与 GPLv3 正文一并阅读 | `bundled/project-licenses/rime-prelude-LICENSE`；GPLv3 在 `bundled/rime-lince/licenses/COPYING.lince` |
| librime、原生扩展和依赖 | [固定 SDK 锁](../native/rime-sdk.lock.json)、[原生说明](native/README.md)；实际版本、补丁和来源以 SDK 的 source-manifest 为准 | `bundled/rime-sdk-licenses/`、`bundled/rime-sdk-manifest.json`、`bundled/rime-sdk-sources/<ABI>/source-manifest.json` |
| 笔画资料与轨迹识别 | [完整来源、修改和专利提示](tools/stroke-data/NOTICE.md)；rime-stroke 为 LGPL-3.0-only，Youmo/cnchar 数据保留 MIT 声明，识别代码沿用 LGPL-2.1-or-later | `bundled/stroke-licenses/`，运行数据在 `usr/share/rime-data/stroke-filter.tsv` |
| Emoji 搜索数据 | [Unicode License V3](../app/src/main/assets/bundled/symbols/emoji-search-LICENSE.txt)，保留 Unicode 版权声明 | `bundled/symbols/emoji-search-LICENSE.txt` |
| ClearURLs 规则 | [固定来源与完整声明](notices/clearurls/NOTICE.md)，LGPLv3 与 GPLv3 正文 | `clearurls/NOTICE.md`、`clearurls/LICENSE.LGPL-3.0.txt`、`clearurls/COPYING.GPL-3.0.txt` |
| Material Symbols 图形 | Google [Material Symbols](https://github.com/google/material-design-icons)，[Apache-2.0 正文](../artwork/material-symbols-LICENSE.txt)；保留资源中的来源说明 | `bundled/project-licenses/material-symbols-LICENSE.txt` |
| 设置配色生成 | Google Material Color Utilities，[固定来源、参数](tools/settings-ui-palettes/README.md)及 [Apache-2.0 正文](../tools/settings-ui-palettes/LICENSE-Material-Color-Utilities.txt)；普通构建不运行生成器 | `bundled/project-licenses/LICENSE-Material-Color-Utilities.txt` |
| 字体模块 | [继承及适配来源](notices/FONT_ORIGIN.md)，LGPL-2.1-or-later；未内置第三方字体二进制 | 模块在应用中；用户导入字体遵循各自条款 |
| 应用图标 | 用户提供的 Gemini 生成图和 Android 适配，[来源说明](branding/NOTICE.md)；不套用历史图标的 CC0 声明 | 图标资源及 `bundled/project-licenses/branding-NOTICE.md` |

资源生成副本只为声明调整相对链接：本地许可正文指向同目录，源文件及资源仓库文档指向 Gitlink 的固定提交。原始 Credits 和全部许可正文保存在子模块；许可正文逐字节复制。生成声明同时标明 Android 对方案列表和统计 Lua 的修改。声明材料留在宿主资产中，不复制进用户 Rime 数据目录。

## 原生组件

本表记录锁定 SDK 的组件许可种类；实际版权人、双重许可选项和免责声明以随 SDK 提供的完整文本为准。[显示元数据](../app/licenses/libraries)不替代源码清单，SDK 升级时须同时核对。

| 组件 | 许可 | SDK 声明位置（相对 `native/rime-sdk/licenses/`） |
| --- | --- | --- |
| [librime](https://github.com/rime/librime)／[下游 Android 适配](https://github.com/SandyYuR/librime) | BSD-3-Clause | `librime-LICENSE` |
| [librime-lua](https://github.com/hchunhui/librime-lua) | BSD-3-Clause | `librime-lua/LICENSE` |
| [librime-octagram](https://github.com/lotem/librime-octagram) | BSD-3-Clause | `librime-octagram/LICENSE` |
| [librime-predict-leveldb](https://github.com/fxliang/librime-predict-leveldb) | BSD-3-Clause | `librime-predict/LICENSE` |
| [LevelDB](https://github.com/google/leveldb) | BSD-3-Clause | `leveldb/LICENSE` |
| [Lua](https://www.lua.org/) | MIT | `lua/Lua-license.html`，含完整版权及 MIT 声明，许可页显示可读正文 |
| [Marisa](https://github.com/s-yata/marisa-trie) | BSD-2-Clause 或 LGPL-2.1-or-later，按原文可选择 | `marisa/COPYING.md` |
| [OpenCC](https://github.com/BYVoid/OpenCC) | Apache-2.0 | `opencc/LICENSE` |
| [yaml-cpp](https://github.com/jbeder/yaml-cpp) | MIT | `yaml-cpp/LICENSE` |
| [spdlog](https://github.com/gabime/spdlog) | MIT；当前 SDK 兼容归档不必然参与最终链接 | `spdlog/LICENSE` |
| [Boost](https://www.boost.org/) | BSL-1.0；用于引擎构建 | `boost/LICENSE_1_0.txt` |

## 资源的第三方条件

完整文件、作者、来源、转换方式及许可链接继续由资源 [Credits](../rime/rime-lince/others/docs/Credits.md) 维护，不在 Android 另抄一份易过期的词库全集。重点包括：

- Unihan／Emoji 采用 Unicode License V3；pinyin-data、THUOCL、Shewer Lu 的相关内容保留 MIT 版权声明；腾讯词向量保留 CC BY 3.0 信息。
- 简化字八股文、以词定字与数字金额大写原作保留 LGPLv3；CPD 转换和去重保留作者、CC BY-SA 4.0、来源及修改说明。
- 萌娘百科及贡献者、中文 Minecraft Wiki 及贡献者与词库生成项目分别署名。生成代码的 MIT／Unlicense 不覆盖生成数据的 CC BY-NC-SA 条件。
- 农历数据保留香港特别行政区政府／香港天文台的来源、知识产权公告、使用条件及指定免责声明；脚本的项目许可不替代数据条件。
- Norvig 的 MIT 许可只覆盖其贡献；Google 英文语料更早来源和搜狗热词的再分发权仍须核实。

## 分发前仍须完成

本轮补齐声明位置、离线入口和生成链接，未取得新的授权。萌娘、Minecraft、香港天文台、Google 英文语料、搜狗热词五项仍由分发门禁阻止公开分发。图标的可分发依据、所有实际 Maven／原生组件的通知与对应源码、安装／重链接材料，以及组合方式仍需逐项核查。保留文本和提供链接不自动满足全部分发义务。

正式材料按 [发行检查单](RELEASE_CHECKLIST.zh-CN.md) 配对实际 APK、源码、补丁、构建输入和 hash。已排除的皮肤、字体、旧布局、桌面配置、Foxy 相关资源和历史测试材料不因留在源码历史中就视为随 APK 发行；源码归档的内容和许可也须独立审核。
