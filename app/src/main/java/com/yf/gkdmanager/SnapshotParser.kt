package com.yf.gkdmanager

import android.content.Context
import android.net.Uri
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.zip.ZipInputStream

data class SnapshotNode(
    val id: Int,
    val className: String,
    val viewId: String?,
    val text: String?,
    val desc: String?,
    val clickable: Boolean,
    val visible: Boolean
) {
    val displayName: String
        get() = listOfNotNull(
            desc?.takeIf { it.isNotBlank() },
            text?.takeIf { it.isNotBlank() },
            viewId?.substringAfterLast('/')?.takeIf { it.isNotBlank() },
            className.substringAfterLast('.')
        ).firstOrNull().orEmpty()

    fun toSelector(): String {
        val type = className.substringAfterLast('.').ifBlank { "View" }
        val parts = mutableListOf<String>()
        viewId?.takeIf { it.isNotBlank() }?.let { parts += "[id=\"${escapeSelector(it)}\"]" }
        if (viewId.isNullOrBlank()) {
            text?.takeIf { it.isNotBlank() }?.let { parts += "[text=\"${escapeSelector(it)}\"]" }
            desc?.takeIf { it.isNotBlank() }?.let { parts += "[desc=\"${escapeSelector(it)}\"]" }
        }
        if (clickable) parts += "[clickable=true]"
        return "@$type${parts.joinToString("")}"
    }

    private fun escapeSelector(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")
}

data class SnapshotResult(
    val archiveName: String,
    val snapshotId: String?,
    val packageName: String,
    val appName: String,
    val activityId: String,
    val nodes: List<SnapshotNode>,
    val warnings: List<String>
)

object SnapshotParser {
    private const val MAX_ENTRIES = 500
    private const val MAX_TOTAL_BYTES = 20L * 1024 * 1024
    private const val MAX_ENTRY_BYTES = 4L * 1024 * 1024

    fun parse(context: Context, uri: Uri, displayName: String): SnapshotResult {
        val warnings = mutableListOf<String>()
        var count = 0
        var total = 0L
        var parsed: SnapshotResult? = null

        context.contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "无法读取所选文件" }
            ZipInputStream(input).use { zip ->
                while (true) {
                    val item = zip.nextEntry ?: break
                    count++
                    if (count > MAX_ENTRIES) {
                        warnings += "压缩包条目超过 $MAX_ENTRIES，已停止扫描"
                        break
                    }
                    if (item.isDirectory) continue
                    val safePath = item.name.replace('\\', '/')
                    if (safePath.startsWith("/") || safePath.split("/").any { it == ".." }) {
                        warnings += "忽略不安全路径：$safePath"
                        continue
                    }
                    if (!safePath.endsWith(".json", true) && !safePath.endsWith(".json5", true)) {
                        zip.closeEntry()
                        continue
                    }
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var entryBytes = 0L
                    var exceeded = false
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        entryBytes += n
                        total += n
                        if (entryBytes > MAX_ENTRY_BYTES || total > MAX_TOTAL_BYTES) {
                            warnings += "快照文本超过安全读取上限"
                            exceeded = true
                            break
                        }
                        out.write(buffer, 0, n)
                    }
                    if (exceeded) break
                    val root = runCatching {
                        JsonParser.parseString(out.toString(Charsets.UTF_8.name())).asJsonObject
                    }.getOrNull() ?: continue
                    val app = root.getAsJsonObject("appInfo")
                    val packageName = root.string("appId") ?: app?.string("id") ?: continue
                    val activity = root.string("activityId").orEmpty()
                    val nodes = root.getAsJsonArray("nodes")?.mapNotNull { element ->
                        runCatching {
                            val node = element.asJsonObject
                            val attr = node.getAsJsonObject("attr") ?: return@runCatching null
                            SnapshotNode(
                                id = node.get("id")?.asInt ?: -1,
                                className = attr.string("name") ?: "android.view.View",
                                viewId = attr.string("id") ?: attr.string("vid"),
                                text = attr.string("text"),
                                desc = attr.string("desc"),
                                clickable = attr.get("clickable")?.asBoolean ?: false,
                                visible = attr.get("visibleToUser")?.asBoolean ?: false
                            )
                        }.getOrNull()
                    }.orEmpty()
                    parsed = SnapshotResult(
                        displayName,
                        root.get("id")?.let { runCatching { it.asString }.getOrNull() },
                        packageName,
                        app?.string("name") ?: packageName,
                        activity,
                        nodes.filter { it.clickable && it.visible },
                        warnings.toList()
                    )
                    break
                }
            }
        }
        return parsed ?: throw IllegalArgumentException(
            (warnings + "没有找到包含 appId/appInfo 与 nodes 的 GKD 快照 JSON").joinToString("\n")
        )
    }

    private fun JsonObject.string(key: String): String? =
        get(key)?.takeUnless { it.isJsonNull }?.asString
}
