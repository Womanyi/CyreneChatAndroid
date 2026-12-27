package chat.api.manyi.com.core.agent

/**
 * 工具权限模式
 *
 * 这个枚举是「模型能对这世界做什么」的唯一开关，
 * 挂在聊天页联网搜索旁的胶囊里，用户随时可切。
 *
 * ## 为什么需要四档而不是「开 / 关」
 *
 * 「能不能动文件」和「能不能联网」是两件事，混在一个开关里
 * 会逼用户在不该给权限时也给。四档让风险可以分级：
 *
 *  · [READ_ONLY]    只读 —— 看资料、答问题，不改任何东西（含文件读取）
 *  · [WORKSPACE]    工作区修改 —— 写文件、删文件，但只在当前工作区内
 *  · [FULL]         完全权限 —— 越出工作区，动设备上的文件
 *  · [CHAT]         对话模式 —— 最保守，**只留联网**（搜索 / 调研 / 读网页 / 天气）
 *
 * 默认给 [READ_ONLY]：用户没主动放开之前，模型不能写盘。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
enum class ToolPermission(
    val id: String,
    val label: String,
    val summary: String,
) {
    READ_ONLY(
        id = "read",
        label = "仅读取",
        summary = "可以看工作区里的文件，但不能改动任何东西",
    ),
    WORKSPACE(
        id = "workspace",
        label = "工作区修改",
        summary = "可以在当前工作区里写文件、删文件、压缩打包",
    ),
    FULL(
        id = "full",
        label = "完全权限",
        summary = "可以读写工作区以外的文件，请确认你信任这个模型",
    ),
    CHAT(
        id = "chat",
        label = "对话模式",
        // 【13.9】这一档的含义收紧了：原来它和「仅读取」完全一样，
        // 现在只保留联网类，不碰任何本地文件。
        summary = "只保留联网（搜索 / 调研 / 读网页），不碰本地文件",
    ),
    ;

    /** 能否写 / 删 / 压缩 —— 会改动磁盘 */
    val canMutate: Boolean
        get() = this == WORKSPACE || this == FULL

    /** 能否越出工作区 */
    val canEscapeWorkspace: Boolean
        get() = this == FULL

    /**
     * 能否联网搜索。
     *
     * 四档都允许 —— 搜索是「读互联网」，不碰本地磁盘，
     * 风险等级和读文件同级。真正需要限制的是写盘，那由 [canMutate] 管。
     */
    val canSearch: Boolean
        get() = true

    companion object {
        fun byId(id: String): ToolPermission =
            entries.firstOrNull { it.id == id } ?: READ_ONLY
    }
}
