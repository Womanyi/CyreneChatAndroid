package chat.api.manyi.com.core.file

import android.content.Context
import java.io.File

/**
 * 附件图片的落盘存储
 *
 * 图片 base64 体积极大（一张 1600px 的 JPEG 常有 300KB+），
 * 直接塞进会话 JSON 会让文件迅速膨胀到几十 MB，读写都会卡。
 *
 * 所以分成两层：
 *  · 图片本体存在 files/attach/<id>.b64 里
 *  · 会话 JSON 只记文件名
 *
 * 发送请求时再按需读回来（只读最近若干条，避免全量加载）。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object AttachmentStore {

    private fun dir(context: Context): File =
        File(context.filesDir, "attach").apply { mkdirs() }

    /** 保存 base64，返回可写进 JSON 的文件名 */
    fun save(context: Context, base64: String): String? = runCatching {
        if (base64.isBlank()) return null
        val name = "a_${System.currentTimeMillis()}_${(1000..9999).random()}.b64"
        File(dir(context), name).writeText(base64, Charsets.US_ASCII)
        name
    }.getOrNull()

    /** 按文件名读回 base64 */
    fun load(context: Context, name: String): String? = runCatching {
        if (name.isBlank()) return null
        val f = File(dir(context), name)
        if (!f.exists()) null else f.readText(Charsets.US_ASCII)
    }.getOrNull()

    /** 删除某张图片 */
    fun delete(context: Context, name: String) {
        if (name.isBlank()) return
        runCatching { File(dir(context), name).delete() }
    }

    /** 清空全部（清数据时调用） */
    fun clearAll(context: Context) {
        runCatching { dir(context).listFiles()?.forEach { it.delete() } }
    }

    /** 当前占用字节数，用于存储统计 */
    fun totalBytes(context: Context): Long = runCatching {
        dir(context).listFiles()?.sumOf { it.length() } ?: 0L
    }.getOrDefault(0L)

    /**
     * 清理孤儿文件：会话里已经不再引用的图片。
     * 会话删除、消息截断后都会留下无用文件，这里统一回收。
     */
    fun prune(context: Context, referenced: Set<String>) {
        runCatching {
            dir(context).listFiles()?.forEach { f ->
                if (f.name !in referenced) f.delete()
            }
        }
    }
}
