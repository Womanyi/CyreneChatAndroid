package chat.api.manyi.com.core.store

import android.content.Context
import chat.api.manyi.com.core.model.Pricing
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 用量统计
 * 按天聚合 token 与费用，支持按服务商 / 模型分组
 */
class UsageStore(context: Context) {

    private val sp = context.getSharedPreferences("chatsuper_usage", Context.MODE_PRIVATE)

    data class Record(
        val id: String,
        val ts: Long,
        val presetId: String,
        val model: String,
        val prompt: Int,
        val completion: Int,
        val cached: Int,
        val cost: Double,
        val currency: String,
        val isPeak: Boolean,
        val failed: Boolean,
        val conversationTitle: String,
    )

    data class Aggregate(
        val calls: Int = 0,
        val prompt: Long = 0,
        val completion: Long = 0,
        val cost: Double = 0.0,
        val currency: String = "CNY",
    ) {
        fun totalTokens(): Long = prompt + completion
        fun costText(): String {
            val sym = if (currency == "USD") "$" else "¥"
            return "%s%.3f".format(sym, cost)
        }
    }

    // ---------------- 写入 ----------------

    fun add(
        presetId: String,
        model: String,
        prompt: Int,
        completion: Int,
        cached: Int,
        failed: Boolean = false,
        conversationTitle: String = "",
    ) {
        val peak = Pricing.isPeakNow()
        val cost = Pricing.estimate(presetId, model, prompt - cached, cached, completion, peak)
        val rec = Record(
            id = java.util.UUID.randomUUID().toString(),
            ts = System.currentTimeMillis(),
            presetId = presetId,
            model = model,
            prompt = prompt,
            completion = completion,
            cached = cached,
            cost = if (cost.estimated) 0.0 else cost.total,
            currency = cost.currency,
            isPeak = peak,
            failed = failed,
            conversationTitle = conversationTitle,
        )
        val list = loadAll().toMutableList()
        list.add(rec)
        persist(list)
    }

    // ---------------- 读取 ----------------

    fun loadAll(): List<Record> {
        val raw = sp.getString("records", "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { o ->
                    Record(
                        id = o.optString("id"),
                        ts = o.optLong("ts"),
                        presetId = o.optString("presetId"),
                        model = o.optString("model"),
                        prompt = o.optInt("prompt"),
                        completion = o.optInt("completion"),
                        cached = o.optInt("cached"),
                        cost = o.optDouble("cost", 0.0),
                        currency = o.optString("currency", "CNY"),
                        isPeak = o.optBoolean("isPeak"),
                        failed = o.optBoolean("failed"),
                        conversationTitle = o.optString("conversationTitle"),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persist(list: List<Record>) {
        // 只保留最近 5000 条
        val trimmed = list.sortedByDescending { it.ts }.take(5000)
        val arr = JSONArray()
        trimmed.forEach { r ->
            arr.put(JSONObject().apply {
                put("id", r.id); put("ts", r.ts)
                put("presetId", r.presetId); put("model", r.model)
                put("prompt", r.prompt); put("completion", r.completion)
                put("cached", r.cached); put("cost", r.cost)
                put("currency", r.currency); put("isPeak", r.isPeak)
                put("failed", r.failed); put("conversationTitle", r.conversationTitle)
            })
        }
        sp.edit().putString("records", arr.toString()).apply()
    }

    // ---------------- 聚合 ----------------

    fun today(): Aggregate = since(startOfDay(System.currentTimeMillis()))

    fun thisWeek(): Aggregate = since(startOfWeek())

    fun thisMonth(): Aggregate = since(startOfMonth())

    fun since(ts: Long): Aggregate {
        val list = loadAll().filter { it.ts >= ts }
        return Aggregate(
            calls = list.size,
            prompt = list.sumOf { it.prompt.toLong() },
            completion = list.sumOf { it.completion.toLong() },
            cost = list.sumOf { it.cost },
            currency = list.firstOrNull()?.currency ?: "CNY",
        )
    }

    /** 按服务商聚合 */
    fun byPreset(since: Long): List<Pair<String, Aggregate>> {
        val list = loadAll().filter { it.ts >= since }
        return list.groupBy { it.presetId }.map { (pid, rows) ->
            pid to Aggregate(
                calls = rows.size,
                prompt = rows.sumOf { it.prompt.toLong() },
                completion = rows.sumOf { it.completion.toLong() },
                cost = rows.sumOf { it.cost },
                currency = rows.firstOrNull()?.currency ?: "CNY",
            )
        }.sortedByDescending { it.second.totalTokens() }
    }

    /** 按模型聚合 */
    fun byModel(since: Long): List<Pair<String, Aggregate>> {
        val list = loadAll().filter { it.ts >= since }
        return list.groupBy { it.model }.map { (m, rows) ->
            m to Aggregate(
                calls = rows.size,
                prompt = rows.sumOf { it.prompt.toLong() },
                completion = rows.sumOf { it.completion.toLong() },
                cost = rows.sumOf { it.cost },
                currency = rows.firstOrNull()?.currency ?: "CNY",
            )
        }.sortedByDescending { it.second.totalTokens() }
    }

    /** 最近 N 天每日用量 */
    fun daily(days: Int = 7): List<Pair<String, Aggregate>> {
        val fmt = SimpleDateFormat("MM-dd", Locale.CHINA)
        val out = ArrayList<Pair<String, Aggregate>>()
        val cal = Calendar.getInstance()
        for (i in days - 1 downTo 0) {
            val c = Calendar.getInstance()
            c.add(Calendar.DAY_OF_YEAR, -i)
            c.set(Calendar.HOUR_OF_DAY, 0)
            c.set(Calendar.MINUTE, 0)
            c.set(Calendar.SECOND, 0)
            c.set(Calendar.MILLISECOND, 0)
            val start = c.timeInMillis
            val end = start + 86_400_000L
            val rows = loadAll().filter { it.ts in start until end }
            out.add(fmt.format(Date(start)) to Aggregate(
                calls = rows.size,
                prompt = rows.sumOf { it.prompt.toLong() },
                completion = rows.sumOf { it.completion.toLong() },
                cost = rows.sumOf { it.cost },
                currency = rows.firstOrNull()?.currency ?: "CNY",
            ))
        }
        return out
    }

    fun clear() {
        sp.edit().clear().apply()
    }

    // ---------------- 时间边界 ----------------

    private fun startOfDay(ts: Long): Long = Calendar.getInstance().apply {
        timeInMillis = ts
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun startOfWeek(): Long = Calendar.getInstance().apply {
        set(Calendar.DAY_OF_WEEK, firstDayOfWeek)
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** 供 UI 调用 */
    fun startOfMonthPublic(): Long = startOfMonth()

    /**
     * 导出为 CSV 文本。
     *
     * 用 UTF-8 BOM 开头，Excel 打开不乱码。
     */
    fun exportCsv(records: List<Record>? = null): String {
        val list = records ?: loadAll()
        val sb = StringBuilder()
        // BOM
        sb.append('\uFEFF')
        sb.append("时间,服务商,模型,输入tokens,输出tokens,缓存tokens,总tokens,费用,状态,对话\n")
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
        list.forEach { r ->
            sb.append(fmt.format(java.util.Date(r.ts))).append(',')
            sb.append(esc(r.presetId)).append(',')
            sb.append(esc(r.model)).append(',')
            sb.append(r.prompt).append(',')
            sb.append(r.completion).append(',')
            sb.append(r.cached).append(',')
            sb.append(r.prompt + r.completion).append(',')
            sb.append("%.6f".format(r.cost)).append(',')
            sb.append(if (r.failed) "失败" else "成功").append(',')
            sb.append(esc(r.conversationTitle)).append('\n')
        }
        return sb.toString()
    }

    /** CSV 字段转义 */
    private fun esc(s: String): String {
        if (s.isEmpty()) return ""
        val needQuote = s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (needQuote) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    private fun startOfMonth(): Long = Calendar.getInstance().apply {
        set(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}
