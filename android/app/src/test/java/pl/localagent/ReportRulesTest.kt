package pl.localagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportRulesTest {
    @Test fun repoFormat() {
        assertTrue(ReportRules.validRepo("Typh0nn/agent-reports"))
        assertTrue(ReportRules.validRepo("Typh0nn/.github"))
        assertFalse(ReportRules.validRepo("agent-reports"))
        assertFalse(ReportRules.validRepo("a/b/c"))
        assertFalse(ReportRules.validRepo("a/.."))
        assertFalse(ReportRules.validRepo("https://github.com/a/b"))
    }

    @Test fun idIsSafeInFilePath() {
        assertTrue(ReportRules.validId("r20261202-1"))
        assertFalse(ReportRules.validId("../x"))
        assertFalse(ReportRules.validId("a/b"))
        assertFalse(ReportRules.validId(""))
    }

    @Test fun daysClamped() {
        assertEquals(7, ReportRules.days(null))
        assertEquals(1, ReportRules.days(0))
        assertEquals(30, ReportRules.days(365))
    }

    @Test fun scopeNeverExceedsAllowed() {
        assertEquals(ReportRules.ALLOWED, ReportRules.scope(emptyList()))
        assertEquals(listOf("chat"), ReportRules.scope(listOf("chat", "screen", "camera")))
        assertEquals(emptyList<String>(), ReportRules.scope(listOf("screen", "browse")))
    }
}
