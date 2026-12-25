# 特殊布局与关联配置

导航：[布局说明](../README.md) · [文档索引](../../DOCUMENTATION.zh-CN.md)

普通 Rows 语法见[结构](<format.md>)，键和宏见[按键](<keys.md>)及[动作](<actions.md>)。本页防止不同消费者被误当作同一种运行路径。

<a id="editing"></a>
## 文本编辑面板与网格

数字/文本编辑布局选择支持偏好 `@builtin`（内置）、空值自动、显式条目。数字名自动匹配包括数字/数字键盘/数字层/数字键/数字输入/123/1234/number/numbers/numeric/num/numpad/keypad/digits；编辑名包括 editor/texteditor/textedit/编辑/文本编辑/编辑键盘/文本编辑布局/编辑布局。匹配会规范全角 ASCII、大小写及非字母数字，优先当前 base 命名层，再独立条目，再其它 base 唯一匹配层；多个其它匹配不猜。命名匹配不是行为验证，显式设置更可控。([P11](<sources.md#p11>))

文本编辑面板支持普通 14 键型中的 12 种，排除 PlaceholderKey 和 StickyModifierKey。总计 1..32 行、≤512 键。任一键出现 `column`、`columnSpan` 或 `rowSpan`，整份就进入网格模式：

| 字段 | 约束 |
| --- | --- |
| column | 每键必填整数，0..127 |
| columnSpan | 缺省 1，整数 1..128，column+columnSpan≤128 |
| rowSpan | 缺省 1，整数 1..32，不得跨过声明的总行数 |

网格重叠、坏坐标、坏键或不支持键型拒绝整个自定义编辑布局；普通行模式可以跳过坏键。箭头没有显式 Repeat 时可从点击动作自动重复。编辑面板先用键型预设 Press/LongPress，再回退 keyJson.tap/longPress，不能把普通键盘的“非 MacroKey 忽略 tap”规则原样套过来。([P11](<sources.md#p11>))

[编辑网格示例](<../examples/04-editing-grid.json>)单独提供 editor 条目；需在手机文本编辑布局偏好中选择相应目标或让自动规则命中。示例中“选择”键使用 `{"type":"edit","action":"toggleSelection"}` 切换面板的选择状态；“全选”用 selectAll，“复制”用 copy。键面标签不会替代动作。网格 column 不是普通键盘行的通用宽度，网页普通键盘预览不能证明网格已按 Android 面板排布。

## text_editor 旧触控板底部栏

根键 `text_editor` 保留为历史布局标识，不参与自动发现；当前文本编辑面板使用设置中选中的普通网格布局。

<a id="buttons"></a>
## ButtonsLayout 工具栏和状态区

关联文件是应用 config 目录中的 ButtonsLayout.json，不是 TextKeyboardLayout 根对象里的一个布局。根为：

```json
{
  "kawaiiBarButtons":[{"id":"clipboard"}],
  "statusAreaButtons":[{"id":"theme"}],
  "toolbarToggleButton":{"id":"toolbar_toggle"}
}
```

前两个数组是模型必需字段，`toolbarToggleButton` 有默认值。旧文件中的 `hideKeyboardButton` 字段会被忽略；工具栏不再显示固定收起键盘按钮，可以下滑工具栏收起键盘。首次显示键盘以及应用版本更新后的首次显示，会提示下滑工具栏或使用系统收起键盘按键：文字入场后保持静止，仅箭头按 2.8 秒节奏循环，直到点击“关闭引导”才记录当前版本已看过。键盘隐藏、视图重建等中断只停止当前动画，下次显示仍会提示；禁用动画时保留静态提示和关闭按钮。提示优先位于键盘上方，空间不足时向窗口安全区域内收拢；文字可滚动，关闭入口至少 48 dp，其他键盘区域继续接收输入。无用户配置时，工具栏默认只有撤销、重做、文字编辑和剪贴板四个按钮，其余内置按钮（包括语音输入）放在状态区工具菜单。按钮字段为 id（必填）、icon、iconAscii、label、text、longPressAction、macroSteps。text 优先图标；iconAscii 仅语言键 ASCII 态使用。longPressAction 虽有模型声明，未发现生产消费者；不能承诺写它即可自定义长按。当前编辑模式把工具栏限制为五个顶层按钮；状态区没有这个数量限制。([P12](<sources.md#p12>))

“编辑按钮”模式支持在工具栏和状态区之间拖放及调整各自顺序。工具栏最多显示五个按钮，已满时将状态区按钮拖入工具栏会与落点按钮交换。“调整大小”是单独的键盘图标按钮，点击后进入键盘尺寸调整模式；“浮动键盘”只负责切换浮动状态。

进入状态区后点击“编辑按钮”切换模式，入口会显示“完成”，再次点击即可退出。编辑模式中，工具栏和状态区的普通按钮点击动作与长按动作暂停，按住按钮并拖过触控阈值后松开才会保存排序；没有拖动的按下／松开不会改动配置。拖动按钮会浮起并略微放大；工具栏相邻按钮会缓动让位并显示插入线，状态区网格会预演插入后的行列位置。补位动画只会在目标槽位改变时重新定向，停留在同一槽位时会自然完成。跨区拖动也会预览目标区域的落点；工具栏不足五个按钮时会缩放并排列现有按键以腾出位置，已满时高亮最近的交换位置。窗口关闭或返回键盘时会自动退出编辑模式。编辑期间，工具栏和数字栏的快捷收起手势暂停。该模式只编辑顶层按钮的位置，文件夹成员、图标、标签和宏步骤仍由 ButtonsLayout.json 提供；保存顺序只记录 ID，所以重载时会重新套用当前配置中的完整按钮定义。

这里 macroSteps 是 Kotlin Serializable 步骤数组，**不是** `{"macro":[...]}`。KeyRef 带 type/code；app 与 layer 步骤名为 app_action/layer_switch，层 mode 是大写枚举。示例：

```json
{"id":"custom_copy","label":"复制","text":"复制","macroSteps":[{"type":"shortcut","modifiers":[{"type":"fcitx","code":"Ctrl_L"}],"key":{"type":"fcitx","code":"c"}}]}
```

| 语义 | 键盘 TextKeyboardLayout | ButtonsLayout |
| --- | --- | --- |
| 动作容器 | tap 等槽内 {macro:[...]} | 按钮 macroSteps:[...] |
| KeyRef | {fcitx:"c"} / {android:29} | {type:"fcitx",code:"c"} / {type:"android",code:29} |
| App 步骤 | {type:"app",id:"theme"} | {type:"app_action",id:"theme"} |
| 层步骤 | {type:"layer",mode:"back",target:""} | {type:"layer_switch",mode:"BACK",target:""} |
| 普通 tap 键路径 | BaseKeyboard/Fcitx 键输入 | CustomActionExecutor 映射有限 Android 子集 |
| 坏步骤 | 部分坏步骤丢弃并记日志 | typed read 可能整体失败回默认，不是逐步容错 |

工具栏非空 macroSteps 覆盖默认点击；null/空数组回到 id 默认行为。状态区 macroSteps 只要非 null 就当自定义，空数组仍是空宏。两个区域按顶层 id 去重，固定的状态区入口不属于可编辑列表。CustomActionExecutor 的键映射有限，例 Return 与 Enter 不能因另一条路径有效就认定相同；工具栏 edit 名称大小写也有差异。优先从对应编辑器生成，不直接搬键盘宏。([P12](<sources.md#p12>))

`kawaiiBarPosition` 是旧字段，当前工具栏编辑和布局不读取它；按钮在可用空间内按当前行布局均分，空间不足时横向滚动。文件夹由独立 `id` 和有序 `members` 构成，成员沿用按钮结构，只支持一层。首项提供封面。默认点按展开，`tapFirst:true` 时点按首项、长按展开。引用文件夹应使用其自身 ID。

<a id="popup-presets"></a>
## 弹出菜单配置

应用内通过「长按弹出菜单」选择配置、方案和普通或 Shift 状态，可搜索键名、短语和动作。编辑时点候选名称或图标更换内容，拖动或用上下按钮排序。图标只帮助识别候选，引用仍使用实际键名和稳定 ID。创建菜单、修改候选和排序需在菜单编辑页保存。

`config/PopupPreset.json` 兼容 `{"g":["G","/"],"G":["g"]}`。也可按方案和 Shift 配置。下例需要当前工具栏存在 `common` 文件夹。修改现有文件时保留其他键、方案和定义。

```json
{
  "schemas":{
    "default":{"tools":{"normal":[
      "G",
      {"type":"text","text":"固定短语","label":"词"},
      {"type":"app","command":"theme"},
      {"type":"app","command":"expand_toolbar"},
      {"type":"app","command":"expand_toolbar","container":"common"},
      {"label":"复制","macro":[{"type":"edit","action":"selectAll"},{"type":"edit","action":"copy"}]}
    ],"shifted":["!","?"]}},
    "pinyin":{"tools":{"shifted":null}}
  }
}
```

- 查找顺序为当前方案对应状态、default 同状态。Shift 仍缺失时再找普通状态。显式 `null` 或 `[]` 清空该状态。旧大写键名单独保留。多套配置外包 `{"selected":"工作","profiles":{"工作":{"g":["G"]},"default":{"g":["/"]}}}`。
- 字符串沿用原有单字符按键和多字符上屏路径。`type:text` 直接提交，`label` 只影响显示。应用动作用已核实的原生 ID。省略标签时可沿用工具栏图标。`expand_toolbar` 无参数展开状态区，指定 `container` 指向文件夹。`actions` 也可写组合步骤。
- 带 `schemas` 的配置可定义 `keys`、`actions`、`macros`、`icons`。候选 `{"ref":"键名"}` 读取键的 `tap`，`{"action":"动作名"}` 引用单个动作，`{"macro":"宏名"}` 引用步骤数组。宏内允许动作名和直接步骤，禁止嵌套宏。菜单定义与布局定义各自解析。
