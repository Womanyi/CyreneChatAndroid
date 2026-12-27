package chat.api.manyi.com.core.auth

import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/**
 * 本地回环监听器
 *
 * 用于**自动接收**浏览器授权后的回调。
 *
 * ## 原理
 *
 * OAuth 的 redirect_uri 可以指向 `http://127.0.0.1:端口/...`。
 * 手机上的 127.0.0.1 就是本机，所以只要我们在应用里起一个
 * ServerSocket 监听那个端口，浏览器跳转过来时就能直接收到
 * 授权码 —— 用户全程只需在浏览器点「同意」，不需要复制粘贴。
 *
 * ## 端口怎么定
 *
 * 用 `ServerSocket(0)` 让系统分配空闲端口，**不能写死**：
 * 写死的端口一旦被别的应用占用，登录就必然失败，而且失败原因
 * 很难懂（表现为浏览器打不开回调页）。
 *
 * ## 生命周期
 *
 * 单次使用：收到一次请求就返回并关闭。登录面板关闭时
 * 调 [stop] 释放端口，避免长期占着。
 *
 * ## 安全
 *
 * 只监听回环地址（127.0.0.1），不接受外部连接。
 * 收到的参数只交给本次登录会话，不落盘、不打日志。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class LoopbackServer {

    private var server: ServerSocket? = null
    private var thread: Thread? = null

    /** 系统分配的端口，0 表示还没启动 */
    @Volatile
    var port: Int = 0
        private set

    /**
     * 启动监听。
     *
     * 会**持续接受**请求直到收到一次有效回调，而不是接一次就关。
     *
     * 为什么改：浏览器在跳转前常会先发一个预检（HEAD / favicon /
     * 或先访问根路径看服务是否活着）。旧实现接一次就关，
     * 于是预检把它消耗掉了，真正的授权回调到了却没人接 ——
     * 表现为「浏览器显示跳转完成，但账号一直不出现」。
     *
     * @param onCallback 收到带参数的回调时触发（在后台线程）
     */
    fun start(onCallback: (Map<String, String>) -> Unit) {
        stop()
        val socket = ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"))
        server = socket
        port = socket.localPort

        // 局部变量即可：只在 accept 线程内读写，不需要 @Volatile
        var handled = false
        thread = Thread {
            while (true) {
                val client = try {
                    socket.accept()
                } catch (e: Throwable) {
                    break   // stop() 关掉了 socket
                }

                try {
                    client.use { c ->
                        val params = readRequest(c)

                        if (params.isEmpty()) {
                            // 预检 / favicon / 根路径：回个 200 就放过，
                            // **不计入**「已收到回调」
                            respondOk(c, done = false)
                            return@use
                        }

                        respondOk(c, done = true)
                        if (!handled) {
                            handled = true
                            onCallback(params)
                        }
                    }
                } catch (e: Throwable) {
                    Log.d(TAG, "处理回调失败：${e.message}")
                }

                if (handled) break
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    /** 停止监听并释放端口 */
    fun stop() {
        runCatching { server?.close() }
        server = null
        thread = null
        port = 0
    }

    /**
     * 解析 HTTP 请求行与头，取出查询参数。
     *
     * 只需要第一行的 `GET /callback?code=xxx&state=yyy HTTP/1.1`，
     * 但也要把剩下的头读掉 —— 不读完就响应，某些浏览器会认为
     * 连接异常。
     */
    private fun readRequest(client: Socket): Map<String, String> {
        val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
        val requestLine = reader.readLine() ?: return emptyMap()

        // 读掉剩余请求头直到空行
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
        }

        val path = requestLine.split(' ').getOrNull(1) ?: return emptyMap()
        val query = path.substringAfter('?', "")
        if (query.isBlank()) return emptyMap()

        return query.split('&').mapNotNull { pair ->
            if (pair.isBlank()) return@mapNotNull null
            val k = pair.substringBefore('=')
            val v = pair.substringAfter('=', "")
            if (k.isBlank()) null
            else decode(k) to decode(v)
        }.toMap()
    }

    private fun decode(s: String): String =
        runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    /**
     * 回一个极简结果页。
     *
     * @param done true 表示这是「授权已完成」页；false 是预检请求的占位页
     */
    private fun respondOk(client: Socket, done: Boolean = true) {
        val body = if (done) """
            <!doctype html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>登录成功</title>
            <style>
              body{margin:0;height:100vh;display:flex;align-items:center;
                   justify-content:center;background:#241A1E;color:#FFD9E7;
                   font-family:-apple-system,system-ui,sans-serif;text-align:center}
              .box{padding:32px}
              .tick{font-size:56px;margin-bottom:16px}
              h1{font-size:20px;font-weight:600;margin:0 0 10px}
              p{font-size:14px;color:#C9A8B6;margin:0;line-height:1.6}
            </style></head><body><div class="box">
            <div class="tick">✓</div>
            <h1>授权已完成</h1>
            <p>请返回「微涟 Chat」，账号会自动添加。</p>
            </div></body></html>
        """.trimIndent() else """
            <!doctype html><html><head><meta charset="utf-8"></head>
            <body>ok</body></html>
        """.trimIndent()

        val response = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: text/html; charset=utf-8\r\n" +
                "Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\r\n" +
                "Connection: close\r\n\r\n" + body

        runCatching {
            OutputStreamWriter(client.getOutputStream(), Charsets.UTF_8).use {
                it.write(response)
                it.flush()
            }
        }
    }

    private companion object {
        const val TAG = "LoopbackServer"
    }
}
