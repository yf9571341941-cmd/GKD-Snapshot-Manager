package com.yf.gkdmanager

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleHealthTest {
    private val source = """{"apps":[{"id":"demo.app","groups":[{"name":"第一组","rules":[{"key":1,"matches":"[bounds=\"10,20,300,400\"]"}]}]}]}"""

    @Test
    fun detectsBoundsSelectorAndMarksItRepairable() {
        val report = RuleHealthChecker.inspect(source)
        assertEquals(1, report.rulesChecked)
        assertEquals(1, report.repairable)
        assertTrue(report.issues.any { it.message.contains("[bounds=...]") && it.repairable })
    }

    @Test
    fun repairsBoundsSelectorWithoutBreakingJson() {
        val repaired = RuleHealthChecker.repairKnownBounds(source)
        JsonParser.parseString(repaired)
        assertTrue(repaired.contains("[left=10][top=20][right=300][bottom=400]"))
        assertFalse(repaired.contains("[bounds="))
        assertTrue(RuleHealthChecker.diffSummary(source, repaired).contains("已修复 1 处"))
    }

    @Test
    fun leavesSourceUnchangedWhenBoundsSelectorIsAbsent() {
        val clean = """{"apps":[{"id":"demo.app","groups":[{"name":"第一组","rules":[{"key":1,"matches":"[text=确定]"}]}]}]}"""
        assertEquals(clean, RuleHealthChecker.repairKnownBounds(clean))
        assertEquals(0, RuleHealthChecker.inspect(clean).repairable)
    }

    @Test
    fun allowsSameRuleKeyInDifferentGroups() {
        val data = """{"apps":[{"id":"demo.one","groups":[{"name":"第一组","rules":[{"key":0,"matches":"[text=一]"}]},{"name":"第二组","rules":[{"key":0,"matches":"[text=二]"}]}]}]}"""
        val report = RuleHealthChecker.inspect(data)
        assertEquals(2, report.rulesChecked)
        assertFalse(report.issues.any { it.message.contains("重复 Key") })
    }

    @Test
    fun detectsDuplicateKeysOnlyInsideSameGroup() {
        val data = """{"apps":[{"id":"demo.one","groups":[{"name":"第一组","rules":[{"key":7,"matches":"[text=一]"},{"key":7,"matches":"[text=二]"}]},{"name":"第二组","rules":[{"key":7,"matches":"[text=三]"}]}]}]}"""
        val report = RuleHealthChecker.inspect(data)
        val duplicate = report.issues.single { it.message.contains("重复 Key") }
        assertEquals("第一组", duplicate.groupName)
        assertEquals(7, duplicate.key)
        assertTrue(duplicate.message.contains("2 条规则"))
    }

    @Test
    fun validatesPreKeysWithinCurrentGroupOnly() {
        val data = """{"apps":[{"id":"demo.one","groups":[{"name":"第一组","rules":[{"key":1,"matches":"[text=一]"}]},{"name":"第二组","rules":[{"key":2,"preKeys":[1],"matches":"[text=二]"}]}]}]}"""
        val report = RuleHealthChecker.inspect(data)
        assertTrue(report.issues.any { it.groupName == "第二组" && it.message.contains("preKeys") })
    }

    @Test
    fun repairIssueContainsGuardFingerprints() {
        val report = RuleHealthChecker.inspect(source)
        val issue = report.issues.first { it.repairable }
        assertEquals("demo.app", issue.appId)
        assertTrue(!issue.fingerprint.isNullOrBlank())
        assertTrue(!issue.repairedFingerprint.isNullOrBlank())
        assertTrue(issue.fingerprint != issue.repairedFingerprint)
    }
}
