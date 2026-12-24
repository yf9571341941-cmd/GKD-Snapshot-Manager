package com.yf.gkdmanager

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleHealthTest {
    private val source = """{"apps":[{"id":"demo.app","groups":[{"rules":[{"key":1,"matches":"[bounds=\\"10,20,300,400\\"]"}]}]}]}"""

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
}
