package chat.api.manyi.com.ui.chat

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import chat.api.manyi.com.R
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.component.rippleBg
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.dp

/**
 * TTS 播放控制条
 *
 * ## 为什么需要它
 *
 * 点一下朗读只能「全有或全无」：不知道还要读多久、不能暂停、
 * 想停下来只能再点一次按钮。读长文时这体验很差 ——
 * 用户听到一半想思考一下都没办法。
 *
 * 这里补上 DSH 级别的基本控制：
 *
 * ```
 *   🔊 ━━━━━━━━●────────  0:12 / 1:40   ⏸   ⏹
 * ```
 *
 * ## 进度条为什么用自绘而不是 ProgressBar
 *
 * 系统 `ProgressBar` 在深色主题 + 自定义主题色下很难调成和别处一致的观感
 * （它有自己的 tint 逻辑和高度约束）。这里内容很单纯 ——
 * 一条细轨 + 一个圆点 —— 自己画反而更可控，也省一次布局测量。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class TtsPlayBar(private val act: ScaledActivity) {

    private val colors: WeilianTokens.Colors =
        chat.api.manyi.com.ui.design.WeilianTheme.colors(act)

    /** 整条控制条 */
    val view: LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(act.dp(14), act.dp(8), act.dp(14), act.dp(8))
        background = weilianBg(
            colors.surfaceContainerHigh,
            act.dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
        )
        visibility = View.GONE
    }

    private val progress: ProgressView = ProgressView()

    private val timeText: TextView = TextView(act).apply {
        text = "0:00 / 0:00"
        textSize = 11f
        setTextColor(colors.onSurfaceVariant)
        includeFontPadding = false
        setPadding(act.dp(8), 0, act.dp(8), 0)
    }

    private val playPause: TextView = iconButton(R.drawable.ic_pause) { onToggle?.invoke() }
    private val stopBtn: TextView = iconButton(R.drawable.ic_close) { onStop?.invoke() }

    /** 点暂停/继续 */
    var onToggle: (() -> Unit)? = null

    /** 点停止 */
    var onStop: (() -> Unit)? = null

    init {
        view.addView(TextView(act).apply {
            text = "🔊"
            textSize = 13f
            setPadding(0, 0, act.dp(6), 0)
        })
        view.addView(progress, LinearLayout.LayoutParams(0, act.dp(20), 1f))
        view.addView(timeText)
        view.addView(playPause)
        view.addView(stopBtn)
    }

    private fun iconButton(icon: Int, onClick: () -> Unit): TextView = TextView(act).apply {
        setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0)
        compoundDrawablePadding = 0
        gravity = Gravity.CENTER
        setTextColor(colors.onSecondaryContainer)
        background = rippleBg(
            act,
            weilianBg(colors.surfaceContainer, act.dp(WeilianTokens.Shape.FULL.toInt()).toFloat()),
            colors.ripple,
        )
        layoutParams = LinearLayout.LayoutParams(act.dp(32), act.dp(32)).apply {
            marginStart = act.dp(6)
        }
        setOnClickListener { onClick() }
    }

    /** 显示并更新状态 */
    fun show(playing: Boolean, paused: Boolean, posMs: Int, durMs: Int) {
        view.visibility = View.VISIBLE
        enableControls()
        progress.setProgress(posMs, durMs)
        timeText.text = "${fmt(posMs)} / ${fmt(durMs)}"
        // 暂停中显示播放图标，播放中显示暂停图标
        val icon = if (playing && !paused) R.drawable.ic_pause else R.drawable.ic_play
        playPause.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0)
        playPause.setTag(icon)
    }

    /**
     * 【14.6】显示「正在转换…」状态：合成尚未开始播放时调用。
     *
     * @param done 已合成的段数；total 总段数（>0 时显示进度）
     */
    fun showConverting(done: Int, total: Int) {
        view.visibility = View.VISIBLE
        progress.setProgress(0, 0)
        timeText.text = if (total > 1) "正在转换… $done/$total" else "正在转换…"
        // 转换中不可暂停（还没有音频可播），只保留停止
        playPause.alpha = 0.35f
        playPause.isEnabled = false
        val icon = R.drawable.ic_pause
        playPause.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0)
        playPause.setTag(icon)
    }

    /** 退出转换态、恢复播放控制按钮可用 */
    private fun enableControls() {
        playPause.alpha = 1f
        playPause.isEnabled = true
    }

    fun hide() {
        view.visibility = View.GONE
        enableControls()
    }

    /** 毫秒 -> m:ss */
    private fun fmt(ms: Int): String {
        val total = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(total / 60, total % 60)
    }

    /**
     * 自绘进度条。
     *
     * 只做「显示」不接触摸 —— 拖动定位需要 MediaPlayer.seekTo，
     * 而跳到未解码位置会有杂音。真要做成可拖的，得先补齐 seek 的稳定性。
     */
    private inner class ProgressView : View(act) {
        private var ratio = 0f

        fun setProgress(pos: Int, dur: Int) {
            ratio = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
            invalidate()
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            val cy = height / 2f
            val h = act.dp(3).toFloat()
            // 轨道
            paint.color = colors.outlineVariant.alpha(0.45f)
            canvas.drawRoundRect(
                0f, cy - h / 2, width.toFloat(), cy + h / 2, h, h, paint
            )
            // 已完成部分
            paint.color = colors.primary
            val w = width * ratio
            if (w > 0f) {
                canvas.drawRoundRect(0f, cy - h / 2, w, cy + h / 2, h, h, paint)
            }
            // 圆点
            val r = act.dp(5).toFloat()
            canvas.drawCircle(w.coerceIn(r, width - r), cy, r, paint)
        }
    }
}
