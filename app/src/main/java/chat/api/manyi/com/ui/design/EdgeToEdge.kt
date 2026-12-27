package chat.api.manyi.com.ui.design

import android.app.Activity
import android.os.Build
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * 边到边适配（Android 15+ 强制）
 *
 * 关键点：
 *  - 只处理左右与顶部（displayCutout/系统栏），底部留给页面自己处理，
 *    否则子视图拿不到 ime() inset，键盘会盖住输入框。
 *  - 使用 CONSUMED 的副本向下传递，保证子视图仍能收到 ime inset。
 */
fun Activity.applyEdgeToEdge() {
    runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                window.decorView.systemUiVisibility or
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        }

        val content = findViewById<View>(android.R.id.content) ?: return

        ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                        WindowInsetsCompat.Type.displayCutout()
            )
            // 只吃左右和顶部，底部交给页面处理（输入框需要 ime inset）
            v.setPadding(bars.left, bars.top, bars.right, 0)
            // 保持 insets 继续向下派发，子视图才能拿到 ime()
            insets
        }

        // 键盘模式：EdgeToEdge 下必须自己处理 resize
        window.setSoftInputMode(
            android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
        )
    }
}
