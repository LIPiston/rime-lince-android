# 候选展开抽屉

导航：[文档索引](../../DOCUMENTATION.zh-CN.md) · [前端总览](README.md) · [架构总览](../README.md) · [设置页](settings.md) · [主题](themes.md)

| 节点 | 实现 |
| --- | --- |
| 切换与动画 | `InputWindowManager.runCandidateDrawerTransition` 直接使用 `ValueAnimator`；候选抽屉路径绕过 `TransitionManager`。 |
| 抽屉结构 | `ExpandedCandidateLayout.drawerPanel` 放候选和 tabs；`embeddedKeyboard` 固定在右侧。 |
| 26 键 | `pageUpRow`／`pageDnRow` 从退格／回车后方上移弹出，保持底层键盘不淡出。 |
| 九键 `lince_9` | `BuiltinCompactLayouts` 右侧列宽为 `0.18f`；`InputWindowManager` 让退格、向下页、向上页从顶部同步落到回车上方。 |
| 首帧准备 | 只有 `RecyclerView` 已布局并有候选项时才给抽屉提升硬件层；空列表走 pre-draw 等待并带超时兜底。 |
| 动画偏好 | `advanced.disableAnimation` 时立即结束过渡，不启动抽屉动画。 |

修改顺序：先核对 `InputWindowManager` 的窗口切换，再核对 `ExpandedCandidateLayout` 的约束和 `BuiltinCompactLayouts` 的列宽；相关 JVM 覆盖见 `InputWindowManagerTest`、`BuiltinCompactLayoutsTest`。
