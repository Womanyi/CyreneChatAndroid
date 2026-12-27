package chat.api.manyi.com.core.store

import android.content.Context
import chat.api.manyi.com.core.LogExport
import java.io.File
import java.util.Locale

/**
 * 存储占用统计与清理
 *
 * 对应清单第 12 项「存储占用显示与清理」。
 * 全部基于应用私有目录（filesDir / cacheDir），不需要任何存储权限，
 * 也不会碰到用户的外部文件。
 *
 * 每一项都只删自己那一格里的文件，绝不递归跨目录删除 ——
 * 「清空全部数据」也只在下面这些已知目录里动手。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object StorageStats {

    /** 一项占用 */
    data class Bucket(
        val name: String,
        val bytes: Long,
        val items: Int = 0,
        /** 该桶标识，给清理按钮路由用 */
        val key: String = "",
    )

    data class Report(val buckets: List<Bucket>) {
        val total: Long get() = buckets.sumOf { it.bytes }

        fun bucket(key: String): Bucket? = buckets.firstOrNull { it.key == key }
    }

    // ---------------- 目录约定（与各 Store 保持一致） ----------------

    /** 对话 JSON */
    private fun conversationDir(context: Context) = File(context.filesDir, "conversations")

    /** 附件图片 */
    private fun attachDir(context: Context) = File(context.filesDir, "attach")

    /** 聊天背景 */
    private fun backgroundDir(context: Context) = File(context.filesDir, "background")

    /** 自定义字体 */
    private fun fontDir(context: Context) = File(context.filesDir, "fonts")

    /** 语音缓存（ChatActivity 用的是 cacheDir/tts） */
    private fun speechDir(context: Context) = File(context.cacheDir, "tts")

    /** 崩溃日志 */
    private fun crashFile(context: Context) = File(context.filesDir, "last_crash.txt")

    // ---------------- 统计 ----------------

    /** 遍历统计一个目录：返回 (字节, 文件数) */
    private fun sizeOf(dir: File): Pair<Long, Int> {
        if (!dir.exists() || !dir.isDirectory) return 0L to 0
        var bytes = 0L
        var count = 0
        val stack = ArrayDeque<File>()
        stack.addLast(dir)
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            val children = runCatching { cur.listFiles() }.getOrNull() ?: continue
            children.forEach { f ->
                if (f.isDirectory) stack.addLast(f)
                else {
                    bytes += runCatching { f.length() }.getOrDefault(0L)
                    count++
                }
            }
        }
        return bytes to count
    }

    /**
     * 扫描全部统计项。
     *
     * 注意「其它缓存」= cacheDir 总和减去已经单独列出的语音缓存，
     * 避免总和条形图里同一份文件被算两次。
     */
    fun scan(context: Context): Report {
        val list = ArrayList<Bucket>()

        val (convBytes, convCount) = sizeOf(conversationDir(context))
        list.add(Bucket("对话记录", convBytes, convCount, "conversation"))

        val (attBytes, attCount) = sizeOf(attachDir(context))
        list.add(Bucket("附件", attBytes, attCount, "attachment"))

        // 【12.3】工作区：模型写进去的文件。这一项很容易变大 ——
        // 一次「生成一个项目」就可能几十 MB，所以必须单独列出来、能单独清。
        val wsDir = File(context.filesDir, "workspaces")
        val (wsBytes, wsCount) = sizeOf(wsDir)
        list.add(Bucket("工作区文件", wsBytes, wsCount, "workspace"))

        val (bgBytes, bgCount) = sizeOf(backgroundDir(context))
        list.add(Bucket("背景图片", bgBytes, bgCount, "background"))

        val (fontBytes, fontCount) = sizeOf(fontDir(context))
        list.add(Bucket("自定义字体", fontBytes, fontCount, "font"))

        val (speechBytes, speechCount) = sizeOf(speechDir(context))
        list.add(Bucket("语音缓存", speechBytes, speechCount, "speech"))

        val crash = crashFile(context)
        val crashBytes = if (crash.exists()) runCatching { crash.length() }.getOrDefault(0L) else 0L
        list.add(Bucket("崩溃日志", crashBytes, if (crashBytes > 0) 1 else 0, "crash"))

        val (cacheBytes, cacheCount) = sizeOf(context.cacheDir)
        val otherBytes = (cacheBytes - speechBytes).coerceAtLeast(0L)
        val otherCount = (cacheCount - speechCount).coerceAtLeast(0)
        list.add(Bucket("其它缓存", otherBytes, otherCount, "other_cache"))

        return Report(list)
    }

    /** "1.2 MB" 风格。0 也要显示，避免用户以为没统计到 */
    fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024
        val gb = mb * 1024
        val b = bytes.toDouble()
        return when {
            b < kb -> "${bytes} B"
            b < mb -> String.format(Locale.US, "%.1f KB", b / kb)
            b < gb -> String.format(Locale.US, "%.1f MB", b / mb)
            else -> String.format(Locale.US, "%.2f GB", b / gb)
        }
    }

    // ---------------- 清理 ----------------

    /** 清空语音缓存，返回释放字节数 */
    fun clearSpeech(context: Context): Int = clearDir(speechDir(context))

    /** 清空崩溃日志，返回释放字节数 */
    fun clearCrash(context: Context): Int {
        val f = crashFile(context)
        val released = if (f.exists()) runCatching { f.length() }.getOrDefault(0L) else 0L
        runCatching { f.delete() }
        // 顺带清掉历史上可能存在的崩溃目录
        val extra = clearDir(File(context.filesDir, "crash"))
        return (released + extra).toInt()
    }

    /** 清空附件，返回释放字节数 */
    fun clearAttachments(context: Context): Int = clearDir(attachDir(context))

    /**
     * 清空所有工作区文件（12.3）。
     *
     * 只删 `files/` 里的内容，**不删工作区目录本身** ——
     * 目录还在，文件夹与工作区的绑定就不会断；删掉目录反而会让
     * 文件夹指向一片不存在的空间，下次写文件才重新 mkdir，看着像「丢了」。
     *
     * 回收站 `.trash` 也一起清：用户点「清理工作区」就是要腾空间，
     * 留着一堆 trash 等于没清。
     */
    fun clearWorkspaceFiles(context: Context): Int {
        val root = File(context.filesDir, "workspaces")
        if (!root.isDirectory) return 0
        var released = 0L
        root.listFiles()?.forEach { ws ->
            val files = File(ws, "files")
            val trash = File(ws, ".trash")
            released += sizeOf(files).first
            released += sizeOf(trash).first
            runCatching { files.listFiles()?.forEach { it.deleteRecursively() } }
            runCatching { trash.listFiles()?.forEach { it.deleteRecursively() } }
        }
        return released.toInt()
    }

    /** 清空背景图片（同时复位偏好，否则会指向已删除的文件） */
    fun clearBackground(context: Context): Int {
        val released = clearDir(backgroundDir(context))
        runCatching { BackgroundStore(context).clear() }
        return released
    }

    /** 清空自定义字体（同时清掉字体偏好） */
    fun clearFonts(context: Context): Int {
        val released = clearDir(fontDir(context))
        runCatching {
            chat.api.manyi.com.core.font.FontStore.clear(context)
            SettingsStore(context).customFont = ""
        }
        return released
    }

    /** 清空对话记录 */
    fun clearConversations(context: Context): Int {
        val before = sizeOf(conversationDir(context)).first
        runCatching { ConversationStore(context).deleteAll() }
        val after = sizeOf(conversationDir(context)).first
        return (before - after).coerceAtLeast(0L).toInt()
    }

    /** 清空「其它缓存」：只清 cacheDir 下除语音之外的子项 */
    fun clearOtherCache(context: Context): Int {
        val skip = speechDir(context).name
        var released = 0L
        runCatching {
            context.cacheDir.listFiles()?.forEach { f ->
                if (f.name == skip) return@forEach
                released += sizeOf(f).first
                if (f.isDirectory) f.deleteRecursively() else f.delete()
            }
        }
        return released.toInt()
    }

    /** 按 key 路由清理，返回释放字节数 */
    fun clear(context: Context, key: String): Int {
        val released = when (key) {
            "conversation" -> clearConversations(context)
            "attachment" -> clearAttachments(context)
            // 12.3：工作区文件单独可清 —— 模型生成的东西往往最占地方
            "workspace" -> clearWorkspaceFiles(context)
            "background" -> clearBackground(context)
            "font" -> clearFonts(context)
            "speech" -> clearSpeech(context)
            "crash" -> clearCrash(context)
            "other_cache" -> clearOtherCache(context)
            else -> 0
        }
        LogExport.log("Storage", "clear $key released=$released")
        return released
    }

    /**
     * 「清空全部数据」。
     *
     * 只清已知的数据目录，保留设置本身（主题、API 配置、模型参数），
     * 这样用户清完还能继续用，不用重新配置一遍。
     * @return 释放字节数
     */
    fun clearAllData(context: Context): Int {
        val before = scan(context).total
        clearConversations(context)
        clearAttachments(context)
        clearBackground(context)
        clearFonts(context)
        clearSpeech(context)
        clearCrash(context)
        clearOtherCache(context)
        val after = scan(context).total
        val released = (before - after).coerceAtLeast(0L).toInt()
        LogExport.log("Storage", "clearAll released=$released")
        return released
    }

    /** 递归清空一个目录（保留目录本身），返回释放字节数 */
    private fun clearDir(dir: File): Int {
        if (!dir.exists()) return 0
        var released = 0L
        runCatching {
            dir.listFiles()?.forEach { f ->
                released += sizeOf(f).first
                if (f.isDirectory) f.deleteRecursively() else f.delete()
            }
        }
        return released.toInt()
    }
}
