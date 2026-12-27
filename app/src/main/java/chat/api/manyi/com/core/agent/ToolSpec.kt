package chat.api.manyi.com.core.agent

import org.json.JSONObject

/**
 * 工具定义
 *
 * 一个工具 = 名字 + 说明 + 参数表 + 需要什么权限。
 *
 * ## 说明为什么写成这个语气
 *
 * [description] 不是给用户看的，是**给模型看的**，它决定模型会不会用对。
 * 所以写「什么时候该用它」比写「它是什么」更有用 ——
 * 「想知道工作区里有哪些文件时用」比「列出文件」更能命中调用时机。
 *
 * ## 参数表为什么用 JSON Schema
 *
 * 因为要同时喂给两条通道：
 *  · 支持 function calling 的厂商直接发 `tools[]`，格式就是 JSON Schema
 *  · 渠道走正文标记兜底，也是把同一份 schema 塞进提示词让模型照着填
 *
 * 一份定义两处用，不维护两套。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
data class ToolSpec(
    /** 工具名，snake_case，模型按这个名字调用 */
    val name: String,
    /** 给模型看的一句话用途说明 */
    val description: String,
    /** 参数名 -> 说明（也用于生成提示词里的参数表） */
    val params: List<ToolParam>,
    /** 这个工具会改动磁盘吗 */
    val mutates: Boolean,
    /** 需要越出工作区吗 */
    val needsEscape: Boolean = false,
    /**
     * 工具分类（13.3 新增）。
     *
     * 对齐 DSH 的工具分组：文件 / 命令 / 联网 / 任务 / 记忆。
     * 提示词里按类分段列出，模型更容易建立「我有哪些手段」的整体印象，
     * 也让用户能一眼看出「这个应用能做什么」。
     */
    val category: String = "文件",
    /** 需要联网（受「联网搜索」总开关约束） */
    val needsNet: Boolean = false,
) {

    /** 生成 JSON Schema，给原生 function calling 用 */
    fun schema(): JSONObject = JSONObject().apply {
        put("type", "function")
        put("function", JSONObject().apply {
            put("name", this@ToolSpec.name)
            put("description", this@ToolSpec.description)
            put("parameters", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply {
                    params.forEach { p ->
                        put(p.name, JSONObject().apply {
                            put("type", p.type)
                            put("description", p.desc)
                            if (p.enumValues.isNotEmpty()) {
                                put("enum", org.json.JSONArray(p.enumValues))
                            }
                        })
                    }
                })
                val required = params.filter { it.required }.map { it.name }
                if (required.isNotEmpty()) {
                    put("required", org.json.JSONArray(required))
                }
            })
        })
    }

    /** 生成提示词里的典型用法示例 */
    fun usageLine(): String {
        val argExample = params.joinToString(", ") { p ->
            "\"${p.name}\": ${p.example}"
        }
        return "[[TOOL: $name {$argExample}]]"
    }

    /** 生成提示词里的参数说明块 */
    fun promptBlock(): String = buildString {
        append("· **").append(name).append("** — ").append(description).append('\n')
        params.forEach { p ->
            append("    - `").append(p.name).append("`（")
            append(if (p.required) "必填" else "可选")
            append("，" ).append(p.type).append("）：").append(p.desc).append('\n')
        }
    }
}

/**
 * 工具的一个参数。
 *
 * @param type JSON Schema 类型：string / integer / boolean / array
 */
data class ToolParam(
    val name: String,
    val type: String,
    val desc: String,
    val required: Boolean = true,
    /** 给提示词举例用的字面量，注意要带引号/裸值，按 type 区分 */
    val example: String = "\"\"",
    val enumValues: List<String> = emptyList(),
)
