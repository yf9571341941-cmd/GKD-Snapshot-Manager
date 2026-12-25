package com.yf.gkdmanager

import org.junit.Assert.assertEquals
import org.junit.Test

class NodeValidatorTest {
    private fun node(
        id: Int,
        clickable: Boolean = true,
        bounds: NodeBounds = NodeBounds(100, 100, 180, 180),
        parentId: Int? = null
    ) = SnapshotNode(
        id = id,
        className = "android.view.View",
        viewId = "test:id/node$id",
        text = null,
        desc = null,
        clickable = clickable,
        visible = true,
        bounds = bounds,
        parentId = parentId,
        childCount = 0,
        longClickable = false,
        enabled = true
    )

    @Test
    fun uniqueSmallClickableNodeIsStructurallyVerified() {
        val target = node(1)
        val result = NodeValidator.validate(target, listOf(target), "@View[id=\"test:id/node1\"]", 1,
            target, 1080, 2400)
        assertEquals(NodeValidationStatus.STRUCTURE_VERIFIED, result.status)
    }

    @Test
    fun nonUniqueSelectorIsUnavailable() {
        val target = node(1)
        val duplicate = node(2)
        val result = NodeValidator.validate(target, listOf(target, duplicate), "@View", 2,
            target, 1080, 2400)
        assertEquals(NodeValidationStatus.UNAVAILABLE, result.status)
    }

    @Test
    fun oversizedClickTargetRequiresConfirmation() {
        val target = node(1, bounds = NodeBounds(0, 0, 1080, 1200))
        val result = NodeValidator.validate(target, listOf(target), "@View[id=\"test:id/node1\"]", 1,
            target, 1080, 2400)
        assertEquals(NodeValidationStatus.NEEDS_CONFIRMATION, result.status)
    }

    @Test
    fun missingClickPathIsUnavailable() {
        val target = node(1, clickable = false)
        val result = NodeValidator.validate(target, listOf(target), "@View[id=\"test:id/node1\"]", 1,
            null, 1080, 2400)
        assertEquals(NodeValidationStatus.UNAVAILABLE, result.status)
    }
}
