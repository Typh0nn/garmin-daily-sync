package pl.localagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodesTest {
    private val m = 60_000L

    @Test fun mergesShortPausesIntoOneMeeting() {
        val states = listOf(
            0L to "cisza",
            10 * m to "rozmowa", 14 * m to "cisza",   // pauza 2 min
            16 * m to "rozmowa", 30 * m to "cisza",
        )
        val e = Episodes.find(states, now = 40 * m)
        assertEquals(1, e.size)
        assertEquals(10 * m, e[0].start)
        assertEquals(30 * m, e[0].end)
        assertFalse(e[0].ongoing) // skończyła się 10 min temu
    }

    @Test fun shortChatIsNotAMeeting() {
        val e = Episodes.find(listOf(0L to "rozmowa", 3 * m to "cisza"), now = 20 * m)
        assertTrue(e.isEmpty())
    }

    @Test fun ongoingWhileTalkingOrJustPaused() {
        val talking = Episodes.find(listOf(0L to "rozmowa"), now = 8 * m)
        assertTrue(talking.single().ongoing)
        val paused = Episodes.find(listOf(0L to "rozmowa", 8 * m to "cisza"), now = 9 * m)
        assertTrue(paused.single().ongoing) // 1 min ciszy < 3 min
    }

    @Test fun phoneCallCountsAsTalk() {
        val e = Episodes.find(listOf(0L to "telefon", 12 * m to "cisza"), now = 30 * m)
        assertEquals(12 * m, e.single().durationMs)
    }

    @Test fun stressStatsAndElevation() {
        val samples = listOf(5 * m to 30, 10 * m to 80, 13 * m to 85, 18 * m to 78, 40 * m to 20)
        val s = Episodes.stress(samples, 9 * m, 20 * m)!!
        assertEquals(3, s.samples)
        assertEquals(81, s.avg)
        assertEquals(85, s.max)
        assertEquals(8, s.highMinutes) // 10–18 min
        assertTrue(Episodes.elevated(s, baseline = 30))
        assertNull(Episodes.stress(samples, 50 * m, 60 * m))
        assertFalse(Episodes.elevated(Episodes.Stats(4, 28, 40, 0), baseline = 25))
    }
}
