package com.yf.gkdmanager

import li.gkd.selector.NodeAdapter

/**
 * Stable, read-only projection of one imported GKD snapshot into the official selector engine.
 * The adapter never queries live Android accessibility state; each validation sees one immutable
 * snapshot and uses the snapshot's normalized node IDs as stable engine keys.
 */
internal class SnapshotNodeAdapter(nodes: List<SnapshotNode>) : NodeAdapter<SnapshotNode>() {
    private val byId = nodes.associateBy { it.id }
    // Preserve the snapshot's original child order; node IDs are identities, not sort keys.
    private val childrenByParent = nodes.groupBy { it.parentId }
    private val indexById = childrenByParent.values.flatMap { children ->
        children.mapIndexed { index, node -> node.id to index }
    }.toMap()
    private val depthById = nodes.associate { node -> node.id to depthOf(node) }

    private fun depthOf(node: SnapshotNode): Int {
        var depth = 0
        var parent = node.parentId?.let(byId::get)
        val visited = mutableSetOf(node.id)
        while (parent != null && visited.add(parent.id)) {
            depth++
            parent = parent.parentId?.let(byId::get)
        }
        return depth
    }

    override fun getAttr(target: Any, name: String): Any? {
        val node = target as? SnapshotNode ?: return null
        val bounds = node.bounds
        return when (name) {
            "id" -> node.resourceId ?: node.viewId
            "vid" -> node.vid
            "name" -> node.className
            "text" -> node.text
            "desc" -> node.desc
            "clickable" -> node.clickable
            "longClickable" -> node.longClickable
            "visibleToUser" -> node.visible
            "left" -> bounds?.left
            "top" -> bounds?.top
            "right" -> bounds?.right
            "bottom" -> bounds?.bottom
            "width" -> bounds?.let { it.right - it.left }
            "height" -> bounds?.let { it.bottom - it.top }
            "childCount" -> childrenByParent[node.id].orEmpty().size
            "index" -> indexById[node.id]
            "depth" -> depthById[node.id]
            "parent" -> node.parentId?.let(byId::get)
            // These attributes are not present in the imported snapshot schema. Returning null
            // is safer than inventing values and accidentally matching a selector.
            "focusable" -> node.focusable
            "checkable" -> node.checkable
            "checked" -> node.checked
            "editable" -> node.editable
            else -> null
        }
    }

    override fun getInvoke(target: Any, name: String, args: List<Any>): Any? {
        val node = target as? SnapshotNode ?: return null
        if (name != "getChild" || args.size != 1) return null
        val index = (args.first() as? Number)?.toInt() ?: return null
        return childrenByParent[node.id]?.getOrNull(index)
    }

    override fun getName(node: SnapshotNode): String = node.className

    override fun getChildCount(node: SnapshotNode): Int =
        childrenByParent[node.id].orEmpty().size

    override fun getChild(node: SnapshotNode, index: Int): SnapshotNode? =
        childrenByParent[node.id]?.getOrNull(index)

    override fun getParent(node: SnapshotNode): SnapshotNode? =
        node.parentId?.let(byId::get)

    override fun getNodeKey(node: SnapshotNode): Any = node.id
}
