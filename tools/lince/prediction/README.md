# Android 联想数据工具

工具和冻结输入从 `rime-lince` 的 `ccd6f1d9128b4eb1638f396641ca434f972c7dcf`
迁入。工具及运行适配按 GPL-3.0-only 维护，数据分别沿用各自来源许可。原始文件摘要与映射见
[迁移清单](../../../rime/android/prediction/source-migration.json)，产品行为和 Android 模拟器／实机功能验证见
[联想维护说明](../../../docs/development/PREDICTION.zh-CN.md)。

`resources/data/` 是冻结且有来源锁的公开输入，`resources/fixture.tsv` 仅用于功能测试；
`resources/learning.custom.yaml` 只供隔离实验，不打入 APK，也不启用产品个人学习。
宿主工具和评测输出必须写入显式临时目录或仓库 `build/`，不得操作活动用户词库。

纯 Python 用例需指定已经构建的固定 librime 1.18.0 工具目录：

```sh
python3 -B prepare_prediction_native.py --work /tmp/lince-prediction-tools
python3 -B test_prediction.py --native /tmp/lince-prediction-tools
```

Android 资源构建和随包真实 Rime 的开关测试入口见[联想维护说明](../../../docs/development/PREDICTION.zh-CN.md)。
