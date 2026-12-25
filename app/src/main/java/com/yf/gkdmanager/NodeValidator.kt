package com.yf.gkdmanager

internal enum class NodeValidationStatus {
    STRUCTURE_VERIFIED,
    NEEDS_CONFIRMATION,
    UNAVAILABLE
}

internal data class NodeValidationResult(
    val status: NodeValidationStatus,
    val selector: String?,
    val matchCount: Int,
    val clickTargetId: Int?,
    val reasons: List<String>
)

/**
 * Conservative snapshot-only validation. This can prove selector uniqueness
 * within the imported snapshot, but cannot prove runtime behavior in GKD.
 */
internal object NodeValidator {
    fun validate(
        node: SnapshotNode,
        allNodes: List<SnapshotNode>,
        selector: String,
        matchCount: Int,
        clickTarget: SnapshotNode?,
        screenshotWidth: Int,
        screenshotHeight: Int
    ): NodeValidationResult {
        val reasons = mutableListOf<String>()
        if (allNodes.none { it.id == node.id }) {
            return NodeValidationResult(NodeValidationStatus.UNAVAILABLE, null, 0, null, listOf("节点不属于当前快照"))
        }
        if (matchCount != 1) {
            return NodeValidationResult(NodeValidationStatus.UNAVAILABLE, selector, matchCount, clickTarget?.id,
                listOf("选择器在当前快照内匹配 ${matchCount} 个节点，无法唯一定位"))
        }
        if (clickTarget == null || !clickTarget.clickable) {
            return NodeValidationResult(NodeValidationStatus.UNAVAILABLE, selector, matchCount, null,
                listOf("没有找到可靠的可点击目标或可点击父节点"))
        }
        if (!clickTarget.enabled || !clickTarget.visible) reasons += "点击目标当前不可用或不可见"
        val screenArea = screenshotWidth.toLong().coerceAtLeast(1) * screenshotHeight.toLong().coerceAtLeast(1)
        val targetArea = clickTarget.bounds?.area
        if (targetArea == null || targetArea <= 0L) {
            reasons += "点击目标缺少有效 bounds，无法评估误触范围"
        } else if (targetArea.toDouble() / screenArea.toDouble() >= 0.40) {
            reasons += "点击目标覆盖截图面积较大，可能误触其他区域"
        }
        if (clickTarget.id != node.id) {
            val childArea = node.bounds?.area ?: 0L
            if (targetArea != null && childArea > 0L && targetArea > childArea * 8L) {
                reasons += "关联的可点击父容器明显大于所选节点，存在误触风险"
            }
        }
        val status = if (reasons.isEmpty()) NodeValidationStatus.STRUCTURE_VERIFIED
            else NodeValidationStatus.NEEDS_CONFIRMATION
        return NodeValidationResult(status, selector, matchCount, clickTarget.id, reasons)
    }
}
