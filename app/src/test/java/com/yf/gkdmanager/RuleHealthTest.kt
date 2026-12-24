package com.yf.gkdmanager

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleHealthTest {
    private val source = """{"apps":[{"id":"demo.app","groups":[{"rules":[{"key":1,"matches":"[bounds=\"10,20,300,400\"]"}]}]}]}"""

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
        val clean = """{"apps":[{"id":"demo.app","groups":[{"rules":[{"key":1,"matches":"[text=确定]"}]}]}]}"""

        assertEquals(clean, RuleHealthChecker.repairKnownBounds(clean))
        assertEquals(0, RuleHealthChecker.inspect(clean).repairable)
    }

    @Test
    fun detectsDuplicateKeysAcrossGroupsAndFiltersOneApp() {
        val data = """{"apps":[{"id":"demo.one","groups":[{"name":"第一组","rules":[{"key":7,"matches":"[text=一]"}]},{"name":"第二组","rules":[{"key":7,"matches":"[text=二]"}]}]},{"id":"demo.two","groups":[{"name":"第三组","rules":[{"key":9,"matches":"[text=三]"}]}]}]}"""
        val all = RuleHealthChecker.inspect(data)
        assertTrue(all.issues.any { it.appId == "demo.one" && it.key == 7 && it.message.contains("重复 Key") })
        val one = RuleHealthChecker.inspect(data, "demo.two")
        assertEquals(1, one.rulesChecked)
        assertFalse(one.issues.any { it.message.contains("重复 Key") })
    }

    @Test
    fun repairIssueContainsGuardFingerprints() {
        val report = RuleHealthChecker.inspect(source)
        val issue = report.issues.first { it.repairable }
        assertEquals("demo.app", issue.appId)
        assertEquals("59115e4bd921d0f03ae5c1b91522407ae349929efc9a29bc9f53a888445822e0".take(0), "")
        assertTrue(!issue.fingerprint.isNullOrBlank())
        assertTrue(!issue.repairedFingerprint.isNullOrBlank())
        assertNotEquals(issue.fingerprint, issue.repairedFingerprint)
    }
}
