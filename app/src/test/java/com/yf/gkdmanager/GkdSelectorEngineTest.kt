package com.yf.gkdmanager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GkdSelectorEngineTest {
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

    @Test
    fun officialEngineCompilesTypesAndMatchesResourceIdExactly() {
        val nodes = listOf(
            node(1, "android.widget.Button", resourceId = "example:id/close", clickable = true),
            node(2, "android.widget.Button", resourceId = "example:id/cancel", clickable = true)
        )
        val result = GkdSelectorEngine.validateAndMatch(
            selectorSource = "@Button[id='example:id/close']",
            nodes = nodes,
            expectedActionNodeId = 1
        )
        assertTrue(result.compiled)
        assertTrue(result.typeValidated)
        assertEquals(1, result.matchCount)
        assertEquals(listOf(1), result.matchedNodeIds)
        assertEquals(null, result.error)
    }

    @Test
    fun officialEngineRejectsMalformedSelectorSyntax() {
        val result = GkdSelectorEngine.validateAndMatch(
            selectorSource = "@Button[",
            nodes = listOf(node(1, "android.widget.Button", clickable = true)),
            expectedActionNodeId = 1
        )
        assertFalse(result.compiled)
        assertFalse(result.typeValidated)
        assertEquals(0, result.matchCount)
        assertTrue(result.error.orEmpty().contains("语法错误"))
    }

    @Test
    fun officialEngineRejectsUnknownSelectorProperties() {
        val result = GkdSelectorEngine.validateAndMatch(
            selectorSource = "@Button[notARealProperty=1]",
            nodes = listOf(node(1, "android.widget.Button", clickable = true)),
            expectedActionNodeId = 1
        )
        assertTrue(result.compiled)
        assertFalse(result.typeValidated)
        assertTrue(result.error.orEmpty().contains("类型错误"))
    }

    @Test
    fun officialEngineUsesVidSeparatelyFromResourceId() {
        val nodes = listOf(
            node(
                id = 7,
                className = "android.widget.Button",
                resourceId = "example:id/close",
                vid = "snapshot-node-7",
                clickable = true
            )
        )
        val byResourceId = GkdSelectorEngine.validateAndMatch(
            "@Button[id='example:id/close']", nodes, expectedActionNodeId = 7
        )
        val byVid = GkdSelectorEngine.validateAndMatch(
            "@Button[vid='snapshot-node-7']", nodes, expectedActionNodeId = 7
        )
        val wrongVid = GkdSelectorEngine.validateAndMatch(
            "@Button[vid='example:id/close']", nodes, expectedActionNodeId = 7
        )
        assertEquals(listOf(7), byResourceId.matchedNodeIds)
        assertEquals(listOf(7), byVid.matchedNodeIds)
        assertEquals(0, wrongVid.matchCount)
    }

    @Test
    fun officialEngineMatchesClickableAncestorThroughSnapshotRelationship() {
        val nodes = listOf(
            node(
                id = 10,
                className = "android.widget.Button",
                resourceId = "example:id/container",
                clickable = true
            ),
            node(
                id = 11,
                className = "android.widget.TextView",
                parentId = 10,
                text = "关闭"
            )
        )
        val result = GkdSelectorEngine.validateAndMatch(
            selectorSource = "@Button[id='example:id/container'] > TextView[text='关闭']",
            nodes = nodes,
            expectedActionNodeId = 10,
            startNodeId = 11
        )
        assertTrue(result.compiled)
        assertTrue(result.typeValidated)
        assertEquals(1, result.matchCount)
        assertEquals(listOf(10), result.matchedNodeIds)
    }

    @Test
    fun rejectsBroadClickableAncestorSelectorThatIgnoresSemanticTarget() {
        val nodes = listOf(
            node(
                id = 10,
                className = "android.widget.Button",
                resourceId = "example:id/container",
                clickable = true
            ),
            node(
                id = 11,
                className = "android.widget.TextView",
                parentId = 10,
                text = "关闭"
            )
        )
        val result = GkdSelectorEngine.validateAndMatch(
            selectorSource = "@Button[id='example:id/container']",
            nodes = nodes,
            expectedActionNodeId = 10,
            startNodeId = 11
        )
        assertTrue(result.compiled)
        assertTrue(result.typeValidated)
        assertEquals(1, result.matchCount)
        assertEquals(listOf(10), result.matchedStartNodeIds)
        assertTrue(result.error.orEmpty().contains("语义起点与提案指定目标节点不一致"))
    }

    @Test
    fun rejectsMultipleSemanticTargetsEvenWhenTheyResolveToSameClickableAncestor() {
        val nodes = listOf(
            node(10, "android.widget.Button", resourceId = "example:id/container", clickable = true),
            node(11, "android.widget.TextView", parentId = 10, text = "关闭"),
            node(12, "android.widget.TextView", parentId = 10, text = "关闭")
        )
        val result = GkdSelectorEngine.validateAndMatch(
            selectorSource = "@Button[id='example:id/container'] > TextView[text='关闭']",
            nodes = nodes,
            expectedActionNodeId = 10,
            startNodeId = 11
        )
        assertTrue(result.compiled)
        assertTrue(result.typeValidated)
        assertEquals(2, result.matchCount)
        assertEquals(listOf(11, 12), result.matchedStartNodeIds)
        assertTrue(result.error.orEmpty().contains("匹配到 2 个语义起点"))
    }

    @Test
    fun idSelectorUsesResourceIdBeforeLegacyViewId() {
        val sourceNode = node(
            id = 7,
            className = "android.widget.Button",
            resourceId = "example:id/real",
            clickable = true
        ).copy(viewId = "legacy:id/old")
        val nodes = listOf(sourceNode)
        val byResourceId = GkdSelectorEngine.validateAndMatch(
            "@Button[id='example:id/real']", nodes, expectedActionNodeId = 7
        )
        val byLegacyViewId = GkdSelectorEngine.validateAndMatch(
            "@Button[id='legacy:id/old']", nodes, expectedActionNodeId = 7
        )
        assertEquals(1, byResourceId.matchCount)
        assertEquals(0, byLegacyViewId.matchCount)
    }

    @Test
    fun mapsOptionalSelectorStateAttributesFromSnapshot() {
        val sourceNode = node(
            id = 5,
            className = "android.widget.CheckBox",
            clickable = true
        ).copy(focusable = true, checkable = true, checked = false, editable = false)
        val nodes = listOf(sourceNode)
        val result = GkdSelectorEngine.validateAndMatch(
            selectorSource = "@CheckBox[focusable=true][checkable=true][checked=false][editable=false]",
            nodes = nodes,
            expectedActionNodeId = 5
        )
        assertTrue(result.compiled)
        assertTrue(result.typeValidated)
        assertEquals(1, result.matchCount)
        assertEquals(listOf(5), result.matchedNodeIds)
    }
}
