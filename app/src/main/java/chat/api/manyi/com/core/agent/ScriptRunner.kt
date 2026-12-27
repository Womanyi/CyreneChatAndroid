package chat.api.manyi.com.core.agent

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 脚本执行器
 *
 * ## 能做到什么、做不到什么
 *
 * Android 上**没有**完整的 shell 环境：`/system/bin/sh` 是 toybox 的阉割版，
 * 没有 bash，没有常见 GNU 工具，也没有 root。所以这里的能力是：
 *
 *  · `sh`   跑 toybox sh 支持的命令（echo / cat / ls / mkdir / rm / grep…）
 *  · `python` 只有当应用自带了 Python 运行时才可用，否则明确报错
 *
 * 不存在「一装上去什么脚本都能跑」这回事。与其假装支持，
 * 不如把真实边界说清楚 —— 模型收到「没有 python」会自己换方案，
 * 用户也不会对着一个静默失败的操作发呆。
 *
 * ## 为什么限制在工作区里
 *
 * 执行任意脚本等于把整台设备交出去。哪怕只在「完全权限」下开放，
 * 也要有基本约束：
 *  · 工作目录固定在当前工作区的 files/
 *  · 超时（默认 20 秒），防止死循环把界面拖垮
 *  · 输出截断，避免 `cat` 一个巨型文件撑爆上下文
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object ScriptRunner {

    /** 执行结果 */
    data class Result(
        val ok: Boolean,
        val stdout: String,
        val stderr: String,
        val exitCode: Int,
        val timedOut: Boolean,
    ) {
        /** 给模型看的一段文字 */
        fun describe(): String = buildString {
            if (timedOut) {
                append("执行超时，已强制结束。\n")
            }
            if (stdout.isNotBlank()) {
                append("输出：\n").append(stdout.trimEnd()).append('\n')
            }
            if (stderr.isNotBlank()) {
                append("错误输出：\n").append(stderr.trimEnd()).append('\n')
            }
            if (stdout.isBlank() && stderr.isBlank()) {
                append("（没有输出）\n")
            }
            append("退出码：").append(exitCode)
        }
    }

    /** 输出上限：超过就截断，避免把上下文撑爆 */
    private const val MAX_OUTPUT = 16 * 1024

    /** 默认超时 */
    private const val DEFAULT_TIMEOUT_MS = 20_000L

    /**
     * 在指定工作目录下执行一段脚本。
     *
     * @param script 要执行的命令（会作为 `sh -c` 的参数）
     * @param workDir 工作目录（必须是工作区内的路径）
     * @param timeoutMs 超时毫秒
     */
    fun runShell(
        script: String,
        workDir: File,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        env: Map<String, String>? = null,
    ): Result = runWith(
        command = arrayOf("/system/bin/sh", "-c", script),
        workDir = workDir,
        timeoutMs = timeoutMs,
        env = env,
    )

    /**
     * 执行 Python 脚本。
     *
     * 【13.1 改造】不再只看系统路径 —— 走 [PythonRuntime] 统一查找，
     * 那里会把「应用内置 / Termux / 系统自带」三种来源都找一遍。
     *
     * 找不到时给出**可操作的**提示，而不是干巴巴一句「没有 python」：
     * 用户看到「去装 Termux」比看到「环境不可用」有用得多。
     */
    fun runPython(
        script: String,
        workDir: File,
        context: android.content.Context? = null,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): Result {
        val py = if (context != null) {
            PythonRuntime.findBinary(context)
        } else {
            findPython()
        }

        if (py == null) {
            return Result(
                ok = false,
                stdout = "",
                stderr = "这台设备上没有找到 Python 运行时。\n\n" +
                    "Android 系统不自带 Python，本项目也没有内置（那会让安装包大 70MB 左右）。\n\n" +
                    "你可以：\n" +
                    "· 在设置 → 运行环境里点「下载 Python」，由本应用装一份\n" +
                    "· 或者自己装个 Termux，执行 `pkg install python`，" +
                    "装好后本应用会自动检测到\n" +
                    "· 简单任务也可以直接用 sh（awk / sed / bc 这些系统里都有）",
                exitCode = -1,
                timedOut = false,
            )
        }
        return runWith(
            command = arrayOf(py, "-c", script),
            workDir = workDir,
            timeoutMs = timeoutMs,
            // 应用内置的 Python 需要 LD_LIBRARY_PATH 才能找到自己的 .so，
            // 否则报 CANNOT LINK EXECUTABLE: library "libandroid-support.so"
            env = if (context != null) PythonRuntime.libEnv(context) else null,
        )
    }

    /** 找一个可用的 python 可执行文件 */
    fun findPython(): String? {
        val candidates = listOf(
            "/system/bin/python3",
            "/system/bin/python",
            "/data/local/tmp/python3",
            "/data/local/tmp/python",
        )
        return candidates.firstOrNull { File(it).canExecute() }
    }

    /**
     * 执行命令，允许很大的输出（用于下载等二进制用途）。
     *
     * 默认的 [runShell] 只保留 16KB 输出 —— 那是给模型看的，多了没意义。
     * 但拿 curl 当下载器时需要完整读回，所以单独开一个入口。
     *
     * ⚠️ 不要用它跑会刷屏的命令：几十 MB 输出会直接把内存吃光。
     */
    fun runShellBig(
        script: String,
        workDir: File,
        timeoutMs: Long,
        maxOutput: Int = 24 * 1024 * 1024,
        env: Map<String, String>? = null,
    ): Result = runWith(
        command = arrayOf("/system/bin/sh", "-c", script),
        workDir = workDir,
        timeoutMs = timeoutMs,
        maxOutput = maxOutput,
        env = env,
    )

    /** 通用执行 */
    private fun runWith(        command: Array<String>,
        workDir: File,
        timeoutMs: Long,
        /** 输出上限。默认 16KB（给模型看的）；下载类用途需要调大 */
        maxOutput: Int = MAX_OUTPUT,
        /** 额外环境变量（如 LD_LIBRARY_PATH），null 表示不设置 */
        env: Map<String, String>? = null,
    ): Result {
        if (!workDir.isDirectory) {
            return Result(false, "", "工作目录不存在：${workDir.name}", -1, false)
        }
        return runCatching {
            val pb = ProcessBuilder(*command)
                .directory(workDir)
                // 合并 stderr 会让错误混进 stdout，分不清哪句是输出哪句是报错，
                // 所以分开读。
                .redirectErrorStream(false)
            // 环境变量要在 start 之前设置
            env?.forEach { (k, v) -> pb.environment()[k] = v }
            val process = pb.start()

            // 读输出要放在独立线程：如果子进程写满管道缓冲区，
            // 而主线程在 waitFor，就会互相卡死（经典死锁）。
            val out = StringBuilder()
            val err = StringBuilder()
            val t1 = Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { r ->
                        var line = r.readLine()
                        while (line != null && out.length < maxOutput) {
                            out.append(line).append('\n')
                            line = r.readLine()
                        }
                    }
                }
            }
            val t2 = Thread {
                runCatching {
                    process.errorStream.bufferedReader().use { r ->
                        var line = r.readLine()
                        while (line != null && err.length < maxOutput) {
                            err.append(line).append('\n')
                            line = r.readLine()
                        }
                    }
                }
            }
            t1.start()
            t2.start()

            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { process.destroyForcibly() }
                t1.join(1000)
                t2.join(1000)
                return Result(
                    ok = false,
                    stdout = out.toString(),
                    stderr = err.toString(),
                    exitCode = -1,
                    timedOut = true,
                )
            }
            t1.join(2000)
            t2.join(2000)
            val code = process.exitValue()
            Result(
                ok = code == 0,
                stdout = out.toString(),
                stderr = err.toString(),
                exitCode = code,
                timedOut = false,
            )
        }.getOrElse {
            Result(false, "", "启动失败：${it.message ?: "未知错误"}", -1, false)
        }
    }
}
