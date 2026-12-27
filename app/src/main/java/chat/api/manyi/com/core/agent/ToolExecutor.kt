package chat.api.manyi.com.core.agent

import chat.api.manyi.com.core.memory.AgentMemory
import chat.api.manyi.com.core.search.UrlFetcher
import chat.api.manyi.com.core.workspace.WorkspaceFs
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 工具执行器
 *
 * 把「模型说要做什么」翻译成「真的对工作区做了什么」，再把结果收成一段文字回灌。
 *
 * ## 三条铁律
 *
 * ① **绝不抛异常给上层**。工具失败是常态（路径写错、文件不存在、权限不够），
 *    一次失败不该炸掉整轮对话 —— 全部收成 [ToolResult.ok]=false 回给模型，
 *    它自己能看懂「文件不存在」并换个路径重试。
 *
 * ② **权限在 io 之前再查一遍**。注册表已经按权限过滤过工具列表，
 *    但模型可能凭记忆调用一个它「以为有」的工具，
 *    所以执行前必须再确认这次调用在当前模式下合法。
 *
 * ③ **结果要短**。回灌的文本会进上下文，把整个文件内容塞回去
 *    几下就把窗口撑爆。列表类结果截断到 60 条，内容类截到 8KB。
 *
 * ## 13.3：外部能力靠「桥」注入
 *
 * 联网搜索要用渠道配置和 API Key，标记交付物要动界面的数据 ——
 * 这些都在 ui / store 层，工具层不该反过来依赖它们。
 * 所以用两个可选回调把它们接进来（[net] / [deliver]）：
 * 没接的时候工具会**明确说「这个能力当前不可用」**，而不是假装做过。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class ToolExecutor(
    private val fs: WorkspaceFs,
    private val permission: ToolPermission,
    /**
     * Android Context，用于查找 Python 运行时、读写长期记忆。
     *
     * 允许为空：工具层在纯逻辑测试里不需要它。
     */
    private val context: android.content.Context? = null,
    /** 联网搜索桥：给搜索词，返回结果或失败原因 */
    private val net: ((String) -> NetResult)? = null,
    /** 交付桥：把文件标记成交付物，成功返回 null，失败返回原因 */
    private val deliver: ((String, String) -> String?)? = null,
) {

    /** 一次工具调用的结果 */
    data class ToolResult(
        val name: String,
        val ok: Boolean,
        /** 回灌给模型的文本 */
        val output: String,
        /** 给界面显示的一行摘要 */
        val summary: String,
    )

    /** 联网搜索的返回 */
    data class NetResult(
        val ok: Boolean,
        val text: String,
    )

    /**
     * 执行一次工具调用。
     *
     * @param name 工具名（旧名字会自动归一化，如 check_task → job_output）
     * @param args 参数（模型给的原始 JSON）
     */
    fun execute(name: String, args: JSONObject): ToolResult {
        val tool = ToolRegistry.canonicalName(name)
        val spec = ToolRegistry.byName(tool)
            ?: return fail(tool, "没有名为 $name 的工具。可用的有：" +
                ToolRegistry.available(permission).joinToString("、") { it.name })

        // ② 权限复检
        if (spec.mutates && !permission.canMutate) {
            return fail(
                tool,
                "当前是「${permission.label}」模式，不能修改文件。" +
                    "如果需要写文件，请在联网搜索旁把权限切到「工作区修改」。"
            )
        }
        if (ToolRegistry.available(permission).none { it.name == tool }) {
            return fail(tool, "当前是「${permission.label}」模式，不能使用 $tool 工具。")
        }

        // ① 兜住一切异常
        return runCatching {
            when (tool) {
                "list_files" -> listFiles(args)
                "read_file" -> readFile(args)
                "write_file" -> writeFile(args)
                "edit_file" -> editFile(args)
                "glob_files" -> globFiles(args)
                "grep_files" -> grepFiles(args)
                "delete_file" -> deleteFile(args)
                "archive" -> archive(args)
                "run_script" -> runScript(args)
                "run_background" -> runBackground(args)
                "job_output" -> jobOutput(args)
                "job_kill" -> jobKill(args)
                "job_list" -> jobList()
                "web_search" -> webSearch(args)
                "research" -> research(args)
                "fetch_url" -> fetchUrl(args)
                "weather" -> weather(args)
                "todo_write" -> todoWrite(args)
                "present_file" -> presentFile(args)
                "memory_add" -> memoryAdd(args)
                "memory_search" -> memorySearch(args)
                else -> fail(tool, "工具 $tool 还没有实现")
            }
        }.getOrElse { t ->
            // 【13.3】路径被拦时要给出**可执行的**说明。
            //
            // 以前只说「拒绝访问工作区外的路径」，模型不知道该怎么办，
            // 于是反复试同一个路径、反复失败 —— 用户看到的是「它在原地打转」。
            //
            // 现在按情况说清原因与下一步：
            //  · 权限不够 → 告诉用户该切哪一档
            //  · 路径本身越界 → 告诉模型改用工作区内的相对路径
            if (t is chat.api.manyi.com.core.workspace.WorkspaceEscapeException) {
                fail(tool, escapeHint(t.message.orEmpty()))
            } else {
                fail(tool, "${t.javaClass.simpleName}: ${t.message ?: "执行失败"}")
            }
        }
    }

    /**
     * 路径越界时的提示（13.3）。
     *
     * 区分三种情况，因为对策完全不同：
     *  · 权限不够 → 得用户去改设置
     *  · 权限够但路径落在禁区 → 换个地方写，别再试同一条
     *  · 权限够但路径本身不对 → 模型自己就能改
     */
    private fun escapeHint(raw: String): String {
        if (!permission.canEscapeWorkspace) {
            return "$raw\n\n" +
                "当前是「${permission.label}」模式，只能在工作区内操作。\n" +
                "· 想在工作区内操作 → 改成工作区根下的相对路径（例如 docs/a.md）\n" +
                "· 想操作设备上的其他文件 → 请用户在权限菜单里切到「完全权限」\n" +
                "  （系统还会要求授予「所有文件访问」，得在系统设置里手动打开）\n\n" +
                "先看看工作区里有什么（list_files），再决定放哪里。"
        }
        // 完全权限：再分「落在禁区」与「只是路径不对」
        val inForbidden = raw.contains("/data/") || raw.contains("/system") ||
            raw.contains("/proc") || raw.contains("/dev")
        return if (inForbidden) {
            "$raw\n\n" +
                "当前是「完全权限」，可以读写工作区外的文件，但这个位置**永远不开放**：\n" +
                "· 应用私有目录（/data/data/…）—— 里面是 API Key、聊天记录与凭据\n" +
                "· 系统目录（/system、/proc、/dev…）\n\n" +
                "请换一个位置，例如公共存储里的 /sdcard/Download/xxx。\n" +
                "别再重试同一个路径。"
        } else {
            "$raw\n\n" +
                "当前是「完全权限」，可以读写工作区外的文件，但有两点限制：\n" +
                "· 必须用**绝对路径**（以 / 开头），相对路径一律按工作区根解析\n" +
                "· 应用私有目录与系统目录永远不开放\n\n" +
                "请换一个绝对路径再试一次。"
        }
    }

    // ================= 文件 =================

    private fun listFiles(a: JSONObject): ToolResult {
        val path = a.optString("path", "")
        val recursive = a.optBoolean("recursive", false)
        val entries = fs.list(path, recursive)
        if (entries.isEmpty()) {
            return ok("list_files", "（${path.ifBlank { "工作区根目录" }} 是空的）", "空目录")
        }
        val shown = entries.take(60)
        val body = buildString {
            shown.forEach { append("· ").append(it.describe()).append('\n') }
            if (entries.size > shown.size) {
                append("… 还有 ${entries.size - shown.size} 项未列出\n")
            }
        }
        return ok("list_files", body, "${entries.size} 项")
    }

    private fun readFile(a: JSONObject): ToolResult {
        val path = a.optString("path", "")
        if (path.isBlank()) return fail("read_file", "path 不能为空")

        val offset = a.optInt("offset", 0)
        val limit = a.optInt("limit", 0)

        // 文档走专用解析器：按 UTF-8 读 docx 会得到一屏二进制乱码，
        // 模型拿着乱码开始瞎猜内容，用户看到的就是「莫名其妙就停了」。
        val f = fs.resolve(path)
        val ext = f.name.substringAfterLast('.', "").lowercase()
        if (ext in setOf("docx", "doc", "xlsx", "xls", "pptx", "ppt", "pdf")) {
            val parsed = chat.api.manyi.com.core.doc.DocumentReader.read(f)
            if (!parsed.ok) {
                return fail(
                    "read_file",
                    parsed.note.ifBlank { "无法提取 $path 的内容（可能是空的或加密的）" }
                )
            }
            val head = buildString {
                append("（").append(ext).append(" 文档，已提取内容")
                if (parsed.truncated) append("，内容较长有截断")
                append("）\n\n")
            }
            // 只有在明确要读一段时才加行号头，否则整份读出来就多一行噪音
            val body = if (offset > 0 || limit > 0) {
                sliceLines(parsed.text, offset, limit)
            } else {
                parsed.text
            }
            return ok("read_file", head + body, "${ext} · ${parsed.text.length} 字")
        }

        val text = fs.readText(path)
        if (offset > 0 || limit > 0) {
            return ok(
                "read_file",
                sliceLines(text, offset, limit),
                "${text.lines().size} 行",
            )
        }
        val cap = 8000
        val out = if (text.length > cap) {
            text.take(cap) + "\n…（已截断，原文件 ${text.length} 字；" +
                "可以加 offset / limit 读后面部分）"
        } else text
        return ok("read_file", out, "${text.length} 字")
    }

    /**
     * 按行切片。
     *
     * @param offset 1 开始的行号，0 / 负数视为从头
     * @param limit  最多几行，0 视为不限（仍受 2000 行上限约束）
     */
    private fun sliceLines(text: String, offset: Int, limit: Int): String {
        val lines = text.lines()
        val total = lines.size
        val start = (if (offset <= 0) 1 else offset).coerceAtMost(maxOf(total, 1))
        val count = (if (limit <= 0) total else limit).coerceIn(1, 2000)
        val slice = lines.drop(start - 1).take(count)
        val end = start - 1 + slice.size
        val head = "（第 $start-$end 行，共 $total 行）\n"
        return head + slice.joinToString("\n")
    }

    private fun writeFile(a: JSONObject): ToolResult {
        val path = a.optString("path", "")
        if (path.isBlank()) return fail("write_file", "path 不能为空")
        val content = a.optString("content", "")
        val append = a.optBoolean("append", false)

        // Office 格式交给生成器写「真文档」。
        // 直接把文本存成 .docx，Word 打开会报文件损坏 —— 那种「交付」比不交付更糟。
        if (chat.api.manyi.com.core.doc.DocumentWriter.canWrite(path)) {
            val target = fs.resolve(path)
            val err = chat.api.manyi.com.core.doc.DocumentWriter.write(target, content)
            if (err != null) return fail("write_file", "生成文档失败：$err")
            val size = WorkspaceFs.humanSize(target.length())
            val rel = fs.relativeOf(target)
            return ok("write_file", "已生成 $rel（$size）", "$rel · $size")
        }

        val rel = fs.writeText(path, content, append)
        val size = WorkspaceFs.humanSize(content.toByteArray(Charsets.UTF_8).size.toLong())
        return ok(
            "write_file",
            "已写入 $rel（$size${if (append) "，追加" else ""}）",
            "$rel · $size",
        )
    }

    /**
     * 局部替换（13.3）。
     *
     * 整份重写要求模型把文件内容完整复述一遍，长文件几乎必然丢内容；
     * 改一个词却重写整篇，是 12.x 最常见的「改坏了」来源。
     * 这里只动被指定的那一段，其余原样保留。
     */
    private fun editFile(a: JSONObject): ToolResult {
        val path = a.optString("path", "")
        if (path.isBlank()) return fail("edit_file", "path 不能为空")
        val oldStr = a.optString("old_string", "")
        if (oldStr.isEmpty()) return fail("edit_file", "old_string 不能为空")
        val newStr = a.optString("new_string", "")
        val replaceAll = a.optBoolean("replace_all", false)

        val ext = path.substringAfterLast('.', "").lowercase()
        if (chat.api.manyi.com.core.doc.DocumentWriter.canWrite(path) ||
            ext in setOf("docx", "doc", "xlsx", "xls", "pptx", "ppt", "pdf")
        ) {
            return fail(
                "edit_file",
                "$path 是二进制文档，没法做文本替换。要改内容请用 write_file 重新生成整份。"
            )
        }

        val f = fs.resolve(path)
        if (!f.isFile) {
            return fail("edit_file", "文件不存在：$path。先用 list_files 看看实际有哪些文件。")
        }
        val text = fs.readText(path)
        if (oldStr == newStr) {
            return ok("edit_file", "$path 内容没有变化（old_string 与 new_string 相同）", "无变化")
        }

        val count = countOccurrences(text, oldStr)
        if (count == 0) {
            return fail(
                "edit_file",
                "在 $path 里找不到 old_string。注意空白和缩进必须完全一致；" +
                    "可以先 read_file 看一眼原文再重试。"
            )
        }
        if (count > 1 && !replaceAll) {
            return fail(
                "edit_file",
                "old_string 在 $path 里出现了 $count 次，无法确定改哪一处。" +
                    "请多带几行上下文让它唯一，或者把 replace_all 设成 true 全部替换。"
            )
        }

        val updated = if (replaceAll) text.replace(oldStr, newStr) else replaceFirst(text, oldStr, newStr)
        val rel = fs.writeText(path, updated, append = false)
        val delta = updated.length - text.length
        val sign = if (delta >= 0) "+" else ""
        return ok(
            "edit_file",
            "已修改 $rel（替换 ${if (replaceAll) count else 1} 处，字数 $sign$delta）",
            "$rel · ${if (replaceAll) count else 1} 处",
        )
    }

    private fun countOccurrences(text: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var n = 0
        var i = text.indexOf(needle)
        while (i >= 0) {
            n++
            i = text.indexOf(needle, i + needle.length)
        }
        return n
    }

    private fun replaceFirst(text: String, oldStr: String, newStr: String): String {
        val i = text.indexOf(oldStr)
        if (i < 0) return text
        return text.substring(0, i) + newStr + text.substring(i + oldStr.length)
    }

    /** 按通配符找文件（13.3） */
    private fun globFiles(a: JSONObject): ToolResult {
        val pattern = a.optString("pattern", "").trim()
        if (pattern.isEmpty()) return fail("glob_files", "pattern 不能为空")
        val base = a.optString("path", "")
        val dir = fs.resolve(base)
        if (!dir.exists()) return fail("glob_files", "目录不存在：${base.ifBlank { "工作区根" }}")

        val regex = runCatching { globToRegex(pattern) }.getOrNull()
            ?: return fail("glob_files", "pattern 写得不合法：$pattern")
        val matchPath = pattern.contains('/')

        val hits = mutableListOf<File>()
        dir.walkTopDown()
            .onEnter { it.name != ".trash" }
            .forEach { f ->
                if (f.isFile) {
                    val target = if (matchPath) fs.relativeOf(f) else f.name
                    if (regex.matches(target)) hits.add(f)
                }
            }
        if (hits.isEmpty()) {
            return ok("glob_files", "没有匹配 $pattern 的文件", "无匹配")
        }
        val sorted = hits.sortedBy { fs.relativeOf(it) }.take(100)
        val body = sorted.joinToString("\n") {
            "· ${fs.relativeOf(it)} (${WorkspaceFs.humanSize(it.length())})"
        } + if (hits.size > sorted.size) "\n… 还有 ${hits.size - sorted.size} 个未列出" else ""
        return ok("glob_files", body, "${hits.size} 个文件")
    }

    /** 在文件内容里按正则搜（13.3） */
    private fun grepFiles(a: JSONObject): ToolResult {
        val pattern = a.optString("pattern", "")
        if (pattern.isEmpty()) return fail("grep_files", "pattern 不能为空")
        val base = a.optString("path", "")
        val include = a.optString("include", "").trim()

        // 正则写坏了就退化成字面量搜索 —— 别让一个漏写的括号废掉这次查找
        val regex = runCatching {
            Regex(pattern, RegexOption.IGNORE_CASE)
        }.getOrElse {
            Regex(Regex.escape(pattern), RegexOption.IGNORE_CASE)
        }
        val includeRegex = if (include.isBlank()) null else runCatching {
            globToRegex(include)
        }.getOrNull()

        val dir = fs.resolve(base)
        if (!dir.exists()) return fail("grep_files", "目录不存在：${base.ifBlank { "工作区根" }}")

        val out = StringBuilder()
        var matches = 0
        var scanned = 0
        dir.walkTopDown()
            .onEnter { it.name != ".trash" }
            .forEach { f ->
                if (matches >= 60 || scanned >= 400) return@forEach
                if (!f.isFile) return@forEach
                if (includeRegex != null && !includeRegex.matches(f.name)) return@forEach
                if (f.length() > 512 * 1024) return@forEach
                val ext = f.name.substringAfterLast('.', "").lowercase()
                if (ext in BINARY_EXT) return@forEach
                val text = runCatching { f.readText(Charsets.UTF_8) }.getOrNull() ?: return@forEach
                if (text.contains('\u0000')) return@forEach
                scanned++
                val rel = fs.relativeOf(f)
                text.lineSequence().forEachIndexed { idx, line ->
                    if (matches < 60 && regex.containsMatchIn(line)) {
                        matches++
                        val shown = if (line.length > 160) line.take(160) + "…" else line
                        out.append(rel).append(':').append(idx + 1).append(": ")
                            .append(shown.trim()).append('\n')
                    }
                }
            }

        if (matches == 0) {
            return ok("grep_files", "没有匹配「$pattern」的内容（扫了 $scanned 个文本文件）", "无匹配")
        }
        return ok("grep_files", out.toString().trimEnd(), "$matches 处命中")
    }

    private fun deleteFile(a: JSONObject): ToolResult {
        val path = a.optString("path", "")
        if (path.isBlank()) return fail("delete_file", "path 不能为空")
        val rel = fs.deleteToTrash(path)
        return ok("delete_file", "已删除 $rel（已移入回收站，可恢复）", "$rel 已删除")
    }

    /** 压缩 / 解压 */
    private fun archive(a: JSONObject): ToolResult {
        val action = a.optString("action", "zip").lowercase()
        val path = a.optString("path", "")
        if (path.isBlank()) return fail("archive", "path 不能为空")

        return when (action) {
            "unzip" -> unzip(path, a.optString("dest", ""))
            else -> zip(path, a.optString("sources", ""))
        }
    }

    private fun zip(targetPath: String, sourcesCsv: String): ToolResult {
        val target = fs.resolve(targetPath)
        if (target.isDirectory) return fail("archive", "$targetPath 是个目录")

        // 要打包的源：留空 = 整个工作区
        val sources = sourcesCsv.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf("") }
            .map { fs.resolve(it) }
            .filter { it.exists() }
        if (sources.isEmpty()) return fail("archive", "sources 里的路径都不存在")

        target.parentFile?.mkdirs()
        var count = 0
        runCatching {
            ZipOutputStream(target.outputStream().buffered()).use { zos ->
                sources.forEach { src ->
                    val base = if (src == fs.root) fs.root else src.parentFile ?: fs.root
                    if (src.isDirectory) {
                        src.walkTopDown().filter { it.isFile }.forEach { f ->
                            val name = f.absolutePath.removePrefix(base.absolutePath)
                                .trimStart(File.separatorChar)
                                .replace(File.separatorChar, '/')
                            zos.putNextEntry(ZipEntry(name))
                            f.inputStream().use { it.copyTo(zos) }
                            zos.closeEntry()
                            count++
                        }
                    } else {
                        zos.putNextEntry(ZipEntry(src.name))
                        src.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                        count++
                    }
                }
            }
        }.getOrElse { return fail("archive", "压缩失败：${it.message}") }

        val rel = fs.relativeOf(target)
        val size = WorkspaceFs.humanSize(target.length())
        return ok("archive", "已压缩 $count 个文件到 $rel（$size）", "$rel · $count 个文件")
    }

    private fun unzip(zipPath: String, destPath: String): ToolResult {
        val src = fs.resolve(zipPath)
        if (!src.isFile) return fail("archive", "压缩包不存在：$zipPath")

        val destDir = if (destPath.isBlank()) {
            src.parentFile ?: fs.root
        } else {
            fs.resolve(destPath)
        }
        destDir.mkdirs()
        val destCanonical = destDir.canonicalPath

        var count = 0
        runCatching {
            ZipInputStream(src.inputStream().buffered()).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    val name = entry.name
                    // 【防 Zip Slip】条目名可能带 ../，解出来会跑到工作区外
                    val outFile = File(destDir, name)
                    val outCanonical = outFile.canonicalPath
                    if (!outCanonical.startsWith(destCanonical)) {
                        return fail("archive", "压缩包含有越界路径，已中止：$name")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        outFile.outputStream().buffered().use { zis.copyTo(it) }
                        count++
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }.getOrElse { return fail("archive", "解压失败：${it.message}") }

        val rel = fs.relativeOf(destDir)
        return ok("archive", "已解压 $count 个文件到 $rel", "$rel · $count 个文件")
    }

    // ================= 命令 =================

    /**
     * 运行脚本。
     *
     * 执行是阻塞的（要等子进程结束），但上限 20 秒，且已经在后台线程里跑
     * （runToolCall 里开 Thread），所以不会卡 UI。
     */
    private fun runScript(a: JSONObject): ToolResult {
        val script = a.optString("script", "")
        if (script.isBlank()) return fail("run_script", "script 不能为空")
        val lang = a.optString("lang", "sh").lowercase()

        val res = when (lang) {
            "python", "py" -> ScriptRunner.runPython(script, fs.root, context)
            else -> ScriptRunner.runShell(script, fs.root)
        }

        return ToolResult(
            name = "run_script",
            ok = res.ok,
            output = res.describe(),
            summary = if (res.timedOut) "超时"
            else if (res.ok) "完成" else "退出码 ${res.exitCode}",
        )
    }

    /**
     * 启动后台任务。
     *
     * 立刻返回任务 id，不等执行完 —— 长命令不再把整轮对话卡住。
     */
    private fun runBackground(a: JSONObject): ToolResult {
        val cmd = a.optString("command", "")
        if (cmd.isBlank()) return fail("run_background", "command 不能为空")
        val label = a.optString("label", "")

        val task = BackgroundTasks.start(label, cmd, fs.root)
        return ok(
            "run_background",
            "已在后台启动任务 ${task.shortId}（${task.label}）。\n" +
                "命令：$cmd\n\n" +
                "它现在正在跑。你可以继续做别的事，之后用 job_output 查进度" +
                "（task_id 传 ${task.shortId}）。",
            "启动 ${task.shortId}",
        )
    }

    /** 查后台任务输出 */
    private fun jobOutput(a: JSONObject): ToolResult {
        val id = a.optString("task_id", "").trim()
        if (id.isBlank()) return jobList()

        val task = BackgroundTasks.get(id)
            ?: return fail("job_output", "找不到任务 $id（可能已经过期被清理了）")
        return ok(
            "job_output",
            BackgroundTasks.describe(task, withOutput = true),
            "${task.shortId} · ${stateLabel(task.state)}",
        )
    }

    /** 取消后台任务 */
    private fun jobKill(a: JSONObject): ToolResult {
        val id = a.optString("task_id", "").trim()
        if (id.isBlank()) return fail("job_kill", "task_id 不能为空")
        val done = BackgroundTasks.cancel(id)
        return if (done) {
            ok("job_kill", "已请求取消任务 $id", "已取消")
        } else {
            fail("job_kill", "找不到任务 $id")
        }
    }

    /** 列出全部后台任务 */
    private fun jobList(): ToolResult {
        val all = BackgroundTasks.list()
        if (all.isEmpty()) {
            return ok("job_list", "目前没有任何后台任务。", "无任务")
        }
        val body = all.take(20).joinToString("\n\n") {
            BackgroundTasks.describe(it, withOutput = false)
        }
        return ok("job_list", body, "${all.size} 个任务")
    }

    private fun stateLabel(s: BackgroundTasks.State): String = when (s) {
        BackgroundTasks.State.PENDING -> "等待中"
        BackgroundTasks.State.RUNNING -> "运行中"
        BackgroundTasks.State.DONE -> "已完成"
        BackgroundTasks.State.FAILED -> "失败"
        BackgroundTasks.State.CANCELLED -> "已取消"
    }

    // ================= 联网 =================

    private fun webSearch(a: JSONObject): ToolResult {
        val q = a.optString("query", "").trim()
        if (q.isBlank()) return fail("web_search", "query 不能为空")
        val bridge = net ?: return fail(
            "web_search",
            "联网搜索当前不可用：要么「联网搜索」开关关着，要么还没有配置可用的渠道。" +
                "请告诉用户去打开开关或配置渠道，不要凭记忆编造搜索结果。"
        )
        val res = bridge(q)
        if (!res.ok) return fail("web_search", "搜索失败：${res.text}")
        return ok("web_search", res.text, "「$q」")
    }

    /**
     * 多源调研：搜 → 读全文 → 合成。
     *
     * 为什么值得单独一个工具：单条摘要常常答不了「到底怎么规定的」，
     * 而「搜完自己去读最相关的两三篇」才是人查资料的真实动作。
     */
    private fun research(a: JSONObject): ToolResult {
        val q = a.optString("question", "").trim()
        if (q.isBlank()) return fail("research", "question 不能为空")
        val bridge = net ?: return fail(
            "research",
            "调研当前不可用：联网搜索没打开或没有可用渠道。" +
                "请告诉用户先打开「联网搜索」，不要凭空作答。"
        )
        val res = bridge(q)
        if (!res.ok) return fail("research", "调研失败：${res.text}")

        val sb = StringBuilder()
        sb.append("【搜索摘要】\n").append(res.text).append("\n\n")

        val urls = Regex("""https?://[^\s，。；）)"'<>]+""")
            .findAll(res.text)
            .map { it.value }
            .distinct()
            .take(3)
            .toList()

        var fetched = 0
        urls.forEach { u ->
            val f = UrlFetcher.fetch(u)
            if (f.ok && f.text.isNotBlank()) {
                fetched++
                sb.append("【原文 $fetched】")
                sb.append(f.title.ifBlank { u }).append('\n')
                sb.append(f.text.take(2600)).append("\n\n")
            }
        }
        if (fetched == 0) {
            sb.append("（没能读到任何原文，可能是纯 JS 渲染的站点；上面摘要仍可作参考）\n")
        }

        val text = if (sb.length > 11_000) {
            sb.take(11_000).toString() + "\n…（已截断）"
        } else sb.toString().trim()
        return ok("research", text, "读了 $fetched 篇")
    }

    /**
     * 抓取网页正文。
     *
     * 搜索给的是一句摘要，这个给的是整篇。两者配合才能答「这篇文章讲了什么」。
     */
    private fun fetchUrl(a: JSONObject): ToolResult {
        val url = a.optString("url", "").trim()
        if (url.isBlank()) return fail("fetch_url", "url 不能为空")

        val res = UrlFetcher.fetch(url)
        if (!res.ok) {
            return fail("fetch_url", "抓取失败：${res.error}")
        }
        val body = buildString {
            if (res.title.isNotBlank()) append("标题：").append(res.title).append("\n\n")
            append(res.text)
        }
        return ok("fetch_url", body, res.title.take(30).ifBlank { "已读 ${res.text.length} 字" })
    }

    private fun weather(a: JSONObject): ToolResult {
        val loc = a.optString("location", "").trim()
        if (loc.isBlank()) return fail("weather", "location 不能为空")
        val days = if (a.has("days")) a.optInt("days", 3) else 3
        val res = WeatherTool.fetch(loc, days)
        if (!res.ok) return fail("weather", res.text)
        return ok("weather", res.text, res.summary)
    }

    // ================= 任务 =================

    private fun todoWrite(a: JSONObject): ToolResult {
        val arr = a.optJSONArray("todos")
            ?: return fail("todo_write", "todos 必须是数组，例如 [{\"content\":\"…\",\"status\":\"pending\"}]")
        val items = TodoStore.parse(arr)
        if (items.isEmpty()) return fail("todo_write", "todos 里没有有效的任务项（每项要有 content）")
        val board = fs.root.absolutePath
        TodoStore.set(board, items)
        return ok(
            "todo_write",
            "清单已更新：\n\n" + TodoStore.render(items),
            "${items.count { it.done }}/${items.size} 完成",
        )
    }

    private fun presentFile(a: JSONObject): ToolResult {
        val path = a.optString("path", "").trim()
        if (path.isBlank()) return fail("present_file", "path 不能为空")
        val f = fs.resolve(path)
        if (!f.isFile) return fail("present_file", "文件不存在：$path。先确认写成功了再交付。")
        val note = a.optString("note", "").trim()
        val rel = fs.relativeOf(f)
        val size = WorkspaceFs.humanSize(f.length())

        val bridge = deliver ?: return ok(
            "present_file",
            "已确认 $rel（$size）在工作区里。当前界面不支持交付卡片，已在聊天里说明即可。",
            "$rel · $size",
        )
        val err = bridge(rel, note)
        if (err != null) return fail("present_file", err)
        return ok("present_file", "已把 $rel（$size）作为交付物展示给用户。", "$rel · $size")
    }

    // ================= 记忆 =================

    private fun memoryAdd(a: JSONObject): ToolResult {
        val ctx = context ?: return fail("memory_add", "当前环境不支持长期记忆（缺少 Context）")
        val text = a.optString("text", "").trim()
        if (text.isBlank()) return fail("memory_add", "text 不能为空")
        val tags = a.optString("tags", "")
        val entry = AgentMemory.add(ctx, text, tags)
            ?: return fail("memory_add", "这条内容为空，没有记下")
        return ok("memory_add", "已记住：${entry.text}", "已记下")
    }

    private fun memorySearch(a: JSONObject): ToolResult {
        val ctx = context ?: return fail("memory_search", "当前环境不支持长期记忆（缺少 Context）")
        val q = a.optString("query", "").trim()
        val limit = if (a.has("limit")) a.optInt("limit", 8) else 8
        val hits = AgentMemory.search(ctx, q, limit)
        if (hits.isEmpty()) {
            return ok(
                "memory_search",
                if (q.isBlank()) "还没有记下任何事。" else "记忆里没有和「$q」相关的内容。",
                "无匹配",
            )
        }
        val body = buildString {
            append("找到 ${hits.size} 条：\n")
            hits.forEach { append(it.line()).append('\n') }
        }
        return ok("memory_search", body, "${hits.size} 条")
    }

    // ================= 辅助 =================

    /** 通配符 -> 正则 */
    private fun globToRegex(glob: String): Regex {
        val g = glob.replace('\\', '/').trim()
        val sb = StringBuilder("^")
        var i = 0
        while (i < g.length) {
            val c = g[i]
            if (c == '*') {
                val doubleStar = i + 1 < g.length && g[i + 1] == '*'
                if (doubleStar) {
                    if (i + 2 < g.length && g[i + 2] == '/') {
                        sb.append("(?:.*/)?")
                        i += 3
                    } else {
                        sb.append(".*")
                        i += 2
                    }
                } else {
                    sb.append("[^/]*")
                    i++
                }
                continue
            }
            if (c == '?') {
                sb.append("[^/]")
                i++
                continue
            }
            if (c in REGEX_META) sb.append('\\')
            sb.append(c)
            i++
        }
        sb.append('$')
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    private fun ok(name: String, output: String, summary: String) =
        ToolResult(name, true, output, summary)

    private fun fail(name: String, message: String) =
        ToolResult(name, false, message, message.take(40))

    companion object {
        /** 正则里有特殊含义的字符（glob 里要转义成字面量） */
        private val REGEX_META = charArrayOf(
            '.', '(', ')', '+', '|', '^', '$', '@', '%', '[', ']', '{', '}',
        )

        /** 明确当二进制处理的扩展名（grep 时跳过，读出来只会是乱码） */
        private val BINARY_EXT = setOf(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "svg",
            "mp3", "mp4", "wav", "amr", "m4a", "ogg",
            "zip", "7z", "rar", "gz", "tar", "xz", "apk", "aab", "jar", "dex",
            "docx", "doc", "xlsx", "xls", "pptx", "ppt", "pdf",
            "ttf", "otf", "so", "bin", "db", "sqlite",
        )
    }
}
