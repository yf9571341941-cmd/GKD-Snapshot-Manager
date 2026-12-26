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
        resourceId = resourceId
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
        assertTrue(result.selector.orEmpty().contains("example:id/close"))
        assertFalse(result.selector.orEmpty().contains("Fake"))
    }

    @Test
    fun rejectsPackageMismatch() {
        val nodes = listOf(node(2, "android.widget.Button", resourceId = "example:id/close", clickable = true))
        val result = AiRuleProposalValidator.validate(
            proposal(packageName = "other.app"), "example.app", "example.app.MainActivity", nodes
        )
        assertEquals(AiProposalValidationStatus.REJECTED, result.status)
    }

    @Test
    fun rejectsNonAncestorClickTarget() {
        val nodes = listOf(
            node(1, "android.view.ViewGroup", clickable = true),
            node(2, "android.widget.TextView", parentId = null, text = "关闭"),
            node(3, "android.widget.Button", clickable = true)
        )
        val result = AiRuleProposalValidator.validate(
            proposal(targetId = 2, clickId = 3, selector = "@TextView[text=\"关闭\"]"),
            "example.app", "example.app.MainActivity", nodes
        )
        assertEquals(AiProposalValidationStatus.REJECTED, result.status)
    }

    @Test
    fun requiresActivityEvidence() {
        val nodes = listOf(node(2, "android.widget.Button", resourceId = "example:id/close", clickable = true))
        val result = AiRuleProposalValidator.validate(
            proposal(activityId = "example.app.OtherActivity"), "example.app", "example.app.MainActivity", nodes
        )
        assertEquals(AiProposalValidationStatus.REJECTED, result.status)
    }

    @Test
    fun missingSnapshotActivityNeedsUserInput() {
        val nodes = listOf(node(2, "android.widget.Button", resourceId = "example:id/close", clickable = true))
        val result = AiRuleProposalValidator.validate(proposal(), "example.app", "", nodes)
        assertEquals(AiProposalValidationStatus.NEEDS_USER_INPUT, result.status)
    }
}
