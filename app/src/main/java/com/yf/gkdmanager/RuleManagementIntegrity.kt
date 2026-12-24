package com.yf.gkdmanager

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.MessageDigest

/**
 * Keeps the three persistent rule-management documents in sync.
 * Permanent deletion markers are retained; only dependent metadata is pruned.
 */
internal object RuleManagementIntegrity {
    data class Documents(
        val exclusions: String,
        val nameOverrides: String,
        val mergeOperations: String,
        val removedReferences: Int
    )

    data class Report(val errors: List<String>) {
        val valid: Boolean get() = errors.isEmpty()
    }

    fun cleanup(
        exclusionsText: String,
        namesText: String,
        mergesText: String,
        appId: String,
        groupName: String? = null,
        ruleFingerprints: Set<String> = emptySet()
    ): Documents {
        require(appId.isNotBlank()) { "应用包名不能为空" }
        val exclusions = parseObject(exclusionsText, "exclusions")
        val names = parseObject(namesText, "name overrides")
        val merges = parseObject(mergesText, "merge operations")
        var removed = 0

        fun filterArray(obj: JsonObject, key: String, keep: (com.google.gson.JsonElement) -> Boolean) {
            val old = obj.get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
            val next = JsonArray()
            old.forEach { if (keep(it)) next.add(it) else removed++ }
            obj.add(key, next)
        }
        fun appMatches(item: com.google.gson.JsonElement): Boolean =
            item.isJsonObject && item.asJsonObject.get("appId")?.asString == appId
        fun groupMatches(item: com.google.gson.JsonElement): Boolean =
            groupName != null && appMatches(item) &&
                item.asJsonObject.get("groupName")?.asString == groupName

        if (groupName == null) {
            // The deletedApps tombstone is intentionally retained so upstream updates
            // cannot silently bring the application back.
            val deletedApps = exclusions.get("deletedApps")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
            if (deletedApps.none { it.isJsonPrimitive && it.asString == appId }) deletedApps.add(appId)
            exclusions.add("deletedApps", deletedApps)
            listOf("excludedApps").forEach { key ->
                filterArray(exclusions, key) { !(it.isJsonPrimitive && it.asString == appId) }
            }
            listOf("excludedGroups", "excludedRules", "deletedGroups", "deletedRules").forEach { key ->
                filterArray(exclusions, key) { !appMatches(it) }
            }
            filterArray(names, "overrides") { !appMatches(it) }
            listOf("ruleMerges", "groupMerges", "selectorRepairs").forEach { key ->
                filterArray(merges, key) { !appMatches(it) }
            }
        } else if (ruleFingerprints.isEmpty()) {
            // A deleted group remains tombstoned; all subordinate references are removed.
            listOf("excludedGroups", "excludedRules", "deletedRules").forEach { key ->
                filterArray(exclusions, key) { !groupMatches(it) }
            }
            val deletedGroups = exclusions.get("deletedGroups")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
            if (deletedGroups.none { groupMatches(it) }) {
                deletedGroups.add(JsonObject().apply {
                    addProperty("appId", appId)
                    addProperty("groupName", groupName)
                })
            }
            exclusions.add("deletedGroups", deletedGroups)
            filterArray(names, "overrides") { item ->
                !(item.isJsonObject && item.asJsonObject.get("appId")?.asString == appId &&
                    item.asJsonObject.get("originalName")?.asString == groupName)
            }
            filterArray(merges, "ruleMerges") { !groupMatches(it) }
            filterArray(merges, "selectorRepairs") { !groupMatches(it) }
            filterArray(merges, "groupMerges") { item ->
                if (!appMatches(item)) true
                else {
                    val op = item.asJsonObject
                    val sources = op.get("sourceGroupNames")?.takeIf { it.isJsonArray }?.asJsonArray
                    val target = op.get("targetName")?.asString
                    target != groupName && (sources == null || sources.none { it.asString == groupName })
                }
            }
        } else {
            val deletedRules = exclusions.get("deletedRules")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
            val excludedRules = exclusions.get("excludedRules")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
            val alreadyDeleted = deletedRules.filter { appMatches(it) && it.asJsonObject.get("groupName")?.asString == groupName }
                .mapNotNull { it.asJsonObject.get("fingerprint")?.asString }.toSet()
            ruleFingerprints.forEach { fp ->
                if (fp !in alreadyDeleted) deletedRules.add(JsonObject().apply {
                    addProperty("appId", appId); addProperty("groupName", groupName); addProperty("fingerprint", fp)
                })
            }
            val nextExcluded = JsonArray()
            excludedRules.forEach { item ->
                val matches = groupMatches(item) && item.asJsonObject.get("fingerprint")?.asString in ruleFingerprints
                if (matches) removed++ else nextExcluded.add(item)
            }
            exclusions.add("excludedRules", nextExcluded)
            exclusions.add("deletedRules", deletedRules)

            // If a merged result is deleted, remove the merge operation and tombstone
            // every original source fingerprint so those rules cannot reappear.
            val ruleOps = merges.get("ruleMerges")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
            val keptOps = JsonArray()
            ruleOps.forEach { item ->
                if (!groupMatches(item)) {
                    keptOps.add(item)
                } else {
                    val op = item.asJsonObject
                    val sources = op.get("sourceFingerprints")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
                    val mergedFp = op.get("mergedRule")?.let { fingerprint(it) }
                    val affected = sources.any { it.isJsonPrimitive && it.asString in ruleFingerprints } ||
                        (mergedFp != null && mergedFp in ruleFingerprints)
                    if (affected) {
                        removed++
                        sources.forEach { source ->
                            if (source.isJsonPrimitive) {
                                val fp = source.asString
                                val exists = deletedRules.any { appMatches(it) &&
                                    it.asJsonObject.get("groupName")?.asString == groupName &&
                                    it.asJsonObject.get("fingerprint")?.asString == fp }
                                if (!exists) deletedRules.add(JsonObject().apply {
                                    addProperty("appId", appId); addProperty("groupName", groupName); addProperty("fingerprint", fp)
                                })
                            }
                        }
                    } else keptOps.add(item)
                }
            }
            merges.add("ruleMerges", keptOps)
            filterArray(merges, "selectorRepairs") { item ->
                !(groupMatches(item) && (
                    item.asJsonObject.get("sourceFingerprint")?.asString in ruleFingerprints ||
                    item.asJsonObject.get("repairedFingerprint")?.asString in ruleFingerprints
                ))
            }
        }

        return Documents(
            exclusions = exclusions.toString(),
            nameOverrides = names.toString(),
            mergeOperations = merges.toString(),
            removedReferences = removed
        )
    }

    fun validate(exclusionsText: String, namesText: String, mergesText: String): Report {
        val errors = mutableListOf<String>()
        val exclusions = runCatching { parseObject(exclusionsText, "exclusions") }.getOrElse {
            return Report(listOf("排除配置无法解析：${it.message}"))
        }
        val names = runCatching { parseObject(namesText, "name overrides") }.getOrElse {
            return Report(listOf("改名配置无法解析：${it.message}"))
        }
        val merges = runCatching { parseObject(mergesText, "merge operations") }.getOrElse {
            return Report(listOf("合并配置无法解析：${it.message}"))
        }

        fun array(obj: JsonObject, key: String, label: String): JsonArray {
            val value = obj.get(key)
            if (value == null) return JsonArray()
            if (!value.isJsonArray) {
                errors += "$label.$key 必须是数组"
                return JsonArray()
            }
            return value.asJsonArray
        }
        fun required(item: com.google.gson.JsonElement, field: String, label: String): String? {
            val value = item.takeIf { it.isJsonObject }?.asJsonObject?.get(field)
            if (value == null || !value.isJsonPrimitive || value.asString.isBlank()) {
                errors += "$label 缺少有效字段 $field"
                return null
            }
            return value.asString
        }

        val deletedApps = array(exclusions, "deletedApps", "排除配置").filter { it.isJsonPrimitive }.map { it.asString }.toSet()
        listOf("excludedGroups", "excludedRules", "deletedGroups", "deletedRules").forEach { key ->
            array(exclusions, key, "排除配置").forEachIndexed { i, item ->
                val app = required(item, "appId", "排除配置.$key[$i]")
                if (app != null && app in deletedApps) errors += "应用 $app 已永久删除，但 $key 中仍有残留引用"
            }
        }

        val overrideItems = array(names, "overrides", "改名配置")
        val overrideKeys = mutableSetOf<String>()
        val renameTargets = mutableSetOf<String>()
        overrideItems.forEachIndexed { i, item ->
            val label = "改名配置.overrides[$i]"
            val app = required(item, "appId", label)
            val original = required(item, "originalName", label)
            val target = required(item, "newName", label)
            if (app != null && original != null) {
                if (!overrideKeys.add("$app|$original")) errors += "$label 存在重复的应用/原始组名记录"
                if (target != null && !renameTargets.add("$app|$target")) errors += "$label 的新名称与同应用其他改名目标冲突"
                if (app in deletedApps) errors += "$label 指向已永久删除的应用"
                val deletedGroup = array(exclusions, "deletedGroups", "排除配置").any {
                    it.isJsonObject && it.asJsonObject.get("appId")?.asString == app &&
                        it.asJsonObject.get("groupName")?.asString == original
                }
                if (deletedGroup) errors += "$label 指向已永久删除的规则组"
            }
        }

        val ruleOps = array(merges, "ruleMerges", "合并配置")
        ruleOps.forEachIndexed { i, item ->
            val label = "合并配置.ruleMerges[$i]"
            val app = required(item, "appId", label)
            val group = required(item, "groupName", label)
            if (app != null && app in deletedApps) errors += "$label 指向已永久删除的应用"
            val op = item.takeIf { it.isJsonObject }?.asJsonObject
            val fps = op?.get("sourceFingerprints")?.takeIf { it.isJsonArray }?.asJsonArray
            if (fps == null || fps.size() < 2) errors += "$label.sourceFingerprints 至少需要两个指纹"
            else {
                val values = fps.map { it.takeIf { v -> v.isJsonPrimitive }?.asString.orEmpty() }
                if (values.any { it.isBlank() } || values.toSet().size != values.size) errors += "$label.sourceFingerprints 含空值或重复指纹"
                if (app != null && group != null) {
                    val deletedGroup = array(exclusions, "deletedGroups", "排除配置").any {
                        it.isJsonObject && it.asJsonObject.get("appId")?.asString == app &&
                            it.asJsonObject.get("groupName")?.asString == group
                    }
                    if (deletedGroup) errors += "$label 仍引用已永久删除的规则组"
                    values.forEach { fp ->
                        val deletedRule = array(exclusions, "deletedRules", "排除配置").any {
                            it.isJsonObject && it.asJsonObject.get("appId")?.asString == app &&
                                it.asJsonObject.get("groupName")?.asString == group &&
                                it.asJsonObject.get("fingerprint")?.asString == fp
                        }
                        if (deletedRule) errors += "$label 仍引用已永久删除的规则 $fp"
                    }
                }
            }
            if (op?.get("mergedRule")?.isJsonObject != true) errors += "$label.mergedRule 必须是对象"
        }

        array(merges, "groupMerges", "合并配置").forEachIndexed { i, item ->
            val label = "合并配置.groupMerges[$i]"
            val app = required(item, "appId", label)
            val target = required(item, "targetName", label)
            val sources = item.takeIf { it.isJsonObject }?.asJsonObject?.get("sourceGroupNames")?.takeIf { it.isJsonArray }?.asJsonArray
            if (sources == null || sources.size() < 2) errors += "$label.sourceGroupNames 至少需要两个规则组"
            else {
                val sourceNames = sources.map { it.takeIf { v -> v.isJsonPrimitive }?.asString.orEmpty() }
                if (sourceNames.any { it.isBlank() } || sourceNames.toSet().size != sourceNames.size) errors += "$label.sourceGroupNames 含空值或重复名称"
                if (app != null && sourceNames.any { name ->
                    array(exclusions, "deletedGroups", "排除配置").any {
                        it.isJsonObject && it.asJsonObject.get("appId")?.asString == app &&
                            it.asJsonObject.get("groupName")?.asString == name
                    }
                }) errors += "$label 仍引用已永久删除的源规则组"
            }
            if (app != null && target != null && app in deletedApps) errors += "$label 指向已永久删除的应用"
        }

        array(merges, "selectorRepairs", "合并配置").forEachIndexed { i, item ->
            val label = "合并配置.selectorRepairs[$i]"
            val app = required(item, "appId", label)
            val group = required(item, "groupName", label)
            val source = required(item, "sourceFingerprint", label)
            required(item, "repairedFingerprint", label)
            if (app != null && group != null && source != null) {
                if (app in deletedApps) errors += "$label 指向已永久删除的应用"
                if (array(exclusions, "deletedGroups", "排除配置").any {
                    it.isJsonObject && it.asJsonObject.get("appId")?.asString == app &&
                        it.asJsonObject.get("groupName")?.asString == group
                }) errors += "$label 仍引用已永久删除的规则组"
                if (array(exclusions, "deletedRules", "排除配置").any {
                    it.isJsonObject && it.asJsonObject.get("appId")?.asString == app &&
                        it.asJsonObject.get("groupName")?.asString == group &&
                        it.asJsonObject.get("fingerprint")?.asString == source
                }) errors += "$label 仍引用已永久删除的规则"
            }
        }
        return Report(errors.distinct())
    }

    private fun parseObject(text: String, label: String): JsonObject {
        val parsed = JsonParser.parseString(text)
        require(parsed.isJsonObject) { "$label 根节点必须是对象" }
        return parsed.asJsonObject.deepCopy()
    }

    private fun fingerprint(element: com.google.gson.JsonElement): String {
        val behavior = if (element.isJsonPrimitive && element.asJsonPrimitive.isString) {
            JsonObject().apply { addProperty("matches", element.asString.trim()) }
        } else element.asJsonObject.deepCopy().apply {
            listOf("key", "name", "desc", "snapshotUrls", "excludeSnapshotUrls", "exampleUrls").forEach(::remove)
        }
        val canonical = canonical(behavior)
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun canonical(value: com.google.gson.JsonElement): String = when {
        value.isJsonObject -> value.asJsonObject.keySet().sorted().joinToString(",", "{", "}") { key ->
            com.google.gson.GsonBuilder().disableHtmlEscaping().create().toJson(key) + ":" + canonical(value.asJsonObject.get(key))
        }
        value.isJsonArray -> value.asJsonArray.joinToString(",", "[", "]") { canonical(it) }
        else -> com.google.gson.GsonBuilder().disableHtmlEscaping().create().toJson(value)
    }
}
