package chat.api.manyi.com.ui.info

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.App
import chat.api.manyi.com.R
import chat.api.manyi.com.core.LogExport
import chat.api.manyi.com.core.store.StorageStats
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.*
import chat.api.manyi.com.ui.design.dp

/**
 * 关于页
 *
 * 清单第 14 项：增加「导出运行日志」与「导出错误报告」。
 * 两者都走 ActivityResultContracts.CreateDocument("text/plain")，
 * 由用户自己决定存哪儿，不申请任何存储权限。
 *
 * 清单第 13 项：这里同时充当信息类页面的聚合入口
 * （用户协议 / 更新日志 / 使用教程 / 问题解答）。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class AboutActivity : ScaledActivity() {

    private lateinit var colors: WeilianTokens.Colors

    /** 待导出的内容：先攒好，等用户选完位置再写 */
    private var pendingExport: String = ""
    private var pendingIsReport: Boolean = false

    /** 系统文件选择器：CreateDocument("text/plain") */
    private val createDoc = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        val content = pendingExport
        val isReport = pendingIsReport
        pendingExport = ""
        if (uri == null) {
            WeilianToast.show(this, "已取消导出")
            return@registerForActivityResult
        }
        // 写文件可能稍慢，放后台但 UI 提示立刻给
        Thread {
            val ok = runCatching { LogExport.exportToUri(this, uri, content) }.getOrDefault(false)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (ok) {
                    WeilianToast.ok(
                        this,
                        if (isReport) "错误报告已导出" else "运行日志已导出"
                    )
                    LogExport.log("About", "export ok, bytes=${content.length}")
                } else {
                    WeilianToast.error(this, "导出失败，请换个位置试试")
                }
            }
        }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        applyEdgeToEdge()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }
        root.addView(weilianTopBar(this, colors, "关于", onBack = { finish() }))

        val host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(
                dp(WeilianTokens.Space.PAGE_H),
                dp(40),
                dp(WeilianTokens.Space.PAGE_H),
                dp(WeilianTokens.Space.XXXL)
            )
        }

        // 图标
        val icon = chat.api.manyi.com.ui.widget.WeilianSettingsIcon(this).apply {
            tintColor = colors.primary
            layoutParams = LinearLayout.LayoutParams(dp(88), dp(88))
        }
        host.addView(icon)

        host.addView(TextView(this).apply {
            text = "微涟 Chat"
            textSize = 26f
            setTextColor(colors.onBackground)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(4))
        })

        host.addView(TextView(this).apply {
            text = "Chatsuper · ${App.VERSION_NAME}"
            textSize = WeilianTokens.Type.LABEL
            setTextColor(colors.onSurfaceVariant)
            gravity = Gravity.CENTER
        })

        host.addView(TextView(this).apply {
            text = "微涟 M3 设计系统 · 昔涟粉"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.primary.alpha(0.9f))
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(WeilianTokens.Space.PAGE_SECTION))
        })

        // ---- 信息卡 ----
        host.addView(section("应用信息"))
        host.addView(card {
            it.addView(infoRow("开发者", App.AUTHOR))
            it.addView(weilianDivider(this, colors))
            it.addView(infoRow("联系邮箱", App.EMAIL))
            it.addView(weilianDivider(this, colors))
            it.addView(infoRow("版本", App.VERSION_NAME))
            it.addView(weilianDivider(this, colors))
            it.addView(infoRow("包名", "com.deepseek.cyrene"))
            it.addView(weilianDivider(this, colors))
            it.addView(infoRow("存储占用", storageText()))
        })

        // ---- 帮助与法律（清单第 13 项入口聚合）----
        host.addView(section("帮助与协议"))
        host.addView(card {
            it.addView(navRow("用户协议与免责声明", "使用前请阅读") {
                startActivity(Intent(this, AgreementActivity::class.java))
            })
            it.addView(weilianDivider(this, colors))
            it.addView(navRow("更新日志", "每个版本改了什么") {
                startActivity(Intent(this, ChangelogActivity::class.java))
            })
            it.addView(weilianDivider(this, colors))
            it.addView(navRow("使用教程", "随时可以重看的三步引导") {
                startActivity(
                    Intent(this, TutorialActivity::class.java)
                        .putExtra(TutorialActivity.EXTRA_REPLAY, true)
                )
            })
            it.addView(weilianDivider(this, colors))
            it.addView(navRow("问题解答", "常见问题与排错") {
                startActivity(Intent(this, HelpActivity::class.java))
            })
        })

        // ---- 诊断与反馈（清单第 14 项）----
        host.addView(section("诊断与反馈"))
        host.addView(card {
            it.addView(navRow(
                "导出运行日志",
                "本次运行的 ${LogExport.logCount()} 条日志 · 供开发者定位问题"
            ) { exportLogs() })
            it.addView(weilianDivider(this, colors))
            it.addView(navRow(
                "导出错误报告",
                "崩溃堆栈 + 设备信息 + 设置快照（已脱敏）"
            ) { exportReport() })
        })

        host.addView(TextView(this).apply {
            text = "报告中的 API Key 会被自动替换成 ***，可放心分享。"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant.alpha(0.75f))
            gravity = Gravity.START
            setLineSpacing(0f, 1.5f)
            setPadding(dp(4), dp(WeilianTokens.Space.S), dp(4), 0)
        })

        // ---- 技术致谢 ----
        host.addView(section("技术致谢"))
        host.addView(card {
            listOf(
                "AndroidX / Material Components",
                "Kotlin Coroutines",
                "微涟设计令牌（自研）",
                "Markdown 解析（自研）"
            ).forEach { s ->
                it.addView(TextView(this).apply {
                    text = "· $s"
                    textSize = WeilianTokens.Type.LABEL
                    setTextColor(colors.onSurfaceVariant)
                    setPadding(
                        dp(WeilianTokens.Space.CARD_PAD_H),
                        dp(WeilianTokens.Space.S),
                        dp(WeilianTokens.Space.CARD_PAD_H),
                        dp(WeilianTokens.Space.S)
                    )
                })
            }
        })

        host.addView(TextView(this).apply {
            text = "本应用为纯本地运行的第三方客户端，与任何 AI 服务商无关联。\n" +
                    "图片素材版权归米哈游所有，仅供个人使用。"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant.alpha(0.7f))
            gravity = Gravity.CENTER
            setPadding(
                dp(WeilianTokens.Space.S),
                dp(WeilianTokens.Space.PAGE_SECTION),
                dp(WeilianTokens.Space.S),
                0
            )
            setLineSpacing(0f, 1.5f)
        })

        val scroll = ScrollView(this).apply { addView(host) }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)
    }

    // ---------------- 导出 ----------------

    /** 导出运行日志：先把内容攒好，再让用户选保存位置 */
    private fun exportLogs() {
        pendingIsReport = false
        pendingExport = runCatching { LogExport.dumpLogs(this) }.getOrDefault("")
        if (pendingExport.isBlank()) {
            WeilianToast.warn(this, "日志内容为空")
            return
        }
        LogExport.log("About", "导出运行日志")
        createDoc.launch(LogExport.suggestLogName())
    }

    /** 导出错误报告：崩溃堆栈 + 设备 + 脱敏设置快照 + 日志尾部 */
    private fun exportReport() {
        pendingIsReport = true
        pendingExport = runCatching { LogExport.buildErrorReport(this) }.getOrDefault("")
        if (pendingExport.isBlank()) {
            WeilianToast.warn(this, "报告生成失败")
            return
        }
        LogExport.log("About", "导出错误报告")
        createDoc.launch(LogExport.suggestReportName())
    }

    // ---------------- 组件 ----------------

    private fun storageText(): String = runCatching {
        StorageStats.formatSize(StorageStats.scan(this).total)
    }.getOrDefault("—")

    private fun section(t: String): View = TextView(this).apply {
        text = t
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.primary)
        setTypeface(typeface, Typeface.BOLD)
        letterSpacing = 0.06f
        gravity = Gravity.START
        setPadding(0, dp(WeilianTokens.Space.PAGE_SECTION), 0,
            dp(WeilianTokens.Space.SECTION_GAP))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun card(build: (LinearLayout) -> Unit): View {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surface, dp(WeilianTokens.Shape.LG.toInt()).toFloat(),
                dp(1).toFloat(), colors.outlineVariant
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(WeilianTokens.Space.CARD_GAP) }
        }
        build(c)
        return c
    }

    private fun infoRow(k: String, v: String): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2)
            )
            addView(TextView(this@AboutActivity).apply {
                text = k
                textSize = WeilianTokens.Type.BODY
                setTextColor(colors.onSurface)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(TextView(this@AboutActivity).apply {
                text = v
                textSize = WeilianTokens.Type.LABEL
                setTextColor(colors.onSurfaceVariant)
                gravity = Gravity.END
            })
        }

    private fun navRow(title: String, subtitle: String, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2)
            )
            background = rippleBg(this@AboutActivity, weilianBg(0, 0f), colors.ripple)
            setOnClickListener { onClick() }
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = title
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
        })
        if (subtitle.isNotBlank()) {
            col.addView(TextView(this).apply {
                text = subtitle
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, 0)
            })
        }
        row.addView(col)
        row.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(colors.onSurfaceVariant)
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        })
        return row
    }
}
