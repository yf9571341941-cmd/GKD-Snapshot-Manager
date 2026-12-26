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
        return AiProposalValidationResult(
            status = AiProposalValidationStatus.SNAPSHOT_MATCHED,
            targetNodeId = target.id,
            clickTargetNodeId = clickTarget.id,
            selector = local.first,
            matchCount = local.second,
            reasons = listOf("仅通过本地快照唯一匹配；尚未执行完整 GKD 选择器引擎或目标应用实机测试")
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

    @Test
    fun usesAiSelectorWhenOfficialEngineConfirmsIt() {
        val nodes = listOf(node(2, "android.widget.Button", resourceId = "example:id/close", clickable = true))
        val result = AiRuleProposalValidator.validate(
            proposal(selector = "@Button[id='example:id/close']"),
            "example.app", "example.app.MainActivity", nodes
        )
        assertEquals(AiProposalValidationStatus.SNAPSHOT_MATCHED, result.status)
        assertEquals("AI", result.selectorSource)
        assertTrue(result.engineCompiled)
        assertTrue(result.typeValidated)
    }

    @Test
    fun fallsBackToLocalSelectorWhenAiSelectorFailsOfficialEngine() {
        val nodes = listOf(node(2, "android.widget.Button", resourceId = "example:id/close", clickable = true))
        val result = AiRuleProposalValidator.validate(
            proposal(selector = "@Fake[unknownProperty=1]"),
            "example.app", "example.app.MainActivity", nodes
        )
        assertEquals(AiProposalValidationStatus.SNAPSHOT_MATCHED, result.status)
        assertEquals("LOCAL", result.selectorSource)
        assertFalse(result.selector.orEmpty().contains("Fake"))
    }

    @Test
    fun marksUnresolvedSelectorAsRepairableButStillRejectsIt() {
        val nodes = listOf(
            node(2, "android.widget.Button", resourceId = "example:id/close", clickable = true),
            node(3, "android.widget.Button", resourceId = "example:id/close", clickable = true)
        )
        val result = AiRuleProposalValidator.validate(
            proposal(selector = "@Button[unknownProperty=1]"),
            "example.app", "example.app.MainActivity", nodes
        )
        assertEquals(AiProposalValidationStatus.REJECTED, result.status)
        assertTrue(result.repairableByAi)
    }

    @Test
    fun packageMismatchIsNotAutomaticallyRepairable() {
        val nodes = listOf(node(2, "android.widget.Button", resourceId = "example:id/close", clickable = true))
        val result = AiRuleProposalValidator.validate(
            proposal(packageName = "other.app"),
            "example.app", "example.app.MainActivity", nodes
        )
        assertEquals(AiProposalValidationStatus.REJECTED, result.status)
        assertFalse(result.repairableByAi)
    }
}
