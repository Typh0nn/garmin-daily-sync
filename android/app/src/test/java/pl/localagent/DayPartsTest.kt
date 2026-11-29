package pl.localagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DayPartsTest {
    private val h = DayParts.HOUR
    private val day = 100 * 24 * h

    @Test fun averagesPerPartOfDay() {
        val s = listOf(day + 1 * h to 20, day + 2 * h to 30, day + 9 * h to 60, day + 20 * h to 40)
        assertEquals(listOf(25, 60, null, 40), DayParts.averages(s, day))
    }

    @Test fun sleepWindowFromPreviousEveningToMidday() {
        val stages = listOf(day - 8 * h, day - 1 * h, day + 3 * h, day + 7 * h, day + 15 * h)
        assertEquals(day - 1 * h to day + 7 * h, DayParts.sleepWindow(stages, day))
        assertNull(DayParts.sleepWindow(emptyList(), day))
    }
}
