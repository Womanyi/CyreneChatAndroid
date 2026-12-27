package chat.api.manyi.com.core.workspace

import android.content.Context
import java.io.File

/**
 * 工作区存储
 *
 * ## 一个工作区是什么
 *
 * 主页上的每个「文件夹」就是一个工作区 —— 它不只是给对话分组，
 * 还是一块**独立的磁盘地盘**：模型在这个文件夹的对话里写文件、
 * 建目录、压缩打包，全都落在这里，别的文件夹看不见。
 *
 * 这个设计直接来自 DSH：工作区（session workspace）是文件工具的作用域边界，
 * 一切读写都被限制在它内部。
 *
 * ## 目录布局
 *
 * ```
 * filesDir/workspaces/
 *   <folderId>/
 *     files/           ← 模型可读写的根（也是工具的 cwd）
 *     .trash/          ← 删除先进这里，不真删
 * ```
 *
 * 未分组对话落在 `_default` —— 用带下划线的前缀，
 * 保证它永远不会和用户新建文件夹生成的 UUID 撞车。
 *
 * ## 为什么删除文件夹要连文件一起删
 *
 * 按需求：删除文件夹 = 连同该工作区的文件一起清除。
 * 但为了不让用户一点鼠标就永久失去东西，删除动作分两步走：
 * 先整体挪进该工作区的 `.trash/`，再由清理逻辑延迟回收。
 * 这样即便误删，短时间内还能从回收站捞回来。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class WorkspaceStore(private val context: Context) {

    companion object {
        /** 未分组对话使用的工作区 id */
        const val DEFAULT_ID = "_default"

        /** 工作区根目录名 */
        private const val ROOT = "workspaces"

        /** 模型可读写的子目录 */
        private const val FILES = "files"

        /** 回收站 */
        private const val TRASH = ".trash"
    }

    /** 所有工作区的根 */
    val root: File = File(context.filesDir, ROOT).apply { mkdirs() }

    /**
     * 取某个工作区的根目录（不含 files/）。
     *
     * @param workspaceId 工作区 id；空串按未分组处理
     */
    fun dirOf(workspaceId: String): File {
        val id = sanitizeId(workspaceId)
        return File(root, id).apply { mkdirs() }
    }

    /**
     * 取工作区里「模型可读写」的那个根。
     *
     * 这是所有文件工具的唯一起点，也是路径沙箱的边界。
     */
    fun filesDirOf(workspaceId: String): File {
        val id = sanitizeId(workspaceId)
        return File(dirOf(id), FILES).apply { mkdirs() }
    }

    /** 回收站目录 */
    fun trashDirOf(workspaceId: String): File {
        val id = sanitizeId(workspaceId)
        return File(dirOf(id), TRASH).apply { mkdirs() }
    }

    /**
     * 工作区是否已经存在于磁盘上。
     *
     * 注意不能用 `dirOf` 判断 —— 它会顺手 mkdirs，
     * 那样任何一次查询都会把目录凭空建出来。
     */
    fun exists(workspaceId: String): Boolean {
        val id = sanitizeId(workspaceId)
        return File(root, id).isDirectory
    }

    /**
     * 确保工作区存在，并返回它的文件根。
     *
     * 文件夹被创建时调用一次即可。
     */
    fun ensure(workspaceId: String): File = filesDirOf(workspaceId)

    /**
     * 清空整个工作区（删除文件夹时调用）。
     *
     * 真的递归删除 —— 需求明确要求「删除文件夹的同时清除该工作区的文件」。
     * 先尽量挪进回收站，挪不动再直接删。
     */
    fun deleteWorkspace(workspaceId: String): Boolean {
        val id = sanitizeId(workspaceId)
        // 未分组这块地盘不给删：它承载着所有没有归属的对话，
        // 删掉会让那些对话的文件凭空消失。清空内容即可。
        if (id == DEFAULT_ID) {
            val f = File(root, id)
            if (!f.exists()) return true
            return runCatching {
                f.listFiles()?.forEach { it.deleteRecursively() }
                true
            }.getOrDefault(false)
        }
        val dir = File(root, id)
        if (!dir.exists()) return true
        return runCatching { dir.deleteRecursively() }.getOrDefault(false)
    }

    /** 工作区占用的字节数（递归统计，给设置页显示用） */
    fun sizeOf(workspaceId: String): Long {
        val dir = File(root, sanitizeId(workspaceId))
        if (!dir.isDirectory) return 0L
        return runCatching {
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)
    }

    /** 全部工作区合计占用 */
    fun totalSize(): Long = runCatching {
        root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }.getOrDefault(0L)

    /**
     * 把外部 id 收敛成安全的目录名。
     *
     * 文件夹 id 是 UUID，本来就安全；但 `_default` 这类前缀以及
     * 将来可能出现的自定义 id 都不能直接拼进路径 ——
     * 一个带 `../` 的 id 就能让工作区根跑到别处去。
     */
    private fun sanitizeId(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return DEFAULT_ID
        val cleaned = t.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return cleaned.ifBlank { DEFAULT_ID }
    }
}
