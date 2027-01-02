# 猞猁拼音 Android 致谢与许可

导航：[文档索引](DOCUMENTATION.zh-CN.md) · [许可审计](LICENSE_AUDIT.zh-CN.md) · [发行规则](RULES.zh-CN.md#许可签名与发行)

更新日期：2027-01-02。本文列出作者、许可、来源及包内声明；资源明细见固定子模块的 [Credits.md](../rime/rime-lince/others/docs/Credits.md)。

## 贡献者说明

本项目由 [LIPiston](https://github.com/LIPiston) 维护。仓库保留上游提交历史，GitHub 贡献者列表包含上游贡献者。

## 许可范围与修改署名

本项目从 [SandyYuR/Zhongzhou-Goose](https://github.com/SandyYuR/Zhongzhou-Goose) 衍生，继承 [Fcitx5 Android](https://github.com/fcitx5-android/fcitx5-android) 及 [fxliang 的实现](https://github.com/fxliang/fcitx5-android)。感谢原作者及全部贡献者；保留原始历史、版权头及组件声明。

感谢 [CyIME](https://github.com/Cyletix/CyIME) 的作者与贡献者，初版纠错参考了 CyIME 等已有输入法的全拼纠错思路；内置 14 键参考其大写合并码、小写精确字母与左右滑动约定。第二版纠错参考 [Wlaina/Ifboard](https://github.com/Wlaina/Ifboard)；第三版纠错参考以下四篇公开论文，均仅参考公开研究思路，未复制代码、词库或模型。

整段纠错的设计参考如下；该纠错实现未复制这些项目的代码、词库或模型，仅参考公开研究思路。

| 项目 | 参考内容 |
| --- | --- |
| [Fcitx5 Android](https://github.com/fcitx5-android/fcitx5-android)／[Chinese addons](https://github.com/fcitx/fcitx5-chinese-addons)／[libime](https://github.com/fcitx/libime) | 拼音调用链中的音节邻键映射、解码路径的纠错标记，以及纠错与正常选词衔接的方式 |
| [CJIME](https://github.com/onlyjco/CJIME) | `RimeDictionary.patch` 对原始、模糊与纠错读音的区分、原始路径保护、键盘邻键几何及有界搜索 |
| [CyIME](https://github.com/Cyletix/CyIME) | 初版纠错参考：全拼纠错的产品思路；主线 `TypoCorrection.kt` 用于直接输入路径的非中文纠正，中文解码对照采用 CJIME 补丁 |
| [清简 / qingjian](https://github.com/qingjian-team/qingjian) | 联合比较中文解码分数与键盘编辑代价、合法拼音判断及原始路径处理          |
| [LatinIME](https://github.com/LineageOS/android_packages_inputmethods_LatinIME) | 区分建议展示与自动接受；英文阈值不直接用于中文 |
| [Ifboard](https://github.com/Wlaina/Ifboard) | 第二版纠错参考：`TypoCorrector.kt` 文件头描述的触点二维概率、词频先验和按键偏移自适应；本项目只参考算法思路，现有采集没有触点样本，未移植代码、词典或个人触点学习 |

第三版纠错参考四篇公开论文：Chen & Lee, ACL 2000, *A New Statistical Approach To Chinese Pinyin Input*（[P00-1031](https://aclanthology.org/P00-1031/)）；Jia & Zhao, ACL 2014, *A Joint Graph Model for Pinyin-to-Chinese Conversion with Typo Correction*（[P14-1142](https://aclanthology.org/P14-1142/)）；Sivek & Riley, MobileHCI 2022, *Spatial Model Personalization in Gboard*（[研究页面](https://research.google/pubs/spatial-model-personalization-in-gboard/)）；Zhang et al., EMNLP 2024 Industry, *Neural Search Space in Gboard Decoder*（[2024.emnlp-industry.93](https://aclanthology.org/2024.emnlp-industry.93/)）。

另参考 [CHIME（IJCAI 2011）](https://www.ijcai.org/Abstract/11/424)、[KNPTC](https://arxiv.org/abs/1805.00741)的键盘噪声、拼音切分与中文联合解码研究，未移植其模型或数据。新增 Kotlin、Python、宿主 C++ 工具和测试沿用 LGPL-2.1-or-later；Android 纠错脚本 `lince_correction_score.lua` 为 GPL-3.0-only。

Android 前端及其修改沿用 [LGPL-2.1-or-later](../LICENSE)。Android 侧主要修改包括独立应用身份与图标、固定猞猁资源生成和事务安装、方案范围、原生设置与交互调整，以及用户统计的按需读取。具体变更以源码、历史和生成清单为准。猞猁方案主体及其对雾凇的修改为 GPL-3.0-only；第三方词表、脚本、原生库、素材各自保留条款，根 LICENSE 不替代它们的许可，也不单独决定组合 APK 的分发条件。

## 声明放置

“关于 → 开源软件许可 → 项目与资源声明”提供离线声明和链接。下表 APK 路径均相对 `assets/`；运行依赖另列作者、来源、SPDX 标识、许可正文及 JAR／AAR 原始 LICENSE／NOTICE。

| 范围 | 来源、许可与完整声明 | APK 内位置 |
| --- | --- | --- |
| Android 前端 | [根 LICENSE](../LICENSE)，LGPL-2.1-or-later；源码版权头保留 Fcitx5 Android／中州鹅／其他贡献者 | `bundled/project-licenses/LICENSE`，本说明在同目录 |
| 猞猁方案、词库、Lua、OpenCC 映射 | [资源 Credits](../rime/rime-lince/others/docs/Credits.md)、[英语主词库说明](../rime/rime-lince/others/docs/English-Dictionary.md)、[GPLv3](../rime/rime-lince/LICENSE)、[补充条款正文](../rime/rime-lince/others/docs/licenses)；作者包括 LIPiston、Dvel 及其上游贡献者 | `bundled/rime-lince/licenses/`，清单为 `bundled/rime-lince/manifest.json` |
| 拼音搭配纠错搜索表 | 由[生成器](../tools/lince/correction_prior.py)从基础词典的拼音与词频派生，沿用 GPL-3.0-only 及可识别第三方条款；来源、派生说明和基础词库的历史来源缺口在资源 Credits 保留 | `bundled/rime-lince/data/lince-correction-prior.bin`；来源及摘要在资源清单，声明在同包 `licenses/Credits.md` |
| 离线联想统计库 | Tatoeba 贡献者（CC BY 2.0 France）、LufsX 及贡献者和猞猁原创兜底（GPL-3.0-only）；[固定来源与修改清单](../rime/android/prediction/manifest.json) | `bundled/rime-lince/licenses/prediction/`，含逐句署名、来源、词对及原始声明；运行数据在资源清单内 |
| Qwen 长句模型（按需下载） | LufsX 及其贡献者，[固定来源与许可范围](notices/long-sentence-model/NOTICE.md)；仓库声明 GPLv3，教师与语料保留各自条款 | `bundled/project-licenses/long-sentence-model/`，模型二进制不随 APK 打包 |
| 本地神经重排模型（可选，不随包） | 由 [tools/scored-lm/build_model.py](../tools/scored-lm/build_model.py) 从冻结 INT8 ONNX 图生成，见 [lince-ime-models v2.2.0](https://github.com/LIPiston/lince-ime-models/releases/tag/v2.2.0)（`u1-lm.bin` SHA-256 `4ca5ee2d8e2b9c6e5f09e3dce394b7dc05561edfa588a515795c557df6c71b9d`）；许可以该发布为准 | 仅用户放入应用私有 `files/scored-lm/u1-lm.bin`；不进入 APK 资源或发行附件 |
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
| OkHttp 内 Public Suffix List | [原始 NOTICE、MPL-2.0 与已匹配的源形式／转换证据](notices/okhttp/NOTICE.md)；独立于 OkHttp 的 Apache-2.0 代码许可 | `bundled/maven-licenses/com/squareup/okhttp3/okhttp/4.12.0/`、`bundled/spdx-licenses/MPL-2.0.txt` |
| 设置配色生成 | Google Material Color Utilities，[固定来源、参数](tools/settings-ui-palettes/README.md)及 [Apache-2.0 正文](../tools/settings-ui-palettes/LICENSE-Material-Color-Utilities.txt)；普通构建不运行生成器 | `bundled/project-licenses/LICENSE-Material-Color-Utilities.txt` |
| 应用与工具栏图标 | Gemini 应用图、Material 图形；中／英切换使用 Fcitx5 Android 继承的 Material 地球图标（Apache-2.0）。[图标来源](branding/NOTICE.md)；不套用历史图标的 CC0 声明 | 图标资源及 `bundled/project-licenses/branding-NOTICE.md` |
| 本次修改对应源码 | [交付状态、获取与核对说明](notices/SOURCE_DELIVERY.md)；公开仓库为 [LIPiston/rime-lince-android](https://github.com/LIPiston/rime-lince-android) | `bundled/project-licenses/SOURCE_DELIVERY.md`；关于页“Android 修改源码” |

声明生成器只调整项目文档链接，第三方许可正文逐字节保留。`link-manifest.json` 记录生成摘要与链接映射；仅存在于源码包的文件用 `lince-source` 标明路径。声明保留在宿主资产中，不安装到用户 Rime 目录。

资源范围与基线序号以[资源策略](../rime/bundle-policy.json)为准，实际提交及派生序号记录在 `resource-selection.json` 与包内清单，流程见[发行说明](RELEASING.zh-CN.md)。英语主词库采用 SCOWL；APK 和配套 Android 源码归档排除搜狗热词 `cn_dicts/hotwords.dict.yaml`，归档 `omittedFiles` 记录省略项。生成副本保留 Wiki 词库的来源、用途、修改说明及页面链接示例；具体许可边界见下文。

## 原生组件

当前 SDK 为 [LIPiston/librime 的 android-sdk-20270102-1](https://github.com/LIPiston/librime/releases/tag/android-sdk-20270102-1)，源码提交 `a8159a3abe5242fa28daaf99a108322b5c2f966e`，基于上游 librime 1.19.2 `4e056fe1ee3bf55b92c53835f661919c499e98c2`，继承 [SandyYuR/librime](https://github.com/SandyYuR/librime) 的 Android 适配。本表记录锁定 SDK 的组件许可种类；实际版权人、双重许可选项和免责声明以随 SDK 提供的完整文本为准。[显示元数据](../app/licenses/libraries)不替代源码清单，SDK 升级时须同时核对。

| 组件 | 许可 | SDK 声明位置（相对 `native/rime-sdk/licenses/`） |
| --- | --- | --- |
| [librime](https://github.com/rime/librime)／[当前 Android SDK](https://github.com/LIPiston/librime)／[原 Android 适配](https://github.com/SandyYuR/librime) | BSD-3-Clause | `librime-LICENSE` |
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

## 资源许可与来源

方案和中文主词库从 [rime-ice](https://github.com/iDvel/rime-ice#license) 继承，保留 GPL-3.0-only、作者和修改记录。现有 `base`／`ext` 及 CPD 补充继续使用。独立数据、脚本及其改编遵循下列条款；项目总许可不替代第三方条件。

| 内容 | 许可与来源 | 处理与披露 |
| --- | --- | --- |
| Unihan／Emoji | Unicode License V3 | 保留 Unicode 声明 |
| pinyin-data、THUOCL、Shewer Lu | MIT；完整作者及来源见[资源 Credits](../rime/rime-lince/others/docs/Credits.md) | 保留版权与许可 |
| 腾讯词向量 | CC BY 3.0 | 保留来源及修改说明 |
| 简化字八股文、以词定字、数字金额大写 | LGPLv3 | 保留原作者及许可 |
| CPD | CC BY-SA 4.0 | 保留作者、转换及去重说明 |
| SCOWL 英语主词库 | SCOWL／ESDB 原始宽松条款；[生成参数与完整声明](../rime/rime-lince/others/docs/English-Dictionary.md) | 固定 size 35 美式词表；未拼回 Google/Norvig 或旧 rime-melt 主词库，不简写为 MIT |
| 8105 字表 | [维基词典拼音索引](https://zh.wiktionary.org/w/index.php?title=Appendix:汉语拼音索引/通用规范汉字表&oldid=9937956)，CC BY-SA 4.0 | 署名维基词典贡献者、Dvel 及后续维护者，保留[贡献历史](https://zh.wiktionary.org/w/index.php?title=Appendix:汉语拼音索引/通用规范汉字表&action=history)、读音及权重修改说明。修订 9937956 是本次访问版本，非已恢复的原始提取版本 |
| 北语字频 | [北京语言大学 25 亿字语料字频表](https://faculty.blcu.edu.cn/xinghb/zh_CN/article/167473/content/1437.htm) | 页面注明“仅供研究者进行汉字及相关研究之用”。保留现有字频；未找到单独授权与早期转换记录，不将其写成 CC／GPL。统计事实与受保护汇编的边界尚未确认，参见[著作权法第三、十五条](https://scjgj.cq.gov.cn/zt_225/cjscjz/zcfg/flv/202308/t20230822_12263666.html) |
| `base` 合并词源 | 华宇野风、THUOCL、[indiejoseph gist](https://gist.github.com/indiejoseph/eae09c673460aa0b56db)、腾讯词向量等 | 保留上游来源；gist 取用修订、底层出版材料和逐词合并对应尚未完全恢复 |
| 萌娘名称词库 | 萌娘百科及贡献者、outloudvi/mw2fcitx；[CC BY-NC-SA 4.0 及署名要求](https://zh.moegirl.org.cn/萌娘百科:著作权信息) | 非商业自用和免费分享；仅整理标题、模板链接名称及补充名称，未收录正文或图片。生成代码的 MIT 不覆盖数据 |
| Minecraft 名称词库 | 中文 Minecraft Wiki 贡献者、oldherl、LIPiston；[上游数据声明](https://github.com/LIPiston/fcitx5-pinyin-minecraft/blob/375718a24abbec971bf936e8fd10817cee4c95d6/README.md)，CC BY-NC-SA 3.0 | 非商业自用和免费分享；仅整理页面标题。保留[附加条款](https://meta.weirdgloop.org/w/Licensing?oldid=1299)及无 Mojang／微软从属关系说明；工具 Unlicense 不覆盖数据 |
| 香港天文台农历 | 香港特别行政区政府／香港天文台，[非商业使用条件](https://www.hko.gov.hk/tc/appweb/applink.htm) | [完整公告、条件和指定免责](../rime/rime-lince/others/docs/licenses/HKO-Data.txt)原样随包，Credits 记录数据修正。非商业用途已审查；商业用途须另审 |

萌娘声明要求提供原页面完整 URL；Minecraft 附加条款允许页面链接、等效署名的稳定副本或作者名单。按维护者决定，两份名称词库采用整体署名、许可、修改说明和代表页面链接（[稗田阿求](https://zh.moegirl.org.cn/稗田阿求)、[钻石](https://zh.minecraft.wiki/w/钻石)），注释源见 [Android 覆盖](../rime/android/notices)。未保存逐词页面映射，示例不代表全量对应；上游有简繁转换、名称清理和补充。本次只补注释，不改词条、注音、权重或顺序。

当前[资源策略](../rime/bundle-policy.json)将萌娘、Minecraft 和天文台记为 `reviewed`，并记录上述用途和边界。这是维护者选定的分发处理方式，不是逐项署名的法律保证。北语字频及历史来源缺口如实披露，不据此直接认定禁止发行，也不推定已有授权。

## 联想试验库

联想数据来自 Tatoeba 中文快照（2026-12-19）、LufsX/rime 固定提交 `01f2125a13f0d8feb22c2582d2e2582c133ba320` 的手工接续子集，以及猞猁原创通用兜底。Tatoeba 按 CC BY 2.0 France 保留作者、句子链接和修改说明，完整逐句署名在 `attribution.tsv.bz2`；LufsX 子集及通用兜底按 GPL-3.0-only 保留来源与完整正文。统计规范化、分词与裁剪的细节见 [Tatoeba 声明](../rime/android/prediction/Tatoeba-NOTICE.txt)、[LufsX 声明](../rime/android/prediction/LufsX-rime-NOTICE.txt)及[构建入口](native/README.md#离线联想资源)。数据许可分别适用，不以工具代码许可替代。APK 与对应源码归档包含这些材料；未纳入私人输入，质量仍处于试验阶段。

联想运行源码、构建与评测工具由本 Android 仓库维护；迁移前来源摘要、目标路径和保留范围见[迁移说明](../rime/android/prediction/Android-MIGRATION.md)。以词定字继续由 Rime 方案资源维护；Android 生成副本单独注入联想所需的提交通知，不改变以词定字行为。

## 英语方案与 Lua

- **Easy English 骨架**：BlindingDark/rime-easy-en 可见历史始于 2019-05-17，最初提交已有 [LGPLv3](https://github.com/BlindingDark/rime-easy-en/blob/bc695f079f6e891ca49e6250cd7d71dbd961b9c1/LICENSE)；同日[首版方案](https://github.com/BlindingDark/rime-easy-en/blob/2eb2ef44e529bd811327c39fcb25765308bb0bd8/easy_en.schema.yaml)署名 Patrick，[README](https://github.com/BlindingDark/rime-easy-en/blob/54a4a07289412efc54134092c0d945f895a71ed3/README.md)感谢 Patricivs。保留 Patrick、BlindingDark、tumuyan、雾凇和猞猁署名。未找到更早个人仓库；此依据不自动覆盖其他分支新增内容或旧英语词库。
- **后续方案**：[oh-my-rime 固定副本](https://github.com/Mintimate/oh-my-rime/blob/d5ebeef134b4fb7307e2b50837ef26995e9a5125/melt_eng.schema.yaml)的根许可为 GPLv3；[rime-melt README](https://github.com/tumuyan/rime-melt/blob/17fb3fa5e99a79daf8756b6daf78b65ecd1f3708/README.md)仅将明确由 tumuyan 制作的文件列为 Apache-2.0，不能将整份方案统称 Apache。
- **长词过滤原作**：tumuyan 于 [2021-07-11](https://github.com/tumuyan/rime-melt/commit/8cfa2eb0bd768d5d1dd65646be7b3a78b0b3d5f0)引入 `long_word_filter`，[同期 README](https://github.com/tumuyan/rime-melt/blob/8cfa2eb0bd768d5d1dd65646be7b3a78b0b3d5f0/README.md)提供 Apache-2.0 依据；雾凇于 [2023-05-05](https://github.com/iDvel/rime-ice/commit/a34c46ad34673d535dc1df4ef208ad4c7e3baf80)拆分。原作保留 Apache-2.0 及署名，后续修改保留各自许可和记录。

以上补充固定资源 Credits 的早期查询结论；相关 [LGPLv3](../rime/rime-lince/others/docs/licenses/LGPL-3.0.txt)、[GPLv3](../rime/rime-lince/LICENSE) 和 [Apache-2.0](../rime/rime-lince/others/docs/licenses/Apache-2.0.txt) 正文随包提供。

## 字体、图形与发行交付

应用图标由维护者使用 Gemini 生成；[Google 条款及 Android 适配](branding/NOTICE.md)单独记录。中／英切换使用 Fcitx5 Android 继承的 Material 地球图标（Apache-2.0），详见同页。

界面使用系统字体。

维护者决定继续准备非商业发行。每次发行须配对实际签名 APK、Android 与固定子模块源码、SDK 原生源码／补丁和构建输入、适用的 LGPL 替换或重链接材料，以及 PSL 的 MPL 源形式；交付状态见[源码说明](notices/SOURCE_DELIVERY.md)，检查入口见[发行规则](RULES.zh-CN.md#许可签名与发行)。资源审计已通过；正式签名、计划发行 ABI 及设备验收按实际包记录，不以 ARM64 Debug 结果代替。

如有来源、署名或授权异议，请通过[项目 Issue](https://github.com/LIPiston/rime-lince-android/issues)联系维护者；核实后删除或调整。
