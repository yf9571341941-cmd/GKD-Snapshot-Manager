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
    val selectorSource: String? = null,
    val matchCount: Int = 0,
    val engineCompiled: Boolean = false,
    val typeValidated: Boolean = false,
    val matchedStartNodeIds: List<Int> = emptyList(),
    val matchedNodeIds: List<Int> = emptyList(),
    val runtimeVerified: Boolean = false,
    val repairableByAi: Boolean = false,
    val reasons: List<String> = emptyList()
)

/**
 * Treats Ark output as untrusted data. An AI selector is only a candidate:
 * the official GKD engine must compile it, type-check it and match exactly the
 * proposed action node. A locally generated selector is tried as a safe fallback.
 */
internal object AiRuleProposalValidator {
    fun validate(
        rawJson: String,
        expectedPackageName: String,
        expectedActivityId: String,
        nodes: List<SnapshotNode>
    ): AiProposalValidationResult {
        val root = runCatching { JsonParser.parseString(rawJson).asJsonObject }.getOrNull()
            ?: return rejected("AI 返回内容不是合法 JSON 对象", repairable = true)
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
            val raw = value.asJsonPrimitive.asString
            if (!raw.matches(Regex("-?\\d+"))) return null
            return raw.toIntOrNull()
        }
        val targetId = intField("targetNodeId")
            ?: return rejected("AI 提案缺少有效 targetNodeId", repairable = true)
        val clickTargetId = intField("clickTargetNodeId")
            ?: return rejected("AI 提案缺少有效 clickTargetNodeId", repairable = true)
        val target = nodes.firstOrNull { it.id == targetId }
            ?: return rejected("AI 引用了当前快照中不存在的目标节点", repairable = true)
        val clickTarget = nodes.firstOrNull { it.id == clickTargetId }
            ?: return rejected("AI 引用了当前快照中不存在的点击节点", repairable = true)
        if (!target.visible || !target.enabled) {
            return rejected("目标节点不可见或未启用", repairable = true)
        }
        if (!clickTarget.clickable || !clickTarget.visible || !clickTarget.enabled) {
            return rejected("点击节点必须是可见、启用且 clickable 的节点", repairable = true)
        }
        if (target.id == clickTarget.id) {
            if (!target.clickable) return rejected("目标节点自身不可点击", repairable = true)
        } else if (!isAncestor(clickTarget, target, nodes)) {
            return rejected("点击节点不是目标节点的真实祖先，已拒绝该提案", repairable = true)
        }
        val action = root.get("action")?.takeIf { it.isJsonPrimitive }?.asString
        if (action != "click") return rejected("AI 提案动作不在当前自动验证范围内", repairable = true)

        val proposedSelector = root.get("selector")?.takeIf { it.isJsonPrimitive }?.asString
        val local = if (target.id == clickTarget.id) target.bestSelector(nodes)
            else target.bestSelectorWithClickableAncestor(clickTarget, nodes)

        val candidates = buildList {
            proposedSelector?.takeIf { it.isNotBlank() }?.let { add(it to "AI") }
            if (local.second == 1 && local.first != proposedSelector) add(local.first to "LOCAL")
        }
        if (candidates.isEmpty()) {
            val localReason = "本地兜底选择器在当前快照中的启发式匹配数为 ${local.second}，无法唯一定位"
            return AiProposalValidationResult(
                status = AiProposalValidationStatus.REJECTED,
                targetNodeId = target.id,
                clickTargetNodeId = clickTarget.id,
                selector = local.first,
                repairableByAi = true,
                reasons = listOf(
                    proposedSelector?.takeIf { it.isNotBlank() }?.let { "AI 选择器未能通过官方 GKD 引擎验证" }
                        ?: "AI 提案缺少候选选择器",
                    localReason
                )
            )
        }

        val failures = mutableListOf<String>()
        var lastEngine: GkdSelectorEngineResult? = null
        for ((candidateSelector, source) in candidates) {
            val engine = GkdSelectorEngine.validateAndMatch(
                selectorSource = candidateSelector,
                nodes = nodes,
                expectedActionNodeId = clickTarget.id,
                startNodeId = target.id
            )
            lastEngine = engine
            val passed = engine.compiled && engine.typeValidated && engine.matchCount == 1 &&
                engine.matchedStartNodeIds.singleOrNull() == target.id &&
                engine.matchedNodeIds.singleOrNull() == clickTarget.id
            if (passed) {
                val reasons = buildList {
                    add("已通过官方 GKD 选择器语法解析、类型检查和快照唯一匹配；目标应用实机运行尚未验证。")
                    if (source == "LOCAL" && proposedSelector != null) {
                        add("AI 原始选择器未通过引擎验证，已回退到本地生成且通过验证的选择器。")
                    }
                }
                return AiProposalValidationResult(
                    status = AiProposalValidationStatus.SNAPSHOT_MATCHED,
                    targetNodeId = target.id,
                    clickTargetNodeId = clickTarget.id,
                    selector = candidateSelector,
                    selectorSource = source,
                    matchCount = engine.matchCount,
                    engineCompiled = engine.compiled,
                    typeValidated = engine.typeValidated,
                    matchedStartNodeIds = engine.matchedStartNodeIds,
                    matchedNodeIds = engine.matchedNodeIds,
                    reasons = reasons
                )
            }
            failures += "${source} 选择器：${engine.error ?: "官方 GKD 引擎验证未通过"}"
        }

        val engine = lastEngine
        return AiProposalValidationResult(
            status = AiProposalValidationStatus.REJECTED,
            targetNodeId = target.id,
            clickTargetNodeId = clickTarget.id,
            selector = local.first,
            matchCount = engine?.matchCount ?: 0,
            engineCompiled = engine?.compiled ?: false,
            typeValidated = engine?.typeValidated ?: false,
            matchedStartNodeIds = engine?.matchedStartNodeIds.orEmpty(),
            matchedNodeIds = engine?.matchedNodeIds.orEmpty(),
            repairableByAi = true,
            reasons = failures.ifEmpty { listOf("AI 选择器和本地兜底选择器均未通过官方 GKD 引擎验证") }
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

    private fun rejected(reason: String, repairable: Boolean = false) = AiProposalValidationResult(
        status = AiProposalValidationStatus.REJECTED,
        repairableByAi = repairable,
        reasons = listOf(reason)
    )
}
