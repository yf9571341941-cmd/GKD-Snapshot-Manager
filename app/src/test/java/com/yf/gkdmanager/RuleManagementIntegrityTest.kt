package com.yf.gkdmanager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleManagementIntegrityTest {
    private val emptyExclusions = """{"excludedApps":[],"excludedGroups":[],"excludedRules":[],"deletedApps":[],"deletedGroups":[],"deletedRules":[]}"""
    private val emptyNames = """{"overrides":[]}"""
    private val emptyMerges = """{"ruleMerges":[],"groupMerges":[],"selectorRepairs":[]}"""

    @Test
    fun permanentAppDeletionKeepsTombstoneAndRemovesAllAppReferences() {
        val exclusions = """{"excludedApps":["demo.app"],"excludedGroups":[{"appId":"demo.app","groupName":"G"}],"excludedRules":[{"appId":"demo.app","groupName":"G","fingerprint":"x"}],"deletedApps":[],"deletedGroups":[{"appId":"demo.app","groupName":"Old"}],"deletedRules":[]}"""
        val names = """{"overrides":[{"appId":"demo.app","originalName":"G","newName":"Renamed"},{"appId":"other.app","originalName":"G","newName":"Keep"}]}"""
        val merges = """{"ruleMerges":[{"appId":"demo.app"}],"groupMerges":[{"appId":"demo.app"}],"selectorRepairs":[{"appId":"demo.app"}]}"""
        val result = RuleManagementIntegrity.cleanup(exclusions, names, merges, "demo.app")
        val report = RuleManagementIntegrity.validate(result.exclusions, result.nameOverrides, result.mergeOperations)
        assertTrue(report.errors.joinToString() , report.valid)
        assertTrue(result.exclusions.contains("demo.app"))
        assertFalse(result.nameOverrides.contains("demo.app"))
        assertFalse(result.mergeOperations.contains("demo.app"))
        assertTrue(result.nameOverrides.contains("other.app"))
    }

    @Test
    fun permanentGroupDeletionRemovesRenameAndMergeDependencies() {
        val exclusions = """{"deletedGroups":[],"excludedGroups":[],"excludedRules":[{"appId":"demo.app","groupName":"G","fingerprint":"r1"}],"deletedRules":[{"appId":"demo.app","groupName":"G","fingerprint":"r2"}]}"""
        val names = """{"overrides":[{"appId":"demo.app","originalName":"G","newName":"G2"}]}"""
        val merges = """{"ruleMerges":[{"appId":"demo.app","groupName":"G"}],"groupMerges":[{"appId":"demo.app","sourceGroupNames":["G","H"],"targetName":"H"}],"selectorRepairs":[{"appId":"demo.app","groupName":"G"}]}"""
        val result = RuleManagementIntegrity.cleanup(exclusions, names, merges, "demo.app", "G")
        val report = RuleManagementIntegrity.validate(result.exclusions, result.nameOverrides, result.mergeOperations)
        assertTrue(report.errors.joinToString("\\n"), report.valid)
        assertTrue(result.exclusions.contains("\"groupName\":\"G\""))
        assertFalse(result.nameOverrides.contains("\"originalName\":\"G\""))
        assertFalse(result.mergeOperations.contains("\"groupName\":\"G\""))
        assertFalse(result.mergeOperations.contains("\"sourceGroupNames\":[\"G\""))
    }

    @Test
    fun deletingMergedRuleRemovesMergeAndTombstonesEverySource() {
        val a = """{"key":1,"matches":"[text=A]"}"""
        val b = """{"key":2,"matches":"[text=B]"}"""
        val merged = """{"key":1,"anyMatches":["[text=A]","[text=B]"]}"""
        val fp = fingerprintForTest(merged)
        val merges = """{"ruleMerges":[{"appId":"demo.app","groupName":"G","sourceFingerprints":["source-a","source-b"],"mergedRule":$merged}],"groupMerges":[],"selectorRepairs":[]}"""
        val result = RuleManagementIntegrity.cleanup(emptyExclusions, emptyNames, merges, "demo.app", "G", setOf(fp))
        assertFalse(result.mergeOperations.contains("sourceFingerprints"))
        assertTrue(result.exclusions.contains("source-a"))
        assertTrue(result.exclusions.contains("source-b"))
        assertTrue(RuleManagementIntegrity.validate(result.exclusions, result.nameOverrides, result.mergeOperations).valid)
    }

    @Test
    fun deletingMergedGroupTombstonesEveryOriginalGroup() {
        val merges = """{"ruleMerges":[],"groupMerges":[{"appId":"demo.app","sourceGroupNames":["A","B"],"targetName":"Combined","sourceGroups":[{"name":"A","rules":[]},{"name":"B","rules":[]}]}],"selectorRepairs":[]}"""
        val names = """{"overrides":[{"appId":"demo.app","originalName":"A","newName":"A renamed"},{"appId":"demo.app","originalName":"Combined","newName":"Combined renamed"}]}"""
        val result = RuleManagementIntegrity.cleanup(emptyExclusions, names, merges, "demo.app", "Combined")
        assertFalse(result.nameOverrides.contains("A renamed"))
        assertFalse(result.nameOverrides.contains("Combined renamed"))
        assertTrue(result.exclusions.contains("\"groupName\":\"A\""))
        assertTrue(result.exclusions.contains("\"groupName\":\"B\""))
        assertFalse(result.mergeOperations.contains("sourceGroupNames"))
        assertTrue(RuleManagementIntegrity.validate(result.exclusions, result.nameOverrides, result.mergeOperations).valid)
    }

    @Test
    fun deletingRuleFromMergedGroupMapsFingerprintToOriginalGroup() {
        val ruleA = """{"key":1,"matches":"[text=A]"}"""
        val keepA = """{"key":2,"matches":"[text=Keep]"}"""
        val ruleB = """{"key":3,"matches":"[text=B]"}"""
        val fp = rmFingerprint(com.google.gson.JsonParser.parseString(ruleA))
        val merges = """{"ruleMerges":[],"groupMerges":[{"appId":"demo.app","sourceGroupNames":["A","B"],"targetName":"Combined","sourceGroups":[{"name":"A","rules":[$ruleA,$keepA]},{"name":"B","rules":[$ruleB]}]}],"selectorRepairs":[]}"""
        val result = RuleManagementIntegrity.cleanup(emptyExclusions, emptyNames, merges, "demo.app", "Combined", setOf(fp))
        assertTrue(result.exclusions.contains("\"groupName\":\"A\""))
        assertTrue(result.exclusions.contains(fp))
        assertFalse(result.exclusions.contains("\"groupName\":\"Combined\""))
        assertTrue(RuleManagementIntegrity.validate(result.exclusions, result.nameOverrides, result.mergeOperations).valid)
    }

    @Test
    fun deletingRepairedMergedRuleCascadesToOriginalSourceRules() {
        val a1 = """{"key":1,"matches":"[text=A1]"}"""
        val a2 = """{"key":2,"matches":"[text=A2]"}"""
        val aKeep = """{"key":3,"matches":"[text=KeepA]"}"""
        val b1 = """{"key":4,"matches":"[text=B1]"}"""
        val bKeep = """{"key":5,"matches":"[text=KeepB]"}"""
        val merged = """{"key":1,"anyMatches":["[text=A1]","[text=B1]"]}"""
        val mergedFp = fingerprintForTest(merged)
        val fp1 = rmFingerprint(com.google.gson.JsonParser.parseString(a1))
        val fpB = rmFingerprint(com.google.gson.JsonParser.parseString(b1))
        val merges = """{"ruleMerges":[{"appId":"demo.app","groupName":"Combined","sourceFingerprints":["$fp1","$fpB"],"mergedRule":$merged}],"groupMerges":[{"appId":"demo.app","sourceGroupNames":["A","B"],"targetName":"Combined","sourceGroups":[{"name":"A","rules":[$a1,$a2,$aKeep]},{"name":"B","rules":[$b1,$bKeep]}]}],"selectorRepairs":[{"appId":"demo.app","groupName":"Combined","sourceFingerprint":"$mergedFp","repairedFingerprint":"repair-fp"}]}"""
        val result = RuleManagementIntegrity.cleanup(emptyExclusions, emptyNames, merges, "demo.app", "Combined", setOf("repair-fp"))
        assertFalse(result.mergeOperations.contains("ruleMerges\":[{"))
        assertFalse(result.mergeOperations.contains("selectorRepairs\":[{"))
        assertTrue(result.exclusions.contains(fp1))
        assertTrue(result.exclusions.contains(fpB))
        assertTrue(result.exclusions.contains("\"groupName\":\"A\""))
        assertTrue(result.exclusions.contains("\"groupName\":\"B\""))
    }

    @Test
    fun validatorFindsDanglingMergeAndRenameReferences() {
        val exclusions = """{"deletedApps":["demo.app"],"deletedGroups":[],"deletedRules":[]}"""
        val names = """{"overrides":[{"appId":"demo.app","originalName":"G","newName":"G2"}]}"""
        val merges = """{"ruleMerges":[{"appId":"demo.app","groupName":"G","sourceFingerprints":["a","a"],"mergedRule":{}}],"groupMerges":[],"selectorRepairs":[]}"""
        val report = RuleManagementIntegrity.validate(exclusions, names, merges)
        assertFalse(report.valid)
        assertTrue(report.errors.any { it.contains("已永久删除的应用") })
        assertTrue(report.errors.any { it.contains("重复指纹") })
    }

    @Test
    fun cleanupFingerprintMatchesRuntimeFingerprintForSelectorsWithOperators() {
        val rule = """{"key":7,"matches":"@[clickable=true] > [text=确定]","snapshotUrls":"https://i.gkd.li/i/1"}"""
        val element = com.google.gson.JsonParser.parseString(rule)
        assertEquals(rmFingerprint(element), fingerprintForTest(rule))
    }

    @Test
    fun nonTargetApplicationRecordsRemainUntouched() {
        val names = """{"overrides":[{"appId":"other.app","originalName":"G","newName":"Renamed"}]}"""
        val result = RuleManagementIntegrity.cleanup(emptyExclusions, names, emptyMerges, "demo.app")
        assertTrue(result.nameOverrides.contains("other.app"))
        assertEquals(0, result.removedReferences)
    }

    private fun fingerprintForTest(json: String): String {
        val method = RuleManagementIntegrity::class.java.getDeclaredMethod(
            "fingerprint", com.google.gson.JsonElement::class.java
        )
        method.isAccessible = true
        return method.invoke(RuleManagementIntegrity, com.google.gson.JsonParser.parseString(json)) as String
    }
}
