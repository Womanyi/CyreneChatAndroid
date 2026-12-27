package chat.api.manyi.com.core.search

import android.util.Log
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 单网页抓取
 *
 * ## 为什么要单独做这个
 *
 * 搜索返回的是**摘要**（几条 snippet），信息密度低：
 * 想知道「这个页面的第 3 节到底怎么写的」，摘要根本不够。
 * 用户看到的回答经常是「根据搜索结果，大概是…」——
 * 因为它真的只看到了一句话。
 *
 * DSH 里这是独立的一步：搜索结果 → 挑一个 → 读全文。
 * 这里补上同样的能力。
 *
 * ## 只做必要的事
 *
 * 不做浏览器渲染（没有 JS 引擎，也不该为这个塞一个 WebView 进来跑后台），
 * 只抓 HTML 然后用正则剥标签。对绝大多数文档站、博客、新闻站够用；
 * 对纯 SPA 站点拿不到内容 —— 那种情况会明确报「页面没有可读文本」，
 * 而不是返回一堆 script 代码。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object UrlFetcher {

    private const val TAG = "UrlFetcher"
    private const val CONNECT_TIMEOUT = 15_000
    private const val READ_TIMEOUT = 25_000

    /** 最多读进来多少字节（防止下了一个 100MB 的文件） */
    private const val MAX_BYTES = 2 * 1024 * 1024

    /** 提取后最多保留多少字 */
    private const val MAX_CHARS = 12_000

    data class Result(
        val ok: Boolean,
        val title: String = "",
        val text: String = "",
        val url: String = "",
        val error: String = "",
    )

    /**
     * 抓取一个网页并提取正文。
     */
    fun fetch(rawUrl: String): Result {
        val url = rawUrl.trim()
        if (url.isEmpty()) return Result(false, error = "url 不能为空")
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return Result(false, error = "只支持 http / https 链接")
        }

        return runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT
                readTimeout = READ_TIMEOUT
                instanceFollowRedirects = true
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
                )
                setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*")
                setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            }

            val code = conn.responseCode
            if (code !in 200..299) {
                return Result(false, url = url, error = "HTTP $code")
            }

            // 只处理文本类响应；图片/压缩包抓下来也没意义
            val mime = conn.contentType.orEmpty().lowercase()
            if (mime.isNotBlank() && !mime.startsWith("text/") &&
                !mime.contains("html") && !mime.contains("xml") &&
                !mime.contains("json")
            ) {
                return Result(false, url = url, error = "这不是网页（$mime），无法提取文字")
            }

            val bytes = conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                    if (total >= MAX_BYTES) break
                }
                out.toByteArray()
            }

            val html = decodeHtml(bytes, conn.contentEncoding)
            val title = extractTitle(html)
            val text = extractText(html)

            if (text.isBlank()) {
                return Result(
                    ok = false, url = url, title = title,
                    error = "页面没有可提取的文字（可能是纯 JS 渲染的站点）"
                )
            }
            Log.i(TAG, "抓取成功 $url  ${text.length} 字")
            Result(
                ok = true,
                title = title,
                text = if (text.length > MAX_CHARS) text.take(MAX_CHARS) + "\n\n…（已截断）" else text,
                url = url,
            )
        }.getOrElse { t ->
            Log.w(TAG, "抓取 $url 失败：${t.message}")
            Result(false, url = url, error = "${t.javaClass.simpleName}: ${t.message ?: "未知错误"}")
        }
    }

    /** 处理编码：优先看 header，其次看 meta charset */
    private fun decodeHtml(bytes: ByteArray, contentEncoding: String?): String {
        // 先按 UTF-8 试
        val utf8 = String(bytes, Charsets.UTF_8)
        // 从 <meta charset="xxx"> 里找出真实编码
        val declared = Regex(
            """<meta[^>]+charset\s*=\s*["']?([A-Za-z0-9_-]+)""",
            RegexOption.IGNORE_CASE,
        ).find(utf8)?.groupValues?.get(1)?.lowercase()

        if (declared != null && declared != "utf-8" && declared != "utf8") {
            val decoded = runCatching { String(bytes, charset(declared)) }.getOrNull()
            if (decoded != null && !decoded.contains('\uFFFD')) return decoded
        }
        // UTF-8 解出来有替换字符，退回 GBK（中文站常见）
        if (utf8.contains('\uFFFD')) {
            val gbk = runCatching { String(bytes, charset("GBK")) }.getOrNull()
            if (gbk != null && !gbk.contains('\uFFFD')) return gbk
        }
        return utf8
    }

    private fun extractTitle(html: String): String =
        Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.let { unescape(it) }
            .orEmpty()

    /**
     * 从 HTML 里剥出可读文本。
     *
     * 顺序很重要：
     *  1. 先删掉 script / style / noscript —— 它们的内容会污染正文
     *  2. 块级标签换成换行（否则整篇文章挤成一行）
     *  3. 删掉所有剩余标签
     *  4. 解 HTML 实体
     *  5. 压掉多余空白
     */
    private fun extractText(html: String): String {
        var s = html
        s = s.replace(
            Regex("<script[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " "
        )
        s = s.replace(
            Regex("<style[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " "
        )
        s = s.replace(
            Regex("<noscript[^>]*>[\\s\\S]*?</noscript>", RegexOption.IGNORE_CASE), " "
        )
        s = s.replace(Regex("<!--[\\s\\S]*?-->"), " ")

        // 块级元素 -> 换行
        s = s.replace(
            Regex("</?(p|div|br|li|tr|h[1-6]|section|article|header|footer|blockquote|pre)[^>]*>",
                RegexOption.IGNORE_CASE),
            "\n"
        )
        // 其余标签直接删
        s = s.replace(Regex("<[^>]+>"), " ")
        s = unescape(s)

        return s.lineSequence()
            .map { it.replace(Regex("[ \\t\\u00A0]+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    /** 常见 HTML 实体 */
    private fun unescape(s: String): String = s
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&mdash;", "—")
        .replace("&ndash;", "–")
        .replace("&hellip;", "…")
        .replace("&ldquo;", "“")
        .replace("&rdquo;", "”")
        .replace(Regex("&#(\\d+);")) { m ->
            val code = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            runCatching { String(Character.toChars(code)) }.getOrDefault(m.value)
        }
}
