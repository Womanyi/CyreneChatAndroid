package chat.api.manyi.com.ui.chat

import android.app.Activity
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import chat.api.manyi.com.core.model.ToolStepRecord
import chat.api.manyi.com.core.workspace.WorkspaceFs
import chat.api.manyi.com.ui.design.WeilianMotion
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.component.rippleBg
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.dp

/**
 * 工具步骤时间线 —— 对齐 DSH 的过程显示
 *
 * ## DSH 的做法好在哪
 *
 * 它不会把「执行了 3 步」揉成一句摘要，而是每一步都占一行：
 *
 * ```
 *   ⟳ 运行命令 · pwsh -Command ...
 *   ✎ 写入 · _zb_search\refine.py   +107 -0
 *   ◇ 读取任务输出 · pwsh-a101… · 运行中
 *   ⟳ 取消后台任务 · pwsh-a101… · 已请求取消
 * ```
 *
 * 关键在于**能看出过程**：谁先谁后、哪一步慢、哪一步失败。
 * 一条「执行了 3 步」的摘要把这些信息全丢了，
 * 用户只能看到一个笼统的结果，出问题时无从判断卡在哪。
 *
 * ## 这里的取舍
 *
 * 手机屏幕窄，做不成 DSH 那种宽表格。所以每步压成两行：
 *   第一行：图标 + 动作 + 关键参数（文件名 / 路径）
 *   第二行：结果摘要 + 大小
 *
 * 失败的那一步整行标红并显示原因 —— 这是最该被看见的东西。
 *
 * ## 【13.9.2】重新显示工具原始输出，但收进可折叠区
 *
 * 13.9 曾把工具的实际输出整块删掉，理由是「正文里已经写过、会淹没对话」。
 * 实测下来这个决定不对：用户想确认「它到底读到了什么 / 跑出来什么」时
 * 完全无从查证，只能反复问模型，反而更费事。
 *
 * 现在折中：
 *  · **默认收起**，只显示动作名 + 关键参数 + 成败（扫一眼不干扰阅读）；
 *  · **点一下展开**看原始输出（等宽字体，第一次显示 24 行，点继续追加）；
 *  · **失败时默认展开** —— 错误原因是最该被看见的东西，不该再藏一层。
 *
 * 这样既不淹没对话，又不丢失可查证性。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object ToolTimeline {

    /** 一步的状态 */
    enum class State { RUNNING, OK, FAILED }

    /**
     * 构建一条时间线。
     *
     * @param steps 已完成的步骤
     * @param running 正在执行的那一步（可为空）
     */
    fun build(
        act: Activity,
        colors: WeilianTokens.Colors,
        steps: List<ToolStepRecord>,
        running: String? = null,
    ): View {
        val wrap = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(act.dp(2), act.dp(6), act.dp(2), act.dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        // 顶部细线，把「过程」和「正文」在视觉上分开
        wrap.addView(View(act).apply {
            setBackgroundColor(colors.outlineVariant.alpha(0.35f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, act.dp(1)
            ).apply { bottomMargin = act.dp(6) }
        })

        steps.forEach { s ->
            wrap.addView(
                stepRow(
                    act = act,
                    colors = colors,
                    tool = s.tool,
                    summary = s.summary,
                    state = if (s.ok) State.OK else State.FAILED,
                    arg = s.arg,
                    // 【13.9.2】重新把原始输出传下去 —— 默认折叠，点开可看
                    detail = s.output,
                )
            )
        }
        // 正在跑的那一步用不同的视觉（脉动的点），让用户知道「还在动」
        if (running != null) {
            wrap.addView(
                stepRow(
                    act = act,
                    colors = colors,
                    tool = running,
                    summary = "执行中…",
                    state = State.RUNNING,
                )
            )
        }
        return wrap
    }

    /** 单步 */
    private fun stepRow(
        act: Activity,
        colors: WeilianTokens.Colors,
        tool: String,
        summary: String,
        state: State,
        /** 完整参数（展示用） */
        arg: String = "",
        /** 完整输出（默认折叠，点开可看） */
        detail: String = "",
    ): View {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, act.dp(5), 0, act.dp(5))
        }

        // 第一行：状态点 / 图标 + 动作名 + 参数摘要
        val head = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val iconColor = when (state) {
            State.FAILED -> colors.error
            State.RUNNING -> colors.primary
            State.OK -> colors.primary
        }
        head.addView(TextView(act).apply {
            text = glyphOf(tool, state)
            textSize = 12f
            setTextColor(iconColor)
            gravity = Gravity.CENTER
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(act.dp(20), act.dp(20))
        })

        head.addView(TextView(act).apply {
            text = labelOf(tool)
            textSize = 12f
            setTextColor(if (state == State.FAILED) colors.error else colors.onSurface)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            includeFontPadding = false
            setPadding(act.dp(4), 0, act.dp(6), 0)
        })

        // 参数摘要：用等宽感弱化，看起来像「附加信息」而不是正文
        val shownArg = arg.ifBlank { summary }
        if (shownArg.isNotBlank()) {
            head.addView(TextView(act).apply {
                text = shownArg
                textSize = 11.5f
                setTextColor(
                    if (state == State.FAILED) colors.error.alpha(0.9f)
                    else colors.onSurfaceVariant
                )
                includeFontPadding = false
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            })
        }
        row.addView(head)

        // ---- 原始输出区（13.9.2）----
        //
        // 默认收起，点头部展开。失败时默认展开 —— 错误原因不该再藏一层。
        val hasDetail = detail.isNotBlank()
        if (hasDetail) {
            val detailBox = TextView(act).apply {
                text = detail
                textSize = 11f
                setTextColor(colors.onSurfaceVariant)
                includeFontPadding = false
                // 等宽：工具输出多是路径与结构化文本，等宽更易读
                typeface = Typeface.MONOSPACE
                setPadding(act.dp(24), act.dp(6), act.dp(6), act.dp(6))
                background = weilianBg(
                    colors.surfaceContainer,
                    act.dp(WeilianTokens.Shape.SM.toInt()).toFloat()
                )
                // 失败时直接摊开；成功时收起
                visibility = if (state == State.FAILED) View.VISIBLE else View.GONE
                maxLines = DETAIL_PAGE_LINES
                ellipsize = android.text.TextUtils.TruncateAt.END
                // 允许长按复制 —— 报错信息经常要贴给别处看
                setTextIsSelectable(true)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = act.dp(4) }
            }
            row.addView(detailBox)

            // 展开箭头：暗示「这一行能点」
            val arrow = TextView(act).apply {
                text = if (state == State.FAILED) "▾" else "▸"
                textSize = 11f
                setTextColor(colors.onSurfaceVariant)
                includeFontPadding = false
                setPadding(act.dp(4), 0, 0, 0)
            }
            head.addView(arrow)

            head.setOnClickListener {
                val toShow = detailBox.visibility != View.VISIBLE
                detailBox.visibility = if (toShow) View.VISIBLE else View.GONE
                arrow.text = if (toShow) "▾" else "▸"
                if (toShow) WeilianMotion.pressBounce(head)
            }

            // 输出很长时分页追加，避免一次撑爆屏幕
            detailBox.setOnClickListener {
                if (detailBox.maxLines != Int.MAX_VALUE) {
                    val lines = detailBox.text.split('\n')
                    val shown = detailBox.maxLines
                    if (lines.size > shown) {
                        val remain = lines.size - shown
                        val take = minOf(remain, DETAIL_PAGE_LINES)
                        detailBox.maxLines = shown + take
                        if (shown + take >= lines.size) detailBox.ellipsize = null
                    } else {
                        detailBox.maxLines = Int.MAX_VALUE
                        detailBox.ellipsize = null
                    }
                }
            }
        }

        // 连接线：让多步读起来像一条时间线，而不是散落的几行
        row.addView(View(act).apply {
            setBackgroundColor(colors.outlineVariant.alpha(0.28f))
            layoutParams = LinearLayout.LayoutParams(act.dp(1), act.dp(8)).apply {
                marginStart = act.dp(9)
                topMargin = act.dp(2)
            }
        })
        return row
    }

    /** 输出一次展开多少行 */
    private const val DETAIL_PAGE_LINES = 24

    /** 每类工具一个辨识度高的符号（不依赖 drawable，省资源） */
    private fun glyphOf(tool: String, state: State): String {
        if (state == State.FAILED) return "✕"
        if (state == State.RUNNING) return "◌"
        return when (tool) {
            "write_file" -> "✎"
            "edit_file" -> "✎"
            "read_file" -> "▤"
            "list_files" -> "☰"
            "glob_files" -> "⌕"
            "grep_files" -> "⌕"
            "delete_file" -> "⌫"
            "archive" -> "❐"
            "run_script" -> "⟨⟩"
            "run_background" -> "◇"
            "job_output", "job_list" -> "◇"
            "job_kill" -> "⊗"
            "web_search", "research" -> "◍"
            "fetch_url" -> "↧"
            "weather" -> "☁"
            "todo_write" -> "☑"
            "present_file" -> "★"
            "memory_add" -> "✦"
            "memory_search" -> "✦"
            else -> "•"
        }
    }

    /** 工具名 -> 中文动作（DSH 也是这个风格：「写入」「读取任务输出」） */
    fun labelOf(tool: String): String = when (tool) {
        "list_files" -> "查看文件"
        "read_file" -> "读取"
        "write_file" -> "写入"
        "edit_file" -> "修改"
        "glob_files" -> "查找文件"
        "grep_files" -> "搜索内容"
        "delete_file" -> "删除"
        "archive" -> "压缩"
        "run_script" -> "运行"
        "run_background" -> "后台启动"
        "job_output" -> "读取任务输出"
        "job_list" -> "任务列表"
        "job_kill" -> "取消任务"
        "web_search" -> "联网搜索"
        "research" -> "调研"
        "fetch_url" -> "读网页"
        "weather" -> "天气"
        "todo_write" -> "任务清单"
        "present_file" -> "交付"
        "memory_add" -> "记住"
        "memory_search" -> "回忆"
        else -> tool
    }

    /**
     * 从工具参数里抽出「最该显示的那一个值」。
     *
     * DSH 显示的是命令本身，我们这里显示路径 / 关键词 ——
     * 因为用户最关心的是「它动了哪个文件、查了什么」。
     */
    fun argSummary(tool: String, args: org.json.JSONObject): String {
        val path = args.optString("path", "")
        return when (tool) {
            "write_file", "read_file", "edit_file", "delete_file", "present_file" ->
                if (path.isNotBlank()) path else ""
            "list_files" ->
                if (path.isBlank()) "工作区根" else path
            "glob_files" -> {
                val p = args.optString("pattern", "")
                if (path.isBlank()) p else "$p  ·  $path"
            }
            "grep_files" -> args.optString("pattern", "").take(40)
            "archive" -> {
                val a = args.optString("action", "zip")
                if (path.isNotBlank()) "${if (a == "unzip") "解压" else "压缩"} $path" else ""
            }
            "run_script" -> firstLine(args.optString("script", ""))
            "run_background" -> firstLine(args.optString("command", ""))
            "job_output", "job_kill" -> args.optString("task_id", "")
            "web_search" -> "「${args.optString("query", "").take(30)}」"
            "research" -> "「${args.optString("question", "").take(30)}」"
            "fetch_url" -> args.optString("url", "").removePrefix("https://").removePrefix("http://").take(40)
            "weather" -> args.optString("location", "")
            "todo_write" -> {
                val n = args.optJSONArray("todos")?.length() ?: 0
                if (n > 0) "$n 项" else ""
            }
            "memory_add" -> args.optString("text", "").take(24)
            "memory_search" -> "「${args.optString("query", "").take(24)}」"
            else -> ""
        }
    }

    /** 参数里的命令只显示第一行（多行脚本会把这一行撑满） */
    private fun firstLine(s: String): String {
        val line = s.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        return if (line.length > 46) line.take(46) + "…" else line
    }
}
