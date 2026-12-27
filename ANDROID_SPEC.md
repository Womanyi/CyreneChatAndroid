# Chat With Cyrene · 安卓版复刻规格书

> **本文档的目标**：只凭这一份文件，能完整复刻出功能、外观、动效一致的安卓应用。
>
> 版本基线 `14.7.2`（versionCode 123）
> 包名 `com.deepseek.cyrene` · namespace `chat.api.manyi.com`
> 规模 143 个 Kotlin 文件 / 约 56,000 行
> 作者 ManYi（LuLu） · womanyi2023@outlook.com

---

## 目录

**第一部分 · 工程与架构**
1. [技术栈与构建配置](#1-技术栈与构建配置)
2. [包结构与模块职责](#2-包结构与模块职责)
3. [代码规模实测](#3-代码规模实测)

**第二部分 · 设计系统（复刻外观的核心）**
4. [设计令牌总览](#4-设计令牌总览)
5. [完整色彩系统](#5-完整色彩系统)
6. [主题色推导算法](#6-主题色推导算法)
7. [形状 · 间距 · 字号 · 行高](#7-形状---间距---字号---行高)
8. [背景系统](#8-背景系统)
9. [字体系统](#9-字体系统)
10. [主题切换与跨页生效机制](#10-主题切换与跨页生效机制)

**第三部分 · 动效系统**
11. [动效令牌](#11-动效令牌)
12. [动画原语（11 个）](#12-动画原语11-个)
13. [分场景动效清单](#13-分场景动效清单)
14. [动效设计的三个原则](#14-动效设计的三个原则)

**第四部分 · 界面外观规格**
15. [聊天页布局](#15-聊天页布局)
16. [顶栏](#16-顶栏)
17. [输入区与工具行](#17-输入区与工具行)
18. [消息气泡](#18-消息气泡)
19. [思考过程块](#19-思考过程块)
20. [工具时间线](#20-工具时间线)
21. [交付卡片与来源行](#21-交付卡片与来源行)
22. [上下文环](#22-上下文环)
23. [会话列表页](#23-会话列表页)
24. [设置页群](#24-设置页群)

**第五部分 · 功能规格**
25. [对话核心](#25-对话核心)
26. [流式增量渲染](#26-流式增量渲染)
27. [Markdown 渲染](#27-markdown-渲染)
28. [LaTeX 公式渲染](#28-latex-公式渲染)
29. [模型接入（12 渠道）](#29-模型接入12-渠道)
30. [AI 工具集（19 个）](#30-ai-工具集19-个)
31. [文档读写](#31-文档读写)
32. [语音](#32-语音)
33. [会话与数据](#33-会话与数据)
34. [网关](#34-网关)

**附录**
35. [复刻检查清单](#35-复刻检查清单)
36. [已知缺口](#36-已知缺口)

---

# 第一部分 · 工程与架构

## 1. 技术栈与构建配置

| 项 | 值 |
|---|---|
| 语言 | Kotlin |
| minSdk | 26（Android 8.0） |
| targetSdk / compileSdk | 34 |
| AGP | 8.5.2 |
| Kotlin | 1.9.24 |
| Gradle | 8.7 |
| 签名 | `cyrene.jks`，`CN=ManYi (LuLu), OU=Cyrene, O=ManYi, L=Beijing, ST=Beijing, C=CN` |
| UI 方案 | **纯代码构建视图（无 XML 布局）** |
| 依赖注入 | 无（单例 object + 构造传参） |
| 异步 | 线程 + Handler，无协程框架依赖 |

### 1.1 关键依赖

| 依赖 | 用途 |
|---|---|
| 自研 `OoxmlWriter` | docx / xlsx / pptx 生成（手写 OOXML，27,000 行级） |
| Apache POI 4.1.2 | **仅用于读取** doc/xls/ppt（写入全走自研） |
| 无 HTTP 库 | 直接用 `HttpURLConnection` |
| 无图片库 | 直接用 `BitmapFactory` + 自绘 `Drawable` |

> **为什么不用 POI 写**：POI 在 Android 上有依赖链长、方法数超限、启动慢三个问题。写入路径全部自己拼 XML，只保留读取用 POI。

### 1.2 权限清单

```xml
android.permission.INTERNET
android.permission.ACCESS_NETWORK_STATE
android.permission.READ_EXTERNAL_STORAGE
android.permission.WRITE_EXTERNAL_STORAGE
android.permission.MANAGE_EXTERNAL_STORAGE
android.permission.POST_NOTIFICATIONS
android.permission.VIBRATE
```

### 1.3 构建产物

```
output-m3/DeepSeekxCyrene-13.9.1-weilian.apk   ≈ 41.6 MB
```

构建命令：

```bash
gradle assembleRelease --no-daemon --console=plain
```

---

## 2. 包结构与模块职责

```
chat.api.manyi.com/
├── App.kt                    Application 入口
├── MainActivity.kt           启动路由（→ Tutorial 或 ConversationList）
│
├── core/
│   ├── agent/       (11 文件 / 3,372 行)   AI 工具集与执行
│   ├── api/         ( 3 文件 / 1,346 行)   HTTP 流式客户端 + TTS
│   ├── auth/        (29 文件 / 11,218 行)  12 渠道接入（最重）
│   ├── doc/         ( 3 文件 / 1,096 行)   文档读写
│   ├── export/      ( 4 文件 / 1,289 行)   导入导出
│   ├── file/        ( 2 文件 /   293 行)   附件
│   ├── font/        ( 2 文件 /   337 行)   字体注入
│   ├── gateway/     ( 4 文件 / 1,405 行)   OpenAI 兼容网关
│   ├── md/          ( 8 文件 / 3,395 行)   Markdown + LaTeX
│   ├── memory/      ( 1 文件 /   167 行)   长期记忆
│   ├── model/       ( 7 文件 / 1,732 行)   数据模型与预设
│   ├── search/      ( 2 文件 /   393 行)   联网搜索
│   ├── security/    ( 1 文件 /   121 行)   密钥保管
│   ├── storage/     ( 1 文件 /   133 行)   存储权限
│   ├── store/       ( 8 文件 / 2,281 行)   持久化
│   ├── voice/       ( 1 文件 /   253 行)   语音输出
│   ├── workspace/   ( 2 文件 /   566 行)   工作区文件系统
│   └── LogExport.kt
│
├── ui/
│   ├── chat/        (10 文件 / 9,988 行)   聊天页与相关组件
│   ├── design/      (13 文件 / 3,386 行)   设计系统
│   │   └── component/                     通用控件
│   ├── info/        ( 5 文件 / 4,073 行)   关于 / 教程 / 更新日志
│   ├── settings/    (17 文件 / 10,176 行)  设置页群
│   └── widget/      ( 4 文件 /   578 行)   自绘控件
```

---

## 3. 代码规模实测

### 3.1 按目录

| 目录 | 文件数 | 行数 |
|---|---:|---:|
| `core/auth` | 29 | 11,218 |
| `ui/settings` | 17 | 10,176 |
| `ui/chat` | 10 | 9,988 |
| `ui/info` | 5 | 4,073 |
| `core/md` | 8 | 3,395 |
| `ui/design` | 13 | 3,386 |
| `core/agent` | 11 | 3,372 |
| `core/store` | 8 | 2,281 |
| `core/model` | 7 | 1,732 |
| `core/gateway` | 4 | 1,405 |
| `core/api` | 3 | 1,346 |
| `core/export` | 4 | 1,289 |
| `core/doc` | 3 | 1,096 |
| `ui/widget` | 4 | 578 |
| `core/workspace` | 2 | 566 |
| `core/search` | 2 | 393 |
| `core/font` | 2 | 337 |
| `core/file` | 2 | 293 |
| `core/voice` | 1 | 253 |
| `core/memory` | 1 | 167 |
| `core/storage` | 1 | 133 |
| `core/security` | 1 | 121 |
| **合计** | **141** | **57,999** |

### 3.2 单文件 Top 20

| 文件 | 行数 |
|---|---:|
| `ui/chat/ChatActivity.kt` | 4,782 |
| `ui/info/ChangelogActivity.kt` | 2,914 |
| `ui/settings/ApiSettingsActivity.kt` | 1,597 |
| `ui/chat/MessageBubbleBuilder.kt` | 1,453 |
| `ui/chat/ConversationListActivity.kt` | 1,440 |
| `core/auth/Channels.kt` | 1,188 |
| `core/auth/ChannelLogin.kt` | 1,168 |
| `ui/settings/AppearanceActivity.kt` | 1,080 |
| `ui/settings/ChannelActivity.kt` | 912 |
| `ui/settings/DataActivity.kt` | 896 |
| `core/auth/ChannelClient.kt` | 890 |
| `core/agent/ToolExecutor.kt` | 859 |
| `core/auth/ChannelLogin2.kt` | 829 |
| `core/md/MarkdownRenderer.kt` | 784 |
| `core/md/LatexRenderer.kt` | 766 |
| `core/gateway/OpenAiGateway.kt` | 764 |
| `core/api/ApiClient.kt` | 720 |
| `ui/settings/ModelSheet.kt` | 705 |
| `core/agent/PythonRuntime.kt` | 702 |
| `ui/settings/SettingsActivity.kt` | 698 |

---

# 第二部分 · 设计系统

## 4. 设计令牌总览

全部令牌在 `ui/design/WeilianTokens.kt`（13,166 字节）。

**铁律**：任何 View 的底色/字色都必须从 `WeilianTokens.Colors` 取。
**禁止**写死颜色，**禁止**引用 `@color/weilian_*` 这类编译期常量
（它们不随运行时主题变化，是「切深色后部分控件仍是亮色」的根源）。

### 4.1 令牌分层

```
WeilianTokens
├── Colors         32 个颜色字段，Light / Dark 两套
├── Shape          6 档圆角
├── Space          7 档间距 + 6 个语义间距
├── Type           8 档 UI 字号 + 6 档 Markdown 字号 + 3 个行高
└── Motion         3 档时长 + 2 条曲线 + 4 个专用常量
```

### 4.2 扩展函数

```kotlin
// dp → px
fun Context.dp(v: Int): Int
fun Context.dpF(v: Float): Float

// 颜色透明度调整
fun Int.alpha(a: Float): Int
```

`alpha()` 的实现：保留原 alpha 并相乘，不是直接替换。

```kotlin
fun Int.alpha(a: Float): Int {
    val na = (Color.alpha(this) * a).toInt().coerceIn(0, 255)
    return Color.argb(na, Color.red(this), Color.green(this), Color.blue(this))
}
```

---

## 5. 完整色彩系统

### 5.1 浅色 · 昔涟（Dawn）

| 字段 | 十六进制 | 用途 |
|---|---|---|
| `primary` | `#E8A0BF` | 主色：按钮底、激活态底、用户气泡底 |
| `onPrimary` | `#3D1226` | 主色底上的字 |
| `primaryContainer` | `#FFD9E7` | 主色浅容器 |
| `onPrimaryContainer` | `#3D1226` | — |
| `secondary` | `#C4788F` | 次要色 |
| `onSecondary` | `#FFFFFF` | — |
| `secondaryContainer` | `#FFE3EC` | — |
| `onSecondaryContainer` | `#3D1226` | — |
| `tertiary` | `#B892C8` | 第三色（紫调） |
| `onTertiary` | `#2E1638` | — |
| `tertiaryContainer` | `#F2DFF8` | — |
| `onTertiaryContainer` | `#2E1638` | — |
| `background` | `#FFF8FA` | 页面底 |
| `onBackground` | `#241A1E` | — |
| `surface` | `#FFF8FA` | 表面 |
| `onSurface` | `#241A1E` | **正文主色** |
| `surfaceVariant` | `#F0DEE4` | — |
| `onSurfaceVariant` | `#473A40` | **次要文字** |
| `surfaceContainer` | `#FCEEF3` | 卡片底 |
| `surfaceContainerHigh` | `#F6E4EA` | 高一级卡片 |
| `outline` | `#8C737B` | 描边 |
| `outlineVariant` | `#E4CDD5` | 弱描边 |
| `error` | `#BA1A1A` | 错误 |
| `onError` | `#FFFFFF` | — |
| `errorContainer` | `#FFDAD6` | 错误容器 |
| `success` | `#4C8C6A` | 成功 |
| `warning` | `#C77B32` | 警告 |
| `ripple` | `#33E8A0BF` | 水波纹（20% 透明） |
| `glow` | `#4DE8A0BF` | 光晕（30% 透明） |
| `codeBg` | `#F7E8EE` | 代码块底（对比度 ≈ 9:1） |
| `codeOn` | `#3D1226` | 代码字 |
| `codeHeader` | `#F0DCE4` | 代码块语言栏底 |
| `reasonBg` | `#FBEEF3` | 思考块底 |
| `reasonOn` | `#6B4A55` | 思考块字 |

### 5.2 深色 · 夜汐（Night Tide）

| 字段 | 十六进制 |
|---|---|
| `primary` | `#FFB0CE` |
| `onPrimary` | `#571D37` |
| `primaryContainer` | `#72334B` |
| `onPrimaryContainer` | `#FFD9E7` |
| `secondary` | `#E5B3C2` |
| `onSecondary` | `#44252F` |
| `secondaryContainer` | `#5C3B46` |
| `onSecondaryContainer` | `#FFD9E4` |
| `tertiary` | `#D7BDE4` |
| `onTertiary` | `#3B2848` |
| `tertiaryContainer` | `#533E60` |
| `onTertiaryContainer` | `#F2DFF8` |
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
| `onError` | `#690005` |
| `errorContainer` | `#93000A` |
| `success` | `#7FB894` |
| `warning` | `#E0A874` |
| `ripple` | `#40FFB0CE` |
| `glow` | `#66FFB0CE` |
| `codeBg` | `#20171A`（对比度 ≈ 11:1） |
| `codeOn` | `#EBD8DF` |
| `codeHeader` | `#2B1F23` |
| `reasonBg` | `#241A1E` |
| `reasonOn` | `#C4B0B6` |

### 5.3 两处必须记住的对比度教训

**① 代码块配色必须独立成对**

早期内联代码借用 `surfaceContainer + primary`。深色主题下这两色明度接近，
出现「粉底粉字」几乎不可读。所以 `codeBg` / `codeOn` 单独定义，
保证对比度 ≥ 4.5:1，且**绝不借用 primary 当字色**。

**② 浅色下次要文字从 `#524349` 加深到 `#473A40`**

叠在粉色壁纸或浅色容器上时，`#524349` 对比勉强，实测工具行文字发虚。
加深后对比度足够。

---

## 6. 主题色推导算法

用户可选 8 种内置主题色或输入任意 `#RRGGBB`。实现不是换几个颜色，
而是**由种子色推导整套配色**。

### 6.1 内置种子色

| id | 名称 | 种子值 |
|---|---|---|
| `blue` | 蓝 | `#4C6EF5` |
| `cyan` | 青 | `#22B8CF` |
| `purple` | 紫 | `#9C36B5` |
| `red` | 红 | `#E03131` |
| `orange` | 橙 | `#F76707` |
| `pink` | 粉（默认） | `#E8A0BF` |
| `gray` | 灰 | `#868E96` |
| `teal` | 墨绿 | `#0CA678` |

`default` / 空串 → 直接用 Light/Dark 基色，不做推导。

### 6.2 混色函数

```kotlin
fun blend(c: Int, with: Int, ratio: Float): Int {
    val r = ((c shr 16 and 0xFF) * (1 - ratio) + (with shr 16 and 0xFF) * ratio).toInt()
    val g = ((c shr 8 and 0xFF) * (1 - ratio) + (with shr 8 and 0xFF) * ratio).toInt()
    val b = ((c and 0xFF) * (1 - ratio) + (with and 0xFF) * ratio).toInt()
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}
```

线性 RGB 插值，不转 HSL。

### 6.3 推导表（复刻必须逐项一致）

**深色模式**

| 字段 | 公式 |
|---|---|
| `primary` | `blend(seed, white, 0.25)` |
| `onPrimary` | `blend(seed, black, 0.75)` |
| `primaryContainer` | `blend(seed, black, 0.55)` |
| `onPrimaryContainer` | `blend(seed, white, 0.85)` |
| `secondary` | `blend(seed, white, 0.45)` |
| `secondaryContainer` | `blend(seed, black, 0.45)` |
| `onSecondaryContainer` | `blend(seed, white, 0.85)` |
| `ripple` | `blend(seed, black, 0.75)` |
| `codeBg` | `blend(seed, black, 0.90)` |
| `codeOn` | `blend(seed, white, 0.88)` |
| `codeHeader` | `blend(seed, black, 0.84)` |
| `reasonBg` | `blend(seed, black, 0.88)` |
| `reasonOn` | `blend(seed, white, 0.62)` |

**浅色模式**

| 字段 | 公式 |
|---|---|
| `primary` | `seed` |
| `onPrimary` | `white` |
| `primaryContainer` | `blend(seed, white, 0.82)` |
| `onPrimaryContainer` | `blend(seed, black, 0.72)` |
| `secondary` | `blend(seed, black, 0.18)` |
| `secondaryContainer` | `blend(seed, white, 0.80)` |
| `onSecondaryContainer` | `blend(seed, black, 0.70)` |
| `ripple` | `blend(seed, white, 0.75)` |
| `codeBg` | `blend(seed, white, 0.92)` |
| `codeOn` | `blend(seed, black, 0.80)` |
| `codeHeader` | `blend(seed, white, 0.86)` |
| `reasonBg` | `blend(seed, white, 0.94)` |
| `reasonOn` | `blend(seed, black, 0.48)` |

**未列出的字段**（`background` / `surface` / `outline` / `error` / `success` /
`warning` / `tertiary` 等）**保持基色不变** —— 主题色只影响强调色系，
不改中性色与状态色。

### 6.4 设计意图

代码块配色跟种子色走，但**始终保持方向**：
深色模式永远「暗底亮字」，浅色模式永远「亮底暗字」。
且与底色拉开足够明度差（0.90 / 0.92 的混合比例就是为了这个）。

这样换任何主题色都不会退化成「粉底粉字」。

---

## 7. 形状 · 间距 · 字号 · 行高

### 7.1 形状（6 档，禁止字面量）

| 令牌 | 值 | 用途 |
|---|---|---|
| `Shape.XS` | 8dp | 小角标、徽标、缩略图 |
| `Shape.SM` | 12dp | 输入框、小卡片、代码块 |
| `Shape.MD` | 16dp | 常规卡片、气泡 |
| `Shape.LG` | 20dp | 大卡片、面板 |
| `Shape.XL` | 28dp | 底部抽屉顶角、弹窗 |
| `Shape.FULL` | 999dp | 药丸按钮、圆形按钮、头像 |

辅助函数（旧代码迁移用）：

```kotlin
fun nearest(radiusDp: Float): Float = when {
    radiusDp <= 10f -> XS      //  8
    radiusDp <= 14f -> SM      // 12
    radiusDp <= 18f -> MD      // 16
    radiusDp <= 24f -> LG      // 20
    radiusDp <= 40f -> XL      // 28
    else -> FULL               // 999
}
```

### 7.2 间距

**基础刻度**

| 令牌 | 值 |
|---|---|
| `Space.XS` | 4dp |
| `Space.S` | 8dp |
| `Space.M` | 12dp |
| `Space.L` | 16dp |
| `Space.XL` | 20dp |
| `Space.XXL` | 24dp |
| `Space.XXXL` | 32dp |

**语义间距**

| 令牌 | 值 | 用途 |
|---|---|---|
| `PAGE_H` | 16dp | 一级页左右留白 |
| `PAGE_SECTION` | 28dp | 区块标题与上一块的距离 |
| `SECTION_GAP` | 10dp | 区块标题与卡片之间 |
| `CARD_GAP` | 14dp | 卡片之间 |
| `ROW_GAP` | 16dp | 同一卡片内两行之间 |
| `CARD_PAD_H` | 16dp | 卡片内边距（横） |
| `CARD_PAD_V` | 14dp | 卡片内边距（纵） |

> **为什么单独定义语义间距**：一级设置页早期偏挤。用 `PAGE_SECTION`
> 作为区块标题上间距、`ROW_GAP` 作为行间距之后，透气感才出来。

### 7.3 字号

**UI 字号（8 档）**

| 令牌 | 值 |
|---|---|
| `Type.CAPTION` | 11sp |
| `Type.LABEL` | 12sp |
| `Type.BODY_SMALL` | 13sp |
| `Type.BODY` | 14sp |
| `Type.BODY_LARGE` | 16sp |
| `Type.TITLE` | 20sp |
| `Type.HEADLINE` | 24sp |
| `Type.DISPLAY` | 28sp |

**Markdown 标题字号（6 档）**

| 令牌 | 值 |
|---|---|
| `MD_H1` | 26sp |
| `MD_H2` | 22sp |
| `MD_H3` | 19sp |
| `MD_H4` | 17sp |
| `MD_H5` | 15.5sp |
| `MD_H6` | 14.5sp |

> 早期 H1/H2/H3 只比正文大一档，和正文拉不开层次。加大到 26/22/19
> 并配套行距后才成型。

### 7.4 行高

| 令牌 | 倍率 | 用途 |
|---|---|---|
| `LINE_BODY` | 1.6 | 正文 |
| `LINE_HEADING` | 1.35 | 标题 |
| `LINE_CODE` | 1.45 | 代码 |

使用方式：`TextView.setLineSpacing(0f, WeilianTokens.Type.LINE_BODY)`

---

## 8. 背景系统

### 8.1 四种来源（显式互斥）

```kotlin
enum class Source { THEME, COLOR, BUILTIN, CUSTOM }
```

| 来源 | 说明 |
|---|---|
| `THEME` | 跟随主题背景色 |
| `COLOR` | 内置纯色渐变（垂直） |
| `BUILTIN` | 内置壁纸 |
| `CUSTOM` | 用户导入的本地图片 |

**关键设计**：来源是**显式且互斥**的，选什么就是什么，不再层层 fallback。

> **旧逻辑的坑**：原来四种配置可以同时存在，按优先级遮蔽。
> 用户先选壁纸、再导入自定义图片时，图片永远不显示（壁纸优先级更高），
> 看起来就是「自定义壁纸用不了」。

### 8.2 双 Slot

主界面与聊天页可以使用**不同背景**：

```kotlin
enum class Slot { HOME, CHAT }
```

两者各自读取属于自己的壁纸、配色、图片与模糊参数。

### 8.3 内置配色预设（7 个）

| id | 名称 | 渐变起 | 渐变止 |
|---|---|---|---|
| `theme` | 跟随主题 | — | — |
| `dawn` | 昔涟晨曦 | `#FFE9F2` | `#FFD3E4` |
| `night` | 夜汐 | `#2A1F23` | `#1A1114` |
| `starry` | 星落 | `#1E1B33` | `#322A4D` |
| `mint` | 薄荷 | `#E3F5EC` | `#CDEBDF` |
| `sand` | 暖沙 | `#F5EDE3` | `#EADCCB` |
| `ink` | 墨色 | `#2B2B2B` | `#171717` |

**深色模式下的对应值**（`DARK_PRESETS`）

| id | 起 | 止 |
|---|---|---|
| `dawn` | `#2A1F23` | `#1A1114` |
| `night` | `#1A1114` | `#120B0E` |
| `starry` | `#141228` | `#0D0B1A` |
| `mint` | `#16241F` | `#0E1714` |
| `sand` | `#241F1A` | `#1A1512` |
| `ink` | `#171717` | `#0D0D0D` |

渐变方向固定 `TOP_BOTTOM`。

### 8.4 内置壁纸（15 张）

`assets/cyrene_bg/` 下的实际文件名：

| id | 名称 | 文件名 |
|---|---|---|
| `default` | 昔涟 · 默认 | `default_cyrene.jpg` |
| `wallpaper` | 昔涟壁纸 | `gallery-wallpaper.jpg` |
| `artwork` | 官方插画 | `gallery-artwork.jpg` |
| `halfbody` | 半身立绘 | `gallery-halfbody.jpg` |
| `chibi` | Q 版 | `gallery-chibi.jpg` |
| `night` | 夜色 | `gallery-night.jpg` |
| `ripples` | 涟漪 | `gallery-ripples.jpg` |
| `chrysos` | 金穗 | `gallery-chrysos.jpg` |
| `wheatfield` | 麦田 | `gallery-wheatfield.jpg` |
| `festive` | 节日 | `gallery-festive.jpg` |
| `christmas` | 圣诞 | `gallery-christmas.jpg` |
| `valentine` | 情人节 | `gallery-valentine.jpg` |
| `odyssey` | 旅途 | `gallery-odyssey.jpg` |
| `lcstory` | 同人故事 | `gallery-lc-story.jpg` |
| `lcthislove` | 此爱 | `gallery-lc-thislove.jpg` |

常量：`DEFAULT_WALLPAPER_ID = "default"`，`ASSET_PREFIX = "cyrene_bg/"`

> **踩过的坑**：这里曾写成 `default.jpg` / `flower.jpg` / `star.jpg`，
> 而资源实际叫 `default_cyrene.jpg` / `gallery-*.jpg`，
> 导致 `loadBuiltinBitmap` 全部返回 null，缩略图一片空白。

### 8.5 自定义图片参数

```kotlin
data class ChatBackground(
    val uri: String = "",
    val blur: Int = 0,        // 0-100
    val dim: Int = 0,         // 0-100
    val fit: Int = 0,
    val scale: Float = 1f,    // 0.5 ~ 2.0
    val offsetX: Int = 0,     // -100 ~ 100
    val offsetY: Int = 0,     // -100 ~ 100
)
```

### 8.6 CoverDrawable —— 等距铺满算法（复刻要点）

`BitmapDrawable` 默认把图拉伸到容器尺寸，竖图放进横屏会严重变形。
必须自绘：

```kotlin
override fun draw(canvas: Canvas) {
    val vw = bounds.width().toFloat()
    val vh = bounds.height().toFloat()

    // ① 短边等比：取两个方向缩放比的较大值
    val baseScale = maxOf(vw / bmp.width, vh / bmp.height)
    // ② 叠加用户缩放
    val scale = baseScale * cfg.scale.coerceIn(0.5f, 2f)
    val dw = bmp.width * scale
    val dh = bmp.height * scale

    // ③ 偏移：offsetX/Y 归一化到 -0.5 ~ +0.5 的额外位移
    val extraX = (dw - vw) * (cfg.offsetX / 200f)
    val extraY = (dh - vh) * (cfg.offsetY / 200f)

    // ④ 水平居中 + 偏移；垂直方向优先对齐顶部（人像的脸在上面）
    val left = bounds.left + (vw - dw) / 2f + extraX
    val top = bounds.top + extraY

    canvas.save()
    canvas.clipRect(bounds)
    canvas.drawBitmap(bmp, null, RectF(left, top, left + dw, top + dh), paint)
    canvas.restore()
}
```

Paint 配置：`isFilterBitmap = true`、`isAntiAlias = true`、`isDither = true`

### 8.7 蒙层（veil）—— 保证文字可读

壁纸是彩色插画，正文直接压上去读不清。所以叠一层足够强的基线蒙层：

```kotlin
private fun veil(dark: Boolean, dim: Int): Drawable {
    val ratio = (dim.coerceIn(0, 100) / 100f) * 0.45f
    val base = if (dark) 0.45f else 0.35f          // 基线
    val alpha = ((base + ratio).coerceIn(0f, 0.95f) * 255).toInt()
    val color = if (dark) Color.BLACK else Color.WHITE
    return GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        this.alpha = alpha
    }
}
```

| 场景 | 基线 alpha | 公式 |
|---|---|---|
| 深色 | 黑 45% + 浓度 × 45% | `(0.45 + dim/100 × 0.45) × 255` |
| 浅色 | 白 35% + 浓度 × 45% | `(0.35 + dim/100 × 0.45) × 255` |

上限 `0.95`。浓度滑块为 0 时也能保证基本可读。

组合方式：`LayerDrawable(arrayOf(CoverDrawable, veil))`

### 8.8 应用到容器

```kotlin
fun apply(activity: Activity, target: LinearLayout, slot: Slot = Slot.CHAT): Boolean
```

返回值：
- `true` → 套用了壁纸或图片（已加蒙层）
- `false` → 走了纯色/主题色

**所有分支都必须有安全回落**：资源缺失、图片被删、解码失败 → 回落主题背景色，
**绝不黑屏**。

---

## 9. 字体系统

### 9.1 内置字体

`assets/fonts/OPPOSans4.0.ttf`（22,741,096 字节 ≈ 22 MB）

### 9.2 用户导入

支持任意 `.ttf`，通过系统文件选择器导入，复制到应用私有目录。

字体标识用「路径 + 修改时间」判断，保证重新导入同名文件也能识别：

```kotlin
private fun fontSignature(): String = runCatching {
    val f = FontStore.fontFile(this)
    if (f.exists()) "${f.absolutePath}:${f.lastModified()}" else ""
}.getOrDefault("")
```

### 9.3 全局生效的双层机制（复刻要点）

只装 `LayoutInflater.Factory2` 是**不够的** —— 它拦不到「代码 new 出来的 TextView」。
而本应用大量视图是代码创建的，所以必须两层：

**第一层：Factory2 拦截 inflate 路径**

```kotlin
FontInjector.install(activity, typeface)
```

在 `setContentView` **之前**调用。

**第二层：OnGlobalLayoutListener 扫全树**

```kotlin
fun attachFontWatcher(root: View, tf: Typeface) {
    val vto = root.viewTreeObserver ?: return
    val tagKey = 0x7f0e0001              // 防重复挂载
    if (root.getTag(tagKey) == true) return
    root.setTag(tagKey, true)

    vto.addOnGlobalLayoutListener {
        runCatching {
            if (isFinishing || isDestroyed) return@runCatching
            FontInjector.applyTo(root, tf)   // 遍历树，补上仍是系统默认字体的 TextView
        }
    }
}
```

**为什么用 OnGlobalLayoutListener 而不是「构建完补一次」**：
流式渲染、列表刷新、弹层展开都会新增 TextView，
靠一次性补是补不全的 —— 这正是早期「字体不生效」的真正原因。

**不覆盖等宽字体**：只处理 `typeface` 仍是系统默认的节点，
代码块与公式的等宽字体必须保留。

### 9.4 字号与缩放

| 设置项 | 值域 | 默认 | 生效方式 |
|---|---|---|---|
| 正文字号 | 可调（sp） | 14 | `SettingsStore.fontSize` → `WeilianTheme.fontSize()` |
| 界面缩放 | 40% - 300% | 100% | 改 `densityDpi`，见下 |

**界面缩放的实现**（比手动缩放视图干净得多）：

```kotlin
override fun attachBaseContext(newBase: Context) {
    val scale = SettingsStore(newBase).uiScale
    super.attachBaseContext(applyScaleToContext(newBase, scale))
}

private fun applyScaleToContext(base: Context, scalePct: Int): Context {
    val scale = scalePct.coerceIn(40, 300) / 100f
    if (scale == 1f) return base
    return runCatching {
        val config = Configuration(base.resources.configuration)
        val baseDpi = config.densityDpi
        config.densityDpi = (baseDpi * scale).toInt()
        base.createConfigurationContext(config)
    }.getOrDefault(base)
}
```

改 `densityDpi` 后系统会按新密度重算所有 dp/sp，无需逐个视图处理。

---

## 10. 主题切换与跨页生效机制

### 10.1 三态模式

```kotlin
// SettingsStore.themeMode
// 1 = 浅色，2 = 深色，其它 = 跟随系统
fun isDark(context: Context): Boolean = when (store.themeMode) {
    1 -> false
    2 -> true
    else -> resources.configuration.uiMode and UI_MODE_NIGHT_MASK == UI_MODE_NIGHT_YES
}
```

### 10.2 纯运行时套色

**不调用** `AppCompatDelegate.setDefaultNightMode`，
**不依赖** `values-night` 资源，所有颜色运行时从 `colors` 取。

两条纪律：
1. 任何颜色都从 `WeilianTokens.Colors` 取，不写死、不引 `@color/weilian_*`
2. Activity 窗口底色必须在 `onCreate` 里运行时覆盖

### 10.3 窗口底色（防闪白）

```kotlin
fun applyWindowColors(activity: Activity) {
    val colors = colors(activity)
    activity.window?.setBackgroundDrawable(ColorDrawable(colors.background))
}
```

不调用的话：切深色时 manifest 的 `windowBackground`（亮色）会先闪一下，
且对话框、Toast、下拉刷新等 Window 自绘区域仍是亮色。

### 10.4 系统栏

目标：状态栏与导航栏**透明**，图标明暗跟随主题。

```kotlin
window.statusBarColor = Color.TRANSPARENT
window.navigationBarColor = Color.TRANSPARENT

val ctl = WindowCompat.getInsetsController(window, decor)
ctl.isAppearanceLightStatusBars = !dark
ctl.isAppearanceLightNavigationBars = !dark
```

> **不能直接用 `window.insetsController`**：在 `onCreate` 早期 decorView 尚未挂载时，
> `PhoneWindow.getInsetsController()` 会对 null 的 `mDecor` 解引用抛 NPE
> （MuMu 等模拟器上必现）。必须用 `WindowInsetsControllerCompat`，
> 它内部会先判断 decorView 是否存在。

### 10.5 跨页生效：全局版本戳

```kotlin
object WeilianTheme {
    @Volatile var themeStamp: Int = 0
        private set

    fun notifyChanged(context: Context?) { themeStamp++ }
    fun rememberStamp(): Int = themeStamp
    fun stampOutdated(builtWith: Int): Boolean = builtWith != themeStamp
}
```

**每个页面**：
- `onCreate` 记下 `builtWithStamp = WeilianTheme.rememberStamp()`
- `onResume` 检查 `stampOutdated(builtWithStamp)` → 是则 `recreate()`

> **为什么用版本戳而不是字符串签名**：早期是「字符串签名 + 单页 recreate」，
> 返回上一页时还是旧配色 —— 这正是「深浅色无法手动切换」的根因。

### 10.6 onResume 的四级检查顺序

```kotlin
override fun onResume() {
    // 1) 界面缩放变了 → 重建
    if (curScale != lastAppliedScale) { lastAppliedScale = curScale; recreate(); return }

    // 2) 自定义字体变了 → 重建
    if (sig != lastAppliedFont) { lastAppliedFont = sig; recreate(); return }

    // 3) 主题（深浅色 / 主题色）变了 → 重建
    if (WeilianTheme.stampOutdated(builtWithStamp)) {
        builtWithStamp = WeilianTheme.themeStamp; recreate(); return
    }

    // 4) 常规刷新：系统栏 + 窗口底色 + 字体补漏
    WeilianTheme.applyChrome(this)
    applyCustomFont()
}
```

顺序不能换：前三个是「需要重建」的，第四个是「就地刷新」的。

### 10.7 全页刷新

```kotlin
companion object {
    private val alive = Collections.newSetFromMap(WeakHashMap<ScaledActivity, Boolean>())

    fun refreshAll() {
        val snapshot = synchronized(alive) { alive.toList() }
        snapshot.forEach { act ->
            runCatching {
                if (!act.isFinishing && !act.isDestroyed) act.recreate()
            }
        }
    }
}
```

用 `WeakHashMap` 持有，避免泄漏。`onCreate` 加入、`onDestroy` 移除。

---

# 第三部分 · 动效系统

## 11. 动效令牌

全部在 `ui/design/WeilianTokens.kt` 的 `object Motion` 与 `ui/design/WeilianMotion.kt`。

### 11.1 时长（收敛成三档）

| 令牌 | 值 | 用途 |
|---|---|---|
| `Motion.FAST` | 120ms | 即时反馈：按下缩放、开关切换 |
| `Motion.NORMAL` | 220ms | 常规过渡：淡入淡出、位移 |
| `Motion.SLOW` | 320ms | 大面板：抽屉、页面切换 |

**专用常量**

| 令牌 | 值 | 用途 |
|---|---|---|
| `RIPPLE_MS` | 600ms | 水波纹扩散 |
| `BREATH_MS` | 1000ms | 呼吸循环周期 |
| `TRANSITION_MS` | 220ms | 等同 NORMAL |
| `STAGGER_MS` | 60ms | 列表错峰基准 |
| `STREAM_THROTTLE_MS` | 60ms | 流式渲染节流（约 60fps） |

> **为什么要收敛**：早期各处 `animate()` 时长 70/120/140/180/220ms 混用，
> 观感零散。收敛成三档 + 一条曲线后整体感才成立。

### 11.2 曲线（两条）

| 函数 | 返回 | 用途 |
|---|---|---|
| `Motion.ease(context)` | `PathInterpolator(0.2f, 0f, 0f, 1f)` | 通用缓动（Material 3 柔滑曲线） |
| `Motion.spring()` | `OvershootInterpolator(1.6f)` | 回弹（按下恢复） |

**注意**：`WeilianMotion` 内部还有几处用了 `DecelerateInterpolator`（系统默认减速曲线）
和 `OvershootInterpolator(1.2f)` / `OvershootInterpolator(2f)`。
复刻时必须按每个原语的**实际参数**来，不能统一换成 `ease()`。

---

## 12. 动画原语（11 个）

全部在 `ui/design/WeilianMotion.kt`（196 行）。

### 12.1 `enterUp` —— 消息/列表行入场

```kotlin
fun enterUp(view: View, delay: Long = 0L) {
    view.alpha = 0f
    view.translationY = view.context.dp(12).toFloat()
    view.animate()
        .alpha(1f)
        .translationY(0f)
        .setStartDelay(delay)
        .setDuration(250)                    // MEDIUM
        .setInterpolator(DecelerateInterpolator())
        .start()
}
```

| 参数 | 值 |
|---|---|
| 位移 | 12dp（从下方） |
| 时长 | 250ms |
| 曲线 | `DecelerateInterpolator()` |
| 延迟 | 可传 |

用途：消息入场、会话列表行。

### 12.2 `fadeInBlock` —— 流式块入场（13.7 新增）

```kotlin
fun fadeInBlock(view: View, duration: Long = 200L, translateDp: Int = 4) {
    view.alpha = 0f
    view.translationY = view.context.dp(translateDp).toFloat()
    view.animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(duration)
        .setInterpolator(DecelerateInterpolator())
        .start()
}
```

| 参数 | 值 |
|---|---|
| 位移 | **4dp**（默认，可传） |
| 时长 | **200ms**（默认，可传） |
| 曲线 | `DecelerateInterpolator()` |

**比 `enterUp` 更克制**的三个原因（这一段是设计决策，复刻时不要简化）：

1. **流式输出会连续出现很多块**。动作太大反而显得吵 ——
   位移只有 4dp（`enterUp` 是 12dp），时长 200ms（`enterUp` 是 250ms）。
2. **只用 `alpha` / `translationY` 两个渲染变换，不触发 layout**。
   所以不会把刚修好的流式流畅度打回去。
3. 这是唯一一个**专门为流式设计**的入场动画。

### 12.3 `popIn` —— 气泡/卡片弹出

```kotlin
fun popIn(view: View, delay: Long = 0L) {
    view.alpha = 0f
    view.scaleX = 0.92f
    view.scaleY = 0.92f
    view.animate()
        .alpha(1f)
        .scaleX(1f)
        .scaleY(1f)
        .setStartDelay(delay)
        .setDuration(250)
        .setInterpolator(OvershootInterpolator(1.2f))
        .start()
}
```

| 参数 | 值 |
|---|---|
| 起始缩放 | 0.92 |
| 时长 | 250ms |
| 曲线 | `OvershootInterpolator(1.2f)` |

### 12.4 `pressBounce` —— 按压回弹（最常用）

```kotlin
fun pressBounce(view: View, onEnd: (() -> Unit)? = null) {
    val down = AnimatorSet().apply {
        playTogether(
            ObjectAnimator.ofFloat(view, View.SCALE_X, 1f, 0.90f),
            ObjectAnimator.ofFloat(view, View.SCALE_Y, 1f, 0.90f)
        )
        duration = 80
    }
    val up = AnimatorSet().apply {
        playTogether(
            ObjectAnimator.ofFloat(view, View.SCALE_X, 0.90f, 1f),
            ObjectAnimator.ofFloat(view, View.SCALE_Y, 0.90f, 1f)
        )
        duration = 160
        interpolator = OvershootInterpolator(2f)
    }
    val all = AnimatorSet().apply {
        playSequentially(down, up)
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { onEnd?.invoke() }
        })
        start()
    }
}
```

| 阶段 | 缩放 | 时长 | 曲线 |
|---|---|---|---|
| 按下 | 1 → 0.90 | **80ms** | 线性 |
| 弹起 | 0.90 → 1 | **160ms** | `OvershootInterpolator(2f)` |

**关键实现细节：先回调，后动画**

```kotlin
setOnClickListener { v ->
    onClick(v)          // 先执行逻辑
}
```

在 `iconChip` 里明确注释了原因：

> `pressBounce` 会给视图挂 AnimatorSet，若此时整行被重建，
> 动画仍在操作旧对象，看起来像「点了没反应」。
> 所以**先回调再播放动画**。

复刻时务必遵守这个顺序。

### 12.5 `breathe` —— 呼吸（生成中指示）

```kotlin
fun breathe(view: View): ValueAnimator {
    return ValueAnimator.ofFloat(1f, 0.55f, 1f).apply {
        duration = 1100
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { view.alpha = it.animatedValue as Float }
        start()
    }
}
```

| 参数 | 值 |
|---|---|
| alpha 轨迹 | 1 → 0.55 → 1 |
| 周期 | 1100ms |
| 重复 | 无限 |

### 12.6 `spin` —— 旋转（加载）

```kotlin
fun spin(view: View): ObjectAnimator {
    return ObjectAnimator.ofFloat(view, View.ROTATION, 0f, 360f).apply {
        duration = 900
        repeatCount = ObjectAnimator.INFINITE
        start()
    }
}
```

| 参数 | 值 |
|---|---|
| 角度 | 0° → 360° |
| 周期 | 900ms |
| 重复 | 无限 |

### 12.7 `expand` —— 展开（高度动画）

```kotlin
fun expand(view: View) {
    // 先测出目标高度
    view.measure(
        MeasureSpec.makeMeasureSpec(view.width, MeasureSpec.AT_MOST),
        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
    )
    val target = view.measuredHeight
    view.layoutParams.height = 0
    view.visibility = View.VISIBLE
    view.animate()
        .alpha(1f)
        .setDuration(250)
        .setUpdateListener { v ->
            val h = (target * v.animatedFraction).toInt()
            view.layoutParams.height = h
            view.requestLayout()
        }
        .start()
}
```

### 12.8 `collapse` —— 折叠

```kotlin
fun collapse(view: View, onEnd: (() -> Unit)? = null) {
    val start = view.height
    view.animate()
        .alpha(0f)
        .setDuration(150)
        .setUpdateListener { v ->
            val h = (start * (1f - v.animatedFraction)).toInt()
            view.layoutParams.height = h
            view.requestLayout()
        }
        .withEndAction {
            view.visibility = View.GONE
            view.alpha = 1f          // 复位，下次展开可见
            onEnd?.invoke()
        }
        .start()
}
```

| 操作 | 时长 | 结束态 |
|---|---|---|
| 展开 | 250ms | `height = target` |
| 折叠 | 150ms | `height = 0`、`visibility = GONE`、`alpha` 复位为 1 |

**注意**：折叠结束必须把 `alpha` 复位，否则第二次展开会是透明的。

### 12.9 `slideUp` —— 滑入（底栏面板）

```kotlin
fun slideUp(view: View) {
    view.translationY = view.context.dp(60).toFloat()
    view.alpha = 0f
    view.visibility = View.VISIBLE
    view.animate()
        .translationY(0f)
        .alpha(1f)
        .setDuration(250)
        .setInterpolator(DecelerateInterpolator())
        .start()
}
```

| 参数 | 值 |
|---|---|
| 起始位移 | 60dp（从下方） |
| 时长 | 250ms |
| 曲线 | `DecelerateInterpolator()` |

### 12.10 `slideDown` —— 滑出

```kotlin
fun slideDown(view: View, onEnd: (() -> Unit)? = null) {
    view.animate()
        .translationY(view.context.dp(60).toFloat())
        .alpha(0f)
        .setDuration(150)
        .withEndAction {
            view.visibility = View.GONE
            onEnd?.invoke()
        }
        .start()
}
```

| 参数 | 值 |
|---|---|
| 目标位移 | 60dp（向下） |
| 时长 | 150ms |

### 12.11 `countTo` —— 数值滚动

```kotlin
fun countTo(from: Int, to: Int, onUpdate: (Int) -> Unit): ValueAnimator {
    return ValueAnimator.ofInt(from, to).apply {
        duration = 400
        addUpdateListener { onUpdate(it.animatedValue as Int) }
        start()
    }
}
```

| 参数 | 值 |
|---|---|
| 时长 | 400ms |
| 用途 | token 计数滚动 |

---

## 13. 分场景动效清单

复刻时按下表逐项实现，不要遗漏。

| # | 场景 | 动画 | 实际参数 |
|---|---|---|---|
| 1 | 消息气泡入场 | `enterUp` | 12dp / 250ms / Decelerate |
| 2 | 流式新块入场 | `fadeInBlock` | 4dp / 200ms / Decelerate |
| 3 | 流式新段（变体） | `fadeInBlock` | **6dp** / 200ms |
| 4 | 会话列表行入场 | `enterUp` + 错峰 | `delay = idx × 35ms`，仅前 8 行 |
| 5 | 搜索栏出现 | `slideUp` | 60dp / 250ms |
| 6 | 径向附件菜单展开 | 自定义 | ＋ 旋转 45°（180ms）+ 面板淡入上移 12dp（180ms） |
| 7 | 径向菜单收回 | 自定义 | 面板淡出下移 10dp（**140ms**）+ ＋ 转回 0°（180ms） |
| 8 | 所有可点元素 | `pressBounce` | 1→0.90（80ms）+ 0.90→1（160ms, Overshoot 2） |
| 9 | 生成中指示 | `breathe` | alpha 1→0.55→1 / 1100ms / 无限 |
| 10 | 思考块展开/收起 | `chevron.animate().rotation()` | 0° ↔ 180° / `Motion.FAST`(120ms) |
| 11 | 工具时间线展开 | `pressBounce` | 同 #8 |
| 12 | 赞/踩点击后重建 | 就地重建，无动画 | 避免整页刷新 |

### 13.1 列表错峰入场（#4）

```kotlin
if (idx < 8 && !selectMode) WeilianMotion.enterUp(row, delay = idx * 35L)
```

**三个约束，缺一个观感就错**：

1. **只对前 8 行**做错峰。行数一多，后面的行要等很久才出现，反而显得慢。
2. **每行延迟 35ms**（不是 60ms 的 `STAGGER_MS`）。
3. **选择模式下关掉**，避免选中态被动画干扰。

### 13.2 径向附件菜单（#6 / #7）

`ui/chat/RadialAttachMenu.kt`（6,167 字节）。

**不是真正的圆形排布**，而是**贴在 ＋ 按钮上方的横排三格面板**：

```
        ┌─────┬─────┬─────┐
        │ 图片 │ 文件 │ 相机 │   ← 面板（淡入 + 上移 12dp）
        └─────┴─────┴─────┘
                 ▲
                [＋]            ← 锚点，旋转 45° 变成 ×
```

**展开**：

```kotlin
anchor.animate().rotation(45f).setDuration(180).start()   // ＋ → ×

p.visibility = View.VISIBLE
p.alpha = 0f
p.translationY = context.dp(12).toFloat()
p.animate().alpha(1f).translationY(0f).setDuration(180).start()
```

**收回**：

```kotlin
p.animate()
    .alpha(0f)
    .translationY(context.dp(10).toFloat())   // 注意是 10dp，不是 12dp
    .setDuration(140)                          // 比展开短
    .withEndAction {
        p.visibility = View.GONE
        anchor.animate().rotation(0f).setDuration(180).start()
    }
    .start()
```

**布局规格**：
- 定位：贴在 ＋ 上方，左右留 **16dp**
- 三格等宽（`weight = 1`）
- 格间距 **8dp**
- 需要先 `getLocationOnScreen` 拿到锚点在宿主中的坐标

**设计意图**：＋ 旋转 45° 变成 ×，给用户「再点一次可收起」的提示。

### 13.3 思考块展开（#10）

```kotlin
chevron.animate()
    .rotation(if (expanded) 0f else 180f)
    .setDuration(WeilianTokens.Motion.FAST.toLong())   // 120ms
    .start()
```

chevron 图标是 `ic_chevron_up`，**收起时旋转 180° 变成向下**，
展开时转回 0°（向上）。这个方向不能反。

---

## 14. 动效设计的三个原则

### 原则一：流式的动画必须比常规更克制

普通消息入场是 12dp / 250ms，流式块是 **4dp / 200ms**。

原因已在 12.2 说明 —— 流式连续出块，动作太大会显得吵。
这是整个动效体系里**唯一按场景分了两套参数**的地方。

### 原则二：只用渲染变换，不用 layout 变换

`fadeInBlock` 只用 `alpha` 和 `translationY`。

这两个属性由渲染层处理，**不触发 measure/layout**，
所以不会引起父容器重新布局、不会打断流式滚动位置。

对比 `expand` / `collapse` 用的是**高度动画**，每帧改 `layoutParams.height` 并
`requestLayout()` —— 这种只能用在偶尔触发的场景（折叠组、抽屉），
绝不能用在流式路径上。

### 原则三：动画不能覆盖业务状态

`pressBounce` 里「先回调再动画」的顺序、`iconChip` 里那句注释，
说的都是同一件事：

> 视图重建后动画还在操作旧对象，看起来就像「点了没反应」。

所以凡是「点击后会导致视图重建」的地方，都必须**先执行逻辑**。
复刻时如果统一写成「先动画后回调」，会出现大量「点了没反应」的假象。

---

# 第四部分 · 界面外观规格

## 15. 聊天页布局

### 15.1 视图树（从外到内）

```
FrameLayout  shell                     ← 背景色 colors.background
└── LinearLayout  root (VERTICAL)      ← 应用聊天背景（PageBackground.apply）
    ├── LinearLayout topWrap (VERTICAL) ← 单独承接状态栏 inset
    │   └── FrameLayout 顶栏
    │       ├── ImageView 返回（40dp 圆形，左浮）
    │       ├── LinearLayout 标题区（文本垂直排列，左对齐）
    │       │   ├── TextView titleView（16sp BOLD）
    │       │   └── TextView subtitleView（11.5sp，供应商名）
    │       └── LinearLayout actions（右侧 4 个圆形按钮）
    │
    ├── FrameLayout messageArea (weight=1)
    │   ├── ScrollView scroll
    │   │   └── LinearLayout messagesHost
    │   │         padding: 16dp / 6dp / 16dp / 12dp
    │   ├── ImageView jumpToBottom（42dp 圆形，右下浮）
    │   └── DragScrollbar.view（14dp 宽，贴右）
    │
    ├── FrameLayout toolStepsHost         ← 工具执行中的实时时间线（默认 GONE）
    │
    └── LinearLayout composerWrap
        ├── LinearLayout pill             ← 输入药丸
        │   ├── ImageView plus（36×40dp）
        │   ├── EditText input（weight=1）
        │   └── ImageView sendBtn（40dp 圆形）
        ├── ChatStatusBar.view
        └── LinearLayout toolBarWrap      ← 毛玻璃工具行
            └── HorizontalScrollView toolScroll
                └── LinearLayout toolRow
                    ├── [深度思考 chip]
                    ├── [联网搜索 chip]
                    ├── [权限 chip]
                    ├── [上下文 chip]
                    └── LinearLayout modelChipHost（模型名 chip）
```

### 15.2 关键布局决策

**① 消息区用 FrameLayout 包 ScrollView**

为的是让「回到底部」按钮和滚动条能浮在上面，而不是挤进滚动内容里。

**② ScrollView 关掉系统滚动条**

```kotlin
isVerticalScrollBarEnabled = false
isHorizontalScrollBarEnabled = false
overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
```

> 屏幕上不能同时出现两根。系统那根只是「指示器」（能看不能抓），
> 下面又叠了一根可拖的 `DragScrollbar`，两者并排非常乱。
> 而且系统那根不会跟着自绘进度更新，用户看到的就是
> 「一根会动、一根不动」的错觉。

**③ 滚动位置监听只有一个入口**

```kotlin
scroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
    dragBar?.sync()                       // 必须显式同步

    val child = scroll.getChildAt(0) ?: return@setOnScrollChangeListener
    val maxScroll = (child.height - scroll.height).coerceAtLeast(0)
    val fromBottom = maxScroll - scrollY

    autoFollow = fromBottom < dp(120)     // 流式自动跟随的阈值
    if (fromBottom > scroll.height * 1.5f) showJumpButton() else hideJumpButton()
}
```

> `ScrollView` 只有**一个**监听器槽位。`DragScrollbar` 在自己的 init 里
> 也设了 `setOnScrollChangeListener`，会被这里的赋值覆盖。
> 所以必须在这里显式调 `dragBar?.sync()`，否则拖动内容时 thumb 纹丝不动。

### 15.3 滚动行为参数

| 参数 | 值 | 含义 |
|---|---|---|
| 自动跟随阈值 | **120dp** | 距底部小于此值 → 恢复自动跟随 |
| 回到底部按钮出现阈值 | **1.5 屏** | `fromBottom > scroll.height × 1.5` |

**自动跟随逻辑**：只要用户离开底部就停跟，重新滑回底部再恢复 ——
这样他自己往上翻时不会被打扰。

---

## 16. 顶栏

`ChatActivity.buildTopBar()`，高度约 52dp（内容 40dp + 上下 6dp padding）。

### 16.1 布局方式：三区 FrameLayout

不是 LinearLayout 三等分，而是：

```
[返回(左浮)]        [标题区(左对齐, marginStart=60dp)]        [按钮组(右浮)]
```

**为什么不用居中标题**：
> 原来是居中，左右各留「按钮组宽度」的等宽占位。
> 结果在窄屏 / 大字号下标题被压得很短，长标题只能截成「Chat With…」，
> 而且和右侧按钮贴得太近。

现在标题从返回键右侧开始，自然利用剩余空间；右侧按钮组仍固定右边。

### 16.2 返回按钮

| 属性 | 值 |
|---|---|
| 尺寸 | 40 × 40 dp |
| 圆角 | 22dp（≈ FULL） |
| 底色 | `surfaceContainerHigh` |
| 图标 | `ic_arrow_back`，色 `onSurface` |
| 图标内边距 | 11dp |
| 位置 | `Gravity.START or Gravity.CENTER_VERTICAL` |
| 点击 | `pressBounce` → `finish()` |

### 16.3 标题区

容器：`LinearLayout`，`VERTICAL`，`Gravity.START or CENTER_VERTICAL`

**外边距：`marginStart = 60dp`**

> 计算：返回键 40dp + 两侧各 8dp 内边距 + 12dp 间距 = 60dp。
> 之前只给了 10dp，标题直接压在返回键上。

| 文本 | 字号 | 颜色 | 其他 |
|---|---|---|---|
| `titleView` | 16sp | `onSurface` | `Typeface.BOLD`、`maxLines=1`、`TruncateAt.END`、左对齐 |
| `subtitleView` | 11.5sp | `onSurfaceVariant` | `maxLines=1`、`TruncateAt.END`、`paddingTop = 2dp` |

**交互（复刻必须一致）**：

| 手势 | 行为 |
|---|---|
| 点击标题区 | `showModelPicker()` 切换模型 |
| 长按标题区 | `pressBounce` → `showMoreMenu()`（思考强度 / 附件 / 工作区 / 系统提示词） |

> **历史 bug**：这个长按菜单以前挂在一个**从没被调用过**的 `showMoreMenu()` 上，
> 也就是说「思考强度」「系统提示词」这些入口全是死的。
> 现在挂到标题长按上 —— 与 DSH 的做法一致（点标题换模型，长按出菜单）。

### 16.4 右侧按钮组（4 个，从左到右）

| # | 图标 | 填充 | 行为 |
|---|---|---|---|
| 1 | `ic_export_folder` | 否 | `showExportSheet()` 导出 |
| 2 | `ic_folder` | 否 | `openWorkspace()` 打开工作区 |
| 3 | `ic_edit` | 否 | `showRenameDialog()` 重命名 |
| 4 | `ic_chat_plus_square` | **是** | 新建对话 |

### 16.5 圆形图标按钮规格

`circleIconButton(icon, filled, onClick)`

| 属性 | 值 |
|---|---|
| 尺寸 | **40 × 40 dp** |
| 圆角 | `Shape.FULL`（999dp） |
| 图标内边距 | 10dp |
| 左外边距 | `marginStart = 8dp` |

**两种视觉**

| 状态 | 底色 | 图标色 | 描边 |
|---|---|---|---|
| `filled = true` | `colors.primary` | `colors.onPrimary` | 无 |
| `filled = false` | `colors.surface` | `colors.onSurfaceVariant` | 1dp `outlineVariant` |

两者都带 `rippleBg` 水波纹（`colors.ripple`）。

### 16.6 标题让位计算

```kotlin
actions.post {
    val lp = center.layoutParams as FrameLayout.LayoutParams
    val available = bar.width - actions.width - lp.marginStart - dp(8)
    lp.width = if (available > dp(80)) available else dp(80)
    center.layoutParams = lp
    actions.bringToFront()          // 按钮组必须盖在标题之上
}
```

必须在 `post` 里做 —— 此刻才能拿到 `bar.width` 与 `actions.width` 的真实值。

---

## 17. 输入区与工具行

### 17.1 输入药丸（pill）

```kotlin
LinearLayout(this).apply {
    orientation = HORIZONTAL
    gravity = Gravity.BOTTOM
    background = weilianBg(
        colors.surfaceContainerHigh.alpha(0.72f),   // 半透明
        dp(24).toFloat(),                            // 圆角 24dp
        dp(1).toFloat(),                             // 描边 1dp
        colors.outlineVariant.alpha(0.4f)
    )
    setPadding(dp(6), dp(4), dp(6), dp(4))
    elevation = dp(2).toFloat()
}
```

**外边距**：`marginStart = 12dp`、`marginEnd = 12dp`

**为什么半透明**：原来是不透明的 `surfaceContainerHigh`，
在壁纸上是一条很重的大色块，和下面的毛玻璃工具行放在一起显得割裂。

### 17.2 ＋ 附件按钮

| 属性 | 值 |
|---|---|
| 尺寸 | 36 × 40 dp |
| 圆角 | 18dp |
| 图标 | `ic_add`，色 `onSurfaceVariant` |
| 内边距 | 8dp |
| gravity | `Gravity.BOTTOM` |
| 点击 | `pressBounce` → `toggleAttachMenu()` |

**这个按钮同时是径向菜单的锚点**（`attachAnchor = plus`）。

### 17.3 输入框

| 属性 | 值 |
|---|---|
| 背景 | `null`（无底，融入药丸） |
| 内边距 | 4dp / 9dp / 4dp / 9dp |
| `minLines` | 1 |
| `minHeight` | 40dp |
| `maxLines` | **5** |
| gravity | `Gravity.CENTER_VERTICAL` |
| 宽度 | `weight = 1` |
| 高度 | `WRAP_CONTENT` |
| 文本监听 | `afterTextChanged` → `refreshSendButton()` |

### 17.4 发送按钮

| 属性 | 值 |
|---|---|
| 尺寸 | 40 × 40 dp |
| 圆角 | 20dp |
| 底色 | `colors.primary` |
| 图标 | `ic_send_plane`，色 `onPrimary` |
| 内边距 | 9dp |
| gravity | `Gravity.BOTTOM` |

**双态行为**：

```kotlin
setOnClickListener { v ->
    WeilianMotion.pressBounce(v)
    if (busy) stopGeneration() else onSend()
}
```

生成中变成停止键。

> **复制键已移除**：依据用户反馈，它挤占了输入区宽度，
> 需要复制刚打的字时直接用系统长按选择更顺手。

### 17.5 状态栏 `ChatStatusBar`

`ui/widget/ChatStatusBar.kt`

**版式（从左到右）**：

```
35.2 tok/s   ¥0.0074   3.9K tok   缓存 17%  ……………  ○ 0%
```

| 元素 | 字号 | 颜色 | 字体 |
|---|---|---|---|
| 4 个数据项 | 11sp | `onSurfaceVariant` | **MONOSPACE** |
| 圆环 | 20 × 20 dp | 见下 | 自绘 |
| 百分比文字 | 11sp | 见下 | 默认 |

**为什么用等宽字体**：数字变化时列宽稳定，不会左右抖。

容器：`padding = 20dp / 5dp / 14dp / 5dp`
数据项之间 `marginEnd = 10dp`

**四项内容与隐藏规则**

| 项 | 格式 | 隐藏条件 |
|---|---|---|
| 速度 | `"%.1f tok/s"` | `tokensPerSec <= 0` |
| 费用 | `¥%.4f`（USD 用 `$%.4f`） | `!showCost` 或 `cost <= 0` |
| token | `fmtTokens(n)` | `!showUsage` 或 `n <= 0` |
| 缓存 | `"缓存 %.0f%%"` | `!showUsage` 或 `cacheRate <= 0` |

**token 格式化**

```kotlin
fun fmtTokens(n: Int): String = when {
    n >= 1_000_000 -> "%.1fM tok".format(n / 1_000_000.0)
    n >= 1000      -> "%.1fK tok".format(n / 1000.0)
    else           -> "$n tok"
}
```

**上下文环颜色三段**

| 占用率 | 圆环填充色 | 百分比文字色 |
|---|---|---|
| < 75% | `onSurfaceVariant` | `onSurfaceVariant` |
| 75% ~ 90% | `warning` | `warning` |
| ≥ 90% | `error` | `error` |

圆环轨道色：`surfaceVariant`

**交互**：点击圆环或百分比 → `onShowDetail()` 弹出上下文详情。

### 17.6 工具行（毛玻璃胶囊）

```kotlin
background = weilianBg(
    colors.background.alpha(0.62f),      // 半透明底色
    dp(20).toFloat(),                     // 圆角 Shape.LG
    dp(1).toFloat(),                      // 描边
    colors.outlineVariant.alpha(0.35f)
)
setPadding(dp(12), dp(5), dp(10), dp(5))
elevation = dp(2).toFloat()
```

外边距：`marginStart = 12dp`、`marginEnd = 12dp`、`bottomMargin = 6dp`

**横向滚动容器**

```kotlin
HorizontalScrollView(this).apply {
    isHorizontalScrollBarEnabled = false
    overScrollMode = View.OVER_SCROLL_NEVER
    isFocusable = false                    // 不抢焦点，避免影响输入框
    isFocusableInTouchMode = false
    addView(toolRow)
    layoutParams = MATCH_PARENT / WRAP_CONTENT
}
```

### 17.7 工具行胶囊（chip）规格

`iconChip(label, active, iconRes, fixedWidthDp, maxWidthDp, onClick)`

| 属性 | 激活态 | 未激活态 |
|---|---|---|
| 底色 | `colors.primary` | `colors.surface` |
| 文字色 | `colors.onPrimary` | `colors.onSurface` |
| 图标色 | `colors.onPrimary` | `colors.onSurface` |
| 描边 | 无 | 1dp `outlineVariant` |
| 圆角 | 16dp | 16dp |

**通用属性**

| 属性 | 值 |
|---|---|
| 内边距 | 12dp / 7dp / **16dp** / 7dp（右多 4dp 补偿视觉重心） |
| 高度 | **32dp** |
| 文字字号 | 12sp |
| 图标尺寸 | 15 × 15 dp，右边距 5dp |
| 右外边距 | `marginEnd = 6dp` |

> **激活态为什么用 primary 实色**：浅色下 `primaryContainer` 太淡，
> 文字压上去几乎看不见，实测就是发虚。

### 17.8 工具行内容顺序

```
[深度思考] [联网搜索] [权限 xxx] [上下文 开/关] [模型名]
```

**注意顺序**：模型名在**最后**，参与横向滑动。

> 早期模型名单独固定在右侧，长模型名会被截断；
> 现在放进 `toolRow` 末尾，滑到末端就能看到它。

**「≡ 更多」按钮已移除** —— 工具行只留三个开关（深度思考 / 联网搜索 / 上下文），
多余入口让底部拥挤且风格不统一。

### 17.9 四个 chip 的行为

| chip | 激活条件 | 点击行为 |
|---|---|---|
| 深度思考 | `settings.thinkingEnabled` | 取反 → `updateToolRow()` |
| 联网搜索 | `settings.webSearchEnabled` | 取反 → `updateToolRow()` |
| 权限 xxx | `toolPermission() != READ_ONLY` | `showPermissionSheet()` |
| 上下文 开/关 | `!ctxCollapsed` | 取反 + `statusBar.setVisible()` |
| 模型名 | 恒为 `false` | `showModelSheet()` |

**联网搜索为什么常驻显示**

> 之前写了 `if (preset.webTool)`，于是凡是没有标记 `webTool` 的供应商
> （Ollama / 文心 / MiniMax / 自定义…）在聊天页完全没有联网入口，
> 而用户在组合里配了搜索供应商时，联网其实是可用的 ——
> 表现就是「有的模型有联网开关、有的没有」。
> 现在一律显示，是否真的能搜由请求侧决定。

**权限 chip 为什么放这里**

> 它决定「模型能不能动你的文件」，是每一轮都可能需要调整的东西。
> 埋进三级菜单等于默认用户永远不改，那模型就永远只能聊天 —— 这个功能就废了。

**模型名截断规则**

```kotlin
if (maxWidthDp > 0) {
    ellipsize = TextUtils.TruncateAt.END
    maxWidth = dp(maxWidthDp)
}
```

模型名传 `maxWidthDp = 0`（不限宽）。

> 之前限宽会把 `deepseek-flash` 截成 `deepseek-flask`，看起来像模型名写错。

---

## 18. 消息气泡

`ui/chat/MessageBubbleBuilder.kt`（1,453 行）—— 整个应用最核心的视觉组件。

### 18.1 视图行结构

每条消息的最外层是一个 `LinearLayout`（VERTICAL），`gravity` 按角色对齐：

```kotlin
val row = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    gravity = if (isUser) Gravity.END else Gravity.START
    setPadding(0, context.dp(6), 0, context.dp(6))
}
```

**行内元素顺序（严格）**：

```
① 时间标签（条件：与上条相距 > 5 分钟）
② 思考过程块（条件：reasoning 非空）
③ 正文（用户气泡 / AI Markdown）
④ 交付文件卡片（条件：deliverables 非空）
⑤ 工具步骤折叠卡（条件：toolSteps 非空 且 非流式）
⑥ 联网搜索来源行（条件：sources 非空）
⑦ 底部操作行 + 用量（条件：非流式）
⑧ 版本翻页控件（条件：alternatives.size > 1）
⑨ 失败重试按钮（条件：error）
```

**上下 padding：6dp**

### 18.2 气泡最大宽度计算

```kotlin
val maxW = minOf(
    (screenW * 0.76f).toInt(),
    screenW - context.dp(64)
).coerceAtLeast(context.dp(160))
```

| 约束 | 值 | 说明 |
|---|---|---|
| 屏宽比例 | **76%** | 主要约束 |
| 屏宽减边距 | 屏宽 - 64dp | 小屏时兜底（两侧各留 32dp） |
| 最小宽度 | **160dp** | 极窄屏保底，保证能看 |

### 18.3 用户气泡

```kotlin
TextView(context).apply {
    text = m.content
    textSize = fontSize                              // 用户可调
    setTextColor(colors.onPrimary)
    setLineSpacing(0f, WeilianTokens.Type.LINE_BODY) // 1.6
    setTextIsSelectable(true)                        // 允许选中复制
    background = weilianBg(colors.primary, dp(16).toFloat())   // 圆角 16dp
    setPadding(dp(14), dp(10), dp(14), dp(10))
    maxWidth = maxW
    layoutParams = WRAP_CONTENT / WRAP_CONTENT
}
```

| 属性 | 值 |
|---|---|
| 底色 | `colors.primary` |
| 字色 | `colors.onPrimary` |
| 圆角 | **16dp**（`Shape.MD`） |
| 内边距 | 14dp / 10dp / 14dp / 10dp |
| 行高倍数 | 1.6 |
| 宽度 | `WRAP_CONTENT` + `maxWidth` |

**关键**：`WRAP_CONTENT` + `maxWidth` 组合 —— 短消息不撑满整行，长消息在 76% 处换行。

### 18.4 用户消息带附件时

**纯图片无文字**：直接给图片，不套透明气泡。

**有附件**：竖排结构（图片 → 文件标签 → 文字）

```kotlin
val column = LinearLayout(context).apply {
    orientation = VERTICAL
    gravity = Gravity.END
}
if (images.isNotEmpty()) column.addView(buildBubbleImages(images, maxW, hasCopy))
if (files.isNotEmpty())  column.addView(buildBubbleFileTags(files, maxW))
if (hasText) {
    bubble.maxWidth = (maxW - if (hasCopy) dp(38) else 0).coerceAtLeast(dp(120))
    column.addView(水平容器(bubble, copyIcon))
}
```

**文字气泡要扣掉复制键宽度**（38dp），否则「图标 + 气泡」合起来超过父行宽度，长消息会被裁掉右边。

### 18.5 用户消息复制键

| 属性 | 值 |
|---|---|
| 尺寸 | 34 × 34 dp |
| 右外边距 | 4dp |
| 圆角 | 17dp（≈ FULL） |
| 图标 | `ic_copy`，色 `onSurfaceVariant` |
| 内边距 | 8dp |
| 显示条件 | `m.content.isNotBlank()` |

**只在有可复制内容时出现** —— 纯图片消息不挂。

### 18.6 AI 消息正文

**三种渲染路径**：

| 状态 | 渲染方式 |
|---|---|
| 内容为空 | `TextView("…")`，色 `onSurfaceVariant` |
| 流式中 + 有增量渲染器 | `IncrementalMarkdown.container`（原地更新） |
| 流式中 + 无增量渲染器 | 纯 `TextView`（兜底，绝不崩） |
| 结束 | `MarkdownRenderer.render()` 完整渲染 |

**AI 正文没有气泡底色**，直接排版：

```kotlin
val renderer = MarkdownRenderer(context, colors, fontSize)
return renderer.render(m.content).apply {
    layoutParams = MATCH_PARENT / WRAP_CONTENT
}
```

对比用户气泡的 `WRAP_CONTENT`：AI 正文占满宽度（除了行 padding），
因为 Markdown 里的表格、代码块需要横向空间。

### 18.7 思考阶段的挂载技巧（复刻必须照做）

**流式思考阶段（有 reasoning 但正文为空）不能直接 return**，必须把增量容器挂上行，哪怕它是隐藏的。

```kotlin
if (streaming && m.content.isBlank() && m.reasoning.isNotBlank()) {
    val inc = incremental ?: return row
    val holder = inc.container
    holder.visibility = View.GONE        // 隐藏，但已挂载
    holder.layoutParams = MATCH_PARENT / WRAP_CONTENT
    row.addView(holder)
    return row
}
```

**为什么必须这样**：

`updateStreamingView` 判断「能否原位更新」时，要求增量容器挂在当前行下面（`isAttachedUnder`）。原先思考阶段直接 return、容器没有父视图，于是每一帧都被判成「不能原位更新」，走整行销毁重建的兜底路径：

```
removeViewAt(idx) + addView(newView, idx)     ← 每 60ms 一次
```

思考内容越长，这一行重排越贵；而且视图被换掉后 `ScrollView` 的滚动位置随之复位，用户看到的就是「思考内容连续跳动 + 严重卡顿」。

### 18.8 底部操作行（buildFooter）

水平排列，`gravity = CENTER_VERTICAL`，`paddingTop = 6dp`

**左侧图标序列（6 个）**

| # | 图标 | 行为 | 条件 |
|---|---|---|---|
| 1 | `ic_copy` | 复制全文 | 恒有 |
| 2 | `ic_thumb_up` | 点赞（激活态高亮） | `feedback != null` |
| 3 | `ic_thumb_down` | 点踩（激活态高亮） | `feedback != null` |
| 4 | `ic_speak` / `ic_stop` | 朗读 / 停止 | `onSpeak != null`，图标随朗读状态切换 |
| 5 | `ic_share` | 分享 | 恒有 |
| 6 | `ic_database` | 打开用量抽屉 | 恒有 |
| 7 | `ic_regenerate` | 重新生成 | 恒有 |

**右侧统计区**（`weight = 1`，`gravity = END`，VERTICAL）

两行，字号 `CAPTION`（11sp），色 `onSurfaceVariant.alpha(0.85f)`：

```
行 1：{promptTokens + completionTokens} tokens      （条件：任一 > 0）
行 2：{格式化费用}                                   （条件：cost > 0）
```

行内 `paddingTop/Bottom = 1dp`。

**赞/踩点击后就地重建**（`rebuildInPlace`），避免整页刷新。

### 18.9 版本翻页控件 `‹ 3 / 5 ›`（13.9 修复后）

**独立成行，居中**，`marginTop = 4dp`。只在 `alternatives.size > 1` 时出现。

**箭头**

| 属性 | 值 |
|---|---|
| 字符 | `‹` / `›` |
| 字号 | 15sp |
| 尺寸 | 30 × 28 dp |
| 圆角 | 14dp |
| 颜色 | 可用 `onSurfaceVariant`；不可用 `onSurfaceVariant.alpha(0.3f)` |

**中间计数**

| 属性 | 值 |
|---|---|
| 文本 | `"$cur / $total"`（1 基） |
| 字号 | `CAPTION`（11sp） |
| 颜色 | **`colors.primary`** |
| 左右 padding | 6dp |

**循环切换**（不灰掉两端）：

```kotlin
// 上一版
val next = (m.activeVersion - 1 + total) % total
// 下一版
val next = (m.activeVersion + 1) % total
```

> 比「到头就灰掉」更好用 —— 用户不用记住自己在第几版。

**点中间** → `showVersionPanel(m)` 打开完整版本列表
（每项显示「第 N 版 · 前 60 字预览 · 时间」，当前版本打勾）。

### 18.10 版本角标（28dp）

正文右上角叠加的角标：

| 属性 | 值 |
|---|---|
| 尺寸 | **28 × 28 dp** |
| 圆角 | `Shape.XS`（8dp） |
| 底色 | `colors.primaryContainer` |
| 内容 | 当前版本号（1 基） |
| 点击 | `pressBounce` → `showVersionPanel` |
| `contentDescription` | `"查看版本历史，共 ${n} 版"` |

### 18.11 失败重试按钮

| 属性 | 值 |
|---|---|
| 文本 | `"重试"` |
| 字号 | `Type.BODY`（14sp） |
| 内边距 | 18dp / 7dp / 18dp / 7dp |
| 圆角 | 16dp |
| 底色 | `colors.primary` |
| 字色 | `colors.onPrimary` |
| `marginTop` | 6dp |

---

## 19. 思考过程块

`MessageBubbleBuilder.buildReasoning()`

### 19.1 容器

| 属性 | 值 |
|---|---|
| 底色 | `colors.reasonBg` |
| 圆角 | `Shape.SM`（12dp） |
| 内边距 | 12dp / 8dp / 12dp / 8dp |

### 19.2 折叠开关（toggle 行）

水平排列，`gravity = CENTER_VERTICAL`

**chevron 图标**

| 属性 | 值 |
|---|---|
| 图标 | `ic_chevron_up` |
| 尺寸 | 15 × 15 dp |
| 颜色 | `colors.primary` |
| 旋转 | 展开 `0f`；收起 `180f` |

**标签文字**

| 属性 | 值 |
|---|---|
| 字号 | `Type.CAPTION`（11sp） |
| 颜色 | `colors.primary` |
| 左 padding | 4dp |
| 宽度 | `weight = 1` |

### 19.3 标签文案规则

| 状态 | 文案 |
|---|---|
| 思考中 | `"收起思考 · 3.2 s"`（实时计时，1 位小数） |
| 思考完成（`thinkingMs > 0`） | `"收起思考 · 5.8 s"`（定格） |
| 无思考耗时 | `"收起思考"` |
| 收起态 | `"思考过程 · 5.8 s"` / `"思考过程"` |

时间来源：`(now - createdAt) / 1000.0`，`%.1f s`

### 19.4 内容区高度上限（关键性能设计）

思考内容**不能无限长高**，必须套一层带高度上限的 `ScrollView`：

```kotlin
val maxReasonH = (displayMetrics.heightPixels * 0.40f).toInt()   // 40% 屏高
val reasonBox = MaxHeightScrollView(context, maxReasonH).apply {
    visibility = if (expanded) View.VISIBLE else View.GONE
    addView(content)
}
```

**为什么必须限高**：

> 之前思考块是裸 TextView，长思考时会一路把整行顶上去：
> 屏幕只剩思考、正文和输入框都被挤出可视区，
> 而且每帧都要重新测量一个越来越高的 View —— 越写越卡，
> 滚动位置还因为内容变高被反复顶动，看起来就是「连续跳动」。

**限高带来的三个好处**：
1. 高度到此为止，正文和输入框位置稳定
2. 排版只算可视区内的行，长思考不再拖慢帧率
3. 内容超出时内部自己滚到最新一行

### 19.5 内容文字

| 属性 | 值 |
|---|---|
| 字号 | `Type.CAPTION`（11sp） |
| 颜色 | `colors.reasonOn` |
| 行高 | `LINE_BODY`（1.6） |
| `paddingTop` | 4dp |

### 19.6 展开/收起动画

```kotlin
toggle.setOnClickListener {
    expanded = !expanded
    content.visibility = if (expanded) VISIBLE else GONE
    reasonBox.visibility = if (expanded) VISIBLE else GONE
    chevron.animate()
        .rotation(if (expanded) 0f else 180f)
        .setDuration(WeilianTokens.Motion.FAST.toLong())   // 120ms
        .start()
    refreshLabel()
}
```

### 19.7 思考中的自动滚动

```kotlin
if (thinking) {
    content.post { reasonBox.fullScroll(View.FOCUS_DOWN) }
}
```

只在思考阶段自动跟随，思考完成后不跟随（用户可能正在往上翻）。

---

## 20. 工具时间线

`ui/chat/ToolTimeline.kt`

### 20.1 位置（13.9.2 改动后）

**内联在消息流里**，插在当前正在生成的 AI 气泡**上方**。

外层结构：

```kotlin
LinearLayout(VERTICAL).apply {
    setPadding(dp(2), dp(6), dp(2), dp(6))
    layoutParams = MATCH_PARENT / WRAP_CONTENT
}
```

**顶部细线**（把「过程」和「正文」在视觉上分开）：

| 属性 | 值 |
|---|---|
| 高度 | 1dp |
| 颜色 | `colors.outlineVariant.alpha(0.35f)` |
| `bottomMargin` | 6dp |

### 20.2 单步结构（两行）

```
◌ 读取文件 · docs/report.md                    ▸
└────────────────────────────────────────────
[展开后的原始输出，等宽字体]
```

**第一行：head**（水平，`gravity = CENTER_VERTICAL`）

| 元素 | 规格 |
|---|---|
| 状态符号 | 字号 12sp，20 × 20 dp 容器 |
| 动作名 | 字号 12sp，**BOLD**，`paddingLeft=4dp` `paddingRight=6dp` |
| 参数摘要 | 字号 11.5sp，`maxLines=2`，`TruncateAt.MIDDLE`，`weight=1` |
| 展开箭头 | 字号 11sp，`paddingLeft=4dp`（仅当有 detail） |

**颜色规则**

| 状态 | 符号色 | 动作名色 | 参数色 |
|---|---|---|---|
| `FAILED` | `colors.error` | `colors.error` | `colors.error.alpha(0.9f)` |
| `RUNNING` | `colors.primary` | `colors.onSurface` | `colors.onSurfaceVariant` |
| `OK` | `colors.primary` | `colors.onSurface` | `colors.onSurfaceVariant` |

**第二行：连接线**

| 属性 | 值 |
|---|---|
| 宽高 | 1dp × 8dp |
| 颜色 | `colors.outlineVariant.alpha(0.28f)` |
| `marginStart` | 9dp（对齐符号中心） |
| `topMargin` | 2dp |

### 20.3 状态符号（不依赖 drawable）

| 状态 | 符号 |
|---|---|
| 失败 | `✕` |
| 运行中 | `◌` |
| 成功（按工具类型） | 见下表 |

**成功态的符号映射**

| 工具 | 符号 |
|---|---|
| `write_file` / `edit_file` | `✎` |
| `delete_file` / `archive` | `✕`→（按业务另定） |
| `read_file` / `list_files` / `glob_files` / `grep_files` | 见 `glyphOf()` |
| `run_script` / `run_background` | `⟳` |
| `job_output` / `job_list` | `◇` |
| `job_kill` | `⟳` |

### 20.4 参数摘要（`argSummary`）

按工具类型提取最有信息量的字段：

| 工具 | 取的字段 |
|---|---|
| `job_output` / `job_kill` | `task_id` |
| 文件类 | `path` |
| 搜索类 | `pattern` / `query` |
| 其他 | 第一个非空字符串参数 |

### 20.5 中文动作名映射（`labelOf`）

| 工具 | 中文 |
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

### 20.6 原始输出折叠区（13.9.2）

| 属性 | 值 |
|---|---|
| 字号 | 11sp |
| 字体 | **MONOSPACE** |
| 颜色 | `colors.onSurfaceVariant` |
| 底色 | `colors.surfaceContainer` |
| 圆角 | `Shape.SM`（12dp） |
| 内边距 | 24dp / 6dp / 6dp / 6dp |
| `marginTop` | 4dp |
| 初始 `maxLines` | **24** |
| 截断 | `TruncateAt.END` |
| 可选 | `setTextIsSelectable(true)`（长按复制报错） |

**显示规则**

| 状态 | 默认 |
|---|---|
| `FAILED` | **展开**（错误原因不该藏） |
| `OK` / `RUNNING` | 收起 |

**分页追加**：点详情框 → `maxLines += 24`，到末尾时清除 `ellipsize`。

### 20.7 执行中状态

```kotlin
if (running != null) {
    wrap.addView(stepRow(
        tool = running,
        summary = "执行中…",
        state = State.RUNNING,
    ))
}
```

`RUNNING` 状态的符号是 `◌`，颜色 `colors.primary`。

---

## 21. 交付卡片与来源行

### 21.1 交付文件卡片（`DeliverableCard.build`）

水平排列，`gravity = CENTER_VERTICAL`

| 属性 | 值 |
|---|---|
| 底色 | `colors.surfaceContainerHigh` |
| 圆角 | `Shape.MD`（16dp） |
| 内边距 | 12dp / 10dp / 12dp / 10dp |
| `marginTop` | 6dp |
| 宽度 | `MATCH_PARENT` |
| 水波纹 | `rippleBg` + `colors.ripple` |

**左侧：扩展名方块**

| 属性 | 值 |
|---|---|
| 文本 | `ext.uppercase().take(4)`（如 `DOCX`） |
| 字号 | **9.5sp** |
| 字体 | **BOLD** |
| 尺寸 | **38 × 38 dp** |
| 圆角 | `Shape.SM`（12dp） |
| 底色 | `colors.primaryContainer` |
| 字色 | `colors.onPrimaryContainer` |
| `marginEnd` | 10dp |

> **为什么用扩展名方块而不是通用文件图标**：一眼能看出交付的是 md 还是 py。

**中间：文件名 + 大小**（`weight = 1`，VERTICAL）

| 行 | 规格 |
|---|---|
| 文件名 | `Type.BODY`（14sp），**BOLD**，`onSurface`，`maxLines=1`，`TruncateAt.MIDDLE` |
| 大小 | `Type.CAPTION`（11sp），`onSurfaceVariant.alpha(0.8f)`，`paddingTop=2dp` |

**右侧：打开按钮**

| 属性 | 值 |
|---|---|
| 文本 | `"打开"` |
| 字号 | 12sp |
| 颜色 | `colors.primary` |
| 内边距 | 10dp / 6dp / 4dp / 6dp |

**交互**：点击 → `openWorkspaceFile()`；长按 → 弹出操作表（打开 / 分享 / 删除）。

### 21.2 联网搜索来源行

容器：

| 属性 | 值 |
|---|---|
| 底色 | `colors.surfaceContainer.alpha(0.55f)` |
| 圆角 | **10dp** |
| 内边距 | 10dp / 8dp / 10dp / 8dp |
| 宽度 | `MATCH_PARENT` |

**默认折叠**：只显示一行摘要 `"🌐 搜索到 3 个网页"`，点击展开看具体条目。

**每条**：可点开 `WebView` 阅读原文，长按复制链接。

---

## 22. 上下文环

`ui/widget/ContextRingView.kt` —— 自绘单弧进度环。

### 22.1 尺寸与笔触

```kotlin
val stroke = size * 0.10f                      // 笔触 = 尺寸的 10%
val pad = stroke / 2f + size * 0.02f           // 内边距，防止描边被裁
```

**笔触端点**：`Paint.Cap.ROUND`（圆头）

### 22.2 绘制顺序

```kotlin
// ① 轨道：整圆
trackPaint.strokeWidth = stroke
trackPaint.color = _trackColor
canvas.drawArc(oval, -90f, 360f, false, trackPaint)

// ② 进度：从 12 点方向开始
if (_progress > 0f) {
    fillPaint.strokeWidth = stroke
    fillPaint.color = when {
        _progress >= 0.9f -> _errorColor
        _progress >= 0.75f -> _warnColor
        else -> _fillColor
    }
    canvas.drawArc(oval, -90f, 360f * _progress, false, fillPaint)
}
```

**起始角度 `-90f`** = 12 点方向。

### 22.3 三段变色

| 占用率 | 环色 |
|---|---|
| < 75% | `_fillColor`（默认 `onSurfaceVariant`） |
| 75% ~ 90% | `_warnColor`（`colors.warning`） |
| ≥ 90% | `_errorColor`（`colors.error`） |

**设计意图**：让用户在爆上下文之前就能看到预警，而不是等报错。

### 22.4 状态栏里的尺寸

| 属性 | 值 |
|---|---|
| 圆环尺寸 | **20 × 20 dp** |
| 轨道色 | `colors.surfaceVariant` |
| 填充色 | `colors.onSurfaceVariant` |

百分比文字：11sp，颜色与环色同步（三段同表）。

---

## 23. 会话列表页

`ui/chat/ConversationListActivity.kt`（1,440 行）

### 23.1 顶栏

```kotlin
LinearLayout(HORIZONTAL).apply {
    gravity = CENTER_VERTICAL
    setPadding(dp(20), dp(14), dp(12), dp(6))
}
```

**标题**

| 属性 | 值 |
|---|---|
| 文本 | `"Chat With Cyrene"` |
| 字号 | **21sp** |
| 字体 | BOLD |
| 颜色 | `colors.onBackground` |
| `letterSpacing` | 0.01f |
| `maxLines` | 1 |
| `TruncateAt.END` | 是 |
| 宽度 | `weight = 1`，`marginEnd = 6dp` |

> **必须能被压缩**：否则会把右侧 4 个按钮挤出屏幕。
> `ellipsize` 让它在窄屏上优雅截断，而不是把按钮顶到下一行。

**右侧按钮（3 个）**

| # | 图标 | 类型 |
|---|---|---|
| 1 | `ic_search` | 填充圆 |
| 2 | `ic_export_folder` | **描边**圆 |
| 3 | `ic_settings_gear` | 填充圆 |

> **已删除的按钮**：原本还有一个 `ic_folder`，它与副栏的「🗂 全部对话 ▾」胶囊
> 调用同一个 `showFolderDrawer(moveMode = false)`。保留胶囊 —— 它带名字，
> 一眼能看出当前在哪个文件夹；顶栏那个光秃秃的图标看不出状态。

**顶栏图标按钮规格**

| 属性 | 值 |
|---|---|
| 尺寸 | **38 × 38 dp** |
| 圆角 | `Shape.FULL` |
| 底色 | `colors.surfaceContainerHigh` |
| 图标色 | `colors.onSecondaryContainer` |
| 内边距 | 9dp |
| `marginStart` | 8dp |

### 23.2 FAB（新建对话）

**用 `TextView` 画 ＋，不用 `ic_add`** —— 空心 path 在部分机型上不渲染。

| 属性 | 值 |
|---|---|
| 文本 | `"＋"`（全角） |
| 字号 | **26sp** |
| 尺寸 | **56 × 56 dp** |
| 圆角 | `Shape.FULL` |
| 底色 | `colors.primary` |
| 字色 | `colors.onPrimary` |
| 位置 | 右下，`marginEnd = 20dp`，`bottomMargin = 24dp` |
| 高度（elevation） | **4dp** |

**关键行为：不预建对话**

> 以前点＋就 `store.create()` 建一个空对话再进聊天页。
> 问题是：用户点了＋、看一眼、按返回 —— 那个空对话就留在了列表里。
> 首页那几条「你好（空对话）」全是这么攒出来的。
>
> 现在只带着「要落在哪个文件夹」进去，真正的 create 推迟到用户
> 发出第一条消息时（`ChatActivity.onSend` 里本来就有
> `conversation == null` 才创建的逻辑，正好接上）。

### 23.3 列表行入场错峰

```kotlin
if (idx < 8 && !selectMode) WeilianMotion.enterUp(row, delay = idx * 35L)
```

**三个约束**：只前 8 行、每行 35ms、选择模式下关掉。

### 23.4 搜索栏

`slideUp` 进入（60dp / 250ms）。

### 23.5 多选模式

`buildSelectTopBar()` 提供独立的多选顶栏，配合 `buildActionBar()` 做批量操作。

### 23.6 排序

`showSortSheet()` 提供排序方式选择。

### 23.7 背景应用

```kotlin
override fun onResume() {
    super.onResume()
    // 从「外观」页改完背景返回时，这个页面不会重建，只会 resume。
    // 所以背景要在这里重新套用一次，否则用户看到的永远是旧背景。
    applyHomeBackground()
    rippleLayer?.visibility = if (usesWallpaper()) View.GONE else View.VISIBLE
    rebuild()
}
```

**注意**：有壁纸时要隐藏水波纹层（`rippleLayer`），否则水波纹叠在图上很脏。

---

## 24. 设置页群

`ui/settings/`（17 文件 / 10,176 行）

### 24.1 一级入口（SettingsActivity）

| # | 入口 | 目标 |
|---|---|---|
| 1 | API 设置 | `ApiSettingsActivity`（1,597 行） |
| 2 | 组合套餐 | `ComboActivity`（598 行） |
| 3 | 第三方账号 | `ChannelActivity`（912 行） |
| 4 | 显示 | `DisplayActivity` |
| 5 | 外观 | `AppearanceActivity`（1,080 行） |
| 6 | 模型参数 | `ModelParamsActivity` |
| 7 | 数据 | `DataActivity`（896 行） |
| 8 | 网关 | `GatewayActivity` |
| 9 | 关于 | `AboutActivity` |
| 10 | 用户协议 | `AgreementActivity` |
| 11 | 更新日志 | `ChangelogActivity`（2,914 行） |
| 12 | 使用教程 | `TutorialActivity` |
| 13 | 帮助 | `HelpActivity` |

### 24.2 设置页布局规范

**一级页左右留白**：`Space.PAGE_H` = **16dp**

**区块结构**

```
[区块标题]  ← 与上一块距离 PAGE_SECTION = 28dp
            ← 与卡片距离 SECTION_GAP = 10dp
[卡片]
            ← 卡片之间 CARD_GAP = 14dp
[卡片]
```

**卡片内**

| 属性 | 值 |
|---|---|
| 内边距（横） | `CARD_PAD_H` = 16dp |
| 内边距（纵） | `CARD_PAD_V` = 14dp |
| 行间距 | `ROW_GAP` = 16dp |
| 圆角 | `Shape.MD`（16dp） |
| 底色 | `colors.surfaceContainer` |

> **为什么要用语义间距**：早期一级设置页偏挤。
> 用 `PAGE_SECTION` 作区块标题上间距、`ROW_GAP` 作行间距之后，透气感才出来。

### 24.3 外观页（AppearanceActivity）

**可调项**

| 项 | 类型 | 值域 |
|---|---|---|
| 外观模式 | 三态切换 | 浅色 / 深色 / 跟随系统 |
| 主题色 | 色板 | 8 内置 + 自定义 `#RRGGBB` |
| 字体 | 文件选择 | 内置 OPPO Sans / 导入 .ttf / 恢复系统 |
| 壁纸 | 网格选择 | 15 张内置 + 自定义图片 |
| 背景色 | 预设列表 | 7 种渐变 |
| 模糊 | 滑块 | 0-100 |
| 浓度 | 滑块 | 0-100 |
| 缩放 | 滑块 | 0.5 - 2.0 |
| 左右偏移 | 滑块 | -100 ~ 100 |
| 上下偏移 | 滑块 | -100 ~ 100 |

**双 Slot 切换**：主界面 / 聊天页各自的背景设置独立。

### 24.4 显示页（DisplayActivity）

| 项 | 控件 | 值域 |
|---|---|---|
| 外观模式 | 三态 | 同外观页 |
| 正文字号 | 滑块 | `"正文字号 ${sp}sp"` |
| 界面缩放 | 滑块 | `"缩放 ${pct}%"`，40-300 |
| 流式渐显动画 | 开关 | — |
| 显示用量 | 开关 | — |
| 显示费用估算 | 开关 | — |

### 24.5 模型参数页（ModelParamsActivity）

| 项 | 选项 |
|---|---|
| 温度 | `0.3 严谨` / `0.7 平衡` / `1.0 标准` / `1.3 发散` |
| 思考强度 | 低 / 中 / 高 / 极高 / 服务商默认 |
| 深度思考 | 开 / 关 |
| 上下文条数 | 最近 10 / 20 / 30 / 50 / 不限 |

### 24.6 渠道接入页（ChannelActivity）

**按难度分组**：

| 分组 | 渠道 |
|---|---|
| 登录即用 | LobsterAI / Loomy / Cline / MiniMax / Raccoon |
| 需额外组件 | Qoder / QoderCN / Gemini |
| 实验性 | TRAE / ZCode / CodeBuddy / OfficeAce |

**风险门禁**：首次进入强制风险告知，**不勾选不放行任何操作**。

**渠道卡片结构**

```
[渠道名]  [账号数徽标]                    ▸
[厂商]
---
[说明文字]
[账号列表：每行 昵称 + 状态 + 操作按钮]
[登录按钮 / 续期 / 签到]
```

### 24.7 工具权限面板

**四档直接摊开给用户看**，每档带「能用几个工具」：

```
仅读取 · 当前
可以看工作区里的文件，但不能改动任何东西
可用工具 21 / 21
```

**图标映射**

| 档位 | 图标 |
|---|---|
| `READ_ONLY` | `ic_file` |
| `WORKSPACE` | `ic_folder` |
| `FULL` | `ic_export_folder`（danger 标记） |
| `CHAT` | `ic_globe` |

**完全权限要二次确认**（`confirmFullPermission`）—— 这一档是真能让模型动设备文件的。

### 24.8 通用组件

`ui/design/component/`（595 行级的 `WeilianSheetDialog`）

| 组件 | 文件 | 用途 |
|---|---|---|
| `WeilianSheetDialog` | 595 行 | 底部抽屉 / 弹窗，圆角 `Shape.XL`（28dp）顶角 |
| `WeilianToast` | — | 自绘 toast，`warn()` / `show()`，`clear()` 防泄漏 |
| `CollapsibleGroup` | — | 分组折叠，带高度动画 |
| `DragScrollbar` | — | 自绘可拖滚动条 |
| `ModelBadges` | — | 模型能力徽标 |
| `ReasoningSliderView` | — | 5 档思考强度滑块 |
| `WeilianComponents` | — | `weilianBg()` / `rippleBg()` / `weilianEditText()` |

**`weilianBg` 签名**（最常用）

```kotlin
fun weilianBg(
    color: Int,
    radiusPx: Float,
    strokePx: Float = 0f,
    strokeColor: Int = 0,
): Drawable
```

**`rippleBg` 签名**

```kotlin
fun rippleBg(context: Context, content: Drawable, rippleColor: Int): Drawable
```

### 24.9 关于页

**信息行布局**：`label`（左，`BODY_SMALL`，`onSurfaceVariant`）+ `value`（右，`BODY_SMALL`，`onSurface`，`weight` 自动，右对齐）

底部显示：作者 `ManYi（LuLu）`、邮箱 `womanyi2023@outlook.com`、版权年份。

### 24.10 教程页（TutorialActivity）

首次启动分步引导（19,917 字节）。**必须勾选同意协议才能进入**。

---

# 第五部分 · 功能规格

## 25. 对话核心

### 25.1 聊天页状态机

```
IDLE ──用户发送──> STREAMING ──无工具调用──> IDLE
                      │
                      ├──检测到工具标记──> TOOL_HANDOVER
                      │                        │
                      │                        ├──执行工具──> STREAMING（回灌后重发）
                      │                        └──超时/失败──> IDLE（强制收尾）
                      │
                      ├──检测到搜索标记──> SEARCH_HANDOVER ──> STREAMING
                      │
                      └──用户点停止──> IDLE
```

**关键状态标志**

| 标志 | 含义 |
|---|---|
| `busy` | 正在生成（输入框禁用、发送键变停止键） |
| `toolTakeover` | 已把控制权交给工具执行，旧流的收尾必须忽略 |
| `searchTakeover` | 同上，针对联网搜索 |
| `streamCancelled` | 本轮已被用户/系统取消 |
| `streamConvId` | 当前流属于哪个会话（防止跨会话串扰） |
| `autoFollow` | 是否跟随滚动（距底 < 120dp 时为真） |

### 25.2 发送流程

```
① 校验配置（API Key / 渠道登录状态）
② 上下文裁剪（条数 + token 预算双向）
③ 组装系统提示词（人格 + 时间 + 工具说明 + 联网声明）
④ 图片 base64 按需从磁盘读回（只读最近几条）
⑤ 建占位 AI 消息（content 为空）
⑥ 渲染 messages（新气泡做入场动画）
⑦ 滚动到底部
⑧ 发起流式请求
```

### 25.3 上下文裁剪（`ContextBudget.plan`）

**双向裁剪**：既按条数上限，也按 token 预算。
因为「条数不多但单条极长」一样会超窗口。

```kotlin
val plan = ContextBudget.plan(
    messages = history,
    systemPrompt = sysPrompt,
    contextWindow = modelWindow,     // 来自渠道的 defaultContext / modelContexts
    contextLimit = settings.contextLimit,
)
history = plan.messages
lastSentTokens = plan.estimatedTokens
lastOmittedCount = plan.omitted
```

超出时在中间插一条「前文已省略 N 条」的说明保持连贯。

### 25.4 思考强度（reasoning effort）

**各渠道的档位取值完全不同**（不是统一的 low/medium/high）：

| 渠道 | 档位值 |
|---|---|
| Loomy | `none` / `low` / `medium` / `high` / `xhigh` |
| MiniMax | `1024` / `4096` / `16384` / `32768`（**token 预算**） |
| Raccoon | `Minimal` / `Low` / `Medium` / `High` / `Max`（**首字母大写**） |
| Qoder | `none` / `low` / `medium` / `high` / `max` |
| TRAE | `light` / `high` / `extra_high` |
| OfficeAce | `low` / `high` / `max` |

**发送形态也不同**

| 渠道 | 发送方式 |
|---|---|
| Loomy / TRAE / CodeBuddy | `body.reasoning_effort = "high"` |
| Raccoon | `body.thinking = {type: "enabled"}` |
| Qoder | `body.parameters.reasoning_effort` + `enable_thinking` |
| MiniMax / Anthropic | `body.thinking = {type:"enabled", budget_tokens:N}` |
| Gemini | **模型名后缀**（`gemini-3.8-flash-high`），不是请求体字段 |

**所以「档位值」和「发送形态」必须分开存** —— 只靠一个字符串存不住。

### 25.5 重新生成（13.9 修复后语义）

**正确语义**：追加一条新版本，旧版本一条不动，指针指向新版本。

```kotlin
// ① 若当前展示的内容已经是列表里的某一份，不重复存
val alreadyStored = cur.activeVersion in versions.indices &&
    versions[cur.activeVersion].content == cur.content

// ② 截掉这条 AI 消息及其之后的内容
val kept = c.messages.subList(0, idx)

// ③ 暂存版本列表，等新消息创建后接上
pendingVersions = versions
requestAssistant()

// ④ 流式结束后：追加，不覆盖
merged.add(newVersion)
activeVersion = merged.lastIndex
```

**占位消息也不再「先占一个待填位置」**：

```kotlin
// 错误做法（旧）：
activeVersion = if (preset0.isEmpty()) 0 else preset0.size   // 越界占位
// 落地时 merged[activeVersion] = newVersion  → 会盖掉用户刚选的版本

// 正确做法（新）：
activeVersion = if (preset0.isEmpty()) 0 else preset0.lastIndex
// 落地时 merged.add(newVersion)            → 谁也不会被覆盖
```

### 25.6 版本切换

```kotlin
private fun switchVersion(m: ChatMessage, idx: Int) {
    val alt = msgs[i].alternatives.getOrNull(idx) ?: return
    msgs[i] = msgs[i].copy(
        content = alt.content,
        reasoning = alt.reasoning,
        activeVersion = idx,
    )
    store.save(...)
    conversation = store.load(c.id)
    renderMessages()
}
```

切换后**整页重渲染**（因为要改正文与思考块）。

---

## 26. 流式增量渲染

`core/md/IncrementalMarkdown.kt`（586 行）—— 整个应用最核心的性能设计。

### 26.1 问题：平方级退化

**12.x 的做法**：每帧把整篇已闭合正文重新交给 `MarkdownParser.parse()`，
再靠「块相等性前缀比对」复用没变的 View。

**前缀比对只省掉渲染，没省掉解析。而解析才是大头**：

```
一篇 3000 字的回答 = 60 帧
每帧重新解析 3000 字  =  18 万字的解析量
每字都要跑一遍正则、建一堆 MdSpan 对象
```

**这是平方级的**：回答越长，每帧要重解析的东西越多。
用户的主观感受就是「越输出越卡」，最后几秒几乎不动。

### 26.2 解决：切成「已定型」与「正在长」

**切分点是空行**（段落 / 列表 / 表格 / 引用的天然边界）。
在空行前切开，两边单独解析的结果与合在一起解析**完全一致**。

```
已定型： Paragraph A · Blank · Paragraph B · Blank   ← 只解析一次
正在长： Paragraph C（还在写）                        ← 每帧重解析
```

每帧解析量从 `O(全文)` 降到 `O(一个段落)`，整体从平方级回到线性级。

### 26.3 为什么前缀比对是 O(1)

```kotlin
renderedBlocks[i] == newBlocks[i]
```

已定型的块是**同一个对象**（不会重新解析），而 Kotlin data class 的
`equals()` 开头就有 `if (this === other) return true` ——
所以每个已定型的块只花**一次指针比较**，不是逐字比内容。

### 26.4 三个关键数值上限

| 常量 | 值 | 作用 |
|---|---|---|
| `TAIL_MAX_CHARS` | **3000** | 尾巴（正在写的代码围栏/公式）最多显示多少字 |
| `CHUNK_PARSE_MAX_CHARS` | **4000** | 未闭合段落超过此长度就退回纯文本渲染 |
| `HEAD_CHECK_CHARS` | **64** | 判定「缓冲区被整体改写」时比对的开头字符数 |

**`TAIL_MAX_CHARS` 为什么从 12000 降到 3000**：

尾巴每帧都要 `setText` + 重新排版，长度不可控。
一个正在写的 500 行代码块，每帧排版 500 行是几十毫秒，光标会明显卡住。
12000 字每帧重排一次直接卡死。3000 字足够看出「代码正在长出来」，
写完闭合后整块会完整渲染。

### 26.5 边界情况处理

| 情况 | 处理 |
|---|---|
| 代码围栏 / 公式块 | 整块攒齐了才定型，中途以纯文本尾巴显示 |
| 表格 | 表头与分隔行必然相邻，不会被切开 |
| 缓冲区被整体改写（联网/工具接管重写正文） | 用「开头 64 字比对」识别，丢弃全部增量状态重来 |

### 26.6 流式光标

```kotlin
const val CURSOR = "▍"
```

**为什么不闪烁**：整块闪烁的方块在长文本旁边太吵，
一个稳定的窄条已经足够表达「还在写」。

### 26.7 节流

```kotlin
const val STREAM_THROTTLE_MS = 60        // 约 60fps
```

上游 token 可能一秒来几百个，不节流会让主线程被 layout 淹没。

### 26.8 原位更新 vs 重建

`updateStreamingView` 会判断「能否原位更新」，要求增量容器**挂在当前行下面**（`isAttachedUnder`）。

不能原位时走兜底路径：

```kotlin
removeViewAt(idx) + addView(newView, idx)     // 每 60ms 一次
```

**这条路径必须尽量避免**，因为它会导致：
- 重排整行（内容越长越贵）
- `ScrollView` 滚动位置复位 → 用户看到「连续跳动」

这就是 18.7 里「思考阶段也要把容器挂上（GONE）」的原因。

### 26.9 尾部读取优化

```kotlin
if (toolCtx != null || searchCtx != null) {
    val tail = streamBufTail()      // 只取尾部，不复制整篇
    ...
}
```

> 不要在每帧都 `streamBuf.toString()` —— 那是 O(n) 复制，
> 一句话积累到几千字后每帧复制一次就是明显的卡顿源。

---

## 27. Markdown 渲染

`core/md/`（8 文件 / 3,395 行）

### 27.1 支持的块级元素

| 元素 | 说明 |
|---|---|
| 段落 | `<p>`，`marginBottom = 8dp`（末段为 0） |
| 标题 H1-H6 | 字号 26 / 22 / 19 / 17 / 15.5 / 14.5sp，BOLD |
| 无序列表 | `-` / `*` / `+` |
| 有序列表 | `1.` |
| 任务列表 | `- [x]` / `- [ ]`，带 checkbox |
| 引用块 | `>` |
| 代码块 | ` ```lang `，带语言标签与复制按钮 |
| 表格 | `\|` 分隔，表头 + 分隔行 |
| 分割线 | `---` |
| LaTeX 块 | `$$...$$` |
| 空行占位 | 保留段落间距 |

### 27.2 行内元素

| 元素 | 实现 |
|---|---|
| 粗体 | `**text**` → `StyleSpan(BOLD)` |
| 斜体 | `*text*` / `_text_` → `StyleSpan(ITALIC)` |
| 删除线 | `~~text~~` → `StrikethroughSpan` |
| 行内代码 | `` `code` `` → 胶囊底 + 等宽字体 |
| 链接 | `[text](url)` → 可点击，走系统浏览器 |
| 行内公式 | `$...$` → `LatexRenderer.render()` |

### 27.3 标题样式

| 级别 | 字号 | 行高 |
|---|---|---|
| H1 | 26sp | `LINE_HEADING`（1.35） |
| H2 | 22sp | 同上 |
| H3 | 19sp | 同上 |
| H4 | 17sp | 同上 |
| H5 | 15.5sp | 同上 |
| H6 | 14.5sp | 同上 |

**上间距**：14dp；**下间距**：6dp。

### 27.4 代码块

```
┌─────────────────────────────┐
│ kotlin              复制      │  ← codeHeader 底色，CAPTION 字号
├─────────────────────────────┤
│ fun main() {                 │  ← codeBg 底色，13sp 等宽，LINE_CODE(1.45)
│     println("hi")            │
│ }                            │
└─────────────────────────────┘
```

| 部分 | 底色 | 说明 |
|---|---|---|
| 语言栏 | `codeHeader` | 内边距 5dp / 10dp，左右分布 |
| 正文区 | `codeBg` | 内边距 10dp / 12dp，横向可滚动 |

**圆角**：`Shape.SM`（12dp）整体
**复制按钮**：`accent-text` 色，`CAPTION` 字号，padding 2dp/6dp，圆角 4dp

**横向滚动，不自动换行** —— 代码换行会破坏缩进语义。

### 27.5 行内代码

| 属性 | 值 |
|---|---|
| 内边距 | 1dp / 5dp |
| 圆角 | **4dp** |
| 底色 | `codeBg` |
| 字色 | `codeOn` |
| 字体 | 等宽 |
| 字号 | `0.92em`（相对正文） |

### 27.6 表格

**可切换两种呈现**（`TableLayoutPref`）：

| 模式 | 说明 |
|---|---|
| 表格模式 | 标准行列，横向滚动 |
| 列表模式 | 每行转成「字段: 值」的键值对列表（窄屏友好） |

表格模式规格：

| 属性 | 值 |
|---|---|
| 单元格内边距 | 6dp / 10dp |
| 表头 | `backgroundColor = codeBg` + BOLD |
| 行分隔线 | 1dp `outline.color` |
| 末行 | 无底边线 |
| 窄屏 | 外层 `HorizontalScrollView`，不压缩列宽 |

### 27.7 引用块

| 属性 | 值 |
|---|---|
| 左边距 | 3dp 实线，颜色 `primary` |
| 内边距 | 6dp / 12dp |
| 底色 | `reasonBg` |
| 字色 | `reasonOn` |
| 圆角 | 右侧 `Shape.XS`（8dp） |

### 27.8 任务列表 checkbox

```
☑ 已完成项（删除线 + onSurfaceVariant）
☐ 未完成项
```

`marginLeft = -18dp`（抵消列表缩进）。

---

## 28. LaTeX 公式渲染

`core/md/LatexParser.kt`（604 行）+ `LatexRenderer.kt`（766 行）

**不是贴图、不是 WebView** —— 用 `ReplacementSpan` 在 Canvas 上真画。

### 28.1 节点类型

```kotlin
sealed class Node {
    data class Row(val items: List<Node>)           // 水平排列
    data class Text(val text: String)               // 文本
    data class Script(...)                          // 上下标
    data class Fraction(val num: Node, val den: Node)  // 分数
    data class Sqrt(val index: Node?, val body: Node)  // 根号
    data class BigOp(...)                           // Σ ∏ ∫
    data class Matrix(...)                          // 矩阵
    data class Delimited(...)                       // 定界符（可伸缩括号）
    data class Accent(val kind: AccentKind, val body: Node)  // 重音
    object Newline
}
```

### 28.2 各结构的绘制方式

| 结构 | 实现 |
|---|---|
| 分数 | 上下两行 + 中间横线 |
| 根号 | √ 字符 + 延展上划线（横线长度跟随被开方内容） |
| 上下标 | **缩小字号 + 调整基线** |
| 大型运算符 | Σ/∏/∫，上下限位置单独计算 |
| 矩阵 | 多行多列 + 左右括号 |
| 分段函数 | `cases`，左大括号 + 多行 |
| 定界符 | 括号随内容高度伸缩 |

### 28.3 支持的矩阵环境

| 环境 | 括号 |
|---|---|
| `pmatrix` | `( )` |
| `bmatrix` | `[ ]` |
| `Bmatrix` | `{ }` |
| `vmatrix` | `\| \|` |
| `Vmatrix` | `‖ ‖` |
| `cases` | `{` |

### 28.4 上下标为什么不用 `SuperscriptSpan`

**`SuperscriptSpan` 在中文行高下会飘** —— 中文字体的 ascent/descent
与拉丁字体不同，系统的上下标偏移量按拉丁字体算，套到中文行里就偏了。

所以必须**手动缩小字号 + 调整基线**。

### 28.5 占位字符的坑（复刻必读）

`ReplacementSpan` 需要挂在一个实际存在的字符上，这个字符的宽度会影响排版。

| 方案 | 结果 |
|---|---|
| 零宽空格 `\u200B` | ❌ 某些 ROM 上整块高度塌成 1px，公式完全看不见 |
| 全角空格 | ❌ 在 `getSize` 之外额外占宽，右侧留白 |
| **IDEAL 空格 `\u2002`** | ✅ 宽度适中，各类字体都正常参与排版 |

```kotlin
val start = sb.length
sb.append("\u2002")                                  // IDEAL 空格
sb.setSpan(MathSpan(node, color, textSizePx, display), start, sb.length,
    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
```

### 28.6 行内 vs 块级

| 类型 | 差异 |
|---|---|
| 行内 `$...$` | 上下限空间较小、字号跟随正文 |
| 块级 `$$...$$` | 上下限空间更多、字号更大 |

**绘制时改用宿主 `TextView` 的 `paint.textSize`**，
保证与正文完全一致，不出现公式比正文大或小的问题。

### 28.7 解析失败兜底

```kotlin
val node = runCatching { LatexParser.parse(latex) }
    .getOrElse { LatexParser.Node.Text(latex) }      // 原样显示源码，不崩
```

---

## 29. 模型接入（12 渠道）

`core/auth/`（29 文件 / 11,218 行）

### 29.1 渠道总表

| 渠道 | 厂商 | 登录 | 模型数 | 签到 | 续期 | baseUrl |
|---|---|---|---|---|---|---|
| `lobsterai` | 网易有道 | BROWSER | 7 | ✗ | ✓ | `https://lobsterai-server.youdao.com/api/proxy/v1` |
| `loomy` | 讯飞 | QRCODE | 7 | ✓ | ✗ | `https://loomyad.xunfei.cn/api/v1` |
| `cline` | — | DEVICE_CODE | 9 | ✗ | ✓ | `https://api.cline.bot/api/v1` |
| `minimax` | MiniMax | DEVICE_CODE | 2 | ✓ | ✓ | `https://agent.minimax.cn/mavis/api/v1/llm` |
| `raccoon` | 商汤 | QRCODE | 3 | ✓ | ✓ | `https://xiaohuanxiong.com/api/web/llm/v2` |
| `qoder` | Qoder | DEVICE_CODE | 5 | ✗ | ✓ | `https://api2.qoder.sh` |
| `qodercn` | Qoder | DEVICE_CODE | 3 | ✗ | ✓ | `https://api2-v2.qoder.com.cn` |
| `gemini` | Google | BROWSER | 4 | ✗ | ✓ | **空**（端点写死在 Wire 里） |
| `trae` | 字节跳动 | BROWSER | 19 | ✓ | ✓ | **空**（同上） |
| `zcode` | — | BROWSER | — | ✗ | ✗ | `https://zcode.z.ai/api/v1/zcode-plan` |
| `codebuddy` | — | BROWSER | 8 | ✗ | ✓ | **空**（从凭据 domain 取） |
| `officeace` | — | BROWSER | 4 | ✗ | ✓ | `https://officeace.cn-southwest-2.huaweicloud-agentarts.com` |

**登录方式统计**：`BROWSER` 7 个、`DEVICE_CODE` 3 个、`QRCODE` 2 个

### 29.2 baseUrl 三级回落（复刻要点）

```
① 显式配置的 baseUrl（用户可改）
② 凭据里的 domain 字段
③ ChannelSpec.baseUrl 兜底
```

**但专属协议（TRAE / Gemini / Qoder）不需要 baseUrl** —— 端点写死在各自的 Wire 里。

这是 13.8 的关键修复：

```kotlin
// ChannelChat 里那道「baseUrl 为空就拒绝发请求」的检查
// 对专属协议渠道是误伤
val needsBaseUrl = spec.wire != WireFormat.PROPRIETARY
```

**症状**：TRAE 账号登录完全正常（积分能查到、52 个模型列表也拉到了），
但一发消息就回「推理地址未知，请重新登录以获取域名」。按提示重登一百次也没用。

### 29.3 账号调度顺序

```
已启用 → 未冷静（冷却期外）→ 未过期 → 最久没用
```

失败账号进入**冷却期**，短暂停用，避免连续撞墙。

### 29.4 凭据模型

统一存成**一段 JSON 串**（不是裸 token）：

```json
{
  "access_token": "...",
  "refresh_token": "...",
  "expires_at": 1700000000000,
  "nickname": "...",
  "user_id": "...",
  "machine_id": "..."
}
```

**为什么不能只存 token**：登录后往往要同时保存多个字段，只存 token 会丢掉
「能不能续期」「什么时候过期」这些信息。

**过期时间口径**

```
① credential.expires_at（可能是秒/毫秒/ISO 串）
② 回落到解析 access_token 里的 JWT exp
③ 都没有 → 0（未知，不判过期）
```

### 29.5 自动续期

**8 个渠道支持**：LobsterAI / Cline / MiniMax / Raccoon / Qoder / QoderCN / Gemini / TRAE / CodeBuddy

**判定口径**：`expiresAt - now <= 10 分钟` 才刷。

**`expiresAt = 0`（未知）时绝不刷** —— 没有到期依据就换 token，
一旦失败会把本来能用的账号弄废。

**TRAE 的 refresh_token 是一次性轮换的**，新值必须写回，否则下次必失败。

**续期时保留 `machine_id` / `uid` / `nickname`** —— 整份覆盖会让设备指纹失效。

### 29.6 每日签到（4 渠道）

| 渠道 | 接口 | 关键细节 |
|---|---|---|
| Loomy | `/api/v1/user/daily` | `code` 是**字符串** `"000000"`，不是数字 |
| Raccoon | `/api/web/llm/v2/user/login_reward` | `granted=false` 表示已领过 → **算成功** |
| TRAE | `/trae/api/v2/ug/checkin_credits/claim` | 需完整设备指纹头；`9074` = 已领取 |
| MiniMax | `agent.minimax.cn` | 先查 status 再 claim，避免重复领；需 `timezone_id` |

### 29.7 三个专属协议

**TRAE**（`TraeWire.kt`，18,179 字节）

```
认证：Authorization: Cloud-IDE-JWT <token>
     + X-Cloudide-Token + X-Ide-Token（三处都读）

指纹头：X-App-Id / X-App-Version / X-Ide-Version / X-Ide-Version-Code
       X-Device-Type / X-OS-Version / X-Device-Brand / X-Uid
       X-Machine-Id（由 machineId 派生的轮换值）
       X-Device-Id（15 位数字派生）

请求体：messages[].content 要包成 [{type:"text",text:"..."}]
       必须补 config_name 与 function（决定上游路由）

SSE：自定义事件名 output / token_usage / done / error
```

**设备指纹派生**（必须逐字节一致）

```
seededStream(seed, salt, n) =
  重复 SHA256("salt:seed" + 大端计数器) 直到够 n 字节

deriveDeviceId15(uid)      → devid 盐，15 字节，每字节 % 10 → 15 位数字
deriveMarketUserId(uid)    → market 盐，16 字节 → 格式化成 UUID v4
deriveSessionId(uid)       → sess 盐，32 字节 → hex
deriveRotatingMachineId(base, generation) → 按代次轮换
```

**验证过的样例**：uid `1234567890` →
`deviceId15 = 960558132505162`、`marketUserId = 110360e7-3e4b-4b9f-ac4c-b05201907125`

**Gemini**（`GeminiWire.kt`，14,070 字节）

```
端点：https://daily-cloudcode-pa.googleapis.com
     /v1internal:streamGenerateContent?alt=sse
     （失败再试 .sandbox.googleapis.com）

身份头：User-Agent: antigravity/4.3.0 (cmdc-pak)
       x-client-name: antigravity
       x-client-version: 4.3.0
       x-machine-id: cmdc-pak
       x-vscode-sessionid: proxy

项目号：POST /v1internal:loadCodeAssist
       body: {"metadata":{"ideType":"ANTIGRAVITY"}}
       取 cloudaicompanionProject，或 currentTier.cloudaicompanionProject
       拿不到用默认 aicode-consumers

请求体：{"model": 上游名, "project":..., "request": {...}, "requestId":...}
       request.contents[].role 只有 user / model
       request.systemInstruction 单独放系统提示
       request.generationConfig.thinkingConfig.includeThoughts = true
                                   .thinkingBudget = tier 决定

响应：外层包一层 {"response": {...}}
     parts[] 里 thought:true 的是思考，其余是正文
     usageMetadata 取 totalTokenCount 最大的那帧
```

**Gemini 的档位走模型名后缀**（不是请求体字段）：

| 档位 | 后缀 | thinkingBudget |
|---|---|---|
| low | `-low` | 1000 |
| medium | `-medium` | 4000 |
| high | `-high` | 10000 |
| tiered | `-tiered` | -1（上游自适应） |

**Qoder**（`QoderWire.kt` + `QoderCrypto.kt` + `QoderWasmHost.kt`）

```
加密层：WASM（qoder-auth-wasm.wasm）
       产出 Authorization: Bearer COSY.<载荷>.<签名>
       headers 必须原样透传，用普通 Bearer 覆盖会 403 Signature invalid

信封层：上游把内容再包一层 {"body": "<内层>"}
       夹杂心跳帧（空串 / 无 choices 的纯对象）
       unwrapEnvelope 负责区分 正文 / 心跳 / [DONE]

requestBody 的 model_config 10 个字段一个都不能少：
  key / display_name / model / format / is_vl / is_reasoning
  api_key / url / source / max_input_tokens
```

**WASM 宿主**：Android 用隐藏 WebView（WebAssembly 需 API 28+）。
**通信不能用 `evaluateJavascript` 返回值** —— 它只做 JSON 序列化，
遇到 Promise 会返回 `{}`，表现为「组件莫名其妙初始化失败」且无错误信息。
必须走 `JavascriptInterface` 回调 + `CountDownLatch`。

### 29.8 风险告知门禁

首次接入任何渠道时强制弹出风险说明，**不勾选不放行任何操作**。

四条风险：
1. 使用非官方客户端可能违反服务条款，账号可能被限制/封禁
2. 部分渠道部署了反自动化机制，上游随时可能改动导致失效
3. 本应用只转发请求，不参与计费，额度由厂商决定
4. 用户自行承担账号损失、额度损失

---

## 30. AI 工具集（19 个）

`core/agent/`（11 文件 / 3,372 行）

### 30.1 完整工具清单

| 类别 | 工具 | 参数 |
|---|---|---|
| **文件** | `list_files` | path, recursive |
| | `read_file` | path, offset, limit |
| | `write_file` | path, content, append |
| | `edit_file` | path, old_string, new_string, replace_all |
| | `glob_files` | pattern, path |
| | `grep_files` | pattern, path, include |
| | `delete_file` | path |
| | `archive` | action(zip/unzip), path, sources, dest |
| **命令** | `run_script` | script, lang(python/sh) |
| | `run_background` | command, label |
| | `job_output` | task_id |
| | `job_kill` | task_id |
| | `job_list` | — |
| **联网** | `web_search` | query |
| | `research` | question |
| | `fetch_url` | url |
| | `weather` | location, days |
| **任务** | `todo_write` | todos[] |
| | `present_file` | path, note |
| **记忆** | `memory_add` | text, tags |
| | `memory_search` | query, limit |

### 30.2 权限四档

| 档位 | id | 可读 | 可写 | 越出工作区 | 联网 |
|---|---|:-:|:-:|:-:|:-:|
| 仅读取（默认） | `read` | ✓ | ✗ | ✗ | ✓ |
| 工作区修改 | `workspace` | ✓ | ✓ | ✗ | ✓ |
| 完全权限 | `full` | ✓ | ✓ | ✓ | ✓ |
| 对话模式 | `chat` | ✗ | ✗ | ✗ | ✓ |

**过滤规则**

```kotlin
val execTools = setOf(RUN_SCRIPT.name, RUN_BACKGROUND.name, JOB_KILL.name)

val base = when (permission) {
    // 对话模式：只给联网类（13.9 收紧）
    ToolPermission.CHAT       -> ALL.filter { it.needsNet }
    ToolPermission.READ_ONLY  -> ALL.filter { !it.mutates }
    ToolPermission.WORKSPACE  -> ALL.filter { it.name !in execTools }
    ToolPermission.FULL       -> ALL
}
return if (webEnabled) base else base.filter { !it.needsNet }
```

**为什么按权限过滤发生在「声明阶段」而不是「执行阶段」**：

> 只读模式下，如果还把 `write_file` 列给模型看，它会一次次尝试调用、
> 一次次被拒绝 —— 既浪费 token，也让对话变得莫名其妙。
> 正确做法是**根本不告诉它有这么个工具存在**。

### 30.3 工具调用协议

**标记格式**（我们自己约定的，走正文通道）

```
[[TOOL: 工具名 {"参数": "值"}]]
```

**为什么用正文标记而不是标准 `tool_calls`**：

> 第三方渠道（MiniMax / Qoder / Gemini / Trae…）走本项目自己的
> `ChannelClient`，那里完全没有解析 `tool_calls` 的代码，
> 且很多渠道本身不支持 function calling。
> 用正文标记一处改动就能覆盖「官方 API + 全部渠道」。

**双方言兼容**：部分渠道（实测 MiniMax）会自发吐 XML 风格：

```xml
<tool_call>{"name":"...","arguments":{...}}</tool_call>
```

两种都要认，否则标记会原样漏进气泡。

**正则**

```kotlin
// 完整标记
private val FULL = Regex(
    """\[\[TOOL:\s*([A-Za-z_][A-Za-z0-9_]*)\s*(\{[\s\S]*?\})?\s*\]\]"""
)

// XML 方言
private val XML_CALL = Regex(
    """<tool_call>\s*(\{[\s\S]*?\})\s*</tool_call>""",
    RegexOption.IGNORE_CASE,
)

// 只认前缀，判断「是不是开始输出了」
private val PARTIAL = Regex("""\[\[\s*T?O?O?L?:?[^\]]*$|</?tool_call[^>]*$""")
```

### 30.4 工具执行结果回灌

**用 `role = "user"` 而不是 `assistant`**：

> 以 assistant 插入会让模型以为「这是我说的」，于是它不认这个结果，
> 甚至反过来否认自己做过。

**成功时的回灌文案**

```
【工具执行结果】{name}：
{output}

以上是工具真实返回的内容。请据此继续完成用户的请求；
如果还需要更多操作可以继续调用工具，否则直接给出结论。
```

**失败时的回灌文案**（自动修复引导，12.2 新增）

```
【工具执行结果】{name}：
{output}

这一步失败了，但**不要就此停下**。
请检查上面的错误信息，自己修正后重试：
· 如果是「文件不存在」→ 先用 list_files 看看实际有哪些文件，
  用真实存在的路径再试一次
· 如果是「不是目录」→ 那个路径其实是文件，
  想列目录的话改用它的父目录，或者直接用 read_file
· 如果是「拒绝访问工作区外」→ 路径越界了，改成工作区内的相对路径
· 如果是参数问题 → 对照工具说明里的参数表重新填
如果确认这个操作本来就做不到，再向用户说明原因。
```

> 以前这里只写「失败了」，模型往往就此停手、转而向用户道歉 ——
> 但大多数失败它自己能修：路径写错、漏了父目录、参数名拼错。

### 30.5 工具循环上限

| 常量 | 值 | 说明 |
|---|---|---|
| `AgentLoop.maxRounds` | **12** | 单轮最多几次工具调用 |
| `settings.maxToolRounds` | 1 - 40（可配） | 实际使用值 |

到上限时明确告知：

```
（已连续执行 12 次工具调用，达到上限，先停在这里。
如果事情还没做完，可以让我继续。）
```

**为什么必须设上限**：模型可能陷入循环（读 A 发现线索 → 读 B → 又回头读 A），
没有上限一次请求能烧掉几十万 token。

### 30.6 交接看门狗（13.9.2）

交接后 90 秒内必须看到工具步骤增长，否则强制收尾。

```kotlin
private fun scheduleToolWatchdog(convId: String, msgId: String) {
    val baseline = toolSteps.size
    ui.postDelayed({
        if (toolSteps.size > baseline) return@postDelayed   // 工具跑了，收工
        toolTakeover = false
        runningTool = null
        finishStream(ok = false, err = "工具调用没有返回结果（等待超时）。已停止本轮，可以再发一次消息。")
    }, 90_000)
}
```

**90 秒的依据**：`run_script` / `research` 这类工具本身可能跑 60 秒以上，
定太短会误杀正常的长任务。

### 30.7 多个工具调用的排队（13.9.2）

模型有时在同一条消息里连着输出多个 `[[TOOL: ...]]`。
一轮只执行一个（多工具并行会让结果回灌顺序错乱），但**剩下的不能丢**：

```kotlin
if (calls.size > 1) {
    queuedToolCalls.clear()
    queuedToolCalls.addAll(calls.drop(1))
}

// runToolCall 收尾时消费
val nextQueued = queuedToolCalls.removeFirstOrNull()
if (nextQueued != null) {
    runToolCall(...)      // 接着执行，不必再向模型要一轮
    return
}
```

**丢掉会怎样**：那些标记夹在正文中间被 `strip` 剥掉，前后两段文字被缝在一起，
表现为「句子断裂 + 乱码」。

### 30.8 Python 运行时

- 可下载内置版（约 60~80 MB，装到应用内部，卸载即清）
- 也可复用用户已装的 Termux Python（自动检测，不占额外空间）
- `run_script` 支持 `lang="python"` 与 `lang="sh"`

**失败时的引导文案**：不要反复重试 —— 告诉用户去
「设置 → 高级 → Python 运行环境」下载，并把逻辑改写成 sh 能做的方式。

### 30.9 路径越界的可执行提示

`ToolExecute.escapeHint()` —— 按情况给出**不同对策**：

| 情况 | 提示 |
|---|---|
| 权限不够 | 说明当前档位 + 告诉用户该切哪一档 + 提示「先 list_files 看看工作区」 |
| 完全权限但落在禁区（`/data` `/system` `/proc` `/dev`） | 「这个位置永远不开放」 |
| 完全权限但路径只是写错 | 「自己就能改」 |

> 以前只说「拒绝访问工作区外的路径」，模型不知道该怎么办，
> 于是反复试同一个路径、反复失败 —— 用户看到的是「它在原地打转」。

### 30.10 工作区文件系统

`core/workspace/WorkspaceFs.kt`（16,415 字节）

**核心约束**：所有路径解析都必须经过 `resolve()`，它会拦截越界。

```kotlin
fs.resolve(path)        // 相对路径 → 绝对 File，越界抛 WorkspaceEscapeException
WorkspaceStore.DEFAULT_ID = "_default"
WorkspaceFs.humanSize(bytes)   // 1024 → "1.0 KB"
```

**为什么只存相对路径**：应用重装或换设备后绝对路径会变，相对路径不会。

---

## 31. 文档读写

`core/doc/`（3 文件 / 1,096 行）

### 31.1 读取（13 种格式）

| 格式 | 方式 |
|---|---|
| `docx` | 自研 OOXML 解析（取 `word/document.xml` 的段落与表格） |
| `doc` | Apache POI `HWPFDocument` |
| `xlsx` | 自研 OOXML 解析（`sharedStrings` + `sheet*.xml`） |
| `xls` | POI `HSSFWorkbook` |
| `pptx` | 自研 OOXML 解析（逐 slide 取文本） |
| `ppt` | POI `HSLFSlideShow` |
| `pdf` | 自研文本流提取（含 Flate 解压） |
| `md` / `txt` / `json` / `html` / `htm` | 直接读 |
| `csv` | 按行/逗号解析 |

**软硬限制**：单次读取上限 2000 行；超出时截断并给 `note` 说明。

### 31.2 生成（3 种，手写 OOXML）

**关键：不是改扩展名的纯文本，是手写 OOXML。**

> 如果只是把文本存成 `.docx`，Office 打开时会报「文件已损坏」。

`OoxmlWriter.kt`（27,129 字节）

**docx 必需部件**

```
[Content_Types].xml
_rels/.rels                        → word/document.xml
word/document.xml
word/_rels/document.xml.rels       → 空表
word/styles.xml
```

**xlsx 必需部件**

```
[Content_Types].xml
_rels/.rels                        → xl/workbook.xml     ← 关键！
xl/workbook.xml
xl/_rels/workbook.xml.rels         → 各 sheet + styles
xl/styles.xml                      （fills 必须 ≥ 2，第二项 gray125）
xl/worksheets/sheetN.xml
```

**pptx 必需部件**

```
[Content_Types].xml
_rels/.rels                        → ppt/presentation.xml ← 关键！
ppt/presentation.xml
ppt/_rels/presentation.xml.rels    → master + 各 slide + theme
ppt/slideMasters/slideMaster1.xml
ppt/slideMasters/_rels/slideMaster1.xml.rels  → layout + theme  ← 两条都要！
ppt/slideLayouts/slideLayout1.xml
ppt/slideLayouts/_rels/slideLayout1.xml.rels  → master
ppt/theme/theme1.xml
ppt/slides/slideN.xml
ppt/slides/_rels/slideN.xml.rels   → layout
```

**三个「打开即损坏」的陷阱（13.9.1 修复）**

| # | 错误 | 后果 |
|---|---|---|
| ① | 三种格式共用 `_rels/.rels`，内容是 docx 的 `word/document.xml` | xlsx / pptx 指向不存在的部件 |
| ② | `slideMaster1.xml.rels` 用空表，但母版里有 `<p:sldLayoutId r:id="rId1"/>` | pptx 引用悬空 |
| ③ | `styles.xml` 的 `<xf/>` 缺 `fontId` `fillId` `borderId`；`fills` 只有一项 | xlsx 样式表非法 |

### 31.3 Markdown → 文档映射

| 格式 | 映射规则 |
|---|---|
| **docx** | `# 标题` → `Heading1`；`- 项` → 项目符号；其余 → 正文 |
| **xlsx** | `\| a \| b \|` → 单元格；`## 表名` → 开新 sheet；`---` 丢弃 |
| **pptx** | `---` → 分页；每页第一段 → 标题，其余 → 正文 |

### 31.4 XML 转义（必须正确实现）

```kotlin
private fun esc(s: String): String {
    val escaped = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
    // XML 1.0 不允许的控制字符，逐字符过滤（保留 \t \n \r）
    val sb = StringBuilder(escaped.length)
    for (ch in escaped) {
        val ok = when (ch) {
            '\t', '\n', '\r' -> true
            else -> ch.code >= 0x20 && ch.code != 0x7F
        }
        if (ok) sb.append(ch)
    }
    return sb.toString()
}
```

**⚠️ 不要用正则做控制字符过滤**：源码里若写成 `Regex("[\\x00-\\x08...]")`，
在 Kotlin 字符串里 `\\` 是**字面反斜杠**，这个正则实际匹配的是
`\` `x` `0` `8` 这些字符，而不是 0x00-0x1F —— 它会把正文里所有反斜杠删掉。
`C:\temp\a.txt` 变成 `C:tempa.txt`。

### 31.5 pptx 幻灯片 id

```kotlin
// 幻灯片 id 必须 >= 256（OOXML 约定）
append("<p:sldId id=\"").append(255 + i).append("\" r:id=\"rId").append(i + 1).append("\"/>")
```

`255 + i` 从 256 起（i=1），合规。母版/布局的 id 用 2147483648/2147483649，区间分开。

### 31.6 xlsx 表格名称净化

Excel 对 sheet 名的硬性规则：不能含 `: \ / ? * [ ]`，长度 ≤ 31，不能为空。

```kotlin
private fun sanitizeSheetName(raw: String): String {
    val cleaned = raw.replace(Regex("""[:\\/?*\[\]]"""), "_").trim()
    return cleaned.ifBlank { "Sheet" }.take(31)
}
```

**模型很爱写 `## 表[1]` 这种标题** —— 名字里带方括号时 Excel 会直接拒绝打开文件。

### 31.7 xlsx 分表逻辑（懒创建）

```kotlin
val sheets = mutableListOf<Sheet>()
fun currentSheet(): Sheet = sheets.lastOrNull() ?: Sheet("Sheet1").also { sheets.add(it) }
```

> **不能**`mutableListOf(Sheet("Sheet1"))` 然后遇到 `## 表名` 就 add ——
> 那样 Sheet1 永远是空的，内容全在「表名」那张表里。

---

## 32. 语音

`core/voice/VoiceOutput.kt`（253 行）+ `core/api/ApiTtsClient.kt`（12,316 字节）

### 32.1 两种 TTS 后端

| 后端 | 端点 | 返回 |
|---|---|---|
| 小米 MiMo | `/chat/completions` | base64 音频 |
| OpenAI 及兼容 | `/audio/speech` | 二进制音频 |

> MiMo 的 TTS 走 chat 接口，不是标准 `/audio/speech` —— 这个差异必须单独分支处理。

### 32.2 播放控制（`TtsPlayBar`）

| 能力 | 说明 |
|---|---|
| 播放 / 暂停 | `pause()` / `resume()` |
| 停止 | `stop()` |
| 进度条 | `positionMs` / `durationMs` |
| 真实播放状态 | `isReallyPlaying()`（不只查 `isPlaying` 标志） |

### 32.3 朗读前清洗

代码块、行内代码、链接语法、表情占位符全部剥离：

```kotlin
s = s.replace(Regex("```[\\s\\S]*?```"), " 代码块 ")     // 代码块念「代码块」
// 行内代码同样处理
// 去掉表情占位符 [表情:xxx]
```

**理由**：读代码没意义，念出一堆符号只会干扰理解。

### 32.4 音频缓存

| 能力 | 说明 |
|---|---|
| 缓存目录 | `cacheDir/tts` |
| 清理 | `cleanOldFiles()` 按时间清理 |

---

## 33. 会话与数据

`core/store/`（8 文件 / 2,281 行）

### 33.1 会话存储

`ConversationStore.kt`（17,639 字节）

| 能力 | 说明 |
|---|---|
| 列表 | `summaries()` 返回轻量摘要（不含消息体） |
| 读取 | `load(id)` |
| 保存 | `save(conv)` |
| 追加消息 | `appendMessage(id, msg)` |
| 重命名 | `rename(id, title)` |
| 删除 | `remove(id)` |
| 交付物 | `addDeliverable(id, deliverable)` |
| 全部导出 | `exportAll()` |

**原子写入**：先写 `.tmp` 再 rename，崩溃不留半截文件。
**文件损坏时不覆盖** —— 当作空库但真实数据还在文件里可手动找回。

### 33.2 文件夹分组

`FolderStore.kt`（3,948 字节）+ `ui/chat/FolderDrawer.kt`（604 行）

支持手动归类、拖拽、重命名。

### 33.3 导出（4 文件 / 1,289 行）

| 出口 | 文件 | 说明 |
|---|---|---|
| 单条会话 Markdown | `ConversationMarkdownExporter` | 思考过程折进 `<details>` |
| 快速导出 | `QuickExporter`（9,182 字节） | 批量 |
| 设置导出 | `SettingsExporter`（19,452 字节） | 逐项校验后序列化 |
| 设置导入 | `SettingsImporter`（21,638 字节） | 合并策略，不覆盖 |

### 33.4 存储统计

`StorageStats.kt`（10,351 字节）—— 按类别统计占用（会话 / 附件 / 字体 / 语音缓存 / 壁纸）。

### 33.5 用量与计费

`UsageStore.kt`（9,352 字节）+ `Pricing.kt`（9,233 字节）

| 能力 | 说明 |
|---|---|
| 按 provider 累计 | 记录每次调用的 token 与费用 |
| 费用估算 | 按模型倍率 × token |
| 货币 | CNY / USD 可切 |

### 33.6 反馈存储

`FeedbackStore.kt` —— 赞/踩状态，`UP` / `DOWN` / 清除。

### 33.7 长期记忆

`core/memory/AgentMemory.kt`（167 行）

- `memory_add` / `memory_search` 两个工具
- 简单的子串匹配检索（不区分大小写）
- 单条 ≤ 600 字

---

## 34. 网关

`core/gateway/`（4 文件 / 1,405 行）—— 把手机变成 OpenAI 兼容 API 服务器。

### 34.1 端点

```
POST /v1/chat/completions
POST /v1/responses
GET  /v1/models
```

### 34.2 鉴权

同时接受两种请求头：

```
Authorization: Bearer <token>
x-api-key: <token>
```

### 34.3 局域网访问

`LanRelay.kt`（13,546 字节）负责局域网转发，
其他设备可用 `http://手机IP:端口/v1` 直接调用。

**注意**：需要 `INTERNET` + 局域网可达，部分路由器的「AP 隔离」会拦。

---

# 附录

## 35. 复刻检查清单

按此清单逐项核对，可以保证功能与观感一致。

### 35.1 设计系统

- [ ] `WeilianTokens` 的 32 个颜色字段，浅/深两套完整
- [ ] `Shape` 6 档圆角，代码里无字面量圆角
- [ ] `Space` 7 档 + 6 个语义间距
- [ ] `Type` 8 档 UI 字号 + 6 档 Markdown 字号 + 3 个行高
- [ ] `Motion` 3 档时长 + 2 条曲线
- [ ] `colorsFor(dark, themeColor)` 的推导表逐项一致
- [ ] `dp()` / `dpF()` / `alpha()` 扩展函数

### 35.2 动效

- [ ] 11 个动画原语的参数逐个核对
- [ ] `fadeInBlock` 是 4dp / 200ms（不是 12dp / 250ms）
- [ ] `pressBounce` 先回调后动画
- [ ] 列表错峰只前 8 行、每行 35ms
- [ ] 径向菜单 ＋ 旋转 45°，收起 140ms / 展开 180ms
- [ ] chevron 收起时旋转 180°

### 35.3 外观

- [ ] 聊天页视图树顺序（顶栏 → 消息区 → 时间线 → 输入区）
- [ ] 顶栏三区 FrameLayout、标题 `marginStart = 60dp`
- [ ] 圆形按钮 40dp、`Shape.FULL`
- [ ] 输入药丸 24dp 圆角 + 0.72 alpha + 0.4 描边
- [ ] 工具行毛玻璃 20dp 圆角 + 0.62 alpha
- [ ] chip 高 32dp、激活用 `primary` 实色
- [ ] 模型名在 toolRow 最后
- [ ] 用户气泡 16dp 圆角、`maxW = min(76% 屏宽, 屏宽-64dp)`
- [ ] AI 正文无气泡底、`MATCH_PARENT`
- [ ] 思考块限高 40% 屏高
- [ ] 工具时间线内联在气泡上方
- [ ] 上下文环 20dp、三段变色（75% / 90%）
- [ ] FAB 56dp、elevation 4dp、用 TextView 画 ＋

### 35.4 功能

- [ ] 12 渠道定义（baseUrl / models / checkin / refresh 逐个核对）
- [ ] baseUrl 三级回落，PROPRIETARY 不需要 baseUrl
- [ ] 账号调度顺序：已启用 → 未冷静 → 未过期 → 最久没用
- [ ] 续期 10 分钟提前量，`expiresAt=0` 不刷
- [ ] 签到 4 渠道的各自细节（Loomy 字符串码、Raccoon granted=false 算成功）
- [ ] 19 个工具的参数表
- [ ] 权限四档过滤规则
- [ ] `[[TOOL: ...]]` + `<tool_call>` 双方言
- [ ] 结果回灌用 `role = "user"`
- [ ] 12 轮上限 + 90 秒看门狗
- [ ] 多工具排队不丢
- [ ] 增量渲染的三个数值上限（3000 / 4000 / 64）
- [ ] Markdown 块级 + 行内元素完整
- [ ] LaTeX 的 6 种矩阵 + 上下标手动基线
- [ ] OOXML 三个格式的必需部件齐全
- [ ] `esc()` 不用正则过滤控制字符

### 35.5 主题生效

- [ ] `WeilianTheme.themeStamp` 版本戳
- [ ] `ScaledActivity.onResume` 四级检查顺序
- [ ] `applyChrome()` 在 onCreate 调用
- [ ] 系统栏透明 + `WindowInsetsControllerCompat`
- [ ] 字体双层注入（Factory2 + OnGlobalLayoutListener）
- [ ] 界面缩放改 `densityDpi`

---

## 36. 已知缺口

| 项 | 说明 |
|---|---|
| TTS 需联网 | 走各家语音 API，不是本地引擎 |
| Python 要单独下载 | 首次用 `run_script` 会提示，约 60~80 MB |
| `MANAGE_EXTERNAL_STORAGE` | 为读写工作区，部分应用商店不接受 |
| 版本号与 SDK 不符 | 需求写「Android 7.1」，实际 `minSdk 26`（8.0） |
| 渠道非官方 | 12 个里多数未获官方授权，账号风险自负（应用内有告知） |
| 文档生成不支持列宽自适应 | xlsx 长文本会被截断显示 |
| `AgentLoop` 是死代码 | ChatActivity 自己实现了一套循环，`AgentLoop.kt` 未被调用 |

---

## 附录 A：关键文件对照

| 领域 | 文件 | 字节 / 行数 |
|---|---|---|
| 聊天主界面 | `ui/chat/ChatActivity.kt` | 4,782 行 |
| 消息气泡 | `ui/chat/MessageBubbleBuilder.kt` | 1,453 行 |
| 会话列表 | `ui/chat/ConversationListActivity.kt` | 1,440 行 |
| 设计令牌 | `ui/design/WeilianTokens.kt` | 13,166 B |
| 动效原语 | `ui/design/WeilianMotion.kt` | 196 行 |
| 主题管理 | `ui/design/WeilianTheme.kt` | 136 行 |
| 缩放基类 | `ui/design/ScaledActivity.kt` | 195 行 |
| 背景系统 | `ui/design/PageBackground.kt` | 203 行 |
| 背景存储 | `core/store/BackgroundStore.kt` | 20,955 B |
| 渠道定义 | `core/auth/Channels.kt` | 1,188 行 |
| 渠道登录 | `core/auth/ChannelLogin.kt` | 1,168 行 |
| TRAE 协议 | `core/auth/TraeWire.kt` | 18,179 B |
| Gemini 协议 | `core/auth/GeminiWire.kt` | 14,070 B |
| Qoder 协议 | `core/auth/QoderWire.kt` | 15,247 B |
| HTTP 客户端 | `core/api/ApiClient.kt` | 720 行 |
| TTS 客户端 | `core/api/ApiTtsClient.kt` | 12,316 B |
| 工具执行 | `core/agent/ToolExecutor.kt` | 859 行 |
| 工具注册 | `core/agent/ToolRegistry.kt` | 21,980 B |
| 工具协议 | `core/agent/ToolProtocol.kt` | 12,372 B |
| Agent 循环 | `core/agent/AgentLoop.kt` | 180 行 |
| Python 运行时 | `core/agent/PythonRuntime.kt` | 702 行 |
| Markdown 解析 | `core/md/MarkdownParser.kt` | 15,127 B |
| Markdown 渲染 | `core/md/MarkdownRenderer.kt` | 784 行 |
| 增量渲染 | `core/md/IncrementalMarkdown.kt` | 586 行 |
| LaTeX 解析 | `core/md/LatexParser.kt` | 604 行 |
| LaTeX 绘制 | `core/md/LatexRenderer.kt` | 766 行 |
| OOXML 生成 | `core/doc/OoxmlWriter.kt` | 27,129 B |
| 文档读取 | `core/doc/DocumentReader.kt` | 14,061 B |
| OpenAI 网关 | `core/gateway/OpenAiGateway.kt` | 764 行 |
| 设置存储 | `core/store/SettingsStore.kt` | 582 行 |
| 会话存储 | `core/store/ConversationStore.kt` | 17,639 B |
| 状态栏 | `ui/widget/ChatStatusBar.kt` | 5,145 B |
| 上下文环 | `ui/widget/ContextRingView.kt` | 3,573 B |
| 工具时间线 | `ui/chat/ToolTimeline.kt` | 14,410 B |
| 交付卡片 | `ui/chat/DeliverableCard.kt` | 7,738 B |
| 底部抽屉 | `ui/design/component/WeilianSheetDialog.kt` | 24,167 B |

---

*本文档基于 `13.9.2-weilian` 源码实测编写，行数为 `wc -l` 实际统计，字节数为文件实际大小。*

---

## 附录 B：用户可见文案全集

复刻时文案必须逐字一致 —— 差一个字观感就不对。

### B.1 聊天页工具行

| 位置 | 文案 |
|---|---|
| 深度思考 chip | `深度思考` |
| 联网搜索 chip | `联网搜索` |
| 权限 chip | `权限 ${label}`，label ∈ {`仅读取`, `工作区修改`, `完全权限`, `对话模式`} |
| 上下文 chip | `上下文 开` / `上下文 关` |
| 模型名 chip | 模型别名或原始 id |

### B.2 输入区

| 位置 | 文案 |
|---|---|
| 输入框 placeholder | 见 B.4（随供应商变化） |
| 生成中状态 | `正在{动作}…`，动作见 20.5 |
| 停止提示 | `生成中，请稍候` |

### B.3 顶栏

| 位置 | 文案 |
|---|---|
| 默认标题 | `新对话` |
| 副标题 | 供应商名称（如 `DeepSeek 深度求索`） |

### B.4 输入框 placeholder（按供应商）

```kotlin
private fun inputHint(): String =
    when (preset.id) {
        "deepseek" -> "与 DeepSeek 对话…"
        "mimo"     -> "与 MiMo 对话…"
        ...
        else       -> "发消息…"
    }
```

### B.5 思考块标签

| 状态 | 文案 |
|---|---|
| 思考中 | `收起思考 · {秒}s` |
| 已完成 | `收起思考 · {秒}s` |
| 无耗时 | `收起思考` |
| 收起态 | `思考过程 · {秒}s` / `思考过程` |

秒数格式：`%.1f s`（一位小数，注意 `s` 与数字之间有空格）

### B.6 消息操作

| 操作 | 文案 / contentDescription |
|---|---|
| 重试 | `重试` |
| 版本角标 | `查看版本历史，共 {n} 版` |
| 版本翻页 | `{cur} / {total}` |
| 版本面板标题 | `版本历史` |
| 交付打开 | `打开` |

### B.7 设置页文案

**显示页**

| 项 | 文案 |
|---|---|
| 区块 | `内容显示` |
| 外观模式 | `外观模式`（选项：`浅色` / `深色` / `跟随系统`） |
| 字号 | `正文字号 {sp}sp` |
| 缩放 | `缩放 {pct}%` |
| 渐显 | `流式渐显动画` |
| 用量 | `显示用量` |
| 费用 | `显示费用估算` |

**模型参数页**

| 项 | 文案 |
|---|---|
| 温度档位 | `0.3 严谨` / `0.7 平衡` / `1.0 标准` / `1.3 发散` |
| 思考强度 | `思考强度`，选项：`低` / `中` / `高` / `极高` / `服务商默认` |
| 深度思考 | `深度思考` |
| 实时思考 | `实时显示思考过程` |
| 上下文条数 | `上下文条数`，选项：`最近 10 条` / `最近 20 条` / `最近 30 条` / `最近 50 条` / `不限` |

**外观页**

| 项 | 文案 |
|---|---|
| 标题 | `外观` |
| 主题模式 | `主题色`（当前：`当前：跟随主题色` / `当前：配色「{name}」`） |
| 字体 | `使用系统默认字体` / `导入 .ttf` / `已导入自定义字体` |
| 壁纸 | `昔涟壁纸 ▸` / `昔涟壁纸 ▾` / `关闭` |
| 背景色 | 8 名称：`默认` / `粉` / `紫` / `蓝` / `青` / `墨绿` / `橙` / `红` / `灰` |
| 模糊 | `模糊` |
| 浓度 | `浓度` |
| 缩放 | `缩放` |
| 位置 | `左右位置` / `上下位置` |
| 恢复 | `恢复默认` |

**提示语**

| 场景 | 文案 |
|---|---|
| 字体导入成功 | `字体已导入` |
| 字体无效 | `不是有效的字体文件` |
| 恢复系统字体 | `已恢复系统字体` |
| 切主题色 | `已切换：跟随主题` / `已设为自定义背景` |
| 关壁纸 | `已关闭壁纸` |

### B.8 工具时间线文案

| 场景 | 文案 |
|---|---|
| 执行中 | `执行中…` |
| 任务数 | `{n} 项` |
| 完整显示 | `已显示全部` |

### B.9 状态栏

| 项 | 格式 |
|---|---|
| 速度 | `{x} tok/s` |
| 费用（CNY） | `¥{0.0000}` |
| 费用（USD） | `${0.0000}` |
| token | `{n} tok` / `{x}K tok` / `{x}M tok` |
| 缓存 | `缓存 {pct}%` |
| 上下文 | `{pct}%` |

### B.10 风险告知（四条）

| # | 标题 | 正文要点 |
|---|---|---|
| 1 | 账号风险 | 非官方客户端登录可能违反服务条款，账号可能被限制、要求重新验证甚至封禁 |
| 2 | 接口稳定性 | 部分渠道部署了反自动化机制（验证码、设备指纹、协议签名），上游随时可能改动 |
| 3 | 额度与计费 | 本应用只转发请求，不参与计费。额度、积分、签到奖励由厂商决定与结算 |
| 4 | 数据与隐私 | 凭据加密保存在本机，不上传任何服务器；对话内容仅在你与渠道之间传输 |

**协议勾选文案**

```
我已阅读并理解上述风险，并同意自行遵守各渠道的服务条款。
```

### B.11 错误提示

| 场景 | 文案 |
|---|---|
| 无 API Key | `请先在设置中填入 API Key` |
| 生成中再发 | `生成中，请稍候` |
| 工具达上限 | `已执行 {n} 次工具调用，先停在这里` |
| 工具超时 | `工具调用没有返回结果（等待超时）。已停止本轮，可以再发一次消息。` |
| Python 缺失 | `需要在 设置 → 高级 → Python 运行环境 里下载` |
| 工作区越界 | `当前是「{档位}」模式，只能在工作区内操作。` |

---

## 附录 C：图标资源清单

`res/drawable/` 下使用的图标（全部为矢量或简单 path）：

| 资源名 | 用途 |
|---|---|
| `ic_arrow_back` | 返回 |
| `ic_add` | ＋ 附件 |
| `ic_send_plane` | 发送 |
| `ic_stop` | 停止 |
| `ic_chevron_down` | 回到底部 |
| `ic_chevron_up` | 思考块折叠箭头 |
| `ic_search` | 搜索 |
| `ic_settings_gear` | 设置 |
| `ic_export_folder` | 导出 |
| `ic_folder` | 工作区 / 文件夹 |
| `ic_file` | 文件 |
| `ic_edit` | 重命名 / 修改 |
| `ic_chat_plus_square` | 新建对话 |
| `ic_copy` | 复制 |
| `ic_share` | 分享 |
| `ic_speak` | 朗读 |
| `ic_thumb_up` | 点赞 |
| `ic_thumb_down` | 点踩 |
| `ic_database` | 用量 |
| `ic_regenerate` | 重新生成 |
| `ic_globe` | 联网 |
| `ic_clock` | 时间 / 后台任务 |

### C.1 自绘替代（不用 drawable）

以下位置**刻意用字符代替图标**，避免不同机型渲染差异：

| 位置 | 字符 | 说明 |
|---|---|---|
| FAB 新建对话 | `＋`（全角） | `ic_add` 的空心 path 在部分机型上不渲染 |
| 工具状态 - 成功 | `✎` `⟳` `◇` 等 | 见 20.3 |
| 工具状态 - 失败 | `✕` | — |
| 工具状态 - 运行中 | `◌` | — |
| 展开箭头 | `▸` / `▾` | — |
| 版本翻页 | `‹` `›` | — |
| 流式光标 | `▍` | 稳定的窄条，不闪烁 |
| 侧栏导航图标 | `◌` `⊕` `◐` `▣` `❋` | — |

---

## 附录 D：字号与 dp 速查表

按使用频率排列，方便实现时对照。

### D.1 常用 dp 值

| 值 | 用途 |
|---|---|
| **1dp** | 描边、分隔线 |
| **2dp** | 细微内边距、elevation |
| **4dp** | 图标内边距、小间距 |
| **5dp** | 代码块语言栏 paddingTop |
| **6dp** | 消息行上下 padding、chip 右边距 |
| **8dp** | 通用小间距 |
| **9dp** | 输入框上下 padding |
| **10dp** | 气泡内边距（纵向）、图标 padding |
| **11dp** | 返回键图标 padding |
| **12dp** | 通用间距、卡片内边距（横） |
| **14dp** | 气泡内边距（横）、卡片内边距（纵） |
| **16dp** | 页面左右留白、消息区 padding |
| **18dp** | 附件按钮圆角 |
| **20dp** | 发送键圆角、状态栏左 padding |
| **22dp** | 返回键圆角 |
| **24dp** | 输入药丸圆角、单行最小高度 |

### D.2 常用字号

| 值 | 用途 |
|---|---|
| **9.5sp** | 交付卡片扩展名方块 |
| **11sp** | `CAPTION`：状态栏、思考标签、代码语言、来源 |
| **11.5sp** | 顶栏副标题、工具参数摘要 |
| **12sp** | `LABEL`：chip 文字、按钮文字 |
| **13sp** | `BODY_SMALL` |
| **14sp** | `BODY`：nav-item、输入框、正文默认 |
| **15sp** | 版本翻页箭头 |
| **16sp** | `BODY_LARGE`：顶栏标题 |
| **21sp** | 会话列表标题 |
| **26sp** | FAB 的 ＋ |

### D.3 常用尺寸

| 元素 | 尺寸 |
|---|---|
| 顶栏圆形按钮 | 40 × 40 dp |
| 会话列表图标按钮 | 38 × 38 dp |
| FAB | 56 × 56 dp |
| 输入框最小高度 | 40 dp |
| 发送键 | 40 × 40 dp |
| 附件按钮 | 36 × 40 dp |
| chip 高度 | 32 dp |
| 工具符号容器 | 20 × 20 dp |
| 工具图标 | 15 × 15 dp |
| 上下文环 | 20 × 20 dp |
| 交付卡片扩展名方块 | 38 × 38 dp |
| 版本角标 | 28 × 28 dp |
| 复制键 | 34 × 34 dp |
| 回到底部按钮 | 42 × 42 dp |
| 滚动条宽 | 14 dp |
| 思考块最大高 | 40% 屏高 |
| 气泡最大宽 | min(76% 屏宽, 屏宽-64dp)，最小 160dp |

---

*全文完。共 38 章 + 4 个附录，基于 `13.9.2-weilian` 源码实测编写。*
