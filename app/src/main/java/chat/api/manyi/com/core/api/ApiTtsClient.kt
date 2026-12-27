package chat.api.manyi.com.core.api

import android.media.MediaPlayer
import chat.api.manyi.com.core.model.ProviderConfig
import chat.api.manyi.com.core.model.ProviderPreset
import chat.api.manyi.com.core.voice.TtsChunker
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * API 语音合成客户端
 *
 * 各家协议不同，按 preset.id 分流：
 *
 *  · 小米 MiMo：走 /chat/completions，不是 /audio/speech
 *      { model, messages:[{user:风格},{assistant:正文}], audio:{format,voice} }
 *      音频在 choices[0].message.audio.data（base64）
 *
 *  · DeepSeek：走 /v1/tools/tts，直接返回 wav 二进制（14.6）
 *      { text, voice_id: stella|tide, format: wav, filter_markdown: true }
 *
 *  · OpenAI 及兼容厂商：走 /audio/speech，直接返回二进制音频
 *      { model, input, voice, response_format, speed }
 *
 * 【14.6】长文本分段：按 TtsChunker 切成 ≤160 字的小段，
 * 逐段合成；第一段合成完立刻播放，同时后台继续合成下一段（预取），
 * 首音延迟从「整篇合成完」降到「第一段合成完」。
 * 合成期间通过 onConverting(done, total) 回调让界面显示「正在转换…」。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class ApiTtsClient {

    private var player: MediaPlayer? = null
    private var current: HttpURLConnection? = null
    @Volatile private var cancelled = false

    /** 播放状态回调 */
    var onStateChange: ((playing: Boolean) -> Unit)? = null

    /**
     * 【14.6】合成/转换进度回调：done = 已合成的段数，total = 总段数。
     * done < total 期间界面应显示「正在转换…」；done == total 表示全部合成完成。
     */
    var onConverting: ((done: Int, total: Int) -> Unit)? = null

    /** 当前朗读的段数与已播段数（供进度条显示 段 2/5） */
    @Volatile private var totalSegments = 0
    @Volatile private var playedSegments = 0

    fun segmentInfo(): Pair<Int, Int> = playedSegments to totalSegments

    /**
     * 合成并播放。
     *
     * @param cacheDir 音频落盘目录（MediaPlayer 需要文件）
     * @param onError 失败回调，调用方据此回落系统 TTS
     */
    fun speak(
        cfg: ProviderConfig,
        preset: ProviderPreset,
        text: String,
        voice: String,
        speed: Float,
        cacheDir: File,
        onError: (String) -> Unit,
    ) {
        stop()
        cancelled = false
        val segments = TtsChunker.split(text)
        if (segments.isEmpty()) {
            onError("没有可朗读的文本")
            return
        }
        totalSegments = segments.size
        playedSegments = 0
        onConverting?.invoke(0, segments.size)

        Thread {
            try {
                cleanOldFiles(cacheDir)
                cacheDir.mkdirs()

                // 第一段：先合成再开播（此时界面显示「正在转换…」）
                var firstFile = synthesizeWithRetry(cfg, preset, segments[0], voice, speed, cacheDir)
                if (cancelled) {
                    firstFile?.delete()
                    return@Thread
                }
                if (firstFile == null) {
                    onError("合成失败")
                    return@Thread
                }
                onConverting?.invoke(1, segments.size)
                playSegment(firstFile, index = 0, total = segments.size)

                // 后续段：边播边合成，播完一段再播下一段
                for (i in 1 until segments.size) {
                    if (cancelled) break
                    // 预取：如果上一段已经播完，这里会阻塞在合成上 —— 界面仍显示「正在转换…」
                    val file = synthesizeWithRetry(cfg, preset, segments[i], voice, speed, cacheDir)
                    if (cancelled) {
                        file?.delete()
                        break
                    }
                    if (file == null) {
                        if (!cancelled) onError("第 ${i + 1} 段合成失败")
                        break
                    }
                    onConverting?.invoke(i + 1, segments.size)
                    // 等上一段播完再切换（MediaPlayer 同一时刻只能播一个文件）
                    waitUntilPreviousFinished()
                    if (cancelled) {
                        file.delete()
                        break
                    }
                    playSegment(file, index = i, total = segments.size)
                }
            } catch (t: Throwable) {
                if (!cancelled) onError(t.message ?: "语音合成异常")
            }
        }.start()
    }

    /** 带一次重试的合成（网络抖动 / 429 时给一次机会） */
    private fun synthesizeWithRetry(
        cfg: ProviderConfig,
        preset: ProviderPreset,
        text: String,
        voice: String,
        speed: Float,
        cacheDir: File,
    ): File? {
        repeat(2) { attempt ->
            if (cancelled) return null
            val f = synthesize(cfg, preset, text, voice, speed, cacheDir)
            if (f != null) return f
            if (attempt == 0) runCatching { Thread.sleep(400) }
        }
        return null
    }

    /**
     * 清理旧的合成结果。
     * 只保留最近 5 分钟内的文件，更早的一律删掉——
     * 正常播放完会自己删，这里兜的是异常退出留下的残骸。
     */
    private fun cleanOldFiles(dir: File) {
        runCatching {
            val cutoff = System.currentTimeMillis() - 5 * 60 * 1000
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.startsWith("tts_") && f.lastModified() < cutoff) {
                    f.delete()
                }
            }
        }
    }

    /** 按厂商分流 */
    private fun synthesize(
        cfg: ProviderConfig,
        preset: ProviderPreset,
        text: String,
        voice: String,
        speed: Float,
        cacheDir: File,
    ): File? {
        cacheDir.mkdirs()
        return when {
            // 小米 MiMo：走 chat/completions 返回 base64
            preset.id == "mimo" -> synthesizeMimo(cfg, text, voice, cacheDir)
            // 【14.6】DeepSeek：走 /v1/tools/tts 返回 wav
            preset.id == "deepseek" -> synthesizeDeepSeek(cfg, text, voice, cacheDir)
            // OpenAI 及兼容：走 /audio/speech 返回二进制
            else -> synthesizeOpenAiStyle(cfg, preset, text, voice, speed, cacheDir)
        }
    }

    // ================= DeepSeek TTS（14.6） =================

    /**
     * DeepSeek 语音合成：`POST https://api.deepseek.com/v1/tools/tts`
     *
     * 请求体：{ text, voice_id: stella|tide, format: wav, filter_markdown: true }
     * 响应体：audio/wav 二进制（wav 或 pcm，默认 wav）
     * 限制：单次文本最多 10,000 计费字符、请求体 64 KiB；本客户端已按 ≤160 字分段。
     */
    private fun synthesizeDeepSeek(
        cfg: ProviderConfig,
        text: String,
        voice: String,
        cacheDir: File,
    ): File? {
        val base = cfg.baseUrl.trimEnd('/').ifBlank { "https://api.deepseek.com" }
        val url = URL("$base/v1/tools/tts")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 120_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "audio/wav, application/json")
            if (cfg.apiKey.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${cfg.apiKey}")
            }
        }
        current = conn

        // 音色：stella（海星，女声，默认）/ tide（暗潮，男声）；其它值回落默认
        val voiceId = when (voice.trim().lowercase()) {
            "tide" -> "tide"
            "stella" -> "stella"
            else -> "stella"
        }
        val body = JSONObject().apply {
            put("text", text)
            put("voice_id", voiceId)
            put("format", "wav")
            put("filter_markdown", true)
        }

        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        if (code !in 200..299) {
            val err = runCatching {
                (conn.errorStream ?: conn.inputStream)?.bufferedReader()?.use { r -> r.readText() }
            }.getOrNull().orEmpty()
            conn.disconnect()
            current = null
            val hint = when (code) {
                400 -> "文本为空或未通过内容审核"
                429 -> "并发请求数超限"
                503 -> "服务繁忙"
                504 -> "合成超时"
                else -> ""
            }
            throw IllegalStateException("DeepSeek TTS HTTP $code ${hint} ${err.take(160)}".trim())
        }

        val contentType = conn.contentType.orEmpty()
        val out = File(cacheDir, "tts_${System.currentTimeMillis()}_${(0..9999).random()}.wav")

        if (contentType.contains("application/json", true)) {
            // 少数网关会把二进制包成 JSON（audio 字段 base64）
            val raw = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            current = null
            val b64 = runCatching { JSONObject(raw).getString("audio") }.getOrNull()
                ?: runCatching { JSONObject(raw).getJSONObject("data").getString("audio") }.getOrNull()
                ?: throw IllegalStateException("DeepSeek TTS 响应缺少音频：${raw.take(160)}")
            out.outputStream().use {
                it.write(android.util.Base64.decode(b64, android.util.Base64.DEFAULT))
            }
        } else {
            conn.inputStream.use { input ->
                out.outputStream().use { os -> input.copyTo(os) }
            }
            conn.disconnect()
            current = null
        }
        return if (out.length() > 0) out else null
    }

    // ================= 小米 MiMo =================

    /**
     * MiMo 的 TTS 是 chat 接口：
     *  · role=user 放风格指令（可空）
     *  · role=assistant 放要读的正文
     *  · audio.format / voice 控制输出
     *
     * 音色克隆模型要求 voice 传音频样本 base64；
     * 音色设计模型不收 voice，靠 user 消息描述音色。
     */
    private fun synthesizeMimo(
        cfg: ProviderConfig,
        text: String,
        voice: String,
        cacheDir: File,
    ): File? {
        val url = URL(cfg.baseUrl.trimEnd('/') + "/chat/completions")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 120_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (cfg.apiKey.isNotBlank()) {
                setRequestProperty("api-key", cfg.apiKey)
                setRequestProperty("Authorization", "Bearer ${cfg.apiKey}")
            }
        }
        current = conn

        val isVoiceDesign = cfg.model.contains("voicedesign", true)
        val isVoiceClone = cfg.model.contains("voiceclone", true)

        val body = JSONObject().apply {
            put("model", cfg.model)

            val msgs = JSONArray()

            // user：风格 / 音色描述
            val styleText = when {
                isVoiceDesign -> voice.ifBlank { "温柔、轻快的女声，语速适中" }
                else -> ""
            }
            if (styleText.isNotBlank()) {
                msgs.put(JSONObject().put("role", "user").put("content", styleText))
            }

            // assistant：要朗读的正文
            msgs.put(JSONObject().put("role", "assistant").put("content", text))
            put("messages", msgs)

            put("audio", JSONObject().apply {
                put("format", "mp3")
                if (!isVoiceDesign) {
                    when {
                        // 克隆模型必须传样本 base64
                        isVoiceClone -> if (voice.isNotBlank()) put("voice", voice)
                        voice.isNotBlank() -> put("voice", voice)
                        else -> put("voice", "mimo_default")
                    }
                }
            })
        }

        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        if (code !in 200..299) {
            val err = runCatching {
                (conn.errorStream ?: conn.inputStream)?.bufferedReader()?.use { r -> r.readText() }
            }.getOrNull().orEmpty()
            conn.disconnect()
            current = null
            throw IllegalStateException("HTTP $code ${err.take(160)}")
        }

        // 响应是 JSON，音频在 base64 里
        val raw = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        current = null

        val b64 = runCatching {
            JSONObject(raw)
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getJSONObject("audio")
                .getString("data")
        }.getOrNull() ?: throw IllegalStateException(
            "响应里没有音频数据：${raw.take(160)}"
        )

        if (b64.isBlank()) return null

        val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
        val out = File(cacheDir, "tts_${System.currentTimeMillis()}_${(0..9999).random()}.mp3")
        out.outputStream().use { it.write(bytes) }
        return if (out.length() > 0) out else null
    }

    // ================= OpenAI 兼容 =================

    /** OpenAI 风格：POST /audio/speech 直接返回二进制音频 */
    private fun synthesizeOpenAiStyle(
        cfg: ProviderConfig,
        preset: ProviderPreset,
        text: String,
        voice: String,
        speed: Float,
        cacheDir: File,
    ): File? {
        val url = URL(cfg.baseUrl.trimEnd('/') + "/audio/speech")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 120_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (cfg.apiKey.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${cfg.apiKey}")
            }
        }
        current = conn

        val body = JSONObject().apply {
            put("model", cfg.model)
            put("input", text)
            if (voice.isNotBlank()) put("voice", voice) else put("voice", "alloy")
            put("response_format", "mp3")
            if (speed != 1.0f) put("speed", speed.toDouble())
        }

        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        if (code !in 200..299) {
            val err = runCatching {
                (conn.errorStream ?: conn.inputStream)?.bufferedReader()?.use { r -> r.readText() }
            }.getOrNull().orEmpty()
            conn.disconnect()
            current = null
            throw IllegalStateException("HTTP $code ${err.take(160)}")
        }

        // 有的厂商会返回 JSON 包着 base64，先看 Content-Type
        val contentType = conn.contentType.orEmpty()
        val out = File(cacheDir, "tts_${System.currentTimeMillis()}_${(0..9999).random()}.mp3")

        if (contentType.contains("application/json", true)) {
            val raw = conn.inputStream.bufferedReader().use { it.readText() }
            val b64 = runCatching {
                JSONObject(raw).getString("audio")
            }.getOrNull() ?: runCatching {
                JSONObject(raw).getJSONObject("data").getString("audio")
            }.getOrNull()
            conn.disconnect()
            current = null
            if (b64.isNullOrBlank()) {
                throw IllegalStateException("响应缺少音频：${raw.take(160)}")
            }
            out.outputStream().use {
                it.write(android.util.Base64.decode(b64, android.util.Base64.DEFAULT))
            }
        } else {
            conn.inputStream.use { input ->
                out.outputStream().use { os -> input.copyTo(os) }
            }
            conn.disconnect()
            current = null
        }

        return if (out.length() > 0) out else null
    }

    // ================= 播放 =================

    /** 等待上一段播完（最多等 2 分钟），被取消时立刻返回 */
    private fun waitUntilPreviousFinished() {
        val deadline = System.currentTimeMillis() + 120_000
        while (!cancelled && player != null && System.currentTimeMillis() < deadline) {
            val p = player ?: break
            val playing = runCatching { p.isPlaying }.getOrDefault(false)
            if (!playing) break
            runCatching { Thread.sleep(80) }
        }
    }

    /** 播放第 index 段；播完自动播下一段（由 speak 的循环驱动） */
    private fun playSegment(file: File, index: Int, total: Int) {
        if (cancelled) {
            file.delete()
            return
        }
        player?.release()
        player = try {
            MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    runCatching { file.delete() }
                    playedSegments = index + 1
                    // 只有最后一段播完才通知「播放结束」；
                    // 中间段结束不回调 false，否则界面会误以为朗读结束了
                    if (index >= total - 1) {
                        onStateChange?.invoke(false)
                    }
                }
                setOnErrorListener { _, _, _ ->
                    runCatching { file.delete() }
                    onStateChange?.invoke(false)
                    true
                }
                prepare()
                start()
            }
        } catch (t: Throwable) {
            // 解码失败（格式不支持等）也要清掉文件并复位状态
            file.delete()
            onStateChange?.invoke(false)
            return
        }
        onStateChange?.invoke(true)
    }

    // ---------------- 播放控制（12.3 第 3 项）----------------

    /** 当前音频总时长（毫秒），未知返回 0 */
    fun durationMs(): Int = runCatching {
        val p = player ?: return 0
        if (p.duration > 0) p.duration else 0
    }.getOrDefault(0)

    /** 当前播放位置（毫秒） */
    fun positionMs(): Int = runCatching {
        val p = player ?: return 0
        if (p.isPlaying || p.duration > 0) p.currentPosition else 0
    }.getOrDefault(0)

    /** 是否正在播放（暂停时不返回 true） */
    fun isReallyPlaying(): Boolean =
        runCatching { player?.isPlaying == true }.getOrDefault(false)

    /**
     * 暂停 / 继续。
     *
     * 只对 API 合成出来的音频有效 —— 系统 TTS 没有暂停这种概念，
     * 它的「暂停」只能是停止后从头再来，那样体验更差，所以干脆不提供。
     */
    fun pause() {
        runCatching { if (player?.isPlaying == true) player?.pause() }
    }

    fun resume() {
        runCatching { if (player?.isPlaying == false) player?.start() }
    }

    fun isPaused(): Boolean = runCatching {
        val p = player ?: return false
        p.duration > 0 && !p.isPlaying && p.currentPosition > 0
    }.getOrDefault(false)

    /** 停止播放并取消请求 */
    fun stop() {
        cancelled = true
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { current?.disconnect() }
        current = null
        totalSegments = 0
        playedSegments = 0
        onStateChange?.invoke(false)
    }

    fun isPlaying(): Boolean = runCatching { player?.isPlaying == true }.getOrDefault(false)

    fun release() {
        stop()
        onStateChange = null
        onConverting = null
    }
}
