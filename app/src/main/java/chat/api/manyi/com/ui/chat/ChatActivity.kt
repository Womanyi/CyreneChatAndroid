package chat.api.manyi.com.ui.chat

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.core.api.ApiClient
import chat.api.manyi.com.core.api.ErrorExplain
import chat.api.manyi.com.R
import chat.api.manyi.com.core.font.FontStore
import chat.api.manyi.com.core.voice.VoiceOutput
import chat.api.manyi.com.ui.widget.ChatStatusBar
import chat.api.manyi.com.core.md.Latex
import chat.api.manyi.com.core.model.*
import chat.api.manyi.com.core.model.Pricing
import chat.api.manyi.com.core.security.ApiKeyVault
import chat.api.manyi.com.core.store.ConversationStore
import chat.api.manyi.com.core.store.SettingsStore
import chat.api.manyi.com.core.store.BackgroundStore
import chat.api.manyi.com.core.store.FeedbackStore
import chat.api.manyi.com.core.store.ComboStore
import chat.api.manyi.com.core.store.UsageStore
import chat.api.manyi.com.ui.design.WeilianMotion
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.component.*
import chat.api.manyi.com.ui.design.dp
import chat.api.manyi.com.ui.settings.ModelPickerSheet
import chat.api.manyi.com.ui.settings.ModelSheet
import chat.api.manyi.com.ui.widget.WeilianThinkingDots
import android.app.Activity
import android.content.Intent
import android.net.Uri
import chat.api.manyi.com.core.file.FileReader
import chat.api.manyi.com.core.file.AttachmentStore
import chat.api.manyi.com.core.model.Attachment
import java.util.UUID

/**
 * 聊天页
 * - Markdown 渲染
 * - 流式输出
 * - 消息操作（复制/分享/重新生成）
 * - 多版本切换
 * - 会话内切换模型
 */
class ChatActivity : ScaledActivity() {

    companion object {
        const val EXTRA_CONVERSATION_ID = "conversation_id"

        /**
         * 草稿态（还没创建对话）时，这条新对话要落进的文件夹 id。
         *
         * 【11.1 第 3 项】新建对话要归属当前选中的文件夹。
         * 首页点＋时把当前文件夹带过来，等用户真正发出第一条消息、
         * 我们真的 create 对话时再写进去 —— 而不是先建空对话再搬家。
         */
        const val EXTRA_FOLDER_ID = "folder_id"

        private const val STATE_CONV_ID = "state_conv_id"
        private const val STATE_DRAFT = "state_draft"

        /** 申请媒体权限的请求码（13.3） */
        private const val REQ_STORAGE = 8801

        /**
         * 思考阶段的渲染节流间隔。
         *
         * 正文走 IncrementalMarkdown，每帧只重建最后一块，60ms 一次很轻松；
         * 思考块是一整块 TextView，每帧都要整段重新排版，长思考时
         * 60ms 一次会明显抢主线程 —— 用户看到的就是「思考内容连续跳动 + 卡顿」。
         * 思考阶段放宽到 120ms（约 8fps）观感依然顺，主线程压力直接减半。
         */
        /**
     * 思考阶段的渲染间隔。
     *
     * **13.3 回退：固定 60ms，与正文一致。**
     *
     * 这个值来回改过三次，记录一下经过，免得下次又绕回去：
     *  · 最初：60ms（和正文同一个节流）—— 最简单，也最流畅
     *  · 13.1：为了让 Loomy 那种「思考内容暴发」的场景不至于拖死主线程，
     *    放宽到 260ms。代价是**所有渠道的思考框都跟着变钝**，
     *    用户反馈「1~2 秒才刷一次」
     *  · 13.2~13.3：改成按实测耗时自适应（100~260ms 区间）
     *
     * 现在回到 60ms。原因是自适应那套虽然理论更优，但引入了一堆状态
     * （每帧测耗时、EMA 平滑、区间裁剪），**观测成本高、收益不明显** ——
     * 而且它解决的是「渲染太贵」，那个问题已经从根上修掉了
     * （见 IncrementalMarkdown 的增量解析与 reasoning 的增量追加），
     * 渲染本身只要 1~2ms，60ms 一帧完全扛得住。
     *
     * 简单一致比精巧更难出错。
     */
    private const val REASON_THROTTLE_MS = 60L

    /**
     * 流式期间思考块最多渲染多少字（13.1）。
     *
     * 2000 字大约是「一屏半」，够用户看清它想到哪了；
     * 再长的部分在流式期间不渲染 —— 每次赋值都会整段重排，
     * 几万字能把主线程彻底拖死（Loomy 就是这样卡住的）。
     */
    private const val STREAM_REASON_MAX_CHARS = 2000
    /**
     * 标记扫描窗口（13.3 性能优化）。
     *
     * 搜索 / 工具标记只可能出现在**正在写的那一段**里，
     * 所以每个 token 只需要看正文缓冲区的最后 512 字，
     * 而不是复制整篇正文再跑正则。
     */
    private const val TAIL_SCAN_CHARS = 512

    /**
     * 流式期间状态栏刷新间隔（13.5）。
     *
     * 原来是每 3 帧（约 180ms）重算一次，连带让上下文圆环反复起动画。
     * 状态栏的数字没必要比半秒更灵敏，降频能省掉大量无效重算与 invalidate。
     */
    private const val STATUS_UPDATE_MS = 500L

    /**
     * 流式渲染的廉价指纹（13.3）。
     *
     * 用「长度 + 末字符」判断内容有没有变，避免每帧都 toString()。
     * 长度和末字符都相同但内容不同的概率极低（那需要等长替换且末字相同），
     * 而流式输出是**纯追加**的，长度必然变 —— 所以这个指纹足够可靠。
     */
    private var lastCheapSig: String = ""

    /** 当前流式行的视图引用（用于判断缓存是否还有效） */
    private var reasonView: android.view.View? = null

    /** 缓存的思考正文 TextView，避免每帧 findViewWithTag 遍历视图树 */
    private var cachedReasonTv: TextView? = null

    /** 缓存的思考标题 TextView */
    private var cachedLabelTv: TextView? = null

    /**
     * 上一帧渲染进思考框的文本（13.3）。
     *
     * 用来做**增量追加**：这帧只把新增的那一段贴上去，
     * 而不是每次都把整段（可达 2000 字）重新塞给 TextView。
     * 整段替换 = 整段重新排版，这就是思考框变慢的主因。
     */
    private var shownReasonPrev = ""
    }

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var store: ConversationStore
    private lateinit var settings: SettingsStore
    private lateinit var vault: ApiKeyVault
    private lateinit var usage: UsageStore
    private lateinit var bgStore: BackgroundStore
    private lateinit var feedback: FeedbackStore
    private lateinit var comboStore: ComboStore

    /** 工作区存储（12.0）：文件夹即工作区，模型只能在自己那格里读写 */
    private lateinit var workspaceStore: chat.api.manyi.com.core.workspace.WorkspaceStore

    /** 径向菜单圆心的视图（输入框旁的 ＋） */
    private lateinit var attachAnchor: View
    /** 语音朗读引擎（系统 TTS，作为兜底） */
    private val speaker by lazy { VoiceOutput(this) }
    /** API 语音合成（音质更好，优先使用） */
    private val apiTts by lazy { chat.api.manyi.com.core.api.ApiTtsClient() }
    /** 当前正在朗读的消息 id，null 表示没有在朗读 */
    private var speakingMsgId: String? = null
    private val api = ApiClient()
    private val ui = Handler(Looper.getMainLooper())

    /** 当前流式请求的会话 id 与消息 id，用于防止旧请求写错会话 */
    private var streamConvId: String? = null
    private var streamMsgId: String? = null

    /**
     * 草稿态下这条新对话该落进哪个文件夹。
     *
     * 空字符串表示未分组。只有 [conversation] 还是 null 时才有意义；
     * 一旦对话真的建出来，归属就以对话自己记录的 folderId 为准了。
     */
    private var draftFolderId: String = ""

    // ---------------- 工具与工作区（12.0） ----------------

    /**
     * 当前对话所属的工作区文件系统。
     *
     * 每次真正要用时现取（`workspaceFs()`），不缓存成字段 ——
     * 用户可能在对话中途把会话移到别的文件夹，缓存住就会写到旧工作区去。
     */
    private fun workspaceId(): String {
        val c = conversation
        return c?.folderId?.takeIf { it.isNotBlank() }
            ?: draftFolderId.takeIf { it.isNotBlank() }
            ?: chat.api.manyi.com.core.workspace.WorkspaceStore.DEFAULT_ID
    }

    /** 取当前工作区的文件系统（含沙箱） */
    private fun workspaceFs(): chat.api.manyi.com.core.workspace.WorkspaceFs =
        chat.api.manyi.com.core.workspace.WorkspaceFs(
            store = workspaceStore,
            workspaceId = workspaceId(),
            // 【13.3】完全权限：放行绝对路径（但仍挡住应用私有目录与系统目录）。
            // 之前这一档是空头支票 —— UI 上写着能越出工作区，
            // 实际被硬沙箱拦住，模型一碰就报错。
            allowEscape = toolPermission().canEscapeWorkspace,
        )

    /** 当前工具权限模式 */
    private fun toolPermission(): chat.api.manyi.com.core.agent.ToolPermission =
        chat.api.manyi.com.core.agent.ToolPermission.byId(settings.toolPermission)

    /**
     * 本轮已执行的工具步骤。
     *
     * 每轮发送前清空，工具执行后逐步追加，
     * 结束后整体存进这条 AI 消息的 `toolSteps` 字段，供气泡展开查看。
     */
    /**
     * 排队等待执行的工具调用（13.9.2）。
     *
     * 模型有时会在**同一条消息里**连着输出多个 `[[TOOL: ...]]`。
     * 我们一轮只执行一个（多工具并行会让结果回灌顺序错乱），
     * 但剩下的不能直接丢掉 —— 丢掉后那些标记夹在正文中间被剥掉，
     * 前后两段文字会被缝在一起，表现为「句子断裂 + 乱码」。
     *
     * 所以先存起来，当前这个跑完后由 runToolCall 继续消费。
     */
    private val queuedToolCalls =
        mutableListOf<chat.api.manyi.com.core.agent.ToolProtocol.Call>()

    private val toolSteps = mutableListOf<chat.api.manyi.com.core.agent.AgentLoop.Step>()

    /**
     * 内联工具时间线的容器（13.9.2）。
     *
     * 它被插在 messagesHost 里、流式气泡**上方**，
     * 和正文一起滚动 —— 不再是原来贴在输入框上方的独立浮动条。
     */
    private var inlineStepsView: android.view.View? = null

    /**
     * 本轮是否已「交接给工具」。
     *
     * 和 searchTakeover 同源同理：交接后旧请求的收尾不能抢先 finishStream。
     * 两个旗分开是因为它们可能在同一条链路里先后触发。
     */
    /**
     * 本轮已用掉几次搜索（13.1）。
     *
     * 以前的做法是「搜完一次就把搜索关掉」—— 简单，但太死：
     * 用户问「对比 A 和 B 现在的价格」时，模型必须搜两次，
     * 只允许一次就只能给出半截答案。而且第二轮关掉之后，
     * 模型即便发现了新线索也开不了口。
     *
     * 现在改成「计次 + 上限」：允许连续搜，但不超过
     * [MAX_SEARCH_ROUNDS] 次，防止它陷入无限检索。
     */
    private var searchRounds = 0

    /** 单轮最多搜索次数 */
    private val MAX_SEARCH_ROUNDS = 4

    @Volatile private var toolTakeover = false

    /**
     * 工具步骤的动作条（12.0）。
     *
     * 挂在输入区上方：流式期间显示「正在做什么」，
     * 一轮结束后清空 —— 详细历史留在消息里，这里只负责「当下」。
     */
    private var toolStepsHost: LinearLayout? = null

    /**
     * 可拖动的纵向滚动条（12.3 第 10 项）。
     *
     * 内容每次重建（流式追加、消息列表刷新）后 thumb 的尺寸都会变，
     * 必须重新 sync，否则会停在旧位置、跟不上内容高度。
     */
    private var dragBar: chat.api.manyi.com.ui.design.component.DragScrollbar? = null

    // ---------------- TTS 播放控制（12.3 第 3 项）----------------

    /** 播放控制条：进度、时长、暂停、停止 */
    private var ttsBar: TtsPlayBar? = null

    /** 进度刷新 ticker（每 250ms 一次，够顺滑又不费电） */
    private val ttsTicker = object : Runnable {
        override fun run() {
            val bar = ttsBar ?: return
            val dur = apiTts.durationMs()
            val pos = apiTts.positionMs()
            val paused = apiTts.isPaused()
            val playing = apiTts.isReallyPlaying()
            if (dur > 0 || pos > 0) {
                bar.show(playing, paused, pos, dur)
            }
            // 播完了就收起来
            if (!playing && !paused && pos <= 0) {
                bar.hide()
                return
            }
            ui.postDelayed(this, 250)
        }
    }

    private fun startTtsTicker() {
        stopTtsTicker()
        ui.postDelayed(ttsTicker, 250)
    }

    private fun stopTtsTicker() {
        runCatching { ui.removeCallbacks(ttsTicker) }
    }

    /**
     * 正在执行的那个工具的名字（null = 当前没有在跑）。
     *
     * 时间线上要显示「执行中…」那一行，用户才知道程序还在动。
     * 只靠已完成的步骤列表，最后一步执行时界面是静止的。
     */
    private var runningTool: String? = null
    /** 用户是否已手动停止生成 */
    @Volatile private var streamCancelled = false
    /**
     * 【14.3】流式请求的轮次编号。
     *
     * 每次 dispatchChat（首轮、搜索第二轮、工具第二轮…）都 +1；
     * 回调对象创建时记住当时的轮次，轮次对不上就一律忽略。
     *
     * 为什么需要它 —— 这就是「调用工具就停止 / 读取文件就停止」的真根因：
     *  · 工具交接时，渠道流没有真正的取消手段，第一轮在模型写完工具标记后
     *    仍会继续收尾并回调 onDone；而工具往往几毫秒就跑完了，
     *    第二轮请求先发出、toolTakeover 也已放下 —— 旧流的 onDone
     *    就会把刚开始的第二轮直接 finishStream 掉。
     *  · 直连 API 虽然 cancel() 了，但旧线程的 onError/onDone 也可能迟到。
     * 只看「会话 id 相同」拦不住这些迟到回调，必须用轮次编号从根上丢弃它们。
     */
    @Volatile private var streamEpoch = 0
    /**
     * 【14.5】尚未闭合的工具标记在 [streamBuf] 里的起点；-1 表示当前没有在等工具标记。
     *
     * 13.3 的尾部扫描只检查最后 512 字 —— 标记一旦超过 512 字
     * （write_file 写长内容、edit_file 长 old/new_string），标记开头滑出尾部窗口后
     * `looksLikeToolCall(tail)` 永远为 false，标记写完了也检测不到。
     * 现在：第一次在尾部看到迹象时记下起点，之后只从起点开始解析，直到标记闭合或失效。
     */
    private var toolMarkerStart = -1
    /**
     * 本轮是否已「交接给被动搜索」。
     *
     * 交接后上游仍会触发 onDone，但那时不能再走 finishStream：
     * 它会清掉 streamConvId，让搜索回来的第二轮失去落点。
     */
    @Volatile private var searchTakeover = false

    /**
     * 流式输出时是否自动跟随到底部。
     *
     * 用户往上翻时就停跟（他自己在看历史），滑回底部再恢复。
     * 不使用 isNearBottom() 逐帧判断 —— 流式一帧的增量可能超过阈值，
     * 那样会「一次掉队、永久停跟」。
     */
    @Volatile private var autoFollow = true
    private var conversation: Conversation? = null

    // ---- 导出为 Markdown（清单第 27 项）----
    /** 本次导出是否为「全部对话」 */
    private var pendingExportAll = false
    /** 本次导出的单个对话 id */
    private var pendingExportConvId = ""
    /** 本次导出用的文件名 */
    private var exportFileName = "对话.md"

    /** 最近一次请求实际发送的估算 token 与省略条数（清单第 31 项） */
    private var lastSentTokens = 0
    private var lastOmittedCount = 0

    /** 重新生成时暂存的版本列表（清单第 7 项） */
    private var pendingVersions: List<MessageVersion> = emptyList()

    /** 系统「新建文档」选择器，拿到 Uri 后写内容 */
    private val createDocLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        writeMarkdownTo(uri)
    }

    /** 把 Markdown 真正写入用户选定的位置 */
    private fun writeMarkdownTo(uri: android.net.Uri) {
        background {
            val ok = runCatching {
                val text = if (pendingExportAll) {
                    val sb = StringBuilder()
                    sb.append("# 微涟对话备份\n\n")
                    sb.append("> 导出时间：")
                        .append(android.text.format.DateFormat
                            .format("yyyy-MM-dd HH:mm", System.currentTimeMillis()))
                        .append("\n\n")
                    store.list().forEachIndexed { i, s ->
                        val full = store.load(s.id) ?: return@forEachIndexed
                        if (i > 0) sb.append("\n\n<div style=\"page-break-after: always\"></div>\n\n")
                        sb.append(buildMarkdown(full))
                    }
                    sb.toString()
                } else {
                    val full = store.load(pendingExportConvId)
                    if (full == null) "" else buildMarkdown(full)
                }

                if (text.isBlank()) {
                    false
                } else {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(text.toByteArray(Charsets.UTF_8))
                        out.flush()
                        true
                    } ?: false
                }
            }.getOrDefault(false)

            runOnUiThread {
                if (ok) {
                    WeilianToast.ok(this, "已导出 $exportFileName")
                } else {
                    WeilianToast.error(this, "导出失败，请换个位置重试")
                }
            }
        }
    }
    private lateinit var messagesHost: LinearLayout
    private lateinit var scroll: ScrollView
    /** 一键回到底部按钮（清单第 16 项） */
    private lateinit var jumpToBottom: android.widget.ImageView
    private lateinit var input: EditText
    private lateinit var sendBtn: android.widget.ImageView

    /** 顶栏副标题（显示当前供应商） */
    private lateinit var subtitleView: TextView
    /** 顶栏标题 */
    private lateinit var titleView: TextView
    private lateinit var thinkingHost: FrameLayout
    private lateinit var statusBar: ChatStatusBar
    /** 底部工具行：深度思考 / 更多 / 模型名 */
    private lateinit var toolRow: LinearLayout
    /** 工具行右侧固定区域：模型名胶囊 */
    private lateinit var modelChipHost: LinearLayout
    /** 上下文状态栏是否折叠 */
    private var ctxCollapsed = false

    private var busy = false
    private var curPresetId = "deepseek"
    private var curModel = ""
    private var lastAiView: View? = null

    /**
     * 当前流式消息的增量 Markdown 渲染器。
     *
     * 它内部缓存「已经渲染成形的块」以及对应的 View，
     * 每帧只重建最后一块与尾巴。
     * 整轮流式期间必须复用同一个实例 —— 每帧 new 一个就等于回到全量重绘。
     */
    private var streamMd: chat.api.manyi.com.core.md.IncrementalMarkdown? = null

    private val REQ_PICK_IMAGE = 8001
    private val REQ_PICK_FILE = 8002
    private val REQ_TAKE_PHOTO = 8004

    /** 拍照的临时输出文件，拍完转 base64 后删除 */
    private var cameraOutput: java.io.File? = null

    /** 待发送的附件：图片存 base64，文本文件存已读内容 */
    private data class PendingItem(
        val picked: FileReader.Picked,
        val base64: String? = null,
        val text: String? = null,
    )

    private val pending = ArrayList<PendingItem>()
    private lateinit var attachStrip: LinearLayout
    private lateinit var attachScroll: android.widget.HorizontalScrollView

    /**
     * 根容器，供 onResume 重新套用背景。
     *
     * 用户从「外观」页改完聊天背景返回时，本页只是 resume 不会重建，
     * 只在 onCreate 里套一次的话背景永远停在旧值 ——
     * 这就是「聊天页背景切了没反应」的原因。
     */
    private lateinit var rootView: LinearLayout

    private val streamBuf = StringBuilder()
    private val reasonBuf = StringBuilder()
    private var streamStartAt = 0L
    private var firstTokenAt = 0L

    /**
     * 取正文缓冲区的**尾部**若干字（13.3 性能优化）。
     *
     * 为什么只需要尾部：搜索 / 工具标记都是模型**当场**写出来的
     * （`[[SEARCH: 天气]]`、`[[TOOL: write_file …]]`），
     * 它们只可能出现在正在写的那一段里，不可能在几千字之前。
     *
     * 原来每个 token 都要 `streamBuf.toString()` 复制整篇正文再跑正则，
     * 1000 个 token × 3000 字 = 300 万字的复制与扫描，
     * 而且跑在**网络接收线程**上 —— 线程被烧掉就收不到后续 token，
     * 表现就是「输出越到后面越慢，甚至像卡住了」。
     *
     * 看尾部就够，把每 token 的开销从 O(全文) 降到 O(512)。
     */
    private fun streamBufTail(): String {
        val n = streamBuf.length
        if (n <= TAIL_SCAN_CHARS) return streamBuf.toString()
        return streamBuf.substring(n - TAIL_SCAN_CHARS, n)
    }

    /**
     * 【14.5】在 [full] 里找工具标记的起点。
     *
     * 可能是完整的 `[[TOOL:` / `<tool_call`，也可能只是还没写完的前缀（如末尾的 `[[TO`）。
     * 找不到返回 -1。
     */
    private fun findToolMarkerStart(full: String): Int {
        val a = full.indexOf(chat.api.manyi.com.core.agent.ToolProtocol.MARKER_PREFIX)
        val b = full.indexOf("<tool_call", ignoreCase = true)
        return when {
            a >= 0 && b >= 0 -> minOf(a, b)
            a >= 0 -> a
            b >= 0 -> b
            else -> {
                // 还没写完的前缀：只在末尾找 `[[`（PARTIAL 规则只在末尾生效）
                val i = full.lastIndexOf("[[")
                if (i >= 0 && full.length - i <= 24 &&
                    chat.api.manyi.com.core.agent.ToolProtocol.looksLikeToolCall(full.substring(i))
                ) i else -1
            }
        }
    }

    /**
     * 【14.5】流式缓冲区里的工具调用检测（两条流式回调共用）。
     *
     * @return true = 已交接给工具，或工具标记还没写完 —— 调用方应立即 return，
     *         不要把这半截标记渲染出去。
     */
    private fun checkToolMarkerInStream(
        toolCtx: ToolCtx,
        aiMsg: ChatMessage,
        c: Conversation,
    ): Boolean {
        if (toolTakeover) return false
        val tail = streamBufTail()
        if (toolMarkerStart < 0 &&
            !chat.api.manyi.com.core.agent.ToolProtocol.looksLikeToolCall(tail)
        ) return false

        val full = streamBuf.toString()

        // 已经在等一个未闭合的标记：只从起点开始解析（长 write_file 内容也不重复扫全文）
        if (toolMarkerStart >= 0) {
            if (toolMarkerStart > full.length) {
                toolMarkerStart = -1
            } else {
                val part = full.substring(toolMarkerStart)
                if (chat.api.manyi.com.core.agent.ToolProtocol.parseAll(part).isNotEmpty()) {
                    if (detectToolCallInStream(
                            full = full, aiMsg = aiMsg, c = c,
                            cfg = toolCtx.cfg, preset = toolCtx.preset, history = toolCtx.history,
                        )
                    ) return true
                }
                if (!chat.api.manyi.com.core.agent.ToolProtocol.looksLikeToolCall(part)) {
                    // 只是普通文本里的 [[，不是工具标记了 → 复位，恢复正常渲染
                    toolMarkerStart = -1
                } else {
                    return true   // 标记还没写完：先别渲染
                }
            }
        }

        if (chat.api.manyi.com.core.agent.ToolProtocol.looksLikeToolCall(full)) {
            if (detectToolCallInStream(
                    full = full, aiMsg = aiMsg, c = c,
                    cfg = toolCtx.cfg, preset = toolCtx.preset, history = toolCtx.history,
                )
            ) return true
            // 标记未闭合：记下起点，等它写完
            if (chat.api.manyi.com.core.agent.ToolProtocol.parseAll(full).isEmpty()) {
                toolMarkerStart = findToolMarkerStart(full)
                return toolMarkerStart >= 0
            }
        }
        return false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        applyEdgeToEdge()

        store = ConversationStore(this)
        settings = SettingsStore(this)
        vault = ApiKeyVault(this)
        usage = UsageStore(this)
        bgStore = BackgroundStore(this)
        feedback = FeedbackStore(this)
        comboStore = ComboStore(this)
        workspaceStore = chat.api.manyi.com.core.workspace.WorkspaceStore(this)

        // 优先用恢复的会话 id（进程重建时 Intent 可能为空）
        val id = intent.getStringExtra(EXTRA_CONVERSATION_ID)
            ?: savedInstanceState?.getString(STATE_CONV_ID)
        conversation = if (!id.isNullOrBlank()) store.load(id) else null

        // 草稿态的目标文件夹：首页点＋时带进来，真正创建对话时才写进存储。
        // 已有对话不读这个值 —— 它自己的 folderId 才是准的。
        draftFolderId = if (conversation == null) {
            intent.getStringExtra(EXTRA_FOLDER_ID).orEmpty()
        } else {
            ""
        }

        // 模型来源优先级：
        //   ① 会话自己记录的（用户在这个对话里手动切过）→ 保持不变
        //   ② API 组合里配置的对话模型
        //   ③ 设置里当前选中的预设
        val combo = comboStore.load()
        val convPreset = conversation?.presetId.orEmpty()
        val convModel = conversation?.model.orEmpty()

        when {
            // 会话已指定：沿用
            convPreset.isNotBlank() -> {
                curPresetId = convPreset
                curModel = convModel.ifBlank { Presets.byId(curPresetId).defaultModelId }
            }
            // 组合配置了对话模型
            combo.chatPresetId.isNotBlank() -> {
                curPresetId = combo.chatPresetId
                curModel = combo.chatModel.ifBlank {
                    Presets.byId(curPresetId).defaultModelId
                }
            }
            // 跟随设置
            else -> {
                curPresetId = settings.activePresetId
                curModel = Presets.byId(curPresetId).defaultModelId
            }
        }

        buildUi()
        renderMessages()

        // 【13.0】进入聊天页后强制落到底部（最新消息）。
        //
        // renderMessages 末尾用的是「非强制」滚动：只有已经在底部附近才跟。
        // 但首次进入时内容还没测量完，scrollY 是 0，长对话就会停在最上面 ——
        // 用户点进一条聊了几十轮的会话，看到的是几天前的开场白，
        // 还得自己一路滑下来。这里补一次强制到底。
        //
        // 延迟到下一帧：此时子 View 才完成测量，scroll 高度才算得准。
        scroll.post {
            scroll.fullScroll(View.FOCUS_DOWN)
            dragBar?.sync()
        }

        // 恢复未发送的草稿
        savedInstanceState?.getString(STATE_DRAFT)?.let { input.setText(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_CONV_ID, conversation?.id)
        outState.putString(STATE_DRAFT, input.text?.toString().orEmpty())
    }

    /**
     * 回到前台时重新套用背景。
     *
     * 从「外观」页改完聊天背景回来，本页不会重建，只会 resume；
     * 只在 onCreate 里套一次的话，用户会觉得「聊天背景改了没反应」。
     */
    override fun onResume() {
        super.onResume()
        if (::rootView.isInitialized) {
            runCatching { applyChatBackground(rootView) }
            // 【14.1】用户可能在「权限中心」改了工具权限，回来时同步刷新胶囊
            runCatching { updateToolRow() }
        }
    }

    // ---------------- UI ----------------

    private fun buildUi() {
        // 外层 FrameLayout：承载主内容 + 径向附件菜单浮层
        val shell = FrameLayout(this).apply {
            setBackgroundColor(colors.background)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }
        this.rootView = root

        applyChatBackground(root)

        // ---- 顶栏：圆形返回 + 居中标题/副标题 ----
        // 容器自身单独承接状态栏 inset，避免标题被系统栏压住
        val topWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        topWrap.addView(buildTopBar())
        root.addView(topWrap)

        // ---- 消息区（含滚动条与回到底部按钮，清单第 16 项）----
        scroll = ScrollView(this).apply {
            isFillViewport = true
            // 【13.1 修复】关掉系统滚动条 —— 屏幕上会同时出现两根。
            //
            // 系统的那个只是「指示器」（能用来看位置，抓不住），
            // 下面又叠了一根可拖的 DragScrollbar，两者并排显示非常乱。
            // 而且系统那根不会跟着自绘的进度更新，用户看到的就是
            // 「一根会动、一根不动」的错觉。
            //
            // 这里只留可拖的那根：既显示位置，又能直接抓。
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        messagesHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(12))
        }
        scroll.addView(messagesHost)

        // 消息区用 FrameLayout 包一层，好把回底按钮浮在右下角
        val messageArea = FrameLayout(this)
        messageArea.addView(scroll, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // 一键回到底部：向上翻超过 1.5 屏才出现
        jumpToBottom = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_down)
            setColorFilter(colors.onPrimary)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = rippleBg(
                this@ChatActivity,
                weilianBg(colors.primary, dp(WeilianTokens.Shape.FULL.toInt()).toFloat()),
                colors.ripple
            )
            alpha = 0f
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(dp(42), dp(42)).apply {
                gravity = Gravity.END or Gravity.BOTTOM
                marginEnd = dp(16)
                bottomMargin = dp(16)
            }
            setOnClickListener {
                scroll.smoothScrollTo(0, scroll.getChildAt(0)?.height ?: 0)
                hideJumpButton()
            }
        }
        messageArea.addView(jumpToBottom)

        // ---- 可拖动的纵向滚动条（12.3 第 10 项）----
        // 系统自带的滚动条只是指示器，抓不住；长列表里想跳到中间非常难。
        // 这里叠一个能拖的轨道，按在空白处也能直接跳过去。
        //
        // 贴右边、留一点边距，宽度 14dp：够粗能抓住，又不挡内容。
        dragBar = chat.api.manyi.com.ui.design.component.DragScrollbar(scroll, dp(14))
        messageArea.addView(
            dragBar!!.view,
            FrameLayout.LayoutParams(dp(14), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                marginEnd = dp(2)
            }
        )

        // 监听滚动位置，决定按钮显隐
        scroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            // 【13.3 修复】拖动内容时滚动条必须跟着动。
            //
            // 之前 DragScrollbar 在自己的 init 里也设了
            // scroll.setOnScrollChangeListener —— 但 ScrollView 只有一个
            // 监听器槽位，这里的赋值把那个覆盖掉了。
            // 结果：拖动内容时可视位置在变，滚动条的 thumb 却纹丝不动，
            // 只有手动拖 thumb 时它才动（那条路径不经过监听器）。
            //
            // 所以在这里显式同步一次。这是唯一的监听器入口，
            // 不会再被别处覆盖。
            dragBar?.sync()

            runCatching {
                val child = scroll.getChildAt(0) ?: return@runCatching
                val maxScroll = (child.height - scroll.height).coerceAtLeast(0)
                val fromBottom = maxScroll - scrollY
                // 流式期间是否自动跟随：只要用户离开底部就停跟，
                // 重新滑回底部再恢复 —— 这样他自己往上翻时不会被打扰。
                autoFollow = fromBottom < dp(120)
                // 阈值：1.5 屏
                if (fromBottom > scroll.height * 1.5f) showJumpButton() else hideJumpButton()
            }
        }

        root.addView(messageArea, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // ---- 附件预览条 ----
        // 用横向滚动而不是纯 LinearLayout：连发五张图时预览条不该把输入框
        // 挤到屏幕外，用户要能左右翻看自己加了哪些。
        attachStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(4))
            visibility = View.GONE
        }
        attachScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(attachStrip)
        }
        root.addView(attachScroll)

        // ---- 工具动作条（12.0）----
        //
        // 【13.9.2】底部这块已废弃，工具时间线改为内联在消息流里
        // （见 renderToolSteps）。这里只保留一个占位容器，
        // 让老代码里对 toolStepsHost 的清理调用不至于 NPE。
        //
        // 为什么迁移：底部条离模型那句话隔了一整屏消息，
        // 用户看不出「这步是在哪句话之后做的」；而且和输入框、状态栏、
        // 工具行挤在一起非常拥。内联后「说了什么 → 做了什么 → 又说了什么」
        // 是一条连续的时间线。
        toolStepsHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        // 不再 addView —— 它就是死的，不占任何空间。

        // ---- TTS 播放控制条（12.3 第 3 项）----
        // 只在朗读时出现，收起时完全不占位。
        ttsBar = TtsPlayBar(this).apply {
            onToggle = {
                if (apiTts.isPaused()) apiTts.resume() else apiTts.pause()
                // 立刻刷新一次，别等 ticker 的下一拍
                ui.postDelayed(ttsTicker, 30)
            }
            onStop = {
                apiTts.stop()
                speaker.stop()
                speakingMsgId = null
                stopTtsTicker()
                ttsBar?.hide()
                renderMessages()
            }
        }
        root.addView(ttsBar?.view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            marginStart = dp(14)
            marginEnd = dp(14)
            bottomMargin = dp(4)
        })

        // ---- 思考中指示器 ----
        thinkingHost = FrameLayout(this).apply {
            setPadding(dp(16), 0, dp(16), 0)
        }
        root.addView(thinkingHost)

        // ---- 输入药丸 + 状态栏 + 工具行（从下往上三层，与截图一致）----
        val composer = buildComposer()
        root.addView(composer)
        applyBottomInset(composer)

        // 主内容入壳
        shell.addView(root, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // 径向附件菜单浮层（覆盖全屏，点击空白处收回）
        radialHost = FrameLayout(this).apply {
            visibility = View.GONE
            // 只有可见时才拦截触摸，收回后不会挡住输入框
            isClickable = false
            // 【14.2】不再铺半透明底（用户反馈的黑色蒙层）；
            // 菜单面板自己有不透明卡片底，消息文字不会被糊住
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setOnClickListener { collapseAttachMenu() }
        }
        shell.addView(radialHost, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        setContentView(shell)
        // 自定义字体：基类已在 inflate 阶段拦截，
        // 这里再补一遍代码 new 出来的控件
        applyCustomFont()
        updateToolRow()
        // 首次进入时把状态栏刷出来，否则新对话看不到上下文占用
        ctxCollapsed = false
        statusBar.setVisible(true)
        refreshStatusBar(streaming = false)
    }

    /** 径向菜单宿主（全屏浮层） */
    private var radialHost: FrameLayout? = null
    private var radialMenu: RadialAttachMenu? = null

    /** 展开 / 收起径向附件菜单 */
    private fun toggleAttachMenu() {
        val menu = radialMenu
        if (menu != null && menu.isExpanded()) {
            collapseAttachMenu()
            return
        }
        val host = radialHost ?: return

        // 先让宿主可见并完成布局，再按锚点真实位置弹出
        host.visibility = View.VISIBLE
        host.isClickable = true
        // 等宿主完成一次布局，坐标才可靠
        host.postOnAnimation {
            val m = radialMenu ?: RadialAttachMenu(
                context = this,
                colors = colors,
                anchor = attachAnchor,
                parent = host,
                onImage = { pickImage() },
                onCamera = { takePhoto() },
                onFile = { pickFile() },
            ).also { radialMenu = it }
            m.toggle()
        }
    }

    private fun collapseAttachMenu() {
        radialMenu?.collapse()
        radialHost?.isClickable = false
        radialHost?.postDelayed({
            if (radialMenu?.isExpanded() != true) radialHost?.visibility = View.GONE
        }, 200)
    }

    /**
     * 顶栏：左侧圆形返回按钮，中间标题 + 灰色副标题。
     * 版式参照 DeepSeek 官方与昔涟 3.8。
     */
    private fun buildTopBar(): View {
        val bar = FrameLayout(this).apply {
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }

        // 返回按钮（左浮）
        val back = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_arrow_back)
            setColorFilter(colors.onSurface)
            setPadding(dp(11), dp(11), dp(11), dp(11))
            background = weilianBg(colors.surfaceContainerHigh, dp(22).toFloat())
            layoutParams = FrameLayout.LayoutParams(dp(40), dp(40)).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                finish()
            }
        }
        bar.addView(back)

        // 标题 + 副标题（左对齐，紧跟返回键）
        //
        // 原来是居中：左右各留「按钮组宽度」的等宽占位。
        // 结果在窄屏 / 大字号下标题被压得很短，
        // 长标题只能截成「Chat With…」，而且和右侧按钮贴得太近。
        // 现在改成左对齐：标题从返回键右侧开始，自然利用剩余空间，
        // 右侧按钮组仍固定在右边。
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                // 返回键 40dp + 两侧各 8dp 内边距，再留 12dp 间距 = 60dp。
                // 之前只给了 10dp，标题直接压在返回键上（截图可见）。
                marginStart = dp(60)
                marginEnd = dp(8)
            }
        }

        titleView = TextView(this).apply {
            text = conversation?.title?.ifBlank { "新对话" } ?: "新对话"
            textSize = 16f
            setTextColor(colors.onSurface)
            typeface = android.graphics.Typeface.create(
                android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD
            )
            gravity = Gravity.START
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        center.addView(titleView)

        subtitleView = TextView(this).apply {
            textSize = 11.5f
            setTextColor(colors.onSurfaceVariant)
            gravity = Gravity.START
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        }
        center.addView(subtitleView)

        // 点击标题也能切换模型
        center.setOnClickListener { showModelPicker() }
        // 长按标题 = 更多菜单（思考强度 / 附件 / 工作区 / 系统提示词）。
        //
        // 【13.3】这个菜单以前挂在一个**从没被调用过**的 showMoreMenu() 上，
        // 也就是说「思考强度」「系统提示词」这些入口全是死的。
        // 现在挂到标题长按上 —— 与 DSH 的做法一致（点标题换模型，长按出菜单）。
        center.setOnLongClickListener {
            WeilianMotion.pressBounce(center)
            showMoreMenu()
            true
        }
        bar.addView(center)

        // ---- 右侧按钮组（清单第 8 / 27 项）----
        // 从右到左：新建对话（方形对话框加号）→ 改名（圆形描边）→ 工作区 → 导出
        // 三者统一为圆形描边风格，只有「新建对话」用填充色强调
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        }

        // 1) 导出（最左）：文件夹 + 上箭头
        actions.addView(circleIconButton(
            icon = R.drawable.ic_export_folder,
            filled = false,
            onClick = { showExportSheet() },
        ))

        // 2) 工作区（13.3）：快捷打开工作区。
        //
        // 以前这个入口挂在 showMoreMenu() 里 —— 而那个函数**从来没被调用过**，
        // 也就是说「打开工作区」是死代码，用户根本进不去文件浏览器。
        // 现在提到顶栏按钮组，一步可达（对齐 DSH 的工具栏入口）。
        actions.addView(circleIconButton(
            icon = R.drawable.ic_folder,
            filled = false,
            onClick = { openWorkspace() },
        ))

        // 3) 改名：圆形描边 + 笔图标
        actions.addView(circleIconButton(
            icon = R.drawable.ic_edit,
            filled = false,
            onClick = { showRenameDialog() },
        ))

        // 4) 新建对话（最右）：方形对话框中间加号，填充强调
        actions.addView(circleIconButton(
            icon = R.drawable.ic_chat_plus_square,
            filled = true,
            onClick = {
                startActivity(Intent(this@ChatActivity, ChatActivity::class.java))
                finish()
            },
        ))

        bar.addView(actions)

        // 标题左对齐后不再需要「左右等宽占位」的居中计算。
        // 但右侧按钮组必须盖在标题之上，避免长标题延伸进按钮区被遮住。
        actions.post {
            runCatching {
                // 给标题让出按钮组宽度：width = 总宽 - 左侧返回键占位 - 右侧按钮组
                val lp = center.layoutParams as FrameLayout.LayoutParams
                val available = bar.width - actions.width - lp.marginStart - dp(8)
                lp.width = if (available > dp(80)) available else dp(80)
                center.layoutParams = lp
                actions.bringToFront()
            }
        }
        return bar
    }

    /**
     * 圆形图标按钮（清单第 8 项）。
     *
     * 统一造型：40dp 圆形，圆角走 Shape.FULL。
     *  · filled = true  → primary 填充 + onPrimary 图标（用于绘图强调）
     *  · filled = false → 透明底 + 1dp outlineVariant 描边 + onSurfaceVariant 图标
     */
    private fun circleIconButton(
        icon: Int,
        filled: Boolean,
        onClick: () -> Unit,
    ): View {
        val size = dp(40)
        return android.widget.ImageView(this).apply {
            setImageResource(icon)
            setColorFilter(if (filled) colors.onPrimary else colors.onSurfaceVariant)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = if (filled) {
                rippleBg(
                    this@ChatActivity,
                    weilianBg(colors.primary, dp(WeilianTokens.Shape.FULL.toInt()).toFloat()),
                    colors.ripple
                )
            } else {
                rippleBg(
                    this@ChatActivity,
                    weilianBg(
                        colors.surface,
                        dp(WeilianTokens.Shape.FULL.toInt()).toFloat(),
                        dp(1).toFloat(),
                        colors.outlineVariant
                    ),
                    colors.ripple
                )
            }
            layoutParams = LinearLayout.LayoutParams(size, size)
                .apply { marginStart = dp(8) }
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                onClick()
            }
        }
    }

    /** 重命名当前对话 */
    private fun showRenameDialog() {
        val conv = conversation ?: return
        val input = weilianEditText(this, colors, "对话标题").apply {
            setText(conv.title)
            setSelection(text.length)
        }
        WeilianSheetDialog.showDialog(
            activity = this,
            title = "重命名对话",
            contentCustom = input,
            confirmText = "保存",
            onConfirm = {
                val name = input.text.toString().trim()
                if (name.isBlank()) {
                    WeilianToast.warn(this, "标题不能为空")
                } else {
                    titleView.text = name
                    store.rename(conv.id, name)
                    conversation = store.load(conv.id) ?: conversation
                }
            },
        )
    }

    /**
     * 导出当前对话为 Markdown（清单第 27 项）。
     *
     * 两种范围：
     *  · 当前这段对话 → 单个 .md
     *  · 全部对话     → 合并成一个 .md（带分隔）
     */
    private fun showExportSheet() {
        val conv = conversation
        WeilianSheetDialog.showSheet(
            activity = this,
            title = "导出为 Markdown",
            items = listOf(
                WeilianSheetDialog.Item(
                    title = "导出当前对话",
                    subtitle = conv?.title?.ifBlank { "新对话" } ?: "（无对话）",
                    icon = R.drawable.ic_file_generic,
                    onClick = { exportConversation(conv) },
                ),
                WeilianSheetDialog.Item(
                    title = "导出全部对话",
                    subtitle = "合并为一个 .md 文件",
                    icon = R.drawable.ic_folder,
                    onClick = { exportAllConversations() },
                ),
            ),
        )
    }

    /** 写单个对话为一个 md 文件 */
    private fun exportConversation(conv: chat.api.manyi.com.core.model.Conversation?) {
        if (conv == null) {
            WeilianToast.warn(this, "当前没有可导出的对话")
            return
        }
        pendingExportAll = false
        pendingExportConvId = conv.id
        exportFileName = markdownFileName(conv.title)
        launchCreateDoc(exportFileName)
    }

    /** 写全部对话为一个 md 文件 */
    private fun exportAllConversations() {
        val all = store.list()
        if (all.isEmpty()) {
            WeilianToast.warn(this, "还没有任何对话")
            return
        }
        pendingExportAll = true
        exportFileName = markdownFileName(
            "微涟对话备份_" + android.text.format.DateFormat
                .format("yyyyMMdd", System.currentTimeMillis()).toString()
        )
        launchCreateDoc(exportFileName)
    }

    private fun launchCreateDoc(fileName: String) {
        runCatching {
            createDocLauncher.launch(fileName)
        }.onFailure {
            WeilianToast.error(this, "无法打开保存面板")
        }
    }

    /** 把对话拼成 Markdown 原文 */
    private fun buildMarkdown(conv: chat.api.manyi.com.core.model.Conversation): String {
        val sb = StringBuilder()
        sb.append("# ").append(conv.title.ifBlank { "未命名对话" }).append("\n\n")
        val time = android.text.format.DateFormat
            .format("yyyy-MM-dd HH:mm", conv.createdAt).toString()
        sb.append("> 模型：").append(conv.model.ifBlank { "未记录" })
            .append(" · 创建：").append(time)
            .append(" · 消息数：").append(conv.messages.size).append("\n\n")

        conv.messages.forEach { m ->
            if (m.role == "system") return@forEach
            sb.append(if (m.isUser) "## 用户\n\n" else "## 助手\n\n")
            // 保留 Markdown 原文，不转义
            sb.append(m.content.trim()).append("\n\n")
            if (!m.isUser) {
                // 附注用量，方便对账
                val parts = ArrayList<String>()
                if (m.promptTokens > 0) parts.add("prompt ${m.promptTokens}")
                if (m.completionTokens > 0) parts.add("completion ${m.completionTokens}")
                if (parts.isNotEmpty()) {
                    sb.append("<sub>").append(parts.joinToString(" · ")).append("</sub>\n\n")
                }
            }
            sb.append("---\n\n")
        }
        return sb.toString()
    }

    /** 文件名合法化：去掉路径分隔符等非法字符 */
    private fun markdownFileName(raw: String): String {
        val safe = raw.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_").trim()
        val name = safe.ifBlank { "对话" }.take(60)
        return "$name.md"
    }

    /** 应用顶部状态栏内边距，避免内容被遮挡 */
    private fun applyTopInset(view: View) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M) return
        val basePadTop = view.paddingTop
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val sys = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars()
            )
            v.setPadding(v.paddingLeft, basePadTop + sys.top, v.paddingRight, v.paddingBottom)
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(view)
    }

    /** 应用底部导航栏内边距 */
    /**
     * 底部内边距：同时处理系统栏与软键盘。
     *
     * EdgeToEdge 下 adjustResize 不生效，必须自行监听 ime() inset，
     * 否则键盘弹出会盖住输入框。
     */
    private fun applyBottomInset(view: View) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M) return
        val basePadBottom = view.paddingBottom
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars()
            )
            val ime = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.ime()
            )
            // 取键盘与导航栏中较大的那个，避免叠加
            val bottom = maxOf(bars.bottom, ime.bottom)
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, basePadBottom + bottom)
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(view)
    }

    /** 输入框占位文字，跟随当前供应商 */
    private fun inputHint(): String {
        val name = runCatching { Presets.byId(curPresetId).name }.getOrNull()
        return if (name.isNullOrBlank()) "发消息…" else "给 $name 发消息…"
    }

    /**
     * 底栏输入区，自上而下：
     *  1. 输入药丸（输入框 + ＋ + ⌄）
     *  2. 状态栏（tok/s · 费用 · token · 缓存 · 圆环）
     *  3. 工具行（深度思考 · ≡ · 模型名）
     */
    private fun buildComposer(): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(2), 0, dp(6))
        }

        // ---------- 1. 输入药丸 ----------
        // 与工具行统一的「毛玻璃」观感：半透明底色 + 细描边。
        // 原来是不透明的 surfaceContainerHigh，在壁纸上是一条很重的大色块，
        // 和下面的毛玻璃工具行放在一起显得割裂。
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            background = weilianBg(
                colors.surfaceContainerHigh.alpha(0.72f),
                dp(24).toFloat(),
                dp(1).toFloat(),
                colors.outlineVariant.alpha(0.4f)
            )
            setPadding(dp(6), dp(4), dp(6), dp(4))
            elevation = dp(2).toFloat()
        }

        // ＋ 附件（点击弹出径向十字菜单）
        val plus = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_add)
            setColorFilter(colors.onSurfaceVariant)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = weilianBg(0, dp(18).toFloat())
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(40)).apply {
                gravity = Gravity.BOTTOM
            }
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                toggleAttachMenu()
            }
        }
        pill.addView(plus)
        // 作为径向菜单的圆心参照
        attachAnchor = plus

        input = weilianEditText(this, colors, inputHint(), multiline = true).apply {
            background = null
            setPadding(dp(4), dp(9), dp(4), dp(9))
            minLines = 1
            minHeight = dp(40)
            maxLines = 5
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    refreshSendButton()
                }
            })
        }
        pill.addView(input)

        // 复制按键已移除：输入框右侧只保留发送键。
        // 依据用户 6.2 反馈——那个按键挤占了输入区宽度，且
        // 需要复制刚打的字时直接用系统长按选择更顺手。
        sendBtn = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_send_plane)
            setColorFilter(colors.onPrimary)
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = weilianBg(colors.primary, dp(20).toFloat())
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                gravity = Gravity.BOTTOM
            }
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                if (busy) stopGeneration() else onSend()
            }
        }
        pill.addView(sendBtn)

        wrap.addView(pill, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(12)
            marginEnd = dp(12)
        })

        // ---------- 2. 状态栏 ----------
        statusBar = ChatStatusBar(this, colors)
        statusBar.onShowDetail = { showContextDetail() }
        wrap.addView(statusBar.view)

        // ---------- 3. 工具行 ----------
        // 整排做成一个圆角「毛玻璃」胶囊：
        //  · 有壁纸时不再是一条生硬的实色横条压在图上
        //  · 半透明 + 圆角，视觉上像浮在壁纸上的一层薄雾
        val toolBarWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(5), dp(10), dp(5))
            // 圆角 + 半透明底色 + 细描边，模拟磨砂玻璃
            background = weilianBg(
                colors.background.alpha(0.62f),
                dp(WeilianTokens.Shape.LG.toInt()).toFloat(),
                dp(1).toFloat(),
                colors.outlineVariant.alpha(0.35f)
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(12)
                marginEnd = dp(12)
                bottomMargin = dp(6)
            }
            elevation = dp(2).toFloat()
        }

        toolRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val toolScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            // 不抢焦点，避免影响输入框
            isFocusable = false
            isFocusableInTouchMode = false
            addView(toolRow)
            // 占满整行：模型名也放进这个横滑区域里，
            // 滑到末端就能看到它（用户要求模型名跟着一起滑）
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        toolBarWrap.addView(toolScroll)

        // 模型名胶囊：现在跟开关组一起放在 toolRow 末尾，
        // 参与横向滑动，不再单独固定在右侧。
        modelChipHost = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        wrap.addView(toolBarWrap)

        return wrap
    }

    /**
     * 工具行：深度思考 + 联网搜索 + ≡ 更多 + 模型名。
     * 联网开关做成简笔画地球图标 + 文字，与深度思考同款胶囊。
     */
    private fun updateToolRow() {
        if (!::toolRow.isInitialized) return

        // 只移除开关胶囊，保留模型名容器 ——
        // modelChipHost 是常驻的，整行 removeAllViews 会把它也摘掉，
        // 之后再 addView 会因为已有 parent 而抛异常/失效。
        val keep = if (::modelChipHost.isInitialized) modelChipHost else null
        for (i in toolRow.childCount - 1 downTo 0) {
            val c = toolRow.getChildAt(i)
            if (c !== keep) toolRow.removeViewAt(i)
        }

        val preset = Presets.byId(curPresetId)
        // 模型名统一走 ModelNaming：渠道 id 如 sn-sensenova-6-8-flash
        // 直接摆出来既难读也难记，这里换成 SenseNova-6.8-Flash
        val alias = chat.api.manyi.com.core.auth.ModelNaming.resolve(
            modelId = curModel,
            presetId = curPresetId,
            alias = settings.loadAliases()[curModel].orEmpty(),
        )

        // 深度思考开关
        if (preset.thinkingStyle != ThinkingStyle.NONE) {
            toolRow.addView(iconChip(
                iconRes = 0,
                label = "深度思考 " + if (settings.thinkingEnabled) "开" else "关",
                active = settings.thinkingEnabled,
            ) {
                settings.thinkingEnabled = !settings.thinkingEnabled
                updateToolRow()
            })
        }

        // 联网搜索开关：常驻显示。
        //
        // 之前这里写了 `if (preset.webTool)`，于是凡是没有标记 webTool 的
        // 供应商（Ollama / 文心 / MiniMax / 自定义…）在聊天页完全没有联网入口，
        // 而用户在组合里配了搜索供应商时，联网其实是可用的 ——
        // 表现就是「有的模型有联网开关、有的没有」。
        // 现在一律显示，是否真的能搜由请求侧决定（组合 / 跨厂商搜索都支持）。
        toolRow.addView(iconChip(
            iconRes = R.drawable.ic_globe,
            label = "联网搜索",
            active = settings.webSearchEnabled,
        ) {
            settings.webSearchEnabled = !settings.webSearchEnabled
            updateToolRow()
        })

        // 工具权限（12.0）：紧跟在联网搜索后面。
        //
        // 为什么放在这里而不是设置页深处：它决定「模型能不能动你的文件」，
        // 是每一轮都可能需要调整的东西。埋进三级菜单等于默认用户永远不改，
        // 那模型就永远只能聊天 —— 这个功能就废了。
        toolRow.addView(iconChip(
            iconRes = R.drawable.ic_folder,
            label = "权限 ${toolPermission().label}",
            active = toolPermission() != chat.api.manyi.com.core.agent.ToolPermission.READ_ONLY,
        ) {
            showPermissionSheet()
        })

        // 上下文开关（第 5 条：折叠开关放在模型名左边）
        toolRow.addView(iconChip(
            iconRes = 0,
            label = if (ctxCollapsed) "上下文 关" else "上下文 开",
            active = !ctxCollapsed,
        ) {
            ctxCollapsed = !ctxCollapsed
            statusBar.setVisible(!ctxCollapsed)
            updateToolRow()
        })

        // 「≡ 更多」按钮已按需求移除：
        // 工具行只留 深度思考 / 联网搜索 / 上下文 三个开关，
        // 多余的入口反而让底部拥挤、也和整体风格不统一。

        // 模型名：放进 toolRow 末尾，跟开关一起横向滑动。
        // 这样长模型名不再挤压开关区，也不会被固定在右侧截断。
        if (::modelChipHost.isInitialized) {
            modelChipHost.removeAllViews()
            // maxWidth 用 0 表示不限：交给换行前的自然宽度，
            // 之前限宽会把 deepseek-flash 截成 deepseek-flask，
            // 看起来像模型名写错
            modelChipHost.addView(iconChip(label = alias, active = false, maxWidthDp = 0) {
                showModelSheet()
            })
        }
        // 把模型名容器挂到横滑区末尾（首次调用时挂载，之后只换内容）
        if (::toolRow.isInitialized && ::modelChipHost.isInitialized &&
            modelChipHost.parent == null
        ) {
            toolRow.addView(modelChipHost)
        } else if (::toolRow.isInitialized && ::modelChipHost.isInitialized) {
            // 已经在里面了：挪到最后，保证顺序始终是「开关… → 模型名」
            toolRow.removeView(modelChipHost)
            toolRow.addView(modelChipHost)
        }

        // 顶栏副标题同步
        if (::subtitleView.isInitialized) {
            subtitleView.text = preset.name
            // 切换供应商后占位文字也要跟着变
            if (::input.isInitialized) input.hint = inputHint()
        }
        if (::titleView.isInitialized) {
            titleView.text = conversation?.title?.ifBlank { "新对话" } ?: "新对话"
        }
    }

    /**
     * 工具行胶囊。
     * @param iconRes 左侧图标，0 表示不显示
     * @param fixedWidthDp 固定宽度（≡ 这种单字符按钮用）
     * @param maxWidthDp 最大宽度（模型名限制）
     */
    private fun iconChip(
        label: String,
        active: Boolean,
        iconRes: Int = 0,
        fixedWidthDp: Int = 0,
        maxWidthDp: Int = 0,
        onClick: (View) -> Unit,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            // 底色：
            //  · 激活态用 primary 实色 + onPrimary 文字（浅色下 primaryContainer 太淡，
            //    文字压上去几乎看不见，实测就是发虚）
            //  · 未激活用 surface 实色 + 1dp 描边，比同色系的容器色更容易分辨
            background = if (active) {
                weilianBg(colors.primary, dp(16).toFloat())
            } else {
                weilianBg(
                    colors.surface,
                    dp(16).toFloat(),
                    dp(1).toFloat(),
                    colors.outlineVariant
                )
            }
            setPadding(dp(12), dp(7), dp(16), dp(7))
            val lp = if (fixedWidthDp > 0) {
                LinearLayout.LayoutParams(dp(fixedWidthDp), dp(32))
            } else {
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)
                )
            }
            lp.marginEnd = dp(6)
            layoutParams = lp
            setOnClickListener { v ->
                // 先回调再播放动画：
                // pressBounce 会给视图挂 AnimatorSet，
                // 若此时整行被重建，动画仍在操作旧对象，看起来像「点了没反应」
                onClick(v)
            }
        }

        if (iconRes != 0) {
            row.addView(android.widget.ImageView(this).apply {
                setImageResource(iconRes)
                setColorFilter(if (active) colors.onPrimary else colors.onSurface)
                layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply {
                    marginEnd = dp(5)
                }
            })
        }

        row.addView(TextView(this).apply {
            text = label
            textSize = 12f
            maxLines = 1
            // 只有设了 maxWidthDp 的（模型名）才允许省略，
            // 并且留足宽度以免 "deepseek-flash" 被截成 "deepseek-flask"
            if (maxWidthDp > 0) {
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(maxWidthDp)
            }
            setTextColor(if (active) colors.onPrimary else colors.onSurface)
        })

        return row
    }

    /** 打开「模型 + 思考强度」合并抽屉 */
    private fun showModelSheet() {
        if (busy) { toast("生成中，请稍候"); return }
        val sheet = ModelSheet(this, colors, settings, curPresetId, curModel) { pid, mid ->
            val previous = curPresetId
            curPresetId = pid
            curModel = mid
            conversation?.let { store.save(it.copy(presetId = pid, model = mid)) }
            cachedMsgCount = -1
            updateToolRow()
            refreshStatusBar(streaming = false)
            // 【13.1】切到 Loomy 时提一句它偏慢。
            //
            // 实测同一段提问，MiniMax 十几秒出结果，Loomy 能思考三四分钟
            // 才吐第一个字。这不是客户端的问题（超时给到 300 秒），
            // 是它服务端推理链路的特性 —— 但用户不知道，只会觉得「卡死了」。
            //
            // 与其让人对着转圈的点点等半天，不如提前说清，
            // 并把最有效的缓解手段（关深度思考）直接讲出来。
            if (pid == "loomy" && pid != previous) {
                WeilianToast.show(
                    this,
                    "Loomy 的响应通常比别的渠道慢（思考阶段可能好几分钟）。" +
                        "想快一点可以在下方关掉「深度思考」。"
                )
            }
        }
        sheet.onEffortChanged = { updateToolRow() }
        sheet.show()
    }

    /** 更多菜单：联网、思考强度、表情、清空 */
    private fun showMoreMenu() {
        val preset = Presets.byId(curPresetId)
        val items = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()

        if (preset.webTool) {
            items.add(if (settings.webSearchEnabled) "联网搜索 · 已开" else "联网搜索 · 已关")
            actions.add {
                settings.webSearchEnabled = !settings.webSearchEnabled
                updateToolRow()
            }
        }
        if (preset.thinkingStyle != ThinkingStyle.NONE) {
            items.add(toolEffortLabel())
            actions.add {
                cycleEffort()
                updateToolRow()
            }
        }
        items.add("附件与文件")
        actions.add { toggleAttachMenu() }

        // 【12.1】快捷打开工作区：模型写的文件都在这里，随时能看能管
        items.add("打开工作区")
        actions.add { openWorkspace() }

        items.add("系统提示词")
        actions.add {
            startActivity(
                Intent(this, chat.api.manyi.com.ui.settings.PromptActivity::class.java)
            )
        }

        WeilianSheetDialog.showSheet(
            this,
            items = items.mapIndexed { which, label ->
                WeilianSheetDialog.Item(title = label) {
                    actions.getOrNull(which)?.invoke()
                }
            },
        )
    }

    /**
     * 打开当前会话所属的工作区（12.1）。
     *
     * 对齐 DSH 的「快捷打开工作区」：模型写了什么，点一下就看得见。
     * 不用先回主页、再点文件夹 —— 那个路径太绕，
     * 而「它在哪写了文件」是聊天过程中随时会冒出来的问题。
     */
    private fun openWorkspace() {
        val id = workspaceId()
        startActivity(Intent(this, WorkspaceActivity::class.java).apply {
            putExtra(WorkspaceActivity.EXTRA_WORKSPACE_ID, id)
            putExtra(WorkspaceActivity.EXTRA_TITLE, workspaceTitle(id))
        })
    }

    /** 工作区标题：优先用文件夹名，未分组就叫「未分组工作区」 */
    private fun workspaceTitle(id: String): String {
        if (id == chat.api.manyi.com.core.workspace.WorkspaceStore.DEFAULT_ID) {
            return "未分组工作区"
        }
        val name = runCatching {
            chat.api.manyi.com.core.store.FolderStore(this).list()
                .firstOrNull { it.id == id }?.name
        }.getOrNull()
        return name?.takeIf { it.isNotBlank() } ?: "工作区"
    }

    /** 根据输入内容切换发送按钮的可见性 */
    private fun refreshSendButton() {
        if (!::sendBtn.isInitialized) return
        val hasText = input.text?.isNotEmpty() == true
        sendBtn.visibility = if (hasText || busy) View.VISIBLE else View.VISIBLE
    }

    private fun toolEffortLabel(): String {
        val preset = Presets.byId(curPresetId)
        if (preset.thinkingStyle == ThinkingStyle.NONE) return "思考·无"
        if (!settings.thinkingEnabled) return "思考·关"
        val e = resolveEffortFor(preset)
        return "思考强度 · " + when {
            e == "low" -> "低"
            e == "medium" -> "中"
            e == "high" -> "高"
            e == "xhigh" -> "很高"
            e == "max" -> "极高"
            e == "default" -> "默认"
            e == "light" -> "轻"
            e == "extra_high" -> "极高"
            // MiniMax 这类 Anthropic 协议的档位本身就是 token 数
            // （1024 / 4096 / 16384 / 32768），直接显示更好懂
            e.toIntOrNull() != null -> {
                val k = e.toInt() / 1024
                "预算 ${k}K"
            }
            else -> "开"
        }
    }

    /** 循环切换思考强度 */
    private fun cycleEffort() {
        val preset = Presets.byId(curPresetId)
        if (preset.thinkingStyle == ThinkingStyle.NONE) {
            toast("当前模型不支持思考模式")
            return
        }
        if (!settings.thinkingEnabled) {
            settings.thinkingEnabled = true
            return
        }
        val values = preset.effortValues.ifEmpty { listOf("low", "high", "max") }
        // 用校正后的当前值定位，避免全局值属于别的模型时
        // indexOf 返回 -1 直接把滑块跳到第一档
        val cur = resolveEffortFor(preset).ifBlank { values.last() }
        val idx = values.indexOf(cur).let { if (it < 0) values.lastIndex else it }
        val next = values[(idx + 1) % values.size]
        settings.thinkingEffort = next
    }

    private fun showModelPicker() {
        if (busy) { toast("生成中，请稍候"); return }
        ModelPickerSheet(this, colors, settings, curPresetId, curModel) { pid, mid ->
            curPresetId = pid
            curModel = mid
            conversation?.let { store.save(it.copy(presetId = pid, model = mid)) }
            // 切换模型后窗口大小变了，重置统计缓存并刷新状态栏
            cachedMsgCount = -1
            updateToolRow()
            refreshStatusBar(streaming = false)
        }.show()
    }


    // ---------------- 附件 ----------------

    private fun showAttachMenu() {
        if (busy) { toast("生成中，请稍候"); return }
        val items = arrayOf("选择图片", "选择文件")
        WeilianSheetDialog.showSheet(
            this,
            items = items.mapIndexed { which, label ->
                WeilianSheetDialog.Item(title = label) {
                    when (which) {
                        0 -> pickImage()
                        1 -> pickFile()
                    }
                }
            },
        )
    }

    private fun pickImage() {
        val i = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            // 【14.2】支持多选：多选结果在 data.clipData，单选在 data.data
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(Intent.createChooser(i, "选择图片"), REQ_PICK_IMAGE)
    }

    /**
     * 拍照。
     *
     * 用 FileProvider 提供输出 Uri：Android 7.0+ 直接传 file:// 会抛
     * FileUriExposedException，必须走 content:// 才安全。
     * 拍完的临时文件在 onActivityResult 里读成 base64 后立即删除。
     */
    private fun takePhoto() {
        runCatching {
            val dir = java.io.File(cacheDir, "camera").apply { mkdirs() }
            val out = java.io.File(dir, "shot_${System.currentTimeMillis()}.jpg")
            cameraOutput = out

            val uri = androidx.core.content.FileProvider.getUriForFile(
                this,
                "$packageName.fileprovider",
                out
            )
            val i = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                // 【14.6】部分 OEM 相机通过 ClipData 检查 Uri 授权，不补会写不进文件
                clipData = android.content.ClipData.newRawUri("photo", uri)
            }
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_TAKE_PHOTO)
        }.onFailure {
            cameraOutput = null
            toast("无法启动相机：${it.message}")
        }
    }

    private fun pickFile() {
        val i = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "*/*"
            // 【14.2】文件同样支持多选
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(Intent.createChooser(i, "选择文件"), REQ_PICK_FILE)
    }

    @Deprecated("兼容 API 25+")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        // ---- 拍照：结果在文件里，data 通常为 null，要单独判断 ----
        if (requestCode == REQ_TAKE_PHOTO) {
            val f = cameraOutput
            cameraOutput = null
            if (resultCode != Activity.RESULT_OK) {
                f?.delete()
                return
            }
            // 【14.6】兜底：部分 OEM 相机不写 EXTRA_OUTPUT，只在 data 里给缩略图。
            // 文件不存在或为空时，尝试从 data 的 extras["data"] / data.data 取图。
            if (f == null || !f.exists() || f.length() <= 0L) {
                f?.delete()
                val bmp = runCatching {
                    @Suppress("DEPRECATION")
                    (data?.extras?.get("data") as? android.graphics.Bitmap)
                        ?: if (data?.data != null) {
                            contentResolver.openInputStream(data.data!!)?.use { ins ->
                                android.graphics.BitmapFactory.decodeStream(ins)
                            }
                        } else null
                }.getOrNull()
                if (bmp != null) {
                    val out = java.io.ByteArrayOutputStream()
                    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
                    bmp.recycle()
                    val b64 = android.util.Base64.encodeToString(
                        out.toByteArray(), android.util.Base64.NO_WRAP
                    )
                    val picked = FileReader.Picked(
                        uri = Uri.parse("content://camera/thumbnail"),
                        name = "photo_${System.currentTimeMillis()}.jpg",
                        mime = "image/jpeg",
                        sizeBytes = out.size().toLong(),
                        isImage = true,
                    )
                    pending.add(PendingItem(picked, base64 = b64))
                    refreshAttachStrip()
                } else {
                    toast("没有拍到照片，请重试")
                }
                return
            }
            val uri = android.net.Uri.fromFile(f)
            // 【14.6 修复拍照无预览/无法加入】拍照结果在文件里（file://），
            // 不能交给 FileReader.describe 走 ContentResolver.query ——
            // 那对 file:// 拿不到 OpenableColumns，name 回落 "file"、
            // mime 回落 application/octet-stream、isImage=false，
            // 于是预览条按「文件胶囊」画、consumeAttachments 又只认 isImage，
            // 照片被静默丢弃。这里直接按文件构造 Picked。
            val picked = FileReader.Picked(
                uri = uri,
                name = f.name,
                mime = "image/jpeg",
                sizeBytes = f.length(),
                isImage = true,
            )
            if (f.length() <= 0L) {
                f.delete()
                toast("没有拍到照片，请重试")
                return
            }
            toast("正在处理照片…")
            background {
                val b64 = FileReader.imageToBase64(this, uri)
                f.delete()
                ui.post {
                    if (b64 == null) {
                        toast("照片读取失败（可能过大或格式不支持）")
                    } else {
                        pending.add(PendingItem(picked, base64 = b64))
                        refreshAttachStrip()
                    }
                }
            }
            return
        }

        if (resultCode != Activity.RESULT_OK) return
        if (requestCode != REQ_PICK_IMAGE && requestCode != REQ_PICK_FILE) return

        // 【14.2】支持多选：多选时系统把结果放在 data.clipData，
        // 单选时在 data.data。两条来源都收，统一交给 handlePickedUris。
        val uris = ArrayList<Uri>()
        data?.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { uris.add(it) }
            }
        }
        if (uris.isEmpty()) data?.data?.let { uris.add(it) }
        handlePickedUris(uris)
    }

    /** 文本 / 文档类附件扩展名（14.2：文档解析器支持的 Office / PDF 也能从文件选择器直接选） */
    private val TEXT_ATTACH_EXTS = setOf(
        "md", "json", "csv", "log", "xml", "kt", "java", "py", "js", "ts",
        "txt", "html", "htm", "yaml", "yml", "ini", "conf", "sh", "c", "cpp", "h",
        "docx", "doc", "xlsx", "xls", "pptx", "ppt", "pdf",
    )

    private fun isTextAttachment(picked: FileReader.Picked): Boolean {
        if (picked.mime.startsWith("text/")) return true
        val ext = picked.name.substringAfterLast('.', "").lowercase()
        return ext in TEXT_ATTACH_EXTS
    }

    /**
     * 【14.2】统一处理选回来的一个或多个 Uri。
     *
     * 逐项按类型分流：
     *  · 图片 → 后台压缩成 base64 → pending
     *  · 文本 / 文档 → 后台读取内容 → pending（读不到就提示，不塞空附件）
     *  · 其他 → 提示不支持，不假装能发
     *
     * 全部在后台线程处理，完成后一次性刷新预览条。
     */
    private fun handlePickedUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        toast(if (uris.size > 1) "正在处理 ${uris.size} 项…" else "正在处理…")

        background {
            val ready = ArrayList<PendingItem>()
            var imageFail = 0
            var readFail = 0
            var unsupported = 0

            uris.forEach { uri ->
                val picked = FileReader.describe(this, uri)
                if (picked == null) {
                    readFail++
                    return@forEach
                }
                val ext = picked.name.substringAfterLast('.', "").lowercase()
                val isImage = picked.isImage || picked.mime.startsWith("image/")
                when {
                    isImage -> {
                        if (!FileReader.isSupportedImage(picked.mime) &&
                            ext !in setOf("jpg", "jpeg", "png", "gif", "webp")
                        ) {
                            unsupported++
                        } else {
                            val b64 = FileReader.imageToBase64(this, uri)
                            if (b64.isNullOrBlank()) imageFail++
                            else ready.add(PendingItem(picked, base64 = b64))
                        }
                    }
                    isTextAttachment(picked) -> {
                        val txt = FileReader.readText(this, uri)
                        if (txt.isNullOrBlank()) readFail++
                        else ready.add(PendingItem(picked, text = txt))
                    }
                    else -> unsupported++
                }
            }

            ui.post {
                if (ready.isNotEmpty()) {
                    pending.addAll(ready)
                    refreshAttachStrip()
                }
                val notes = ArrayList<String>()
                if (imageFail > 0) notes.add("$imageFail 张图片读取失败（可能过大）")
                if (readFail > 0) notes.add("$readFail 个文件读取失败（内容为空或编码无法识别）")
                if (unsupported > 0) notes.add("$unsupported 个文件类型暂不支持")
                if (notes.isNotEmpty()) {
                    toast(notes.joinToString("；"))
                } else if (ready.size > 1) {
                    toast("已添加 ${ready.size} 个附件")
                }
            }
        }
    }

    /** 简易后台执行器（避免在主线程做文件 IO） */
    private val bgPool = java.util.concurrent.Executors.newFixedThreadPool(2)
    private fun background(block: () -> Unit) {
        bgPool.execute { runCatching { block() } }
    }

    /**
     * 刷新发送框上方的附件预览条。
     *
     * 图片给**真实缩略图**（不只是文件名）—— 清单第 4 项要的就是
     * 「发之前能看见自己选了什么」。用户常一次挑好几张相似的图，
     * 只靠名字根本分不出来。
     */
    private fun refreshAttachStrip() {
        attachStrip.removeAllViews()
        val visible = pending.isNotEmpty()
        attachStrip.visibility = if (visible) View.VISIBLE else View.GONE
        if (::attachScroll.isInitialized) {
            attachScroll.visibility = if (visible) View.VISIBLE else View.GONE
        }

        pending.forEachIndexed { idx, item ->
            val picked = item.picked

            // ---- 图片：缩略图卡片 ----
            if (picked.isImage && !item.base64.isNullOrBlank()) {
                val box = FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply {
                        marginEnd = dp(8)
                    }
                    background = weilianBg(colors.surfaceContainerHigh, dp(12).toFloat())
                    clipToOutline = true
                }

                val img = android.widget.ImageView(this).apply {
                    scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                runCatching {
                    val bytes = android.util.Base64.decode(
                        item.base64, android.util.Base64.DEFAULT
                    )
                    val bmp = android.graphics.BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.size
                    )
                    if (bmp != null) img.setImageBitmap(bmp)
                    else img.setImageResource(R.drawable.ic_image)
                }.onFailure { img.setImageResource(R.drawable.ic_image) }
                box.addView(img)

                // 删除键：压在缩略图右上角
                box.addView(android.widget.ImageView(this).apply {
                    setImageResource(R.drawable.ic_close)
                    setColorFilter(colors.onPrimary)
                    background = weilianBg(
                        0x99000000.toInt(),
                        dp(9).toFloat()
                    )
                    setPadding(dp(2), dp(2), dp(2), dp(2))
                    layoutParams = FrameLayout.LayoutParams(dp(18), dp(18)).apply {
                        gravity = Gravity.TOP or Gravity.END
                        topMargin = dp(2)
                        marginEnd = dp(2)
                    }
                    setOnClickListener {
                        pending.removeAt(idx)
                        refreshAttachStrip()
                    }
                })

                attachStrip.addView(box)
                return@forEachIndexed
            }

            // ---- 文件 / 无 base64 的图片：保留胶囊标签 ----
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = weilianBg(colors.surfaceContainerHigh, dp(10).toFloat())
                setPadding(dp(10), dp(6), dp(6), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dp(36)
                ).apply { marginEnd = dp(8) }
            }
            chip.addView(android.widget.ImageView(this).apply {
                setImageResource(if (picked.isImage) R.drawable.ic_image else R.drawable.ic_file)
                setColorFilter(colors.onSurfaceVariant)
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(4) }
            })
            chip.addView(TextView(this).apply {
                text = picked.name.take(14)
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurface)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            chip.addView(android.widget.ImageView(this).apply {
                setImageResource(R.drawable.ic_close)
                setColorFilter(colors.error)
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginStart = dp(6) }
                setOnClickListener {
                    pending.removeAt(idx)
                    refreshAttachStrip()
                }
            })
            attachStrip.addView(chip)
        }
    }

    /**
     * 把 pending 转成 Attachment 列表。
     *
     * 图片的 base64 必须落盘（AttachmentStore），会话 JSON 只记文件名：
     * 直接写进 JSON 会让会话文件暴涨，而之前正是因为没持久化，
     * 历史消息读回来后图片内容为空，导致「图片发不出去」。
     */
    private fun consumeAttachments(): Pair<List<Attachment>, String> {
        val atts = ArrayList<Attachment>()
        val extraText = StringBuilder()
        for (item in pending) {
            val picked = item.picked
            if (picked.isImage && item.base64 != null) {
                val fid = AttachmentStore.save(this, item.base64) ?: ""
                atts.add(Attachment(
                    kind = "image", name = picked.name, mime = picked.mime,
                    bytes = picked.sizeBytes, fileId = fid,
                ))
            } else if (item.text != null) {
                extraText.append("\n\n--- 文件：${picked.name} ---\n").append(item.text)
                atts.add(Attachment(
                    kind = "file", name = picked.name, mime = picked.mime,
                    bytes = picked.sizeBytes,
                ))
            } else {
                atts.add(Attachment(
                    kind = "file", name = picked.name, mime = picked.mime,
                    bytes = picked.sizeBytes,
                ))
            }
        }
        pending.clear()
        refreshAttachStrip()
        return atts to extraText.toString()
    }

    // ---------------- 渲染 ----------------

    private fun bubbleBuilder() = MessageBubbleBuilder(
        context = this,
        colors = colors,
        fontSize = settings.fontSize.toFloat(),
        onRegenerate = { m -> regenerate(m) },
        onSwitchVersion = { m, idx -> switchVersion(m, idx) },
        onSpeak = { text -> toggleSpeak(text) },
        isSpeaking = { _ -> speakingMsgId != null },
        feedback = feedback,
        // 用量抽屉底部要显示上下文占用，这两个数只有本页知道
        ctxTokensProvider = {
            conversation?.messages?.sumOf {
                it.promptTokens + it.completionTokens
            } ?: 0
        },
        ctxWindowProvider = {
            runCatching { Presets.contextWindowOf(curPresetId, curModel) }
                .getOrDefault(128_000)
                .let { if (it > 0) it else 128_000 }
        },
    )

    /** 供气泡构建器在赞/踩切换后重建列表 */
    fun refreshMessages() {
        renderMessages()
    }

    /**
     * 切换朗读：同一时间只朗读一条消息。
     * 再次点击同一条（或任意一条时正在朗读）会停止。
     *
     * 优先用 API 语音合成（音质更好），失败自动回落系统 TTS。
     */
    private fun toggleSpeak(text: String) {
        // 正在播放（不论哪种引擎）→ 停止
        if (apiTts.isPlaying() || speaker.isSpeaking()) {
            apiTts.stop()
            speaker.stop()
            speakingMsgId = null
            renderMessages()
            return
        }

        speakingMsgId = "speaking"
        renderMessages()

        // ① 尝试 API 语音合成
        val combo = runCatching { comboStore.load() }.getOrNull()
        if (combo?.hasTtsOverride == true) {
            val preset = Presets.byId(combo.ttsPresetId)
            val cfg = buildTtsConfig(combo)
            if (cfg.apiKey.isNotBlank() || preset.id == "ollama") {
                android.util.Log.i(
                    "CyreneTts",
                    "走 API 合成：preset=${preset.id} model=${cfg.model} " +
                        "voice=${combo.ttsVoice} keyLen=${cfg.apiKey.length}"
                )
                // 【14.6】先显示「正在转换…」：长文本分段合成，首段完成前界面不能静止
                runOnUiThread {
                    ttsBar?.showConverting(0, 0)
                    startTtsTicker()
                }
                apiTts.onConverting = { done, total ->
                    runOnUiThread {
                        if (speakingMsgId != null && done < total) {
                            ttsBar?.showConverting(done, total)
                        }
                    }
                }
                apiTts.onStateChange = { playing ->
                    if (!playing) {
                        speakingMsgId = null
                        stopTtsTicker()
                        ttsBar?.hide()
                        runOnUiThread { renderMessages() }
                    } else {
                        // 开始播了：显示控制条并启动进度刷新
                        runOnUiThread {
                            ttsBar?.show(
                                playing = true,
                                paused = false,
                                posMs = apiTts.positionMs(),
                                durMs = apiTts.durationMs(),
                            )
                            startTtsTicker()
                        }
                    }
                }
                apiTts.speak(
                    cfg = cfg,
                    preset = preset,
                    text = stripForSpeech(text),
                    voice = combo.ttsVoice,
                    speed = combo.ttsSpeed,
                    cacheDir = java.io.File(cacheDir, "tts"),
                    onError = { reason ->
                        android.util.Log.w("CyreneTts", "API 合成失败，回落系统 TTS：$reason")
                        // 合成失败 → 回落系统 TTS
                        runOnUiThread {
                            apiTts.onConverting = null
                            ttsBar?.hide()
                            stopTtsTicker()
                            fallbackSystemTts(text)
                        }
                    },
                )
                return
            }
            android.util.Log.i(
                "CyreneTts",
                "配置了 TTS 组合但拿不到 key（preset=${preset.id}），回落系统 TTS"
            )
        } else {
            android.util.Log.i("CyreneTts", "没有配置 TTS 组合，直接走系统 TTS")
        }

        // ② 没有配置组合，直接用系统 TTS
        fallbackSystemTts(text)
    }

    /**
     * 跳到系统的「文字转语音」设置页。
     *
     * 各 ROM 的 Action 不一样：原生是 TTS_SETTINGS，
     * 部分国产 ROM 只认「应用详情」那条路。所以按优先级逐个试，
     * 全都打不开才退回本应用的设置页 —— 至少不会点了没反应。
     */
    private fun openSystemTtsSettings() {
        val candidates = listOf(
            Intent("com.android.settings.TTS_SETTINGS"),
            Intent(android.provider.Settings.ACTION_SETTINGS),
        )
        for (it in candidates) {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val ok = runCatching { startActivity(it); true }.getOrDefault(false)
            if (ok) return
        }
        toast("这台设备没有开放的语音设置入口，请到「系统设置 → 无障碍」里找文字转语音")
    }

    /** 回落系统 TTS */
    private fun fallbackSystemTts(text: String) {
        if (!speaker.isAvailable()) speaker.init()
        // 【14.6】系统 TTS 同样分段排队，先显示「正在转换…」
        runOnUiThread {
            ttsBar?.showConverting(0, 0)
            startTtsTicker()
        }
        speaker.onStateChange = { playing ->
            if (!playing) {
                speakingMsgId = null
                stopTtsTicker()
                runOnUiThread {
                    ttsBar?.hide()
                    renderMessages()
                }
            }
        }
        // 引擎缺失 / 语言包没下 / 合成出错，都要说清楚是哪种。
        // 以前这里静默吞掉，用户只看到「点了没反应」。
        speaker.onError = { reason ->
            runOnUiThread {
                speakingMsgId = null
                stopTtsTicker()
                ttsBar?.hide()
                renderMessages()
                // 【11.1】光告诉用户「去装个语音引擎」还不够 ——
                // 得真的把他送到那个设置页，否则多数人找不到入口。
                WeilianSheetDialog.showSheet(
                    activity = this,
                    title = "语音朗读不可用",
                    items = listOf(
                        WeilianSheetDialog.Item(
                            title = "打开系统语音设置",
                            subtitle = "安装或启用一个语音引擎后再试",
                            icon = R.drawable.ic_settings_gear,
                            onClick = { openSystemTtsSettings() },
                        ),
                        WeilianSheetDialog.Item(
                            title = "知道了",
                            icon = R.drawable.ic_close,
                            onClick = { },
                        ),
                    ),
                )
                android.util.Log.w("CyreneTts", "系统 TTS 失败：$reason")
            }
        }
        speaker.speak(text)
        speakingMsgId = "speaking"
        renderMessages()
    }

    /** 构造 TTS 用的供应商配置 */
    private fun buildTtsConfig(combo: chat.api.manyi.com.core.model.ApiCombo): ProviderConfig {
        val preset = Presets.byId(combo.ttsPresetId)
        val profile = settings.loadProfiles().firstOrNull {
            it.presetId == combo.ttsPresetId || it.id == combo.ttsPresetId
        }
        val baseUrl = profile?.baseUrl?.ifBlank { preset.baseUrl } ?: preset.baseUrl
        val keyRef = profile?.apiKeyRef ?: "key_${combo.ttsPresetId}"
        val apiKey = vault.get(keyRef).ifBlank { vault.get("key_${combo.ttsPresetId}") }
        return ProviderConfig(
            presetId = combo.ttsPresetId,
            baseUrl = baseUrl,
            apiKey = apiKey,
            model = combo.ttsModel.ifBlank { preset.defaultModelId },
        )
    }

    /** 朗读前去掉 Markdown，避免把符号读出来 */
    private fun stripForSpeech(raw: String): String {
        var s = raw
        s = s.replace(Regex("\\[表情:[^\\]]*\\]"), "")
        s = s.replace(Regex("```[\\s\\S]*?```"), " 代码块 ")
        s = s.replace(Regex("`([^`]*)`"), "$1")

        // 公式要转成可朗读的人话，而不是逐字念反斜杠。
        // 顺序很关键：先处理 $$...$$（块级），再处理 $...$（行内），
        // 否则块级公式会被行内规则切碎。
        s = s.replace(Regex("\\$\\$([\\s\\S]*?)\\$\\$")) { m ->
            " " + Latex.toText(m.groupValues[1]) + " "
        }
        s = s.replace(Regex("\\$([^$\\n]+)\\$")) { m ->
            " " + Latex.toText(m.groupValues[1]) + " "
        }
        // \[ ... \] 与 \( ... \) 两种标准定界符
        s = s.replace(Regex("\\\\\\[([\\s\\S]*?)\\\\\\]")) { m ->
            " " + Latex.toText(m.groupValues[1]) + " "
        }
        s = s.replace(Regex("\\\\\\(([\\s\\S]*?)\\\\\\)")) { m ->
            " " + Latex.toText(m.groupValues[1]) + " "
        }

        s = s.replace(Regex("!\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
        s = s.replace(Regex("\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
        s = s.replace(Regex("(?m)^#{1,6}\\s*"), "")
        s = s.replace(Regex("\\*\\*([^*]*)\\*\\*"), "$1")
        s = s.replace(Regex("\\*([^*]*)\\*"), "$1")
        s = s.replace("|", " ")
        s = s.replace(Regex("[ \\t]+"), " ")
        return s.trim()
    }

    private fun renderMessages(animateLast: Boolean = false) {
        messagesHost.removeAllViews()
        val c = conversation ?: return
        if (c.messages.isEmpty()) {
            messagesHost.addView(weilianEmpty(
                this, colors, "◌", "开始一段对话", "输入内容，或点击上方切换模型",
                illustration = R.drawable.il_cyrene_flower
            ))
            return
        }
        val builder = bubbleBuilder()
        val shown = c.messages.filter { it.role != "system" }
        // 这条会话属于哪个工作区：交付文件卡片凭它拼真实路径才能打开
        val convWorkspace = c.folderId.takeIf { it.isNotBlank() }
            ?: chat.api.manyi.com.core.workspace.WorkspaceStore.DEFAULT_ID
        // 整页重建后行内结构指纹必然过时，清掉
        streamRowSig = ""
        shown.forEachIndexed { idx, m ->
            // 传上一条的时间，气泡构建器据此决定是否插时间标签
            val prevTime = if (idx > 0) shown[idx - 1].createdAt else 0L
            val v = builder.build(m, prevTime = prevTime, workspaceId = convWorkspace)
            messagesHost.addView(v)
            // 只让新增的最后一条做入场动画，历史消息不动
            if (animateLast && idx == shown.lastIndex) {
                WeilianMotion.enterUp(v)
            }
        }
        // 整页重建后最后一条的视图换了，记下新引用，流式原位更新才接得上
        lastAiView = if (messagesHost.childCount > 0) {
            messagesHost.getChildAt(messagesHost.childCount - 1)
        } else {
            null
        }
        scrollToBottom()
        // 内容高度变了，滚动条的 thumb 要重新量一次
        dragBar?.sync()
    }

    /** 回到顶部按钮显隐：带淡入淡出 + 轻微位移 */
    private fun showJumpButton() {
        if (!::jumpToBottom.isInitialized) return
        if (jumpToBottom.visibility == View.VISIBLE) return
        jumpToBottom.visibility = View.VISIBLE
        jumpToBottom.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(WeilianTokens.Motion.FAST.toLong())
            .setInterpolator(WeilianTokens.Motion.ease(this))
            .start()
    }

    private fun hideJumpButton() {
        if (!::jumpToBottom.isInitialized) return
        if (jumpToBottom.visibility != View.VISIBLE) return
        jumpToBottom.animate()
            .alpha(0f)
            .translationY(dp(12).toFloat())
            .setDuration(WeilianTokens.Motion.FAST.toLong())
            .setInterpolator(WeilianTokens.Motion.ease(this))
            .withEndAction {
                if (::jumpToBottom.isInitialized && jumpToBottom.alpha == 0f) {
                    jumpToBottom.visibility = View.GONE
                }
            }
            .start()
    }

    /** 用户是否在底部附近（自动跟随流式输出） */
    private fun isNearBottom(): Boolean {
        val child = scroll.getChildAt(0) ?: return true
        val maxScroll = (child.height - scroll.height).coerceAtLeast(0)
        return maxScroll - scroll.scrollY < dp(120)
    }

    /**
     * 滚动到底部。
     * @param force true 时无论用户位置都滚到底（发消息/切换会话用）
     */
    private fun scrollToBottom(force: Boolean = false) {
        ui.post {
            if (force || isNearBottom()) {
                scroll.fullScroll(View.FOCUS_DOWN)
                // 已经在底部，回底按钮就该收起来
                hideJumpButton()
            }
        }
    }

    // ---------------- 发送 / 重新生成 ----------------

    /** 压缩上下文时保留的最近消息条数 */
    private val KEEP_RECENT = 6

    /**
     * 斜杠命令分发（12.3 第 8 项）。
     *
     * 目前只有 `/compress`。之后加别的命令（`/clear`、`/export`…）
     * 直接在这里加分支，不用再动 onSend。
     */
    private fun handleSlashCommand(raw: String) {
        val cmd = raw.substringBefore(' ').lowercase()
        when (cmd) {
            "/compress", "/compact" -> compressContext()
            "/help" -> WeilianSheetDialog.showDialog(
                this,
                title = "可用命令",
                message = "/compress  压缩上下文，把早期对话总结成一段摘要\n" +
                    "/help      显示这条帮助",
                confirmText = "知道了",
                cancelText = "",
            )
            else -> WeilianToast.warn(this, "不认识的命令：$cmd，试试 /help")
        }
    }

    /**
     * 手动压缩上下文。
     *
     * ## 为什么不直接删旧消息
     *
     * 删了就真没了 —— 用户回头问「刚才那个结论怎么来的」，模型答不上来。
     * 所以做法是**把早期消息折叠成一段摘要**：保留信息，丢掉冗余。
     *
     * ## 摘要从哪来
     *
     * 让当前模型自己总结（一次普通请求，不渲染到界面）。
     * 这样不必引入额外模型，也不会有「摘要模型和对话模型风格不一致」的毛病。
     *
     * ## 保留策略
     *
     * 最近 [KEEP_RECENT] 条原样留着 —— 那是当前对话的「现场」，
     * 压掉会让模型立刻失去上下文。更早的才折叠。
     */
    private fun compressContext() {
        val c = conversation
        if (c == null) {
            WeilianToast.warn(this, "还没有对话可以压缩")
            return
        }
        val msgs = c.messages.filter { it.role != "system" }
        if (msgs.size <= KEEP_RECENT + 2) {
            WeilianToast.show(this, "对话还很短，不需要压缩")
            return
        }

        val beforeTokens = msgs.sumOf {
            chat.api.manyi.com.core.model.ContextBudget.estimateTokens(it.content)
        }

        WeilianSheetDialog.showDialog(
            this,
            title = "压缩上下文？",
            message = "当前 ${msgs.size} 条消息，约 $beforeTokens tokens。\n\n" +
                "会把最早的 ${msgs.size - KEEP_RECENT} 条总结成一段摘要，" +
                "最近 $KEEP_RECENT 条原样保留。\n\n" +
                "摘要由当前模型生成，需要一次额外请求。",
            confirmText = "开始压缩",
            cancelText = "取消",
            onConfirm = { runCompress(c, msgs, beforeTokens) },
        )
    }

    /** 真正执行压缩 */
    private fun runCompress(
        c: chat.api.manyi.com.core.model.Conversation,
        msgs: List<ChatMessage>,
        beforeTokens: Int,
    ) {
        val head = msgs.dropLast(KEEP_RECENT)
        val tail = msgs.takeLast(KEEP_RECENT)
        if (head.isEmpty()) return

        setBusy(true)
        showSearchStatus("正在压缩上下文…")

        val transcript = buildString {
            head.forEach { m ->
                append(if (m.isUser) "用户" else "助手").append("：")
                append(m.content.take(1200)).append("\n\n")
            }
        }

        val sys = "你是对话摘要器。把下面的对话压缩成一段简洁摘要，" +
            "保留关键事实、结论、用户偏好和未完成的事项；删掉寒暄和重复内容。" +
            "直接用中文写摘要，不要加标题或前后缀。"

        val cfg = buildConfig()
        val preset = Presets.byId(curPresetId)

        Thread {
            val buf = StringBuilder()
            val latch = java.util.concurrent.CountDownLatch(1)
            var failed = ""

            runCatching {
                api.streamChat(
                    cfg = cfg.copy(webSearch = false, maxTokens = 2048),
                    preset = preset,
                    messages = listOf(
                        ChatMessage(id = "compress", role = "user", content = transcript)
                    ),
                    systemPrompt = sys,
                    searchPreset = null,
                    cb = object : chat.api.manyi.com.core.api.ApiClient.StreamCallback {
                        override fun onContentDelta(delta: String) {
                            buf.append(delta)
                        }
                        // 摘要不需要思考过程，但接口要求实现，留空即可
                        override fun onReasoningDelta(delta: String) = Unit
                        override fun onUsage(prompt: Int, completion: Int, cached: Int) = Unit
                        override fun onDone() {
                            latch.countDown()
                        }
                        override fun onError(message: String, cause: Throwable?) {
                            failed = message
                            latch.countDown()
                        }
                    },
                )
            }.onFailure {
                failed = it.message ?: "压缩失败"
                latch.countDown()
            }

            latch.await(90, java.util.concurrent.TimeUnit.SECONDS)

            ui.post {
                setBusy(false)
                thinkingHost.removeAllViews()

                val summary = buf.toString().trim()
                if (summary.isBlank()) {
                    WeilianToast.warn(
                        this,
                        if (failed.isNotBlank()) "压缩失败：${failed.take(50)}"
                        else "模型没有返回摘要"
                    )
                    return@post
                }

                // 摘要用 assistant 角色放在最前，并标上【前情摘要】，
                // 让模型分得清「这是压缩过的前情」而不是它真的说过这句话。
                val summaryMsg = ChatMessage(
                    id = java.util.UUID.randomUUID().toString(),
                    role = "assistant",
                    content = "【前情摘要】\n$summary",
                    createdAt = head.firstOrNull()?.createdAt ?: System.currentTimeMillis(),
                    presetId = curPresetId,
                    model = curModel,
                )

                val rebuilt = listOf(summaryMsg) + tail
                store.save(c.copy(messages = rebuilt, updatedAt = System.currentTimeMillis()))
                conversation = store.load(c.id)
                renderMessages()

                val afterTokens = rebuilt.sumOf {
                    chat.api.manyi.com.core.model.ContextBudget.estimateTokens(it.content)
                }
                val saved = (beforeTokens - afterTokens).coerceAtLeast(0)
                WeilianToast.ok(
                    this,
                    "已压缩：${head.size} 条 → 1 段摘要，省了约 $saved tokens"
                )
            }
        }.start()
    }

    private fun onSend() {
        if (busy) return
        val text = input.text?.toString()?.trim().orEmpty()
        if (text.isEmpty() && pending.isEmpty()) return

        // 【12.3 第 8 项】斜杠命令：/compress 手动压缩上下文。
        //
        // 为什么不交给模型自己判断：上下文快满时，模型往往还在慢悠悠地答，
        // 等它意识到要压缩已经来不及了（下一轮就被裁掉了）。
        // 手动命令让用户随时能「清一次内存」，而且立刻看到压缩了多少。
        if (text.startsWith("/")) {
            input.setText("")
            handleSlashCommand(text)
            return
        }

        input.setText("")

        if (conversation == null) {
            // 【11.1 第 3/4 项】真正的创建点只有这里 ——
            // 用户确实要发消息了才建，空对话不会留下。
            // 同时把首页带过来的文件夹写进去，新对话直接落在当前文件夹里。
            val created = store.create(curPresetId, curModel, text.take(20))
            if (draftFolderId.isNotBlank()) {
                // moveToFolder 是就地改写存储，返回 Unit；
                // 内存里的对象也要同步 folderId，否则本次渲染仍显示未分组。
                store.moveToFolder(created.id, draftFolderId)
                conversation = created.copy(folderId = draftFolderId)
            } else {
                conversation = created
            }
        }
        val c = conversation ?: return

        val (atts, extraText) = consumeAttachments()
        val userMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            role = "user",
            content = text + extraText,
            attachments = atts,
            createdAt = System.currentTimeMillis(),
            presetId = curPresetId,
            model = curModel,
        )
        conversation = store.appendMessage(c.id, userMsg) ?: c
        renderMessages(animateLast = true)
        requestAssistant()
    }

    /** 重新生成指定 AI 消息 */
    /**
     * 重新生成（清单第 7 项）。
     *
     * 关键：旧回答不能被丢掉，要先存进 alternatives，
     * 新的回答再带着这套版本列表继续。
     * 否则消息永远只有 1 个版本，右上角的版本角标就不会出现。
     */
    private fun regenerate(m: ChatMessage) {
        if (busy) {
            WeilianToast.show(this, "生成中，请稍候")
            return
        }
        val c = conversation ?: return
        val idx = c.messages.indexOfFirst { it.id == m.id }
        if (idx < 0) return

        // 1) 把「当前展示的这一版」并入版本列表（去重）
        val cur = c.messages[idx]
        val versions = ArrayList(cur.alternatives)

        // 【13.9】若这条消息本来就有版本列表，且 activeVersion 落在有效范围内，
        // 说明「当前展示的内容」**已经是列表里的某一份**，不必再存一次。
        //
        // 之前靠 `content + createdAt` 去重，但 createdAt 是外层消息的，
        // 切换版本不会改它 —— 于是「切到第 1 版再点重新生成」时，
        // 会拿第 1 版的内容配外层的 createdAt，判据对不上，重复塞一条。
        // 多按几次就出现一堆一模一样的版本项。
        val alreadyStored = cur.activeVersion in versions.indices &&
            versions[cur.activeVersion].content == cur.content

        if (!alreadyStored) {
            val curVersion = MessageVersion(
                content = cur.content,
                reasoning = cur.reasoning,
                model = cur.model,
                createdAt = cur.createdAt,
                promptTokens = cur.promptTokens,
                completionTokens = cur.completionTokens,
                cachedTokens = cur.cachedTokens,
                elapsedMs = cur.elapsedMs,
                thinkingMs = cur.thinkingMs,
            )
            // 内容与时间都相同才算重复（兜住不带 activeVersion 的旧数据）
            if (versions.none { it.content == curVersion.content && it.createdAt == curVersion.createdAt }) {
                versions.add(curVersion)
            }
        }

        // 2) 截掉这条 AI 消息及其之后的内容，保留到它前面的用户消息
        val kept = c.messages.subList(0, idx)
        var updated = c.copy(
            messages = kept.toList(),
            updatedAt = System.currentTimeMillis(),
        )
        store.save(updated)
        conversation = updated

        // 3) 把版本信息暂存起来，等新消息创建后接上去
        pendingVersions = versions

        renderMessages(animateLast = true)
        requestAssistant()
    }

    /** 切换消息版本 */
    private fun switchVersion(m: ChatMessage, idx: Int) {
        val c = conversation ?: return
        val msgs = c.messages.toMutableList()
        val i = msgs.indexOfFirst { it.id == m.id }
        if (i < 0) return
        val alt = msgs[i].alternatives.getOrNull(idx) ?: return
        msgs[i] = msgs[i].copy(
            content = alt.content,
            reasoning = alt.reasoning,
            activeVersion = idx,
        )
        store.save(c.copy(messages = msgs))
        conversation = store.load(c.id)
        renderMessages()
    }

    private fun requestAssistant() {
        val c = conversation ?: return
        val cfg = buildConfig()

        // 渠道预设的鉴权在 ChannelVault 里按账号存，不走 cfg.apiKey，
        // 所以这里要跳过「请填 API Key」的前置校验，否则接入渠道后
        // 一发送就被拦下。
        val isChannel = chat.api.manyi.com.core.auth.ChannelPresets.isChannel(curPresetId)

        if (!isChannel && cfg.apiKey.isBlank() && curPresetId != "ollama") {
            toast("请先在设置中填入 API Key")
            return
        }

        // 占位消息。
        // 若是「重新生成」，要带上之前暂存的版本列表，
        // 这样新回答落地后 alternatives.size > 1，版本切换控件才会出现。
        val preset0 = pendingVersions
        val aiMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            role = "assistant",
            content = "",
            createdAt = System.currentTimeMillis(),
            presetId = curPresetId,
            model = curModel,
            alternatives = preset0,
            // 【13.9】不再「先占一个待填位置」。
            //
            // 原来是 activeVersion = preset0.size，等于先指向一个不存在的槽位，
            // 等流式结束时用 merged[activeVersion] = newVersion 填进去。
            // 这套写法有个副作用：一旦用户在中途切了版本，
            // 落地时会按「当时的 activeVersion」去覆盖 —— 正好盖掉用户刚选的那一版。
            //
            // 现在改成「落地时才追加」：占位期 activeVersion 指向临时末位，
            // 流式结束后统一 merged.add(newVersion)，谁也不会被覆盖。
            activeVersion = if (preset0.isEmpty()) 0 else preset0.lastIndex,
        )
        // 用完即清，避免下一次普通发送误带上版本
        pendingVersions = emptyList()
        conversation = store.appendMessage(c.id, aiMsg) ?: c
        // 新的一轮流式：换一个干净的增量渲染器，别继承上一条的块缓存
        streamMd = chat.api.manyi.com.core.md.IncrementalMarkdown(
            this, colors, settings.fontSize.toFloat(),
            animateBlocks = settings.streamAnimEnabled,
        )
        // 新的一轮：入场动画的「只做一次」标记全部复位
        streamBubbleShown = false
        reasonShown = false
        renderMessages()
        scrollToBottom(force = true)

        val aiView = messagesHost.getChildAt(messagesHost.childCount - 1)
        lastAiView = aiView

        setBusy(true)
        // 这里是「全新一轮」的入口（用户发送 / 重新生成），必须清空：
        // 缓冲里可能还留着上一条消息的内容。
        //
        // 注意别把搜索第二轮也接到这条路径上 —— 它走的是 dispatchChat，
        // 那边的 keepBuffer 才是「保留过渡语和第一轮思考」的开关。
        streamBuf.clear()
        reasonBuf.clear()
        streamStartAt = System.currentTimeMillis()
        firstTokenAt = 0L

        thinkingHost.removeAllViews()
        thinkingHost.addView(
            WeilianThinkingDots(this).apply { dotColor = colors.primary },
            FrameLayout.LayoutParams(dp(56), dp(24))
        )

        val preset = Presets.byId(curPresetId)
        // 用最新会话内容作为历史（刚追加的 user 消息必须包含在内）
        val latest = store.load(c.id) ?: conversation ?: c
        var history = latest.messages
            .dropLastWhile { it.isAssistant && it.content.isBlank() }  // 去掉刚加的占位
            .filter { m -> m.role != "system" && !(m.isAssistant && m.content.isBlank()) }
        // ---- 上下文预算裁剪（清单第 31 项）----
        // 光按条数限不够：条数不多但单条极长时一样会超模型窗口。
        // 这里同时按「条数上限 + token 预算」双向裁剪，
        // 并在中间插一条「前文已省略 N 条」的说明保持连贯。
        val modelWindow = runCatching { Presets.contextWindowOf(preset.id, cfg.model) }
            .getOrDefault(0)
        // 组装系统提示词：人格 + 当前时间。
        //
        // 时间必须每次发送时现取，不能缓存在字段里 ——
        // 应用挂后台一夜再回来，缓存的时间就错了。
        val sysPrompt = chat.api.manyi.com.core.model.PromptBuilder.build(
            basePrompt = settings.systemPrompt,
            injectTime = settings.injectCurrentTime,
            // 联网开着就声明联网状态，避免模型说「我没有联网能力」
            webEnabled = cfg.webSearch,
            // 【12.0】把工具与工作区说明喂给模型。
            // 不写这段，模型完全不知道自己能写文件 —— 它会继续给出
            // 「你可以这样写一个脚本」之类的建议，而不是真的交付文件。
            toolsBlock = if (settings.toolsEnabled) {
                chat.api.manyi.com.core.agent.ToolProtocol.promptBlock(
                    tools = chat.api.manyi.com.core.agent.ToolRegistry.available(
                        toolPermission(),
                        webEnabled = settings.webSearchEnabled,
                    ),
                    permission = toolPermission(),
                ) + "\n\n当前工作区：`" + workspaceId().take(12) + "`" +
                    "（路径都相对工作区根目录，不要写绝对路径）"
            } else "",
            // 【13.9】对话模式不注入工具说明，只留联网搜索那一段。
            // 这一档现在只有联网类工具，联网段已经把它讲清了；
            // 再列一遍会让模型以为自己还能碰文件，然后反复被权限拦下。
            chatMode = toolPermission() ==
                chat.api.manyi.com.core.agent.ToolPermission.CHAT,
        )

        val budgetPlan = ContextBudget.plan(
            messages = history,
            systemPrompt = sysPrompt,
            contextWindow = modelWindow,
            contextLimit = settings.contextLimit,
        )
        history = budgetPlan.messages

        // 记录实际发送量，供状态栏展示「实际发送 / 模型上限」
        lastSentTokens = budgetPlan.estimatedTokens
        lastOmittedCount = budgetPlan.omitted

        // 图片 base64 落盘保存，这里按需读回最近几条，
        // 避免一次性加载全部（长对话可能几十张图）
        history = hydrateImages(history)

        streamConvId = c.id
        streamMsgId = aiMsg.id
        streamCancelled = false
        searchTakeover = false
        // 新一轮重新计次：上一轮的搜索次数不该带到这一轮
        searchRounds = 0
        // 新的一轮：清掉上一轮的工具交接旗与步骤，
        // 否则上一轮遗留的 toolTakeover 会把这一轮的收尾挡掉。
        toolTakeover = false
        toolSteps.clear()
        // 工具链历史也要清：新一轮要从用户这次的话重新起算，
        // 否则上一轮的工具结果会一直挂在上下文里，越滚越大。
        toolHistory.clear()
        // 新一轮：清掉廉价指纹，否则内容没变时会被误判成「不用重绘」
        lastCheapSig = ""
        // 【14.0】启动空闲看门狗。
        // 从这一刻起，只要 60 秒收不到任何内容就判定断流并收尾，
        // 避免界面永久停在「正在思考」。
        kickIdleWatchdog(c.id, aiMsg.id)
        // 新一轮：思考框的增量追加状态也要清 ——
        // 否则新消息会被当成上一轮的后续，追加到错误的前缀上。
        shownReasonPrev = ""
        // 新一轮：思考块视图引用也清（整页重建后旧的引用已失效）
        reasonView = null
        cachedReasonTv = null
        cachedLabelTv = null
        renderToolSteps()

        // API 组合：搜索可以交给另一家供应商
        val searchOwner = resolveSearchPreset()

        // 清单第 20 项：提前告诉用户「上下文被裁掉了多少」，
        // 以及「这家供应商不支持联网搜索」，避免静默失效
        if (budgetPlan.omitted > 0) {
            WeilianToast.show(
                this,
                "上下文较长，已省略前面 ${budgetPlan.omitted} 条消息以适配模型窗口"
            )
        }

        // ---- 跨厂商联网：真正的「组合搜索」 ----
        //
        // 【11.0 起改为被动】以前这里是「点发送就先搜一次」，
        // 不管用户问什么都搜。现在改成：先让对话模型自己判断，
        // 它输出 [[SEARCH: 词]] 才真的去搜（见 buildStreamCallback 里的
        // markerWatch）。所以这里不再预先触发搜索，
        // searchOwner 只是作为「搜索执行方」往下传。
        dispatchChat(cfg, preset, history, sysPrompt, searchOwner, c, aiMsg)
    }

    /**
     * 被动搜索的上下文。
     *
     * 只在「用户刚发的那一轮」构造；搜索完成后的第二轮传 null，
     * 于是模型不会再次被允许要求搜索 —— 这是防止死循环的关键。
     */
    private data class PassiveSearchCtx(
        val cfg: ProviderConfig,
        val preset: ProviderPreset,
        val history: List<ChatMessage>,
        val searchOwner: ProviderPreset?,
    )

    /**
     * 工具轮上下文（12.0）。
     *
     * 与 [PassiveSearchCtx] 平行、互不依赖 —— 这是刻意的：
     * 联网关掉时工具必须照常可用，否则「不能上网」就等于「不能干活」，
     * 而写文件这件事本来就不需要网络。
     */
    private data class ToolCtx(
        val cfg: ProviderConfig,
        val preset: ProviderPreset,
        /** 起始历史（这一轮用户消息之前的所有内容） */
        val history: List<ChatMessage>,
    )

    /**
     * 工具链累积的历史。
     *
     * 多轮工具调用里，每一轮都必须看到「之前所有轮的对话 + 所有工具结果」，
     * 否则模型会忘掉自己刚做过什么、反复重复同一个动作。
     *
     * 单独存一个可变列表而不是塞进 ToolCtx（它是 data class、不该可变），
     * 是为了让「累积」这件事有一处明确的家。
     */
    private val toolHistory = mutableListOf<ChatMessage>()

    /**
     * 在流式状态栏显示一行文字（用于「正在搜索：xxx」这类中间状态）。
     *
     * 复用了 thinkingHost —— 流式期间它本来就显示「思考中」的动画点，
     * 现在临时换成文字，搜完再换回点点，不需要新增布局。
     */
    private fun showSearchStatus(text: String) {
        runCatching {
            thinkingHost.removeAllViews()
            thinkingHost.addView(buildSearchStatusRow(text))
        }
    }

    /** 把状态栏换回「思考中」的动画点 */
    private fun restoreThinkingDots() {
        runCatching {
            thinkingHost.removeAllViews()
            thinkingHost.addView(
                WeilianThinkingDots(this).apply { dotColor = colors.primary },
                FrameLayout.LayoutParams(dp(56), dp(24))
            )
        }
    }

    /**
     * 从流式缓冲区里检测「工具调用」，命中就交接出去。
     *
     * 两条流式回调（官方 API 与第三方渠道）共用这一份逻辑 ——
     * 复制粘贴两遍的话，改了一处忘了另一处，就会变成
     * 「官方能用、渠道不能用」那种老毛病。
     *
     * @return true = 已交接，调用方应立即 return，别再往下渲染
     */
    private fun detectToolCallInStream(
        full: String,
        aiMsg: ChatMessage,
        c: chat.api.manyi.com.core.model.Conversation,
        cfg: ProviderConfig,
        preset: ProviderPreset,
        history: List<ChatMessage>,
    ): Boolean {
        if (!settings.toolsEnabled) return false
        if (!chat.api.manyi.com.core.agent.ToolProtocol.looksLikeToolCall(full)) return false

        val calls = chat.api.manyi.com.core.agent.ToolProtocol.parseAll(full)
        val call = calls.firstOrNull() ?: return false

        // 【13.9.2 修复「正文被拆成乱码」】
        //
        // 现象：一条回复里出现「半句话 + [[TOOL: write_file {...}]] + 半句话 +
        // 另一个 [[TOOL: ...]] + …」这样互相穿插的残片。
        //
        // 根因：模型有时会在**同一条消息里连着输出多个工具调用**
        // （实测它一次写了三个 write_file）。而这里只取 firstOrNull()，
        // 执行完第一个就进入下一轮 —— 剩下的标记虽然会被 strip 剥掉，
        // 但它们**夹在正文中间**，剥掉后前后两段文字就被缝在了一起，
        // 看起来就是「句子断裂 + 乱码」。
        //
        // 修法：把这一轮没执行的调用**记下来排队**，等当前这个跑完
        // 由 runToolCall 的收尾逻辑继续消费。既不会丢内容，
        // 也不会让正文被反复切割。
        if (calls.size > 1) {
            queuedToolCalls.clear()
            queuedToolCalls.addAll(calls.drop(1))
        }

        // 一个闭环里只执行一个工具：多工具并行会让「结果回灌」的顺序
        // 难以对齐，先做稳的。模型看完结果可以再要下一个。
        toolTakeover = true
        // 【14.3】立即作废本轮回调：渠道流没有真正的取消手段，
        // 模型写完工具标记后旧流还会继续收尾并回调 onDone；
        // 轮次编号一换，这些迟到回调就全部失效，不会把第二轮掐掉。
        streamEpoch++
        // 【14.5】标记已交给工具，清掉「未闭合标记」状态
        toolMarkerStart = -1
        // 【14.0】控制权交给工具了，空闲看门狗先停 ——
        // 工具执行期间可能长时间没有新的流内容，那段由工具看门狗管。
        cancelIdleWatchdog()
        // 【13.9.2 修复「调用工具时莫名停止」】
        //
        // 原逻辑：api.cancel() → 执行工具 → 回灌 → 重发。
        // 问题出在 api.cancel() 会让上游走 onDone/onError，
        // 而那条路径只看 `searchTakeover || toolTakeover` 就直接 return ——
        // 于是「这一轮」永远不会被 finishStream 收尾。
        //
        // 如果接下来 runToolCall 因为任何原因没成功接上
        // （线程异常、workspace 取不到、流已在别处取消），
        // 整个会话就永久停在「生成中」：转圈不停、按钮变停止键、
        // 再发消息也发不出去。用户看到的就是「莫名其妙停止」。
        //
        // 现在加一个**看门狗**：交接后 90 秒内必须看到 toolSteps 增长
        // 或者新的流开始，否则强制收尾并把原因写进气泡，
        // 绝不让界面卡在中间态。
        scheduleToolWatchdog(c.id, aiMsg.id)
        runCatching { api.cancel() }
        ui.post {
            if (streamCancelled || streamConvId != c.id) {
                toolTakeover = false
                cancelToolWatchdog()
                return@post
            }
            runToolCall(
                cfg = cfg,
                preset = preset,
                history = history,
                call = call,
                c = c,
                aiMsg = aiMsg,
            )
        }
        return true
    }

    /* ================= 工具交接看门狗 ================= */

    private var toolWatchdog: Runnable? = null

    /** 工具看门狗单轮等待（毫秒） */
    private val TOOL_WATCHDOG_MS = 90_000L

    /** 工具看门狗总等待上限（毫秒）—— 工具真的在执行时允许续等，但不会无限等 */
    private val TOOL_WATCHDOG_MAX_MS = 5 * 60_000L

    /**
     * 交接看门狗。
     *
     * 只在「模型要求调工具、我们把控制权交出去」之后启动。
     * 90 秒内如果既没有新的工具步骤、也没有新的流开始，
     * 说明这次交接断了 —— 强制收尾，让用户至少能继续发消息。
     *
     * 为什么是 90 秒：`run_script` / `research` 这类工具本身可能跑 60 秒以上，
     * 定太短会误杀正常的长任务。90 秒足够覆盖绝大多数情况，
     * 而真的卡死时用户也不至于等太久。
     *
     * 【14.1 修复「读取文件就停止」】
     * 原实现只看 `toolSteps` 有没有增长，但步骤要等工具**执行完**才记进去。
     * 正在解析大 PDF / 大 Excel 时（`runningTool != null`）超过 90 秒，
     * 会被当成「交接没接上」强制收尾 —— 读大文件就停止。
     * 现在：工具确实在执行时续等一轮，总等待不超过 5 分钟；
     * 只有「交接后工具从未开始」才按原逻辑收尾。
     */
    private fun scheduleToolWatchdog(convId: String, msgId: String) {
        cancelToolWatchdog()
        val baseline = toolSteps.size
        val startedAt = System.currentTimeMillis()
        val r = object : Runnable {
            override fun run() {
                if (streamCancelled || streamConvId != convId) return
                // 【14.0】消息被换掉（重新生成）时，这条看门狗已经过期，不能拿它收尾
                if (streamMsgId != msgId) return
                if (toolSteps.size > baseline) return   // 工具真的跑完了，收工

                // 【14.1】工具正在执行：交接是成功的，不能误杀，续等一轮
                if (runningTool != null) {
                    if (System.currentTimeMillis() - startedAt < TOOL_WATCHDOG_MAX_MS) {
                        toolWatchdog = this
                        ui.postDelayed(this, TOOL_WATCHDOG_MS)
                        return
                    }
                    // 总等待超限：明确报「工具执行超时」，界面不能永久停在中间态
                    toolTakeover = false
                    runningTool = null
                    restoreThinkingDots()
                    finishStream(
                        ok = false,
                        err = "工具执行超时（等待超过 ${TOOL_WATCHDOG_MAX_MS / 60_000} 分钟）。已停止本轮，可以再发一次消息。",
                    )
                    return
                }

                // 交接后工具从未真正开始：按原逻辑强制收尾
                toolTakeover = false
                restoreThinkingDots()
                finishStream(
                    ok = false,
                    err = "工具调用没有返回结果（等待超时）。已停止本轮，可以再发一次消息。",
                )
            }
        }
        toolWatchdog = r
        ui.postDelayed(r, TOOL_WATCHDOG_MS)
    }

    private fun cancelToolWatchdog() {
        toolWatchdog?.let { ui.removeCallbacks(it) }
        toolWatchdog = null
    }

    /* ================= 流式空闲看门狗（14.0） ================= */

    private var idleWatchdog: Runnable? = null

    /** 多久收不到任何增量就判定断流 */
    private val IDLE_TIMEOUT_MS = 60_000L

    /**
     * 【14.6.1】工具轮第二轮的空闲宽限。
     *
     * 工具轮的第二轮请求历史更长、模型思考更久，首 token 等待经常超过 60 秒。
     * 默认的 60 秒会把它误判成断流直接收尾，表现为「工具调用后自动停止」。
     * 3 分钟宽限足够覆盖绝大多数情况，且一旦收到增量就会自动续期回默认值。
     */
    private val TOOL_ROUND_IDLE_MS = 180_000L

    /**
     * 启动 / 续期空闲看门狗。
     *
     * ## 为什么需要它（这是 14.0 修的「莫名退出思考」）
     *
     * 原来一轮对话的收尾**完全依赖上游回调**：`onDone` 或 `onError`。
     * 但 SSE 连接有一种状态是两者都不触发 —— 连接被中间网络设备
     * 静默掐断、移动网络切换、代理超时丢弃长连接。
     *
     * 这时界面会永久停在「正在思考」：转圈不停、发送键变停止键、
     * 再发消息也发不出去。用户看到的就是「思考着思考着，就莫名退出了」。
     *
     * 工具交接那条路径有 90 秒看门狗兜底，但**普通对话没有**，
     * 所以问题主要出现在不开工具的闲聊里 —— 恰好是最常发生的情况。
     *
     * ## 判据是「有没有新内容」而不是「总共跑了多久」
     *
     * 长回答本来就要跑几分钟，按总时长判定会误杀正常输出。
     * 只要还在往外吐 token 就续期，真正卡死时才收尾。
     */
    private fun kickIdleWatchdog(convId: String, msgId: String, timeoutMs: Long = IDLE_TIMEOUT_MS) {
        idleWatchdog?.let { ui.removeCallbacks(it) }
        val r = Runnable {
            ui.post {
                // 已经被别处收尾 / 已切换会话 / 已交接给工具搜索 → 不管了
                if (streamCancelled) return@post
                if (streamConvId != convId) return@post
                // 消息也换了（用户重新生成或切了会话）→ 这不是我们要收的那一轮
                if (streamMsgId != msgId) return@post
                if (toolTakeover || searchTakeover) return@post

                // 有内容就保留，只是说明它断了；没内容才算彻底失败
                val partial = reasonBuf.isEmpty() && streamBuf.isEmpty()
                finishStream(
                    ok = false,
                    err = if (partial) {
                        "连接中断，没有收到任何内容（等待 ${IDLE_TIMEOUT_MS / 1000} 秒无响应）。" +
                            "可能是网络不稳定或上游超时，可以再发一次。"
                    } else {
                        "输出中断（${timeoutMs / 1000} 秒没有新内容）。已保留目前收到的部分。"
                    },
                )
            }
        }
        idleWatchdog = r
        ui.postDelayed(r, timeoutMs)
    }

    private fun cancelIdleWatchdog() {
        idleWatchdog?.let { ui.removeCallbacks(it) }
        idleWatchdog = null
    }

    /**
     * 流式期间把工具步骤画出来（对齐 DSH 的过程显示）。
     *
     * 不再是一行行光秃秃的文字，而是带图标、动作、参数、状态的时间线：
     *
     * ```
     *   ✎ 写入   report.md
     *   │
     *   ▤ 读取   data.xlsx
     *   │
     *   ✕ 删除   nope.txt
     * ```
     *
     * 失败的那一步直接标红并显示原因 —— 这是用户最需要看见的信息。
     * 正在执行的那一步显示「执行中…」，让人知道没卡死。
     */
    /**
     * 渲染工具时间线。
     *
     * 【13.9.2 改动】从「底部浮动条」改为**内联在消息流里**。
     *
     * 原来工具步骤画在输入框上方一个独立区域（toolStepsHost）。
     * 问题很直观：
     *  · 它离模型那句话隔了一整屏消息，用户看不出「这步是在哪句话之后做的」；
     *  · 底部同时挤着输入框、状态栏、工具行，再加一块时间线就非常拥；
     *  · 消息多了以后底部那块和正文完全脱节，滚动时它不动，很割裂。
     *
     * 现在直接插在当前正在生成的那条 AI 气泡**上方**，
     * 和正文一起滚。这样「说了什么 → 做了什么 → 又说了什么」
     * 是一条连续的时间线，符合它本来的语义。
     *
     * 实现方式：时间线作为独立 View 插在 messagesHost 里、
     * 位于流式气泡之前。流式气泡每帧原地更新，不会动它的位置。
     */
    private fun renderToolSteps() {
        runCatching {
            // 旧的底部容器彻底不用了，清掉避免残影
            toolStepsHost?.let { host ->
                host.removeAllViews()
                host.visibility = android.view.View.GONE
            }

            if (toolSteps.isEmpty() && runningTool == null) {
                inlineStepsView?.let { v ->
                    if (::messagesHost.isInitialized) messagesHost.removeView(v)
                    inlineStepsView = null
                }
                return@runCatching
            }

            val built = ToolTimeline.build(
                act = this,
                colors = colors,
                steps = toolSteps.map {
                    chat.api.manyi.com.core.model.ToolStepRecord(
                        tool = it.tool,
                        ok = it.ok,
                        summary = it.summary,
                        arg = ToolTimeline.argSummary(it.tool, it.args),
                    )
                },
                running = runningTool,
            )

            if (!::messagesHost.isInitialized) return@runCatching
            val host = messagesHost

            // 已有就原地替换内容，不重建 View（避免每步都闪一下）
            val existing = inlineStepsView
            if (existing != null && existing.parent === host) {
                (existing as? android.widget.FrameLayout)?.let { frame ->
                    frame.removeAllViews()
                    frame.addView(built)
                }
            } else {
                val frame = android.widget.FrameLayout(this).apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                }
                frame.addView(built)
                // 插到最后一个子 View 之前 —— 也就是「正在生成的那条气泡」之上
                val insertAt = (host.childCount - 1).coerceAtLeast(0)
                host.addView(frame, insertAt)
                inlineStepsView = frame
            }
            if (autoFollow) scrollToBottom(false)
        }
    }

    /**
     * 被动工具：检测到工具标记后的处理（12.0）。
     *
     * 流程与搜索那条完全同构，只是「查资料」换成了「动文件」：
     *   ① 剥掉正文里的标记，保留已写好的部分
     *   ② 在后台线程真的执行工具（读写磁盘不能占主线程）
     *   ③ 把结果作为一条 tool 消息并进历史，重新发一轮请求
     *   ④ 循环，直到模型不再要求工具或到达次数上限
     *
     * 【为什么交接后必须放下工具旗】
     * 和 searchTakeover 一样：api.cancel() 之后上游仍会触发 onDone/onError，
     * 那时若还立着旗，新一轮的收尾会被它挡掉 —— 表现就是「永远不完成」。
     * 所以这里的顺序是：先执行工具，再放旗，最后 dispatch。
     */
    private fun runToolCall(
        cfg: ProviderConfig,
        preset: ProviderPreset,
        history: List<ChatMessage>,
        call: chat.api.manyi.com.core.agent.ToolProtocol.Call,
        c: chat.api.manyi.com.core.model.Conversation,
        aiMsg: ChatMessage,
    ) {
        // 状态栏换成具体动作，别让用户对着转圈的点点干等
        showSearchStatus("正在${toolActionLabel(call.name)}…")
        // 时间线上立刻出现「执行中…」那一行
        runningTool = call.name
        renderToolSteps()

        Thread {
            // 【14.1】整段兜底：以前这里任何一步抛异常（取工作区、建桥、执行器）
            // 都会让线程无声结束，界面只能等 90 秒看门狗超时。
            // 现在立刻把异常变成一个失败的工具结果回灌，让模型能修正或向用户说明。
            val result = runCatching {
                val executor = chat.api.manyi.com.core.agent.ToolExecutor(
                    fs = workspaceFs(),
                    permission = toolPermission(),
                    // 传 context：run_script 的 python 分支、长期记忆都要用它
                    context = this@ChatActivity,
                    // 联网桥：web_search / research 靠它真的去搜
                    net = buildNetBridge(),
                    // 交付桥：present_file 把文件标成交付物
                    deliver = buildDeliverBridge(c.id),
                )
                executor.execute(call.name, call.args)
            }.getOrElse { t ->
                chat.api.manyi.com.core.agent.ToolExecutor.ToolResult(
                    name = call.name,
                    ok = false,
                    output = "工具执行异常：${t.javaClass.simpleName}: ${t.message ?: "未知错误"}",
                    summary = "执行异常",
                )
            }

            ui.post {
                // 无论成败，先把「执行中」摘掉
                runningTool = null
                if (streamCancelled || streamConvId != c.id) {
                    toolTakeover = false
                    renderToolSteps()
                    return@post
                }

                // 记一步，界面上画成卡片
                val step = chat.api.manyi.com.core.agent.AgentLoop.Step(
                    index = toolSteps.size + 1,
                    tool = call.name,
                    args = call.args,
                    ok = result.ok,
                    summary = result.summary,
                    output = result.output,
                )
                toolSteps.add(step)
                renderToolSteps()

                // 【12.1】write_file 成功的，同时记成「交付物」。
                //
                // 为什么写在这里而不是解析模型的话：模型会说自己写了什么，
                // 但它说的不算数 —— 只有工具真的执行成功才算交付。
                // 所以认执行结果，不认自述。
                if (result.ok && call.name == "write_file") {
                    val wrotePath = call.args.optString("path", "")
                    if (wrotePath.isNotBlank()) {
                        runCatching {
                            val f = workspaceFs().resolve(wrotePath)
                            if (f.isFile) {
                                store.addDeliverable(
                                    c.id,
                                    chat.api.manyi.com.core.model.Deliverable(
                                        path = wrotePath.trimStart('/', '\\'),
                                        name = f.name,
                                        bytes = f.length(),
                                        createdAt = System.currentTimeMillis(),
                                    )
                                )
                                conversation = store.load(c.id) ?: conversation
                            }
                        }
                    }
                }

                // 【14.5】到达次数上限不再直接硬停 —— 发一轮禁用工具的收尾请求，
                // 让模型基于已经拿到的结果给出结论（避免「查到一半停了」）
                val limit = settings.maxToolRounds.coerceIn(1, 40)
                val reachedLimit = toolSteps.size >= limit
                if (reachedLimit) {
                    queuedToolCalls.clear()
                    WeilianToast.warn(this, "已执行 $limit 次工具调用，正在整理结论…")
                }

                // 【13.9.2】队列里还有排队的调用就先继续执行它，
                // 不必再向模型要一轮 —— 这些是它同一条消息里就写好的。
                val nextQueued = if (reachedLimit) null else queuedToolCalls.removeFirstOrNull()
                if (nextQueued != null) {
                    toolTakeover = true
                    // 【14.3】排队中的下一个工具同样要挂交接看门狗，
                    // 否则它若执行超时，界面会没有兜底
                    scheduleToolWatchdog(c.id, aiMsg.id)
                    restoreThinkingDots()
                    runToolCall(
                        cfg = cfg,
                        preset = preset,
                        history = history,
                        call = nextQueued,
                        c = c,
                        aiMsg = aiMsg,
                    )
                    return@post
                }

                restoreThinkingDots()

                // 保留模型在标记之前已经写好的正文
                val kept = chat.api.manyi.com.core.agent.ToolProtocol.strip(streamBuf.toString())
                streamBuf.clear()
                if (kept.isNotBlank()) streamBuf.append(kept).append("\n\n")

                // 把工具结果作为一条 user 消息注进历史。
                //
                // 用 user 而不是 assistant：与搜索结果同源的教训 ——
                // 以 assistant 插入会让模型以为「这是我说的」，
                // 于是它不认这个结果，甚至反过来否认自己做过。
                val toolMsg = ChatMessage(
                    id = UUID.randomUUID().toString(),
                    role = "user",
                    content = buildString {
                        append("【工具执行结果】").append(call.name).append("：\n")
                        append(result.output).append("\n\n")

                        if (result.ok) {
                            append("以上是工具真实返回的内容。请据此继续完成用户的请求；")
                            append("如果还需要更多操作可以继续调用工具，否则直接给出结论。")
                        } else {
                            // 【12.2 自动修复】失败不是终点，是下一轮的输入。
                            //
                            // 以前这里只写「失败了」，模型往往就此停手，
                            // 转而向用户道歉 —— 但大多数失败它自己能修：
                            // 路径写错、漏了父目录、参数名拼错。
                            //
                            // 所以除了报错，还要明确告诉它「你可以自己改」，
                            // 并给出这类失败最常见的两种修法。
                            // 这不是替它猜答案，是让它知道「重试是被允许的」。
                            append("这一步失败了，但**不要就此停下**。")
                            append("请检查上面的错误信息，自己修正后重试：\n")
                            append("· 如果是「文件不存在」→ 先用 list_files 看看实际有哪些文件，")
                            append("  用真实存在的路径再试一次\n")
                            append("· 如果是「不是目录」→ 那个路径其实是文件，")
                            append("  想列目录的话改用它的父目录，或者直接用 read_file\n")
                            append("· 如果是「拒绝访问工作区外」→ 路径越界了，改成工作区内的相对路径\n")
                            append("· 如果是参数问题 → 对照工具说明里的参数表重新填\n")
                            append("如果确认这个操作本来就做不到，再向用户说明原因。")
                        }
                    },
                    createdAt = System.currentTimeMillis(),
                    presetId = curPresetId,
                    model = curModel,
                )

                // 交接完毕，旗子放下，让新一轮能正常收尾
                toolTakeover = false
                // 【14.6.1】接着要发下一轮流式请求了，重新挂上空闲看门狗。
                //
                // 工具轮的第二轮上下文更大、思考更久，首 token 等待经常超过 60 秒。
                // 用默认 60 秒的话，刚发出去就被误判成「断流」直接收尾 —— 这就是
                // 「工具调用后自动停止」的另一个触发点。给工具轮 3 分钟宽限，
                // 一旦开始出内容（正文/思考增量）又会自动续期回默认值。
                kickIdleWatchdog(c.id, aiMsg.id, TOOL_ROUND_IDLE_MS)

                // 【12.0 关键】历史必须累积，否则模型「忘了刚才做了什么」。
                //
                // toolHistory 在多轮工具调用之间保持增长：
                // 第一轮进来时它等于起始历史，之后每次执行完就把
                // 「工具结果」和「模型在标记前写的话」都追加进去。
                // 因此第二轮能看到第一轮读到的内容，形成真正的链式推理。
                if (toolHistory.isEmpty()) toolHistory.addAll(history)
                toolHistory.add(toolMsg)

                dispatchChat(
                    cfg, preset,
                    toolHistory.toList(),
                    if (reachedLimit) buildToolLimitPrompt(limit) else buildToolSystemPrompt(),
                    null, c, aiMsg,
                    keepBuffer = true,
                    toolsAllowed = !reachedLimit,
                )
            }
        }.start()
    }

    /** 工具名 -> 中文动作，给状态栏用 */
    private fun toolActionLabel(name: String): String = when (name) {
        "list_files" -> "查看文件"
        "read_file" -> "读取文件"
        "write_file" -> "写入文件"
        "edit_file" -> "修改文件"
        "glob_files" -> "查找文件"
        "grep_files" -> "搜索内容"
        "delete_file" -> "删除文件"
        "archive" -> "压缩打包"
        "run_script" -> "运行脚本"
        "run_background" -> "启动后台任务"
        "job_output", "job_list" -> "查看任务"
        "job_kill" -> "取消任务"
        "web_search" -> "联网搜索"
        "research" -> "多源调研"
        "fetch_url" -> "读取网页"
        "weather" -> "查天气"
        "todo_write" -> "更新任务清单"
        "present_file" -> "整理交付物"
        "memory_add" -> "记住这件事"
        "memory_search" -> "回忆"
        else -> "执行 $name"
    }

    /**
     * 工具轮使用的系统提示词。
     *
     * 关键是说清「资料已到，接着干」—— 否则模型容易把已经做过的事再做一遍。
     */
    private fun buildToolSystemPrompt(): String =
        chat.api.manyi.com.core.model.PromptBuilder.build(
            basePrompt = settings.systemPrompt,
            injectTime = settings.injectCurrentTime,
            webEnabled = settings.webSearchEnabled,
            toolsBlock = if (settings.toolsEnabled) {
                chat.api.manyi.com.core.agent.ToolProtocol.promptBlock(
                    tools = chat.api.manyi.com.core.agent.ToolRegistry.available(
                        toolPermission(),
                        // 联网关着时不把搜索类工具列给模型 ——
                        // 列了它就会调，调了必然失败，然后开始解释「我没有联网能力」
                        webEnabled = settings.webSearchEnabled,
                    ),
                    permission = toolPermission(),
                )
            } else "",
            // 同一套规则：对话模式下工具轮也不讲工具
            chatMode = toolPermission() ==
                chat.api.manyi.com.core.agent.ToolPermission.CHAT,
        ) + "\n\n【本轮进展】工具已经执行完了，结果就在上一条消息里。" +
            "请基于真实结果继续完成用户的请求：还需要操作就继续调用工具，" +
            "已经做完就直接给出结论。不要重复执行已经成功的操作。"

    /**
     * 【14.5】工具轮数到达上限后的收尾提示词。
     *
     * 不再直接 finishStream —— 那样模型没机会基于已拿到的结果作答，
     * 用户看到的就是「查到一半停了」。这一轮不注入工具说明、也不做工具检测，
     * 让模型直接给出结论。
     */
    private fun buildToolLimitPrompt(limit: Int): String =
        chat.api.manyi.com.core.model.PromptBuilder.build(
            basePrompt = settings.systemPrompt,
            injectTime = settings.injectCurrentTime,
            webEnabled = false,
        ) + "\n\n【工具次数已达上限】本轮已经执行了 $limit 次工具调用，达到上限。" +
            "请基于上面已经拿到的工具结果直接给出结论，不要再调用任何工具" +
            "（不要输出 [[TOOL: ...]] 这类标记）。如果结果还不足以回答，" +
            "请说明已经查到了什么、还缺什么。"

    /**
     * 工具权限选择面板（12.0）。
     *
     * 四档直接摊开给用户看，每档都写着「这意味着什么」——
     * 只写「完全权限」四个字，用户根本不知道自己放开了什么。
     */
    private fun showPermissionSheet() {
        val current = toolPermission()
        val total = chat.api.manyi.com.core.agent.ToolRegistry.ALL.size
        val items = chat.api.manyi.com.core.agent.ToolPermission.entries.map { p ->
            // 每档后面标「这一档能用几个工具」——
            // 只说「只读」太抽象，用户不知道到底少了什么能力
            val count = chat.api.manyi.com.core.agent.ToolRegistry
                .available(p, settings.webSearchEnabled).size
            chat.api.manyi.com.ui.design.component.WeilianSheetDialog.Item(
                title = p.label + if (p == current) "  ·  当前" else "",
                subtitle = p.summary + "\n可用工具 $count / $total",
                icon = when (p) {
                    chat.api.manyi.com.core.agent.ToolPermission.READ_ONLY -> R.drawable.ic_file
                    chat.api.manyi.com.core.agent.ToolPermission.WORKSPACE -> R.drawable.ic_folder
                    chat.api.manyi.com.core.agent.ToolPermission.FULL -> R.drawable.ic_export_folder
                    chat.api.manyi.com.core.agent.ToolPermission.CHAT -> R.drawable.ic_globe
                },
                danger = p == chat.api.manyi.com.core.agent.ToolPermission.FULL,
                checked = p == current,
                onClick = {
                    settings.toolPermission = p.id
                    updateToolRow()
                    if (p == chat.api.manyi.com.core.agent.ToolPermission.FULL) {
                        // 完全权限要再确认一次：这一档是真能让模型动设备文件的
                        confirmFullPermission()
                    }
                },
            )
        }
        chat.api.manyi.com.ui.design.component.WeilianSheetDialog.showSheet(
            activity = this,
            title = "工具权限",
            items = items,
        )
    }

    /** 完全权限的二次确认 —— 这一档的风险不该和别的档一样一键就过 */
    private fun confirmFullPermission() {
        // 先记下用户点的是完全权限，确认框取消就退回「工作区修改」。
        // 因为 showDialog 没有 onCancel 回调，只能在点确定时才算真正生效；
        // 这里先把值改成安全的，确认时再抬到 FULL。
        settings.toolPermission = chat.api.manyi.com.core.agent.ToolPermission.WORKSPACE.id
        updateToolRow()

        chat.api.manyi.com.ui.design.component.WeilianSheetDialog.showDialog(
            this,
            title = "确认开启完全权限？",
            message = "开启后模型可以读写工作区以外的文件。\n\n" +
                "这意味着它能碰到你设备上的其他文件。如果不是确实需要，" +
                "建议用「工作区修改」—— 那一档已经足够写代码、存报告、打包交付。\n\n" +
                "（应用自己的数据库与系统目录永远不会被开放。）",
            confirmText = "我确认开启",
            cancelText = "还是算了",
            danger = true,
            onConfirm = {
                settings.toolPermission = chat.api.manyi.com.core.agent.ToolPermission.FULL.id
                updateToolRow()
                // 【13.3】权限已开，但「所有文件访问」是系统级的，
                // 得跳设置页让用户手动给 —— 不在这里打断，
                // 等模型真要碰公共存储时再提示。
                requestStoragePermissionsIfNeeded()
            },
        )
    }

    /**
     * 需要时申请公共存储权限（13.3）。
     *
     * 「所有文件访问」没有运行时弹窗，只能跳系统设置；
     * 「媒体权限」可以弹窗。
     *
     * 两条路都只在**用户已经选了完全权限**之后才走 ——
     * 不主动打断对话，等到模型真要写公共文件时再提示。
     */
    private fun requestStoragePermissionsIfNeeded() {
        val state = chat.api.manyi.com.core.storage.StoragePermissions.state(this, askRuntime = true)
        when (state) {
            chat.api.manyi.com.core.storage.StoragePermissions.State.GRANTED -> Unit

            chat.api.manyi.com.core.storage.StoragePermissions.State.NEEDS_ALL_FILES -> {
                WeilianSheetDialog.showDialog(
                    this,
                    title = "还需要一项系统权限",
                    message = chat.api.manyi.com.core.storage.StoragePermissions.explain(),
                    confirmText = "去设置",
                    cancelText = "暂不",
                    onConfirm = {
                        chat.api.manyi.com.core.storage.StoragePermissions
                            .openAllFilesSettings(this)
                    },
                )
            }

            chat.api.manyi.com.core.storage.StoragePermissions.State.NEEDS_RUNTIME -> {
                runCatching {
                    androidx.core.app.ActivityCompat.requestPermissions(
                        this,
                        chat.api.manyi.com.core.storage.StoragePermissions.runtimePermissions(),
                        REQ_STORAGE,
                    )
                }
            }
        }
    }

    private fun buildSearchStatusRow(text: String): android.view.View =
        android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
            addView(
                WeilianThinkingDots(this@ChatActivity).apply { dotColor = colors.primary },
                android.widget.LinearLayout.LayoutParams(dp(40), dp(20))
            )
            addView(android.widget.TextView(this@ChatActivity).apply {
                this.text = text
                textSize = 11.5f
                setTextColor(colors.onSurfaceVariant)
                maxLines = 1
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(6), 0, 0, 0)
            })
        }

    /**
     * 被动联网：检测到搜索标记后的处理。
     *
     * 流程：
     *   ① 把标记前的正文留作「已输出部分」，剥掉标记
     *   ② 后台真搜一次
     *   ③ 把资料插入本轮消息，重发一次对话（此时提示词要求「依据资料回答，
     *      不要再输出标记」）
     *   ④ 第二轮不再开放搜索，因此最多搜一次
     */
    private fun runPassiveSearch(
        cfg: ProviderConfig,
        preset: ProviderPreset,
        history: List<ChatMessage>,
        query: String,
        searchOwner: ProviderPreset?,
        c: chat.api.manyi.com.core.model.Conversation,
        aiMsg: ChatMessage,
    ) {
        val owner = searchOwner ?: preset
        // E1：搜索时把「思考中」的点点换成明确的搜索状态。
        // 不显示的话，用户只会看到回答突然停住几秒，以为卡死了。
        showSearchStatus("正在搜索：${query.take(24)}")

        // 【补一句过渡语，避免空气泡】
        // 提示词要求模型「只输出标记行、然后立刻停止」，
        // 所以这一轮 streamBuf 里通常只有 [[SEARCH: xx]]，
        // 剥掉标记后就是空字符串 —— 用户看到的就是一个空白气泡。
        // 这里先垫一句「我查一下」，等第二轮正文来了接在后面。
        run {
            val already = PromptBuilder.stripSearchMarker(streamBuf.toString()).trim()
            if (already.isEmpty()) {
                streamBuf.clear()
                streamBuf.append("我去查一下「").append(query.take(20)).append("」…\n\n")
            }
        }

        Thread {
            var result = runCatching {
                chat.api.manyi.com.core.search.SearchRunner.search(
                    owner = owner,
                    query = query,
                    settings = settings,
                    vault = vault,
                )
            }.getOrNull()

            // 指定搜索供应商失败时，回落到对话供应商自己再搜一次。
            //
            // 这一步很实用：搜索供应商是「API 组合」里单独配的，
            // 用户很可能配了一家余额为 0 / key 已失效的
            // （实测 DeepSeek 官方返回 402 insufficient balance）。
            // 那种情况下对话本身是好的，却因为搜索端挂了而白白降级。
            // 对话供应商通常还有效，让它再试一次，成功率明显更高。
            if ((result == null || !result.ok) && owner.id != preset.id) {
                result = runCatching {
                    chat.api.manyi.com.core.search.SearchRunner.search(
                        owner = preset,
                        query = query,
                        settings = settings,
                        vault = vault,
                    )
                }.getOrNull()
            }

            ui.post {
                // 这条早退分支以前是个静默死点：旗子和 busy 都还挂着，
                // 界面永远停在「搜索中」。现在至少要把状态收干净。
                if (streamCancelled || streamConvId != c.id) {
                    searchTakeover = false
                    return@post
                }

                if (result == null || !result.ok) {
                    // 搜不到就降级：把已经输出的正文留下，让模型直接作答。
                    // 不能卡死，也不能假装搜到了。
                    // 失败原因也带上 —— 否则用户只看到「没有结果」，
                    // 分不清是没搜到东西还是 key 失效/端点不通。
                    val why = result?.error?.takeIf { it.isNotBlank() }
                    WeilianToast.warn(
                        this,
                        if (why != null) "搜索失败：${why.take(50)}，改为直接回答"
                        else "搜索没有结果，改为直接回答"
                    )
                    restoreThinkingDots()
                    val plain = PromptBuilder.stripSearchMarker(streamBuf.toString())
                    streamBuf.clear()
                    streamBuf.append(plain)
                    // 同上：降级路径也是「交接待办完毕」，旗子要放下，
                    // 否则这次降级重发的 onDone 同样会被它挡掉。
                    searchTakeover = false
                    val fallbackHistory = promptHistoryNoMarker(history)
                    // 【14.5】本轮前面调过工具的话，同步 toolHistory，
                    // 否则下一轮工具回灌时用的是不含搜索资料的旧历史
                    if (toolHistory.isNotEmpty()) {
                        toolHistory.clear()
                        toolHistory.addAll(fallbackHistory)
                    }
                    dispatchChat(
                        cfg.copy(webSearch = false), preset,
                        fallbackHistory,
                        sysPromptNoSearch(),
                        null, c, aiMsg,
                    )
                    return@post
                }

                WeilianToast.ok(this, "${result.ownerName} 返回了搜索结果")
                restoreThinkingDots()

                // 来源落盘，气泡下方显示「搜索到 N 个网页」
                if (result.sources.isNotEmpty()) {
                    runCatching {
                        store.updateLastAssistant(c.id) { it.copy(sources = result.sources) }
                        conversation = store.load(c.id) ?: conversation
                    }
                }

                // 把「标记前已输出的正文」保留下来，再插入资料重发。
                // 保留正文很重要：模型说「我查一下」这类过渡语不该丢。
                val kept = PromptBuilder.stripSearchMarker(streamBuf.toString())
                streamBuf.clear()
                if (kept.isNotBlank()) {
                    streamBuf.append(kept).append("\n\n")
                }
                // 【思考过程不要在这里清】
                // reasonBuf 里是第一轮「我要不要搜、搜什么」的思考。
                // 以前这里 clear() 掉，紧接着 dispatchChat 又 clear 一次，
                // 结果思考块先显示第一轮内容、再突然变空白 ——
                // 用户看到的就是「搜索前的思考过程怪怪的」。
                // 现在保留它，第二轮的思考自然接在后面，
                // 整段读下来是「先想清楚要查什么，再想查到的资料说明什么」。

                val augmented = historyWithSearch(
                    promptHistoryNoMarker(history),
                    result.digest,
                    owner,
                )
                // 【14.5】同步 toolHistory：搜索后模型再调工具时，
                // runToolCall 回灌用的是 toolHistory —— 不同步就丢了搜索资料
                if (toolHistory.isNotEmpty()) {
                    toolHistory.clear()
                    toolHistory.addAll(augmented)
                }
                // 【关键】交接结束，旗子必须放下。
                //
                // searchTakeover 的唯一作用是「别让第一轮已取消的收尾
                // 抢先 finishStream」。第二轮一旦开始发请求，
                // 它就变成有害的了：第二轮的 onDone 会看到这个 true，
                // 直接 return 跳过收尾 —— 表现就是回答写完了、
                // 停止按钮却一直亮着、点点一直转，永远「不完成」。
                //
                // 这里在 dispatch 之前放下，第二轮就能正常收尾。
                searchTakeover = false

                // 【13.1】不再无条件关掉搜索。
                //
                // 以前这里写死 `cfg.copy(webSearch = false)`，
                // 结果是「一轮只能搜一次」—— 用户问「对比 A 和 B 的现价」，
                // 模型必须搜两次才答得完整，一次就只能是半截。
                //
                // 现在按次数控制：没到上限就继续开着搜索，
                // 模型看到新线索可以再搜；到了上限才关，并明确告知。
                searchRounds++
                val canSearchMore = searchRounds < MAX_SEARCH_ROUNDS

                dispatchChat(
                    cfg.copy(webSearch = canSearchMore), preset, augmented,
                    if (canSearchMore) buildToolSystemPrompt() else sysPromptNoSearch(),
                    null, c, aiMsg,
                    keepBuffer = true,
                )

                if (!canSearchMore) {
                    WeilianToast.show(
                        this,
                        "本轮已搜索 $searchRounds 次，达到上限"
                    )
                }
            }
        }.start()
    }

    /**
     * 去掉历史里上一轮插入的搜索资料块。
     *
     * 不清理的话，第 N 轮对话会带着前面所有轮的搜索摘要重发，
     * 上下文迅速膨胀，而且模型会被旧资料带偏。
     */
    private fun promptHistoryNoMarker(
        history: List<ChatMessage>,
    ): List<ChatMessage> = history.filterNot {
        it.role == "user" && it.content.startsWith("【联网搜索结果】")
    }

    /**
     * 第二轮用的系统提示词：明确「资料已到，直接答，别再要搜索」。
     */
    private fun sysPromptNoSearch(): String =
        chat.api.manyi.com.core.model.PromptBuilder.build(
            basePrompt = settings.systemPrompt,
            injectTime = settings.injectCurrentTime,
            webEnabled = false,
        ) + "\n\n【本轮资料】已附上【联网搜索结果】，请直接依据资料作答，" +
            "不要再要求联网检索，也不要输出 [[SEARCH: ...]] 这类标记。"

    /**
     * 真正把一次请求发出去 —— 唯一的出口。
     *
     * 分派规则：
     *  · 渠道预设（`channel_` 前缀）→ [ChannelChat]，凭据从 ChannelVault 取
     *  · 其余 → [ApiClient]，凭据是用户填的 API Key
     *
     * 抽成方法的原因：请求不只在「用户点发送」时发生，
     * 跨厂商搜索完成、搜索失败降级、搜索无结果降级这三条路径
     * 都要再发一次对话请求。以前每处各自写 api.streamChat，
     * 渠道就只在主路径生效，一进搜索分支就 401。
     */
    private fun dispatchChat(
        cfg: ProviderConfig,
        preset: ProviderPreset,
        history: List<ChatMessage>,
        sysPrompt: String,
        searchOwner: ProviderPreset?,
        c: chat.api.manyi.com.core.model.Conversation,
        aiMsg: ChatMessage,
        /**
         * true = 保留 [streamBuf] / [reasonBuf] 的现有内容。
         *
         * 只有「搜索交接后的第二轮」需要它：过渡语和第一轮思考已经写好了，
         * 要接着往下展示，不能被当成新的一轮清掉。
         */
        keepBuffer: Boolean = false,
        /**
         * 【14.5】这一轮是否允许工具调用检测。
         *
         * 工具轮数达到上限后的「收尾请求」传 false：不给工具上下文，
         * 模型即便再输出工具标记也不会被当成交接，而是当普通文本处理。
         */
        toolsAllowed: Boolean = true,
    ) {
        // 【14.3】新一轮请求：轮次 +1，之前所有轮次的回调立即失效
        streamEpoch++
        // 【14.5】新一轮开始：丢掉上一轮残留的「未闭合工具标记」状态
        toolMarkerStart = -1
        // 【11.1】搜索第二轮要接着第一轮的尾巴往下写。
        //
        // 平时这条路径只是「再发一次请求」，缓冲由 requestAssistant 管；
        // 但搜索交接不一样：第一轮已经把「我去查一下…」和那段思考攒好了，
        // 第二轮必须接着它们继续追加，否则用户会看到气泡先清空再重来一遍。
        //
        // 顺带把时间轴也接上：streamStartAt 保留，速度/耗时统计才连得上，
        // 不会因为换了一轮就从 0 重新计时。
        if (keepBuffer) {
            if (streamStartAt == 0L) streamStartAt = System.currentTimeMillis()
        } else {
            streamBuf.clear()
            reasonBuf.clear()
            streamStartAt = System.currentTimeMillis()
            firstTokenAt = 0L
        }

        // 【14.5】统一做上下文预算裁剪：工具轮 / 搜索轮以前直接透传历史，
        // 工具结果（文档、glob 列表、grep 命中）累积几轮就可能超出模型窗口 → 上游 400。
        val plannedHistory = runCatching {
            val window = Presets.contextWindowOf(preset.id, cfg.model)
            ContextBudget.plan(
                messages = history,
                systemPrompt = sysPrompt,
                contextWindow = window,
                contextLimit = settings.contextLimit,
            ).messages
        }.getOrDefault(history)

        // 只有「允许搜索」的那一轮才把搜索 ctx 传下去。
        // 判据：联网开关开着、cfg.webSearch 为真、且找得到可用的搜索供应商。
        //
        // 注意 cfg.webSearch 在进入第二轮时已被置 false，
        // 所以第二轮天然不会再触发搜索 —— 这是防死循环的第二道保险。
        val passive = if (cfg.webSearch && settings.webSearchEnabled) {
            val owner = searchOwner ?: preset.takeIf {
                !chat.api.manyi.com.core.auth.ChannelPresets.isChannel(it.id)
            }
            if (owner != null) PassiveSearchCtx(cfg, preset, plannedHistory, owner) else null
        } else null

        // 【12.0 关键】工具上下文**独立于联网开关**。
        //
        // 一开始我把工具检测写在 searchCtx 分支里，结果联网一关，
        // 工具就彻底失效 —— 模型让它写文件，它答应了，却永远调不动。
        // 「能不能查网」和「能不能动文件」是两件独立的事，
        // 上下文也必须分开，不能互相绑架。
        val toolCtx = if (toolsAllowed && settings.toolsEnabled) {
            ToolCtx(cfg = cfg, preset = preset, history = plannedHistory)
        } else null

        val channelSpec = chat.api.manyi.com.core.auth.ChannelPresets.specOf(preset.id)
        if (channelSpec != null) {
            chat.api.manyi.com.core.auth.ChannelChat.send(
                context = this,
                cfg = cfg,
                spec = channelSpec,
                messages = plannedHistory,
                systemPrompt = sysPrompt,
                // 思考强度：用户没开思考就不发，交给模型自己的默认值
                effort = if (settings.thinkingEnabled) {
                    resolveEffortFor(preset)
                } else "",
                cb = channelCallback(c, aiMsg, passive, toolCtx),
            )
            return
        }
        api.streamChat(cfg, preset, plannedHistory, sysPrompt, searchOwner,
            buildStreamCallback(c, aiMsg, passive, toolCtx))
    }

    /**
     * 把全局思考强度校正成「当前模型真正认识的值」。
     *
     * 【为什么需要这个】
     * `settings.thinkingEffort` 是全局的，切模型时不会自动重置。
     * 于是会出现跨模型串档：
     *   · 在 DeepSeek 上选了 "high"，切到 MiniMax（档位是 1024/4096/…）
     *     手里还攥着 "high" —— MiniMax 那边解析不出数字，
     *     思考字段被跳过，表现就是「打开了思考却完全不想」。
     *   · 反过来在 MiniMax 上选了 "32768"，切到只认 low/medium/high 的模型，
     *     上游收到 "32768" 会直接 400。
     *
     * 这里只做「读时校正」，不改用户存的值：
     * 用户切回去时原来的档位还在，不会因为换了模型就被永久改写。
     */
    private fun resolveEffortFor(preset: ProviderPreset): String {
        val values = preset.effortValues
        if (values.isEmpty()) return settings.thinkingEffort
        val cur = settings.thinkingEffort
        if (cur in values) return cur
        // 认不出来就用最后一档（通常是最强档），
        // 比用第一档更符合「我明明开了思考」的预期
        return values.last()
    }

    /**
     * 渠道回调适配器。
     *
     * 把 ChannelClient.StreamCallback 映射到本项目已有的流式机制
     * （scheduleStreamRender / finishStream / store.updateLastAssistant），
     * 行为与 buildStreamCallback 完全一致 —— 只是接口类型不同。
     *
     * 为什么不复用 buildStreamCallback：
     * 它返回的是 ApiClient.StreamCallback，而渠道走
     * ChannelClient.StreamCallback。两个接口字段几乎一样，
     * 但没有继承关系，所以做一层薄适配，而不是为了统一去改 ApiClient。
     */
    private fun channelCallback(
        c: chat.api.manyi.com.core.model.Conversation,
        @Suppress("unused") aiMsg: ChatMessage,
        searchCtx: PassiveSearchCtx? = null,
        /** 工具上下文：与联网无关，联网关掉也照常可用（12.0） */
        toolCtx: ToolCtx? = null,
    ): chat.api.manyi.com.core.auth.ChannelClient.StreamCallback {
        val epoch = streamEpoch
        return object : chat.api.manyi.com.core.auth.ChannelClient.StreamCallback {
            // 【14.3】轮次对不上 = 上一轮的迟到回调，必须丢弃
            private fun stale(): Boolean =
                streamCancelled || streamConvId != c.id || streamEpoch != epoch

            /** 本轮流式是否已触发过搜索 */
            private var searchFired = false

            override fun onContentDelta(delta: String) {
                if (stale()) return
                if (delta == "null" || delta == "undefined") return
                if (firstTokenAt == 0L) firstTokenAt = System.currentTimeMillis()
                // 【14.0】每收到一段正文就续期，空闲超时才判定断流
                kickIdleWatchdog(c.id, aiMsg.id)
                streamBuf.append(delta)

                // ---- 被动联网：与 ApiClient 那条路径完全一致的标记检测 ----
                // 必须基于缓冲区整体判断，逐 delta 匹配会漏掉被切断的标记。
                // ---- 工具调用检测（12.0）----
                // 独立于联网开关，理由见另一条回调处的注释。
                //
                // 【13.3 性能优化】这里只在**尾部**做判断。
                //
                // 原来每个 token 都做一次 `streamBuf.toString()`（复制整篇正文）
                // 再跑两遍正则。1000 个 token × 3000 字 = 300 万字的复制与扫描，
                // 而且这发生在**网络接收线程**上 —— 线程被烧掉就意味着
                // 收不到后续的 token，表现为「输出越到后面越慢，甚至像卡住了」。
                //
                // 标记只可能出现在**正在写的那一段**里：
                // `[[SEARCH: …]]` / `[[TOOL: …]]` 都是模型当场写出来的，
                // 不可能在几千字之前。所以先看尾部 512 字。
                if (toolCtx != null || searchCtx != null) {
                    val tail = streamBufTail()

                    // 【14.5】工具调用检测（共用方法：支持超过 512 字的长标记）
                    if (toolCtx != null && checkToolMarkerInStream(toolCtx, aiMsg, c)) return

                    if (searchCtx != null && !searchFired) {
                        if (PromptBuilder.containsSearchMarker(tail)) {
                            val q = PromptBuilder.extractSearchQuery(streamBuf.toString())
                            if (!q.isNullOrBlank()) {
                                searchFired = true
                                // 【11.0 关键修复】交接给搜索前先立旗。
                                //
                                // api.cancel() 之后上游仍会走完收尾、触发 onDone，
                                // 而 onDone 会无条件 finishStream() ——
                                // 那一步把 streamConvId 置为 null，于是紧接着
                                // runPassiveSearch 里的 `streamConvId != c.id` 恒真，
                                // 搜索成功后的第二轮永远发不出去。
                                // 现象就是：气泡停在「我去查一下…」，之后什么也不发生。
                                searchTakeover = true
                                // 【14.3】同上：换轮次，作废本轮迟到回调
                                streamEpoch++
                                // 【14.0】搜索期间不发流内容，先停空闲看门狗
                                cancelIdleWatchdog()
                                runCatching { api.cancel() }
                                ui.post {
                                    if (streamCancelled || streamConvId != c.id) return@post
                                    runPassiveSearch(
                                        cfg = searchCtx.cfg,
                                        preset = searchCtx.preset,
                                        history = searchCtx.history,
                                        query = q,
                                        searchOwner = searchCtx.searchOwner,
                                        c = c,
                                        aiMsg = aiMsg,
                                    )
                                }
                                return
                            }
                        }
                        // 标记未完成时先不渲染，避免用户看到半截 "[[SEA"
                        if (PromptBuilder.looksLikePartialMarker(tail)) return
                    }
                }

                scheduleStreamRender()
            }

            override fun onReasoningDelta(delta: String) {
                if (stale()) return
                if (delta == "null" || delta == "undefined") return
                // 【14.0】思考增量也算「有动静」，续期空闲看门狗
                kickIdleWatchdog(c.id, aiMsg.id)
                reasonBuf.append(delta)
                if (settings.liveReasoning) scheduleStreamRender()
            }

            override fun onUsage(prompt: Int, completion: Int, cached: Int) {
                ui.post {
                    if (streamCancelled) return@post
                    conversation?.let { conv ->
                        store.updateLastAssistant(conv.id) {
                            it.copy(
                                promptTokens = prompt,
                                completionTokens = completion,
                                cachedTokens = cached,
                            )
                        }
                    }
                }
            }

            override fun onDone() {
                ui.post {
                    if (stale()) return@post
                    // 已交接给搜索：这一轮的收尾交给 runPassiveSearch 负责。
                    // 这里若继续 finishStream，会把 streamConvId 置空，
                    // 搜索回来的第二轮就再也写不进这个气泡了。
                    if (searchTakeover || toolTakeover) return@post
                    // 标记没搜成也要剥掉，别让 [[SEARCH: ...]] 留在气泡里
                    if (PromptBuilder.containsSearchMarker(streamBuf.toString())) {
                        val cleaned = PromptBuilder.stripSearchMarker(streamBuf.toString())
                        streamBuf.clear()
                        streamBuf.append(cleaned)
                    }
                    finishStream(ok = true, err = null)
                }
            }

            override fun onError(message: String, cause: Throwable?) {
                ui.post {
                    if (stale()) return@post
                    // 已交接给搜索：api.cancel() 会把上游的中断当成错误回调，
                    // 但那不是真失败 —— 不能让 finishStream 抢先收尾。
                    if (searchTakeover || toolTakeover) return@post
                    finishStream(ok = false, err = message)
                }
            }
        }
    }


    /**
     * 把搜索结果并入本轮消息。
     *
     * 【为什么要用 user 角色而不是 assistant】
     *
     * 之前这里插入的是一条 `role="assistant"`，内容是「以下是检索到的资料」。
     * 模型的视角是：这是我（助手）之前说过的话。于是一个语言模型看到
     * 「自己」说过「我查到了 X」，却完全不记得查过，最自然的反应就是
     * 声明「我没有联网功能，无法获取实时信息」——
     * 也就是用户看到的那段回答。
     *
     * 改成 user 角色 + 明确的外部资料标记后，模型会把它当作
     * 「用户提供的参考资料」，既不会否认，也会据此作答。
     *
     * @param sources 搜索来源数量，用于在提示里说明资料规模
     */
    private fun historyWithSearch(
        history: List<ChatMessage>,
        retrieved: String,
        owner: ProviderPreset,
    ): List<ChatMessage> {
        val merged = history.toMutableList()
        val insertAt = merged.indexOfLast { it.role == "user" }.coerceAtLeast(0)

        val block = buildString {
            append("【联网搜索结果】")
            append("以下是刚刚通过 ")
            append(owner.name)
            append(" 联网检索到的实时资料（检索时间：")
            append(chat.api.manyi.com.core.model.PromptBuilder.timeStamp())
            append("）：\n\n")
            append(retrieved)
            append("\n\n【回答要求】")
            append("请直接依据上面的搜索结果回答我最后的问题。")
            append("不要声称自己没有联网能力——这些资料就是刚刚联网检索到的。")
            append("如果资料不足以回答，就说明缺什么，而不是说无法获取实时信息。")
        }

        merged.add(
            insertAt,
            ChatMessage(role = "user", content = block)
        )
        return merged
    }

    /**
     * 构造流式回调。
     *
     * 抽成方法是为了让「跨厂商搜索完成后再发起对话」那条路径复用它 ——
     * 两条路径必须用完全一致的回调逻辑，否则搜索路径会丢掉用量统计、
     * 来源展示与节流渲染。
     */
    private fun buildStreamCallback(
        c: chat.api.manyi.com.core.model.Conversation,
        aiMsg: ChatMessage,
        /**
         * 本轮是否允许被动搜索。
         *
         * 只有「用户刚发的那一轮」且联网开关开着、且找到了可用的搜索供应商时
         * 才为 true；搜索完成后的第二轮恒为 false，避免反复要求搜索。
         */
        searchCtx: PassiveSearchCtx? = null,
        /** 工具上下文：与联网无关，联网关掉也照常可用（12.0） */
        toolCtx: ToolCtx? = null,
    ): ApiClient.StreamCallback {
        val epoch = streamEpoch
        return object : ApiClient.StreamCallback {
                /** 请求已失效（被取消/已切换会话）时忽略回调 */
                // 【14.3】轮次对不上 = 上一轮的迟到回调，必须丢弃
                private fun stale(): Boolean =
                    streamCancelled || streamConvId != c.id || streamEpoch != epoch

                /**
                 * 【被动联网】本轮流式是否已经触发过搜索。
                 *
                 * 只允许触发一次：搜完的第二轮 searchCtx 为 null，
                 * 天然不会再触发。这样最多搜一次，不会出现
                 * 「搜完又问要不要搜」的死循环。
                 */
                private var searchFired = false

                override fun onContentDelta(delta: String) {
                    if (stale()) return
                    // 双重防线：即便上游漏了 safeStr，也不让 "null" 进入正文
                    if (delta == "null" || delta == "undefined") return
                    // 【14.1 修复「读取文件就停止」】直连 API 路径也必须续期空闲看门狗。
                    //
                    // 14.0 只在渠道回调（channelCallback）里续期，漏了这里：
                    // 直连 API 的看门狗从请求发出起固定 60 秒，不管有没有在输出。
                    // 读文件后的第二轮上下文更长、思考更久，最容易撞上 60 秒被误判断流。
                    kickIdleWatchdog(c.id, aiMsg.id)
                    if (firstTokenAt == 0L) firstTokenAt = System.currentTimeMillis()
                    streamBuf.append(delta)

                    // ---- 工具调用检测（12.0）----
                    //
                    // 【独立于联网】放在 searchCtx 判断之外。
                    // 曾经把它写在搜索分支里，导致联网一关工具就全废 ——
                    // 模型答应写文件、界面却永远不动，因为根本没人在看标记。
                    //
                    // 【13.3 性能优化】先看尾部，别每个 token 都复制整篇正文。
                    // 详见另一条 onContentDelta 处的注释。
                    if (toolCtx != null || searchCtx != null) {
                        val tail = streamBufTail()

                        // 【14.5】工具调用检测（共用方法：支持超过 512 字的长标记）
                        if (toolCtx != null && checkToolMarkerInStream(toolCtx, aiMsg, c)) return

                        // ---- 被动联网：检测搜索标记 ----
                        //
                        // 关键：必须基于「整个缓冲区」判断，不能逐 delta 匹配。
                        // 流式分片会把 [[SEARCH: 天气]] 切成好几段
                        // （可能是 "[[SEA"、"RCH: 天"、"气]]"），
                        // 逐片正则永远匹配不到，表现就是「模型想搜但没搜」。
                        if (searchCtx != null && !searchFired) {
                            if (PromptBuilder.containsSearchMarker(tail)) {
                                val q = PromptBuilder.extractSearchQuery(streamBuf.toString())
                                if (!q.isNullOrBlank()) {
                                    searchFired = true
                                    // 【14.3】交接给搜索前立旗 + 换轮次：
                                    // 否则 api.cancel() 触发的 onDone/onError 会先把本轮
                                    // finishStream 掉，搜索完成后的第二轮永远发不出去。
                                    searchTakeover = true
                                    streamEpoch++
                                    // 中断当前请求：后面的 token 已经不需要了
                                    runCatching { api.cancel() }
                                    ui.post {
                                        // 注意：这里不能用回调的 stale()（轮次已换，它恒为 true），
                                        // 只检查会话是否还在、是否被取消
                                        if (streamCancelled || streamConvId != c.id) return@post
                                        runPassiveSearch(
                                            cfg = searchCtx.cfg,
                                            preset = searchCtx.preset,
                                            history = searchCtx.history,
                                            query = q,
                                            searchOwner = searchCtx.searchOwner,
                                            c = c,
                                            aiMsg = aiMsg,
                                        )
                                    }
                                    return
                                }
                            }
                            // 标记未完成时先不渲染，避免用户看到半截 "[[SEA"
                            if (PromptBuilder.looksLikePartialMarker(tail)) return
                        }
                    }

                    scheduleStreamRender()
                }

                override fun onReasoningDelta(delta: String) {
                    if (stale()) return
                    if (delta == "null" || delta == "undefined") return
                    // 【14.1】思考增量同样算「有动静」，续期空闲看门狗（对齐渠道回调）
                    kickIdleWatchdog(c.id, aiMsg.id)
                    reasonBuf.append(delta)
                    if (settings.liveReasoning) scheduleStreamRender()
                }

                override fun onUsage(prompt: Int, completion: Int, cached: Int) {
                    ui.post {
                        if (streamCancelled) return@post
                        conversation?.let { conv ->
                            store.updateLastAssistant(conv.id) {
                                it.copy(promptTokens = prompt, completionTokens = completion,
                                    cachedTokens = cached)
                            }
                        }
                    }
                }

                override fun onSources(sources: List<SearchSource>) {
                    if (stale() || sources.isEmpty()) return
                    // 来源存进消息并落盘，随消息一起展示、一起持久化
                    ui.post {
                        if (streamCancelled) return@post
                        conversation?.let { conv ->
                            store.updateLastAssistant(conv.id) { it.copy(sources = sources) }
                            conversation = store.load(conv.id) ?: conversation
                            // 【13.5 性能】流式期间只原位更新来源行。
                            // 整页 renderMessages 会把所有历史消息重画一遍、
                            // 还会把流式气泡的增量容器摘掉，长对话下明显掉帧。
                            if (streamMd != null && lastAiView != null) {
                                updateSourcesInPlace(sources)
                            } else {
                                renderMessages()
                            }
                        }
                    }
                }

                override fun onDone() {
                    ui.post {
                        if (stale()) return@post
                        // 已交接给搜索，收尾由 runPassiveSearch 负责（同上）
                        if (searchTakeover || toolTakeover) return@post
                        // 如果这一轮以「标记但没搜成」结束（例如标记写得
                        // 不合规范），把标记从正文里剥掉再收尾，
                        // 否则气泡里会留下一串 [[SEARCH: ...]]
                        if (PromptBuilder.containsSearchMarker(streamBuf.toString())) {
                            val cleaned = PromptBuilder.stripSearchMarker(streamBuf.toString())
                            streamBuf.clear()
                            streamBuf.append(cleaned)
                        }
                        finishStream(ok = true, err = null)
                    }
                }
                override fun onError(message: String, cause: Throwable?) {
                    ui.post {
                        if (stale()) return@post
                        if (searchTakeover || toolTakeover) return@post
                        finishStream(ok = false, err = message)
                    }
                }
            }
    }

    /** 上一次流式渲染的时间戳，用于节流 */
    private var lastStreamRenderAt = 0L
    /** 是否有待渲染的流式内容 */
    private var streamRenderPending = false
    /** 上次流式行内视图的结构指纹（思考块 / 正文有无），用于判断能否原位更新 */
    private var streamRowSig = ""
    /** 本轮流式气泡是否已经出现过（13.7：首次出现只淡入一次） */
    private var streamBubbleShown = false
    /** 本轮思考块是否已经淡入过（13.7） */
    private var reasonShown = false
    /** 状态栏更新计数（保留兼容，实际降频由 lastStatusAt 控制） */
    private var statusTick = 0
    /** 上一次刷新状态栏的时间戳（13.5：流式期间按时间降频，不再按帧） */
    private var lastStatusAt = 0L

    /**
     * 节流调度流式渲染。
     *
     * 每帧（约 60ms）最多渲染一次，而不是每个 token 都重建气泡。
     * 这是解决输出卡顿的关键：高并发 delta 不再塞满主线程队列。
     */
    private fun scheduleStreamRender() {
        if (streamRenderPending) return
        val now = System.currentTimeMillis()
        // 【13.3 回退】思考与正文统一用 60ms。
        //
        // 自适应节流（按上帧实测耗时伸缩）已经撤掉，理由见 REASON_THROTTLE_MS
        // 的注释：它解决的是「渲染太贵」，而那个问题已经从根上修掉了，
        // 现在单帧只要 1~2ms，固定 60ms 完全够用，还少了一套状态。
        //
        // 注意两边的类型：REASON_THROTTLE_MS 是 Long，
        // Motion.STREAM_THROTTLE_MS 是 Int。不显式转成 Long 的话
        // if 分支会推成 Number 的公共父类型，下面的减法直接编不过。
        val base: Long = if (reasonBuf.isNotEmpty() && streamBuf.isEmpty()) {
            REASON_THROTTLE_MS
        } else {
            WeilianTokens.Motion.STREAM_THROTTLE_MS.toLong()
        }
        val wait = (base - (now - lastStreamRenderAt)).coerceAtLeast(0L)
        streamRenderPending = true
        ui.postDelayed({
            streamRenderPending = false
            lastStreamRenderAt = System.currentTimeMillis()
            if (!streamCancelled && streamConvId != null) {
                updateStreamingView()
                // 【13.1 修复】流式期间也要同步滚动条。
                //
                // 之前只在 renderMessages（整页重建）后 sync 一次，
                // 而流式输出走的是 updateStreamingView（原位更新），
                // 内容一直在长高，滚动条的 thumb 却停在旧比例 ——
                // 用户看到的就是「粉色那根不跟着走」。
                dragBar?.sync()
            }
        }, wait)
    }

    /**
     * 流式期间原位更新来源行（13.5）。
     *
     * 只替换当前气泡里的来源行，不整页 renderMessages —— 后者会把
     * 所有历史消息重建一遍，长对话下是一次肉眼可见的掉帧，
     * 而且会把流式气泡的增量容器一起摘掉。
     */
    private fun updateSourcesInPlace(sources: List<SearchSource>) {
        val row = lastAiView as? android.view.ViewGroup
        if (row == null) {
            renderMessages()
            return
        }
        val fresh = bubbleBuilder().buildSourcesRow(sources)
        val existing = row.findViewWithTag<android.view.View>(MessageBubbleBuilder.TAG_SOURCES)
        if (existing != null) {
            val idx = row.indexOfChild(existing)
            row.removeViewAt(idx)
            row.addView(fresh, idx)
        } else {
            // 流式期间气泡尾部还没有来源行：直接追加在最后（此时没有 footer）
            row.addView(fresh)
        }
    }

    private fun updateStreamingView() {
        val view = lastAiView
        val c = conversation ?: return
        val last = c.messages.lastOrNull { it.isAssistant } ?: return

        // 【13.3 性能优化】不再每帧 toString()。
        //
        // 以前每次渲染都做 `streamBuf.toString()` + `reasonBuf.toString()`。
        // 这两个缓冲区在长回答/长思考时能到几万字 ——
        // 每帧复制几十 KB 的字符数组，60ms 一次，光这一项就吃掉大量时间，
        // 而且复制出来的字符串马上被用于构造 sig 和比较，用完就扔。
        //
        // 现在：内容没变化就直接跳过（用长度 + 首尾字符做廉价指纹），
        // 只有真的变了才 toString。
        val contentLen = streamBuf.length
        val reasonLen = reasonBuf.length
        val cheapSig = "$reasonLen|$contentLen|" +
            (if (contentLen > 0) streamBuf[contentLen - 1] else ' ') + "|" +
            (if (reasonLen > 0) reasonBuf[reasonLen - 1] else ' ')
        if (cheapSig == lastCheapSig) return
        lastCheapSig = cheapSig

        val content = streamBuf.toString()
        val reasoning = reasonBuf.toString()

        // 结构指纹：思考块有无、正文有无一变化，行内视图的组成就变了，
        // 这种情况才需要重建整行；其余每一帧只在原位更新文字。
        val sig = "${reasoning.isNotBlank()}|${content.isBlank()}"
        val inc = streamMd
        // 光有引用还不够：中途 onSources 等回调会整页重建，
        // 那时容器已经不在这一行下面了，必须先挂回去。
        val canUpdateInPlace = inc != null && view != null &&
                sig == streamRowSig &&
                messagesHost.indexOfChild(view) >= 0 &&
                isAttachedUnder(inc.container, view)

        if (canUpdateInPlace) {
            // ① 正文：只重建最后一块，前面的块复用已有 View（性能关键）
            inc!!.update(content, streaming = true)

            // ② 思考块：只改文字，整条思考块（含折叠状态、动画）留着不动
            //
            // 两层防护，都是为了避免「思考内容连续跳动」：
            //  · 文字没变就不赋值 —— 赋值会触发整段重新排版，
            //    几十 KB 的思考内容一次排版就是十几毫秒；
            //  · 标题里的实时耗时每帧都在变，若每帧都 setText，
            //    label 所在的那一行也会跟着重绘。
            if (reasoning.isNotBlank()) {
                // 【13.3 性能优化】findViewWithTag 会递归遍历整棵视图树，
                // 每次渲染调用两次（reasonTv + labelTv）。
                // 长对话里子树很大，这个开销不可忽略。
                // 这里只找一次并缓存到本轮结束（view 换了就重新找）。
                if (reasonView !== view) {
                    reasonView = view
                    cachedReasonTv = view?.findViewWithTag(MessageBubbleBuilder.TAG_REASONING)
                    cachedLabelTv = view?.findViewWithTag(MessageBubbleBuilder.TAG_REASONING_LABEL)
                    // 【13.7】思考块首次出现淡入。
                    // 若气泡刚刚由「首次出现」淡入过（reasonShown 已被置位），
                    // 这里不再重复，避免双重淡入。
                    if (settings.streamAnimEnabled && !reasonShown) {
                        reasonShown = true
                        view?.findViewWithTag<android.view.View>(MessageBubbleBuilder.TAG_REASONING_BOX)
                            ?.let { WeilianMotion.fadeInBlock(it) }
                    }
                }
                val reasonTv = cachedReasonTv
                // 【13.1 关键修复】流式期间只渲染思考内容的「尾部」。
                //
                // 这是 Loomy「响应极慢」的真正原因 —— 不是网络，是渲染：
                //  · Loomy 的思考内容非常长（实测几万字）
                //  · 每帧把整段文本赋给 TextView，都会触发**整段重新排版**
                //  · 几万字的一次排版要几十毫秒，120ms 一帧根本追不上，
                //    主线程被拖死，用户看到的就是「转圈转好几分钟不出字」
                //
                // 修法：流式期间只显示最后一段。用户在看思考时关心的是
                // 「它现在想到哪了」，不是从头读一遍。字幕式滚动才是对的。
                //
                // 结束后（streaming=false）会走 renderMessages 完整重建，
                // 那时才把全文放进去 —— 界面上能展开看完整思考。
                //
                // 【13.3 再优化】只渲染**增量**，不做整段替换。
                //
                // 原来每帧都是 `reasonTv.text = shownReason` ——
                // shownReason 每次都是「尾部 2000 字」的**全新字符串**，
                // 于是 TextView 认为内容全变了，把 2000 字**整段重新排版**。
                // 2000 字的一次排版约 3~8ms，看起来不致命；
                // 但思考内容更长时（比如 8000 字）就是 30ms+，
                // 加上布局与绘制，帧率直接掉到 2~3fps ——
                // 用户看到的正是「思考框 1~2 秒才动一次」。
                //
                // 现在改成：记住上次渲染到哪，这帧只把**新加的那一段**追加上去。
                // 排版量从「整段」降到「一行」，与思考总长度无关。
                val shownReason = if (reasoning.length > STREAM_REASON_MAX_CHARS) {
                    "…（前面还有 ${reasoning.length - STREAM_REASON_MAX_CHARS} 字，回答完成后可完整查看）\n\n" +
                        reasoning.takeLast(STREAM_REASON_MAX_CHARS)
                } else reasoning
                if (reasonTv != null) {
                    val prev = shownReasonPrev
                    // 文本被整体改写过（搜索/工具接管），或前缀对不上 → 整段重来
                    val canAppend = prev.isNotEmpty() &&
                            shownReason.length > prev.length &&
                            shownReason.startsWith(prev)
                    if (canAppend) {
                        // 只追加新的一段
                        val tail = shownReason.substring(prev.length)
                        reasonTv.append(tail)
                        shownReasonPrev = shownReason
                    } else if (reasonTv.text?.toString() != shownReason) {
                        reasonTv.text = shownReason
                        shownReasonPrev = shownReason
                    }
                }
                val labelTv = cachedLabelTv
                if (labelTv != null) {
                    val next = MessageBubbleBuilder.reasoningLabelText(
                        thinking = content.isBlank(),
                        expanded = reasonTv?.visibility == View.VISIBLE,
                        thinkingMs = last.thinkingMs,
                        createdAt = last.createdAt,
                        now = System.currentTimeMillis(),
                    )
                    if (labelTv.text?.toString() != next) labelTv.text = next
                }
            }
            // 内容还在长高，仍要跟随滚动，否则新文字会顶到屏幕外。
            //
            // 【13.3 性能优化】流式期间不再用 fullScroll()。
            //
            // fullScroll(FOCUS_DOWN) 会先做一次完整布局测量再滚，
            // 而流式每帧内容都在变 —— 等于每帧强制重新测量整个消息区。
            // 内容一多（几十条消息），这个测量就是十几毫秒，
            // 叠加起来直接把帧率拖垮。
            //
            // 这里改成直接 scrollTo 一个足够大的 Y：
            // ScrollView 会自动夹到最大可滚位置，效果一样，但省掉了测量。
            if (autoFollow) {
                val child = scroll.getChildAt(0)
                if (child != null) {
                    scroll.scrollTo(0, (child.height - scroll.height).coerceAtLeast(0))
                }
            }
        } else {
            val updated = last.copy(content = content, reasoning = reasoning)
            // 复用同一个容器：先把它从旧父视图上摘下来，否则 addView 会抛父冲突
            val container = inc?.container
            if (container != null) {
                // 先从旧父视图上摘下来，否则 addView 会抛「already has a parent」
                (container.parent as? ViewGroup)?.removeView(container)
                // 注意：这里绝对不能写 container.layoutParams = null。
                // View.setLayoutParams 不接受 null，会直接抛
                // NullPointerException: Layout parameters cannot be null，
                // 表现为「一边接收流式输出一边闪退」。
                //
                // 也不需要手动清空：removeView 之后旧的 LayoutParams 只是挂在
                // 这个游离视图上，重新 addView 时父容器会用自己的
                // generateLayoutParams 重新生成一份，旧的根本不会生效。
            }
            // 流式更新不插时间标签：消息刚发出来，时间已在首次渲染时显示过
            val newView = bubbleBuilder()
                .build(updated, streaming = true, prevTime = -1L, incremental = inc)
            val idx = if (view != null) messagesHost.indexOfChild(view) else -1
            if (idx >= 0) {
                messagesHost.removeViewAt(idx)
                messagesHost.addView(newView, idx)
            } else {
                messagesHost.addView(newView)
            }
            lastAiView = newView
            streamRowSig = sig
            // 【13.7】气泡本轮第一次出现时淡入一次。
            // 后续重建（思考→正文、来源到达）不再重复，否则会一直闪。
            if (settings.streamAnimEnabled && !streamBubbleShown) {
                streamBubbleShown = true
                // 首次出现就带思考内容时，整行淡入已经覆盖了思考块，
                // 标记一下，避免下面再给它单独做一次（双重淡入会显得更暗）
                if (reasoning.isNotBlank()) reasonShown = true
                WeilianMotion.fadeInBlock(newView, translateDp = 6)
            }
            // 整行重建了，思考块是**全新的 TextView** ——
            // 增量追加的前缀必须清掉，否则新块会被当成旧块的后续，
            // 追加出一串重复的文字。
            shownReasonPrev = ""
            reasonView = null
            cachedReasonTv = null
            cachedLabelTv = null
            scrollToBottom()
        }
        // 【13.5 性能】状态栏降频到约 500ms 一次。
        // 原来每 3 帧（~180ms）就重算一次，还连带让上下文圆环反复起 500ms 动画，
        // 几套动画叠在一起既抖又浪费主线程。状态栏数字没必要比半秒更灵敏。
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastStatusAt >= STATUS_UPDATE_MS) {
            lastStatusAt = nowMs
            refreshStatusBar(streaming = true)
        }
    }

    /**
     * 判断 [child] 是否挂在 [root] 这棵子树下。
     *
     * 流式过程中别的回调（联网来源到达、赞/踩刷新）会整页重建，
     * 这时增量容器已经被摘下来了，不能再指望原位更新。
     */
    private fun isAttachedUnder(child: View, root: View): Boolean {
        var p: android.view.ViewParent? = child.parent
        while (p != null) {
            if (p === root) return true
            p = p.parent
        }
        return false
    }

    /**
     * 刷新底部状态栏
     * 实时计算：生成速度、本次费用、累计 token、缓存率、上下文占用
     */
    /** 状态栏统计缓存，避免每个 token 都全量遍历 */
    private var cachedPromptTok = 0
    private var cachedCompTok = 0
    private var cachedCacheTok = 0
    private var cachedMsgCount = -1

    private fun refreshStatusBar(streaming: Boolean = false) {
        if (!::statusBar.isInitialized) return

        // 用户折叠了上下文就不显示，与有无会话无关
        if (ctxCollapsed) {
            statusBar.setVisible(false)
            return
        }

        val c = conversation ?: run {
            // 空会话也显示状态栏（0 tok / 0%），
            // 否则新对话里看不到上下文占用
            statusBar.setVisible(true)
            statusBar.update(
                tokensPerSec = 0.0, cost = 0.0, totalTokens = 0,
                cacheRate = 0.0, contextPercent = 0.0,
                showCost = settings.showCost, showUsage = settings.showUsage,
            )
            return
        }

        // 仅在消息条数变化（新消息/新会话）时重算，流式过程中不重复遍历
        if (cachedMsgCount != c.messages.size) {
            cachedPromptTok = 0
            cachedCompTok = 0
            cachedCacheTok = 0
            c.messages.forEach { m ->
                cachedPromptTok += m.promptTokens
                cachedCompTok += m.completionTokens
                cachedCacheTok += m.cachedTokens
            }
            cachedMsgCount = c.messages.size
        }
        val promptAll = cachedPromptTok
        val compAll = cachedCompTok
        val cachedAll = cachedCacheTok

        // 生成速度：当前流式输出用实时值，否则取最后一条
        val last = c.messages.lastOrNull { it.isAssistant }
        val secs = if (streaming) {
            (System.currentTimeMillis() - streamStartAt) / 1000.0
        } else {
            (last?.elapsedMs ?: 0L) / 1000.0
        }
        val outTok = if (streaming) {
            // 粗略估算：中文约 1.5 字/token
            (streamBuf.length / 1.5).toInt()
        } else {
            last?.completionTokens ?: 0
        }
        val speed = if (secs > 0.5) outTok / secs else 0.0

        // 上下文占用：累计 token / 模型窗口
        // 流式期间 usage 还没回传，用当前缓冲估算，保证圆环实时动
        val preset = Presets.byId(curPresetId)
        val modelOpt = preset.models.firstOrNull { it.id == curModel }
        val window = modelOpt?.contextWindow ?: 128_000
        val liveMine = if (streaming) {
            // 估算：中英混排约 1.5 字/token
            ((streamBuf.length + reasonBuf.length) / 1.5).toInt()
        } else 0
        val used = promptAll + compAll + liveMine
        val ctxPercent = if (window > 0) used.toDouble() / window else 0.0

        // 缓存率
        val cacheRate = if (promptAll > 0) cachedAll.toDouble() / promptAll else 0.0

        // 费用
        val cost = runCatching {
            val p = Pricing.estimate(
                presetId = curPresetId,
                modelId = curModel,
                inputMiss = (promptAll - cachedAll).coerceAtLeast(0),
                inputHit = cachedAll,
                output = compAll,
            )
            p.total
        }.getOrDefault(0.0)

        statusBar.update(
            tokensPerSec = speed,
            cost = cost,
            totalTokens = used,
            cacheRate = cacheRate,
            contextPercent = ctxPercent,
            showCost = settings.showCost,
            showUsage = settings.showUsage,
        )
    }

    /** 上下文占用详情弹窗（点击底部圆环触发） */
    private fun showContextDetail() {
        val c = conversation ?: run { toast("还没有对话"); return }
        val preset = Presets.byId(curPresetId)
        val modelOpt = preset.models.firstOrNull { it.id == curModel }
        val window = modelOpt?.contextWindow ?: 128_000

        var promptAll = 0
        var compAll = 0
        var cachedAll = 0
        c.messages.forEach { m ->
            promptAll += m.promptTokens
            compAll += m.completionTokens
            cachedAll += m.cachedTokens
        }
        val used = promptAll + compAll
        val pct = if (window > 0) used * 100.0 / window else 0.0
        val remain = (window - used).coerceAtLeast(0)

        val cost = runCatching {
            Pricing.estimate(
                presetId = curPresetId,
                modelId = curModel,
                inputMiss = (promptAll - cachedAll).coerceAtLeast(0),
                inputHit = cachedAll,
                output = compAll,
            ).total
        }.getOrDefault(0.0)

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
        }

        fun row(k: String, v: String, hl: Boolean = false) {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(7), 0, dp(7))
            }
            r.addView(TextView(this).apply {
                text = k
                textSize = 13.5f
                setTextColor(colors.onSurfaceVariant)
                layoutParams = LinearLayout.LayoutParams(dp(110), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            r.addView(TextView(this).apply {
                text = v
                textSize = 13.5f
                setTextColor(if (hl) colors.primary else colors.onSurface)
                if (hl) setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            box.addView(r)
        }

        row("模型", "${preset.name} · $curModel")
        row("上下文窗口", fmtNum(window))
        row("已使用", "${fmtNum(used)}（%.1f%%）".format(pct), hl = true)
        row("剩余可容纳", fmtNum(remain))
        row("输入 tokens", fmtNum(promptAll))
        row("输出 tokens", fmtNum(compAll))
        if (cachedAll > 0) {
            val rate = if (promptAll > 0) cachedAll * 100.0 / promptAll else 0.0
            row("缓存命中", "${fmtNum(cachedAll)}（%.0f%%）".format(rate))
        }
        row("累计费用", if (cost > 0) "¥%.4f".format(cost) else "--")
        row("消息条数", "${c.messages.size} 条")

        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = (pct * 10).toInt().coerceIn(0, 1000)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6)
            ).apply { topMargin = dp(10); bottomMargin = dp(6) }
        }
        box.addView(bar)

        if (pct >= 75) {
            box.addView(TextView(this).apply {
                text = if (pct >= 90) "上下文即将耗尽，建议新建对话" else "上下文占用较高，长回答可能被截断"
                textSize = 12f
                setTextColor(if (pct >= 90) colors.error else colors.warning)
                setPadding(0, dp(6), 0, 0)
            })
        }

        WeilianSheetDialog.showDialog(
            this,
            title = "上下文详情",
            contentCustom = box,
            confirmText = "知道了",
            cancelText = "",
        )
    }

    private fun fmtNum(n: Int): String = when {
        n >= 1_000_000 -> "%.2fM".format(n / 1_000_000.0)
        n >= 1000 -> "%.1fK".format(n / 1000.0)
        else -> n.toString()
    }

    private fun finishStream(ok: Boolean, err: String?, stopped: Boolean = false) {
        // 【14.0】收尾是唯一出口：两个看门狗都必须在这里停掉，
        // 否则会话结束 90 秒后它们还会触发一次，把已经正常结束的
        // 那一轮覆盖成「超时失败」。
        cancelIdleWatchdog()
        cancelToolWatchdog()
        // 【14.5】收尾：清掉「未闭合工具标记」状态
        toolMarkerStart = -1

        val elapsed = System.currentTimeMillis() - streamStartAt
        val thinking = if (firstTokenAt > 0) firstTokenAt - streamStartAt else 0
        thinkingHost.removeAllViews()

        // 联网搜索没生效时要说清楚原因，别让用户对着「开关是开的、结果没搜索」瞎猜。
        // 放在这里而不是请求前，是因为 API 组合的状态在请求组装完才确定。
        runCatching {
            val why = api.unsupportedWebSearch
            if (why.isNotBlank() && settings.webSearchEnabled) {
                WeilianToast.warn(
                    this,
                    "联网搜索未生效：$why。把组合里的搜索供应商设成与对话同一家即可。"
                )
            }
        }
        // 结束时要重算统计（本轮 token 已落盘）
        cachedMsgCount = -1
        streamRenderPending = false

        val c = conversation
        if (c != null) {
            // 【14.5】收尾时统一清掉残留标记：流在工具标记处断掉 / 标记格式不对时，
            // 气泡里绝不能留下 [[TOOL: ...]] 或 [[SEARCH: ...]] 原文
            val partial = runCatching {
                chat.api.manyi.com.core.agent.ToolProtocol.strip(
                    PromptBuilder.stripSearchMarker(streamBuf.toString())
                )
            }.getOrDefault(streamBuf.toString())
            store.updateLastAssistant(c.id) {
                val finalContent = when {
                    partial.isNotBlank() -> partial            // 有内容就保留（含停止）
                    ok -> ""                                   // 正常但空响应
                    stopped -> "（已停止生成）"
                    else -> {
                        // 清单第 20 项：把原始错误翻译成人话，
                        // 先说结论，再说原因，最后给建议
                        //
                        // ⚠️ 渠道预设的鉴权在 ChannelVault 里按账号存，
                        // buildConfig().apiKey 永远是空的。如果不排除渠道，
                        // 任何渠道错误都会被翻译成「还没有填写 API Key」，
                        // 把真正的失败原因（限流、凭据失效等）整个盖掉。
                        val isChannelPreset =
                            chat.api.manyi.com.core.auth.ChannelPresets.isChannel(curPresetId)
                        val hasKey = isChannelPreset || runCatching {
                            buildConfig().apiKey.isNotBlank()
                        }.getOrDefault(true) || curPresetId == "ollama"
                        // HTTP 码不单独传：网络异常没有码，
                        // ErrorExplain 会从错误文本里自己识别关键特征
                        ErrorExplain.analyze(err ?: "", 0, hasKey).toMessage()
                    }
                }
                // 把这次的结果也写进版本列表，否则切到旧版本后就回不到新版本了
                val newVersion = MessageVersion(
                    content = finalContent,
                    reasoning = reasonBuf.toString(),
                    model = curModel,
                    createdAt = it.createdAt,
                    elapsedMs = elapsed,
                    thinkingMs = thinking,
                )
                val merged = ArrayList(it.alternatives)
                // 【13.9 修复】重新生成不再覆盖当前版本，而是**追加**一个新版本。
                //
                // 原来这里是：
                //   if (merged.size > it.activeVersion) merged[it.activeVersion] = newVersion
                //   else merged.add(newVersion)
                //   activeVersion = merged.size - 1
                //
                // 两个问题叠在一起，表现就是「多次重新生成后切换模块不见了」：
                //
                //  ① 用户切到第 1 版再点重新生成时，activeVersion=0 且
                //     alternatives.size>0 → 新回答**覆盖掉了第 1 版**。
                //     用户原本想看「另一种写法」，结果旧的那一版直接没了。
                //  ② activeVersion 每次都强制写成「最后一个」，
                //     所以哪怕版本列表还在，指针也永远跳回最新，
                //     看起来就像「切换没生效」。
                //
                // 正确语义：重新生成 = 在版本列表里**再追加一条**，
                // 然后把指针指向这条新版本（用户刚等到它，理应看它）。
                // 旧版本一条都不动 —— 那才是「保留多个版本」的意义。
                merged.add(newVersion)
                it.copy(
                    elapsedMs = elapsed,
                    thinkingMs = thinking,
                    // 用户主动停止不算错误；空响应算错误
                    error = !ok && !stopped && partial.isBlank(),
                    content = finalContent,
                    reasoning = reasonBuf.toString(),
                    alternatives = merged,
                    // 指向刚生成的这一版（末位），而不是「size-1」这种
                    // 依赖上一步是否覆盖的隐式结果
                    activeVersion = merged.lastIndex,
                    // 【12.1】把本轮的工具步骤落盘。
                    // 不存的话，重进对话就只剩结果、看不到过程，
                    // 用户会觉得「这文件哪来的」。
                    toolSteps = toolSteps.map {
                        chat.api.manyi.com.core.model.ToolStepRecord(
                            tool = it.tool,
                            ok = it.ok,
                            summary = it.summary,
                        )
                    },
                )
            }
            conversation = store.load(c.id)
            // 一轮结束：
            //  · 内联时间线移除（步骤已经存进消息的 toolSteps 字段，
            //    重新渲染时会由 MessageBubbleBuilder 画成折叠卡片）；
            //  · 队列清空，避免残留影响下一轮。
            cancelToolWatchdog()
            queuedToolCalls.clear()
            inlineStepsView?.let { v ->
                if (::messagesHost.isInitialized) messagesHost.removeView(v)
            }
            inlineStepsView = null
            toolStepsHost?.removeAllViews()
            toolStepsHost?.visibility = android.view.View.GONE
        }
        // 记录用量（成功或有 token 才记）
        if (c != null) {
            val last = conversation?.messages?.lastOrNull { it.isAssistant }
            if (last != null && (last.promptTokens > 0 || last.completionTokens > 0)) {
                runCatching {
                    usage.add(
                        presetId = curPresetId,
                        model = curModel,
                        prompt = last.promptTokens,
                        completion = last.completionTokens,
                        cached = last.cachedTokens,
                        failed = !ok && !stopped,
                        conversationTitle = c.title,
                    )
                }
            }
        }
        streamConvId = null
        streamMsgId = null
        // 流式结束，释放增量渲染器（它持有整段块缓存，留着白占内存）
        streamMd = null
        streamRowSig = ""
        renderMessages()
        setBusy(false)
        // 结束后刷新状态栏：流式期间的估算值要换成真实 usage
        statusTick = 0
        refreshStatusBar(streaming = false)
    }

    private fun setBusy(b: Boolean) {
        busy = b
        sendBtn.isEnabled = true
        if (b) {
            sendBtn.setImageResource(R.drawable.ic_stop)
            sendBtn.setColorFilter(colors.error)
        } else {
            sendBtn.setImageResource(R.drawable.ic_send_plane)
            sendBtn.setColorFilter(colors.onPrimary)
        }
    }

    /**
     * 停止生成：取消网络请求，保留已生成内容。
     */
    private fun stopGeneration() {
        if (!busy) return
        streamCancelled = true
        api.cancel()
        thinkingHost.removeAllViews()
        finishStream(ok = false, err = null, stopped = true)
    }

    // ---------------- 配置 ----------------

    /**
     * 把附件里的 fileId 还原成 base64。
     *
     * 只处理带图片的消息；找不到文件时跳过该图（不影响文字发送），
     * 这样即便用户手动清理了 files/attach 也不会让整轮请求失败。
     */
    private fun hydrateImages(messages: List<ChatMessage>): List<ChatMessage> {
        return messages.map { m ->
            if (m.attachments.none { it.kind == "image" }) return@map m
            val restored = m.attachments.map { a ->
                if (a.kind == "image" && a.base64.isBlank() && a.fileId.isNotBlank()) {
                    val b64 = AttachmentStore.load(this, a.fileId)
                    if (b64 != null) a.copy(base64 = b64) else a
                } else a
            }
            m.copy(attachments = restored)
        }
    }

    /** 解析联网搜索该用哪家供应商。
     *
     * 组合里配了搜索供应商就用它（API 组合功能），
     * 没配则返回 null，由 ApiClient 回落到对话供应商自己。
     */
    private fun resolveSearchPreset(): ProviderPreset? {
        if (!settings.webSearchEnabled) return null
        return runCatching {
            val combo = comboStore.load()
            if (!combo.hasSearchOverride) return null
            val p = Presets.byId(combo.searchPresetId)
            if (p.webTool) p else null
        }.getOrNull()
    }

    /**
     * 联网搜索桥（13.3）。
     *
     * 工具层（core.agent）不该知道渠道配置、API Key 这些事 ——
     * 那些都在 ui / store 层。所以用这个闭包把「能不能搜、怎么搜」注入进去。
     *
     * 返回 null 表示**当前不具备联网能力**（开关关着），
     * 这时 web_search 会明确回「不可用」，而不是假装搜过再编答案。
     */
    private fun buildNetBridge(): ((String) -> chat.api.manyi.com.core.agent.ToolExecutor.NetResult)? {
        if (!settings.webSearchEnabled) return null
        return { query ->
            runCatching {
                val owner = resolveSearchPreset() ?: Presets.byId(curPresetId)
                val res = chat.api.manyi.com.core.search.SearchRunner.search(
                    owner = owner,
                    query = query,
                    settings = settings,
                    vault = vault,
                )
                when {
                    res == null -> chat.api.manyi.com.core.agent.ToolExecutor.NetResult(
                        false, "搜索词为空"
                    )
                    res.ok -> chat.api.manyi.com.core.agent.ToolExecutor.NetResult(true, res.digest)
                    else -> chat.api.manyi.com.core.agent.ToolExecutor.NetResult(
                        false, res.error.ifBlank { "上游没有返回任何内容" }
                    )
                }
            }.getOrElse { t ->
                chat.api.manyi.com.core.agent.ToolExecutor.NetResult(
                    false, t.message ?: "搜索请求异常"
                )
            }
        }
    }

    /**
     * 交付桥（13.3）。
     *
     * `present_file` 调到这里，把文件记成这条对话的交付物，
     * 界面就会给它一张带「打开」的卡片。
     *
     * @return null 表示成功；非空是失败原因（回给模型自己修）
     */
    private fun buildDeliverBridge(convId: String): (String, String) -> String? = { path, _ ->
        runCatching {
            val f = workspaceFs().resolve(path)
            if (!f.isFile) {
                "文件不存在：$path"
            } else {
                store.addDeliverable(
                    convId,
                    chat.api.manyi.com.core.model.Deliverable(
                        path = path.trimStart('/', '\\'),
                        name = f.name,
                        bytes = f.length(),
                        createdAt = System.currentTimeMillis(),
                    )
                )
                conversation = store.load(convId) ?: conversation
                null
            }
        }.getOrElse { it.message ?: "标记交付物失败" }
    }

    private fun buildConfig(): ProviderConfig {
        val preset = Presets.byId(curPresetId)
        val profile = settings.loadProfiles().firstOrNull {
            it.presetId == curPresetId || it.id == curPresetId
        }
        val baseUrl = profile?.baseUrl?.ifBlank { preset.baseUrl } ?: preset.baseUrl
        val keyRef = profile?.apiKeyRef ?: "key_$curPresetId"
        val apiKey = vault.get(keyRef).ifBlank { vault.get("key_$curPresetId") }

        // 思考强度：用校正后的值，避免跨模型串档（详见 resolveEffortFor）
        val effort = resolveEffortFor(preset)

        return ProviderConfig(
            presetId = curPresetId,
            baseUrl = baseUrl,
            apiKey = apiKey,
            model = curModel,
            thinkingEnabled = settings.thinkingEnabled,
            effort = effort,
            stream = true,
            temperature = settings.temperature.toDouble(),
            maxTokens = settings.maxTokens,
            webSearch = settings.webSearchEnabled,
        )
    }

    private fun toast(msg: String) {
        // 后台线程调用时切回主线程，避免崩溃
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            WeilianToast.show(this, msg)
        } else {
            ui.post {
                runCatching {
                    WeilianToast.show(this, msg)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        api.release()
        speaker.stop()
        speaker.release()
        apiTts.release()
        // 清理后台线程池与未处理的回调
        ui.removeCallbacksAndMessages(null)
        runCatching { bgPool.shutdownNow() }
    }

    // ================= 语音 =================

    /**
     * 壁纸上的遮罩色。
     *
     * 插画背景颜色很花，不蒙一层就看不清文字。
     * 亮色模式用白色蒙，深色模式用黑色蒙；
     * dim 参数（0~100）控制浓淡，默认给 55% 左右，能看清字又不至于把画压死。
     */
    private fun veilColor(dim: Int): Int {
        val dark = WeilianTheme.isDark(this)
        val base = if (dark) 0x000000 else 0xFFFFFF
        // dim 未设置（0）时给一个合理的默认值
        val strength = if (dim <= 0) 0.55f else (dim / 100f).coerceIn(0f, 0.95f)
        val a = (255 * strength).toInt().coerceIn(0, 255)
        return (a shl 24) or base
    }

    /** 应用聊天背景（内置壁纸 / 纯色 / 本地图片） */
    private fun applyChatBackground(root: LinearLayout) {
        // 统一走 PageBackground，显式指定 Slot.CHAT
        chat.api.manyi.com.ui.design.PageBackground.apply(
            this, root, chat.api.manyi.com.ui.design.PageBackground.Slot.CHAT
        )
    }
}
