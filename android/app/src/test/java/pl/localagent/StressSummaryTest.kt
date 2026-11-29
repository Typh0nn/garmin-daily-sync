package pl.localagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StressSummaryTest {
    private val min = 60_000L

    @Test fun peakIsHighestValue() {
        val s = listOf(0L to 20, 3 * min to 86, 6 * min to 40)
        assertEquals(3 * min to 86, StressSummary.peak(s))
    }

    @Test fun mergesCloseHighSamplesAndDropsShortSpikes() {
        val s = listOf(
            0L to 80, 3 * min to 90, 9 * min to 78,      // jeden okres 0–9 min (przerwy ≤ 10 min)
            30 * min to 85,                               // pojedynczy skok — za krótki
            60 * min to 77, 64 * min to 79, 70 * min to 30 // 60–64 min: tylko 4 min — za krótki
        )
        val p = StressSummary.highPeriods(s)
        assertEquals(listOf(Triple(0L, 9 * min, 90)), p)
    }

    @Test fun noSamplesNoDescription() = assertNull(StressSummary.describe(emptyList()))
}
