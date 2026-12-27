package chat.api.manyi.com.core

import android.content.Context
import android.net.Uri
import android.os.Build
import chat.api.manyi.com.App
import chat.api.manyi.com.core.store.SettingsStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 运行日志与错误报告
 *
 * 对应清单第 14 项「关于页增加导出日志与错误报告」。
 *
 * 设计取舍：
 *  · 走内存环形缓冲（最多 [MAX_LOGS] 条），不落盘、不常驻 IO，
 *    崩溃时靠 App 已有的 last_crash.txt 兜底；
 *  · 导出的报告必须脱敏：任何形如 API Key 的串一律替换成 `***`，
 *    服务商配置里只保留 id / 名称 / 地址，绝不写密钥；
 *  · 编码统一 UTF-8，文件名带时间戳，方便用户回传。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object LogExport {

    /** 环形缓冲上限 */
    const val MAX_LOGS = 2000

    /** 错误报告里附带的日志尾部行数 */
    private const val TAIL_LINES = 200

    private val buffer = ArrayDeque<String>(MAX_LOGS)
    private val lock = Any()
    private val timeFmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    // ---------------- 写日志 ----------------

    /** 记一条日志（线程安全，永不抛异常） */
    fun log(tag: String, msg: String) {
        runCatching {
            val line = "${timeFmt.format(Date())} [${tag.take(24)}] ${msg.take(2000)}"
            synchronized(lock) {
                if (buffer.size >= MAX_LOGS) buffer.removeFirst()
                buffer.addLast(line)
            }
            // 同时丢一份给 logcat，方便接 adb 时对照
            android.util.Log.d("Chatsuper/${tag.take(20)}", msg.take(800))
        }
    }

    /** 当前缓冲内的日志行数 */
    fun logCount(): Int = synchronized(lock) { buffer.size }

    /** 清空缓冲（「清空全部数据」时顺手调用） */
    fun clearLogs() = synchronized(lock) { buffer.clear() }

    private fun tail(count: Int): List<String> = synchronized(lock) {
        val n = count.coerceAtMost(buffer.size)
        if (n <= 0) emptyList() else buffer.toList().subList(buffer.size - n, buffer.size)
    }

    // ---------------- 导出内容 ----------------

    /**
     * 运行日志：内存日志 + 应用 / 系统 / 设备基本信息。
     */
    fun dumpLogs(context: Context): String {
        val sb = StringBuilder()
        sb.append("==== 微涟 Chat 运行日志 ====\n")
        sb.append("导出时间：").append(nowText()).append('\n')
        sb.append('\n').append("---- 设备与环境 ----\n")
        sb.append(deviceInfo(context))
        sb.append('\n').append("---- 日志（最近 ").append(MAX_LOGS).append(" 条，共 ")
            .append(logCount()).append(" 条）----\n")
        val all = tail(MAX_LOGS)
        if (all.isEmpty()) {
            sb.append("（本次运行还没有日志）\n")
        } else {
            all.forEach { sb.append(it).append('\n') }
        }
        sb.append('\n').append("开发者：").append(App.AUTHOR)
            .append(" · ").append(App.EMAIL).append('\n')
        return sb.toString()
    }

    /**
     * 错误报告：崩溃日志 + 设备信息 + 设置快照（脱敏）+ 日志尾部 200 行。
     *
     * 脱敏规则：
     *  · 设置快照里只写服务商 id / 名称 / 地址，不写 key；
     *  · 全文再跑一遍 [sanitize]，把长得像密钥的串统一替换成 ***。
     */
    fun buildErrorReport(context: Context): String {
        val sb = StringBuilder()
        sb.append("==== 微涟 Chat 错误报告 ====\n")
        sb.append("导出时间：").append(nowText()).append('\n')

        // ---- 崩溃信息 ----
        sb.append('\n').append("---- 崩溃日志 ----\n")
        val crash = runCatching {
            val f = CrashFile.of(context)
            if (f.exists()) f.readText(Charsets.UTF_8) else ""
        }.getOrDefault("")
        if (crash.isBlank()) {
            sb.append("（没有崩溃记录）\n")
        } else {
            sb.append(crash.takeLast(20_000)).append('\n')
        }

        // ---- 设备与环境 ----
        sb.append('\n').append("---- 设备与环境 ----\n")
        sb.append(deviceInfo(context))

        // ---- 设置快照（脱敏）----
        sb.append('\n').append("---- 设置快照（已脱敏）----\n")
        sb.append(settingsSnapshot(context))

        // ---- 日志尾部 ----
        sb.append('\n').append("---- 日志尾部（最近 ").append(TAIL_LINES).append(" 行）----\n")
        val lines = tail(TAIL_LINES)
        if (lines.isEmpty()) sb.append("（无日志）\n") else lines.forEach { sb.append(it).append('\n') }

        sb.append('\n').append("开发者：").append(App.AUTHOR)
            .append(" · ").append(App.EMAIL).append('\n')

        return sanitize(sb.toString())
    }

    /** 设备 / 系统 / 应用信息 */
    private fun deviceInfo(context: Context? = null): String = buildString {
        append("应用：微涟 Chat（Chatsuper）").append(' ')
            .append(App.VERSION_NAME).append('\n')
        append("包名：").append(
            runCatching { context?.packageName ?: App.instance.packageName }.getOrNull()
                ?: "com.deepseek.cyrene"
        ).append('\n')
        append("机型：").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
        append("品牌：").append(Build.BRAND).append(' ').append(Build.DEVICE).append('\n')
        append("系统：Android ").append(Build.VERSION.RELEASE)
            .append("（API ").append(Build.VERSION.SDK_INT).append("）\n")
        append("ABI：").append(Build.SUPPORTED_ABIS.joinToString(", ")).append('\n')
        append("语言/地区：").append(Locale.getDefault().toString()).append('\n')
        append("时区：").append(java.util.TimeZone.getDefault().id).append('\n')
    }

    /** 设置快照。只输出可公开的配置项，任何密钥都不写进来 */
    private fun settingsSnapshot(context: Context): String {
        val sb = StringBuilder()
        runCatching {
            val s = SettingsStore(context)
            sb.append("主题色：").append(s.themeColor).append('\n')
            sb.append("深色模式：").append(
                when (s.themeMode) {
                    1 -> "浅色"
                    2 -> "深色"
                    else -> "跟随系统"
                }
            ).append('\n')
            sb.append("字号：").append(s.fontSize).append("sp\n")
            sb.append("界面缩放：").append(s.uiScale).append("%\n")
            sb.append("当前供应商：").append(s.activePresetId).append('\n')
            sb.append("思考模式：").append(if (s.thinkingEnabled) "开" else "关")
                .append("（").append(s.thinkingEffort.ifBlank { "默认" }).append("）\n")
            sb.append("联网搜索：").append(if (s.webSearchEnabled) "开" else "关").append('\n')
            sb.append("温度：").append(s.temperature).append('\n')
            sb.append("最大输出：").append(if (s.maxTokens <= 0) "不限" else s.maxTokens.toString()).append('\n')
            sb.append("上下文条数：").append(if (s.contextLimit <= 0) "不限" else s.contextLimit.toString()).append('\n')
            sb.append("系统提示词长度：").append(s.systemPrompt.length).append(" 字\n")

            // 自定义服务商：只留可公开字段
            val profiles = s.loadProfiles()
            sb.append("自定义服务商：").append(profiles.size).append(" 个\n")
            profiles.forEach { p ->
                sb.append("  · ").append(p.displayName)
                    .append(" | ").append(p.presetId)
                    .append(" | ").append(p.baseUrl)
                    .append(" | 模型 ").append(p.models.size).append(" 个")
                    .append(" | 密钥：***\n")
            }

            // 隐藏项与价格覆盖的规模，排障时有用且不含敏感信息
            sb.append("隐藏供应商：").append(s.loadHiddenPresets().size).append(" 个\n")
            sb.append("隐藏模型：").append(s.loadHiddenModels().size).append(" 个\n")
            sb.append("自定义价格：").append(s.loadModelParams().count { it.value.hasPrice }).append(" 个模型\n")
            sb.append("日志条数：").append(logCount()).append('\n')
        }.onFailure { sb.append("（读取设置失败：").append(it.message ?: "未知").append("）\n") }
        return sb.toString()
    }

    // ---------------- 写文件 ----------------

    /**
     * 把内容写进用户选好的 Uri（`ActivityResultContracts.CreateDocument` 拿到的那个）。
     * @return true 表示写入成功
     */
    fun exportToUri(context: Context, uri: Uri, content: String): Boolean = runCatching {
        context.contentResolver.openOutputStream(uri)?.use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
            out.flush()
            true
        } ?: false
    }.getOrDefault(false)

    /** 建议的文件名，带时间戳，避免多次导出互相覆盖 */
    fun suggestLogName(): String =
        "chatsuper-log-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".txt"

    fun suggestReportName(): String =
        "chatsuper-report-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".txt"

    // ---------------- 脱敏 ----------------

    /**
     * 密钥脱敏。
     *
     * 覆盖常见形态：sk-xxx / sk-proj-xxx / sk-or-v1-xxx / AIza... / bce-v3/ALTAK-...，
     * 以及任何 `xxx_key=值` 这种键值对写法。宁可多替换，也不能漏一个。
     */
    fun sanitize(text: String): String {
        var s = text
        val patterns = listOf(
            Regex("(?i)sk-[A-Za-z0-9_\\-]{8,}"),
            Regex("sk-proj-[A-Za-z0-9_\\-]{8,}"),
            Regex("sk-or-v1-[A-Za-z0-9_\\-]{8,}"),
            Regex("AIza[0-9A-Za-z_\\-]{20,}"),
            Regex("bce-v3/[A-Za-z0-9/\\-_]{8,}"),
            Regex("(?i)(api[_-]?key|apikey|token|secret|password|authorization)\\s*[:=]\\s*\\S+"),
            Regex("(?i)Bearer\\s+[A-Za-z0-9_\\-.]{8,}"),
        )
        patterns.forEach { s = it.replace(s, "***") }
        return s
    }

    private fun nowText(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    /**
     * 避免直接依赖 App.crashFile（Application 可能尚未初始化）：
     * 用 filesDir 拼同一个路径。
     */
    private object CrashFile {
        fun of(context: Context): java.io.File =
            java.io.File(context.filesDir, "last_crash.txt")
    }
}
