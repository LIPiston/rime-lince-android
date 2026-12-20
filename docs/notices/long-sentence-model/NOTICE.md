# Qwen 长句模型声明

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [致谢与许可](../../CREDITS.zh-CN.md) · [许可审计](../../LICENSE_AUDIT.zh-CN.md)

## 模型来源与校验

猞猁拼音 Android 提供 **LufsX 及其贡献者制作的 Qwen 蒸馏版**离线搭配模型下载入口。它是供 librime-octagram 使用的 `.gram` 文件，不是在线聊天服务，也不包含 Qwen 教师模型权重。模型不随 APK 或应用资源包分发；用户主动下载到当前 Rime 工作目录，再为所选方案启用。

| 项目 | 固定值 |
| --- | --- |
| 文件 | `qwen-zh-hans.gram` |
| 大小 | 21,443,628 字节（20.45 MiB） |
| 作者／发布者 | LufsX 及其贡献者 |
| 上游提交 | [`01f2125a13f0d8feb22c2582d2e2582c133ba320`](https://github.com/LufsX/rime/tree/01f2125a13f0d8feb22c2582d2e2582c133ba320) |
| 固定下载 | [原始模型](https://raw.githubusercontent.com/LufsX/rime/01f2125a13f0d8feb22c2582d2e2582c133ba320/qwen-zh-hans.gram) |
| SHA-256 | `a8f3b5ca80dd1754b103bb760b24472a022bf45bc6d2f5f3f9bd60c1726ab173` |

应用在下载时核验大小和 SHA-256，启用前重新核验实际文件。本次已从固定地址取得文件，并核对字节数和摘要。模型保持原样；Android 侧只按固定 rime-lince helper 的推荐值生成方案补丁，保留独立的智能纠错设置。下载不会删除已有其他模型；切换前保存的参数用于关闭时恢复。

源站 `raw.githubusercontent.com` 或用户选择的 `gh-proxy.org` 镜像可看到下载请求；输入内容不会发送给下载服务，模型运行不依赖网络。

## 许可、来源材料及其范围

固定提交的[上游根 LICENSE](https://github.com/LufsX/rime/blob/01f2125a13f0d8feb22c2582d2e2582c133ba320/LICENSE)为 **GNU General Public License 第 3 版**；未见单独的 `.gram` 模型许可声明。应用按发布仓库的声明记录许可依据，并随包逐字节附带该全文：[离线原文](LICENSE)。许可证 SHA-256：

```text
3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986
```

这是 LufsX/rime 的仓库声明，不是 Qwen 官方对该 `.gram` 的独立授权，也不为教师权重和训练语料重新授予许可。构建及输入来源见固定版本的[gram 工具说明](https://github.com/LufsX/rime/blob/01f2125a13f0d8feb22c2582d2e2582c133ba320/tools/gram/README.md)、[蒸馏说明](https://github.com/LufsX/rime/blob/01f2125a13f0d8feb22c2582d2e2582c133ba320/tools/docs/gram-distillation.md)及[外部资源账本](https://github.com/LufsX/rime/blob/01f2125a13f0d8feb22c2582d2e2582c133ba320/tools/docs/assets-and-resources.md)。

按上述说明，开放搭配来自 Qwen3.5-35B-A3B-Base 的 PMI 蒸馏，Qwen3.8-27B 与 Qwen4-35B-A3B 用于闭集复核；另结合多来源语料的词边界统计、频率标定与审计。公开列出的数据集包括 `silver/lccc`、CLUE TNEWS／AFQMC、`Tongjilibo/THUCNews`、`liwu/MNBVC` 的知乎及 IT／AI 博客与北大树洞分片、`dirtycomputer/weibo_senti_100k`、ChnSentiCorp、`dirtycomputer/douban_movie_review`、`FreedomIntelligence/Huatuo26M-Lite` 和 `qhchina/100_top_chinese_novels`。具体取材与处理范围以上游固定说明为准。

教师模型、数据集及其中的网站或文学作品保留各自权利和使用条件。公开说明尚未给出全部教师权重的快照与许可清单、各语料的冻结摘要及逐项再分发条件；部分概率与语料缓存未随仓库提供。因此不宣称本项目已独立重建模型，也不承诺全部底层输入可商用或再分发。Android 应用不下载教师权重、原始语料、上游词库、`predict.db`、`sentence_rank.bin` 或其 Lua 重排器。

再分发时须保留作者与贡献者、固定来源、版权和许可声明、免责声明，并履行适用的对应源码、安装信息及其他义务；仅提供模型文件或构建仓库链接不当然满足全部要求。模型不保证准确率、适销性或特定用途适用性；完整免责声明和权利义务以原始许可证为准。

本说明参考固定资源版本中的[模型 NOTICE](https://github.com/LIPiston/rime-lince/blob/45d50affa4f3f00f516ea7f39e6bafd9e1a7513a/others/docs/licenses/Language-Models-NOTICE.md)。上游评估的样本和平台范围见[评估记录](https://github.com/LIPiston/rime-lince/blob/45d50affa4f3f00f516ea7f39e6bafd9e1a7513a/others/docs/Language-Models-Evaluation.md)，不作为 Android 真机效果或性能保证。
