package com.yf.gkdmanager

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotStructureNormalizerTest {
    @Test
    fun readsStandardGkdPidAndDoesNotConfuseResourceIdWithNodeId() {
        val root = JsonParser.parseString(
            """{
              "appId":"example.app",
              "appInfo":{"name":"Example"},
              "nodes":[
                {"id":855,"attr":{"name":"android.view.ViewGroup","id":"example:id/container","clickable":true}},
                {"id":856,"pid":855,"attr":{"name":"android.widget.TextView","text":"打卡领成长值","clickable":false}}
              ]
            }"""
        ).asJsonObject

        val result = SnapshotStructureNormalizer.normalize(root)
        assertEquals("example.app", result.packageName)
        assertEquals(855, result.nodes[0].id)
        assertEquals("example:id/container", result.nodes[0].viewId)
        assertEquals(855, result.nodes[1].parentId)
        assertEquals("打卡领成长值", result.nodes[1].text)
    }

    @Test
    fun preservesNodeIdResourceIdAndVidAsSeparateFields() {
        val root = JsonParser.parseString(
            """{
              "appId":"example.identifiers",
              "nodes":[
                {
                  "id":17,
                  "vid":"legacy-view-17",
                  "attr":{
                    "name":"android.widget.TextView",
                    "id":"example:id/action",
                    "text":"目标"
                  }
                }
              ]
            }"""
        ).asJsonObject

        val node = SnapshotStructureNormalizer.normalize(root).nodes.single()
        assertEquals(17, node.id)
        assertEquals("example:id/action", node.resourceId)
        assertEquals("legacy-view-17", node.vid)
        assertEquals("example:id/action", node.viewId)
    }

    @Test
    fun doesNotTreatNumericNodeIdentityAsResourceId() {
        val root = JsonParser.parseString(
            """{
              "appId":"example.numeric",
              "nodes":[{"id":42,"name":"android.view.View"}]
            }"""
        ).asJsonObject

        val node = SnapshotStructureNormalizer.normalize(root).nodes.single()
        assertEquals(42, node.id)
        assertNull(node.resourceId)
        assertNull(node.vid)
    }

    @Test
    fun readsNestedNodeCollectionAndStringParentReference() {
        val root = JsonParser.parseString(
            """{
              "data":{
                "packageName":"example.nested",
                "hierarchy":{
                  "nodeList":[
                    {"id":"root-node","attributes":{"className":"android.view.ViewGroup","clickable":true}},
                    {"id":"text-node","parent":{"id":"root-node"},"attributes":{"className":"android.widget.TextView","text":"目标"}}
                  ]
                }
              }
            }"""
        ).asJsonObject

        val result = SnapshotStructureNormalizer.normalize(root)
        assertEquals("example.nested", result.packageName)
        assertEquals(2, result.nodes.size)
        assertEquals(result.nodes[0].id, result.nodes[1].parentId)
        assertTrue(result.warnings.any { it.contains("非标准路径") })
    }

    @Test
    fun canBuildParentLinksFromChildrenWhenParentIsAbsent() {
        val root = JsonParser.parseString(
            """{
              "appId":"example.children",
              "nodes":[
                {"id":1,"children":[2],"name":"android.view.ViewGroup","clickable":true},
                {"id":2,"name":"android.widget.TextView","text":"child"}
              ]
            }"""
        ).asJsonObject

        val result = SnapshotStructureNormalizer.normalize(root)
        assertEquals(1, result.nodes[1].parentId)
    }

    @Test
    fun supportsArrayBoundsAndReportsBrokenParentReference() {
        val root = JsonParser.parseString(
            """{
              "appId":"example.bounds",
              "nodes":[
                {"id":1,"bounds":[10,20,110,120],"name":"android.view.View","parentId":999}
              ]
            }"""
        ).asJsonObject

        val result = SnapshotStructureNormalizer.normalize(root)
        assertEquals(NodeBounds(10,20,110,120), result.nodes.single().bounds)
        assertTrue(result.warnings.any { it.contains("父节点引用") || it.contains("父节点") })
    }

    @Test
    fun breaksHierarchyCyclesInsteadOfLeavingUnsafeParentChain() {
        val root = JsonParser.parseString(
            """{
              "appId":"example.cycle",
              "nodes":[
                {"id":1,"parentId":2,"name":"android.view.View"},
                {"id":2,"parentId":1,"name":"android.view.View"}
              ]
            }"""
        ).asJsonObject

        val result = SnapshotStructureNormalizer.normalize(root)
        assertTrue(result.warnings.any { it.contains("循环") })
        assertTrue(result.nodes.all { it.parentId == null })
    }

    @Test
    fun reportsMissingPackageInsteadOfInventingOne() {
        val root = JsonParser.parseString(
            """{"nodes":[{"id":1,"name":"android.view.View"}]}"""
        ).asJsonObject

        val result = SnapshotStructureNormalizer.normalize(root)
        assertTrue(result.packageName.isBlank())
        assertTrue(result.warnings.any { it.contains("应用包名") })
    }

    @Test
    fun treatsMinusOneParentReferenceAsRootInsteadOfBrokenLink() {
        val root = JsonParser.parseString(
            """{
              "appId":"example.root",
              "nodes":[
                {"id":0,"pid":-1,"name":"android.view.ViewGroup","clickable":true},
                {"id":1,"pid":0,"name":"android.widget.TextView","text":"child"}
              ]
            }"""
        ).asJsonObject

        val result = SnapshotStructureNormalizer.normalize(root)
        assertNull(result.nodes.first { it.id == 0 }.parentId)
        assertEquals(0, result.nodes.first { it.id == 1 }.parentId)
        assertFalse(result.warnings.any { it.contains("父节点引用") })
    }


    @Test
    fun parsesOptionalSelectorStateAttributesWithoutInventingMissingValues() {
        val root = JsonParser.parseString(
            """{
              "appId":"example.state",
              "nodes":[
                {"id":1,"attr":{
                  "name":"android.widget.CheckBox",
                  "focusable":true,
                  "checkable":true,
                  "checked":false,
                  "editable":false
                }},
                {"id":2,"attr":{"name":"android.widget.View"}}
              ]
            }"""
        ).asJsonObject
        val nodes = SnapshotStructureNormalizer.normalize(root).nodes
        assertEquals(true, nodes[0].focusable)
        assertEquals(true, nodes[0].checkable)
        assertEquals(false, nodes[0].checked)
        assertEquals(false, nodes[0].editable)
        assertNull(nodes[1].focusable)
        assertNull(nodes[1].checkable)
        assertNull(nodes[1].checked)
        assertNull(nodes[1].editable)
    }
}
