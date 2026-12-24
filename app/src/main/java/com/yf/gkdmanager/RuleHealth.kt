package com.yf.gkdmanager

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonParser

internal data class RuleHealthIssue(
    val level: String,
    val location: String,
    val message: String,
    val repairable: Boolean = false
)

internal data class RuleHealthReport(
    val rulesChecked: Int,
    val issues: List<RuleHealthIssue>
) {
    val repairable: Int get() = issues.count { it.repairable }
}

internal object RuleHealthChecker {
    private val boundsPattern = Regex("""\\[bounds\\s*=\\s*\\?["'](-?\\d+)\\s*,\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\?["']\\]""")
    private val boundsPattern = Regex("""\[bounds\s*=\s*\\?["'](-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\\?["']\]""")
    fun inspect(source: String): RuleHealthReport {
        val root = JsonParser.parseString(source).asJsonObject
        val apps = root.getAsJsonArray("apps") ?: JsonArray()
        val issues = mutableListOf<RuleHealthIssue>()
        var checked = 0
        apps.forEach { appElement ->
            if (!appElement.isJsonObject) return@forEach
            val app = appElement.asJsonObject
            val appId = app.get("id")?.asString ?: app.get("name")?.asString ?: "未知应用"
            val groups = app.getAsJsonArray("groups") ?: JsonArray()
            val allRules = groups.flatMap { group ->
                if (!group.isJsonObject) emptyList()
                else (group.asJsonObject.getAsJsonArray("rules") ?: JsonArray()).mapNotNull {
                    if (it.isJsonObject) it.asJsonObject else null
                }
            }
            val keys = allRules.mapNotNull { it.get("key")?.let { key -> runCatching { key.asInt }.getOrNull() } }.toSet()
            val seenKeys = mutableSetOf<Int>()
            allRules.forEachIndexed { index, rule ->
                checked++
                val key = rule.get("key")?.let { runCatching { it.asInt }.getOrNull() }
                                val location = "$appId · 规则 ${index + 1}" + (key?.let { " · Key $it" } ?: "")
                if (key != null && !seenKeys.add(key)) {
                    issues += RuleHealthIssue("错误", location, "同一应用内存在重复 Key。")
                }
                listOf("matches", "anyMatches", "excludeMatches").forEach { field ->
                    if (!rule.has(field)) return@forEach
                    val selectors = mutableListOf<String>()
                    collectStrings(rule.get(field), selectors)
                    if (selectors.isEmpty()) {
                        issues += RuleHealthIssue("错误", location, "$field 不是有效的字符串或字符串数组。")
                    }
                    if (selectors.any { it.isBlank() }) {
                        issues += RuleHealthIssue("错误", location, "$field 中存在空选择器。")
                    }
                    if (selectors.any { boundsPattern.containsMatchIn(it) }) {
                        issues += RuleHealthIssue("错误", location, "发现 GKD 不支持的 [bounds=...] 属性格式。", true)
                    }
                }
                val preKeys = rule.get("preKeys")
                if (preKeys != null) {
                    val refs = if (preKeys.isJsonArray) preKeys.asJsonArray.mapNotNull { runCatching { it.asInt }.getOrNull() }
                        else listOfNotNull(runCatching { preKeys.asInt }.getOrNull())
                    refs.filterNot { it in keys }.forEach { missing ->
                        issues += RuleHealthIssue("错误", location, "preKeys 引用了不存在的 Key：$missing。")
                    }
                }
            }
        }
        return RuleHealthReport(checked, issues.distinctBy { Triple(it.location, it.message, it.level) })
    }

    private fun collectStrings(value: JsonElement?, out: MutableList<String>) {
        if (value == null || value.isJsonNull) return
        when {
            value.isJsonPrimitive && value.asJsonPrimitive.isString -> out += value.asString
            value.isJsonArray -> value.asJsonArray.forEach { collectStrings(it, out) }
        }
    }

    fun repairKnownBounds(source: String): String = boundsPattern.replace(source) { match ->
        val left = match.groupValues[1]
        val top = match.groupValues[2]
        val right = match.groupValues[3]
        val bottom = match.groupValues[4]
        "[left=$left][top=$top][right=$right][bottom=$bottom]"
    }

    fun diffSummary(before: String, after: String): String {
        val beforeCount = boundsPattern.findAll(before).count()
        val afterCount = boundsPattern.findAll(after).count()
        val count = (beforeCount - afterCount).coerceAtLeast(0)
        return "已修复 $count 处 bounds 属性：替换为 left/top/right/bottom 条件。"
    }
}
