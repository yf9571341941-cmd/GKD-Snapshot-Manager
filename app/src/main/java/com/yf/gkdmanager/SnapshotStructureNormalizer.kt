package com.yf.gkdmanager

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

internal data class NormalizedSnapshotStructure(
    val packageName: String,
    val appName: String,
    val activityId: String,
    val snapshotId: String?,
    val nodes: List<SnapshotNode>,
    val warnings: List<String>
)

/**
 * Converts known GKD and adjacent snapshot JSON layouts into one internal node model.
 * It never invents parent links: ambiguous or broken references are reported.
 */
internal object SnapshotStructureNormalizer {
    private val nodeArrayKeys = listOf("nodes", "nodeList", "viewNodes", "accessibilityNodes", "elements")
    private val idKeys = listOf("id", "nodeId", "uid", "index")
    private val parentKeys = listOf("pid", "parentId", "parent_id", "parentNodeId", "parent")
    private val childrenKeys = listOf("children", "childIds", "childNodes")

    fun normalize(root: JsonObject): NormalizedSnapshotStructure {
        val warnings = mutableListOf<String>()
        val located = findNodeArray(root, 0)
            ?: throw IllegalArgumentException("未找到可识别的节点数组（已检查 nodes、nodeList、viewNodes、accessibilityNodes、elements 等结构）")
        val (array, nodePath) = located
        if (nodePath != "nodes") warnings += "节点数组位于非标准路径：$nodePath；已尝试自动适配。"

        val rawNodes = array.mapIndexedNotNull { index, element ->
            if (!element.isJsonObject) {
                warnings += "节点数组第 ${index + 1} 项不是对象，已跳过。"
                null
            } else element.asJsonObject
        }
        if (rawNodes.isEmpty()) throw IllegalArgumentException("节点数组为空或不包含有效节点对象")

        val rawIds = rawNodes.mapIndexed { index, node -> rawId(node) ?: "#index:$index" }
        val idFrequency = rawIds.groupingBy { it }.eachCount()
        val idToInt = linkedMapOf<String, Int>()
        val used = mutableSetOf<Int>()
        var nextGenerated = 1
        rawIds.forEachIndexed { index, rawId ->
            val numeric = rawId.toIntOrNull()
            val normalized = if (idFrequency[rawId] == 1 && numeric != null && numeric >= 0 && used.add(numeric)) {
                numeric
            } else {
                if ((idFrequency[rawId] ?: 0) > 1) warnings += "发现重复节点 ID：$rawId；相关父子引用可能存在歧义。"
                while (nextGenerated in used) nextGenerated++
                nextGenerated.also { used += it; nextGenerated++ }
            }
            if (idFrequency[rawId] == 1) idToInt[rawId] = normalized
        }

        val parentRawByIndex = rawNodes.mapIndexed { index, node ->
            parentReference(node) ?: run {
                val rawId = rawIds[index]
                null
            }
        }.toMutableList()

        // Child lists can define hierarchy when a node has no explicit parent reference.
        val indexByRawId = rawIds.withIndex().filter { idFrequency[it.value] == 1 }.associate { it.value to it.index }
        rawNodes.forEachIndexed { parentIndex, node ->
            val children = firstValue(node, childrenKeys)
            if (children != null && children.isJsonArray) {
                children.asJsonArray.forEach { child ->
                    val childRaw = referenceValue(child)
                    val childIndex = childRaw?.let { indexByRawId[it] }
                    if (childIndex != null && parentRawByIndex[childIndex] == null) {
                        parentRawByIndex[childIndex] = rawIds[parentIndex]
                    }
                }
            }
        }

        val normalizedNodes = rawNodes.mapIndexed { index, node ->
            val attrs = listOfNotNull(
                node.getAsJsonObject("attr"),
                node.getAsJsonObject("attrs"),
                node.getAsJsonObject("attributes"),
                node.getAsJsonObject("property"),
                node
            )
            fun value(keys: List<String>): JsonElement? = attrs.firstNotNullOfOrNull { source ->
                keys.firstNotNullOfOrNull { key -> source.get(key)?.takeUnless { it.isJsonNull } }
            }
            fun string(keys: List<String>): String? = value(keys)?.let(::scalarString)?.takeIf { it.isNotBlank() }
            fun bool(keys: List<String>, default: Boolean): Boolean =
                value(keys)?.let(::scalarBoolean) ?: default
            fun nullableBool(keys: List<String>): Boolean? =
                value(keys)?.let(::scalarBoolean)

            val parentRaw = parentRawByIndex[index]
            val parentId = parentRaw?.let { idToInt[it] }
            if (parentRaw != null && parentId == null) {
                warnings += "节点 ${rawIds[index]} 的父节点引用“$parentRaw”不存在或不唯一。"
            }
            val nodeId = idToInt[rawIds[index]] ?: normalizedIdAt(index, rawIds, idToInt, used)
            // Do not collapse resourceId, vid and the node's own identity into one field.
            // GKD snapshots commonly use attr.id for resourceId while top-level id is the node key.
            val resourceId = string(listOf("resourceId", "viewId"))
                ?: string(listOf("id"))?.takeUnless { it == rawIds[index] }
            val vid = string(listOf("vid"))
            val legacyViewId = resourceId ?: vid ?: string(listOf("idName"))
            SnapshotNode(
                id = nodeId,
                className = string(listOf("name", "className", "class", "type", "viewClass"))
                    ?: "android.view.View",
                viewId = legacyViewId,
                resourceId = resourceId,
                vid = vid,
                text = string(listOf("text", "label", "title", "value")),
                desc = string(listOf("desc", "contentDescription", "content-desc", "accessibilityLabel", "hint")),
                clickable = bool(listOf("clickable", "isClickable"), false),
                visible = bool(listOf("visibleToUser", "visible", "isVisible", "shown"), true),
                bounds = parseBounds(value(listOf("bounds", "rect", "screenBounds", "frame")))
                    ?: attrs.firstNotNullOfOrNull { parseBounds(it) },
                parentId = parentId,
                childCount = (value(listOf("childCount"))?.let(::scalarInt)
                    ?: (firstValue(node, childrenKeys)?.takeIf { it.isJsonArray }?.asJsonArray?.size())
                    ?: 0),
                longClickable = bool(listOf("longClickable", "long_clickable", "isLongClickable"), false),
                enabled = bool(listOf("enabled", "isEnabled"), true),
                focusable = nullableBool(listOf("focusable", "isFocusable")),
                checkable = nullableBool(listOf("checkable", "isCheckable")),
                checked = nullableBool(listOf("checked", "isChecked")),
                editable = nullableBool(listOf("editable", "isEditable"))
            )
        }

        val idSet = normalizedNodes.map { it.id }.toSet()
        val byId = normalizedNodes.associateBy { it.id }
        normalizedNodes.forEach { node ->
            if (node.parentId != null && node.parentId !in idSet) {
                warnings += "节点 ${node.id} 的父节点 ${node.parentId} 未能映射。"
            }
        }
        val cycleNodeIds = mutableSetOf<Int>()
        normalizedNodes.forEach { start ->
            val chain = linkedSetOf<Int>()
            var cursor: SnapshotNode? = start
            while (cursor?.parentId != null) {
                if (!chain.add(cursor.id)) { cycleNodeIds += chain; break }
                cursor = byId[cursor.parentId]
            }
        }
        if (cycleNodeIds.isNotEmpty()) {
            warnings += "检测到循环父子层级，已断开相关节点的父引用，避免错误推断点击祖先。"
        }
        val safeNodes = normalizedNodes.map { node ->
            if (node.id in cycleNodeIds) node.copy(parentId = null) else node
        }

        val appInfo = root.getAsJsonObject("appInfo") ?: root.getAsJsonObject("app")
        val packageName = firstString(root, listOf("appId", "packageName", "package", "applicationId"))
            ?: findNestedString(root, listOf("appId", "packageName", "package", "applicationId"))
            ?: appInfo?.let { firstString(it, listOf("id", "packageName", "package", "appId")) }
            ?: ""
        val appName = firstString(root, listOf("appName"))
            ?: appInfo?.let { firstString(it, listOf("name", "appName", "label")) }
            ?: findNestedString(root, listOf("appName", "name", "label"))
            ?: packageName
        if (packageName.isBlank()) warnings += "快照未提供应用包名；节点结构已识别，但不能安全生成订阅规则。"
        return NormalizedSnapshotStructure(
            packageName = packageName,
            appName = appName.ifBlank { packageName },
            activityId = firstString(root, listOf("activityId", "activity", "currentActivity"))
                ?: findNestedString(root, listOf("activityId", "activity", "currentActivity")) ?: "",
            snapshotId = firstString(root, listOf("snapshotId", "id", "uuid")),
            nodes = safeNodes,
            warnings = warnings.distinct()
        )
    }

    private fun findNodeArray(element: JsonElement, depth: Int, path: String = ""): Pair<JsonArray, String>? {
        if (depth > 4 || !element.isJsonObject) return null
        val obj = element.asJsonObject
        for (key in nodeArrayKeys) {
            val candidate = obj.get(key)
            if (candidate != null && candidate.isJsonArray && candidate.asJsonArray.any { it.isJsonObject }) {
                return candidate.asJsonArray to listOf(path, key).filter { it.isNotBlank() }.joinToString(".")
            }
        }
        val nestedKeys = listOf("data", "snapshot", "hierarchy", "root", "result", "tree")
        for (key in nestedKeys) {
            val child = obj.get(key)
            val found = child?.let { findNodeArray(it, depth + 1, listOf(path, key).filter { p -> p.isNotBlank() }.joinToString(".")) }
            if (found != null) return found
        }
        return null
    }

    private fun rawId(node: JsonObject): String? {
        val direct = listOf("id", "nodeId", "uid", "index").firstNotNullOfOrNull { key ->
            node.get(key)?.let(::referenceValue)
        }
        if (direct != null) return direct
        val nested = listOfNotNull(node.getAsJsonObject("attr"), node.getAsJsonObject("attrs"))
        return nested.firstNotNullOfOrNull { source ->
            listOf("nodeId", "uid", "index").firstNotNullOfOrNull { key -> source.get(key)?.let(::referenceValue) }
        }
    }

    private fun parentReference(node: JsonObject): String? {
        val sources = listOfNotNull(node.getAsJsonObject("attr"), node.getAsJsonObject("attrs"), node)
        return sources.firstNotNullOfOrNull { source ->
            parentKeys.firstNotNullOfOrNull { key ->
                source.get(key)?.let(::referenceValue)?.takeUnless { it == "-1" }
            }
        }
    }

    private fun firstValue(node: JsonObject, keys: List<String>): JsonElement? {
        val sources = listOfNotNull(node.getAsJsonObject("attr"), node.getAsJsonObject("attrs"), node)
        return sources.firstNotNullOfOrNull { source ->
            keys.firstNotNullOfOrNull { key -> source.get(key)?.takeUnless { it.isJsonNull } }
        }
    }

    private fun referenceValue(value: JsonElement): String? {
        if (value.isJsonNull) return null
        if (value.isJsonObject) {
            val obj = value.asJsonObject
            return idKeys.firstNotNullOfOrNull { obj.get(it)?.let(::referenceValue) }
        }
        if (value.isJsonPrimitive) return runCatching { value.asString }.getOrNull()
        return null
    }

    private fun scalarString(value: JsonElement): String? = when {
        value.isJsonPrimitive -> runCatching { value.asString }.getOrNull()
        else -> null
    }

    private fun scalarBoolean(value: JsonElement): Boolean? = when {
        value.isJsonPrimitive -> runCatching { value.asBoolean }.getOrNull()
        else -> null
    }

    private fun scalarInt(value: JsonElement): Int? = when {
        value.isJsonPrimitive -> runCatching { value.asInt }.getOrNull()
        else -> null
    }

    private fun firstString(obj: JsonObject, keys: List<String>): String? =
        keys.firstNotNullOfOrNull { obj.get(it)?.takeUnless { v -> v.isJsonNull }?.let(::scalarString)?.takeIf { s -> s.isNotBlank() } }

    private fun findNestedString(root: JsonObject, keys: List<String>, depth: Int = 0): String? {
        if (depth > 4) return null
        val direct = firstString(root, keys)
        if (direct != null) return direct
        for (key in listOf("data", "snapshot", "appInfo", "app", "result", "metadata")) {
            val child = root.get(key)
            if (child != null && child.isJsonObject) {
                val found = findNestedString(child.asJsonObject, keys, depth + 1)
                if (found != null) return found
            }
        }
        return null
    }
    private fun normalizedIdAt(index: Int, rawIds: List<String>, idToInt: Map<String, Int>, used: MutableSet<Int>): Int {
        val candidate = index + 1
        if (candidate !in used) { used += candidate; return candidate }
        var next = 0
        while (next in used) next++
        used += next
        return next
    }

    private fun parseBounds(value: JsonElement?): NodeBounds? {
        if (value == null || value.isJsonNull) return null
        if (value.isJsonArray && value.asJsonArray.size() >= 4) {
            val nums = value.asJsonArray.mapNotNull(::scalarInt)
            if (nums.size >= 4 && nums[2] > nums[0] && nums[3] > nums[1]) return NodeBounds(nums[0], nums[1], nums[2], nums[3])
        }
        if (value.isJsonObject) {
            val obj = value.asJsonObject
            val left = firstInt(obj, listOf("left", "x", "l"))
            val top = firstInt(obj, listOf("top", "y", "t"))
            val right = firstInt(obj, listOf("right", "r"))
            val bottom = firstInt(obj, listOf("bottom", "b"))
            if (left != null && top != null && right != null && bottom != null && right > left && bottom > top) {
                return NodeBounds(left, top, right, bottom)
            }
            val nested = listOf("bounds", "rect", "frame").firstNotNullOfOrNull { obj.get(it)?.let(::parseBounds) }
            if (nested != null) return nested
        }
        val raw = scalarString(value) ?: value.toString()
        val nums = Regex("-?\\d+").findAll(raw).mapNotNull { it.value.toIntOrNull() }.toList()
        return if (nums.size >= 4 && nums[2] > nums[0] && nums[3] > nums[1]) NodeBounds(nums[0], nums[1], nums[2], nums[3]) else null
    }

    private fun firstInt(obj: JsonObject, keys: List<String>): Int? =
        keys.firstNotNullOfOrNull { obj.get(it)?.let(::scalarInt) }
}
