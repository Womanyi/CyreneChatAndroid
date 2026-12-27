# Chat With Cyrene · 手机版功能与设计说明

> 版本 `14.7.2`（versionCode 123）
> 包名 `com.deepseek.cyrene` · namespace `chat.api.manyi.com`
> 规模 **143 个 Kotlin 文件 / 56,488 行**
> 系统要求 Android 8.0+（`minSdk 26`）· targetSdk 34

本文只描述**手机端（Android）**。

---

## 目录

- [一、代码规模与分布](#一代码规模与分布)
- [二、设计系统](#二设计系统)
- [三、动效体系](#三动效体系)
- [四、对话核心](#四对话核心)
- [五、流式渲染的增量策略](#五流式渲染的增量策略)
- [六、LaTeX 公式渲染](#六latex-公式渲染)
- [七、Markdown 渲染细节](#七markdown-渲染细节)
- [八、模型接入（12 渠道）](#八模型接入12-渠道)
- [九、AI 工具集（19 个）](#九ai-工具集19-个)
- [十、文档处理](#十文档处理)
- [十一、语音](#十一语音)
- [十二、会话与数据](#十二会话与数据)
- [十三、个性化](#十三个性化)
- [十四、网关](#十四网关)
- [十五、界面细节清单](#十五界面细节清单)
- [十六、已知缺口](#十六已知缺口)

---

## 一、代码规模与分布

| 模块 | 文件 | 行数 | 说明 |
|---|---:|---:|---|
| `core/auth` | 29 | 11,218 | 渠道接入（最重） |
| `ui/settings` | 17 | 10,176 | 设置界面 |
| `ui/chat` | 10 | 9,988 | 聊天界面 |
| `ui/info` | 5 | 4,073 | 关于 / 教程 / 更新日志 |
| `core/md` | 8 | 3,395 | Markdown + LaTeX |
| `ui/design` | 13 | 3,386 | 设计系统 |
| `core/agent` | 11 | 3,372 | AI 工具集 |
| `core/store` | 8 | 2,281 | 持久化 |
| `core/model` | 7 | 1,732 | 模型与预设 |
| `core/gateway` | 4 | 1,405 | OpenAI 网关 |
| `core/api` | 3 | 1,346 | HTTP + TTS |
| `core/export` | 4 | 1,289 | 导入导出 |
| `core/doc` | 3 | 1,096 | 文档读写 |
| `core/workspace` | 2 | 566 | 工作区文件系统 |
| `ui/widget` | 4 | 578 | 自绘控件 |
| `core/search` | 2 | 393 | 联网搜索 |
| `core/font` | 2 | 337 | 字体注入 |
| `core/file` | 2 | 293 | 附件 |
| `core/voice` | 1 | 253 | 语音输出 |
| `core/memory` | 1 | 167 | 长期记忆 |
| `core/storage` | 1 | 133 | 存储权限 |
| `core/security` | 1 | 121 | 密钥保管 |

单文件最大：`ChatActivity.kt` **4,782 行**、`ChangelogActivity.kt` 2,914 行、`ApiSettingsActivity.kt` 1,597 行、`MessageBubbleBuilder.kt` 1,453 行、`ConversationListActivity.kt` 1,440 行。

---

## 二、设计系统

### 2.1 双主题

| 主题 | 代号 | 定位 |
|---|---|---|
| 浅色 | 昔涟 Dawn | 粉白暖调，白天/明亮环境 |
| 深色 | 夜汐 Night Tide | 深褐底暖白字，夜间 |

### 2.2 浅色 · 昔涟（完整色板）

| 令牌 | 值 | 用途 |
|---|---|---|
| `primary` | `#E8A0BF` | 主色（按钮底、强调） |
| `onPrimary` | `#3D1226` | 主色底上的字 |
| `primaryContainer` | `#FFD9E7` | 主色浅容器（用户气泡底） |
| `onPrimaryContainer` | `#3D1226` | 容器上的字 |
| `secondary` | `#C4788F` | 次要色 |
| `onSecondary` | `#FFFFFF` | — |
| `secondaryContainer` | `#FFE3EC` | — |
| `tertiary` | `#B892C8` | 第三色（紫调） |
| `tertiaryContainer` | `#F2DFF8` | — |
| `background` | `#FFF8FA` | 页面底 |
| `onBackground` | `#241A1E` | — |
| `surface` | `#FFF8FA` | 表面 |
| `onSurface` | `#241A1E` | 正文 |
| `surfaceVariant` | `#F0DEE4` | — |
| `onSurfaceVariant` | `#473A40` | 次要文字 |
| `surfaceContainer` | `#FCEEF3` | 卡片 |
| `surfaceContainerHigh` | `#F6E4EA` | 高一级卡片 |
| `outline` | `#8C737B` | 描边 |
| `outlineVariant` | `#E4CDD5` | 弱描边 |
| `error` | `#BA1A1A` | 错误 |
| `errorContainer` | `#FFDAD6` | — |
| `success` | `#4C8C6A` | 成功 |
| `warning` | `#C77B32` | 警告 |
| `ripple` | `#33E8A0BF` | 水波纹 |
| `glow` | `#4DE8A0BF` | 光晕 |
| `codeBg` | `#F7E8EE` | 代码底（对比度约 9:1） |
| `codeOn` | `#3D1226` | 代码字 |
| `codeHeader` | `#F0DCE4` | 代码块语言栏 |
| `reasonBg` | `#FBEEF3` | 思考块底 |
| `reasonOn` | `#6B4A55` | 思考块字 |

### 2.3 深色 · 夜汐（完整色板）

| 令牌 | 值 |
|---|---|
| `primary` | `#FFB0CE` |
| `onPrimary` | `#571D37` |
| `primaryContainer` | `#72334B` |
| `onPrimaryContainer` | `#FFD9E7` |
| `secondary` | `#E5B3C2` |
| `secondaryContainer` | `#5C3B46` |
| `tertiary` | `#D7BDE4` |
| `tertiaryContainer` | `#533E60` |
| `background` | `#1A1114` |
| `onBackground` | `#F0DEE4` |
| `surface` | `#22171B` |
| `onSurface` | `#F0DEE4` |
| `surfaceVariant` | `#3A2C31` |
| `onSurfaceVariant` | `#D6C2C8` |
| `surfaceContainer` | `#2A1F23` |
| `surfaceContainerHigh` | `#332529` |
| `outline` | `#9E8A91` |
| `outlineVariant` | `#524349` |
| `error` | `#FFB4AB` |
| `errorContainer` | `#93000A` |
| `success` | `#7FB894` |
| `warning` | `#E0A874` |
| `codeBg` | `#20171A`（对比度约 11:1） |
| `codeOn` | `#EBD8DF` |
| `codeHeader` | `#2B1F23` |
| `reasonBg` | `#241A1E` |
| `reasonOn` | `#C4B0B6` |

### 2.4 主题色推导

用户可从 9 种内置主题切换，或输入任意 `#RRGGBB`。实现方式是**由种子色推导整套配色**：

| 内置主题 | 种子色 |
|---|---|
| 蓝 | `#4C6EF5` |
| 青 | `#22B8CF` |
| 紫 | `#9C36B5` |
| 红 | `#E03131` |
| 橙 | `#F76707` |
| 粉（默认） | `#E8A0BF` |
| 灰 | `#868E96` |
| 墨绿 | `#0CA678` |

推导规则（按比例混色）：

```
深色模式：
  primary          = blend(seed, white, 0.25)
  onPrimary        = blend(seed, black, 0.75)
  primaryContainer = blend(seed, black, 0.55)
  secondary        = blend(seed, white, 0.45)
  codeBg           = blend(seed, black, 0.90)   // 始终暗底
  codeOn           = blend(seed, white, 0.88)   // 始终亮字

浅色模式：
  primary          = seed
  onPrimary        = white
  primaryContainer = blend(seed, white, 0.82)
  secondary        = blend(seed, black, 0.18)
  codeBg           = blend(seed, white, 0.92)   // 始终亮底
  codeOn           = blend(seed, black, 0.80)   // 始终暗字
```

**关键设计决策**：代码块配色永远保持「暗底亮字 / 亮底暗字」的方向，且与底色拉开足够明度差。这样换任何主题色都不会退化成「粉底粉字」——那个问题在早期版本真实发生过，内联代码借用 `surfaceContainer + primary`，暗色下两色明度接近，几乎不可读。

### 2.5 圆角（6 档，禁用字面量）

| 档位 | 值 | 用途 |
|---|---|---|
| `XS` | 8dp | 小角标、徽标、缩略图 |
| `SM` | 12dp | 输入框、小卡片、代码块 |
| `MD` | 16dp | 常规卡片、气泡 |
| `LG` | 20dp | 大卡片、面板 |
| `XL` | 28dp | 底部抽屉顶角、弹窗 |
| `FULL` | 999dp | 药丸按钮、圆形按钮、头像 |

附带 `nearest(radiusDp)` 用于旧代码平滑迁移。

### 2.6 间距刻度

| 令牌 | 值 | 用途 |
|---|---|---|
| `XS` | 4dp | — |
| `S` | 8dp | — |
| `M` | 12dp | — |
| `L` | 16dp | — |
| `XL` | 20dp | — |
| `XXL` | 24dp | — |
| `XXXL` | 32dp | — |
| `PAGE_H` | 16dp | 一级页左右留白 |
| `PAGE_SECTION` | 28dp | 区块标题与上一块距离 |
| `SECTION_GAP` | 10dp | 区块标题与卡片距离 |
| `CARD_GAP` | 14dp | 卡片之间 |
| `ROW_GAP` | 16dp | 同一卡片内行距 |
| `CARD_PAD_H` | 16dp | 卡片内边距（横） |
| `CARD_PAD_V` | 14dp | 卡片内边距（纵） |

> 一级设置页早期偏挤，后来用 `PAGE_SECTION` 作区块标题上间距、`ROW_GAP` 作行间距，透气感才出来。

### 2.7 字号阶梯

**UI 字号**

| 令牌 | 值 |
|---|---|
| `CAPTION` | 11sp |
| `LABEL` | 12sp |
| `BODY_SMALL` | 13sp |
| `BODY` | 14sp |
| `BODY_LARGE` | 16sp |
| `TITLE` | 20sp |
| `HEADLINE` | 24sp |
| `DISPLAY` | 28sp |

**Markdown 标题字号**

| 令牌 | 值 |
|---|---|
| `MD_H1` | 26sp |
| `MD_H2` | 22sp |
| `MD_H3` | 19sp |
| `MD_H4` | 17sp |
| `MD_H5` | 15.5sp |
| `MD_H6` | 14.5sp |

> 早期 H1/H2/H3 只比正文大一档，和正文拉不开层次，后来加大到 26/22/19 并配套行距。

**行高**：正文 `1.6` · 标题 `1.35` · 代码 `1.45`

---

## 三、动效体系

### 3.1 时长与曲线（收敛成三档）

早期各处 `animate()` 时长 70/120/140/180/220ms 混用，观感零散。现收敛为：

| 令牌 | 值 | 用途 |
|---|---|---|
| `FAST` | 120ms | 即时反馈：按下缩放、开关切换 |
| `NORMAL` | 220ms | 常规过渡：淡入淡出、位移 |
| `SLOW` | 320ms | 大面板：抽屉、页面切换 |
| `RIPPLE_MS` | 600ms | 水波纹 |
| `BREATH_MS` | 1000ms | 呼吸循环 |
| `STAGGER_MS` | 60ms | 列表错峰基准 |
| `STREAM_THROTTLE_MS` | 60ms | 流式节流（约 60fps） |

**曲线**
- `ease()` → `PathInterpolator(0.2, 0, 0, 1)`（Material 3 柔滑曲线）
- `spring()` → `OvershootInterpolator(1.6f)`（回弹）

### 3.2 动画原语（`WeilianMotion`，196 行）

| 方法 | 参数 | 效果 | 用途 |
|---|---|---|---|
| `enterUp(view, delay)` | 位移 12dp / 250ms / Decelerate | 淡入 + 上移 | 消息入场、列表行 |
| `fadeInBlock(view, dur, dp)` | 位移 4dp / 200ms | 淡入 + 微上移 | **流式块入场** |
| `popIn(view, delay)` | 缩放 0.92→1 / 250ms / Overshoot(1.2) | 弹出 | 气泡、卡片 |
| `pressBounce(view, onEnd)` | 1→0.90（80ms）+ 0.90→1（160ms, Overshoot 2） | 按压回弹 | 所有可点元素 |
| `breathe(view)` | alpha 1→0.55→1 / 1100ms / 无限 | 呼吸 | 生成中指示 |
| `spin(view)` | 0→360° / 900ms / 无限 | 旋转 | 加载 |
| `expand(view)` | 高度 0→实测高 / 250ms | 展开 | 折叠区 |
| `collapse(view, onEnd)` | 高度 →0 / 150ms | 折叠 | 折叠区 |
| `slideUp(view)` | 位移 60dp→0 / 250ms | 滑入 | 底栏面板、搜索栏 |
| `slideDown(view, onEnd)` | 位移 0→60dp / 150ms | 滑出 | 同上 |
| `countTo(from, to, cb)` | 400ms | 数值滚动 | token 计数 |

### 3.3 为什么 `fadeInBlock` 要比 `enterUp` 更克制

这是 13.7 专门加的：

```kotlin
fun fadeInBlock(view: View, duration: Long = 200L, translateDp: Int = 4) {
    view.alpha = 0f
    view.translationY = view.context.dp(translateDp).toFloat()
    view.animate()
        .alpha(1f).translationY(0f)
        .setDuration(duration)
        .setInterpolator(DecelerateInterpolator())
        .start()
}
```

两个原因：

1. **流式输出会连续出现很多块**，动作太大反而显得吵。位移只用 4dp（`enterUp` 是 12dp），时长 200ms（`enterUp` 是 250ms）。
2. **只用 `alpha` / `translationY` 这两个渲染变换，不触发 layout**——所以不会把刚修好的流式流畅度打回去。

### 3.4 分场景动效清单

| 场景 | 动画 | 参数 |
|---|---|---|
| 消息气泡入场 | `enterUp` | 12dp / 250ms |
| 流式新块入场 | `fadeInBlock` | 4dp / 200ms |
| 流式新段（6dp 变体） | `fadeInBlock` | 6dp / 200ms |
| 会话列表行 | `enterUp` + 错峰 | `delay = idx * 35ms`，仅前 8 行 |
| 搜索栏出现 | `slideUp` | 60dp / 250ms |
| 径向附件菜单展开 | 自定义 | ＋ 旋转 45°（180ms）+ 面板淡入上移 12dp（180ms） |
| 径向菜单收回 | 自定义 | 面板淡出下移 10dp（140ms）+ ＋ 转回 0°（180ms） |
| 按钮点击 | `pressBounce` | 0.90 缩放双向 |
| 生成中指示 | `breathe` | alpha 呼吸 1100ms 循环 |
| 工具时间线展开 | `pressBounce` | — |
| 流式光标 | `▍` 字符 | 比整块闪烁方块克制 |

### 3.5 列表错峰入场

```kotlin
if (idx < 8 && !selectMode) WeilianMotion.enterUp(row, delay = idx * 35L)
```

只对**前 8 行**做错峰，每行延迟 35ms。原因：行数一多，后面的行要等很久才出现，反而显得慢。选择模式下也关掉，避免选中态被动画干扰。

### 3.6 径向附件菜单

`RadialAttachMenu` 不是真的圆形排布，而是**贴在 ＋ 按钮上方的横排三格面板**：

- 定位：锚点上方，左右留 16dp
- 布局：三格等宽（`weight=1`），间距 8dp
- ＋ 旋转 45° 变成 ×，给用户「再点一次可收起」的提示
- 收缩时面板先淡出（140ms），再转回 0°（180ms）

---

## 四、对话核心

| 功能 | 细节 |
|---|---|
| 流式输出 | SSE 逐字，60ms 节流合帧 |
| 思考过程 | `reasoning_content` 独立折叠区，流式时实时展开并显示计时 |
| 中断生成 | 随时取消，已生成内容保留不丢 |
| 消息重试 | 单条重新生成 |
| 消息版本 | 同一条消息可保留多个版本（`pressBounce` 后弹出选择面板） |
| 代码块 | 语言标签 + 一键复制 + 横向滚动 + 独立配色 |
| 表格 | 可切布局偏好，窄屏横向滚动 |
| LaTeX 公式 | 见专节 |
| 引用来源 | `SourceViewerActivity` 独立查看搜索来源 |
| 上下文环 | 圆环显示 token 占用，见下方 |
| 消息气泡 | `MessageBubbleBuilder` 逐块构建 |
| 附件 | 图片、文件随消息发送 |
| 时间标签 | 微信式：与上条相距超 5 分钟才插一条居中时间 |

### 思考块的时长显示

```
思考中          → "收起思考 · 3.2 s"   （实时计时）
思考完成        → "收起思考 · 5.8 s"   （定格）
无思考内容      → "收起思考"            （不显示时间）
```

### 上下文环（`ContextRingView`）

自绘单弧进度环：

- 笔触宽度 = `size * 0.10`
- 内边距 = `stroke / 2 + size * 0.02`（防止描边被裁）
- 圆头笔触（`Paint.Cap.ROUND`）
- 从 -90° 起画（12 点方向）

**三段变色**（这是设计上的一个细节）：

| 占用率 | 颜色 |
|---|---|
| < 75% | 正常主色 |
| 75% ~ 90% | 警告色 |
| ≥ 90% | 错误色 |

让用户在爆上下文之前就能看到预警，而不是等报错。

---

## 五、流式渲染的增量策略

这是整个应用**最核心的性能设计**，值得单独说明。

### 5.1 问题：12.x 的平方级退化

12.x 的做法是每帧把**整篇已闭合的正文**重新交给 `MarkdownParser.parse()`，再靠「块相等性前缀比对」复用没变的 View。

前缀比对只省掉了**渲染**，没省掉**解析**。而解析才是大头：

```
一篇 3000 字的回答 = 60 帧
每帧重新解析 3000 字  =  18 万字的解析量
每字都要跑一遍正则、建一堆 MdSpan 对象
```

这是**平方级**的：回答越长，每一帧要重解析的东西就越多。用户的主观感受就是「越输出越卡」，最后几秒几乎不动。

### 5.2 现在的做法：切分「已定型」与「正在长」

切分点是**空行**（段落 / 列表 / 表格 / 引用的天然边界）。在空行前切开，两边单独解析的结果与合在一起解析**完全一致**。

```
已定型： Paragraph A · Blank · Paragraph B · Blank   ← 只解析一次
正在长： Paragraph C（还在写）                        ← 每帧重解析
```

于是每帧解析量从 `O(全文)` 降到 `O(一个段落)`，整体从平方级回到线性级。

### 5.3 为什么前缀比对是 O(1)

比对时用的是 `renderedBlocks[i] == newBlocks[i]`。已定型的块是**同一个对象**（不会重新解析），而 Kotlin data class 的 `equals()` 开头就有：

```kotlin
if (this === other) return true
```

所以每个已定型的块只花**一次指针比较**，不是逐字比内容。

### 5.4 三个关键的数值上限

| 常量 | 值 | 作用 |
|---|---|---|
| `TAIL_MAX_CHARS` | 3000 | 尾巴（正在写的代码围栏/公式）最多显示多少字 |
| `CHUNK_PARSE_MAX_CHARS` | 4000 | 未闭合段落超过这个长度就退回纯文本 |
| `HEAD_CHECK_CHARS` | 64 | 判定「缓冲区被整体改写」时比对的开头字符数 |

**为什么 `TAIL_MAX_CHARS` 从 12000 降到 3000**：

尾巴每帧都要 `setText` + 重新排版，长度不可控。一个正在写的 500 行代码块，每帧排版 500 行是几十毫秒，光标会明显卡住。12000 字每帧重排一次直接卡死。3000 字足够看出「代码正在长出来」，写完闭合后整块会完整渲染。

### 5.5 边界情况处理

| 情况 | 处理 |
|---|---|
| 代码围栏 / 公式块 | 整块攒齐了才定型，中途以纯文本尾巴显示 |
| 表格 | 表头与分隔行必然相邻，不会被切开 |
| 缓冲区被整体改写（联网/工具接管重写正文） | 用「开头 64 字比对」识别，丢弃全部增量状态重来 |

### 5.6 流式光标

用 `▍` 字符（`const val CURSOR = "▍"`），挂在尾巴末尾。

为什么不闪烁？——整块闪烁的方块在长文本旁边太吵，一个稳定的窄条已经足够表达「还在写」。

---

## 六、LaTeX 公式渲染

**不是贴图、不是 WebView**，是用 `ReplacementSpan` 在 Canvas 上真画。

### 6.1 支持的结构

| 结构 | 实现方式 |
|---|---|
| 分数 | 上下两行 + 中间横线 |
| 根号 | √ 加延展上划线 |
| 上下标 | 缩小字号并调整基线 |
| 大型运算符 | `BigOp`（Σ / ∏ / ∫），上下限位置单独算 |
| 矩阵 | `pmatrix` / `bmatrix` / `Bmatrix` / `vmatrix` / `Vmatrix` |
| 分段函数 | `cases` |
| 定界符 | `Delimited`，括号随内容伸缩 |
| 重音符号 | `Accent`（hat / bar / vec 等） |

### 6.2 节点类型（`LatexParser`）

```kotlin
sealed class Node {
    data class Row(val items: List<Node>)
    data class Text(val text: String)
    data class Script(...)          // 上下标
    data class Fraction(num, den)
    data class Sqrt(index, body)
    data class BigOp(...)
    data class Matrix(...)
    data class Delimited(...)
    data class Accent(kind, body)
    object Newline
}
```

解析器 604 行 + 渲染器 766 行。

### 6.3 上下标为什么不用 `SuperscriptSpan`

代码注释里写明了原因：`SuperscriptSpan` 在**中文行高下会飘**——中文字体的 ascent/descent 与拉丁字体不同，系统的上下标偏移量按拉丁字体算，套到中文行里就偏了。所以这里改成手动缩小字号 + 调整基线。

### 6.4 一个真实的坑：占位字符

`ReplacementSpan` 需要挂在一个实际存在的字符上，这个字符的宽度会影响排版。

| 方案 | 结果 |
|---|---|
| 零宽空格 `\u200B` | ❌ 某些 ROM 上整块高度塌成 1px，公式完全看不见 |
| 全角空格 | ❌ 在 `getSize` 之外额外占宽，右侧留白 |
| **IDEAL 空格 `\u2002`** | ✅ 宽度适中，各类字体都正常参与排版 |

### 6.5 行内 vs 块级

| 类型 | 差异 |
|---|---|
| 行内公式 | 上下限空间较小、字号跟随正文 |
| 块级公式 | 上下限空间更多、字号更大 |

绘制时会改用宿主 `TextView` 的 `paint.textSize`，保证与正文**完全一致**，不出现公式比正文大或小的问题。

---

## 七、Markdown 渲染细节

### 7.1 支持的块级元素

段落 · 标题（H1-H6）· 无序列表 · 有序列表 · 任务列表（`- [x]`）· 引用块 · 代码块（带语言标签）· 表格 · 分割线 · LaTeX 公式块 · 空行占位

### 7.2 行内元素

粗体 · 斜体 · 删除线 · 行内代码 · 链接（走系统浏览器）· 行内公式

### 7.3 表格

- 可切换布局偏好（表格 / 列表两种呈现）
- 窄屏横向滚动，不压缩列宽
- 表头与分隔行必须相邻（增量切分时不会拆开）

### 7.4 代码块

- 顶部语言栏（`codeHeader` 配色）显示语言名
- 一键复制按钮
- 横向滚动，不自动换行
- 独立配色对（`codeBg` / `codeOn`），对比度 ≥ 4.5:1

---

## 八、模型接入（12 渠道）

### 8.1 渠道总表

| 渠道 | 厂商 | 登录方式 | 模型数 | 签到 | 续期 |
|---|---|---|---:|---|---|
| LobsterAI | 网易有道 | 回环 OAuth | 7 | — | ✅ |
| Loomy | — | 扫码 | 7 | ✅ | — |
| Cline | — | WorkOS 设备码 | 9 | — | ✅ |
| MiniMax | MiniMax | 设备码 + PKCE | 2 | ✅ | ✅ |
| Raccoon 小浣熊 | 商汤 | 扫码 / 短信 | 3 | ✅ | ✅ |
| Qoder | Qoder | 设备码 CLI | 5 | — | ✅ |
| Qoder 中国版 | Qoder | 设备码 CLI | 3 | — | ✅ |
| Gemini Code Assist | Google | 浏览器 OAuth | 4 | — | ✅ |
| TRAE | 字节跳动 | 回环 + 换票 | 19 | ✅ | ✅ |
| ZCode | — | 手动粘贴 | — | — | — |
| CodeBuddy | — | 手动粘贴 | 8 | — | ✅ |
| OfficeAce | — | 手动粘贴 | 4 | — | — |

### 8.2 账号调度

同渠道可挂多个账号，选择顺序：

```
已启用 → 未冷静（冷却期外）→ 未过期 → 最久没用
```

失败账号进入**冷却期**，短暂停用，避免连续撞墙。

### 8.3 凭据管理

- 加密存储（`ChannelVault` + `ApiKeyVault`）
- 自动续期 8 个渠道，提前 10 分钟
- **`expiresAt = 0`（未知）时不刷**——没有到期依据就换 token，一旦失败会把本来能用的账号弄废
- 续期时保留 `machine_id` / `uid` / `nickname`，整份覆盖会让设备指纹失效

### 8.4 每日签到

| 渠道 | 机制 |
|---|---|
| Loomy | 每日额度初始化，`code` 是字符串 `"000000"` 不是数字 |
| Raccoon | 登录奖励，`granted=false` 表示已领过 → 算成功 |
| TRAE | 每日积分，需要完整设备指纹头 |
| MiniMax | 先查 status 再 claim，避免重复领 |

### 8.5 三个专属协议实现

| 协议 | 文件 | 关键点 |
|---|---|---|
| TRAE | `TraeWire` (18,179 字节) | 设备指纹逐字节对齐 + 自定义 SSE 事件名（`output` / `token_usage` / `done` / `error`） |
| Gemini | `GeminiWire` (14,070 字节) | antigravity 通道 + `cloudaicompanionProject` 探测 |
| Qoder | `QoderWire` + `QoderCrypto` + `QoderWasmHost` | WASM 加密，生成 `Bearer COSY.<载荷>.<签名>` |

### 8.6 风险告知门禁

首次接入任何渠道时强制弹出风险说明，**不勾选不放行任何操作**。

---

## 九、AI 工具集（19 个）

### 9.1 工具清单

| 类别 | 工具 |
|---|---|
| 文件读 | `list_files` · `read_file` · `glob_files` · `grep_files` |
| 文件写 | `write_file` · `edit_file` · `delete_file` · `archive` |
| 代码执行 | `run_script` · `run_background` · `job_output` · `job_kill` · `job_list` |
| 网络 | `web_search` · `research` · `fetch_url` |
| 其他 | `weather` · `todo_write` · `present_file` · `memory_add` · `memory_search` |

### 9.2 权限四档

| 档位 | id | 可读 | 可写 | 越出工作区 | 说明 |
|---|---|:-:|:-:|:-:|---|
| 仅读取 | `read` | ✅ | ✗ | ✗ | **默认**，看资料答问题 |
| 工作区修改 | `workspace` | ✅ | ✅ | ✗ | 只在当前工作区内动文件 |
| 完全权限 | `full` | ✅ | ✅ | ✅ | 可动设备上任意文件 |
| 对话模式 | `chat` | ✅ | ✗ | ✗ | 最保守，适合纯问答 |

**为什么是四档而不是开关**：「能不能动文件」和「能不能联网」是两件事，混在一个开关里会逼用户在不该给权限时也给。

**搜索四档全开**——理由是「读互联网」和「读本地」风险同级，真正需要限制的是写盘。

### 9.3 Agent 循环

- 最多 **12 轮**工具调用
- 达到上限时明确告知「已连续执行 12 次工具调用，达到上限，先停在这里」，而不是静默截断
- 每轮把工具结果回灌给模型继续推理

### 9.4 路径越界的可执行提示

这是设计上很值得说的一点。**13.3 之前**只说「拒绝访问工作区外的路径」，模型不知道该怎么办，于是反复试同一个路径、反复失败——用户看到的是「它在原地打转」。

现在按情况给出不同对策：

| 情况 | 提示内容 |
|---|---|
| 权限不够 | 「当前是『仅读取』模式，只能在工作区内操作。想操作设备上的其他文件 → 请用户在权限菜单里切到『完全权限』（系统还会要求授予『所有文件访问』）。先看看工作区里有什么（`list_files`），再决定放哪里。」 |
| 完全权限但落在禁区（`/data` `/system` `/proc` `/dev`） | 「这个位置**永远不开放**」 |
| 完全权限但路径只是写错 | 「路径本身不对，自己就能改」 |

### 9.5 工具时间线（`ToolTimeline`）

实时显示每一步在做什么，中文动作用语：

| 工具 | 显示文案 |
|---|---|
| `list_files` | 查看文件 |
| `read_file` | 读取 |
| `write_file` | 写入 |
| `edit_file` | 修改 |
| `delete_file` | 删除 |
| `archive` | 压缩 |
| `run_script` | 运行 |
| `run_background` | 后台启动 |
| `job_output` | 读取任务输出 |
| `job_kill` | 取消任务 |
| `job_list` | 任务列表 |
| `web_search` | 联网搜索 |
| `research` | 调研 |
| `fetch_url` | 读网页 |
| `weather` | 天气 |
| `todo_write` | 任务清单 |
| `present_file` | 交付 |
| `memory_add` | 记住 |
| `memory_search` | 回忆 |

### 9.6 Python 运行时

- 可下载内置版（约 60~80MB，装到应用内部，卸载即清）
- 也可复用用户已装的 Termux Python（自动检测，不占额外空间）
- `run_script` 支持 Python / Shell

---

## 十、文档处理

### 10.1 读取（13 种格式）

`docx` `doc` `xlsx` `xls` `pptx` `ppt` `pdf` `md` `txt` `csv` `json` `html` `htm`

### 10.2 生成（3 种）

`docx` `xlsx` `pptx`

**关键点：不是改扩展名的纯文本，是手写 OOXML**（`OoxmlWriter`，27,129 行）。

代码注释里明确写了原因：如果只是把文本存成 `.docx`，Office 打开会报「文件已损坏」。

### 10.3 Markdown → 文档的映射

| 格式 | 映射规则 |
|---|---|
| **docx** | `# 标题` → Heading1，`- 项` → 项目符号，其余为正文 |
| **xlsx** | `\| a \| b \|` 表格行 → 单元格，`## 表名` → 开新 sheet |
| **pptx** | `---` → 分页，每页第一段作标题、其余作正文 |

---

## 十一、语音

### 11.1 朗读

- `VoiceOutput` + `TtsPlayBar`（带进度条、暂停/继续）
- 支持「再点一次停止」

### 11.2 两种 TTS 后端

| 后端 | 接口 | 返回 |
|---|---|---|
| 小米 MiMo | `/chat/completions` | base64 音频 |
| OpenAI 及兼容 | `/audio/speech` | 二进制音频 |

> MiMo 的 TTS 走 chat 接口，不是标准 `/audio/speech`——这个差异必须单独分支处理。

### 11.3 朗读前清洗

代码块、行内代码、链接语法、表情占位符都会被剥离：

```kotlin
s = s.replace(Regex("```[\\s\\S]*?```"), " 代码块 ")   // 代码块念「代码块」
// 行内代码同样处理
// 去掉表情占位符 [表情:xxx]
```

理由：读代码没意义，念出一堆符号只会干扰理解。

---

## 十二、会话与数据

| 功能 | 说明 |
|---|---|
| 会话列表 | 1,440 行实现 |
| 文件夹分组 | `FolderDrawer`，604 行 |
| 拖拽滚动条 | `DragScrollbar`，自绘，可拖动定位 |
| 全文搜索 | — |
| 单条导出 | Markdown |
| 全部导出 | JSON 备份 |
| 快速导出 | `QuickExporter`，9,182 字节 |
| 设置导入 / 导出 | 21,638 / 19,452 字节，逐项校验 |
| 存储统计 | `StorageStats` |
| 用量与费用估算 | `UsageStore` + `Pricing` |

---

## 十三、个性化

### 13.1 主题模式

三态：浅色 / 深色 / 跟随系统

### 13.2 主题色

9 种内置 + 自定义 `#RRGGBB`，由种子色推导整套配色（见 [2.4](#24-主题色推导)）

### 13.3 字体

- 内置 OPPO Sans 4.0（22 MB）
- 可导入任意 `.ttf`
- 可恢复系统默认
- **字体注入覆盖两层**：`LayoutInflater` 拦截器 + `decorView` 全局监听（后者覆盖「代码 `new` 出来的 TextView」这条漏网路径）

### 13.4 壁纸（13 张）

| 文件名 | 说明 |
|---|---|
| `gallery-artwork` | 立绘 |
| `gallery-chibi` | Q 版 |
| `gallery-christmas` | 圣诞 |
| `gallery-chrysos` | 金曦 |
| `gallery-festive` | 节日 |
| `gallery-halfbody` | 半身 |
| `gallery-lc` | LC 主题 |
| `gallery-night` | 夜景 |
| `gallery-odyssey` | 奥德赛 |
| `gallery-ripples` | 涟漪 |
| `gallery-valentine` | 情人节 |
| `gallery-wallpaper` | 壁纸 |
| `gallery-wheatfield` | 麦田 |

另有一张默认背景 `default_cyrene`。

### 13.5 背景优先级（这里有坑）

```
① 用户显式选择的纯色预设
② 内置昔涟壁纸
③ 用户导入的本地图片
④ 主题背景色
```

**纯色必须排在壁纸前面**。壁纸有默认值，如果壁纸优先，用户点配色会毫无反应——这正是早期「内置配色无法切换」的原因。

### 13.6 背景细节

- 主界面与聊天页可使用**不同背景**（`Slot.HOME` / `Slot.CHAT`）
- 各自读取属于自己的壁纸、配色、图片与模糊参数
- 壁纸可调浓度、模糊、左右/上下位置

### 13.7 显示设置

| 项 | 范围 |
|---|---|
| 外观模式 | 浅色 / 深色 / 跟随系统 |
| 正文字号 | 可调（sp） |
| 界面缩放 | 40% - 300%（改 `densityDpi`） |
| 流式渐显动画 | 开 / 关 |
| 显示用量 | 开 / 关 |
| 显示费用估算 | 开 / 关 |

**界面缩放的实现**：在 `attachBaseContext` 时按 `uiScale` 调整 `densityDpi`，系统会按新密度重算所有 dp/sp。这比手动缩放视图干净得多。

### 13.8 模型参数

| 参数 | 可选值 |
|---|---|
| 温度 | 0.3 严谨 / 0.7 平衡 / 1.0 标准 / 1.3 发散 |
| 思考强度 | 低 / 中 / 高 / 极高 / 服务商默认 |
| 深度思考 | 开 / 关 |
| 上下文条数 | 最近 10 / 20 / 30 / 50 / 不限 |

### 13.9 17 个服务商预设

DeepSeek 深度求索 · 小米 MiMo · OpenAI · Kimi 月之暗面 · 智谱 GLM · 通义千问 DashScope · 豆包火山方舟 · 百度文心一言 · MiniMax · 硅基流动 SiliconFlow · OpenRouter 聚合 · 腾讯混元 · 阶跃星辰 StepFun · 百川智能 · 讯飞星火 · Ollama 本地 · 自定义 OpenAI 兼容

### 13.10 模型管理

- 模型别名（自定义显示名）
- 隐藏模型 / 恢复
- 自定义模型（手动添加 id）
- 预设隐藏 / 恢复
- 一键恢复默认

---

## 十四、网关

把手机变成 OpenAI 兼容 API 服务器。

### 14.1 端点

```
POST /v1/chat/completions
POST /v1/responses
GET  /v1/models
```

### 14.2 鉴权

同时支持两种请求头：

```
Authorization: Bearer <token>
x-api-key: <token>
```

### 14.3 局域网访问

`LanRelay` 负责局域网转发，其他设备可用 `http://手机IP:端口/v1` 直接调用。

---

## 十五、界面细节清单

### 15.1 聊天页（`ChatActivity`，4,782 行）

- 顶部：模型选择、思考强度、工具权限胶囊
- 消息区：气泡、时间标签、思考折叠、工具时间线、交付卡片
- 底部：输入框（可多行）、附件按钮、发送按钮
- 径向附件菜单：＋ 旋转 45° 展开三格面板
- 右侧：会话列表抽屉
- 上下文环：三段变色预警

### 15.2 消息气泡

- 用户消息：右对齐、`primaryContainer` 粉底、右下角小圆角
- 助手消息：左对齐、透明底、直接排版
- 时间标签：与上条相距超 5 分钟才插一条，居中
- 时间标签**自己带居中 LayoutParams**，不改 row 的 gravity

> 代码注释里专门记了这个坑：一旦把 row 的 gravity 改成 START，用户消息的气泡也会跟着跑到左边。

### 15.3 设置页（5 个入口）

| 页面 | 文件 | 行数 |
|---|---|---|
| API 设置 | `ApiSettingsActivity` | 1,597 |
| 渠道接入 | `ChannelActivity` | 912 |
| 外观 | `AppearanceActivity` | 1,080 |
| 数据 | `DataActivity` | 896 |
| 显示 | `DisplayActivity` | — |
| 模型参数 | `ModelParamsActivity` | — |
| 组合套餐 | `ComboActivity` | 598 |
| 网关 | `GatewayActivity` | — |

### 15.4 折叠组与抽屉

- `CollapsibleGroup`：分组折叠，带高度动画
- `WeilianSheetDialog`（595 行）：底部抽屉，28dp 顶角圆角
- `WeilianToast`：自绘 toast，带入场动画
- `DragScrollbar`：自绘可拖拽滚动条

### 15.5 教程与引导

- `TutorialActivity`（19,917 字节）：首次启动分步引导
- 必须勾选同意协议才能进入
- 关于页、协议页、更新日志页、帮助页

---

## 十六、已知缺口

| 项 | 说明 |
|---|---|
| TTS 需联网 | 走各家语音 API，不是本地引擎 |
| Python 要单独下载 | 首次用 `run_script` 会提示，约 60~80MB |
| `MANAGE_EXTERNAL_STORAGE` | 为读写工作区文件，部分应用商店不接受此权限 |
| 版本号与 SDK 不符 | 需求写「Android 7.1」，实际 `minSdk 26`（Android 8.0）；要支持 7.1 需改代码并重测 |
| 渠道非官方 | 12 个里多数未获官方授权，账号风险由使用者承担（应用内有明确告知） |

---

## 附录：关键文件索引

| 领域 | 文件 | 行数 |
|---|---|---:|
| 聊天主界面 | `ui/chat/ChatActivity.kt` | 4,782 |
| 消息气泡构建 | `ui/chat/MessageBubbleBuilder.kt` | 1,453 |
| 会话列表 | `ui/chat/ConversationListActivity.kt` | 1,440 |
| 渠道定义 | `core/auth/Channels.kt` | 1,188 |
| 渠道登录 | `core/auth/ChannelLogin.kt` | 1,168 |
| 渠道登录（续） | `core/auth/ChannelLogin2.kt` | 829 |
| HTTP 客户端 | `core/api/ApiClient.kt` | 720 |
| 工具执行 | `core/agent/ToolExecutor.kt` | 859 |
| Python 运行时 | `core/agent/PythonRuntime.kt` | 702 |
| Markdown 渲染 | `core/md/MarkdownRenderer.kt` | 784 |
| 增量渲染 | `core/md/IncrementalMarkdown.kt` | 586 |
| LaTeX 解析 | `core/md/LatexParser.kt` | 604 |
| LaTeX 绘制 | `core/md/LatexRenderer.kt` | 766 |
| 设计令牌 | `ui/design/WeilianTokens.kt` | — |
| 动效 | `ui/design/WeilianMotion.kt` | 196 |
| OOXML 生成 | `core/doc/OoxmlWriter.kt` | — |
| OpenAI 网关 | `core/gateway/OpenAiGateway.kt` | 764 |
| 设置存储 | `core/store/SettingsStore.kt` | 582 |
| 背景管理 | `core/store/BackgroundStore.kt` | — |
| 二维码 | `core/auth/QrEncoder.kt` | 569 |

---

*本文档由代码实测生成，行数为 `wc -l` 实际统计。*
