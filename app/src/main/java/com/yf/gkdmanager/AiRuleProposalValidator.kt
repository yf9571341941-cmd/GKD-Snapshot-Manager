package com.yf.gkdmanager

import com.google.gson.JsonParser

internal enum class AiProposalValidationStatus {
    SNAPSHOT_MATCHED,
    NEEDS_USER_INPUT,
    REJECTED
}

internal data class AiProposalValidationResult(
    val status: AiProposalValidationStatus,
    val targetNodeId: Int? = null,
    val clickTargetNodeId: Int? = null,
    val selector: String? = null,
    val matchCount: Int = 0,
    val engineCompiled: Boolean = false,
    val typeValidated: Boolean = false,
    val matchedNodeIds: List<Int> = emptyList(),
    val reasons: List<String> = emptyList()
)

/**
 * Treats Ark output as untrusted data. The AI-supplied selector is never used
 * directly: a selector is regenerated locally from the referenced snapshot nodes.
 * SNAPSHOT_MATCHED is not a claim of full GKD grammar or runtime validation.
 */
internal object AiRuleProposalValidator {
    fun validate(
        rawJson: String,
        expectedPackageName: String,
        expectedActivityId: String,
        nodes: List<SnapshotNode>
    ): AiProposalValidationResult {
        val root = runCatching { JsonParser.parseString(rawJson).asJsonObject }.getOrNull()
            ?: return rejected("AI 返回内容不是合法 JSON 对象")
        val decision = root.get("decision")?.takeIf { it.isJsonPrimitive }?.asString
        if (decision != "PROPOSED") {
            val reason = root.get("explanation")?.takeIf { it.isJsonPrimitive }?.asString
                ?: "AI 没有给出可执行候选方案"
            return AiProposalValidationResult(
                AiProposalValidationStatus.NEEDS_USER_INPUT,
                reasons = listOf(reason)
            )
        }

        val packageName = root.get("packageName")?.takeIf { it.isJsonPrimitive }?.asString
        if (packageName != expectedPackageName || expectedPackageName.isBlank()) {
            return rejected("AI 提案的应用包名与当前快照不一致")
        }
        if (expectedActivityId.isBlank()) {
            return AiProposalValidationResult(
                AiProposalValidationStatus.NEEDS_USER_INPUT,
                reasons = listOf("快照缺少 Activity 信息，无法确认规则适用页面")
            )
        }
        val activityId = root.get("activityId")?.takeIf { it.isJsonPrimitive }?.asString
        if (activityId != expectedActivityId) return rejected("AI 提案的 Activity 与当前快照不一致")

        fun intField(name: String): Int? {
            val value = root.get(name) ?: return null
            if (!value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) return null
            return runCatching { value.asInt }.getOrNull()
        }
        val targetId = intField("targetNodeId") ?: return rejected("AI 提案缺少有效 targetNodeId")
        val clickTargetId = intField("clickTargetNodeId") ?: return rejected("AI 提案缺少有效 clickTargetNodeId")
        val target = nodes.firstOrNull { it.id == targetId } ?: return rejected("AI 引用了当前快照中不存在的目标节点")
        val clickTarget = nodes.firstOrNull { it.id == clickTargetId }
            ?: return rejected("AI 引用了当前快照中不存在的点击节点")
        if (!target.visible || !target.enabled) return rejected("目标节点不可见或未启用")
        if (!clickTarget.clickable || !clickTarget.visible || !clickTarget.enabled) {
            return rejected("点击节点必须是可见、启用且 clickable 的节点")
        }
        if (target.id == clickTarget.id) {
            if (!target.clickable) return rejected("目标节点自身不可点击")
        } else if (!isAncestor(clickTarget, target, nodes)) {
            return rejected("点击节点不是目标节点的真实祖先，已拒绝该提案")
        }
        val action = root.get("action")?.takeIf { it.isJsonPrimitive }?.asString
        if (action != "click") return rejected("AI 提案动作不在当前自动验证范围内")
        val proposedSelector = root.get("selector")?.takeIf { it.isJsonPrimitive }?.asString
        if (proposedSelector.isNullOrBlank()) return rejected("AI 提案缺少候选选择器")

        // Regenerate selector from local snapshot data; never trust AI selector text.
        val local = if (target.id == clickTarget.id) target.bestSelector(nodes)
            else target.bestSelectorWithClickableAncestor(clickTarget, nodes)
        if (local.second != 1) {
            return AiProposalValidationResult(
                AiProposalValidationStatus.REJECTED,
                targetNodeId = target.id,
                clickTargetNodeId = clickTarget.id,
                selector = local.first,
                matchCount = local.second,
                reasons = listOf("本地快照选择器匹配数为 ${local.second}，无法唯一定位")
            )
        }
        val engine = GkdSelectorEngine.validateAndMatch(
            selectorSource = local.first,
            nodes = nodes,
            expectedActionNodeId = clickTarget.id
        )
        if (!engine.compiled || !engine.typeValidated || engine.matchCount != 1 ||
            engine.matchedNodeIds.singleOrNull() != clickTarget.id
        ) {
            return AiProposalValidationResult(
                status = AiProposalValidationStatus.REJECTED,
                targetNodeId = target.id,
                clickTargetNodeId = clickTarget.id,
                selector = local.first,
                matchCount = engine.matchCount,
                engineCompiled = engine.compiled,
                typeValidated = engine.typeValidated,
                matchedNodeIds = engine.matchedNodeIds,
                reasons = listOf(engine.error ?: "官方 GKD 引擎验证未通过")
            )
        }
        return AiProposalValidationResult(
            status = AiProposalValidationStatus.SNAPSHOT_MATCHED,
            targetNodeId = target.id,
            clickTargetNodeId = clickTarget.id,
            selector = local.first,
            matchCount = engine.matchCount,
            engineCompiled = engine.compiled,
            typeValidated = engine.typeValidated,
            matchedNodeIds = engine.matchedNodeIds,
            reasons = listOf("已通过官方 GKD 选择器语法解析、类型检查和快照唯一匹配；尚未进行目标应用实机运行验证")
        )
    }

    private fun isAncestor(candidate: SnapshotNode, node: SnapshotNode, nodes: List<SnapshotNode>): Boolean {
        val byId = nodes.associateBy { it.id }
        val visited = mutableSetOf<Int>()
        var parent = node.parentId?.let { byId[it] }
        while (parent != null && visited.add(parent.id)) {
            if (parent.id == candidate.id) return true
            parent = parent.parentId?.let { byId[it] }
        }
        return false
    }

    private fun rejected(reason: String) = AiProposalValidationResult(
        status = AiProposalValidationStatus.REJECTED,
        reasons = listOf(reason)
    )
}
