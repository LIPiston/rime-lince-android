# 猞猁拼音 Android

基于中州鹅演化的独立 Android Rime 输入法，采用 `Kotlin → 单一 native owner → JNI → librime` 直连架构。

- **包名**：`io.github.lipiston.rimelince`（Debug 为 `.debug`，显示名“猞猁拼音测试版”）
- **源码与发行**：[LIPiston/rime-lince-android](https://github.com/LIPiston/rime-lince-android)
- **导航**：[文档索引](docs/DOCUMENTATION.zh-CN.md) · [架构节点](docs/architecture/README.md) · [规则总表](docs/RULES.zh-CN.md) · [致谢与许可](docs/CREDITS.zh-CN.md) · [隐私政策](docs/PRIVACY.zh-CN.md)

## 主要能力

- 内置全拼（26／14／9 键）、自然码双拼（26／14 键）、小鹤双拼（26／14 键）与首道双拼（含部件拆字与英文辅码）；26 键方案支持中英混输，紧凑布局通过中英切换输入英文，方案入口见[方案与资源节点](docs/architecture/backend/schemas.md)。
- 双拼支持共享 `double_pinyin_preedit` 开关（默认显示按键原码，开启显示解码全拼）。
- 26 键全拼与双拼默认开启自动纠错（最多 3 个候选，虚线下划线与斜体提示），实现边界见[输入纠错](docs/native/README.md#输入纠错)。
- 支持离线联想、上下文候选重排（可选端侧 ONNX 神经重排，默认关闭）及按需下载的 Qwen 长句模型；说明见[神经候选重排](docs/architecture/backend/rerank.md)与[离线联想](docs/development/PREDICTION.zh-CN.md)。
- 候选栏支持左侧滑入抽屉展开／收起（26 键翻页上弹、九键退格与翻页下落），底层键盘不渐隐。
- 设置界面采用 Material 3 Expressive 风格，支持动态主题、键盘明暗与样式、布局编辑器、备份恢复、WebDAV 同步、输入统计及外部语音服务。
- 正式版检查更新走固定 `releases/latest/download/version.json` 渠道（排除 pre-release，每周自动检查一次，支持手动触发、`DownloadManager` 下载与 `gh-proxy.com` 镜像加速）。

## 快速构建（Debug）

需要 Java 17、Android SDK／NDK 与 Python 3；**禁止本地构建 Release**，发行统一走 [GitHub Actions](docs/RELEASING.zh-CN.md)。

```sh
git submodule update --init native/rime-prelude rime/rime-lince
./prepare_personal_build.sh
./gradlew -PbuildABI=arm64-v8a :app:assembleDebug
python3 tools/lince/bundle.py audit app/build/outputs/apk/debug/*.apk
```

完整构建、SDK 锁、开发 SDK 与审计步骤见 [docs/native/README.md](docs/native/README.md)。

## 文档与许可

- 本项目保留中州鹅、Fcitx5 Android、librime、OpenCC、rime-lince 及其他第三方组件的原始版权和许可，详见 [CREDITS.zh-CN.md](docs/CREDITS.zh-CN.md) 与 [LICENSE_AUDIT.zh-CN.md](docs/LICENSE_AUDIT.zh-CN.md)。
- 本仓库不含 `rime-lince` 历史中的搜狗热词数据；用户个人数据、备份与恢复规则见 [规则总表 DATA](docs/RULES.zh-CN.md#资源个人数据与恢复)。
