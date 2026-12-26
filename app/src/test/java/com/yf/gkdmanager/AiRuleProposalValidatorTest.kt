package com.yf.gkdmanager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiRuleProposalValidatorTest {
    private fun node(
        id: Int,
        className: String,
        parentId: Int? = null,
        resourceId: String? = null,
        vid: String? = null,
        text: String? = null,
        clickable: Boolean = false
    ) = SnapshotNode(
        id = id,
        className = className,
        viewId = resourceId,
        text = text,
        desc = null,
        clickable = clickable,
        visible = true,
        bounds = NodeBounds(id * 10, 10, id * 10 + 40, 50),
        parentId = parentId,
        childCount = 0,
        longClickable = false,
        enabled = true,
        resourceId = resourceId,
        vid = vid
    )

    private fun proposal(
        packageName: String = "example.app",
        activityId: String = "example.app.MainActivity",
        targetId: Int = 2,
        clickId: Int = 2,
        selector: String = "@Fake[anything=true]"
    ) = """{
        "decision":"PROPOSED",
        "packageName":"$packageName",
        "activityId":"$activityId",
        "targetNodeId":$targetId,
        "clickTargetNodeId":$clickId,
        "selector":"$selector",
        "action":"click",
        "explanation":"test",
        "evidence":[],
        "uncertainties":[]
    }"""

    @Test
    fun regeneratesSelectorLocallyInsteadOfTrustingAiSelector() {
        val nodes = listOf(node(2, "android.widget.Button", resourceId = "example:id/close", clickable = true))
        val result = AiRuleProposalValidator.validate(
            proposal(), "example.app", "example.app.MainActivity", nodes
        )
        assertEquals(AiProposalValidationStatus.SNAPSHOT_MATCHED, result.status)
        assertEquals(1, result.matchCount)
        assertEquals("LOCAL", result.selectorSource)
        assertTrue(result.engineCompiled)
        assertTrue(result.typeValidated)
        assertTrue(result.selector.orEmpty().contains("example:id/close"))
        assertFalse(result.selector.orEmpty().contains("Fake"))
    }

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
        val sharedBounds = NodeBounds(0, 0, 40, 40)
        val nodes = listOf(
            node(2, "android.widget.Button", resourceId = "example:id/close", clickable = true).copy(bounds = sharedBounds),
            node(3, "android.widget.Button", resourceId = "example:id/close", clickable = true).copy(bounds = sharedBounds)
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

    @Test
    fun rejectsNonAncestorClickTarget() {
        val nodes = listOf(
            node(1, "android.view.ViewGroup", clickable = true),
            node(2, "android.widget.TextView", parentId = null, text = "关闭"),
            node(3, "android.widget.Button", clickable = true)
        )
        val result = AiRuleProposalValidator.validate(
            proposal(targetId = 2, clickId = 3, selector = "@TextView[text='关闭']"),
            "example.app", "example.app.MainActivity", nodes
        )
        assertEquals(AiProposalValidationStatus.REJECTED, result.status)
    }

    @Test
    fun requiresActivityEvidence() {
        val nodes = listOf(node(2, "android.widget.Button", resourceId = "example:id/close", clickable = true))
        val result = AiRuleProposalValidator.validate(
            proposal(activityId = "example.app.OtherActivity"),
            "example.app", "example.app.MainActivity", nodes
        )
        assertEquals(AiProposalValidationStatus.REJECTED, result.status)
    }

    @Test
    fun missingSnapshotActivityNeedsUserInput() {
        val nodes = listOf(node(2, "android.widget.Button", resourceId = "example:id/close", clickable = true))
        val result = AiRuleProposalValidator.validate(proposal(), "example.app", "", nodes)
        assertEquals(AiProposalValidationStatus.NEEDS_USER_INPUT, result.status)
    }

    @Test
    fun aiCannotUseClickableAncestorSelectorWithoutMatchingTargetContent() {
        val nodes = listOf(
            node(10, "android.widget.Button", resourceId = "example:id/container", clickable = true),
            node(11, "android.widget.TextView", parentId = 10, text = "关闭")
        )
        val result = AiRuleProposalValidator.validate(
            proposal(targetId = 11, clickId = 10, selector = "@Button[id='example:id/container']"),
            "example.app", "example.app.MainActivity", nodes
        )
        assertEquals(AiProposalValidationStatus.SNAPSHOT_MATCHED, result.status)
        assertEquals("LOCAL", result.selectorSource)
        assertTrue(result.selector.orEmpty().contains("TextView"))
    }

    @Test
    fun localFallbackSelectorPrefersResourceIdOverLegacyViewId() {
        val sourceNode = node(
            id = 2,
            className = "android.widget.Button",
            resourceId = "example:id/real",
            clickable = true
        ).copy(viewId = "legacy:id/old")
        val result = AiRuleProposalValidator.validate(
            proposal(), "example.app", "example.app.MainActivity", listOf(sourceNode)
        )
        assertEquals(AiProposalValidationStatus.SNAPSHOT_MATCHED, result.status)
        assertTrue(result.selector.orEmpty().contains("example:id/real"))
        assertFalse(result.selector.orEmpty().contains("legacy:id/old"))
    }
}
