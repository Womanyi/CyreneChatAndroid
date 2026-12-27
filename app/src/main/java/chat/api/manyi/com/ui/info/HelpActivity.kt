package chat.api.manyi.com.ui.info

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.*
import chat.api.manyi.com.ui.design.dp

/**
 * 帮助页
 * 内容内置，不依赖外部文件
 */
class HelpActivity : ScaledActivity() {

    private data class QA(val q: String, val a: String)

    private val faqs = listOf(
        QA("怎么开始使用？",
            "打开「设置 → API 配置」，展开任意服务商，填入你自己的 API Key 并保存。返回首页点右下角的「＋」新建对话即可。\n\n本应用不提供模型服务，你需要自行到各服务商官网申请 Key。"),
        QA("支持哪些服务商？",
            "内置 17 家：DeepSeek、小米 MiMo、OpenAI、Kimi、智谱 GLM、通义千问、豆包·方舟、百度文心、MiniMax、硅基流动、OpenRouter、腾讯混元、阶跃星辰、百川、讯飞星火、Ollama 本地、以及自定义 OpenAI 兼容接口。"),
        QA("可以同时配多个 API 吗？",
            "可以。在 API 配置页点「＋ 新建自定义配置」，给每套配置起名字。聊天页顶部点模型名即可在任意配置之间切换，切换立即生效。"),
        QA("API Key 安全吗？",
            "Key 使用 Android Keystore（AES-256-GCM）加密存储，本应用与其它应用都无法直接读取明文。Key 只在你发请求时本地解密，直连你填写的接口地址，不经过任何中间服务器。"),
        QA("为什么聊天记录里没有我之前的对话？",
            "对话仅保存在本机应用私有目录。如果卸载重装或清除应用数据，记录会被删除。建议定期用「设置 → 导出全部设置」备份。"),
        QA("费用统计准吗？",
            "费用按公开价格与 token 用量推算，仅供参考。DeepSeek 官方有高峰/空闲分时计价，本应用已按此规则计算。实际账单请以服务商控制台为准。"),
        QA("怎么重新生成回答？",
            "在 AI 回答下方的「↻」按钮。重新生成后旧版本会保留，用「‹ ›」可在多个版本间切换。"),
        QA("支持发图片吗？",
            "支持。点输入框左侧的「＋」→「图片」。注意：只有具备视觉能力的模型（如 deepseek-flash、GPT-5.1、GLM-5.3 等）才能理解图片。"),
        QA("上下文超限了怎么办？",
            "新建一个对话。或者在聊天页顶部切换到上下文窗口更大的模型。"),
        QA("导出备份包含什么？",
            "应用设置、API 配置、自定义模型、会话记录。可选包含 API 密钥——包含时必须先通过系统锁屏验证，且支持 AES-256 口令加密。"),
        QA("闪退了怎么办？",
            "崩溃信息会自动写入 Android/data/chat.api.manyi.com/files/last_crash.txt，包含机型、系统版本与完整堆栈。请把这个文件反馈给开发者。"),
        QA("Ollama 本地怎么连？",
            "手机与电脑需在同一局域网。把配置里的地址改成电脑的局域网 IP（如 http://192.168.1.100:11434/v1），模型名填你在 Ollama 里已 pull 的模型。"),
        QA("为什么联网搜索开不开都一样？",
            "11.0 起联网改成「被动调用」了：开关打开只代表「允许模型联网」，并不代表每句话都会去搜。模型会自己判断——问天气、问新闻它会搜，问「你好」或者让你改代码它就不搜，直接回答。所以很多日常问题感觉「开了也没搜」，其实是正常行为。需要确定它能搜时，直接在问题里说「帮我搜一下今天的……」即可。"),
        QA("报错看不懂怎么办？",
            "5.2 起错误会给出简单分析：先一句话结论，再说原因，最后给建议。常见的有「还没有填写 API Key」「密钥无效」「找不到这个模型」「请求太频繁」「上下文超长」「连不上服务商」六类，照着建议改一般就能解决。"),
        QA("深色模式切了但有些地方没变？",
            "5.2 改为纯运行时套色，全部颜色在打开页面时按当前主题重新计算。如果个别系统控件没跟上，退出重进一次即可。若仍有位置不对，请把截图和机型发给开发者。"),
        QA("自定义字体为什么代码块没变？",
            "这是有意为之：代码、公式、行内代码需要等宽字体才能对齐，被排除在自定义字体之外。其余正文、标题、设置项、弹窗都会跟着变。"),
        QA("可以只导出某一段对话吗？",
            "可以。进入聊天页，点顶栏最左边的「文件夹 + 上箭头」按钮，选「导出当前对话」，会存成 .md 文件。也可以选「导出全部对话」合并成一个文件。"),
        QA("多个对话能一起删吗？",
            "可以。在首页长按任意对话进入多选模式，勾选要处理的对话，底部会出现「移动到文件夹 / 删除 / 置顶」三个操作。"),
        QA("文件夹怎么整理？",
            "点首页副标题行的文件夹按钮打开抽屉，里面可以搜索、切换、新建文件夹。长按文件夹可重命名、删除、上下移动。与多选配合可以批量把对话挪进文件夹。"),
        QA("怎么按时间或标题排序？",
            "首页副标题行右侧有排序按钮。选「按时间 / 按标题 / 按文件夹」，再点一次同一项可切换正序倒序。置顶的对话永远排在最前面。"),
        QA("存储占用在哪里看？",
            "「设置 → 数据与迁移 → 存储占用」。会分别列出对话记录、附件、背景图片、自定义字体、语音缓存、崩溃日志各占多少，可以分项清理，也可以一键清空全部数据。"),
        QA("闪退后怎么把日志发给开发者？",
            "「设置 → 关于 → 导出错误报告」。会导出一个 txt，包含崩溃堆栈、设备信息和日志尾部。API Key 已自动脱敏。"),
        QA("如何给某个模型单独设上下文和价格？",
            "「设置 → API 与模型」，展开服务商，点模型行右侧的「⋯」，选「编辑参数」。可以改上下文窗口、输入/输出单价、是否支持视觉。改完的费用统计会立刻按新价算。"),
    )

    private lateinit var colors: WeilianTokens.Colors

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        applyEdgeToEdge()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }
        root.addView(weilianTopBar(this, colors, "使用说明", onBack = { finish() }))

        val host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(14), dp(28))
        }

        faqs.forEach { qa -> host.addView(qaCard(qa)) }

        host.addView(TextView(this).apply {
            text = "还有问题？\n开发者：ManYi（LuLu）· womanyi2023@outlook.com"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant.alpha(0.75f))
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.6f)
            setPadding(dp(8), dp(24), dp(8), 0)
        })

        val scroll = ScrollView(this).apply { addView(host) }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)
    }

    private fun qaCard(qa: QA): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surface, dp(16).toFloat(),
                dp(1).toFloat(), colors.outlineVariant
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

        card.addView(TextView(this).apply {
            text = qa.q
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.primary)
            setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(0f, 1.4f)
        })

        val answer = TextView(this).apply {
            text = qa.a
            textSize = WeilianTokens.Type.LABEL
            setTextColor(colors.onSurface)
            setLineSpacing(0f, 1.7f)
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        card.addView(answer)

        card.addView(TextView(this).apply {
            text = "展开"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.primary.alpha(0.8f))
            setPadding(0, dp(6), 0, 0)
        })

        var expanded = false
        card.setOnClickListener {
            expanded = !expanded
            answer.visibility = if (expanded) View.VISIBLE else View.GONE
            (card.getChildAt(2) as TextView).text = if (expanded) "收起" else "展开"
        }
        return card
    }
}
