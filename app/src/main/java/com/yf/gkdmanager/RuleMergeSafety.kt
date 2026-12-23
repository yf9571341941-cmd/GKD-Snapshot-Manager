package com.yf.gkdmanager

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.GsonBuilder

internal data class RMMergeAssessment(
    val compatible: Boolean,
    val risk: String,
    val reasons: List<String>,
    val mergedRule: JsonObject? = null
)

internal fun rmAssessRuleMerge(selected: List<JsonObject>, allRules: List<JsonObject>): RMMergeAssessment {
    if (selected.size < 2) return RMMergeAssessment(false, "不兼容", listOf("至少选择两条细分规则。"))
    if (selected.any { !it.has("matches") || !it.get("matches").isJsonPrimitive || !it.getAsJsonPrimitive("matches").isString ||
            listOf("anyMatches", "allMatches", "excludeMatches", "preKeys").any(it::has) }) {
        return RMMergeAssessment(false, "不兼容", listOf("仅支持简单 matches 规则；复杂选择器、排除条件和 preKeys 均不允许合并。"))
    }
    val keys = selected.mapNotNull { if (it.has("key") && it.get("key").isJsonPrimitive && it.getAsJsonPrimitive("key").isNumber) it.get("key").asInt else null }.toSet()
    for (rule in allRules.filterNot { candidate -> selected.any { it === candidate } }) {
        val refs = rule.get("preKeys") ?: continue
        val values = if (refs.isJsonArray) refs.asJsonArray.mapNotNull { runCatching { it.asInt }.getOrNull() } else listOfNotNull(runCatching { refs.asInt }.getOrNull())
        if (values.any { it in keys }) return RMMergeAssessment(false, "不兼容", listOf("所选规则的 Key 被其他规则的 preKeys 引用，合并会破坏依赖。"))
    }
    val selectors = selected.map { it.get("matches").asString.trim() }
    if (selectors.any(String::isBlank) || selectors.distinct().size != selectors.size)
        return RMMergeAssessment(false, "不兼容", listOf("选择器为空或重复，不能安全合并。"))
    fun behavior(rule: JsonObject): JsonObject = rule.deepCopy().apply {
        listOf("key", "name", "desc", "snapshotUrls", "excludeSnapshotUrls", "exampleUrls", "matches").forEach(::remove)
    }
    val signatures = selected.map { rmMergeCanonical(behavior(it)) }.distinct()
    if (signatures.size != 1) return RMMergeAssessment(false, "不兼容", listOf("所选规则的动作、执行限制或其他行为字段不同。"))
    val merged = selected.first().deepCopy().apply {
        remove("matches")
        add("anyMatches", JsonArray().also { array -> selectors.forEach(array::add) })
    }
    val metadata = listOf("snapshotUrls", "excludeSnapshotUrls", "exampleUrls")
    metadata.forEach { field ->
        val values = mutableListOf<JsonElement>()
        selected.forEach { rule ->
            val value = rule.get(field) ?: return@forEach
            if (value.isJsonArray) value.asJsonArray.forEach { if (values.none { old -> old == it }) values.add(it.deepCopy()) }
            else if (values.none { old -> old == value }) values.add(value.deepCopy())
        }
        if (values.isNotEmpty()) merged.add(field, if (values.size == 1) values.first() else JsonArray().also { a -> values.forEach(a::add) })
    }
    return RMMergeAssessment(true, "低风险", listOf("所有规则的行为字段一致；仅将多个简单 matches 选择器合并为 anyMatches（OR）。", "已检查所选 Key 未被其他规则引用。"), merged)
}

internal fun rmAssessGroupMerge(selected: List<JsonObject>, allGroups: List<JsonObject>): RMMergeAssessment {
    if (selected.size < 2) return RMMergeAssessment(false, "不兼容", listOf("至少选择两个规则组。"))
    if (selected.any { it.getAsJsonArray("rules")?.any { r -> r.isJsonObject && r.asJsonObject.has("preKeys") } == true })
        return RMMergeAssessment(false, "不兼容", listOf("所选规则组包含 preKeys 依赖；当前安全模式不允许跨组拼接。"))
    fun config(group: JsonObject) = group.deepCopy().apply { listOf("name", "key", "rules").forEach(::remove) }
    if (selected.map { rmMergeCanonical(config(it)) }.distinct().size != 1)
        return RMMergeAssessment(false, "不兼容", listOf("规则组的执行配置或描述不同，合并后可能改变执行行为。"))
    val selectedNames = selected.mapNotNull { it.get("name")?.asString }.toSet()
    if (selectedNames.size != selected.size) return RMMergeAssessment(false, "不兼容", listOf("所选规则组名称不唯一。"))
    val allRuleKeys = allGroups.flatMap { it.getAsJsonArray("rules")?.mapNotNull { r ->
        if (r.isJsonObject && r.asJsonObject.has("key")) runCatching { r.asJsonObject.get("key").asInt }.getOrNull() else null
    } ?: emptyList() }
    if (allRuleKeys.size != allRuleKeys.distinct().size)
        return RMMergeAssessment(false, "不兼容", listOf("应用内规则 Key 已存在冲突，暂不允许合并规则组。"))
    return RMMergeAssessment(true, "低风险", listOf("所选规则组的执行配置完全一致。", "规则 Key 保持原值；没有发现 preKeys 依赖。"))
}

private fun rmMergeCanonical(element: JsonElement): String = when {
    element.isJsonObject -> element.asJsonObject.keySet().sorted().joinToString(",", "{", "}") { key ->
        GsonBuilder().disableHtmlEscaping().create().toJson(key) + ":" + rmMergeCanonical(element.asJsonObject.get(key))
    }
    element.isJsonArray -> element.asJsonArray.joinToString(",", "[", "]") { rmMergeCanonical(it) }
    else -> GsonBuilder().disableHtmlEscaping().create().toJson(element)
}
