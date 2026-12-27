package chat.api.manyi.com.core.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * 公共存储访问权限（13.3）
 *
 * ## 为什么需要它
 *
 * 「完全权限」那一档承诺的是「能读写设备上的其他文件」——
 * 用户心里的「其他文件」是下载、文档、照片这些**公共存储**里的东西。
 *
 * Android 11 起，访问公共存储要两样东西：
 *
 *  · 读公共目录 —— `READ_EXTERNAL_STORAGE`（运行时权限）
 *  · 写公共目录 —— `MANAGE_EXTERNAL_STORAGE`（在系统设置里手动授予）
 *
 * 后者没有运行时弹窗，只能跳到系统设置页让用户手动开。
 * 所以这个类只做两件事：
 *  ① 告诉调用方「现在缺哪一样」
 *  ② 给出对应的跳转入口
 *
 * ## 为什么不给「完全权限」自动跳转
 *
 * 跳系统设置会打断对话，而且用户未必想给。所以：
 * 权限**在用的时候才提示**，不主动打断。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object StoragePermissions {

    /** 权限状态 */
    enum class State {
        /** 全都有 */
        GRANTED,

        /** 缺「所有文件访问」—— 需要去系统设置手动开 */
        NEEDS_ALL_FILES,

        /** 缺普通读写权限 —— 可以弹窗申请 */
        NEEDS_RUNTIME,
    }

    /**
     * 当前权限状态。
     *
     * @param context 任意 Context
     * @param askRuntime 是否把「缺普通权限」也当成需要处理
     *        （检查时传 false：普通权限在 Android 13+ 已基本不需要）
     */
    fun state(context: Context, askRuntime: Boolean = false): State {
        val hasAllFiles = hasAllFilesAccess(context)
        if (!hasAllFiles) return State.NEEDS_ALL_FILES

        // Android 13+ 用细分媒体权限；13 以下用 READ_EXTERNAL_STORAGE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val read = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.READ_MEDIA_IMAGES
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!read && askRuntime) return State.NEEDS_RUNTIME
        } else {
            val read = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.READ_EXTERNAL_STORAGE
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!read && askRuntime) return State.NEEDS_RUNTIME
        }
        return State.GRANTED
    }

    /** 是否已获得「所有文件访问」 */
    fun hasAllFilesAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true
        return runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                "android.permission.MANAGE_EXTERNAL_STORAGE"
            ) == "granted"
        }.getOrDefault(false)
    }

    /**
     * 跳到系统的「所有文件访问」设置页。
     *
     * 这个权限没有运行时弹窗，只能让用户手动开 ——
     * 所以跳转时要说清楚为什么，不然用户会莫名其妙。
     */
    fun openAllFilesSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + context.packageName),
            )
            // 有些设备没有这个精确的 Activity，退到总设置页
            if (intent.resolveActivity(context.packageManager) == null) {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } else {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            true
        }.getOrDefault(false)
    }

    /** 需要申请的运行时权限（Android 13+ 是媒体权限） */
    fun runtimePermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                android.Manifest.permission.READ_MEDIA_IMAGES,
                android.Manifest.permission.READ_MEDIA_VIDEO,
                android.Manifest.permission.READ_MEDIA_AUDIO,
            )
        } else {
            arrayOf(
                android.Manifest.permission.READ_EXTERNAL_STORAGE,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
            )
        }

    /** 给用户看的一句话说明 */
    fun explain(): String =
        "要读写设备上的公共文件（下载、文档、照片），系统需要你授予两项权限：\n\n" +
            "① 「所有文件访问」—— 需要在系统设置里手动打开\n" +
            "② 「照片和视频」等媒体权限 —— 在弹窗里点允许即可\n\n" +
            "不想给也没关系：「工作区修改」那一档已经足够写代码、存报告、打包交付。"
}
