package com.yf.gkdmanager

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

internal data class GkdCertificationReport(
    val online: Boolean,
    val passed: Boolean,
    val checkedRules: Int,
    val sources: List<String>,
    val errors: List<String>,
    val warnings: List<String>
) {
    fun displayText(): String = buildString {
        appendLine(if (passed) "联网规范认证通过" else if (!online) "联网认证未完成" else "认证未通过")
        appendLine("检查规则：$checkedRules 条")
        if (sources.isNotEmpty()) appendLine("已同步官方资料：${sources.joinToString("、")}")
        errors.forEach { appendLine("失败：$it") }
        warnings.forEach { appendLine("提示：$it") }
        appendLine("说明：此认证检查官方规范、规则结构和选择器基础语法；不能代替在目标应用中的真实触发测试。")
    }
}

internal object GkdRuleCertification {
    private const val SUBSCRIPTION_DOC = "https://gkd.li/guide/subscription"
    private const val SELECTOR_DOC = "https://gkd.li/guide/selector"
    private const val RULE_API_DOC = "https://gkd.li/api/interfaces/rawruleprops"
    private const val GROUP_API_DOC = "https://gkd.li/api/interfaces/rawappgroup"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(70, TimeUnit.SECONDS)
        .build()

    fun certify(items: List<StagedRule>): GkdCertificationReport {
        if (items.isEmpty()) {
            return GkdCertificationReport(false, false, 0, emptyList(), listOf("没有可认证的规则"), emptyList())
        }

        val docs = listOf(
            SUBSCRIPTION_DOC to "订阅规则",
            SELECTOR_DOC to "选择器规范",
            RULE_API_DOC to "规则字段 API",
            GROUP_API_DOC to "规则组 API"
        )
        val sources = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        docs.forEach { (url, label) ->
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "GKD-Snapshot-Manager/0.3")
                    .get()
                    .build()
                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful || body.isBlank()) {
                        errors += "无法读取 GKD 官方$label（HTTP ${response.code}）"
                    } else {
                        val markerPresent = when (label) {
                            "订阅规则" -> body.contains("JSON5", true) && body.contains("apps", true)
                            "选择器规范" -> body.contains("选择器", true) && body.contains("操作符", true)
                            "规则字段 API" -> body.contains("matches", true) && body.contains("anyMatches", true)
                            else -> body.contains("rules", true) && body.contains("RawAppGroup", true)
                        }
                        if (markerPresent) sources += label
                        else errors += "GKD 官方${label}页面内容异常，无法确认规范版本"
                    }
                }
            } catch (t: Throwable) {
                errors += "连接 GKD 官方${label}失败：${t.message ?: "网络异常"}"
            }
        }

        items.forEachIndexed { index, item ->
            val prefix = "${item.appName} / ${item.groupName} / 规则${index + 1}"
            validateRule(item.rule, prefix, errors, warnings)
        }

        val online = sources.size == docs.size
        if (!online) warnings += "官方资料未完整同步；本次不能视为联网认证通过。"
        if (items.any { it.rule.get("action")?.asString == "clickCenter" }) {
            warnings += "坐标点击规则的选择器只负责触发条件；实际坐标是否落在目标控件上，必须在目标应用中验证。"
        }
        warnings += "快照内唯一匹配不代表目标应用后续版本中仍然唯一。"

        return GkdCertificationReport(
            online = online,
            passed = online && errors.isEmpty(),
            checkedRules = items.size,
            sources = sources,
            errors = errors,
            warnings = warnings
        )
    }

    fun certifyMergedSubscription(items: List<StagedRule>, mergedText: String): GkdCertificationReport {
        val base = certify(items)
        if (!base.passed) return base
        val structuralErrors = mutableListOf<String>()
        try {
            val root = JsonParser.parseString(mergedText).asJsonObject
            val apps = root.getAsJsonArray("apps") ?: throw IllegalArgumentException("订阅缺少 apps 数组")
            items.map { it.appId }.distinct().forEach appLoop@{ appId ->
                val app = apps.firstOrNull { runCatching { it.asJsonObject.get("id")?.asString == appId }.getOrDefault(false) }?.asJsonObject
                if (app == null) {
                    structuralErrors += "$appId：合并后的订阅中找不到应用"
                    return@appLoop
                }
                val groups = app.getAsJsonArray("groups") ?: JsonArray()
                val groupKeys = mutableListOf<Int>()
                groups.forEach groupLoop@{ element ->
                    val group = runCatching { element.asJsonObject }.getOrNull() ?: return@groupLoop
                    val keyElement = group.get("key")
                    if (keyElement != null && !keyElement.isJsonNull &&
                        keyElement.isJsonPrimitive && keyElement.asJsonPrimitive.isNumber) {
                        runCatching { keyElement.asInt }.getOrNull()?.let { groupKeys += it }
                    }
                }
                val duplicatedGroupKeys = groupKeys.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
                if (duplicatedGroupKeys.isNotEmpty()) structuralErrors += "$appId：规则组 key 重复：${duplicatedGroupKeys.joinToString("、")}"

                // Validate key presence only for groups touched by this import.
                // Unmodified legacy groups must not block an unrelated rule addition.
                items.filter { it.appId == appId }.map { it.groupName }.distinct().forEach groupNameLoop@{ groupName ->
                    val group = groups.firstOrNull { runCatching { it.asJsonObject.get("name")?.asString == groupName }.getOrDefault(false) }?.asJsonObject
                    if (group == null) {
                        structuralErrors += "$appId / $groupName：合并后找不到目标规则组"
                        return@groupNameLoop
                    }
                    val targetKey = group.get("key")
                    val validTargetKey = targetKey != null && !targetKey.isJsonNull &&
                        targetKey.isJsonPrimitive && targetKey.asJsonPrimitive.isNumber &&
                        runCatching { targetKey.asInt }.getOrNull() != null
                    if (!validTargetKey) structuralErrors += "$appId / $groupName：目标规则组缺少有效整数 key"
                    val rules = group.getAsJsonArray("rules") ?: JsonArray()
                    val ruleKeys = mutableListOf<Int>()
                    rules.forEach ruleLoop@{ element ->
                        val rule = runCatching { element.asJsonObject }.getOrNull() ?: return@ruleLoop
                        val keyElement = rule.get("key")
                        if (keyElement != null && !keyElement.isJsonNull) {
                            val key = runCatching { keyElement.asInt }.getOrNull()
                            if (key == null) structuralErrors += "$appId / $groupName：存在非整数规则 key"
                            else ruleKeys += key
                        }
                    }
                    val duplicatedRuleKeys = ruleKeys.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
                    if (duplicatedRuleKeys.isNotEmpty()) structuralErrors += "$appId / $groupName：规则 key 重复：${duplicatedRuleKeys.joinToString("、")}"
                }
            }
        } catch (t: Throwable) {
            structuralErrors += "合并后的订阅结构无法解析：${t.message ?: "未知错误"}"
        }
        return base.copy(passed = base.passed && structuralErrors.isEmpty(), errors = base.errors + structuralErrors)
    }

    private fun validateRule(rule: JsonObject, prefix: String, errors: MutableList<String>, warnings: MutableList<String>) {
        val matches = rule.get("matches")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        val anyMatches = rule.get("anyMatches")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        if (matches.isNullOrBlank() && anyMatches.isNullOrBlank()) {
            errors += "$prefix：缺少有效的 matches / anyMatches"
        }
        listOfNotNull(matches, anyMatches).forEach { selector ->
            val problem = validateSelectorShape(selector)
            if (problem != null) errors += "$prefix：选择器检查失败：$problem"
        }

        val action = rule.get("action")?.takeIf { it.isJsonPrimitive }?.asString ?: "click"
        if (action !in setOf("click", "clickCenter")) {
            errors += "$prefix：当前生成器不支持的动作 $action"
        }
        if (action == "clickCenter") {
            val position = rule.getAsJsonObject("position")
            val x = position?.get("x")?.takeIf { it.isJsonPrimitive }?.asString
            val y = position?.get("y")?.takeIf { it.isJsonPrimitive }?.asString
            if (x.isNullOrBlank() || y.isNullOrBlank()) errors += "$prefix：坐标动作缺少 position.x / position.y"
        }
        val snapshotUrls = rule.get("snapshotUrls")
        if (snapshotUrls == null || snapshotUrls.isJsonNull) {
            warnings += "$prefix：没有快照来源链接，后续排查会比较困难"
        } else {
            val values = when {
                snapshotUrls.isJsonPrimitive && snapshotUrls.asJsonPrimitive.isString -> listOf(snapshotUrls.asString)
                snapshotUrls.isJsonArray -> snapshotUrls.asJsonArray.mapNotNull { runCatching { it.asString }.getOrNull() }
                else -> emptyList()
            }
            if (values.isEmpty() || values.any { !it.startsWith("https://i.gkd.li/i/") }) {
                errors += "$prefix：snapshotUrls 格式无效"
            }
        }
        if (rule.has("key")) {
            val key = rule.get("key")
            if (!key.isJsonPrimitive || !key.asJsonPrimitive.isNumber || runCatching { key.asInt }.getOrNull() == null) {
                errors += "$prefix：key 必须是整数"
            }
        }
    }

    private fun validateSelectorShape(source: String): String? {
        val selector = source.trim()
        if (selector.isEmpty()) return "内容为空"
        if (selector.length > 2000) return "长度超过 2000 字符"
        if (selector.any { it == '\n' || it == '\r' || it.code < 0x20 }) return "包含控制字符或换行"

        val stack = ArrayDeque<Char>()
        var quote: Char? = null
        var escaped = false
        selector.forEachIndexed { index, ch ->
            if (quote != null) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == quote) quote = null
                return@forEachIndexed
            }
            when (ch) {
                '\"', '\'', '`' -> quote = ch
                '[', '(' -> stack.addLast(ch)
                ']' -> {
                    if (stack.isEmpty() || stack.removeLast() != '[') return "第${index + 1}位括号不匹配"
                }
                ')' -> {
                    if (stack.isEmpty() || stack.removeLast() != '(') return "第${index + 1}位括号不匹配"
                }
            }
        }
        if (quote != null) return "字符串引号未闭合"
        if (stack.isNotEmpty()) return "选择器括号未闭合"
        if (!selector.contains('[')) return "没有属性条件，无法确认目标节点"
        if (!Regex("""^@?[A-Za-z_*][A-Za-z0-9_.$*]*""").containsMatchIn(selector)) {
            return "缺少有效的节点类型或选择器起始表达式"
        }
        return null
    }
}
