package chat.api.manyi.com.core.agent

import android.util.Log
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 天气查询（13.3 新增，对齐 DSH 的 weather 工具）
 *
 * ## 为什么用 Open-Meteo
 *
 * 不需要 API Key、不需要注册、不限制调用量。其余的天气 API 要么要 key，
 * 要么要商业授权 —— 让用户为了问一句「明天冷不冷」去申请密钥，
 * 这个功能就永远不会被用起来。
 *
 * ## 两步
 *
 *  ① 地名 → 经纬度（geocoding-api.open-meteo.com）
 *  ② 经纬度 → 天气（api.open-meteo.com）
 *
 * 地名识别不了时如实说「没找到这个城市」，不猜一个相近的地方 ——
 * 猜错比查不到更糟，用户会照着错的天气出门。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object WeatherTool {

    private const val TAG = "WeatherTool"
    private const val CONNECT_TIMEOUT = 15_000
    private const val READ_TIMEOUT = 20_000

    data class Result(val ok: Boolean, val text: String, val summary: String = "")

    /**
     * 查天气。
     *
     * @param location 城市名（中英文都行）
     * @param days     预报天数，1-7
     */
    fun fetch(location: String, days: Int): Result {
        val name = location.trim()
        if (name.isEmpty()) return Result(false, "location 不能为空")
        val n = days.coerceIn(1, 7)

        // ① 地名 -> 经纬度
        val geoUrl = "https://geocoding-api.open-meteo.com/v1/search" +
            "?name=${enc(name)}&count=1&language=zh&format=json"
        val geoRaw = get(geoUrl) ?: return Result(false, "地名解析失败：网络不通或服务不可用")
        val geo = runCatching { JSONObject(geoRaw) }.getOrNull()
            ?: return Result(false, "地名解析失败：返回内容不是 JSON")
        val results = geo.optJSONArray("results")
        val place = (if (results != null && results.length() > 0) results.optJSONObject(0) else null)
            ?: return Result(false, "没找到「$name」这个地方。换一个更常见的城市名试试（如 北京 / 上海 / Tokyo）")

        val lat = place.optDouble("latitude", Double.NaN)
        val lon = place.optDouble("longitude", Double.NaN)
        if (lat.isNaN() || lon.isNaN()) return Result(false, "没找到「$name」的坐标")

        val placeName = place.optString("name", name)
        val admin = place.optString("admin1", "")
        val country = place.optString("country", "")

        // ② 经纬度 -> 天气
        val fcUrl = "https://api.open-meteo.com/v1/forecast" +
            "?latitude=${fmt(lat)}&longitude=${fmt(lon)}" +
            "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
            "&timezone=auto&forecast_days=$n"
        val fcRaw = get(fcUrl) ?: return Result(false, "天气数据获取失败：网络不通或服务不可用")
        val fc = runCatching { JSONObject(fcRaw) }.getOrNull()
            ?: return Result(false, "天气数据解析失败")

        val current = fc.optJSONObject("current")
        val daily = fc.optJSONObject("daily")
        if (current == null && daily == null) return Result(false, "天气服务没有返回数据")

        val sb = StringBuilder()
        val head = listOf(placeName, admin, country)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" · ")
        sb.append(head).append('\n')

        if (current != null) {
            val temp = current.optDouble("temperature_2m", Double.NaN)
            val feels = current.optDouble("apparent_temperature", Double.NaN)
            val hum = current.optInt("relative_humidity_2m", -1)
            val wind = current.optDouble("wind_speed_10m", Double.NaN)
            val code = current.optInt("weather_code", -1)
            sb.append("现在 ").append(deg(temp))
            if (!feels.isNaN() && feels != temp) sb.append("（体感 ").append(deg(feels)).append("）")
            sb.append(" · ").append(wmo(code))
            if (hum >= 0) sb.append(" · 湿度 ").append(hum).append('%')
            if (!wind.isNaN()) sb.append(" · 风速 ").append(fmt(wind)).append(" km/h")
            sb.append('\n')
        }

        val times = daily?.optJSONArray("time")
        if (daily != null && times != null && times.length() > 0) {
            sb.append("\n未来 ").append(times.length()).append(" 天：\n")
            val codes = daily.optJSONArray("weather_code")
            val maxs = daily.optJSONArray("temperature_2m_max")
            val mins = daily.optJSONArray("temperature_2m_min")
            val pops = daily.optJSONArray("precipitation_probability_max")
            for (i in 0 until times.length()) {
                val d = times.optString(i, "")
                sb.append("· ").append(dayLabel(d))
                    .append("  ").append(wmo(codes?.optInt(i, -1) ?: -1))
                    .append("  ").append(deg(mins?.optDouble(i, Double.NaN) ?: Double.NaN))
                    .append(" ~ ").append(deg(maxs?.optDouble(i, Double.NaN) ?: Double.NaN))
                val pop = pops?.optInt(i, -1) ?: -1
                if (pop >= 0) sb.append("  降水 ").append(pop).append('%')
                sb.append('\n')
            }
        }

        val nowText = if (current != null) {
            deg(current.optDouble("temperature_2m", Double.NaN)) + " " +
                wmo(current.optInt("weather_code", -1))
        } else ""
        Log.i(TAG, "天气查询成功：$placeName")
        return Result(true, sb.toString().trim(), "$placeName $nowText".trim())
    }

    // ---------------- 工具函数 ----------------

    private fun get(url: String): String? = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Weilian/13.3 (Android)")
            setRequestProperty("Accept", "application/json")
        }
        if (conn.responseCode !in 200..299) {
            Log.w(TAG, "HTTP ${conn.responseCode} $url")
            return null
        }
        val bytes = conn.inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
                if (out.size() > 1024 * 1024) break
            }
            out.toByteArray()
        }
        String(bytes, Charsets.UTF_8)
    }.getOrElse {
        Log.w(TAG, "请求失败 ${it.message}")
        null
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /** 固定两位小数，避免 Locale 把小数点变成逗号 */
    private fun fmt(d: Double): String = String.format(Locale.US, "%.2f", d)

    private fun deg(d: Double): String =
        if (d.isNaN()) "—" else String.format(Locale.US, "%.1f°C", d)

    /** 2026-12-11 -> 12-11 周四 */
    private fun dayLabel(iso: String): String {
        val parsed = runCatching {
            SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(iso)
        }.getOrNull() ?: return iso
        val sameDay = SimpleDateFormat("MM-dd", Locale.US).format(parsed)
        val week = SimpleDateFormat("EEE", Locale.CHINA).format(Date(parsed.time))
        return "$sameDay $week"
    }

    /** WMO 天气代码 -> 中文 */
    private fun wmo(code: Int): String = when (code) {
        0 -> "晴"
        1 -> "晴间多云"
        2 -> "多云"
        3 -> "阴"
        45, 48 -> "雾"
        51, 53, 55 -> "毛毛雨"
        56, 57 -> "冻毛毛雨"
        61 -> "小雨"
        63 -> "中雨"
        65 -> "大雨"
        66, 67 -> "冻雨"
        71 -> "小雪"
        73 -> "中雪"
        75 -> "大雪"
        77 -> "雪粒"
        80 -> "小阵雨"
        81 -> "阵雨"
        82 -> "强阵雨"
        85, 86 -> "阵雪"
        95 -> "雷阵雨"
        96, 99 -> "雷阵雨伴冰雹"
        else -> "未知天气"
    }
}
