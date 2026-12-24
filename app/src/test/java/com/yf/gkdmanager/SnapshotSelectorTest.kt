package com.yf.gkdmanager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotSelectorTest {
    private fun node(id: Int, left: Int) = SnapshotNode(
        id = id,
        className = "android.view.ViewGroup",
        viewId = null,
        text = null,
        desc = null,
        clickable = true,
        visible = true,
        bounds = NodeBounds(left, 100, left + 80, 180),
        parentId = null,
        childCount = 0,
        longClickable = false,
        enabled = true,
    )

    @Test
    fun addsSupportedAttributesAndFindsUniqueBoundsCandidate() {
        val target = node(1, 100)
        val sibling = node(2, 250)
        val (selector, count) = target.bestSelector(listOf(target, sibling))
        assertEquals(1, count)
        assertTrue(selector.contains("[visibleToUser=true]"))
        assertTrue(selector.contains("[longClickable=false]"))
        assertTrue(selector.contains("[left=100]"))
        assertFalse(selector.contains("[enabled="))
    }

    @Test
    fun doesNotClaimUniquenessForIdenticalNodes() {
        val target = node(1, 100)
        val duplicate = node(2, 100)
        val (_, count) = target.bestSelector(listOf(target, duplicate))
        assertEquals(2, count)
    }
}
