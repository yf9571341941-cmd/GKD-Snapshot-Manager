package com.yf.gkdmanager

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

internal enum class RuleTitleMergeVerdict { SAFE, NEEDS_AI, BLOCKED }
internal data class RuleTitleMergeAssessment(val verdict: RuleTitleMergeVerdict, val reasons: List<String>)
internal data class RuleTitleMergeCandidate(
    val name: String,
    val group: JsonObject,
    val allGroups: List<JsonObject>,
    val assessment: RuleTitleMergeAssessment
)

internal object RuleTitleMergeSafety {
    fun collectCandidates(appId: String, activityId: String, publishedText: String?, customText: String): List<RuleTitleMergeCandidate> {
        val published = readGroups(publishedText, appId)
        val custom = readGroups(customText, appId)
        val names = (published + custom).mapNotNull { it.get("name")?.takeIf { v -> v.isJsonPrimitive }?.asString }
            .filter { it.isNotBlank() }.distinct()
        val effectiveGroups = names.mapNotNull { name ->
            val publishedGroup = published.firstOrNull { it.get("name")?.asString == name }
            val customGroup = custom.firstOrNull { it.get("name")?.asString == name }
            when {
                publishedGroup != null && customGroup != null -> mergeForAudit(publishedGroup, customGroup)
                publishedGroup != null -> publishedGroup.deepCopy()
                customGroup != null -> customGroup.deepCopy()
                else -> null
            }
        }
        return names.mapNotNull { name ->
            val customGroup = custom.firstOrNull { it.get("name")?.asString == name }
            val publishedGroup = published.firstOrNull { it.get("name")?.asString == name }
            val target = effectiveGroups.firstOrNull { it.get("name")?.asString == name } ?: return@mapNotNull null
            var assessment = assess(target, effectiveGroups, activityId)
            if (customGroup != null && publishedGroup != null) {
                if (integer(customGroup.get("key")) != integer(publishedGroup.get("key"))) {
                    assessment = blocked("自定义源与已发布组的 group key 不一致。")
                } else if (customGroup.get("activityIds")?.toString().orEmpty() != publishedGroup.get("activityIds")?.toString().orEmpty()) {
                    assessment = blocked("自定义源与已发布组的 Activity 限制不一致。")
                }
            }
            RuleTitleMergeCandidate(name, target, effectiveGroups, assessment)
        }
    }

    private fun mergeForAudit(published: JsonObject, custom: JsonObject): JsonObject {
        val merged = published.deepCopy()
        val publishedRules = merged.get("rules")
        if (publishedRules != null && !publishedRules.isJsonNull && !publishedRules.isJsonArray) return merged
        val rules = publishedRules?.takeIf { it.isJsonArray }?.asJsonArray
            ?: JsonArray().also { merged.add("rules", it) }
        val customRules = custom.get("rules")
        if (customRules != null && !customRules.isJsonNull && !customRules.isJsonArray) return merged
        customRules?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { element ->
            if (!element.isJsonObject) {
                rules.add(element.deepCopy())
            } else {
                val incoming = element.asJsonObject
                val key = integer(incoming.get("key"))
                val sameKey = key?.let { value ->
                    rules.firstOrNull { old -> old.isJsonObject && integer(old.asJsonObject.get("key")) == value }
                }
                if (sameKey == null || sameKey != incoming) rules.add(incoming.deepCopy())
            }
        }
        return merged
    }

    fun assess(group: JsonObject, allGroups: List<JsonObject>, activityId: String, incomingRules: List<JsonObject> = emptyList()): RuleTitleMergeAssessment {
        val name = group.get("name")?.takeIf { it.isJsonPrimitive }?.asString
        if (name.isNullOrBlank()) return blocked("目标标题组缺少有效名称。")
        val groupKey = integer(group.get("key")) ?: return blocked("目标标题组缺少有效整数 key。")
        if (allGroups.any { it !== group && it.get("name")?.asString != name && integer(it.get("key")) == groupKey }) {
            return blocked("目标标题组 key 与同应用其他标题组冲突。")
        }
        val enable = group.get("enable")
        if (enable != null && !enable.isJsonNull) {
            if (!enable.isJsonPrimitive || !enable.asJsonPrimitive.isBoolean) return blocked("目标标题组 enable 字段格式异常。")
            if (!enable.asBoolean) return blocked("目标标题组当前处于禁用状态。")
        }

        val uncertainty = mutableListOf<String>()
        val rulesElement = group.get("rules")
        val missingRules = rulesElement == null || rulesElement.isJsonNull
        if (missingRules) uncertainty += "目标标题组缺少 rules 数组，需要进一步确认结构。"
        else if (!rulesElement!!.isJsonArray) return blocked("目标标题组的 rules 不是数组。")
        val existing = if (rulesElement?.isJsonArray == true) rulesElement.asJsonArray else JsonArray()

        // 只对目标组及本次新增规则执行硬性结构检查。
        // 其他标题组的历史异常不应无差别阻断当前合并。
        if (existing.any { !it.isJsonObject }) return blocked("目标标题组包含非对象规则。")
        val targetKeys = mutableListOf<Int>()
        existing.forEach { element ->
            val keyElement = element.asJsonObject.get("key")
            if (keyElement != null && !keyElement.isJsonNull) {
                targetKeys += integer(keyElement) ?: return blocked("目标标题组存在非整数 rule key。")
            } else {
                uncertainty += "目标组存在缺少 rule key 的旧规则，建议人工确认。"
            }
        }
        if (targetKeys.size != targetKeys.distinct().size) {
            return blocked("目标标题组内部存在重复 rule key，不能安全追加。")
        }
        val incomingKeys = incomingRules.mapNotNull { rule ->
            val key = rule.get("key")
            if (key == null || key.isJsonNull) null
            else integer(key) ?: return blocked("待添加规则包含非整数 rule key。")
        }
        if (incomingKeys.size != incomingKeys.distinct().size) return blocked("本次待添加规则存在重复 rule key。")
        if (incomingKeys.any { it in targetKeys }) return blocked("待添加规则的 rule key 与目标组现有规则冲突。")

        val activity = group.get("activityIds")
        if (activity != null && !activity.isJsonNull) {
            val allowed = when {
                activity.isJsonPrimitive && activity.asJsonPrimitive.isString -> listOf(activity.asString)
                activity.isJsonArray -> activity.asJsonArray.map {
                    if (!it.isJsonPrimitive || !it.asJsonPrimitive.isString) return blocked("目标组 activityIds 格式异常。")
                    it.asString
                }
                else -> return blocked("目标组 activityIds 格式异常。")
            }.filter { it.isNotBlank() }.toSet()
            if (activityId.isBlank()) uncertainty += "快照未提供 Activity，无法确认目标组的 Activity 限制。"
            else if (allowed.isNotEmpty() && activityId !in allowed) {
                return blocked("目标组限制在其他 Activity；合并会改变已有规则的适用范围。")
            }
            if (allowed.size > 1) uncertainty += "目标组覆盖多个 Activity，新规则会继承整个组的 Activity 范围。"
        }

        val incomingSignatures = incomingRules.map { incoming ->
            val matches = incoming.get("matches")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                ?: return blocked("待添加规则缺少有效 matches。")
            val action = incoming.get("action")?.takeIf { it.isJsonPrimitive }?.asString ?: "click"
            "$matches|$action"
        }
        if (incomingSignatures.distinct().size != incomingSignatures.size) {
            return blocked("本次待添加规则之间存在重复 matches 与 action，已阻止重复写入。")
        }
        incomingRules.forEach { incoming ->
            val matches = incoming.get("matches")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            if (matches.isNullOrBlank()) return blocked("待添加规则缺少有效 matches。")
            val action = incoming.get("action")?.takeIf { it.isJsonPrimitive }?.asString ?: "click"
            val duplicate = existing.any { old ->
                val rule = old.asJsonObject
                val oldMatches = rule.get("matches")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                val oldAction = rule.get("action")?.takeIf { it.isJsonPrimitive }?.asString ?: "click"
                oldMatches == matches && oldAction == action
            }
            if (duplicate) return blocked("目标标题组已存在相同 matches 与 action 的规则。")
        }

        if (existing.size() == 0) uncertainty += "目标标题组目前没有规则，需要确认是否为有效的可合并组。"
        return if (uncertainty.isNotEmpty()) {
            RuleTitleMergeAssessment(RuleTitleMergeVerdict.NEEDS_AI, uncertainty.distinct())
        } else {
            RuleTitleMergeAssessment(RuleTitleMergeVerdict.SAFE, listOf("组 key、规则结构、应用内 rule key 唯一性和 Activity 适用范围均通过本地检查。"))
        }
    }

    fun parseAiDecision(response: String): Pair<String, List<String>> = runCatching {
        val start = response.indexOf('{')
        val end = response.lastIndexOf('}')
        require(start >= 0 && end > start) { "AI 未返回 JSON 审核结果。" }
        val root = JsonParser.parseString(response.substring(start, end + 1)).asJsonObject
        val decision = root.get("decision")?.asString?.uppercase().orEmpty()
        val reasons = root.getAsJsonArray("reasons")?.mapNotNull { if (it.isJsonPrimitive) it.asString else null } ?: emptyList()
        (if (decision in setOf("SAFE", "UNSAFE", "UNCERTAIN")) decision else "UNCERTAIN") to reasons
    }.getOrElse { "UNCERTAIN" to listOf(it.message ?: "AI 审核结果无法解析。") }

    private fun readGroups(text: String?, appId: String): List<JsonObject> {
        if (text.isNullOrBlank()) return emptyList()
        return runCatching {
            JsonParser.parseString(text).asJsonObject.getAsJsonArray("apps")
                ?.firstOrNull { it.asJsonObject.get("id")?.asString == appId }
                ?.asJsonObject?.getAsJsonArray("groups")
                ?.mapNotNull { if (it.isJsonObject) it.asJsonObject else null } ?: emptyList()
        }.getOrDefault(emptyList())
    }

    private fun integer(element: com.google.gson.JsonElement?): Int? =
        element?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let { runCatching { it.asInt }.getOrNull() }

    private fun blocked(reason: String) = RuleTitleMergeAssessment(RuleTitleMergeVerdict.BLOCKED, listOf(reason))
    private fun needsAi(reason: String) = RuleTitleMergeAssessment(RuleTitleMergeVerdict.NEEDS_AI, listOf(reason))
}
