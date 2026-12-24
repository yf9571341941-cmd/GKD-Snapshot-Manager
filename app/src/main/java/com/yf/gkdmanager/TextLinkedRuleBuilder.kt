package com.yf.gkdmanager

data class TextLinkedRule(val textNode: SnapshotNode, val clickParent: SnapshotNode, val selector: String)

object TextLinkedRuleBuilder {
    fun build(snapshot: SnapshotResult, textNode: SnapshotNode): TextLinkedRule? {
        val attr = if (!textNode.text.isNullOrBlank()) "text" else if (!textNode.desc.isNullOrBlank()) "desc" else return null
        val value = if (attr == "text") textNode.text!! else textNode.desc!!
        val byId = snapshot.allNodes.associateBy { it.id }
        var parent = textNode.parentId?.let(byId::get)
        var depth = 0
        while (parent != null && depth++ < 12) {
            if (parent.clickable && parent.visible && parent.enabled) {
                val parentSelector = parent.selectorCandidates().firstOrNull { candidate ->
                    candidate.contains("[clickable=true]") && snapshot.allNodes.count { it.selectorCandidates().contains(candidate) } == 1
                }
                if (parentSelector != null) {
                    val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
                    val selector = buildTextTargetSelector(textNode, attr, value) + " <n " + parentSelector
                    val relatedCount = snapshot.allNodes.count { candidate ->
                        val sameValue = if (attr == "text") candidate.text == value else candidate.desc == value
                        if (!sameValue) false else {
                            var ancestor = candidate.parentId?.let(byId::get)
                            var found = candidate.id == textNode.id
                            var hops = 0
                            while (!found && ancestor != null && hops++ < 20) {
                                if (ancestor.id == parent.id) found = true else ancestor = ancestor.parentId?.let(byId::get)
                            }
                            found
                        }
                    }
                    if (relatedCount == 1) return TextLinkedRule(textNode, parent, selector)
                }
            }
            parent = parent.parentId?.let(byId::get)
        }
        return null
    }
    private fun buildTextTargetSelector(node: SnapshotNode, attr: String, value: String): String {
        val type = node.className.substringAfterLast('.').ifBlank { "View" }
        val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
        return "$type[$attr=\"$escaped\"]"
    }
}