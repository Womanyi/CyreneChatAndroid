package chat.api.manyi.com.core.file

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 附件读取工具
 * 图片压缩后转 base64，文件读原始名与大小
 */
object FileReader {

    private const val MAX_IMAGE_EDGE = 1600
    private const val JPEG_QUALITY = 85
    /** 【14.6】手机原图常 8~20MB，上限从 8MB 放宽到 32MB（解码后会按 1600px 缩放） */
    private const val MAX_BASE64_BYTES = 32 * 1024 * 1024

    data class Picked(
        val uri: Uri,
        val name: String,
        val mime: String,
        val sizeBytes: Long,
        val isImage: Boolean,
    )

    /** 读取元信息 */
    fun describe(context: Context, uri: Uri): Picked? {
        return runCatching {
            var name = "file"
            var size = 0L
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (c.moveToFirst()) {
                    if (nameIdx >= 0) name = c.getString(nameIdx) ?: name
                    if (sizeIdx >= 0) size = c.getLong(sizeIdx)
                }
            }
            val mime = context.contentResolver.getType(uri) ?: guessMime(name)
            Picked(uri, name, mime, size, mime.startsWith("image/"))
        }.getOrNull()
    }

    /** 图片 -> 压缩后的 base64（不带前缀） */
    fun imageToBase64(context: Context, uri: Uri): String? {
        return runCatching {
            // 【14.6】file:// 直接读文件：拍照结果走 Uri.fromFile，
            // ContentResolver.openInputStream 在部分 ROM 上对 file:// 不认。
            val input = if (uri.scheme == "file") {
                uri.path?.let { java.io.File(it).inputStream() }
            } else {
                context.contentResolver.openInputStream(uri)
            } ?: return null
            val raw = input.use { it.readBytes() }
            if (raw.size > MAX_BASE64_BYTES) return null

            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)

            var scale = 1
            var maxEdge = maxOf(opts.outWidth, opts.outHeight)
            while (maxEdge / scale > MAX_IMAGE_EDGE) scale *= 2

            val decOpts = BitmapFactory.Options().apply { inSampleSize = scale }
            val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, decOpts) ?: return null

            val out = ByteArrayOutputStream()
            // PNG 保留透明度，其余用 JPEG
            val isPng = opts.outMimeType?.contains("png") == true
            if (isPng) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            } else {
                bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            }
            bmp.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrNull()
    }

    /**
     * 文本文件 -> 字符串（截断）。
     *
     * ## 编码处理（这是「上传无效」的根因）
     *
     * 以前直接 `readBytes().toString(Charsets.UTF_8)`，然后整个函数被
     * `runCatching{}.getOrNull()` 包着 —— 所以**任何异常都变成 null**，
     * 而调用方拿到 null 之后只是弹一句「文件读取失败」，
     * 附件照样进了 pending 但 text 为空，最终消息里只剩一行
     * `--- 文件：xxx ---` 和空白正文。
     *
     * 模型看到的就是「用户什么都没发」，于是回一句
     * 「我这边暂时没看到图片或具体内容」—— 用户以为上传功能坏了。
     *
     * 现在的做法：
     *  · GBK / GB18030 等中文编码的文件（Windows 上很常见）逐级回退解码，
     *    而不是产出满屏乱码；
     *  · 读不到字节时返回 null，让调用方明确报错，不做静默降级。
     *
     * @return 文件文本；读不到返回 null（调用方必须据此提示用户）
     */
    fun readText(context: Context, uri: Uri, maxChars: Int = 60_000): String? {
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null

        // 【13.0】Office / PDF 走文档解析器。
        //
        // 以前不管什么文件都按文本解码 —— docx 是 zip 包、pdf 是二进制，
        // 解出来是一屏乱码（甚至解不出东西直接返回 null）。
        // 表现就是「上传了文件，模型说看不到」，或者更糟：
        // 拿到了乱码，开始胡编内容，然后莫名其妙停住。
        val name = describe(context, uri)?.name.orEmpty()
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext in setOf("docx", "doc", "xlsx", "xls", "pptx", "ppt", "pdf")) {
            return readDocument(context, bytes, ext, name, maxChars)
        }

        val text = decodeSmart(bytes)
        val clipped = if (text.length > maxChars) {
            text.take(maxChars) + "\n\n…（已截断，原文件较长）"
        } else {
            text
        }
        return clipped
    }

    /**
     * 文档解析：落成临时文件再交给 POI / PDFBox。
     *
     * 为什么必须先落盘：POI 和 PDFBox 都要可随机访问的 File（要 seek），
     * 而 ContentResolver 给的是流，没法 seek。落一次临时文件比
     * 把整个字节数组塞进内存流更省事，也不会因为流只能读一次而失败。
     */
    private fun readDocument(
        context: Context,
        bytes: ByteArray,
        ext: String,
        name: String,
        maxChars: Int,
    ): String? = runCatching {
        val tmp = File(context.cacheDir, "upload_${System.currentTimeMillis()}.$ext")
        tmp.writeBytes(bytes)
        try {
            val parsed = chat.api.manyi.com.core.doc.DocumentReader.read(tmp)
            if (!parsed.ok) {
                // 解析不出内容时返回一句说明而不是 null ——
                // 这样消息里会显示「这份 PDF 没有文字层」，
                // 而不是空无一物让用户以为程序坏了
                return parsed.note.ifBlank { "（无法从 $name 提取内容）" }
            }
            val head = "（$ext 文档，已提取内容" +
                (if (parsed.truncated) "，内容较长有截断" else "") + "）\n\n"
            val body = parsed.text.let {
                if (it.length > maxChars) it.take(maxChars) + "\n\n…（已截断）" else it
            }
            head + body + (if (parsed.note.isNotBlank()) "\n\n注：${parsed.note}" else "")
        } finally {
            runCatching { tmp.delete() }
        }
    }.getOrNull()

    /**
     * 尽量把字节解成能读的文字。
     *
     * 顺序：UTF-8（严格）→ UTF-8 BOM → GB18030 → UTF-16 → Latin1 兜底。
     *
     * 为什么把 GB18030 排在 UTF-16 前面：中文用户导出的 md/txt
     * 绝大多数是 UTF-8 或 GBK；UTF-16 的 Windows 文件通常带 BOM，
     * 有 BOM 时会被前面单独识别掉。
     */
    private fun decodeSmart(bytes: ByteArray): String {
        // BOM 优先
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }

        // 严格 UTF-8：能解就用它
        val strict = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        runCatching {
            return strict.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        }

        // 回退 GB18030（GBK 的超集）
        runCatching {
            return String(bytes, charset("GB18030"))
        }

        // 再退 UTF-16（无 BOM 的情况）
        runCatching {
            val t = String(bytes, Charsets.UTF_16LE)
            // 无 BOM 的 UTF-16LE 解码中文时几乎不产生替换字符，用这个做判据
            if (t.count { it == '\uFFFD' } < t.length / 10) return t
        }

        return String(bytes, Charsets.ISO_8859_1)
    }

    private fun guessMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "pdf" -> "application/pdf"
            "txt", "md", "log" -> "text/plain"
            "json" -> "application/json"
            "xml" -> "application/xml"
            "kt", "java", "py", "js", "ts", "c", "cpp", "h" -> "text/plain"
            else -> "application/octet-stream"
        }
    }

    /** 是否可作为多模态图片发送 */
    fun isSupportedImage(mime: String): Boolean =
        mime in setOf("image/jpeg", "image/png", "image/gif", "image/webp")
}
