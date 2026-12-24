package com.yf.gkdmanager

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleTitleMergeSafetyTest {
    private fun group(json: String) = JsonParser.parseString(json).asJsonObject

    @Test fun unrestrictedValidGroupIsSafe() {
        val target = group("""{"key":1,"name":"G","enable":true,"rules":[{"key":1,"matches":"[text=A]","action":"click"}]}""")
        assertEquals(RuleTitleMergeVerdict.SAFE, RuleTitleMergeSafety.assess(target, listOf(target), "DemoActivity").verdict)
    }

    @Test fun activityMismatchIsHardBlocked() {
        val target = group("""{"key":1,"name":"G","activityIds":["OldActivity"],"rules":[{"key":1,"matches":"[text=A]"}]}""")
        assertEquals(RuleTitleMergeVerdict.BLOCKED, RuleTitleMergeSafety.assess(target, listOf(target), "NewActivity").verdict)
    }

    @Test fun duplicateGroupKeyIsHardBlocked() {
        val target = group("""{"key":1,"name":"G","rules":[{"key":1,"matches":"[text=A]"}]}""")
        val other = group("""{"key":1,"name":"Other","rules":[{"key":2,"matches":"[text=B]"}]}""")
        assertEquals(RuleTitleMergeVerdict.BLOCKED, RuleTitleMergeSafety.assess(target, listOf(target, other), "DemoActivity").verdict)
    }

    @Test fun duplicateRuleKeyInUnrelatedGroupDoesNotBlockMerge() {
        val target = group("""{"key":1,"name":"G","rules":[{"key":1,"matches":"[text=A]"}]}""")
        val other = group("""{"key":2,"name":"Other","rules":[{"key":1,"matches":"[text=B]"}]}""")
        assertEquals(RuleTitleMergeVerdict.SAFE, RuleTitleMergeSafety.assess(target, listOf(target, other), "DemoActivity").verdict)
    }

    @Test fun duplicateRuleKeyInsideTargetGroupIsHardBlocked() {
        val target = group("""{"key":1,"name":"G","rules":[{"key":1,"matches":"[text=A]"},{"key":1,"matches":"[text=B]"}]}""")
        assertEquals(RuleTitleMergeVerdict.BLOCKED, RuleTitleMergeSafety.assess(target, listOf(target), "DemoActivity").verdict)
    }

    @Test fun missingLegacyRuleKeyRequiresAiReview() {
        val target = group("""{"key":1,"name":"G","rules":[{"matches":"[text=A]"}]}""")
        assertEquals(RuleTitleMergeVerdict.NEEDS_AI, RuleTitleMergeSafety.assess(target, listOf(target), "DemoActivity").verdict)
    }

    @Test fun hardActivityMismatchIsNotHiddenByMissingRules() {
        val target = group("""{"key":1,"name":"G","activityIds":["OldActivity"]}""")
        val result = RuleTitleMergeSafety.assess(target, listOf(target), "NewActivity")
        assertEquals(RuleTitleMergeVerdict.BLOCKED, result.verdict)
    }

    @Test fun duplicateIncomingRuleIsBlocked() {
        val target = group("""{"key":1,"name":"G","rules":[{"key":1,"matches":"[text=A]","action":"click"}]}""")
        val incoming = group("""{"matches":"[text=A]","action":"click"}""")
        assertEquals(RuleTitleMergeVerdict.BLOCKED, RuleTitleMergeSafety.assess(target, listOf(target), "DemoActivity", listOf(incoming)).verdict)
    }

    @Test fun duplicateRulesInsideIncomingBatchAreHardBlocked() {
        val target = group("""{"key":1,"name":"G","rules":[{"key":1,"matches":"[text=A]"}]}""")
        val first = group("""{"matches":"[text=B]","action":"click"}""")
        val second = group("""{"matches":"[text=B]","action":"click"}""")
        assertEquals(
            RuleTitleMergeVerdict.BLOCKED,
            RuleTitleMergeSafety.assess(target, listOf(target), "DemoActivity", listOf(first, second)).verdict
        )
    }

    @Test fun aiParserFailsClosed() {
        assertEquals("UNCERTAIN", RuleTitleMergeSafety.parseAiDecision("not json").first)
        assertEquals("SAFE", RuleTitleMergeSafety.parseAiDecision("""{"decision":"SAFE","reasons":["compatible"]}""").first)
    }

    @Test fun candidatesOnlyReadMatchingApplication() {
        val published = """{"apps":[{"id":"demo.app","groups":[{"key":1,"name":"G","rules":[{"key":1,"matches":"[text=A]"}]}]},{"id":"other.app","groups":[{"key":1,"name":"Other","rules":[]}]}]}"""
        val custom = """{"apps":[{"id":"demo.app","groups":[]}]}"""
        val candidates = RuleTitleMergeSafety.collectCandidates("demo.app", "DemoActivity", published, custom)
        assertEquals(listOf("G"), candidates.map { it.name })
        assertTrue(candidates.single().assessment.verdict == RuleTitleMergeVerdict.SAFE)
    }
}
