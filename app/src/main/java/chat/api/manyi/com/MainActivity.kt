package chat.api.manyi.com

import android.content.Intent
import android.os.Bundle
import android.util.Log
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.chat.ConversationListActivity
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.applyEdgeToEdge

/**
 * 启动入口
 *
 * 开发者：ManYi（LuLu）· womanyi2023@outlook.com
 */
class MainActivity : ScaledActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyEdgeToEdge()
        runCatching { WeilianTheme.applyChrome(this) }
            .onFailure { Log.w("Chatsuper", "applySystemBars failed: ${it.message}") }

        try {
            val done = getSharedPreferences(
                chat.api.manyi.com.ui.info.TutorialActivity.PREF, MODE_PRIVATE
            ).getBoolean(chat.api.manyi.com.ui.info.TutorialActivity.KEY_DONE, false)
            val target = if (done) ConversationListActivity::class.java
                         else chat.api.manyi.com.ui.info.TutorialActivity::class.java
            startActivity(Intent(this, target))
        } catch (t: Throwable) {
            Log.e("Chatsuper", "failed to start ConversationListActivity", t)
        }
        finish()
    }
}
