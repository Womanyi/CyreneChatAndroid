package chat.api.manyi.com.core.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID

/**
 * 语音朗读（TTS）
 *
 * 使用系统内置的语音引擎，不引入任何额外依赖。
 *
 * ## 为什么以前「TTS 没反应」
 *
 * 旧实现有三个叠加的坑，每一个都足以让朗读静默失败：
 *
 * 1. **失败无出路**：`ready` 只在初始化回调 SUCCESS 时置位。引擎缺失或
 *    语言包未下载时回调 status≠SUCCESS，`ready` 永远是 false，而
 *    `speak()` 会把文本塞进 `pending` 再调 `init()` —— 但 `init()` 开头
 *    就是 `if (tts != null) return`，于是这次调用直接返回，
 *    `pending` 里的文本再也不会被读。
 *
 * 2. **错误全吞掉**：`UtteranceProgressListener.onError` 只把 speaking
 *    置回 false，不给任何提示。用户看到的就是「点了没反应」。
 *
 * 3. **语言包状态没检查**：`tts.language = Locale.CHINA` 的返回值
 *    （LANG_MISSING_DATA / LANG_NOT_SUPPORTED）被直接丢弃。
 *    国产 ROM 上这种情况非常常见。
 *
 * 现在这三条都给出**明确的失败原因**，而不是静默。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class VoiceOutput(private val context: Context) {

    private var tts: TextToSpeech? = null
    private var ready = false
    private var speaking = false
    private var pending: String? = null
    private var currentUtterance: String? = null
    /**
     * 【14.6】分段朗读：本次朗读所有段的 utteranceId 集合，以及最后一段的 id。
     * 只有最后一段播完（onDone）才算整次朗读结束；
     * 中间段的 onDone 不能把 speaking 置 false，否则界面会以为朗读已经停了。
     */
    private val segmentIds = java.util.Collections.synchronizedSet(HashSet<String>())
    @Volatile private var lastUtterance: String? = null

    /** 引擎是否在初始化中（避免重复创建实例） */
    private var initializing = false

    /** 朗读状态变化回调 */
    var onStateChange: ((speaking: Boolean) -> Unit)? = null

    /**
     * 失败回调：引擎不可用、语言包缺失、合成出错。
     * 参数是可以直接展示给用户的中文说明。
     */
    var onError: ((message: String) -> Unit)? = null

    fun init() {
        if (tts != null || initializing) return
        initializing = true
        tts = TextToSpeech(context) { status ->
            initializing = false
            if (status != TextToSpeech.SUCCESS) {
                ready = false
                pending = null
                onError?.invoke(
                    "系统语音引擎不可用。请到「系统设置 → 无障碍 → 文字转语音」" +
                        "里安装并启用一个语音引擎（例如「讯飞语记」或系统自带 TTS）。"
                )
                return@TextToSpeech
            }

            // 语言包检查：这一步以前被完全忽略
            val lang = runCatching { tts?.setLanguage(Locale.CHINA) }
                .getOrNull() ?: TextToSpeech.LANG_NOT_SUPPORTED
            when (lang) {
                TextToSpeech.LANG_MISSING_DATA -> {
                    ready = false
                    pending = null
                    onError?.invoke(
                        "语音引擎缺少中文语言包。请到「系统设置 → 无障碍 → " +
                            "文字转语音」里下载中文语音数据后再试。"
                    )
                    return@TextToSpeech
                }
                TextToSpeech.LANG_NOT_SUPPORTED -> {
                    // 不直接判死：有些引擎不认 Locale.CHINA 但能读中文。
                    // 退一步用默认语言，真不行会在 speak 的 onError 里报出来。
                    runCatching { tts?.language = Locale.getDefault() }
                }
            }

            ready = true
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    speaking = true
                    notifyState()
                }

                override fun onDone(utteranceId: String?) {
                    // 只认当前这条：切换朗读时旧的 onDone 会晚到，
                    // 不做判断会把新一轮的 speaking 误置成 false
                    // 【14.6】分段朗读：中间段播完不算结束，只有最后一段才收尾
                    if (utteranceId == null) return
                    if (utteranceId != lastUtterance) return
                    speaking = false
                    segmentIds.clear()
                    notifyState()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId != null && !segmentIds.contains(utteranceId)) return
                    speaking = false
                    segmentIds.clear()
                    notifyState()
                    onError?.invoke("朗读失败，语音引擎没有给出原因。可以换个引擎再试。")
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (utteranceId != null && !segmentIds.contains(utteranceId)) return
                    speaking = false
                    segmentIds.clear()
                    notifyState()
                    onError?.invoke("朗读失败：${describeError(errorCode)}")
                }
            })

            // 如果初始化前有排队的文本，现在开始朗读
            pending?.let {
                pending = null
                speak(it)
            }
        }
    }

    /**
     * 朗读文本。若引擎尚未就绪，会排队等待。
     * @param text 要朗读的纯文本
     */
    fun speak(text: String) {
        val clean = normalize(text)
        if (clean.isBlank()) return

        if (!ready) {
            pending = clean
            // 这里要区分「实例存在但没就绪」和「压根没建」。
            // 旧代码直接 return，导致实例存在但初始化失败时永远读不出来。
            if (tts == null && !initializing) init()
            return
        }
        // 若正在朗读则先停
        if (speaking) stop()

        // 【14.6】长文本分段：系统 TTS 单次 speak 有长度限制，长文会被截断或失败。
        // 按自然停顿切成 ≤160 字的段，第一段 QUEUE_FLUSH、其余 QUEUE_ADD 顺序排队。
        val segments = TtsChunker.split(clean)
        if (segments.isEmpty()) return
        val batch = UUID.randomUUID().toString()
        currentUtterance = batch
        segmentIds.clear()
        lastUtterance = null
        speaking = true
        notifyState()
        segments.forEachIndexed { idx, seg ->
            val id = "$batch#$idx"
            segmentIds.add(id)
            if (idx == segments.lastIndex) lastUtterance = id
            val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val rc = tts?.speak(seg, mode, null, id)
            if (rc == TextToSpeech.ERROR) {
                speaking = false
                segmentIds.clear()
                notifyState()
                onError?.invoke("朗读启动失败，语音引擎拒绝了这次请求。")
                return
            }
        }
    }

    /** 停止朗读 */
    fun stop() {
        if (tts == null) return
        tts?.stop()
        speaking = false
        segmentIds.clear()
        lastUtterance = null
        notifyState()
    }

    /** 切换朗读：正在读则停，否则读 */
    fun toggle(text: String) {
        if (speaking) stop() else speak(text)
    }

    fun isSpeaking(): Boolean = speaking

    fun isAvailable(): Boolean = ready

    /**
     * 引擎自检：给「测试」按钮用。
     *
     * 返回 null 表示一切就绪；否则返回可直接展示的原因。
     * 不在就绪状态时会顺手触发一次初始化 —— 用户点测试时才建实例，
     * 比在启动时就占用引擎更合适。
     */
    fun diagnose(): String? {
        if (!ready) {
            if (tts == null && !initializing) init()
            return "语音引擎还在初始化，请稍等一秒再点一次测试。"
        }
        return null
    }

    fun release() {
        speaking = false
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready = false
        initializing = false
        pending = null
        currentUtterance = null
        segmentIds.clear()
        lastUtterance = null
    }

    private fun notifyState() {
        onStateChange?.invoke(speaking)
    }

    /** 把 TextToSpeech 的错误码翻成人话 */
    private fun describeError(code: Int): String = when (code) {
        TextToSpeech.ERROR_SYNTHESIS -> "引擎合成失败，可能是语言包没下载完整"
        TextToSpeech.ERROR_SERVICE -> "语音引擎服务异常，试试重启应用"
        TextToSpeech.ERROR_OUTPUT -> "音频输出失败，检查是否被其他应用占用"
        TextToSpeech.ERROR_NETWORK -> "需要联网的语音引擎连不上网络"
        TextToSpeech.ERROR_NETWORK_TIMEOUT -> "语音引擎网络超时"
        TextToSpeech.ERROR_INVALID_REQUEST -> "朗读请求无效（文本过长或为空）"
        TextToSpeech.ERROR_NOT_INSTALLED_YET -> "语音数据还没下载完"
        else -> "错误码 $code"
    }

    /**
     * 清理 Markdown 与特殊标记，得到适合朗读的纯文本。
     * 表情占位符、代码块、链接语法都会被剥离。
     */
    private fun normalize(raw: String): String {
        var s = raw

        // 去掉表情占位符 [表情:xxx]
        s = s.replace(Regex("\\[表情:[^\\]]*\\]"), "")

        // 去掉代码块内容（读代码没意义）
        s = s.replace(Regex("```[\\s\\S]*?```"), " 代码块 ")

        // 行内代码
        s = s.replace(Regex("`([^`]*)`"), "$1")

        // 图片与链接
        s = s.replace(Regex("!\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
        s = s.replace(Regex("\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")

        // 标题、强调、引用标记
        s = s.replace(Regex("(?m)^#{1,6}\\s*"), "")
        s = s.replace(Regex("(?m)^>\\s?"), "")
        s = s.replace(Regex("\\*\\*([^*]*)\\*\\*"), "$1")
        s = s.replace(Regex("\\*([^*]*)\\*"), "$1")
        s = s.replace(Regex("_{1,2}([^_]*){1,2}"), "$1")

        // 表格分隔线
        s = s.replace(Regex("(?m)^\\|?[\\s:-]*\\|[\\s:|-]*$"), "")
        s = s.replace("|", " ")

        // 连续空白归一
        s = s.replace(Regex("[ \\t]+"), " ")
        s = s.replace(Regex("\\n{3,}"), "\n\n")

        return s.trim()
    }
}
