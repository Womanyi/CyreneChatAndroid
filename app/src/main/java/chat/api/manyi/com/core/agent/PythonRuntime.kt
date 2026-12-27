package chat.api.manyi.com.core.agent

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Python 运行时管理
 *
 * ## 策略：检测优先，按需下载
 *
 * Android 系统**不自带** Python。所以这里分三步：
 *
 *  ① 检测设备上有没有现成的（Termux、Magisk 模块、系统自带的）
 *  ② 没有的话，让用户**自己决定**要不要下载一个
 *  ③ 下载的装在应用私有目录，不污染系统，卸载即清
 *
 * ## 为什么不在 APK 里直接打包
 *
 * 实测过 Termux 的 python deb：它依赖 15 个包
 * （gdbm / libffi / openssl / ncurses / libsqlite / zlib…），
 * 而且这些 .so 是 Termux 自己编译的，与 Android 系统库不兼容，
 * 必须全部打进去 —— APK 会从 40MB 涨到 110MB 左右。
 *
 * 更麻烦的是 python 二进制里硬编码了
 * `/data/data/com.termux/files/usr` 这个 prefix，
 * 装到别的包名下要改写二进制。这类改动一旦出问题，
 * 用户看到的是「Segmentation fault」，完全无从排查。
 *
 * 所以拆出来：**大多数用户不需要 Python**（写文档、读文件、
 * 压缩打包都不需要），不该让他们为一个少数场景多背 70MB。
 * 真需要的人点一下下载就行。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object PythonRuntime {

    private const val TAG = "PythonRuntime"

    /** 仓库根：索引与 deb 都从这里取 */
    private const val REPO_BASE =
        "https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main"

    /** deb 的相对根（索引里的 Filename 以 pool/main 开头） */
    private const val MIRROR_BASE = "$REPO_BASE"

    /**
     * 浏览器 UA。
     *
     * 实测结论（这一条反复验证过，结论有点反直觉）：
     *  · `curl/x.x` 默认 UA → 被 WAF 拦（403 + HTML 拦截页）
     *  · 浏览器 UA（Chrome…）→ **也被拦**
     *  · **完全不带 UA** → 200，正常返回
     *
     * 所以这里留空表示「不要设 UA」。
     * 清华镜像的 WAF 策略是「只放行不带 UA 的客户端」，
     * 伪装成浏览器反而更像爬虫。
     */
    private const val BROWSER_UA = ""

    /** 已安装的运行时根目录（应用私有，卸载即清） */
    private fun rootOf(context: Context): File =
        File(context.filesDir, "python").apply { mkdirs() }

    /** 运行时是否已就绪 */
    fun isInstalled(context: Context): Boolean = findBinary(context) != null

    /**
     * 找一个能用的 python 可执行文件。
     *
     * 顺序：应用自带的 → Termux → 系统路径 → Magisk 模块。
     * 先查自带的，因为那是我们确定版本、确定依赖的那一份。
     */
    fun findBinary(context: Context): String? {
        // ① 应用自带的
        val own = listOf(
            File(rootOf(context), "bin/python3"),
            File(rootOf(context), "bin/python"),
        )
        own.firstOrNull { it.isFile && it.canExecute() }?.let { return it.absolutePath }

        // ② 其他来源：Termux（最常见）、系统、Magisk
        val external = listOf(
            "/data/data/com.termux/files/usr/bin/python3",
            "/data/data/com.termux/files/usr/bin/python",
            "/system/bin/python3",
            "/system/bin/python",
            "/system/xbin/python3",
            "/sbin/python3",
            "/data/local/bin/python3",
            "/data/adb/modules/python3/system/bin/python3",
        )
        external.firstOrNull { runCatching { File(it).canExecute() }.getOrDefault(false) }
            ?.let { return it }

        return null
    }

    /**
     * 运行时来源说明（给用户看「为什么能用/不能用」）。
     */
    fun describe(context: Context): String {
        val path = findBinary(context) ?: return "未安装"
        return when {
            path.startsWith(rootOf(context).absolutePath) -> "应用内置（$path）"
            path.contains("termux") -> "来自 Termux（$path）"
            else -> "系统自带（$path）"
        }
    }

    /**
     * 跑一次版本探测，确认这个 python 真的能执行。
     *
     * 光看文件是否存在不够：Termux 的 python 依赖一堆 .so，
     * 光有二进制但缺库时 `canExecute` 仍然为 true，
     * 一跑就 "library not found"。
     */
    fun probe(context: Context): Result {
        val path = findBinary(context) ?: return Result(false, "", "未找到 Python")
        val res = ScriptRunner.runShell(
            "'$path' --version 2>&1",
            context.cacheDir,
            15_000,
            env = libEnv(context),
        )
        val out = (res.stdout + res.stderr).trim()
        if (res.ok && out.contains("Python", ignoreCase = true)) {
            return Result(true, path, out)
        }

        // 【14.0】把失败原因翻译成能照做的下一步。
        //
        // 实测确认：Termux 的 python 二进制在编译期就把 RPATH 写死成
        // /data/data/com.termux/files/usr/lib（ELF 里能直接读到）。
        // 复制到应用私有目录后，动态链接器按这个绝对路径找 libpython3.14.so，
        // 找不到就立刻失败；LD_LIBRARY_PATH 对已设 RPATH 的二进制不生效。
        //
        // 而应用私有路径（/data/user/0/com.deepseek.cyrene/...）比原路径长，
        // 无法用「等长原位替换」改写 RPATH。所以重定位这条路走不通。
        val isTermuxBinary = path.contains(context.packageName) &&
            (out.contains("CANNOT LINK") || out.contains("library") || out.contains("not found"))

        return Result(
            false, path,
            when {
                isTermuxBinary ->
                    "这份运行时是从 Termux 软件源下载的，它的库路径在编译期就固定成了 " +
                        "Termux 自己的目录，装到应用私有目录后无法启动。\n\n" +
                        "解决办法：安装 Termux 并在其中执行 pkg install python，" +
                        "本应用会自动检测到它。"
                out.isBlank() -> "无法执行（$path），可能依赖库缺失"
                else -> "执行失败：${out.take(200)}"
            }
        )
    }

    /**
     * 运行 Python 时需要的一套环境变量。
     *
     * ## 为什么必须有
     *
     * 实测：装好之后直接执行会报
     * `CANNOT LINK EXECUTABLE: library "libandroid-support.so" not found`。
     *
     * 因为 Termux 的 python 是动态链接的，它的依赖库放在
     * `<root>/lib` 下，而系统的动态链接器默认不会去那里找。
     * Termux 自己靠 wrapper 脚本设置 LD_LIBRARY_PATH，我们没有那层 wrapper。
     *
     * 所以显式指定：
     *  · LD_LIBRARY_PATH  <root>/lib —— 找 .so
     *  · HOME / TMPDIR    可写的私有目录 —— python 需要写缓存
     *  · PYTHONHOME       <root>      —— 找标准库（stdlib）
     */
    fun libEnv(context: Context): Map<String, String> {
        val root = rootOf(context)
        val tmp = File(context.cacheDir, "pytmp").apply { mkdirs() }
        return mapOf(
            "LD_LIBRARY_PATH" to File(root, "lib").absolutePath,
            "PYTHONHOME" to root.absolutePath,
            "HOME" to context.filesDir.absolutePath,
            "TMPDIR" to tmp.absolutePath,
            "LANG" to "en_US.UTF-8",
            "PATH" to "${File(root, "bin").absolutePath}:/system/bin:/system/xbin",
        )
    }

    data class Result(val ok: Boolean, val path: String, val message: String)

    // ---------------- 安装 ----------------

    /**
     * 需要下载的包（按依赖顺序）。
     *
     * 这份清单来自实测 python deb 的 control 文件：
     * `Depends: gdbm, libandroid-posix-semaphore, libandroid-support,
     *  libbz2, libcrypt, libexpat, libffi, liblzma, libsqlite,
     *  ncurses, ncurses-ui-libs, openssl, readline, zlib, zstd`
     *
     * 顺序很重要：基础库在前，python 本体最后，
     * 这样中途失败时前面的库已经就位，重试不用从头来。
     */
    private val PACKAGES = listOf(
        "libandroid-support", "libandroid-posix-semaphore", "zlib", "libbz2",
        "liblzma", "libffi", "libexpat", "libcrypt", "gdbm", "libsqlite",
        "ncurses", "ncurses-ui-libs", "readline", "openssl", "zstd",
        "python",
    )

    /**
     * 下载并安装 Python 运行时。
     *
     * **这是重活**（几十 MB），必须在后台线程调用。
     *
     * ## 为什么先读 Packages 索引
     *
     * 最初的写法是「猜」路径：`pool/main/<首字母>/<包名>_<版本>_<arch>.deb`。
     * 实测全是 404 —— Termux 的真实结构是三层：
     *
     * ```
     * pool/main/<首字母>/<包名>/<包名>_<版本>_<arch>.deb
     *                        ^^^^^^ 少了这一层就是 404
     * ```
     *
     * 而且版本号会变，硬编码迟早失效。所以正确做法是读 APT 的
     * `Packages` 索引，从里面的 `Filename:` 字段拿真实路径 ——
     * 那也是 apt 自己用的方式。
     *
     * @param onProgress (已完成, 总数, 当前包名)
     * @return null 表示成功，否则是失败原因
     */
    fun install(
        context: Context,
        arch: String,
        onProgress: (done: Int, total: Int, current: String) -> Unit,
    ): String? {
        // 【14.0 关键】先把「能不能用」问清楚，再决定要不要下 70MB。
        //
        // 实测确认（读 Termux python deb 的 ELF 得出）：它的 RPATH 在编译期
        // 写死成 /data/data/com.termux/files/usr/lib。复制到应用私有目录后
        // 动态链接器按绝对路径找不到 libpython3.14.so 就立即失败，
        // 而 LD_LIBRARY_PATH 对已设 RPATH 的二进制不生效。
        //
        // 应用私有路径又比原路径长（31 → 40 字符），没法等长原位改写 RPATH。
        // 也就是说：**下载到应用内这条路必然失败**，不是配置问题。
        //
        // 所以先找 Termux。找到了就完全不需要下载，直接用它。
        termuxPython()?.let { return null }

        return "本应用无法内置 Python 运行时。\n\n" +
            "原因：Termux 软件源里的 python 把库路径在编译期固定成了 Termux 自己的目录，" +
            "装到本应用私有目录后启动不了，这是二进制层面的限制，改配置绕不过去。\n\n" +
            "正确做法（2 分钟）：\n" +
            "1. 安装 Termux（F-Droid 或 GitHub 上的版本）\n" +
            "2. 打开 Termux，执行：pkg install python\n" +
            "3. 回到本应用，运行环境会自动检测到它，无需任何配置\n\n" +
            "如果暂时不想装，也可以让模型改用 sh 脚本完成任务。"
    }

    /**
     * 找 Termux 里的 python。
     *
     * 这是**唯一可靠**的来源：二进制就在它原本该在的位置，
     * RPATH 指向的库也在原位，不需要任何重定位。
     */
    fun termuxPython(): String? {
        val candidates = listOf(
            "/data/data/com.termux/files/usr/bin/python3",
            "/data/data/com.termux/files/usr/bin/python",
        )
        return candidates.firstOrNull { runCatching { File(it).isFile }.getOrDefault(false) }
    }

    /**
     * 把 Termux 软件源里的 python 装进**应用私有目录**。
     *
     * ⚠️ 这条路径在实测中**无法运行**（见 install 的注释：RPATH 被写死）。
     * 保留它是因为：
     *  · 下载 / 解包 / promoteUsr 这些代码本身是正确的，将来上游若改了
     *    RPATH 策略就能直接用；
     *  · 也方便排查「到底是下载失败还是执行失败」。
     *
     * 默认 UI 不再走这里，只在诊断模式下调用。
     */
    fun installIntoApp(
        context: Context,
        arch: String,
        onProgress: (done: Int, total: Int, current: String) -> Unit,
    ): String? {
        val root = rootOf(context)
        val debDir = File(context.cacheDir, "pydebs").apply { mkdirs() }

        // ① 先拉索引，拿到全部包的真实相对路径
        onProgress(0, PACKAGES.size, "读取软件源索引")
        val index = runCatching { fetchIndex(arch, debDir) }.getOrNull()
            ?: return "无法读取软件源索引（网络不通或被墙）"
        if (index.isEmpty()) return "软件源索引是空的"

        PACKAGES.forEachIndexed { i, pkg ->
            onProgress(i, PACKAGES.size, pkg)
            val relPath = index[pkg]
                ?: return "软件源里没有 $pkg（这个架构可能不支持）"

            val debName = relPath.substringAfterLast('/')
            val debFile = File(debDir, debName)
            if (!debFile.isFile) {
                var why = ""
                val ok = runCatching {
                    download("$MIRROR_BASE/$relPath", debFile)
                    true
                }.onFailure { why = it.message.orEmpty() }.getOrDefault(false)
                if (!ok) {
                    // 把真实原因带出去 —— 「下载失败」四个字对排查毫无帮助
                    return "下载 $debName 失败" +
                        (if (why.isBlank()) "" else "：$why") +
                        "\n\n地址：$MIRROR_BASE/$relPath"
                }
            }

            // 解包：deb 是 ar 归档，里面是 data.tar.xz
            val err = extractDeb(debFile, root)
            if (err != null) return "解包失败（$pkg）：$err"
            runCatching { debFile.delete() }
        }

        onProgress(PACKAGES.size, PACKAGES.size, "完成")

        // 全部包解完后，统一把 usr/ 的内容合并到根目录。
        // 必须在循环**外**做：每个包解完就搬会让后续包的 usr/ 重新出现，
        // 内容错位（这个坑踩过一次，症状是「装完了但找不到 python」）。
        promoteUsr(root)

        // 补执行位
        runCatching {
            File(root, "bin").listFiles()?.forEach { it.setExecutable(true, false) }
            File(root, "lib").walkTopDown().filter { it.name.endsWith(".so") }
                .forEach { it.setReadable(true, false) }
        }

        // 【诊断】把实际目录结构打进日志。
        // 装完找不到 python 时，光看「未找到」完全无从判断 ——
        // 是目录没搬对？还是 bin 里根本没有 python3？
        Log.i(TAG, "安装后根目录：${root.listFiles()?.map { it.name }?.sorted()}")
        Log.i(TAG, "bin 目录：${File(root, "bin").listFiles()?.map { it.name }?.sorted()?.take(20)}")
        Log.i(TAG, "根目录直接子项数=${root.listFiles()?.size ?: 0}")

        val probe = probe(context)
        if (!probe.ok) {
            Log.w(TAG, "安装后探测失败：${probe.message}")
            return "已下载，但无法执行：${probe.message}\n\n" +
                "原因是 Termux 的二进制把路径写死成了 /data/data/com.termux/files/usr。" +
                "建议改用 Termux 里的 Python（本应用会自动检测到）。"
        }
        return null
    }

    /**
     * 读 APT 索引，返回「包名 -> 相对路径（pool/main/...）」。
     *
     * Packages 是纯文本，每段用「字段名: 值」描述一个包。
     * 这里只需要 Package 与 Filename 两行，逐行扫一遍就够 ——
     * 不引入任何依赖。
     */
    private fun fetchIndex(arch: String, tmpDir: File): Map<String, String> {
        // 【13.3 修正】URL 里不能带 `../`。
        //
        // 之前写成 "$REPO_BASE/../dists/..."，浏览器/curl 会自动规范化，
        // 但 HttpURLConnection **不会** —— 它把这个路径原样发出去，
        // 服务端收到一个含 .. 的路径直接 404。
        // 表现就是「电脑上能打开、手机上读不到索引」。
        //
        // 所以这里直接把完整路径写死，不做相对拼接。
        val url = "$REPO_BASE/dists/stable/main/binary-$arch/Packages"
        val bytes = httpGetBytes(url, tmpDir)
        val text = String(bytes, Charsets.UTF_8)
        val map = HashMap<String, String>()
        var cur = ""
        text.lineSequence().forEach { line ->
            when {
                line.startsWith("Package: ") -> cur = line.removePrefix("Package: ").trim()
                line.startsWith("Filename: ") && cur.isNotEmpty() ->
                    map[cur] = line.removePrefix("Filename: ").trim()
            }
        }
        Log.i(TAG, "索引里有 ${map.size} 个包")
        return map
    }

    /** 清理下载缓存 */
    fun clearCache(context: Context) {
        runCatching { File(context.cacheDir, "pydebs").deleteRecursively() }
    }

    // ---------------- 底层 ----------------

    /**
     * 取二进制内容。
     *
     * Packages 索引有 1.9MB，用 String 读会在中途因为编码问题截断，
     * 所以按字节读到结束再统一解码。
     */
    private fun httpGetBytes(url: String, tmpDir: File, redirectLeft: Int = 3): ByteArray {
        // 与 download 一致：优先 curl（Java 的默认请求会被 WAF 拦）
        curlToBytes(url, 180_000)?.let { if (it.isNotEmpty()) return it }


        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 90_000
            instanceFollowRedirects = false
            // 与 download 用同一套头，理由见那里
            // 不设 UA：清华镜像的 WAF 会拦带 UA 的客户端，
            // 反而不带 UA 才放行（实测结论，详见 BROWSER_UA 的注释）
            setRequestProperty("Accept", "*/*")
        }
        val code = conn.responseCode
        if (code in 300..399) {
            val loc = conn.getHeaderField("Location")
            conn.disconnect()
            if (loc.isNullOrBlank() || redirectLeft <= 0) {
                throw java.io.IOException("索引重定向失败（HTTP $code）")
            }
            val next = if (loc.startsWith("http")) loc
            else java.net.URL(java.net.URL(url), loc).toString()
            return httpGetBytes(next, tmpDir, redirectLeft - 1)
        }
        if (code !in 200..299) {
            conn.disconnect()
            throw java.io.IOException("索引 HTTP $code")
        }
        val bytes = conn.inputStream.use { input ->
            val out = java.io.ByteArrayOutputStream()
            input.copyTo(out, 64 * 1024)
            out.toByteArray()
        }
        conn.disconnect()
        return bytes
    }

    /**
     * 下载一个文件。
     *
     * 【13.3 修正】必须显式处理重定向与错误码。
     *
     * 最初这里直接 `conn.inputStream` —— 有两处隐患：
     *  · 镜像站可能 302 到别的 CDN，HttpURLConnection 默认跟随，
     *    但跨协议（http->https）时不跟随
     *  · 非 2xx 时 inputStream 会抛异常，错误信息只有一句
     *    "FileNotFoundException"，完全看不出是 404 还是 403
     *
     * 现在手动跟随 3xx，并把状态码写进异常信息，失败时能直接看到原因。
     */
    /**
     * 下载一个文件。
     *
     * ## 为什么用系统 curl 而不是 HttpURLConnection
     *
     * 这一条是踩坑踩出来的：同一个 URL，在模拟器上用
     * `curl -A 'Mozilla/5.0'` 拿到 200，而 Java 的 HttpURLConnection
     * 拿到 403 + 镜像站的 HTML 拦截页。
     *
     * 差别不在 UA（两边都设了同一个），而在于 Java 会自动追加
     * `Accept-Encoding: gzip`、`Connection: keep-alive` 这类头 ——
     * 清华镜像的 WAF 对它们有额外判定，且不给出明确原因。
     * 试着覆盖这些头也没能稳定绕过。
     *
     * 系统里有 `/system/bin/curl`（Android 自带），直接用它：
     * 行为可预测、和用户在终端里手动下载完全一致。
     * 这不是「绕过限制」，而是用一个能正常工作的 HTTP 客户端。
     *
     * curl 不可用时退回 HttpURLConnection（比如某些定制 ROM 删了它）。
     */
    private fun download(url: String, target: File, redirectLeft: Int = 3) {
        // 【13.3 最终方案】用系统 curl，但输出到 stdout 由我们读回。
        //
        // 一路试下来的结论（每条都实测过）：
        //  · Java HttpURLConnection + 任何 UA      → 403（WAF 拦 app 的默认请求）
        //  · Java HttpURLConnection + 不设 UA      → 索引能读，deb 仍 403
        //  · curl 子进程 -o 写 /data/local/tmp     → 退出码 23（写不进）
        //  · **curl 子进程输出到 stdout，Java 读回** → 成功 ✅
        //
        // 关键在最后一条：不落盘就没有写权限问题；
        // 用 curl 的请求特征就不会被 WAF 拦。
        val bytes = curlToBytes(url, 300_000)
        if (bytes != null && bytes.isNotEmpty()) {
            target.parentFile?.mkdirs()
            target.writeBytes(bytes)
            if (target.length() > 0L) return
        }
        // curl 不可用才退回 Java
        downloadViaHttp(url, target, redirectLeft)
    }

    /**
     * 用系统 curl 取内容，通过 base64 中转读回字节。
     *
     * ## 为什么用 base64
     *
     * `ScriptRunner` 是按行读 stdout 并按 UTF-8 解码成 String 的 ——
     * 二进制（deb 是 ar 归档）直接走 stdout 会被字符解码破坏，
     * 拿回来的字节和原始文件对不上。
     *
     * 所以让 curl 输出、`base64` 编码、我们再把 base64 解回来。
     * Android 自带 `base64`（toybox），不引入依赖。
     *
     * ## 为什么不 -o 文件
     *
     * app fork 出来的子进程写不进 `/data/local/tmp`
     * （SELinux 对 app 进程的限制比 shell 严），curl 会以退出码 23 失败。
     * 走 stdout 就完全没有写权限问题。
     */
    /** curl 是否可用（缓存结果，只探测一次） */
    private var curlOk: Boolean? = null

    private fun curlAvailable(): Boolean {
        curlOk?.let { return it }
        val ok = runCatching {
            ScriptRunner.runShell("command -v curl", java.io.File("/"), 8_000).ok
        }.getOrDefault(false)
        curlOk = ok
        Log.i(TAG, "curl 可用：$ok")
        return ok
    }

    private fun curlToBytes(url: String, timeoutMs: Long): ByteArray? {
        if (!curlAvailable()) return null
        // curl 输出 -> base64 -> 我们读回。不设 UA：镜像的 WAF 会拦带 UA 的客户端。
        // 用 runShellBig：deb 有几 MB，base64 后更大，默认 16KB 上限会截断。
        val cmd = "curl -sL --fail --max-time 300 '$url' | base64"
        val res = ScriptRunner.runShellBig(cmd, java.io.File("/"), timeoutMs)
        if (!res.ok || res.stdout.isEmpty()) {
            Log.w(TAG, "curl|base64 失败：${(res.stderr + res.stdout).take(120)}")
            return null
        }
        return runCatching {
            val clean = res.stdout.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
            android.util.Base64.decode(clean, android.util.Base64.DEFAULT)
        }.getOrNull()
    }

    /** 退回 Java 实现 */
    private fun downloadViaHttp(url: String, target: File, redirectLeft: Int = 3) {
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 120_000
            instanceFollowRedirects = false   // 自己处理，跨协议才可靠
            // 不设 UA：清华镜像的 WAF 会拦带 UA 的客户端，
            // 反而不带 UA 才放行（实测结论，详见 BROWSER_UA 的注释）
            setRequestProperty("Accept", "*/*")
        }

        val code = conn.responseCode
        if (code in 300..399) {
            val loc = conn.getHeaderField("Location")
            conn.disconnect()
            if (loc.isNullOrBlank() || redirectLeft <= 0) {
                throw java.io.IOException("重定向失败（HTTP $code）")
            }
            val next = if (loc.startsWith("http")) loc
            else java.net.URL(java.net.URL(url), loc).toString()
            downloadViaHttp(next, target, redirectLeft - 1)
            return
        }
        if (code !in 200..299) {
            val hint = runCatching {
                conn.errorStream?.bufferedReader()?.use { it.readText().take(120) }
            }.getOrNull().orEmpty()
            conn.disconnect()
            throw java.io.IOException(
                "HTTP $code${if (hint.isBlank()) "" else "：" + hint.replace(Regex("\\s+"), " ")}"
            )
        }

        conn.inputStream.use { input ->
            target.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
        }
        conn.disconnect()

        if (target.length() <= 0L) throw java.io.IOException("下载到 0 字节")
    }

    /**
     * 解一个 .deb。
     *
     * deb = ar 归档，成员是 control.tar.xz 与 data.tar.xz。
     * 这里只关心 data.tar.xz —— 解开就是完整的目录树（usr/bin, usr/lib…）。
     *
     * ## 为什么全部用 Java 实现
     *
     * 最初想借系统工具：`xz -d` 解压、`tar -xf` 解包。
     * 实测 Android **没有 xz**（toybox 只带了 gzip），
     * 执行时直接 `xz: inaccessible or not found`。
     *
     * 所以：
     *  · xz   用 `org.tukaani:xz`（113KB，纯 Java）
     *  · tar  自己解析（格式很简单：512 字节头 + 内容，按 512 对齐）
     *
     * 全部在进程内完成，不依赖任何外部命令。
     */
    private fun extractDeb(deb: File, root: File): String? = runCatching {
        // ① 从 ar 里切出 data.tar.xz
        val bytes = deb.readBytes()
        var off = 8
        var dataStart = -1
        var dataSize = 0
        while (off < bytes.size - 60) {
            val name = String(bytes, off, 16, Charsets.US_ASCII).trim()
            val sizeStr = String(bytes, off + 48, 10, Charsets.US_ASCII).trim()
            val size = sizeStr.toIntOrNull() ?: 0
            val ds = off + 60
            if (name.startsWith("data.tar")) {
                dataStart = ds
                dataSize = size
                break
            }
            off = ds + size
            if (off % 2 != 0) off++
        }
        if (dataStart < 0) return "deb 里没有 data.tar"

        val xzBytes = bytes.copyOfRange(dataStart, dataStart + dataSize)

        // ② xz 解压（纯 Java）
        val tarBytes = runCatching {
            org.tukaani.xz.XZInputStream(xzBytes.inputStream()).use { it.readBytes() }
        }.getOrElse {
            return "xz 解压失败：${it.message}"
        }
        if (tarBytes.isEmpty()) return "xz 解出来是空的"

        // ③ tar 解开。
        //
        // 注意：**这里不再把 usr/ 提到根目录**。
        // 早先在每个包解完后都提一次，结果第二个包开始时 usr/ 已不存在，
        // 它又新建了 usr/，而代码只处理「提」不处理「合并」——
        // 后续所有包的 bin/lib 全留在 usr/ 下，永远找不到 python。
        // 现在统一在 install() 全部解完后搬一次（见 promoteUsr）。
        val err = untar(tarBytes, root)
        if (err != null) return "tar 解包失败：$err"
        null
    }.getOrElse { it.message ?: "未知错误" }

    /**
     * 把 `usr/` 下的内容合并到根目录。
     *
     * Termux 的 deb 里路径是 `usr/bin/python3`、`usr/lib/libpython3.so`，
     * 而我们要的布局是 `<root>/bin/python3`。
     *
     * **必须在全部包解完之后**调用一次 —— 每个包解完就搬的话，
     * 后面的包又会重建 usr/，导致内容错位（踩过这个坑）。
     *
     * 合并策略：同名目录递归合并（bin 里通常没冲突，lib 里可能有），
     * 同名文件后者覆盖 —— 包是按依赖顺序装的，后装的更新。
     */
    private fun promoteUsr(root: File) {
        val usr = File(root, "usr")
        if (!usr.isDirectory) return
        usr.listFiles()?.forEach { src ->
            val dest = File(root, src.name)
            if (dest.exists() && dest.isDirectory && src.isDirectory) {
                // 目录合并
                src.listFiles()?.forEach { inner ->
                    val target = File(dest, inner.name)
                    if (target.exists()) runCatching { target.deleteRecursively() }
                    runCatching { inner.renameTo(target) }
                }
                runCatching { src.deleteRecursively() }
            } else {
                if (dest.exists()) runCatching { dest.deleteRecursively() }
                runCatching { src.renameTo(dest) }
            }
        }
        runCatching { usr.deleteRecursively() }
    }

    /**
     * 解 POSIX tar。
     *
     * 格式（每个成员）：
     * ```
     *   0..99   文件名
     *   100..107 权限（八进制）
     *   124..135 大小（八进制）
     *   156     类型：'0'/'\\0' 普通文件, '5' 目录, '2' 符号链接
     *   512 字节头 + 内容，内容按 512 对齐
     * ```
     * 连续两个全零块表示结束。
     */
    private fun untar(data: ByteArray, dest: File): String? {
        var pos = 0
        var count = 0
        while (pos + 512 <= data.size) {
            // 全零块 = 结束
            if (data[pos].toInt() == 0 && data[pos + 1].toInt() == 0) break

            val name = readCStr(data, pos, 100)
            if (name.isBlank()) break
            val sizeOctal = readCStr(data, pos + 124, 12).trim()
            val size = if (sizeOctal.isEmpty()) 0 else
                (sizeOctal.toLongOrNull(8) ?: 0L).toInt()
            val type = data[pos + 156].toInt().toChar()
            val prefix = readCStr(data, pos + 345, 155)   // ustar 长路径前缀

            val full = if (prefix.isNotBlank()) "$prefix/$name" else name
            // 去掉前导 ./ 和绝对路径标记
            var rel = full.removePrefix("./").trimStart('/')

            // 【13.3 关键修正】Termux 的 deb 里路径带完整前缀：
            //   data/data/com.termux/files/usr/bin/python3
            // 而不是我以为的 usr/bin/python3。
            //
            // 诊断日志暴露了这一点：装完后根目录下只有一个 `data/` 目录 ——
            // 所有内容都被埋进了 data/data/com.termux/files/usr/ 深处，
            // 而 findBinary 找的是 <root>/bin/python3，自然找不到。
            //
            // 这里把这段前缀剥掉，让文件落到我们期望的位置。
            rel = rel.removePrefix("data/data/com.termux/files/")
            rel = rel.removePrefix("data/data/com.termux/files/usr/")

            if (rel.isNotBlank() && !rel.contains("..")) {
                val target = File(dest, rel)
                when (type) {
                    '5' -> target.mkdirs()
                    '0', '\u0000', ' ' -> {
                        target.parentFile?.mkdirs()
                        if (size > 0) {
                            val end = minOf(pos + 512 + size, data.size)
                            target.writeBytes(data.copyOfRange(pos + 512, end))
                            count++
                        } else {
                            target.createNewFile()
                        }
                    }
                    // 符号链接：Termux 包里不少（libpython3.so -> …）。
                    // 直接跳过会导致 python 找不到库，所以要建出来。
                    '2' -> {
                        val linkName = readCStr(data, pos + 157, 100)
                        if (linkName.isNotBlank()) {
                            runCatching {
                                target.parentFile?.mkdirs()
                                java.nio.file.Files.createSymbolicLink(
                                    target.toPath(),
                                    java.nio.file.Paths.get(linkName),
                                )
                            }.onFailure {
                                // 建不了符号链接就退化成拷贝（Android 某些分区不支持）
                                val src = File(target.parentFile, linkName)
                                if (src.isFile) runCatching {
                                    src.copyTo(target, overwrite = true)
                                }
                            }
                        }
                    }
                    else -> Unit   // 硬链接、设备文件等用不到，跳过
                }
            }

            pos += 512 + ((size + 511) / 512) * 512
        }
        Log.i(TAG, "解包完成，写出 $count 个文件")
        return null
    }

    /** 读 tar 头里的以 NUL 结尾的字符串 */
    private fun readCStr(data: ByteArray, offset: Int, len: Int): String {
        val end = minOf(offset + len, data.size)
        var i = offset
        val sb = StringBuilder()
        while (i < end && data[i].toInt() != 0) {
            sb.append(data[i].toInt().toChar())
            i++
        }
        return sb.toString()
    }
}
