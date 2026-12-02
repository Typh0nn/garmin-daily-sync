package pl.localagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleMathTest {
    private val m = RuleMath.MIN

    @Test fun clockParsingAndFormat() {
        assertEquals(22 * 60 + 15, RuleMath.parseHm("22:15"))
        assertEquals(7 * 60, RuleMath.parseHm(" 7:00 "))
        assertNull(RuleMath.parseHm("24:00"))
        assertNull(RuleMath.parseHm("22.15"))
        assertEquals("23:15", RuleMath.formatHm(-45))
        assertEquals("00:30", RuleMath.formatHm(1470))
    }

    @Test fun numbersOutsideRangeRejected() {
        assertEquals(20, RuleMath.parseNumber("20", 5..120))
        assertNull(RuleMath.parseNumber("2", 5..120))
        assertNull(RuleMath.parseNumber("abc", 5..120))
    }

    @Test fun typicalSleepAcrossMidnight() {
        // 23:30, 00:30, 00:10 → mediana 00:10 (nie środek doby)
        assertEquals(10, RuleMath.typicalSleep(listOf(23 * 60 + 30, 30, 10)))
        assertNull(RuleMath.typicalSleep(listOf(23 * 60, 23 * 60)))
    }

    @Test fun windDownWindowWrapsMidnight() {
        assertTrue(RuleMath.inWindDown(23 * 60 + 50, 22 * 60 + 30))
        assertTrue(RuleMath.inWindDown(60, 22 * 60 + 30))
        assertFalse(RuleMath.inWindDown(22 * 60, 22 * 60 + 30))
        assertFalse(RuleMath.inWindDown(3 * 60, 22 * 60 + 30))
    }

    @Test fun doomscrollNeedsMostMinutesAndRecentScroll() {
        val now = 1_000 * m
        val steady = (0 until 14).map { now - it * m to "app.feed" } // 14 z 20 minut
        assertEquals("app.feed", RuleMath.doomscroll(steady, now, 20))
        val sparse = (0 until 5).map { now - it * 4 * m to "app.feed" }
        assertNull(RuleMath.doomscroll(sparse, now, 20))
        val stopped = steady.map { it.first - 10 * m to it.second } // ostatnie przewinięcie 10 min temu
        assertNull(RuleMath.doomscroll(stopped, now, 20))
    }

    @Test fun sustainedStressNeedsCoverage() {
        val samples = (0..20 step 3).map { 1_000 * m + it * m to 70 }
        assertEquals(1_000 * m + 18 * m to 70, RuleMath.sustained(samples, 20))
        assertNull(RuleMath.sustained(samples.takeLast(2), 20))
    }

    @Test fun episodesDoNotOverlap() {
        val high = (0 until 60).map { it * m to 80 } // godzina wysokiego stresu
        assertEquals(3, RuleMath.episodes(high, 76, 20))
        assertEquals(0, RuleMath.episodes(high.map { it.first to 40 }, 76, 20))
    }

    @Test fun percentile() = assertEquals(80, RuleMath.percentile((1..100).toList(), 0.8))
}
