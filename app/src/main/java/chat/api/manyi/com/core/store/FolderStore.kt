package chat.api.manyi.com.core.store

import android.content.Context
import chat.api.manyi.com.core.model.ChatFolder
import org.json.JSONArray
import org.json.JSONObject

/**
 * 会话文件夹存储
 * 支持新建 / 重命名 / 删除 / 排序
 *
 * 【12.0】文件夹不再只是「对话分组」，它同时是一个**工作区**：
 * 每个文件夹对应磁盘上一块独立的地盘（`WorkspaceStore`），
 * 模型只能在所属文件夹的工作区里读写文件。
 *
 * 所以这里的 add / delete 都要联动工作区：
 *  · add    → 建目录
 *  · delete → 连文件一起清掉（按需求）
 *
 * 联动放在这一层而不是 UI 层，是为了保证「任何调用方删文件夹
 * 都会清掉文件」—— 删文件夹的入口有好几个（抽屉长按、批量操作），
 * 靠每个入口自己记得清是不可靠的。
 */
class FolderStore(context: Context) {

    private val sp = context.getSharedPreferences("chatsuper_folders", Context.MODE_PRIVATE)

    /** 工作区存储，用于联动建 / 删目录 */
    private val workspaces = chat.api.manyi.com.core.workspace.WorkspaceStore(context)

    fun list(): List<ChatFolder> {
        val raw = sp.getString("folders", "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let {
                    ChatFolder(
                        id = it.optString("id", ""),
                        name = it.optString("name", ""),
                        emoji = it.optString("emoji", ""),
                        order = it.optInt("order", 0),
                    )
                }
            }.sortedBy { it.order }
        }.getOrDefault(emptyList())
    }

    fun save(list: List<ChatFolder>) {
        val arr = JSONArray()
        list.forEachIndexed { idx, f ->
            arr.put(JSONObject().apply {
                put("id", f.id)
                put("name", f.name)
                put("emoji", f.emoji)
                put("order", idx)
            })
        }
        sp.edit().putString("folders", arr.toString()).apply()
    }

    fun add(name: String, emoji: String = ""): ChatFolder {
        val list = list().toMutableList()
        val f = ChatFolder(
            id = java.util.UUID.randomUUID().toString(),
            name = name.ifBlank { "新文件夹" },
            emoji = emoji,
            order = list.size,
        )
        list.add(f)
        save(list)
        // 同步建出工作区目录：模型在这个文件夹里随时可以写文件，
        // 不必等到第一次写才懒创建（否则「工作区在哪」这件事会很不直观）
        runCatching { workspaces.ensure(f.id) }
        return f
    }

    fun rename(id: String, newName: String) {
        save(list().map { if (it.id == id) it.copy(name = newName) else it })
    }

    /**
     * 删除文件夹 —— **连同它的工作区文件一起**。
     *
     * 需求明确要求这个行为：文件夹就是一个工作区，
     * 删掉文件夹却把文件留在磁盘上，那些文件就再也没人能找到、也没人能管，
     * 只会白占空间。
     *
     * 顺序很重要：先删文件再删记录。反过来的话，
     * 如果删文件时崩了，就会留下一个「记录没了、目录还在」的孤儿目录，
     * 谁都看不到它，也就永远清不掉。
     */
    fun delete(id: String) {
        runCatching { workspaces.deleteWorkspace(id) }
        save(list().filterNot { it.id == id })
    }

    fun move(id: String, delta: Int) {
        val list = list().toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return
        val target = (idx + delta).coerceIn(0, list.size - 1)
        if (target == idx) return
        val item = list.removeAt(idx)
        list.add(target, item)
        save(list)
    }
}
