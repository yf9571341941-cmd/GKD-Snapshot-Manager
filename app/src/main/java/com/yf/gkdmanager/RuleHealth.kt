package com.yf.gkdmanager

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive

internal data class RuleHealthIssue(
    val level: String,
    val location: String,
    val message: String,
    val repairable: Boolean = false,
    val appId: String? = null,
    val groupName: String? = null,
    val key: Int? = null,
    val fingerprint: String? = null,
    val repairedFingerprint: String? = null
)

internal data class RuleHealthReport(
    val rulesChecked: Int,
    val issues: List<RuleHealthIssue>
) {
    val repairable: Int get() = issues.count { it.repairable }
}

internal object RuleHealthChecker {
    private val boundsPattern = Regex("""\\?\[bounds\s*=\s*\\?["'](-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\\?["']\]""")

    fun inspect(source: String, appIdFilter: String? = null): RuleHealthReport {
        val root = JsonParser.parseString(source).asJsonObject
        val apps = root.getAsJsonArray("apps") ?: JsonArray()
        val issues = mutableListOf<RuleHealthIssue>()
        var checked = 0
        apps.forEach { appElement ->
            if (!appElement.isJsonObject) return@forEach
            val app = appElement.asJsonObject
            val appId = app.get("id")?.asString ?: app.get("name")?.asString ?: "未知应用"
            if (appIdFilter != null && appId != appIdFilter) return@forEach
            val groups = app.getAsJsonArray("groups") ?: JsonArray()
            val allRules = groups.flatMap { groupElement ->
                if (!groupElement.isJsonObject) emptyList()
                else {
                    val group = groupElement.asJsonObject
                    val groupName = group.get("name")?.asString ?: "未命名规则组"
                    (group.getAsJsonArray("rules") ?: JsonArray()).mapNotNull { element ->
                        if (element.isJsonObject) groupName to element.asJsonObject else null
                    }
                }
            }
            val keys = allRules.mapNotNull { (_, rule) ->
                rule.get("key")?.let { key -> runCatching { key.asInt }.getOrNull() }
            }.toSet()
            val duplicateKeys = allRules.mapNotNull { (_, rule) ->
                rule.get("key")?.let { key -> runCatching { key.asInt }.getOrNull() }
            }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
            duplicateKeys.forEach { duplicateKey ->
                val locations = allRules.filter { (_, rule) ->
                    rule.get("key")?.let { runCatching { it.asInt }.getOrNull() } == duplicateKey
                }.map { (groupName, _) -> groupName }.distinct()
                val duplicateCount = allRules.count { (_, rule) ->
                    rule.get("key")?.let { runCatching { it.asInt }.getOrNull() } == duplicateKey
                }
                issues += RuleHealthIssue(
                    level = "错误",
                    location = "$appId · Key $duplicateKey",
                    message = "同一应用内存在重复 Key，涉及 $duplicateCount 条规则（${locations.joinToString("、")}）。",
                    appId = appId,
                    key = duplicateKey
                )
            }
            allRules.forEachIndexed { index, (groupName, rule) ->
                checked++
                val key = rule.get("key")?.let { runCatching { it.asInt }.getOrNull() }
                val location = "$appId · $groupName · 规则 ${index + 1}" + (key?.let { " · Key $it" } ?: "")
                listOf("matches", "anyMatches", "excludeMatches", "allMatches").forEach { field ->
                    if (!rule.has(field)) return@forEach
                    val selectors = mutableListOf<String>()
                    collectStrings(rule.get(field), selectors)
                    if (selectors.isEmpty()) {
                        issues += RuleHealthIssue("错误", location, "$field 不是有效的字符串或字符串数组。", appId = appId, groupName = groupName, key = key)
                    }
                    if (selectors.any { it.isBlank() }) {
                        issues += RuleHealthIssue("错误", location, "$field 中存在空选择器。", appId = appId, groupName = groupName, key = key)
                    }
                    if (selectors.any { boundsPattern.containsMatchIn(it) }) {
                        val repaired = rule.deepCopy()
                        listOf("matches", "anyMatches", "allMatches", "excludeMatches").forEach { selectorField ->
                            if (repaired.has(selectorField)) repaired.add(selectorField, repairSelectorValue(repaired.get(selectorField)))
                        }
                        issues += RuleHealthIssue(
                            level = "错误",
                            location = location,
                            message = "发现 GKD 不支持的 [bounds=...] 属性格式（$field）。",
                            repairable = true,
                            appId = appId,
                            groupName = groupName,
                            key = key,
                            fingerprint = rmFingerprint(rule),
                            repairedFingerprint = rmFingerprint(repaired)
                        )
                    }
                }
                val preKeys = rule.get("preKeys")
                if (preKeys != null) {
                    val refs = if (preKeys.isJsonArray) preKeys.asJsonArray.mapNotNull { runCatching { it.asInt }.getOrNull() }
                        else listOfNotNull(runCatching { preKeys.asInt }.getOrNull())
                    refs.filterNot { it in keys }.forEach { missing ->
                        issues += RuleHealthIssue(
                            "错误", location, "preKeys 引用了不存在的 Key：$missing。",
                            appId = appId, groupName = groupName, key = key
                        )
                    }
                }
            }
        }
        return RuleHealthReport(checked, issues.distinctBy { listOf(it.location, it.message, it.level, it.fingerprint) })
    }

    private fun repairSelectorValue(value: JsonElement): JsonElement = when {
        value.isJsonArray -> JsonArray().apply { value.asJsonArray.forEach { add(repairSelectorValue(it)) } }
        value.isJsonPrimitive && value.asJsonPrimitive.isString ->
            JsonPrimitive(boundsPattern.replace(value.asString) { match ->
                "[left=${match.groupValues[1]}][top=${match.groupValues[2]}][right=${match.groupValues[3]}][bottom=${match.groupValues[4]}]"
            })
        else -> value.deepCopy()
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
