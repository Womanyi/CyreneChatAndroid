package chat.api.manyi.com.core.agent

import android.util.Log
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 后台任务
 *
 * ## 为什么需要它
 *
 * 一个 `npm install` 式的长命令、一次批量转换上百个文件 ——
 * 这类操作要跑几十秒甚至几分钟。同步执行的话，整轮对话就卡在那里，
 * 用户什么都干不了，也看不出进度。
 *
 * DSH 的做法是把这类操作扔到后台，给它一个 id，
 * 主流程可以继续，需要时再回来看结果。这里对齐同样的模型。
 *
 * ## 生命周期
 *
 * ```
 *   start()  →  PENDING → RUNNING → DONE / FAILED / CANCELLED
 *                  ↑
 *              随时可 cancel()
 * ```
 *
 * 任务结束后保留一段时间（[KEEP_DONE_MS]），
 * 让模型能「回头查一下刚才那个跑完了没」—— 这对多步任务是必需的。
 * 太早清掉会导致模型问「那个任务呢」时得到「没这个任务」。
 *
 * ## 边界
 *
 * 任务跑在独立线程，但**共享同一个工作区**。所以：
 *  · 同一次对话里不要同时跑两个会写同一目录的任务
 *  · 取消用 `interrupt` + `destroyForcibly`，但外部进程可能不是立刻死
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object BackgroundTasks {

    private const val TAG = "BackgroundTasks"

    /** 已完成任务保留多久 */
    private const val KEEP_DONE_MS = 10 * 60 * 1000L

    enum class State { PENDING, RUNNING, DONE, FAILED, CANCELLED }

    /** 一个后台任务 */
    data class Task(
        val id: String,
        val label: String,
        val command: String,
        @Volatile var state: State = State.PENDING,
        /** 已产出的输出（持续追加） */
        @Volatile var output: String = "",
        @Volatile var exitCode: Int = 0,
        val startedAt: Long = System.currentTimeMillis(),
        @Volatile var finishedAt: Long = 0L,
    ) {
        val running: Boolean get() = state == State.RUNNING || state == State.PENDING
        /** 短 id：给界面和模型显示用 */
        val shortId: String get() = id.take(6)
    }

    private val tasks = ConcurrentHashMap<String, Task>()
    private val processes = ConcurrentHashMap<String, Process>()

    /**
     * 启动一个后台命令。
     *
     * @param label 人类可读的名字（如「转换 40 个文件」）
     * @param command sh 命令
     * @param workDir 工作目录
     * @return 任务对象（立刻返回，不等执行完）
     */
    fun start(label: String, command: String, workDir: java.io.File): Task {
        sweep()
        val id = UUID.randomUUID().toString()
        val task = Task(
            id = id,
            label = label.ifBlank { command.take(30) },
            command = command,
        )
        tasks[id] = task

        Thread {
            task.state = State.RUNNING
            Log.i(TAG, "任务 ${task.shortId} 开始：$command")
            runCatching {
                val pb = ProcessBuilder("/system/bin/sh", "-c", command)
                    .directory(workDir)
                    .redirectErrorStream(true)   // 后台任务不区分 stdout/stderr，合并更简单
                val proc = pb.start()
                processes[id] = proc

                // 边跑边收集输出：用户和模型都能看到进度
                val sb = StringBuilder()
                proc.inputStream.bufferedReader().use { r ->
                    var line = r.readLine()
                    while (line != null) {
                        sb.append(line).append('\n')
                        // 只保留尾部，避免刷屏的日志把内存吃光
                        if (sb.length > 64_000) sb.delete(0, sb.length - 48_000)
                        task.output = sb.toString()
                        line = r.readLine()
                    }
                }
                val code = runCatching { proc.waitFor() }.getOrDefault(-1)
                task.exitCode = code
                task.state = if (task.state == State.CANCELLED) State.CANCELLED
                else if (code == 0) State.DONE else State.FAILED
            }.onFailure { t ->
                task.output = task.output + "\n启动失败：${t.message}"
                task.state = State.FAILED
            }
            task.finishedAt = System.currentTimeMillis()
            processes.remove(id)
            Log.i(TAG, "任务 ${task.shortId} 结束：${task.state} code=${task.exitCode}")
        }.apply { isDaemon = true }.start()

        return task
    }

    /** 查一个任务的当前状态 */
    fun get(id: String): Task? = tasks[id] ?: tasks.values.firstOrNull { it.id.startsWith(id) }

    /** 所有任务（新→旧） */
    fun list(): List<Task> = tasks.values.sortedByDescending { it.startedAt }

    /** 正在跑的 */
    fun running(): List<Task> = list().filter { it.running }

    /**
     * 取消一个任务。
     *
     * 先 interrupt 再 destroyForcibly：有些 sh 子进程不理 SIGINT，
     * 温和地劝一次之后必须硬来，否则会一直挂着。
     */
    fun cancel(id: String): Boolean {
        val task = get(id) ?: return false
        task.state = State.CANCELLED
        task.finishedAt = System.currentTimeMillis()
        val p = processes[task.id]
        runCatching { p?.destroy() }
        runCatching { p?.destroyForcibly() }
        processes.remove(task.id)
        Log.i(TAG, "任务 ${task.shortId} 已取消")
        return true
    }

    /** 把任务输出抹掉（用户点了「清除」） */
    fun forget(id: String) {
        tasks.remove(id)
    }

    /** 清理太久远的已完成任务 */
    private fun sweep() {
        val now = System.currentTimeMillis()
        tasks.entries.removeIf { (_, t) ->
            !t.running && t.finishedAt > 0 && now - t.finishedAt > KEEP_DONE_MS
        }
    }

    /** 给模型看的一段摘要 */
    fun describe(t: Task, withOutput: Boolean = true): String = buildString {
        append("任务 ").append(t.shortId).append("（").append(t.label).append("）\n")
        append("状态：").append(
            when (t.state) {
                State.PENDING -> "等待中"
                State.RUNNING -> "运行中"
                State.DONE -> "已完成"
                State.FAILED -> "失败（退出码 ${t.exitCode}）"
                State.CANCELLED -> "已取消"
            }
        ).append('\n')
        append("命令：").append(t.command).append('\n')
        if (t.running) {
            append("已经跑了 ").append((System.currentTimeMillis() - t.startedAt) / 1000)
                .append(" 秒\n")
        }
        if (withOutput && t.output.isNotBlank()) {
            append("输出（尾部）：\n")
            append(t.output.takeLast(3000))
        }
    }
}
