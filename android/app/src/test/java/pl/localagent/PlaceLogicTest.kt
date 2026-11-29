package pl.localagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceLogicTest {
    private val home = PlaceLogic.Saved("dom", 52.2297, 21.0122, "DomWiFi")
    private val work = PlaceLogic.Saved("praca", 52.1800, 20.9500, null)

    @Test fun distanceIsReasonable() {
        val d = PlaceLogic.distanceM(52.2297, 21.0122, 52.2306, 21.0122) // ~100 m na północ
        assertTrue(d in 90.0..110.0)
    }

    @Test fun wifiWinsOverDistance() =
        assertEquals("dom", PlaceLogic.classify(52.18, 20.95, 0f, "DomWiFi", listOf(home, work)))

    @Test fun withinRadiusOfSavedPlace() =
        assertEquals("praca", PlaceLogic.classify(52.1805, 20.9502, 0f, null, listOf(home, work)))

    @Test fun movingFastIsOnTheWay() =
        assertEquals("w drodze", PlaceLogic.classify(52.20, 21.00, 8f, null, listOf(home, work)))

    @Test fun elsewhere() =
        assertEquals("poza domem", PlaceLogic.classify(52.20, 21.00, 0.5f, "Kawiarnia", listOf(home, work)))

    @Test fun durationsIncludeStateCarriedFromBeforeWindow() {
        val h = 3_600_000L
        val states = listOf(0L to "dom", 8 * h to "w drodze", 9 * h to "praca", 17 * h to "dom")
        val d = PlaceLogic.durations(states, from = 6 * h, to = 24 * h)
        assertEquals(mapOf("dom" to 9 * h, "w drodze" to 1 * h, "praca" to 8 * h), d)
    }
}
