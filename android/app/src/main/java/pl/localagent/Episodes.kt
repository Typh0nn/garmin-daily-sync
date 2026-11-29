package pl.localagent

/** Czyste funkcje (testowalne bez Androida): rozmowy/spotkania z etykiet otoczenia i statystyki stresu. */
object Episodes {

    /** Etykiety otoczenia, które oznaczają rozmowę (na żywo lub telefoniczną). */
    val TALK = setOf("rozmowa", "telefon")

    data class Episode(val start: Long, val end: Long, val ongoing: Boolean) {
        val durationMs get() = end - start
    }

    /**
     * Rozmowy z przejść stanu otoczenia [states] (czas, etykieta), posortowanych rosnąco.
     * Odcinki rozmowy oddalone o ≤ [gapMs] łączymy; zostają te trwające ≥ [minDurationMs].
     * Rozmowa trwa (ongoing), jeśli jest w toku albo skończyła się mniej niż [gapMs] temu.
     */
    fun find(
        states: List<Pair<Long, String>>,
        now: Long,
        gapMs: Long = 3 * 60_000L,
        minDurationMs: Long = 5 * 60_000L,
    ): List<Episode> {
        // 1) surowe odcinki rozmowy
        val raw = ArrayList<LongArray>()
        var talkStart = -1L
        for ((ts, label) in states) {
            val talking = label in TALK
            if (talking && talkStart < 0) talkStart = ts
            if (!talking && talkStart >= 0) { raw += longArrayOf(talkStart, ts); talkStart = -1 }
        }
        if (talkStart >= 0) raw += longArrayOf(talkStart, now)
        // 2) łączenie bliskich odcinków
        val merged = ArrayList<LongArray>()
        for (r in raw) {
            val last = merged.lastOrNull()
            if (last != null && r[0] - last[1] <= gapMs) last[1] = maxOf(last[1], r[1]) else merged += r.copyOf()
        }
        return merged.filter { it[1] - it[0] >= minDurationMs }
            .map { Episode(it[0], it[1], ongoing = now - it[1] < gapMs) }
    }

    data class Stats(val samples: Int, val avg: Int, val max: Int, val highMinutes: Int)

    /** Stres w oknie [start, end]: liczba próbek, średnia, maks., minuty w okresach wysokiego stresu. */
    fun stress(samples: List<Pair<Long, Int>>, start: Long, end: Long): Stats? {
        val inside = samples.filter { it.first in start..end }
        if (inside.isEmpty()) return null
        val high = StressSummary.highPeriods(inside).sumOf { (it.second - it.first) / 60_000L }.toInt()
        return Stats(inside.size, inside.map { it.second }.average().toInt(), inside.maxOf { it.second }, high)
    }

    /** Czy stres w rozmowie był podwyższony względem normy użytkownika ([baseline] = średnia z 7 dni). */
    fun elevated(s: Stats, baseline: Int?): Boolean =
        s.highMinutes >= 5 || s.avg >= 50 || (baseline != null && s.avg >= baseline + 10)
}
