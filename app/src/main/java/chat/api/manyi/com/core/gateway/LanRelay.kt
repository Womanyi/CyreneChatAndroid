package chat.api.manyi.com.core.gateway

import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 局域网中继
 *
 * ## 为什么要有"第二道门"而不是直接开放本机网关
 *
 * 本机网关绑 `127.0.0.1`，任何人连不上；要给别人用就得绑 `0.0.0.0`。
 * 但那样一来：
 *   · 本机密钥变成了"谁都能填的钥"
 *   · 一旦泄露，别人就能完全接管这台机器的模型能力
 *
 * 所以中继是**独立的一层**：
 *   · 绑 `0.0.0.0`，用**自己的密钥**鉴权
 *   · 通过后，用**本机密钥**转发给 `127.0.0.1:本机端口`
 *   · 调用方的钥止步于这道门，内层永远只看得到本机钥
 *
 * 好处是只有一套 OpenAI 表面实现 —— 中继增加的是"可达性"，不是"第二套协议"。
 *
 * ## 自环防护
 *
 * 如果中继端口恰好等于本机端口，它会自己打自己，直到 fd 耗尽。
 * 用一个跳数头识别并直接拒绝。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class LanRelay(
    private val settings: GatewaySettings,
    /** 本机网关的实际端口；0 表示未启动 */
    private val localPortSupplier: () -> Int,
) {

    companion object {
        private const val TAG = "LanRelay"
        private const val RELAY_HOP_HEADER = "x-cyrene-relay-hop"
        private const val MAX_BODY_BYTES = 8 * 1024 * 1024

        /**
         * 列出本机可被局域网访问的 IPv4 地址。
         *
         * 用于界面上显示「其他设备填 http://192.168.x.x:8765」，
         * 而不是让用户自己去翻系统设置。
         */
        fun lanAddresses(): List<String> {
            val out = ArrayList<String>()
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is java.net.Inet4Address && !addr.isLoopbackAddress) {
                            val ip = addr.hostAddress ?: continue
                            if (ip.startsWith("127.") || ip.startsWith("169.254.")) continue
                            out.add(ip)
                        }
                    }
                }
            }
            return out
        }
    }

    private var server: ServerSocket? = null
    private var acceptThread: Thread? = null

    @Volatile
    private var running = false

    @Volatile
    var port: Int = 0
        private set

    private val active = AtomicInteger(0)
    val busy: Boolean get() = active.get() > 0

    /**
     * 启动中继。
     *
     * @param desiredPort 期望端口；0 让系统分配
     * @return 实际端口
     */
    fun start(desiredPort: Int): Int {
        stop()

        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), desiredPort))
        server = socket
        port = socket.localPort
        running = true

        acceptThread = Thread {
            while (running) {
                val client = try {
                    socket.accept()
                } catch (e: Throwable) {
                    break
                }
                Thread { handle(client) }.apply { isDaemon = true }.start()
            }
        }.apply {
            isDaemon = true
            name = "lan-relay-accept"
            start()
        }

        Log.i(TAG, "局域网中继已启动：0.0.0.0:$port")
        return port
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
        acceptThread = null
        port = 0
    }

    private fun handle(client: Socket) {
        active.incrementAndGet()
        try {
            client.use { c ->
                c.soTimeout = 30_000
                val out = c.getOutputStream()
                val req = readHead(c) ?: run {
                    writeError(out, 400, "无法解析请求")
                    return
                }

                if (req.method == "OPTIONS") {
                    writeCors(out)
                    return
                }

                // 局域网模式下，/health 也不豁免：
                // 一个免鉴权的应答会向整个网络确认「这台机器在跑代理」
                if (!authorize(req.bearer)) {
                    writeError(out, 401, "缺少或无效的局域网 Key")
                    return
                }

                // 自环防护
                if (req.headers.containsKey(RELAY_HOP_HEADER)) {
                    writeError(out, 508, "中继会调用自己，请给局域网端口换一个")
                    return
                }

                val targetPort = localPortSupplier()
                if (targetPort <= 0) {
                    writeError(out, 503, "本机网关未启动")
                    return
                }

                forward(req, out, targetPort)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "中继处理失败：${e.message}")
        } finally {
            active.decrementAndGet()
        }
    }

    /**
     * 转发到本机网关。
     *
     * 用本机密钥覆盖调用方的钥 —— 调用方的钥到此为止。
     */
    private fun forward(req: RelayRequest, out: OutputStream, targetPort: Int) {
        val conn = (URL("http://127.0.0.1:$targetPort${req.path}").openConnection()
                as HttpURLConnection).apply {
            requestMethod = req.method
            connectTimeout = 15_000
            readTimeout = 300_000
            setRequestProperty("Authorization", "Bearer ${settings.localKey}")
            setRequestProperty(RELAY_HOP_HEADER, "1")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "text/event-stream")
            if (req.body.isNotEmpty()) doOutput = true
        }

        if (req.body.isNotEmpty()) {
            conn.outputStream.use { it.write(req.body.toByteArray(Charsets.UTF_8)) }
        }

        val code = conn.responseCode
        val isSse = conn.contentType?.contains("event-stream") == true

        if (isSse && code in 200..299) {
            // 流式：逐行搬运，不做任何解析 —— 中继不该改协议内容
            val head = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: text/event-stream; charset=utf-8\r\n" +
                    "Cache-Control: no-cache\r\n" +
                    "Connection: keep-alive\r\n" +
                    "X-Accel-Buffering: no\r\n" +
                    "Access-Control-Allow-Origin: *\r\n\r\n"
            out.write(head.toByteArray(Charsets.UTF_8))
            out.flush()

            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    out.write((line + "\n").toByteArray(Charsets.UTF_8))
                    out.flush()
                    line = reader.readLine()
                }
            }
            return
        }

        // 非流式：整包搬运
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code OK\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    // ================= 基础 =================

    private data class RelayRequest(
        val method: String,
        val path: String,
        val bearer: String,
        val body: String,
        val headers: Map<String, String>,
    )

    /**
     * 解析请求。
     *
     * ⚠️ 请求体必须按**字节**精确读：UTF-8 下中文一字 3 字节，
     * 用字符流读固定长度会错位，JSON 解析随即失败。
     */
    private fun readHead(client: Socket): RelayRequest? {
        val input = client.getInputStream()
        val line = readAsciiLine(input) ?: return null
        val parts = line.split(' ')
        if (parts.size < 2) return null

        var contentLength = 0
        var bearer = ""
        var chunked = false
        val headers = HashMap<String, String>()

        while (true) {
            val h = readAsciiLine(input) ?: break
            if (h.isEmpty()) break
            val lower = h.lowercase()
            val value = h.substringAfter(':').trim()
            when {
                lower.startsWith("content-length:") ->
                    contentLength = value.toIntOrNull() ?: 0
                lower.startsWith("authorization:") ->
                    bearer = value.removePrefix("Bearer ").removePrefix("bearer ").trim()
                lower.startsWith("x-api-key:") -> bearer = value
                lower.startsWith("transfer-encoding:") && lower.contains("chunked") ->
                    chunked = true
            }
            if (lower.startsWith("x-cyrene-relay-hop")) headers[RELAY_HOP_HEADER] = value
        }

        val bodyBytes: ByteArray = if (chunked) {
            readChunked(input)
        } else if (contentLength in 1..MAX_BODY_BYTES) {
            readExactly(input, contentLength)
        } else {
            ByteArray(0)
        }

        return RelayRequest(
            method = parts[0].uppercase(),
            path = parts[1],
            bearer = bearer,
            body = String(bodyBytes, Charsets.UTF_8),
            headers = headers,
        )
    }

    private fun readAsciiLine(input: java.io.InputStream): String? {
        val sb = StringBuilder(128)
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString()
            if (b == '\r'.code) continue
            sb.append(b.toChar())
        }
    }

    private fun readExactly(input: java.io.InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var read = 0
        while (read < n) {
            val k = input.read(buf, read, n - read)
            if (k <= 0) break
            read += k
        }
        return if (read == n) buf else buf.copyOf(read)
    }

    private fun readChunked(input: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val sizeLine = readAsciiLine(input) ?: break
            val size = sizeLine.trim().substringBefore(';').toIntOrNull(16) ?: break
            if (size == 0) {
                readAsciiLine(input)
                break
            }
            out.write(readExactly(input, size))
            readAsciiLine(input)
        }
        return out.toByteArray()
    }

    private fun authorize(presented: String): Boolean {
        val expected = settings.lanKey
        if (presented.isBlank() || expected.isBlank()) return false
        val a = presented.toByteArray(Charsets.UTF_8)
        val b = expected.toByteArray(Charsets.UTF_8)
        return a.size == b.size && MessageDigest.isEqual(a, b)
    }

    private fun writeCors(out: OutputStream) {
        val s = "HTTP/1.1 204 No Content\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Access-Control-Allow-Headers: *\r\n" +
                "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n\r\n"
        runCatching { out.write(s.toByteArray(Charsets.UTF_8)); out.flush() }
    }

    private fun writeError(out: OutputStream, status: Int, message: String) {
        val obj = org.json.JSONObject().put(
            "error",
            org.json.JSONObject().apply {
                put("message", message)
                put("type", "invalid_request_error")
                put("code", status)
            }
        )
        val bytes = obj.toString().toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $status Error\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n"
        runCatching {
            out.write(head.toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.flush()
        }
    }

}
