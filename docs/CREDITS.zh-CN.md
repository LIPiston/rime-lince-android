# 猞猁拼音 Android 致谢与许可

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [许可审计](LICENSE_AUDIT.zh-CN.md) · [发行规则](RULES.zh-CN.md#许可签名与发行)

更新日期：2026-12-19。本文按“组件、来源、许可、声明位置”组织，参考猞猁资源仓库的 [Credits.md](../rime/rime-lince/others/docs/Credits.md)。所参考文件与用户指定的独立猞猁工作区文件 SHA-256 相同；构建始终读取本仓库固定子模块，不读取维护者的本机路径。

## 贡献者说明

本仓库保留了上游项目的提交历史，因此 GitHub 贡献者列表也包含上游历史贡献者。感谢上游作者及贡献者的工作。

本衍生项目的当前维护者与新增贡献者如下：

- [LIPiston](https://github.com/LIPiston)：当前维护者，负责猞猁拼音 Android 的后续开发与维护。

## 许可范围与修改署名

本项目从 [SandyYuR/Zhongzhou-Goose](https://github.com/SandyYuR/Zhongzhou-Goose) 衍生，继承 [Fcitx5 Android](https://github.com/fcitx5-android/fcitx5-android) 及 [fxliang 的实现](https://github.com/fxliang/fcitx5-android)。感谢原作者及全部贡献者；保留原始历史、版权头及组件声明。

感谢 [CyIME](https://github.com/Cyletix/CyIME) 的作者与贡献者，本项目输入法层的自动纠错参考了 CyIME 的全拼纠错思路。

Android 前端及其修改沿用 [LGPL-2.1-or-later](../LICENSE)。Android 侧主要修改包括独立应用身份与图标、固定猞猁资源生成和事务安装、方案范围、原生设置与交互调整，以及用户统计的按需读取。具体变更以源码、历史和生成清单为准。猞猁方案主体及其对雾凇的修改为 GPL-3.0-only；第三方词表、脚本、原生库、素材各自保留条款，根 LICENSE 不替代它们的许可，也不单独决定组合 APK 的分发条件。

## 声明放置

本文及项目自维护声明集中在 `docs/`，许可证正文和固定子模块原件保留来源位置；构建复制到下表的既有包内路径。源码中的相对链接用于仓库内阅读；APK 路径以 `assets/` 为根。许可页通过“关于 → 开源软件许可 → 项目与资源声明”离线显示声明和可点击链接；笔画资料另有既有入口。运行依赖列出 SPDX 标识及已登记作者，可查看来源网址，并随包提供标准正文和解析到的 JAR／AAR 原始 LICENSE／NOTICE。以下是来源与放置索引，不是对所有组件的重新授权。

| 范围 | 来源、许可与完整声明 | APK 内位置 |
| --- | --- | --- |
| Android 前端 | [根 LICENSE](../LICENSE)，LGPL-2.1-or-later；源码版权头保留 Fcitx5 Android／中州鹅／其他贡献者 | `bundled/project-licenses/LICENSE`，本说明在同目录 |
| 猞猁方案、词库、Lua、OpenCC 映射 | [资源 Credits](../rime/rime-lince/others/docs/Credits.md)、[GPLv3](../rime/rime-lince/LICENSE)、[补充条款正文](../rime/rime-lince/others/docs/licenses)；作者包括 LIPiston、Dvel 及其上游贡献者 | `bundled/rime-lince/licenses/`，清单为 `bundled/rime-lince/manifest.json` |
| 共享标点、按键及符号预设 | [rime/rime-prelude](https://github.com/rime/rime-prelude)，[LGPL-3.0](../native/rime-prelude/LICENSE)，与 GPLv3 正文一并阅读 | `bundled/project-licenses/rime-prelude-LICENSE`；GPLv3 在 `bundled/rime-lince/licenses/COPYING.lince` |
| librime、原生扩展和依赖 | [固定 SDK 锁](../native/rime-sdk.lock.json)、[原生说明](native/README.md)；实际版本、补丁和来源以 SDK 的 source-manifest 为准 | `bundled/rime-sdk-licenses/`、`bundled/rime-sdk-manifest.json`、`bundled/rime-sdk-sources/<ABI>/source-manifest.json` |
| Darts Clone／RapidJSON 头文件实现 | [原始条款与使用位置](notices/native-headers/NOTICE.md)；librime 内 Darts 为 BSD 三条款，OpenCC 内 Darts 为 BSD 两条款，RapidJSON 运行代码为 MIT，保留 IBM URI 代码署名 | `bundled/project-licenses/native-headers/` |
| Android NDK 运行库 | 当前链接产物中的 `libc++_shared.so`、`libunwind.a`、`libclang_rt.builtins-aarch64-android.a`；[来源与范围](notices/ndk/NOTICE.md) | `bundled/project-licenses/ndk-runtime-NOTICE.md`、`bundled/project-licenses/NOTICE-LLVM-NDK-28.0.13004108.txt` |
| 笔画资料与轨迹识别 | [完整来源、修改和专利提示](tools/stroke-data/NOTICE.md)；rime-stroke 为 LGPL-3.0-only，Youmo/cnchar 数据保留 MIT 声明，识别代码沿用 LGPL-2.1-or-later | `bundled/stroke-licenses/`，运行数据在 `usr/share/rime-data/stroke-filter.tsv` |
| Emoji 搜索数据 | [Unicode License V3](../app/src/main/assets/bundled/symbols/emoji-search-LICENSE.txt)，保留 Unicode 版权声明 | `bundled/symbols/emoji-search-LICENSE.txt` |
| ClearURLs 规则 | [固定来源与完整声明](notices/clearurls/NOTICE.md)，LGPLv3 与 GPLv3 正文 | `clearurls/NOTICE.md`、`clearurls/LICENSE.LGPL-3.0.txt`、`clearurls/COPYING.GPL-3.0.txt` |
| Material Symbols 图形 | Google [Material Symbols](https://github.com/google/material-design-icons)，[Apache-2.0 正文](../artwork/material-symbols-LICENSE.txt)；保留资源中的来源说明 | `bundled/project-licenses/material-symbols-LICENSE.txt` |
| 旧版 Material Icons 电话图形 | 文件头标明 Google 2014、CC-BY-4.0；[署名、适配说明与原文](notices/material-icons/NOTICE.md) | `bundled/project-licenses/material-icons-call-NOTICE.md`、`bundled/project-licenses/CC-BY-4.0.txt` |
| Maven 运行时组件 | 当前变体实际解析的 AboutLibraries 清单；保留 SPDX 标识、开发者／来源元数据和每个 JAR／AAR 内的原始许可文件 | `aboutlibraries.json`、`bundled/maven-licenses/<group>/<artifact>/<version>/` |
| 离线许可正文 | 九份 SPDX 标准文本和一份 desugaring 上游完整许可；固定来源及 SHA-256 见 [正文索引](notices/spdx/README.md) | `bundled/spdx-licenses/<SPDX-ID或表达式>.txt`；许可页离线显示 |
| Core library desugaring | `com.android.tools:desugar_jdk_libs:2.1.5`，GPL-2.0-only WITH Classpath-exception-2.0；[固定来源与原文](notices/desugar/NOTICE.md) | `aboutlibraries.json`、`bundled/project-licenses/desugar/`，完整许可另供组件页离线显示 |
| OkHttp 内 Public Suffix List | [原始 NOTICE、MPL-2.0 与来源待办](notices/okhttp/NOTICE.md)；独立于 OkHttp 的 Apache-2.0 代码许可 | `bundled/maven-licenses/com/squareup/okhttp3/okhttp/4.12.0/`、`bundled/spdx-licenses/MPL-2.0.txt` |
| 设置配色生成 | Google Material Color Utilities，[固定来源、参数](tools/settings-ui-palettes/README.md)及 [Apache-2.0 正文](../tools/settings-ui-palettes/LICENSE-Material-Color-Utilities.txt)；普通构建不运行生成器 | `bundled/project-licenses/LICENSE-Material-Color-Utilities.txt` |
| 字体模块 | [继承及适配来源](notices/FONT_ORIGIN.md)，前端沿用 LGPL-2.1-or-later，Tigcitr 的确切来源与授权仍待补证；未内置第三方字体二进制 | `bundled/project-licenses/FONT_ORIGIN.md`；用户导入字体遵循各自条款 |
| 应用与工具栏图标 | 用户提供的 Gemini 生成图、SVG 转换及继承图形，[来源及未闭环条目](branding/NOTICE.md)；不套用历史图标的 CC0 声明 | 图标资源及 `bundled/project-licenses/branding-NOTICE.md` |
| 本次修改对应源码 | [交付状态、获取与核对说明](notices/SOURCE_DELIVERY.md)；公开仓库为 [LIPiston/rime-lince-android](https://github.com/LIPiston/rime-lince-android) | `bundled/project-licenses/SOURCE_DELIVERY.md`；关于页“Android 修改源码” |

资源生成副本只为声明调整相对链接：本地许可正文指向同目录，源文件及资源仓库文档指向 Gitlink 的固定提交。原始 Credits 和全部许可正文保存在子模块；许可正文逐字节复制。生成声明同时标明 Android 对方案列表和统计 Lua 的修改。声明材料留在宿主资产中，不复制进用户 Rime 数据目录。

Android 自维护声明由 `tools/lince/package_notices.py` 生成包内副本，包内已有文件的链接改为对应资产路径，尚只在源码树中的文件使用 `lince-source` 定位并显示源码包路径与交付说明，不冒充公开下载地址。`link-manifest.json` 记录源文件／生成文件摘要和链接映射，构建检查实际合并资产的目标。只有自维护声明调整链接；第三方 LICENSE／NOTICE／COPYING 原文保持字节不变。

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
| [Marisa](https://github.com/s-yata/marisa-trie) | 原文为 BSD-2-Clause 或 LGPL-2.1-or-later；本发行采用 BSD-2-Clause | `marisa/COPYING.md`，保留完整原文 |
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

## 补充来源与证据缺口

下列内容记录已发现但尚未闭合的来源证据，不替代[猞猁资源 Credits](../rime/rime-lince/others/docs/Credits.md)，也不为未核实的数据或代码新增授权。

| 影响内容 | 已核实信息 | 仍需补齐的材料 |
| --- | --- | --- |
| `cn_dicts/8105.dict.yaml`；维基词典贡献者、Dvel 及后续维护者 | [维基词典拼音索引](https://zh.wiktionary.org/wiki/Appendix:%E6%B1%89%E8%AF%AD%E6%8B%BC%E9%9F%B3%E7%B4%A2%E5%BC%95/%E9%80%9A%E7%94%A8%E8%A7%84%E8%8C%83%E6%B1%89%E5%AD%97%E8%A1%A8)当前页脚标示 [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/)；词表头说明增加、调整读音及权重 | 实际提取修订号／日期和当时条款、所取内容范围、贡献者历史及修改链；当前页脚不能证明原始提取时适用版本，应核对署名及共享条件 |
| 同一字表的频率；北京语言大学相关语料整理者 | [25 亿字语料汉字字频表](https://faculty.blcu.edu.cn/xinghb/zh_CN/article/167473/content/1437.htm) | 原始发布文件、作者／权利人、数据使用和再分发条件；取得授权或使用独立授权的频率来源，并记录转换方式 |
| `cn_dicts/base.dict.yaml` 中《现代汉语常用词表》；国家语言文字工作委员会、indiejoseph 整理，Dvel 等合并修订 | [indiejoseph 的 gist](https://gist.github.com/indiejoseph/eae09c673460aa0b56db)；现有 Credits 已署名 | 固定 gist 修订／原始出版来源、整理与底层内容各自的使用条件，以及合并条目的来源对应；不能把 gist 可下载或 base 的 GPL 声明当作全部底层数据的授权 |
| 字体设置与存储集成；Tigcitr | 现有字体声明保留了 Tigcitr 归属；Android 历史记录了字体／主题导入提交 `92f2018915e8b76636a5ba766dcf646ff292bbf8` | Tigcitr 的确切仓库、源代码修订、原始版权声明及适用许可证仍待恢复；该归属名称和历史提交本身不构成授权证明 |

这些记录并不认定每个汉字、词语、事实、频率数值或代码片段必然受版权保护；仍需根据实际复制内容、编排方式及适用权利逐项判断。现有 `bundle-policy.json` 的发行门禁只自动覆盖五项既有数据阻塞，清除门禁报错不等于本节的来源审查已经完成。

如任何作者、权利人或贡献者认为本项目包含不应使用、署名不完整或违反授权条件的内容，请立即通过[项目 Issue](https://github.com/LIPiston/rime-lince-android/issues)或[LIPiston 的 GitHub 主页](https://github.com/LIPiston)联系维护者。我们会核实相关主张，并在确认存在问题后立即删除或调整对应内容。

## 分发前仍须完成

本轮补齐声明位置、离线入口和生成链接，未取得新的授权。萌娘、Minecraft、香港天文台、Google 英文语料、搜狗热词五项仍由分发门禁阻止公开分发，状态以[资源策略](../rime/bundle-policy.json)为准。本页“补充来源与证据缺口”中的数据、字体来源、图标可分发依据、实际 Maven／原生组件的通知与对应源码、安装／重链接材料，以及组合方式仍需核查。保留文本和提供链接不自动满足全部分发义务。

正式材料按 [发行规则](RULES.zh-CN.md#许可签名与发行) 配对实际 APK、源码、补丁、构建输入和 hash。已排除的皮肤、字体、旧布局、桌面配置、Foxy 相关资源和历史测试材料不因留在源码历史中就视为随 APK 发行；源码归档的内容和许可也须独立审核。
