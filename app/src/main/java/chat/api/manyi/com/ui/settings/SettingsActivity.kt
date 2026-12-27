package chat.api.manyi.com.ui.settings

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.App
import chat.api.manyi.com.R
import chat.api.manyi.com.core.model.Presets
import chat.api.manyi.com.core.store.ConversationStore
import chat.api.manyi.com.core.store.SettingsStore
import chat.api.manyi.com.core.store.StorageStats
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianMotion
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.*
import chat.api.manyi.com.ui.design.dp

/**
 * 设置页（一级）
 *
 * 清单第 15 项 —— 间距全部收敛到 WeilianTokens.Space：
 *  · 页面左右留白 PAGE_H
 *  · 区块标题上 PAGE_SECTION / 下 SECTION_GAP
 *  · 卡片之间 CARD_GAP
 *  · 卡片内边距 CARD_PAD_H / CARD_PAD_V
 *  · 同卡片内两行之间 ROW_GAP
 *
 * 清单第 12 项 —— 系统提示词从本页移到「个性化」二级页（AppearanceActivity）。
 * 清单第 13 项 —— 关于卡片补齐 用户协议 / 更新日志 / 使用教程 / 问题解答 / 导入导出。
 *
 * 导出与导入已整体交给「数据与迁移」页（DataActivity）实现，
 * 本页只做导航，避免两套逻辑各自走样。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class SettingsActivity : ScaledActivity() {

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var settings: SettingsStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyEdgeToEdge()
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        settings = SettingsStore(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }

        root.addView(weilianTopBar(this, colors, "设置", onBack = { finish() }))

        val host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // 页面左右留白统一走 PAGE_H
            setPadding(
                dp(WeilianTokens.Space.PAGE_H),
                0,
                dp(WeilianTokens.Space.PAGE_H),
                dp(WeilianTokens.Space.XXXL)
            )
        }

        // ---- 接口与模型 ----
        host.addView(section("接口与模型"))
        host.addView(card {
            it.addView(catRow(
                R.drawable.ic_cat_api,
                "API 与模型",
                presetSummary()
            ) {
                startActivity(Intent(this, ApiSettingsActivity::class.java))
            })
            it.addView(weilianDivider(this, colors))
            // API 组合：对话 / 搜索 / TTS 拆到不同供应商
            it.addView(catRow(R.drawable.ic_cat_voice, "API 组合", comboSummary()) {
                startActivity(Intent(this, ComboActivity::class.java))
            })
            it.addView(weilianDivider(this, colors))
            // 第三方模型账号接入：用自己的商业账号额度，不走 API Key
            it.addView(catRow(R.drawable.ic_cat_about, "第三方账号", channelSummary()) {
                startActivity(Intent(this, ChannelActivity::class.java))
            })
        })

        // ---- 外观 ----
        host.addView(section("外观"))
        host.addView(card {
            it.addView(catRow(
                R.drawable.ic_cat_display,
                "显示",
                "字号 ${settings.fontSize}sp · 界面 ${settings.uiScale}%"
            ) {
                startActivity(Intent(this, DisplayActivity::class.java))
            })
            it.addView(weilianDivider(this, colors))
            it.addView(catRow(
                R.drawable.ic_cat_personal,
                "个性化",
                "主题 ${themeName()} · 深色${if (WeilianTheme.isDark(this)) "开" else "关"}"
            ) {
                // 主题色、字体、背景、字号，以及清单第 12 项搬过来的「系统提示词」
                startActivity(Intent(this, AppearanceActivity::class.java))
            })
        })

        // ---- 生成参数 ----
        host.addView(section("生成参数"))
        host.addView(card {
            it.addView(catRow(
                R.drawable.ic_cat_voice,
                "模型参数",
                "思考${if (settings.thinkingEnabled) "开" else "关"} · " +
                        "联网${if (settings.webSearchEnabled) "开" else "关"} · " +
                        "温度 ${if (settings.temperature <= 0f) "默认" else settings.temperature.toString()}"
            ) {
                startActivity(Intent(this, ModelParamsActivity::class.java))
            })
        })

        // ---- 数据 ----
        // ---- 权限（14.1）----
        // 把「模型能做什么」与「系统给了什么」集中到一页：
        // 工具权限四档、所有文件访问、媒体权限、通知、电池优化。
        host.addView(section("权限"))
        host.addView(card {
            val perm = chat.api.manyi.com.core.agent.ToolPermission.byId(settings.toolPermission)
            it.addView(catRow(
                R.drawable.ic_key,
                "权限中心",
                "工具权限：${perm.label} · ${permissionSummary()}"
            ) {
                startActivity(Intent(this, PermissionCenterActivity::class.java))
            })
        })

        // ---- 数据 ----
        host.addView(section("数据"))
        host.addView(card {
            it.addView(catRow(
                R.drawable.ic_cat_data,
                "数据与迁移",
                "${conversationCount()} 个对话 · 存储 ${storageText()} · 导出 / 导入 / 清空"
            ) {
                startActivity(Intent(this, DataActivity::class.java))
            })
        })

        // ---- 本地网关 ----
        //
        // 放在「数据」之后、「关于」之前：它是"把能力交出去"的开关，
        // 和存储管理同属工具面，不属于关于信息。
        host.addView(section("高级"))
        host.addView(card {
            val gw = chat.api.manyi.com.core.gateway.GatewayManager
            val gwSettings = chat.api.manyi.com.core.gateway.GatewaySettings(this@SettingsActivity)
            val sub = when {
                !gwSettings.enabled -> "关闭 · 可把模型暴露成 OpenAI 接口"
                gw.localPort > 0 && gw.lanPort > 0 ->
                    "已开启 · 本机 :${gw.localPort} · 局域网 :${gw.lanPort}"
                gw.localPort > 0 -> "已开启 · 本机 :${gw.localPort}"
                else -> "已开启 · 正在启动"
            }
            it.addView(navRow("本地网关", sub) {
                startActivity(Intent(this, GatewayActivity::class.java))
            })
            // 【13.1】运行环境：Python 检测与下载。
            //
            // Android 不自带 Python，而模型偶尔会想用它跑脚本。
            // 这里给用户一个明确的「有/没有 + 可以下载」的入口，
            // 而不是等模型报错时才让人摸不着头脑。
            val pyPath = chat.api.manyi.com.core.agent.PythonRuntime.findBinary(this@SettingsActivity)
            it.addView(navRow(
                "Python 运行环境",
                if (pyPath != null) {
                    "已就绪 · " + chat.api.manyi.com.core.agent.PythonRuntime
                        .describe(this@SettingsActivity).take(30)
                } else {
                    "未安装 · 模型跑 python 脚本时需要"
                },
            ) {
                showPythonSheet()
            })
            // 【13.3】工具与能力：让用户看得见「这个应用能做什么」。
            //
            // 工具已经从 12 个扩到 21 个，分 5 类 —— 但没人会去读提示词。
            // 这里按分类列出来，是「对齐 DSH」这件事对用户可见的那一面。
            val perm = chat.api.manyi.com.core.agent.ToolPermission.byId(settings.toolPermission)
            val avail = chat.api.manyi.com.core.agent.ToolRegistry
                .available(perm, settings.webSearchEnabled).size
            it.addView(navRow(
                "工具与能力",
                "${chat.api.manyi.com.core.agent.ToolRegistry.ALL.size} 个工具 · " +
                    "5 类 · 当前${perm.label}可用 $avail 个"
            ) {
                showToolsSheet()
            })
        })

        // ---- 关于（清单第 13 项：图标入口 + 五个文字入口全部接通）----
        host.addView(section("关于"))
        host.addView(card {
            it.addView(catRow(
                R.drawable.ic_cat_about,
                "关于微涟",
                "版本 ${App.VERSION_NAME} · 开发者 ${App.AUTHOR}"
            ) {
                startActivity(Intent(this, chat.api.manyi.com.ui.info.AboutActivity::class.java))
            })
            it.addView(weilianDivider(this, colors))
            it.addView(navRow("用户协议与免责声明", "使用前请阅读") {
                startActivity(Intent(this, chat.api.manyi.com.ui.info.AgreementActivity::class.java))
            })
            it.addView(weilianDivider(this, colors))
            it.addView(navRow("更新日志", "每个版本改了什么") {
                startActivity(Intent(this, chat.api.manyi.com.ui.info.ChangelogActivity::class.java))
            })
            it.addView(weilianDivider(this, colors))
            it.addView(navRow("使用教程", "三步引导，随时可以重看") {
                // EXTRA_REPLAY：跳过「已完成引导」标记，保证随时能重开
                startActivity(
                    Intent(this, chat.api.manyi.com.ui.info.TutorialActivity::class.java)
                        .putExtra(chat.api.manyi.com.ui.info.TutorialActivity.EXTRA_REPLAY, true)
                )
            })
            it.addView(weilianDivider(this, colors))
            it.addView(navRow("问题解答", "常见问题与排错") {
                startActivity(Intent(this, chat.api.manyi.com.ui.info.HelpActivity::class.java))
            })
            it.addView(weilianDivider(this, colors))
            it.addView(navRow("导入 / 导出设置", "备份与恢复 · 可迁移到新设备") {
                startActivity(Intent(this, DataActivity::class.java))
            })
        })

        val scroll = ScrollView(this).apply { addView(host) }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)
    }

    // ---------------- 组件 ----------------

    /**
     * 区块标题。
     *
     * 上间距 PAGE_SECTION（与上一块拉开），下间距 SECTION_GAP（贴近自己的卡片），
     * 左右不额外缩进 —— 与卡片左右边缘对齐，视觉上是一条干净的竖线。
     */
    private fun section(text: String): View = TextView(this).apply {
        this.text = text
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.primary)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        letterSpacing = 0.06f
        setPadding(
            0,
            dp(WeilianTokens.Space.PAGE_SECTION),
            0,
            dp(WeilianTokens.Space.SECTION_GAP)
        )
    }

    /** 带图标的分类行（参照设置页图片样式） */
    private fun catRow(
        iconRes: Int,
        title: String,
        subtitle: String,
        onClick: () -> Unit,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // 左右走 CARD_PAD_H；垂直只承担 ROW_GAP 的一半，另一半由 card() 补
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2)
            )
            background = rippleBg(this@SettingsActivity, weilianBg(0, 0f), colors.ripple)
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                onClick()
            }
        }

        row.addView(android.widget.ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(colors.primary)
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
        })

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(14), 0, dp(8), 0)
        }
        col.addView(TextView(this).apply {
            text = title
            textSize = 17f
            setTextColor(colors.onSurface)
        })
        col.addView(TextView(this).apply {
            text = subtitle
            textSize = 13f
            setTextColor(colors.onSurfaceVariant)
            setPadding(0, dp(3), 0, 0)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        row.addView(col)

        row.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(colors.onSurfaceVariant)
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        })

        return row
    }

    /**
     * 卡片容器。
     *
     * 内边距不直接加在卡片上（否则分隔线与涟漪会内缩、看起来像双边框），
     * 而是按「首尾各补 CARD_PAD_V - ROW_GAP/2」的方式分给行：
     *  · 单行卡片总上下留白 = 2 × CARD_PAD_V
     *  · 相邻两行之间 = ROW_GAP
     */
    private fun card(build: (LinearLayout) -> Unit): View {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surface,
                dp(WeilianTokens.Shape.LG.toInt()).toFloat(),
                dp(1).toFloat(),
                colors.outlineVariant
            )
            // 卡片之间统一 CARD_GAP
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(WeilianTokens.Space.CARD_GAP) }
        }
        build(c)

        val extra = dp(WeilianTokens.Space.CARD_PAD_V - WeilianTokens.Space.ROW_GAP / 2)
        if (extra > 0 && c.childCount > 0) {
            val first = c.getChildAt(0)
            first.layoutParams = ensureRowParams(first).apply { topMargin = extra }

            val last = c.getChildAt(c.childCount - 1)
            last.layoutParams = ensureRowParams(last).apply { bottomMargin = extra }
        }
        return c
    }

    /** 拿不到 LinearLayout 参数时补一份只设宽高的，避免强转崩溃 */
    private fun ensureRowParams(v: View): LinearLayout.LayoutParams =
        (v.layoutParams as? LinearLayout.LayoutParams) ?: LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

    /**
     * Python 运行环境管理（13.1）。
     *
     * 设计原则：**先检测，没有才让用户选要不要下载。**
     *
     * 不把 Python 打进 APK（那会让体积涨 70MB 左右，而多数用户根本用不到），
     * 也不假装「没有就不能用」—— 而是把真实情况和可选路径摆清楚：
     *  · 设备上已有（Termux / 系统自带）→ 直接用
     *  · 没有 → 可以下载一份到应用私有目录，或者去装 Termux
     */
    /**
     * 工具与能力（13.3，对齐 DSH 的工具集）
     *
     * 21 个工具分 5 类，按当前权限模式显示「哪些能用」。
     * 一条菜单项 = 一个分类，副标题把工具名全列出来 ——
     * 用户不需要读懂提示词，也能知道模型手里有什么。
     */
    private fun showToolsSheet() {
        val perm = chat.api.manyi.com.core.agent.ToolPermission.byId(settings.toolPermission)
        val groups = chat.api.manyi.com.core.agent.ToolRegistry
            .byCategory(perm, settings.webSearchEnabled)
        val total = chat.api.manyi.com.core.agent.ToolRegistry.ALL.size

        val items = groups.map { (category, list) ->
            WeilianSheetDialog.Item(
                title = "$category · ${list.size} 个",
                subtitle = list.joinToString("、") { it.name },
                icon = when (category) {
                    "文件" -> R.drawable.ic_file
                    "命令" -> R.drawable.ic_export_folder
                    "联网" -> R.drawable.ic_globe
                    "任务" -> R.drawable.ic_folder
                    else -> R.drawable.ic_file
                },
                onClick = {},
            )
        }
        WeilianSheetDialog.showSheet(
            activity = this,
            title = "工具与能力 · ${perm.label}可用 " +
                "${groups.sumOf { it.second.size }} / $total",
            items = items,
            cancelText = "关闭",
        )
    }

    private fun showPythonSheet() {
        val rt = chat.api.manyi.com.core.agent.PythonRuntime
        val found = rt.findBinary(this)

        if (found != null) {
            // 已存在：先跑一次 --version 确认真的能执行。
            // Termux 的 python 依赖一堆 .so，光有二进制跑不起来的情况很常见。
            val probe = rt.probe(this)
            WeilianSheetDialog.showDialog(
                this,
                title = if (probe.ok) "Python 已就绪" else "Python 存在但无法执行",
                message = if (probe.ok) {
                    "来源：${rt.describe(this)}\n\n版本：${probe.message}"
                } else {
                    "${probe.message}\n\n如果是 Termux 装的，请确认它没有损坏；" +
                        "也可以在本应用里下载一份独立的运行时。"
                },
                confirmText = "知道了",
                cancelText = if (probe.ok) "" else "下载一份",
                onConfirm = {
                    if (!probe.ok) confirmDownloadPython()
                },
            )
            return
        }

        // 没找到：给出两条明确的路
        WeilianSheetDialog.showSheet(
            activity = this,
            title = "Python 运行环境",
            items = listOf(
                WeilianSheetDialog.Item(
                    title = "下载 Python 运行时",
                    subtitle = "约 60~80MB，装到应用内部，卸载即清",
                    icon = R.drawable.ic_export_folder,
                    onClick = { confirmDownloadPython() },
                ),
                WeilianSheetDialog.Item(
                    title = "我自己装 Termux",
                    subtitle = "装好后本应用会自动检测到，不占额外空间",
                    icon = R.drawable.ic_folder,
                    onClick = {
                        WeilianSheetDialog.showDialog(
                            this,
                            title = "用 Termux 提供 Python",
                            message = "1. 安装 Termux（F-Droid 或官网下载）\n" +
                                "2. 在 Termux 里执行：pkg install python\n" +
                                "3. 回到本应用，这里会自动显示「已就绪」\n\n" +
                                "这条路不占用应用的安装包体积，推荐这样。",
                            confirmText = "知道了",
                            cancelText = "",
                        )
                    },
                ),
            ),
        )
    }

    /** 确认后真正开始下载 */
    private fun confirmDownloadPython() {
        WeilianSheetDialog.showDialog(
            this,
            title = "下载 Python？",
            message = "会从清华镜像下载 Termux 的包（约 60~80MB），" +
                "装在本应用的私有目录里，卸载应用时一并清除。\n\n" +
                "⚠️ 需要说明：Termux 的二进制把路径写死成了它的安装位置，" +
                "装到别处有可能跑不起来。如果失败了，建议改用 Termux 自己装。" +
                "这两种情况我都会如实告诉你，不会假装成功。",
            confirmText = "开始下载",
            cancelText = "取消",
            onConfirm = { runPythonInstall() },
        )
    }

    /** 后台下载 + 进度提示 */
    private fun runPythonInstall() {
        val rt = chat.api.manyi.com.core.agent.PythonRuntime
        // 【13.3 修正】必须按 SUPPORTED_ABIS 的**顺序**取第一个，
        // 不能用 contains 判断。
        //
        // 实测模拟器的 abilist 是 "x86_64,arm64-v8a,x86,armeabi-v7a,armeabi" ——
        // 它同时列出了 arm64-v8a（因为支持模拟 ARM）。
        // 用 contains("arm64-v8a") 会命中，于是给 x86_64 设备下了 aarch64 的包，
        // 下载下来根本跑不了。
        //
        // SUPPORTED_ABIS 的顺序是有意义的：**越靠前越优先**。
        // 第一个就是这台设备真正要用的架构。
        val primaryAbi = android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        val arch = when (primaryAbi) {
            "arm64-v8a" -> "aarch64"
            "armeabi-v7a", "armeabi" -> "arm"
            "x86_64" -> "x86_64"
            "x86" -> "i686"
            else -> when {
                // 兜底：仍然按顺序找，不用 contains 的短路特性
                android.os.Build.SUPPORTED_ABIS.any { it == "aarch64" } -> "aarch64"
                android.os.Build.SUPPORTED_ABIS.any { it == "arm64-v8a" } -> "aarch64"
                android.os.Build.SUPPORTED_ABIS.any { it == "x86_64" } -> "x86_64"
                else -> "arm"
            }
        }
        android.util.Log.i("PythonRuntime", "设备主 ABI=$primaryAbi → 下载架构=$arch")

        val progress = android.app.ProgressDialog(this).apply {
            setMessage("准备下载…")
            setCancelable(false)
            show()
        }

        Thread {
            val err = rt.install(this, arch) { done, total, current ->
                runOnUiThread {
                    progress.setMessage("正在下载 $current（$done/$total）")
                }
            }
            runOnUiThread {
                runCatching { progress.dismiss() }
                if (err == null) {
                    WeilianToast.ok(this, "Python 已就绪")
                    recreate()
                } else {
                    WeilianToast.error(this, "安装失败：${err.take(80)}")
                    WeilianSheetDialog.showDialog(
                        this,
                        title = "安装没成功",
                        message = err,
                        confirmText = "知道了",
                        cancelText = "",
                    )
                }
            }
        }.start()
    }

    /** 纯文字导航行（无图标），用于关于卡片里的二级入口 */
    private fun navRow(title: String, subtitle: String, onClick: (() -> Unit)?): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2)
            )
            background = if (onClick != null) {
                rippleBg(this@SettingsActivity, weilianBg(0, 0f), colors.ripple)
            } else null
        }
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(TextView(this).apply {
            text = title
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
        })
        if (subtitle.isNotBlank()) {
            info.addView(TextView(this).apply {
                text = subtitle
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant.alpha(0.85f))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            })
        }
        row.addView(info)

        if (onClick != null) {
            row.addView(TextView(this).apply {
                text = "›"
                textSize = 18f
                setTextColor(colors.onSurfaceVariant)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            })
            row.setOnClickListener { onClick() }
        }
        return row
    }

    // ---------------- 摘要文案 ----------------

    /** 当前供应商 + 当前模型 */
    private fun presetSummary(): String = runCatching {
        val p = Presets.byId(settings.activePresetId)
        "${p.name} · ${p.defaultModelId}"
    }.getOrDefault("未配置")

    /**
     * 第三方账号入口的副标题。
     *
     * 三种状态分别表达清楚：
     *   未确认风险 → 提示需先阅读（用户点进去才知道要读，这里先说）
     *   总开关关   → 已关闭，但账号数还是要显示，避免误以为被清空了
     *   正常       → 几个渠道 / 几个账号
     */
    private fun channelSummary(): String = runCatching {
        val mgr = chat.api.manyi.com.core.auth.ChannelManager(this)
        when {
            !mgr.store.riskAccepted -> "未接入 · 首次使用需阅读风险告知"
            !mgr.store.masterEnabled -> {
                val n = mgr.store.totalCount
                if (n > 0) "已关闭 · 保留 $n 个账号" else "已关闭"
            }
            else -> {
                val ch = mgr.connectedChannelCount()
                val acct = mgr.store.totalCount
                if (acct == 0) {
                    "已开启 · 共 ${chat.api.manyi.com.core.auth.Channels.count} 个渠道可选"
                } else {
                    "已开启 · $ch 个渠道 $acct 个账号"
                }
            }
        }
    }.getOrDefault("未配置")

    /** 主题名 */
    private fun themeName(): String = when {
        settings.themeColor.startsWith("#") -> settings.themeColor
        settings.themeColor == "blue" -> "蓝"
        settings.themeColor == "cyan" -> "青"
        settings.themeColor == "purple" -> "紫"
        settings.themeColor == "red" -> "红"
        settings.themeColor == "orange" -> "橙"
        settings.themeColor == "pink" -> "粉"
        settings.themeColor == "gray" -> "灰"
        settings.themeColor == "teal" -> "墨绿"
        else -> "默认"
    }

    private fun conversationCount(): Int =
        runCatching { ConversationStore(this).list().size }.getOrDefault(0)

    /** 存储占用：扫描不便宜，这里只给粗略读数并兜底 */
    private fun storageText(): String = runCatching {
        StorageStats.formatSize(StorageStats.scan(this).total)
    }.getOrDefault("—")

    /**
     * 权限中心入口的副标题：系统权限授予情况（14.1）。
     *
     * 只统计本机实际存在的项：Android 11+ 才算「所有文件访问」，
     * 媒体权限按系统版本取对应的一组。
     */
    private fun permissionSummary(): String = runCatching {
        val sdk = android.os.Build.VERSION.SDK_INT
        var total = 0
        var granted = 0

        if (sdk >= android.os.Build.VERSION_CODES.R) {
            total++
            if (chat.api.manyi.com.core.storage.StoragePermissions.hasAllFilesAccess(this)) granted++
        }

        total++
        val mediaOk = if (sdk >= 33) {
            listOf(
                android.Manifest.permission.READ_MEDIA_IMAGES,
                android.Manifest.permission.READ_MEDIA_VIDEO,
                android.Manifest.permission.READ_MEDIA_AUDIO,
            ).all {
                androidx.core.content.ContextCompat.checkSelfPermission(this, it) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
            }
        } else {
            androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.READ_EXTERNAL_STORAGE
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (mediaOk) granted++

        total++
        val notifOk = if (sdk >= 33) {
            androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.POST_NOTIFICATIONS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            (getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager)
                .areNotificationsEnabled()
        }
        if (notifOk) granted++

        "系统权限 $granted / $total 已授予"
    }.getOrDefault("系统权限与工具权限")

    /**
     * API 组合入口的副标题。
     * 有混搭时显示拆开了什么，没有则说明走默认。
     */
    private fun comboSummary(): String = runCatching {
        val combo = chat.api.manyi.com.core.store.ComboStore(this).load()
        if (combo.isBlank) {
            "对话 / 搜索 / 语音 都用同一家"
        } else {
            val parts = ArrayList<String>()
            if (combo.hasSearchOverride) {
                parts.add("搜索 ${Presets.byId(combo.searchPresetId).name}")
            }
            if (combo.hasTtsOverride) {
                parts.add("语音 ${Presets.byId(combo.ttsPresetId).name}")
            }
            if (parts.isEmpty()) "已配置组合" else parts.joinToString(" · ")
        }
    }.getOrDefault("未配置")
}

/** 用户协议与免责声明（AgreementActivity 与本页共用同一份文案） */
internal val AGREEMENT: String = """
            用户协议与免责声明

            一、本应用是什么
            本应用（Chatsuper / 微涟）是一个纯本地运行的第三方 AI 客户端，用于调用你自行配置的大模型 API。它不提供模型服务，也不代收费用。

            二、你的数据去了哪里
            1. 开发者不收集、不上传、不存储你的任何对话内容或 API Key。本应用没有自建服务器，所有请求由你的设备直连你填写的 API 地址。
            2. 对话记录、设置、用量统计仅保存在本机。卸载即删除。
            3. API Key 使用 Android Keystore 加密存储。
            4. 你发送的内容会直接到达你选择的服务商，由其隐私政策处理。

            三、你的责任
            你需自行保管 API Key；遵守服务商条款；对生成内容负责。AI 输出可能有误，不应作为医疗、法律、金融决策的唯一依据。

            四、费用
            本应用免费。API 调用费用由服务商直接向你收取。应用内费用估算仅供参考。

            五、免责声明
            本应用按「现状」提供，不附带任何担保。因使用本应用导致的直接或间接损失，开发者不承担责任。

            六、开源致谢
            使用了 AndroidX、Material Components、Kotlin Coroutines 等开源组件。

            开发者：ManYi（LuLu）
            womanyi2023@outlook.com
        """.trimIndent()
