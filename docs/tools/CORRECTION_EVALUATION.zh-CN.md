# 整段拼音纠错评测

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [实现契约](../native/README.md#输入纠错)

本工具调用生产 Kotlin 搜索、宿主 librime 公开 API 及 Python 排序镜像，对照候选位置、数量与探测顺序。工具本身不接入应用。现有 Python 排序镜像仍复现 `538b1ad2` 的固定位置规则，不能验证后续候选竞争；竞争的索引、选词和模型回归直接执行生产 native 与 Android 测试。当前实现保留首条键盘路径，再用基础词典先验排序其余路径；候选使用样本的只读离线诊断与当前生产竞争宿主重放见[下文入口](#候选使用样本离线诊断与宿主重放)，它们同样不改变产品行为，不能替代设备验收。

## 数据与验收口径

语料为项目原创人工短语与确定性的邻键替换、重复、漏键、颠倒，不含用户输入记录。正常句有人工中文目标；短音节、缩写、歧义及未完成输入作为保护集，不猜测用户意图。

| 文件 | 用途 |
| --- | --- |
| [corpus.json](../../tools/correction-eval/corpus.json) | 首轮 292 条开发／验证与既有回归材料 |
| [heldout-v2.json](../../tools/correction-eval/heldout-v2.json) | 第二轮 144 条搜索／模型对照材料 |
| [heldout-v3.json](../../tools/correction-eval/heldout-v3.json) | 第三轮 232 条初版先验材料，Android 回归后不再代表当前质量 |
| [heldout-v4.json](../../tools/correction-eval/heldout-v4.json) | 修复后 232 条独立验收材料：40 正常句、160 错例、32 保护输入；100 错例在长度限制内、60 条超长 |
| [heldout-v5.json](../../tools/correction-eval/heldout-v5.json) | 第五轮 653 条独立语料（dev 280 / validation 373），含正常句、罕见专名／人名、前缀截短与保护输入；与 v1–v4 零交集 |
| [short-collision-dev.json](../../tools/correction-eval/short-collision-dev.json) | 29 条短词与简拼碰撞诊断语料（15 目标纠错、8 高频正常词、6 保护输入）；与 v5 零交集 |
| [heldout-v6.json](../../tools/correction-eval/heldout-v6.json) | 第六轮 556 条独立盲测语料（含日常长句、短词、专名、前缀截短与保护输入）；与 v1–v5 及短词碰撞集零交集 |
| [heldout-v7.json](../../tools/correction-eval/heldout-v7.json) | 第七轮 476 条独立语料：30 条日常句、16 条短词、12 条专名、10 条前缀截短、24 条保护输入（短音节／缩写／歧义／未完成／英文各 6／6／4／4／4）；沿用五类确定性错例并新增 h→f、l→n、n→l 确定性混淆行各 15／50／29 条；与 v1–v6 及短词碰撞集零交集 |

上述数据现均已曝光，只用于后续开发／回归。新算法验收须另建与旧短语及原始拼写隔离的语料，在解码前冻结实现、参数、输入摘要与门槛；不能看到验证结果后再调参或降低门槛。

报告分别统计文字 top-1／top-3／top-8、正常首选变化、正常人工目标首选命中，并单列长度边界与错误类型。文字命中不能证明完整覆盖或上屏正确。模型开／关分别验收，不能合并净增益抵消正常输入误改。

当前先验实验的冻结门槛是：两种模型各自在长度限制内至少增加 8 个前三命中，首选／前八不降，正常／保护首选零新增变化。`ranking_gate` 只描述合成集排序门槛，不代替 Android 选词与设备验证。

## 准备环境和隔离输入

以下为复现入口，本次文档整理未执行这些测试。命令从仓库根运行，需要 Python 3.10+／PyYAML、Java 17、兼容的 Kotlin 编译器、C++17、匹配的宿主 librime 开发文件及 Lua／octagram 插件、OpenCC 数据。用户态工具链可通过 `PATH`、`JAVA_HOME`、`LD_LIBRARY_PATH` 和实际 `-I`／`-L` 提供。

按[构建说明](../native/README.md)初始化固定子模块后，在新的输出目录生成资源并编译当前探针：

```sh
python3 tools/lince/bundle.py generate --output build/correction-eval/bundle
python3 tools/lince/bundle.py audit build/correction-eval/bundle
kotlinc app/src/main/java/org/fcitx/fcitx5/android/core/PinyinCorrection.kt \
  app/src/main/java/org/fcitx/fcitx5/android/core/PinyinCorrectionPrior.kt \
  tools/correction-eval/Variants.kt -jvm-target 17 -include-runtime \
  -d build/correction-eval/variants.jar
g++ -std=c++17 -Wall -Wextra -Werror tools/correction-eval/probe.cpp \
  -lrime -ldl -o build/correction-eval/probe
```

设置实际数据路径；下面以系统安装位置为例，为模型两种状态分别创建一次性 profile：

```sh
export CORRECTION_OPENCC_DIR=/usr/share/opencc
export CORRECTION_PLUGIN_DIR=/usr/lib/x86_64-linux-gnu/rime-plugins
python3 tools/correction-eval/prepare_profile.py \
  --bundle build/correction-eval/bundle --prelude native/rime-prelude \
  --opencc "$CORRECTION_OPENCC_DIR" --output build/correction-eval/off
python3 tools/correction-eval/prepare_profile.py \
  --bundle build/correction-eval/bundle --prelude native/rime-prelude \
  --opencc "$CORRECTION_OPENCC_DIR" --output build/correction-eval/on \
  --model /实际路径/qwen-zh-hans.gram
```

[准备器](../../tools/correction-eval/prepare_profile.py)拒绝已存在的目录，只修改实验副本：关闭宿主缺少的 predictor 补丁，只选 `lince`，记录输入及覆盖摘要。探针拒绝无专用标记的 profile，启用私密／禁止学习选项，不选词或提交；部署仍可能创建文件及空数据库。不能指向个人目录，也不能并发使用同一个 profile。

模型按[固定声明](../notices/long-sentence-model/NOTICE.md)核验大小和 SHA-256；参数从生产配置读取。捕获时还必须核对部署后的全部参数及进程实际 `.gram` 映射；无模型要求没有模型语言或映射。中文断言通过不能代替加载证据。

## 冻结、采集与分析

[round3.py](../../tools/correction-eval/round3.py) 强制基线与先验生成完全相同的拼写集合和最终编辑代价，只允许改变顺序。同一个 `variants.jar` 不传先验时就是原顺序。当前探针协议以 `32\t拼写` 查询原始菜单、`4\t拼写` 查询纠错路径，必须使用当前源码编译，不能复用旧协议二进制。

`develop` 需要此前模型开／关的四份开发捕获；旧捕获可按下节工具入口重建。下面文件名分别指第二轮开发和当时验证的捕获，二者此时都仅用于开发：

```sh
python3 tools/correction-eval/round3.py develop \
  --baseline build/correction-eval/variants.jar \
  --variants build/correction-eval/variants.jar \
  --prior build/correction-eval/bundle/data/lince-correction-prior.bin \
  --corpus tools/correction-eval/heldout-v4.json \
  --output build/correction-eval/development.json \
  build/correction-eval/round2/dev-off.json build/correction-eval/round2/dev-on.json \
  build/correction-eval/round2/validation-off.json build/correction-eval/round2/validation-on.json
```

历史复现显式指定 v4；工具默认仍是 v3。开展新实验时，须在冻结和采集命令中同时换成新的独立语料。然后按同一冻结文件串行采集两种模型：

```sh
for CORRECTION_MODE in off on; do
  python3 tools/correction-eval/round3.py capture \
    --baseline build/correction-eval/variants.jar \
    --variants build/correction-eval/variants.jar \
    --prior build/correction-eval/bundle/data/lince-correction-prior.bin \
    --corpus tools/correction-eval/heldout-v4.json \
    --probe build/correction-eval/probe --plugins "$CORRECTION_PLUGIN_DIR" \
    --shared "build/correction-eval/$CORRECTION_MODE/shared" \
    --user "build/correction-eval/$CORRECTION_MODE/user" \
    --frozen build/correction-eval/development.json \
    --output "build/correction-eval/validation-$CORRECTION_MODE.json"
done
python3 tools/correction-eval/round3.py analyze \
  build/correction-eval/validation-off.json build/correction-eval/validation-on.json \
  --frozen build/correction-eval/development.json \
  --output build/correction-eval/validation.json
```

反向复测在 `capture` 增加 `--reverse` 并使用新输出名，仍读同一冻结文件。完整探测在 `analyze` 增加 `--budget-ms 1000000000`，仅用于分析捕获，不修改产品预算。捕获与报告拒绝覆盖已有文件；模型两种状态不得并行争用 CPU。源码、JAR、先验、语料、模型、profile 与二进制摘要连同 stderr 一起保留，采集中途改工具所得结果不能作为最终证据。

## 候选使用样本离线诊断与宿主重放

本节入口读取开发者页面“帮帮猞猁”导出的 v2／v3 JSON；不修改个人导出。v3 新增第一页纠错候选的零基显示位置，旧 v2 记录保持未知。私有导出及逐例派生结果只放在本机被忽略的 `build/` 或 `docs/testing/`，不得写入跟踪源码、测试夹具、文档或任务邮件。

| 入口 | 职责 |
| --- | --- |
| [usage_report.py](../../tools/correction-eval/usage_report.py) | 只读校验与分层摘要；默认只输出聚合统计，不加 `--details` 不输出任何样本文字 |
| [usage_replay.py](../../tools/correction-eval/usage_replay.py) | 用当前生产 Kotlin 搜索和当前 `Engine` 竞争重放对照导出样本；默认只输出聚合结果 |
| [engine_replay.cpp](../../tools/correction-eval/engine_replay.cpp) | 宿主 C++ 重放入口，协议固定为 `PROTOCOL\tengine-replay-v2`；候选正文与注释使用 UTF-8 十六进制字段 |

`usage_report.py` 按 [CorrectionUsageStore.kt](../../app/src/main/java/org/fcitx/fcitx5/android/data/usage/CorrectionUsageStore.kt) 的现行语义校验导出格式、字段类型／枚举、派生字段（`correctionOutcome`、`chosenScript`、`exactRawMatch`）、去重键和头部计数，再按结果、长度、拼音切分语法、所选文字脚本、纠正拼写与原始拼写关系、候选位置、第一页纠错位置和纠错拼写删尾等维度输出加权聚合。v2 行的第一页位置记为未知，不根据现有候选序号倒推。`--details [N]` 显式开启本地逐例输出（`N=0` 或缺省为全部，`N>0` 为按 `count` 最高的 `N` 行）；`--raw SPELLING` 只筛本地排查，可重复。输入文件只读，默认输出不包含任何原拼音或候选文字。

口径必须与导出实现一致：`correctionOffered` 只表示竞争后的菜单中存在任意纠错词，不等于进入首屏；`topCorrection*` 是 `corrections_.front()` 的最高分纠错，不保证可见位置；`accepted_correction` 中包含所选文字与原生首选相同的同文提升；`pinyinSyntax` 只是全拼音节表可切分性，不是用户意图。选择记录也不能证明“同音选字、拼写修正、合理原码或未知意图”中的真实分类。

`engine_replay.cpp` 从当前 `engine.cpp`、`engine-correction.cpp`、`engine-stroke.cpp`、`stroke-filter.cpp` 编译，读取 `<raw>` 后跟 `<variant>\t<cost>`、`END` 的输入块，输出 `ORIG`、`MENU`、`USAGE0`、`ENTERUSE`、`USAGE`、`STATE` 和动作耗时。编译和驱动示例（宿主工具链；结果不是 Android 验收）：

```sh
./gradlew prepareRimeSdk
kotlinc app/src/main/java/org/fcitx/fcitx5/android/core/PinyinCorrection.kt \
  app/src/main/java/org/fcitx/fcitx5/android/core/PinyinCorrectionPrior.kt \
  tools/correction-eval/Variants.kt -jvm-target 17 -include-runtime \
  -d build/correction-eval/variants.jar
g++ -std=c++17 -O2 -Wall -Wextra -Werror \
  -Inative/rime-sdk/librime/arm64-v8a/include -Idirect-rime/src/main/cpp \
  tools/correction-eval/engine_replay.cpp \
  direct-rime/src/main/cpp/engine.cpp direct-rime/src/main/cpp/engine-correction.cpp \
  direct-rime/src/main/cpp/engine-stroke.cpp direct-rime/src/main/cpp/stroke-filter.cpp \
  -lrime -ldl -o build/correction-eval/engine_replay
```

宿主 `librime` 和头文件版本必须与本次证据记录一致；宿主环境与 Android 锁定 SDK 不同。`engine_replay.cpp` 只接受带 `lince-correction-eval-disposable` 标记的一次性 profile（由上文 `prepare_profile.py` 生成）；驱动运行前再次校验标记和输出路径。模型由 librime 在首个会话／动作时按需映射，因此 `MODEL_MAP` 在首个会话后、`PROTOCOL\tengine-replay-v2` 之前输出，只报告 `loaded`／`none`，不输出文件路径；驱动不根据 profile 标记假定模型已加载。

```sh
python3 tools/correction-eval/usage_report.py /本地/导出.json
python3 tools/correction-eval/usage_report.py /本地/导出.json --details 25
python3 tools/correction-eval/usage_report.py /本地/导出.json --details 0 --raw <spelling>
python3 tools/correction-eval/usage_replay.py --source /本地/导出.json \
  --variants build/correction-eval/variants.jar \
  --prior build/correction-eval/bundle/data/lince-correction-prior.bin \
  --replay build/correction-eval/engine_replay \
  --plugins "$CORRECTION_PLUGIN_DIR" \
  --profile-off build/correction-eval/off --profile-on build/correction-eval/on \
  --output build/correction-eval/replay-report.json
```

在同一轮里对比前缀截短型纠错的几档离线降权，可重复指定 `--prefix-penalty-cost`：

```sh
python3 tools/correction-eval/usage_replay.py --source /本地/导出.json \
  --variants build/correction-eval/variants.jar \
  --prior build/correction-eval/bundle/data/lince-correction-prior.bin \
  --replay build/correction-eval/engine_replay --plugins "$CORRECTION_PLUGIN_DIR" \
  --profile-off build/correction-eval/off \
  --prefix-penalty-cost 0.25 --prefix-penalty-cost 0.5 --prefix-penalty-cost 1.0
```

该参数只给 `raw` 的严格前缀拼写增加编辑代价，复用同一 Kotlin 变体集合和 native 竞争评分；成本每增加 0.25，native 分数相应减少 1.5。报告按第一页可见数量比较纠错候选位置，并单列已接受前缀纠错从首屏退出的样本。它是离线压力测试，不能把“选择了某纠错”直接解释为用户本意，也不自动改生产参数。

`usage_replay.py` 先校验导出与一次性 profile，再调用当前生产 Kotlin `VariantsKt` 和重放二进制。协议解析拒绝缺少／错误的 `engine-replay-v2` 标记、标记前的数据、无效十六进制／UTF-8、`ERR` 行、结构不完整的块或未知标签，防止旧固定位置工具冒充当前竞争；任意候选文字与注释经 UTF-8 十六进制编码，因此换行、制表符和空字段不会改变行协议。驱动对 `--output` 只允许被忽略的 `build/` 或 `docs/testing/` 下新文件，拒绝覆盖已有输出。默认聚合输出不包含逐例字段；`--output` 仅在同时传入 `--details` 时写入逐例记录，否则只写聚合 JSON。对齐摘要对照导出中的 `correctionOffered`、`topCorrection*`、`originalTopText`、首个纠错词在宿主菜单及第一页中的位置、所选词在原／纠错槽的可用性及候选绝对序号，并单列 `action(19)` 耗时（含 24ms 软预算，不等于端到端时延）。

测试入口：

```sh
python3 -m unittest discover -s tools/correction-eval -p 'test_usage_*.py' -v
```

[test_usage_report.py](../../tools/correction-eval/test_usage_report.py) 与 [test_usage_replay.py](../../tools/correction-eval/test_usage_replay.py) 全部使用合成夹具，覆盖 v2／v3 格式与迁移语义、字段契约、加权分层、默认不泄露逐例、协议中的 Unicode／换行／制表符、一次性 profile 标记、输出路径限制和降权影响汇总。宿主重放受软件 24ms 预算、CPU 负载、profile 缓存／用户库状态、Rime 版本和模型加载影响，同一导出重复运行也可能有少量行不同；只能作为诊断证据，不构成真实用户准确率、统计显著性、设备触摸或功耗验收。现有样本不含实际触点位置，无法据此校准 Ifboard 文件头描述的二维触点概率或个人偏移模型。

## 其他工具入口

| 工具 | 职责 |
| --- | --- |
| [evaluate.py](../../tools/correction-eval/evaluate.py) | 首轮位置、数量、分数窗口实验；策略数组为 `[编辑系数, 窗口, 纠错上限, 探测上限, 首位最小Δ, 最小G, 最大编辑代价, 第二位最小Δ]`；生产基线 `[6,3,3,96,null,null,null,null]` |
| [build_variants.py](../../tools/correction-eval/build_variants.py)／[round2.py](../../tools/correction-eval/round2.py) | 第二轮对照音节代价、每拼写一／四条中文、编辑系数与首位策略；`capture --split dev` 后先冻结 `analyze`，再用 `--split validation --frozen` 采集验证 |
| [verify_android_evidence.py](../../tools/correction-eval/verify_android_evidence.py) | 用 `--bundle`、`--evidence`、新 `--output` 复核已有三项仪器输出和模型参数；接受精确的整数字符串，拒绝布尔等错误类型，不改原始失败记录 |

各命令的完整参数见脚本 `--help`。工具自身校验入口为 `python3 -m unittest discover -s tools/correction-eval -p 'test_*.py' -v`。原始记录放本地 `docs/testing/`；当前源码尚未提交，归档器不会自动收录全部新增文件，交付源码前须核对实际清单。

## 解释边界

- 24ms 重放累计宿主解码调用耗时，到时不再启动下一次，允许当前调用完成；不含会话创建、全部 native 解析／排序、JNI、owner 排队与 Android 绘制。Kotlin 搜索另记，不能相加分位数或称端到端时延。
- 查询去重后按固定顺序解码，再重放各搜索路径；缓存、调用顺序与 Rime 版本会影响结果。正反两轮不构成真实用户的统计显著性证据。
- “合法拼音”只指可按标准音节完整切分，不覆盖用户意图、方案全部模糊音或缩写规则。模型开关也不会解除 24 字符上限。
- 宿主不含编辑器句外上下文及真实用户学习／置顶数据；菜单文字命中不保证完整覆盖。产品仍须经 owner 校验代次、完整选词并由 Rime 提交学习。
- 排序收益、Debug 构建、实际 APK 审计与 Android 回归分别报告；模拟器通过不代表真机误触、触摸或功耗验收。
