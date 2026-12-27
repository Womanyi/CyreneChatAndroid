package chat.api.manyi.com.core.auth

import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/**
 * 本地页面服务器
 *
 * 与 [LoopbackServer] 的区别：那个只接**一次** OAuth 回调就关；
 * 这个是**多请求、多路由**的，用来托管一个能在浏览器里反复操作的页面
 * （二维码 + 短信表单 + 滑块验证）。
 *
 * ## 为什么需要它
 *
 * 有几个渠道的登录必须走网页交互：
 *   · Loomy 的微信登录，官方 redirect 指向讯飞服务器，应用收不到 code ——
 *     只能自己渲染二维码并长轮询
 *   · 小浣熊的短信登录要过**阿里云滑块验证** ——
 *     验证码 SDK 是纯前端组件，只有在真正的浏览器环境里才跑得起来
 *
 * 手机上的 `127.0.0.1` 就是本机，所以：
 *   应用起 ServerSocket → 浏览器访问 `http://127.0.0.1:端口/...`
 *
 * ## 只监听回环
 *
 * 绑 `127.0.0.1` 而不是 `0.0.0.0`：同一 WiFi 下的其它设备访问不到，
 * 不会有「别人也能打开你的登录页」这种问题。
 *
 * ## 路由
 *
 * 调用方传一张 `路径 → 处理函数` 的表；处理函数拿得到方法与请求体，
 * 返回 `(contentType, bytes)`。这样短信发送这类 POST 也能走本地页，
 * 而令牌始终留在应用里，不经过浏览器的 localStorage。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class LoopbackPageServer {

    /** 一次请求 */
    data class Request(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val body: String,
    )

    /** 一次响应 */
    data class Response(
        val contentType: String,
        val bytes: ByteArray,
        val status: Int = 200,
    ) {
        companion object {
            fun html(s: String, status: Int = 200) = Response(
                "text/html; charset=utf-8",
                s.toByteArray(Charsets.UTF_8),
                status,
            )

            fun json(s: String, status: Int = 200) = Response(
                "application/json; charset=utf-8",
                s.toByteArray(Charsets.UTF_8),
                status,
            )
        }
    }

    private var server: ServerSocket? = null
    private var acceptThread: Thread? = null

    @Volatile
    private var running = false

    @Volatile
    private var router: ((Request) -> Response)? = null

    /** 系统分配的端口，0 表示还没启动 */
    @Volatile
    var port: Int = 0
        private set

    /**
     * 启动服务器。
     *
     * @param router 路由表处理函数
     * @return 实际端口
     */
    fun start(router: (Request) -> Response): Int {
        stop()
        this.router = router

        val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        server = socket
        port = socket.localPort
        running = true

        acceptThread = Thread {
            while (running) {
                val client = try {
                    socket.accept()
                } catch (e: Throwable) {
                    break   // stop() 关掉了 socket，正常退出
                }
                // 每个请求独立线程：短信发送要走网络，不能阻塞页面其它请求
                Thread { handle(client) }.apply { isDaemon = true }.start()
            }
        }.apply {
            isDaemon = true
            start()
        }

        return port
    }

    /** 便捷重载：所有路径都当成页面渲染（Loomy 那种单页场景） */
    fun startPage(handler: (Request) -> String): Int =
        start { req -> Response.html(handler(req)) }

    /** 停止服务器 */
    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
        acceptThread = null
        port = 0
    }

    private fun handle(client: Socket) {
        try {
            client.use { c ->
                val req = readRequest(c) ?: run {
                    respond(c, Response.html("<html><body>400</body></html>", 400))
                    return
                }

                val res = runCatching {
                    router?.invoke(req)
                }.getOrElse { e ->
                    Log.w(TAG, "路由处理失败 ${req.path}：${e.message}")
                    Response.html(
                        "<html><meta charset='utf-8'><body style='font-family:sans-serif;padding:24px'>" +
                                "<h3>处理失败</h3><p>${escapeHtml(e.message ?: "未知原因")}</p></body></html>",
                        500,
                    )
                }

                respond(c, res ?: Response.html("<html><body>404</body></html>", 404))
            }
        } catch (e: Throwable) {
            Log.d(TAG, "处理请求失败：${e.message}")
        }
    }

    /** 解析请求：请求行 + 头 + 可选请求体 */
    private fun readRequest(client: Socket): Request? {
        val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
        val requestLine = reader.readLine() ?: return null

        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val target = parts[1]

        // 头：读掉，取 Content-Length
        var contentLength = 0
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            if (line.lowercase().startsWith("content-length:")) {
                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
            }
        }

        // 体：按 Content-Length 精确读，不能靠 readLine（JSON 没有换行）
        val body = if (contentLength > 0) {
            val buf = CharArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = reader.read(buf, read, contentLength - read)
                if (n <= 0) break
                read += n
            }
            String(buf, 0, read)
        } else {
            ""
        }

        val path = target.substringBefore('?')
        val queryStr = target.substringAfter('?', "")

        return Request(
            method = method,
            path = path,
            query = parseQuery(queryStr),
            body = body,
        )
    }

    private fun parseQuery(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return raw.split('&').mapNotNull { pair ->
            if (pair.isBlank()) return@mapNotNull null
            val k = pair.substringBefore('=')
            val v = pair.substringAfter('=', "")
            if (k.isBlank()) null else decode(k) to decode(v)
        }.toMap()
    }

    private fun decode(s: String): String =
        runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    private fun respond(client: Socket, res: Response) {
        val head = StringBuilder("HTTP/1.1 ${res.status} ")
            .append(if (res.status == 200) "OK" else "Error")
            .append("\r\n")
            .append("Content-Type: ").append(res.contentType).append("\r\n")
            .append("Content-Length: ").append(res.bytes.size).append("\r\n")
            .append("Cache-Control: no-store\r\n")
            .append("Connection: close\r\n\r\n")

        runCatching {
            val out = client.getOutputStream()
            out.write(head.toString().toByteArray(Charsets.UTF_8))
            out.write(res.bytes)
            out.flush()
        }
    }

    private fun escapeHtml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    private companion object {
        const val TAG = "LoopbackPageServer"
    }
}
