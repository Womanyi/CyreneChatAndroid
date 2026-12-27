package chat.api.manyi.com.ui.settings

import android.graphics.Typeface
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.R
import chat.api.manyi.com.core.model.Presets
import chat.api.manyi.com.core.store.UsageStore
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.*
import chat.api.manyi.com.ui.design.dp

/**
 * 用量统计页
 */
class UsageActivity : ScaledActivity() {

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var usage: UsageStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        applyEdgeToEdge()
        usage = UsageStore(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }
        root.addView(weilianTopBar(this, colors, "用量统计",
            onBack = { finish() },
            onAction = { exportCsv() },
            actionText = "导出"))

        val host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(14), dp(28))
        }

        // ---- 概览卡 ----
        host.addView(section("概览"))
        val today = usage.today()
        val week = usage.thisWeek()
        val month = usage.thisMonth()

        host.addView(card {
            it.addView(statRow("今日", today.calls, today.totalTokens(), today.costText()))
            it.addView(weilianDivider(this, colors))
            it.addView(statRow("本周", week.calls, week.totalTokens(), week.costText()))
            it.addView(weilianDivider(this, colors))
            it.addView(statRow("本月", month.calls, month.totalTokens(), month.costText()))
        })

        // ---- 近 7 天 ----
        host.addView(section("近 7 天"))
        host.addView(card {
            val daily = usage.daily(7)
            val maxTok = daily.maxOfOrNull { it.second.totalTokens() }?.coerceAtLeast(1) ?: 1
            daily.forEach { (day, agg) ->
                it.addView(barRow(day, agg.totalTokens(), maxTok))
            }
        })

        // ---- 按服务商 ----
        val presets = usage.byPreset(month.let { usage.startOfMonthPublic() })
        if (presets.isNotEmpty()) {
            host.addView(section("按服务商（本月）"))
            host.addView(card {
                presets.take(10).forEach { (pid, agg) ->
                    it.addView(statRow(Presets.byId(pid).name, agg.calls, agg.totalTokens(), agg.costText()))
                }
            })
        }

        // ---- 按模型 ----
        val models = usage.byModel(month.let { usage.startOfMonthPublic() })
        if (models.isNotEmpty()) {
            host.addView(section("按模型（本月）"))
            host.addView(card {
                models.take(10).forEach { (mid, agg) ->
                    it.addView(statRow(mid, agg.calls, agg.totalTokens(), agg.costText()))
                }
            })
        }

        // ---- 清空 ----
        host.addView(weilianOutlinedButton(this, colors, "清空用量记录").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
            ).apply { topMargin = dp(20) }
            setOnClickListener { confirmClear() }
        })

        val scroll = ScrollView(this).apply { addView(host) }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)
    }

    private fun section(t: String): View = TextView(this).apply {
        text = t
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.primary)
        setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(4), dp(20), dp(4), dp(8))
    }

    private fun card(build: (LinearLayout) -> Unit): View {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surface, dp(16).toFloat(),
                dp(1).toFloat(), colors.outlineVariant
            )
        }
        build(c)
        return c
    }

    private fun statRow(label: String, calls: Int, tokens: Long, cost: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        row.addView(TextView(this).apply {
            text = "$calls 次 · $tokens tokens · $cost"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
        })
        return row
    }

    private fun barRow(day: String, tokens: Long, max: Long): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        row.addView(TextView(this).apply {
            text = day
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            minWidth = dp(46)
        })
        val barWrap = LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(16), 1f)
        }
        val ratio = if (max > 0) tokens.toFloat() / max else 0f
        barWrap.addView(View(this).apply {
            background = weilianBg(colors.primary, dp(8).toFloat())
            layoutParams = LinearLayout.LayoutParams(0, dp(10)).apply {
                val maxW = resources.displayMetrics.widthPixels - dp(160)
                width = (maxW * ratio).toInt().coerceAtLeast(if (tokens > 0) dp(4) else 0)
            }
        })
        row.addView(barWrap)
        row.addView(TextView(this).apply {
            text = fmtTokens(tokens)
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurface)
            minWidth = dp(60)
            gravity = Gravity.END
        })
        return row
    }

    private fun fmtTokens(t: Long): String = when {
        t >= 1_000_000 -> "%.1fM".format(t / 1_000_000.0)
        t >= 1_000 -> "%.1fK".format(t / 1_000.0)
        else -> t.toString()
    }

    private fun confirmClear() {
        WeilianSheetDialog.showDialog(
            this,
            title = "清空用量记录",
            message = "所有 token 与费用统计记录将被删除，不影响对话内容。",
            confirmText = "清空",
            cancelText = "取消",
            danger = true,
        ) {
            usage.clear()
            recreate()
        }
    }

    /** 导出用量为 CSV 并分享 */
    private fun exportCsv() {
        Thread {
            val records = usage.loadAll()
            if (records.isEmpty()) {
                runOnUiThread { toast("还没有用量记录") }
                return@Thread
            }
            val csv = usage.exportCsv(records)
            val file = java.io.File(
                getExternalFilesDir(null) ?: filesDir,
                "usage-${System.currentTimeMillis()}.csv"
            )
            val ok = runCatching {
                file.writeText(csv, Charsets.UTF_8)
                true
            }.getOrDefault(false)

            runOnUiThread {
                if (!ok) {
                    toast("导出失败")
                    return@runOnUiThread
                }
                runCatching {
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        this, "${packageName}.fileprovider", file
                    )
                    val i = Intent(Intent.ACTION_SEND).apply {
                        type = "text/csv"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(i, "导出用量 CSV"))
                }.onFailure {
                    toast("已保存到 ${file.absolutePath}")
                }
            }
        }.start()
    }

    private fun toast(msg: String) {
        WeilianToast.show(this, msg)
    }
}
