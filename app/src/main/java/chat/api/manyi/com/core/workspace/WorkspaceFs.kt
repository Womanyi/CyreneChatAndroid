package chat.api.manyi.com.core.workspace

import java.io.File
import java.io.IOException

/**
 * 工作区文件系统 —— **唯一允许触碰磁盘的入口**
 *
 * 所有文件工具（读、写、删、搜、压缩）都必须经过这里，
 * 不让任何一条路径绕过它直接 new File(...)。原因只有一个：**路径逃逸**。
 *
 * ## 为什么必须做沙箱
 *
 * 模型给出的路径是不可信输入。哪怕提示词写了「只在工作区内」，
 * 一次 `../../../../data/data/com.deepseek.cyrene/shared_prefs/xxx.xml`
 * 就能读到应用私有数据；写到 `/sdcard/Download` 更是随手的事。
 * 所以不能靠「提示模型别乱来」，必须靠 io 层硬检查：
 *
 *   拼出绝对路径 → canonicalPath（解掉所有 `..` 和符号链接）
 *   → 校验它确实以工作区根的 canonicalPath 开头
 *
 * 用 canonical 而不是 absolute 是关键：`abs` 只做字符串拼接，
 * `a/../b` 会被原样留下；`canonical` 会真正解析成最终位置。
 *
 * ## 删除为什么不真删
 *
 * 删文件是唯一「不可撤销」的操作。模型幻觉一次，
 * 用户的资料就没了。所以统一先挪进 `.trash/`，
 * 由界面提供「清空回收站」，把决定权留给用户。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class WorkspaceFs(
    private val store: WorkspaceStore,
    private val workspaceId: String,
    /**
     * 是否允许越出工作区（13.3）。
     *
     * 对应「完全权限」那一档。默认 false = 沙箱生效，
     * 模型给的路径一律不许跑出工作区根。
     *
     * 打开后**不是**「随便读写整个设备」：
     *  · 相对路径仍按工作区根解析（模型给的绝大多数路径是相对的）
     *  · 绝对路径才放行，且要过 [isBlockedPath] 这道闸
     *  · 应用私有目录（data/data/…）永远禁 —— 那里放着 API Key 与凭据
     *
     * 这样「完全权限」的含义才是**可兑现的**：
     * 用户说的「能碰设备上的其他文件」指的是公共存储（下载、文档、照片），
     * 不是应用自己的数据库。之前 UI 上写着能越出工作区，
     * 实际却被硬沙箱挡住 —— 那就是空头支票。
     */
    private val allowEscape: Boolean = false,
) {

    /** 工作区里模型可读写的根 */
    val root: File get() = store.filesDirOf(workspaceId)

    /** 沙箱的根本目录的 canonical 路径（带末尾分隔符，避免前缀误判） */
    private val rootPath: String by lazy {
        val p = runCatching { root.canonicalPath }.getOrElse { root.absolutePath }
        if (p.endsWith(File.separator)) p else p + File.separator
    }

    /** 空目录本身的 canonical 路径（无末尾分隔符） */
    private val rootSelf: String by lazy { rootPath.trimEnd(File.separatorChar) }

    /**
     * 把相对路径解析成工作区内的绝对文件，并做越界检查。
     *
     * @param relPath 相对工作区根的路径，如 `docs/a.md`、`./b.txt`
     * @return 落在工作区内的 File
     * @throws WorkspaceEscapeException 路径跑出了工作区
     */
    fun resolve(relPath: String): File {
        val raw = relPath.trim()
        // 【13.3 关键】先判断是不是绝对路径，**再**决定怎么解析。
        //
        // 以前是直接 `trimStart('/', '\\')` 把开头的斜杠剥掉，
        // 后果是 `/sdcard/Download/a.txt` 变成了 `sdcard/Download/a.txt`，
        // 被当成**工作区内的相对路径**，在工作区里凭空造了个嵌套目录。
        //
        // 那比直接拒绝更糟：
        //  · 模型以为写到了 /sdcard/Download，其实写在别处
        //  · 交付卡片显示的路径也是错的，用户点开会找不到
        //  · 「工作区修改」这一档等于没有拦住越界意图
        //
        // 所以这里分成三条路：
        //  ① 绝对路径 → 按绝对路径处理（是否放行由 allowEscape 决定）
        //  ② 相对路径 → 按工作区根解析
        //  ③ 含 `..` 的相对路径 → 拼出来之后照常做越界检查
        if (isAbsolutePath(raw)) {
            val target = File(raw)
            val canonical = runCatching { target.canonicalPath }.getOrElse {
                throw WorkspaceEscapeException("路径无法解析：$relPath")
            }
            if (allowEscape && !isBlockedPath(canonical)) {
                return target
            }
            // 不放行时**不能**退回去当相对路径处理 ——
            // 那等于把越界请求悄悄变成了别的操作。
            throw WorkspaceEscapeException(
                "拒绝访问工作区外的路径：$relPath"
            )
        }

        val cleaned = raw.trimStart('/', '\\')
        // 空路径视为工作区根：list/搜文件要用
        val target = if (cleaned.isEmpty()) root else File(root, cleaned)

        val canonical = runCatching { target.canonicalPath }.getOrElse {
            throw WorkspaceEscapeException("路径无法解析：$relPath")
        }

        // 正好是根，或确实落在根下面，才算合法
        if (canonical != rootSelf && !canonical.startsWith(rootPath)) {
            throw WorkspaceEscapeException(
                "拒绝访问工作区外的路径：$relPath"
            )
        }
        return target
    }

    /** 原样是否是绝对路径（不做 trimStart，否则 `/x` 会被误判） */
    private fun isAbsolutePath(path: String): Boolean {
        val p = path.trim()
        return p.startsWith("/") || p.contains(':')
    }

    /**
     * 越界时**仍然**要拦掉的路径。
     *
     * 「完全权限」不等于「什么都能碰」。这几处永远禁：
     *  · 应用私有目录 —— 里面是 API Key、数据库、聊天记录
     *  · 系统目录 —— /system、/proc、/dev 等
     *  · 根目录本身 —— 没什么意义，但挡掉能省事
     */
    private fun isBlockedPath(canonical: String): Boolean {
        if (canonical == "/") return true
        for (prefix in BLOCKED_PREFIXES) {
            if (canonical == prefix || canonical.startsWith(prefix + File.separator)) {
                return true
            }
        }
        return false
    }

    /** 相对路径（给工具回显用，不暴露宿主机绝对路径） */
    fun relativeOf(file: File): String {
        val abs = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        return when {
            abs == rootSelf -> "."
            abs.startsWith(rootPath) -> abs.removePrefix(rootPath)
            // 越界文件：显示绝对路径 —— 否则模型看到「x.txt」，
            // 下次又拿相对路径去写，结果写到别处去了。
            allowEscape -> abs
            else -> file.name
        }
    }

    /** 列目录 */
    fun list(relPath: String = "", recursive: Boolean = false): List<Entry> {
        val dir = resolve(relPath)
        // 【12.1 修正】传进来的是个文件时，别报「不是目录」。
        //
        // 模型经常把文件路径丢给 list_files（它想「确认这个文件在不在」）。
        // 直接报错的体验很糟：用户看到一条红色的失败，
        // 而模型收到「不是目录」也不知道下一步该干嘛。
        // 更好的回答是「这就是那个文件，它在，大小多少」。
        if (dir.isFile) {
            return listOf(
                Entry(
                    path = relativeOf(dir),
                    name = dir.name,
                    isDir = false,
                    size = dir.length(),
                    modifiedAt = dir.lastModified(),
                )
            )
        }
        if (!dir.isDirectory) {
            throw WorkspaceIoException("这个路径不存在：${relPath.ifBlank { "工作区根" }}")
        }
        val files = if (recursive) {
            dir.walkTopDown().filter { it != dir }.toList()
        } else {
            dir.listFiles()?.toList().orEmpty()
        }
        return files
            .sortedWith(compareBy({ it.isDirectory.not() }, { it.name.lowercase() }))
            .map { f ->
                Entry(
                    path = relativeOf(f),
                    name = f.name,
                    isDir = f.isDirectory,
                    size = if (f.isFile) f.length() else 0L,
                    modifiedAt = f.lastModified(),
                )
            }
    }

    /** 读文本（带大小上限，避免把 50MB 日志读进内存） */
    fun readText(relPath: String, maxBytes: Int = 256 * 1024): String {
        val f = resolve(relPath)
        if (!f.isFile) throw WorkspaceIoException("文件不存在：$relPath")
        if (f.length() > maxBytes) {
            throw WorkspaceIoException(
                "文件太大（${humanSize(f.length())}），超过 ${humanSize(maxBytes.toLong())} 的读取上限"
            )
        }
        return runCatching { f.readText(Charsets.UTF_8) }.getOrElse {
            throw WorkspaceIoException("读取失败：${it.message}")
        }
    }

    /** 读取原始字节（二进制文件、压缩包用） */
    fun readBytes(relPath: String, maxBytes: Long = 16L * 1024 * 1024): ByteArray {
        val f = resolve(relPath)
        if (!f.isFile) throw WorkspaceIoException("文件不存在：$relPath")
        if (f.length() > maxBytes) {
            throw WorkspaceIoException("文件太大：${humanSize(f.length())}")
        }
        return runCatching { f.readBytes() }.getOrElse {
            throw WorkspaceIoException("读取失败：${it.message}")
        }
    }

    /**
     * 写文本（自动建父目录，覆盖写）。
     *
     * @return 写入后的相对路径
     */
    fun writeText(relPath: String, content: String, append: Boolean = false): String {
        val f = resolve(relPath)
        if (f.isDirectory) throw WorkspaceIoException("$relPath 是个目录，不能写入")
        runCatching {
            f.parentFile?.mkdirs()
            if (append) f.appendText(content, Charsets.UTF_8)
            else f.writeText(content, Charsets.UTF_8)
        }.getOrElse { throw WorkspaceIoException("写入失败：${it.message}") }
        return relativeOf(f)
    }

    /** 写原始字节 */
    fun writeBytes(relPath: String, bytes: ByteArray): String {
        val f = resolve(relPath)
        if (f.isDirectory) throw WorkspaceIoException("$relPath 是个目录，不能写入")
        runCatching {
            f.parentFile?.mkdirs()
            f.writeBytes(bytes)
        }.getOrElse { throw WorkspaceIoException("写入失败：${it.message}") }
        return relativeOf(f)
    }

    /** 新建目录 */
    fun mkdir(relPath: String): String {
        val f = resolve(relPath)
        if (!f.exists() && !f.mkdirs()) {
            throw WorkspaceIoException("创建目录失败：$relPath")
        }
        return relativeOf(f)
    }

    /**
     * 删除 —— 一律先进回收站。
     *
     * @return 回收站里的相对路径
     */
    fun deleteToTrash(relPath: String): String {
        val f = resolve(relPath)
        if (!f.exists()) throw WorkspaceIoException("文件不存在：$relPath")
        if (f.canonicalPath == rootSelf) {
            throw WorkspaceIoException("不能删除工作区根目录")
        }
        val trash = store.trashDirOf(workspaceId)
        val stamp = System.currentTimeMillis()
        val dest = File(trash, "${stamp}_${f.name}")
        runCatching {
            if (!f.renameTo(dest)) {
                // rename 跨分区会失败，退化成「复制 + 删除」
                if (f.isDirectory) {
                    f.copyRecursively(dest, overwrite = true)
                    f.deleteRecursively()
                } else {
                    f.copyTo(dest, overwrite = true)
                    f.delete()
                }
            }
        }.getOrElse { throw WorkspaceIoException("删除失败：${it.message}") }
        return relativeOf(f)
    }

    /** 文件是否存在 */
    fun exists(relPath: String): Boolean = runCatching { resolve(relPath).exists() }.getOrDefault(false)

    /** 文件元信息 */
    fun stat(relPath: String): Entry? {
        val f = runCatching { resolve(relPath) }.getOrNull() ?: return null
        if (!f.exists()) return null
        return Entry(
            path = relativeOf(f),
            name = f.name,
            isDir = f.isDirectory,
            size = if (f.isFile) f.length() else 0L,
            modifiedAt = f.lastModified(),
        )
    }

    /**
     * 按文件名/内容搜索。
     *
     * @param keyword 关键词（不区分大小写）
     * @param inContent true = 连文件内容一起搜
     */
    fun search(keyword: String, inContent: Boolean = false, maxResults: Int = 60): List<Entry> {
        if (keyword.isBlank()) return emptyList()
        val kw = keyword.lowercase()
        val hits = mutableListOf<Entry>()
        root.walkTopDown()
            .onEnter { it.name != ".trash" }
            .forEach { f ->
                if (hits.size >= maxResults) return@forEach
                if (f == root) return@forEach
                val nameHit = f.name.lowercase().contains(kw)
                var contentHit = false
                if (!nameHit && inContent && f.isFile && f.length() < 512 * 1024) {
                    contentHit = runCatching {
                        f.readText(Charsets.UTF_8).lowercase().contains(kw)
                    }.getOrDefault(false)
                }
                if (nameHit || contentHit) {
                    hits.add(
                        Entry(
                            path = relativeOf(f),
                            name = f.name,
                            isDir = f.isDirectory,
                            size = if (f.isFile) f.length() else 0L,
                            modifiedAt = f.lastModified(),
                        )
                    )
                }
            }
        return hits
    }

    /** 递归复制（工作区内） */
    fun copy(from: String, to: String): String {
        val src = resolve(from)
        val dst = resolve(to)
        if (!src.exists()) throw WorkspaceIoException("源不存在：$from")
        runCatching {
            if (src.isDirectory) src.copyRecursively(dst, overwrite = true)
            else {
                dst.parentFile?.mkdirs()
                src.copyTo(dst, overwrite = true)
            }
        }.getOrElse { throw WorkspaceIoException("复制失败：${it.message}") }
        return relativeOf(dst)
    }

    /** 工作区里一个条目的描述 */
    data class Entry(
        val path: String,
        val name: String,
        val isDir: Boolean,
        val size: Long,
        val modifiedAt: Long,
    ) {
        /** 给模型/界面看的一行 */
        fun describe(): String {
            val kind = if (isDir) "目录" else humanSize(size)
            return "$path ($kind)"
        }
    }

    companion object {
        fun humanSize(bytes: Long): String = when {
            bytes >= 1024L * 1024 * 1024 -> "%.1fGB".format(bytes / 1024.0 / 1024 / 1024)
            bytes >= 1024L * 1024 -> "%.1fMB".format(bytes / 1024.0 / 1024)
            bytes >= 1024L -> "%.1fKB".format(bytes / 1024.0)
            else -> "${bytes}B"
        }
    }
}

/** 路径跑出工作区（安全拦截，不是 bug） */
class WorkspaceEscapeException(message: String) : IOException(message)

/** 工作区内的常规 IO 失败 */
class WorkspaceIoException(message: String) : IOException(message)

/**
 * 「完全权限」下**仍然**禁止触碰的路径前缀（13.3）。
 *
 * 完全权限的承诺是「能读写设备上的公共文件」，
 * 不是「能读写应用自己的数据库」。这几处挡掉的理由很硬：
 *  · 应用私有目录里是 API Key、聊天记录、凭据保险箱
 *  · 系统目录（/system、/proc）碰了也没用，还可能把设备搞挂
 */
private val BLOCKED_PREFIXES = listOf(
    "/system",
    "/proc",
    "/dev",
    "/sys",
    "/vendor",
    "/apex",
    "/data/data",
    "/data/user",
    "/data/misc",
    "/data/system",
    "/data/root",
    "/data/adb",
    "/sdcard/Android/data",
    "/sdcard/Android/obb",
)
