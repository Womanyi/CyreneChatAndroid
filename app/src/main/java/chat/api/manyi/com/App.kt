package chat.api.manyi.com

import android.app.Application
import android.os.Build
import chat.api.manyi.com.core.security.ApiKeyVault
import chat.api.manyi.com.core.store.SettingsStore
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Chatsuper Application
 *
 * 开发者：ManYi（LuLu）
 * 邮箱：womanyi2023@outlook.com
 */
class App : Application() {

    companion object {
        const val AUTHOR = "ManYi（LuLu）"
        const val EMAIL = "womanyi2023@outlook.com"
        const val VERSION_NAME = "14.7.2"

        lateinit var instance: App
            private set
    }

    lateinit var settings: SettingsStore
        private set

    lateinit var vault: ApiKeyVault
        private set

    override fun onCreate() {
        super.onCreate()

        // 最优先安装崩溃捕获，保证任何后续异常都能落盘
        installCrashHandler()

        instance = this
        runCatching {
            settings = SettingsStore(this)
            vault = ApiKeyVault(this)
            // 表格布局偏好要在第一次渲染消息之前挂上，否则首屏表格
            // 会因为拿不到 Context 而永远走默认值
            chat.api.manyi.com.core.md.TableLayoutPref.attach(this)
            // 【11.1 第 3 项】保证至少有一个默认文件夹。
            //
            // 只在「一个都还没有」时建 —— 用户把默认的删了、自己建了别的，
            // 不该再给他塞回来一个。所以判断依据是 list().isEmpty()，
            // 而不是「叫默认的那个存不存在」。
            runCatching {
                val fs = chat.api.manyi.com.core.store.FolderStore(this)
                if (fs.list().isEmpty()) fs.add("默认")
            }
        }.onFailure { logCrash("init stores", it) }

        // 本地网关：按上次保存的设置自动拉起。
        //
        // 放在子线程：起 ServerSocket + 解析网卡地址是阻塞操作，
        // 在 onCreate 里同步做会拖慢冷启动（首屏白屏更久）。
        // 用户没开启时 apply() 会立刻返回，代价可以忽略。
        Thread {
            runCatching {
                chat.api.manyi.com.core.gateway.GatewayManager.apply(this)
            }.onFailure { logCrash("start gateway", it) }
        }.apply { isDaemon = true }.start()

        // TRAE 老账号昵称修复：补一次 GetUserInfo 拿脱敏手机号/邮箱，
        // 让同一个渠道挂多个账号时在界面上能区分开（ScreenName 是默认名，
        // 区分不出来）。放子线程：网络请求不拖慢冷启动，失败也不影响使用。
        Thread {
            runCatching {
                val manager = chat.api.manyi.com.core.auth.ChannelManager(this)
                val repaired = chat.api.manyi.com.core.auth.TraeUserInfo.repairNicknames(manager)
                if (repaired.isNotEmpty()) {
                    android.util.Log.i("App", "TRAE 修复了 ${repaired.size} 个账号的显示名")
                }
            }.onFailure { logCrash("repair trae nicknames", it) }
        }.apply { isDaemon = true }.start()
    }

    /** 崩溃日志文件 */
    fun crashFile(): File = File(filesDir, "last_crash.txt")

    private fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { writeCrash(throwable) }
            prev?.uncaughtException(thread, throwable)
        }
    }

    private fun writeCrash(t: Throwable) {
        val sw = StringWriter()
        PrintWriter(sw).use { t.printStackTrace(it) }
        val head = buildString {
            append("time: ")
            append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
            append("\ndevice: ")
            append("${Build.MANUFACTURER} ${Build.MODEL}")
            append("\nandroid: ")
            append(Build.VERSION.RELEASE)
            append(" (API ${Build.VERSION.SDK_INT})")
            append("\napp: ")
            append(VERSION_NAME)
            append("\n\n")
        }
        runCatching { crashFile().writeText(head + sw.toString(), Charsets.UTF_8) }
    }

    private fun logCrash(tag: String, t: Throwable) {
        runCatching { writeCrash(t) }
    }
}
