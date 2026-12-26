package com.yf.gkdmanager

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

data class NodeBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val area: Long get() = (right - left).coerceAtLeast(0).toLong() * (bottom - top).coerceAtLeast(0)
    fun contains(x: Float, y: Float) = x >= left && x <= right && y >= top && y <= bottom
    override fun toString() = "($left, $top) – ($right, $bottom)"
}

data class SnapshotNode(
    val id: Int, val className: String, val viewId: String?, val text: String?, val desc: String?,
    val clickable: Boolean, val visible: Boolean, val bounds: NodeBounds?, val parentId: Int?,
    val childCount: Int, val longClickable: Boolean, val enabled: Boolean,
    // Preserve source identity fields independently; viewId remains the legacy selector-facing value.
    val resourceId: String? = null,
    val vid: String? = null,
    val focusable: Boolean? = null,
    val checkable: Boolean? = null,
    val checked: Boolean? = null,
    val editable: Boolean? = null
) {
    val displayName: String
        get() = listOfNotNull(desc?.takeIf { it.isNotBlank() }, text?.takeIf { it.isNotBlank() },
            viewId?.substringAfterLast('/')?.takeIf { it.isNotBlank() }, className.substringAfterLast('.'))
            .firstOrNull().orEmpty()

    fun selectorCandidates(): List<String> {
        val type = className.substringAfterLast('.').ifBlank { "View" }
        val result = linkedSetOf<String>()
        // Prefer stable semantic attributes over screen coordinates.
        (resourceId ?: viewId)?.takeIf { it.isNotBlank() }?.let { result += "@$type[id=\"${escape(it)}\"]" }
        desc?.takeIf { it.isNotBlank() }?.let { result += "@$type[desc=\"${escape(it)}\"]" }
        text?.takeIf { it.isNotBlank() }?.let { result += "@$type[text=\"${escape(it)}\"]" }
        // Last-resort class-only selector for sparse nodes.
        result += "@$type"
        if (clickable) {
            result += "@$type[clickable=true]"
            result += "@$type[clickable=true][visibleToUser=$visible][longClickable=$longClickable]"
            bounds?.let {
                result += "@$type[clickable=true][visibleToUser=$visible][longClickable=$longClickable][left=${it.left}][top=${it.top}][right=${it.right}][bottom=${it.bottom}]"
                result += "@$type[clickable=true][left=${it.left}][top=${it.top}][right=${it.right}][bottom=${it.bottom}]"
            }
        }
        return result.toList()
    }

    fun bestSelector(nodes: List<SnapshotNode>): Pair<String, Int> {
        val counts = HashMap<String, Int>()
        nodes.forEach { node ->
            node.selectorCandidates().forEach { candidate ->
                counts[candidate] = (counts[candidate] ?: 0) + 1
            }
        }
        val candidates = selectorCandidates().map { it to (counts[it] ?: 0) }
        return candidates.firstOrNull { it.second == 1 } ?: candidates.minByOrNull { it.second }
            ?: ("@View[clickable=true]" to nodes.count { it.clickable })
    }

    fun toSelector(): String = selectorCandidates().firstOrNull() ?: "@View[clickable=true]"

    /**
     * Use the selected text node together with its clickable ancestor.
     * Uniqueness is evaluated on the complete relationship path, not on
     * the parent and child selectors independently.
     */
    fun bestSelectorWithClickableAncestor(parent: SnapshotNode, nodes: List<SnapshotNode>): Pair<String, Int> {
        val parentCandidates = parent.selectorCandidates()
        val childCandidates = selectorCandidates()
        val nodeById = nodes.associateBy { it.id }
        val candidates = mutableListOf<Pair<String, Int>>()
        for (parentCandidate in parentCandidates) {
            for (childCandidate in childCandidates) {
                val relation = if (parentId == parent.id) ">" else ">n"
                val path = "$parentCandidate $relation ${childCandidate.removePrefix("@")}"
                val count = nodes.count { candidateChild ->
                    if (!candidateChild.matchesCandidate(childCandidate)) {
                        false
                    } else {
                        var ancestor = candidateChild.parentId?.let { nodeById[it] }
                        if (relation == ">") {
                            ancestor?.matchesCandidate(parentCandidate) == true
                        } else {
                            var matches = false
                            while (ancestor != null) {
                                if (ancestor.matchesCandidate(parentCandidate)) {
                                    matches = true
                                    break
                                }
                                ancestor = ancestor.parentId?.let { nodeById[it] }
                            }
                            matches
                        }
                    }
                }
                candidates += path to count
            }
        }
        return candidates.firstOrNull { it.second == 1 }
            ?: candidates.minByOrNull { it.second }
            ?: ("${parent.toSelector()} >n ${toSelector().removePrefix("@")}" to 0)
    }

    internal fun matchesCandidate(selector: String): Boolean {
        val type = selector.substringAfter('@').substringBefore('[')
        if (className.substringAfterLast('.') != type) return false
        fun value(key: String): String? = Regex("""\[$key="((?:\\.|[^"])*)"\]""")
            .find(selector)?.groupValues?.get(1)?.replace("\\\"", "\"")?.replace("\\\\", "\\")
        val id = value("id"); val d = value("desc"); val t = value("text")
        if (id != null && (resourceId ?: viewId) != id) return false
        if (d != null && desc != d) return false
        if (t != null && text != t) return false
        if (selector.contains("[clickable=true]") && !clickable) return false
        Regex("""\[visibleToUser=(true|false)\]""").find(selector)?.groupValues?.get(1)?.toBooleanStrictOrNull()?.let {
            if (visible != it) return false
        }
        Regex("""\[longClickable=(true|false)\]""").find(selector)?.groupValues?.get(1)?.toBooleanStrictOrNull()?.let {
            if (longClickable != it) return false
        }
        val coordinateValues = listOf("left", "top", "right", "bottom").map { key ->
            Regex("""\[$key=(-?\d+)\]""").find(selector)?.groupValues?.get(1)?.toIntOrNull()
        }
        if (coordinateValues.any { it != null }) {
            if (coordinateValues.any { it == null }) return false
            val n = coordinateValues.filterNotNull()
            if (bounds != NodeBounds(n[0], n[1], n[2], n[3])) return false
        }
        return true
    }

    private fun escape(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"")
}

data class SnapshotResult(
    val archiveName: String, val snapshotId: String?, val packageName: String, val appName: String,
    val activityId: String, val nodes: List<SnapshotNode>, val allNodes: List<SnapshotNode>,
    val screenshot: Bitmap?, val warnings: List<String>
) {
    // The displayed selector and match count must use the same target path as rule generation.
    // For non-clickable text/description nodes, include the nearest clickable ancestor.
    val selectorChecks: Map<Int, Pair<String, Int>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val counts = HashMap<String, Int>(allNodes.size * 3)
        allNodes.forEach { node ->
            node.selectorCandidates().forEach { candidate ->
                counts[candidate] = (counts[candidate] ?: 0) + 1
            }
        }
        val nodeById = allNodes.associateBy { it.id }
        nodes.associate { node ->
            val clickableParent = if (node.clickable) null else {
                var parent = node.parentId?.let { nodeById[it] }
                while (parent != null && !parent.clickable) {
                    parent = parent.parentId?.let { nodeById[it] }
                }
                parent
            }
            val best = if (clickableParent == null) {
                val candidates = node.selectorCandidates().map { it to (counts[it] ?: 0) }
                candidates.firstOrNull { it.second == 1 }
                    ?: candidates.minByOrNull { it.second }
                    ?: ("@View[clickable=true]" to allNodes.count { it.clickable })
            } else {
                node.bestSelectorWithClickableAncestor(clickableParent, allNodes)
            }
            node.id to best
        }
    }
}

object SnapshotParser {
    private const val MAX_ENTRIES = 500
    private const val MAX_TOTAL_BYTES = 28L * 1024 * 1024
    private const val MAX_ENTRY_BYTES = 16L * 1024 * 1024

    fun parse(context: Context, uri: Uri, displayName: String): SnapshotResult {
        val warnings = mutableListOf<String>()
        var count = 0
        var total = 0L
        var parsedRoot: JsonObject? = null
        var screenshotBytes: ByteArray? = null

        context.contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "无法读取所选文件" }
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    count++
                    if (count > MAX_ENTRIES) { warnings += "压缩包条目超过 $MAX_ENTRIES，已停止扫描"; break }
                    if (entry.isDirectory) continue
                    val safePath = entry.name.replace('\\', '/')
                    if (safePath.startsWith("/") || safePath.split("/").any { it == ".." }) {
                        warnings += "忽略不安全路径：$safePath"; zip.closeEntry(); continue
                    }
                    val lower = safePath.lowercase()
                    val isJson = lower.endsWith(".json") || lower.endsWith(".json5")
                    val isImage = lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp")
                    if (!isJson && !isImage) { zip.closeEntry(); continue }
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var entryBytes = 0L
                    var exceeded = false
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        entryBytes += n; total += n
                        if (entryBytes > MAX_ENTRY_BYTES || total > MAX_TOTAL_BYTES) {
                            warnings += "快照内容超过安全读取上限，已停止读取"; exceeded = true; break
                        }
                        out.write(buffer, 0, n)
                    }
                    if (exceeded) break
                    val bytes = out.toByteArray()
                    if (isImage && screenshotBytes == null) screenshotBytes = bytes
                    else if (isJson && parsedRoot == null) {
                        parsedRoot = runCatching { JsonParser.parseString(bytes.toString(Charsets.UTF_8)).asJsonObject }
                            .getOrNull()?.takeIf { candidate ->
                                runCatching { SnapshotStructureNormalizer.normalize(candidate).packageName.isNotBlank() }.getOrDefault(false)
                            }
                    }
                    if (screenshotBytes != null && parsedRoot != null) break
                }
            }
        }

        val root = parsedRoot ?: throw IllegalArgumentException(
            (warnings + "没有找到可识别的 GKD 快照 JSON（未发现受支持的节点集合结构）").joinToString("\n")
        )
        val normalized = SnapshotStructureNormalizer.normalize(root)
        warnings += normalized.warnings
        if (normalized.packageName.isBlank()) {
            throw IllegalArgumentException((warnings + "已识别节点结构，但快照缺少应用包名，无法安全生成订阅规则。").joinToString("\n"))
        }
        val allNodes = normalized.nodes
        val selectable = allNodes.filter { it.visible && (it.clickable || !it.text.isNullOrBlank() || !it.desc.isNullOrBlank()) }
        if (screenshotBytes == null) warnings += "压缩包中未找到截图图片；仍可使用下方控件列表选择。"
        val bitmap = screenshotBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        if (screenshotBytes != null && bitmap == null) warnings += "截图图片无法解码；仍可使用控件列表选择。"
        if (selectable.any { it.bounds == null }) warnings += "部分节点没有 bounds 坐标，无法在截图上精确命中这些节点。"
        return SnapshotResult(displayName, normalized.snapshotId, normalized.packageName, normalized.appName,
            normalized.activityId, selectable, allNodes, bitmap, warnings.distinct())
    }

    private fun parseBounds(element: JsonElement?): NodeBounds? {
        if (element == null || element.isJsonNull) return null
        if (element.isJsonObject) {
            val o = element.asJsonObject
            val l = o.int("left") ?: o.int("x"); val t = o.int("top") ?: o.int("y")
            val r = o.int("right"); val b = o.int("bottom")
            if (l != null && t != null && r != null && b != null && r > l && b > t) return NodeBounds(l, t, r, b)
        }
        val value = runCatching { element.asString }.getOrNull() ?: element.toString()
        val nums = Regex("-?\\d+").findAll(value).map { it.value.toInt() }.toList()
        return if (nums.size >= 4 && nums[2] > nums[0] && nums[3] > nums[1]) NodeBounds(nums[0], nums[1], nums[2], nums[3]) else null
    }

    private fun JsonObject.string(key: String): String? =
        get(key)?.takeUnless { it.isJsonNull }?.let { runCatching { it.asString }.getOrNull() }
    private fun JsonObject.int(key: String): Int? =
        get(key)?.takeUnless { it.isJsonNull }?.let { runCatching { it.asInt }.getOrNull() }
    private fun JsonObject.bool(key: String): Boolean? =
        get(key)?.takeUnless { it.isJsonNull }?.let { runCatching { it.asBoolean }.getOrNull() }
}
