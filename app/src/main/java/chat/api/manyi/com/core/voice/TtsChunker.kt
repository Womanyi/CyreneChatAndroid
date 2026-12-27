package chat.api.manyi.com.core.voice

/**
 * 长文本分段工具（14.6）
 *
 * 为什么需要它：
 *  · API 语音合成：整段文本一次发给 TTS，首音等待久、部分接口有长度上限；
 *    切成小段后第一段合成完就能立刻播，后面的边播边合成。
 *  · 系统 TTS：单次 speak 有长度限制，长文本会被截断或直接失败。
 *
 * 切分优先级（尽量在自然停顿处断开，不把一句话切碎）：
 *  1. 段落边界（换行）
 *  2. 句末标点：。！？；!?;
 *  3. 逗号、顿号、冒号：，、：,
 *  4. 空格（英文单词之间）
 *  5. 实在没有标点才按长度硬切
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object TtsChunker {

    /** 单段目标长度（字符）：中文 TTS 约 15~30 秒，首音延迟可接受 */
    const val DEFAULT_MAX_CHARS = 160

    /**
     * 把长文本切成若干段。
     *
     * @param text 已清洗过的纯文本
     * @param maxChars 单段最大长度
     * @return 非空片段列表；输入为空返回空列表
     */
    fun split(text: String, maxChars: Int = DEFAULT_MAX_CHARS): List<String> {
        val raw = text.trim()
        if (raw.isEmpty()) return emptyList()
        if (maxChars <= 0) return listOf(raw)

        val out = ArrayList<String>()
        var rest = raw

        while (rest.isNotEmpty()) {
            if (rest.length <= maxChars) {
                out.add(rest.trim())
                break
            }
            // 在 [0, maxChars] 窗口里找最靠后的自然断点
            val window = rest.substring(0, maxChars)
            var cut = -1

            // 1) 换行（段落）
            cut = window.lastIndexOf('\n')
            // 2) 句末标点（后面紧跟空白或已到窗口尾都行）
            if (cut < maxChars / 3) {
                val m = Regex("[。！？；!?;]").findAll(window).lastOrNull()
                if (m != null) cut = m.range.last + 1
            }
            // 3) 逗号 / 顿号 / 冒号
            if (cut < maxChars / 3) {
                val m = Regex("[，、：,：]").findAll(window).lastOrNull()
                if (m != null) cut = m.range.last + 1
            }
            // 4) 空格（英文）
            if (cut < maxChars / 3) {
                val sp = window.lastIndexOf(' ')
                if (sp > 0) cut = sp + 1
            }
            // 5) 硬切
            if (cut <= 0) cut = maxChars

            val piece = rest.substring(0, cut).trim()
            if (piece.isNotEmpty()) out.add(piece)
            rest = rest.substring(cut).trimStart()
        }
        return out
    }
}
