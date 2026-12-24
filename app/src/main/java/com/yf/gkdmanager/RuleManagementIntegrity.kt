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
        fun addDeletedGroup(name: String, array: JsonArray) {
            if (array.none { appMatches(it) && it.asJsonObject.get("groupName")?.asString == name }) {
                array.add(JsonObject().apply { addProperty("appId", appId); addProperty("groupName", name) })
            }
        }
        fun addDeletedRule(name: String, fingerprint: String, array: JsonArray) {
            if (array.none { appMatches(it) &&
                    it.asJsonObject.get("groupName")?.asString == name &&
                    it.asJsonObject.get("fingerprint")?.asString == fingerprint }) {
                array.add(JsonObject().apply {
                    addProperty("appId", appId); addProperty("groupName", name); addProperty("fingerprint", fingerprint)
                })
            }
        }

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
            addDeletedGroup(groupName, deletedGroups)
            exclusions.add("deletedGroups", deletedGroups)
            filterArray(names, "overrides") { item ->
                !(item.isJsonObject && item.asJsonObject.get("appId")?.asString == appId &&
                    item.asJsonObject.get("originalName")?.asString == groupName)
            }
            filterArray(merges, "ruleMerges") { !groupMatches(it) }
            filterArray(merges, "selectorRepairs") { !groupMatches(it) }
            val namesToRemove = mutableSetOf(groupName)
            val groupOps = merges.get("groupMerges")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
            val keptGroupOps = JsonArray()
            groupOps.forEach { item ->
                if (!appMatches(item)) keptGroupOps.add(item)
                else {
                    val op = item.asJsonObject
                    val sources = op.get("sourceGroupNames")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
                    val target = op.get("targetName")?.asString
                    val isAffected = target == groupName || sources.any { it.isJsonPrimitive && it.asString == groupName }
                    if (isAffected) {
                        removed++
                        target?.takeIf { it.isNotBlank() }?.let { namesToRemove.add(it) }
                        if (target == groupName) sources.filter { it.isJsonPrimitive }.forEach {
                            namesToRemove.add(it.asString)
                            addDeletedGroup(it.asString, deletedGroups)
                        }
                    } else keptGroupOps.add(item)
                }
            }
            merges.add("groupMerges", keptGroupOps)
            // Overrides for every source of a removed group merge are orphaned too.
            filterArray(names, "overrides") { item ->
                !(item.isJsonObject && item.asJsonObject.get("appId")?.asString == appId &&
                    item.asJsonObject.get("originalName")?.asString in namesToRemove)
            }
            exclusions.add("deletedGroups", deletedGroups)
        } else {
            val deletedRules = exclusions.get("deletedRules")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
            val excludedRules = exclusions.get("excludedRules")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
            val groupMergeOps = merges.get("groupMerges")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
            val groupMerge = groupMergeOps.firstOrNull {
                appMatches(it) && it.asJsonObject.get("targetName")?.asString == groupName
            }?.asJsonObject
            val sourceGroupByFingerprint = mutableMapOf<String, MutableSet<String>>()
            if (groupMerge != null) {
                val sourceGroups = groupMerge.get("sourceGroups")?.takeIf { it.isJsonArray }?.asJsonArray
                    ?: throw IllegalArgumentException("该规则组来自组合并，但缺少原始组数据；请先撤销组合并，再删除细分规则。")
                sourceGroups.forEachIndexed { index, sourceGroup ->
                    if (!sourceGroup.isJsonObject) return@forEachIndexed
                    val sourceNames = groupMerge.get("sourceGroupNames")?.takeIf { it.isJsonArray }?.asJsonArray
                    val fallbackName = sourceNames?.takeIf { it.size() > index }?.get(index)?.asString
                    val sourceName = sourceGroup.asJsonObject.get("name")?.asString
                        ?: fallbackName
                        ?: throw IllegalArgumentException("组合并记录缺少源规则组名称，无法安全定位待删除规则。")
                    sourceGroup.asJsonObject.get("rules")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { sourceRule ->
                        val fp = fingerprint(sourceRule)
                        sourceGroupByFingerprint.getOrPut(fp) { mutableSetOf() }.add(sourceName)
                    }
                }
            }

            val targetDeletedFingerprints = ruleFingerprints.toMutableSet()
            val derivedFingerprints = mutableSetOf<String>()
            // A repaired selector may have been produced from a merged rule. Expand its
            // source fingerprint before pruning rule-merge operations.
            val repairs = merges.get("selectorRepairs")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
            repairs.forEach { item ->
                val op = item.takeIf { it.isJsonObject }?.asJsonObject
                val affected = groupMatches(item) && (
                    op?.get("sourceFingerprint")?.asString in ruleFingerprints ||
                    op?.get("repairedFingerprint")?.asString in ruleFingerprints
                )
                if (affected) {
                    op?.get("repairedFingerprint")?.asString?.takeIf { it in ruleFingerprints }?.let { derivedFingerprints.add(it) }
                    op?.get("sourceFingerprint")?.asString?.let { targetDeletedFingerprints.add(it) }
                }
            }
            val ruleOps = merges.get("ruleMerges")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
            val keptOps = JsonArray()
            ruleOps.forEach { item ->
                if (!groupMatches(item)) keptOps.add(item)
                else {
                    val op = item.asJsonObject
                    val sources = op.get("sourceFingerprints")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
                    val mergedFp = op.get("mergedRule")?.let { fingerprint(it) }
                    val affected = sources.any { it.isJsonPrimitive && it.asString in targetDeletedFingerprints } ||
                        (mergedFp != null && mergedFp in targetDeletedFingerprints)
                    if (affected) {
                        removed++
                        if (mergedFp != null && mergedFp in targetDeletedFingerprints) derivedFingerprints.add(mergedFp)
                        sources.filter { it.isJsonPrimitive }.forEach { targetDeletedFingerprints.add(it.asString) }
                    } else keptOps.add(item)
                }
            }
            merges.add("ruleMerges", keptOps)

            val keptRepairs = JsonArray()
            repairs.forEach { item ->
                val op = item.takeIf { it.isJsonObject }?.asJsonObject
                val affected = groupMatches(item) && (
                    op?.get("sourceFingerprint")?.asString in ruleFingerprints ||
                    op?.get("repairedFingerprint")?.asString in ruleFingerprints
                )
                if (affected) {
                    removed++
                    op?.get("sourceFingerprint")?.asString?.let { targetDeletedFingerprints.add(it) }
                } else keptRepairs.add(item)
            }
            merges.add("selectorRepairs", keptRepairs)

            val nextExcluded = JsonArray()
            excludedRules.forEach { item ->
                val itemGroup = item.takeIf { it.isJsonObject }?.asJsonObject?.get("groupName")?.asString
                val itemFingerprint = item.takeIf { it.isJsonObject }?.asJsonObject?.get("fingerprint")?.asString
                val selectedDisplayRule = groupMatches(item) && itemFingerprint != null && itemFingerprint in ruleFingerprints
                val expectedSourceGroups = if (groupMerge == null) setOf(groupName) else
                    itemFingerprint?.let { sourceGroupByFingerprint[it] }.orEmpty()
                val selectedSourceRule = itemFingerprint != null && itemGroup != null &&
                    itemFingerprint in targetDeletedFingerprints && itemGroup in expectedSourceGroups
                if (selectedDisplayRule || selectedSourceRule) removed++ else nextExcluded.add(item)
            }
            exclusions.add("excludedRules", nextExcluded)

            if (groupMerge == null) {
                targetDeletedFingerprints.forEach { addDeletedRule(groupName, it, deletedRules) }
            } else {
                targetDeletedFingerprints.filterNot { it in derivedFingerprints }.forEach { fp ->
                    val sourceNames = sourceGroupByFingerprint[fp].orEmpty()
                    if (sourceNames.isEmpty()) {
                        throw IllegalArgumentException("无法将规则指纹 $fp 映射回组合并前的源规则组；请先撤销组合并，再删除该规则。")
                    }
                    sourceNames.forEach { sourceName -> addDeletedRule(sourceName, fp, deletedRules) }
                }
                val sourceGroups = groupMerge.get("sourceGroups").asJsonArray
                sourceGroups.forEach { sourceGroup ->
                    val sourceName = sourceGroup.asJsonObject.get("name")?.asString.orEmpty()
                    val allFingerprints = sourceGroup.asJsonObject.get("rules")?.takeIf { it.isJsonArray }?.asJsonArray
                        ?.map { fingerprint(it) }.orEmpty()
                    if (allFingerprints.isNotEmpty() && allFingerprints.all { it in targetDeletedFingerprints }) {
                        throw IllegalArgumentException("删除后会清空组合并源规则组「$sourceName」，请先撤销规则组合并，再删除这些细分规则。")
                    }
                }
            }
            exclusions.add("deletedRules", deletedRules)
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
                if (app != null && sourceNames.any { name ->
                    overrideItems.any { override ->
                        override.isJsonObject && override.asJsonObject.get("appId")?.asString == app &&
                            override.asJsonObject.get("originalName")?.asString == name
                    }
                }) errors += "$label 的源规则组仍有改名记录；请先恢复源组原名称后再合并"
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
