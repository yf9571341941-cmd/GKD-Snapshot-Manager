package com.yf.gkdmanager

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

internal object ArkResponsesClient {
    const val MODEL_ID = "doubao-seed-2-2-turbo-261215"
    private const val ENDPOINT = "https://ark.cn-beijing.volces.com/api/v3/responses"
    @Volatile private var quotaBlocked = false
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .build()

    data class Result(val text: String, val quotaExhausted: Boolean = false)

    fun testConnection(apiKey: String): Result = request(apiKey,
        "请仅回复：连接成功。")

    /** Sends only a small structural diagnostic; no screenshot, API key, or subscription token is included. */
    fun analyzeAmbiguity(apiKey: String, packageName: String, nodes: List<SnapshotNode>, targetIds: Set<Int>): Result {
        val selected = nodes.filter { it.id in targetIds }.take(20)
        val nodeById = nodes.associateBy { it.id }
        val payload = JsonArray()
        selected.forEach { node ->
            val chain = mutableListOf<JsonObject>()
            var current: SnapshotNode? = node
            var depth = 0
            while (current != null && depth < 6) {
                chain += JsonObject().apply {
                    addProperty("id", current.id)
                    addProperty("class", current.className)
                    addProperty("viewId", current.viewId)
                    addProperty("text", current.text)
                    addProperty("description", current.desc)
                    addProperty("clickable", current.clickable)
                    addProperty("visible", current.visible)
                    addProperty("bounds", current.bounds?.toString())
                }
                current = current.parentId?.let { nodeById[it] }
                depth++
            }
            payload.add(JsonObject().apply {
                addProperty("selectedNodeId", node.id)
                add("ancestorChain", JsonArray().also { a -> chain.forEach { a.add(it) } })
            })
        }
        val prompt = """
            你是 Android 无障碍快照结构分析助手。请分析这些已选节点的父子层级是否足以区分目标。
            应用包名：$packageName
            节点数据：$payload
            只输出简体中文结论。必须区分“快照数据能证明的事实”和“无法确定的内容”。
            不要编造属性、节点、GKD 选择器或点击行为；不要建议绕过唯一性校验。
            对每个 selectedNodeId 说明最近可点击祖先、当前歧义可能来自哪里，以及还缺少什么信息。
        """.trimIndent()
        return request(apiKey, prompt)
    }

    private fun request(apiKey: String, prompt: String): Result {
        require(apiKey.isNotBlank()) { "请先填写火山方舟 API Key" }
        check(!quotaBlocked) { "火山方舟额度已触发保护，本次运行期间已暂停云端请求；请检查额度后重新启动 App。" }
        val input = JsonArray().apply {
            add(JsonObject().apply {
                addProperty("role", "user")
                add("content", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("type", "input_text")
                        addProperty("text", prompt)
                    })
                })
            })
        }
        val body = JsonObject().apply {
            addProperty("model", MODEL_ID)
            addProperty("stream", false)
            add("input", input)
        }.toString()
        val request = Request.Builder().url(ENDPOINT)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val quota = response.code == 429 || response.code == 402 ||
                    raw.contains("quota", true) || raw.contains("insufficient", true) ||
                    raw.contains("免费额度", true)
                val message = when {
                    quota -> "火山方舟额度或调用频率受限，已停止本次云端请求；请检查方舟额度。"
                    response.code == 401 || response.code == 403 -> "火山方舟认证失败，请检查 App 中保存的 API Key。"
                    else -> "火山方舟请求失败（HTTP ${response.code}），已回退本地解析。"
                }
                if (quota) quotaBlocked = true
                throw ArkRequestException(message, quota)
            }
            val root = JsonParser.parseString(raw).asJsonObject
            val output = root.getAsJsonArray("output") ?: JsonArray()
            val texts = mutableListOf<String>()
            output.forEach { item ->
                val content = runCatching { item.asJsonObject.getAsJsonArray("content") }.getOrNull() ?: return@forEach
                content.forEach { part ->
                    val obj = runCatching { part.asJsonObject }.getOrNull() ?: return@forEach
                    if (obj.get("type")?.asString == "output_text") {
                        obj.get("text")?.takeIf { it.isJsonPrimitive }?.asString?.let(texts::add)
                    }
                }
            }
            val text = texts.joinToString("\n").trim()
            if (text.isBlank()) throw IllegalStateException("方舟已响应，但没有返回可读取的文本；已保留本地解析结果。")
            return Result(text)
        }
    }
}

internal class ArkRequestException(message: String, val quotaExhausted: Boolean) : IllegalStateException(message)
