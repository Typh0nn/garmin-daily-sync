package pl.localagent

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Czyste funkcje (testowalne bez Androida): podsumowanie stresu dnia dla kontekstu modelu. */
object StressSummary {

    /** Szczyt stresu: (czas, wartość) albo null. */
    fun peak(samples: List<Pair<Long, Int>>): Pair<Long, Int>? = samples.maxByOrNull { it.second }

    /**
     * Okresy wysokiego stresu (≥ [threshold]): sąsiednie próbki łączone, gdy przerwa ≤ [maxGapMs];
     * zostają okresy trwające co najmniej [minDurationMs]. Zwraca (początek, koniec, maks.).
     */
    fun highPeriods(
        samples: List<Pair<Long, Int>>,
        threshold: Int = 76,
        maxGapMs: Long = 10 * 60_000L,
        minDurationMs: Long = 5 * 60_000L,
    ): List<Triple<Long, Long, Int>> {
        val out = ArrayList<Triple<Long, Long, Int>>()
        var start = -1L
        var end = -1L
        var max = 0
        for ((ts, v) in samples.sortedBy { it.first }) {
            if (v < threshold) continue
            if (start >= 0 && ts - end <= maxGapMs) {
                end = ts; max = maxOf(max, v)
            } else {
                if (start >= 0 && end - start >= minDurationMs) out += Triple(start, end, max)
                start = ts; end = ts; max = v
            }
        }
        if (start >= 0 && end - start >= minDurationMs) out += Triple(start, end, max)
        return out
    }

    /** Jedna linia do kontekstu, np. „szczyt 86 o 14:20; wysoki: 13:50–14:30 (maks. 86)”. */
    fun describe(samples: List<Pair<Long, Int>>, locale: Locale = Locale.getDefault()): String? {
        val p = peak(samples) ?: return null
        val hm = SimpleDateFormat("HH:mm", locale)
        val periods = highPeriods(samples).takeLast(4)
        return buildString {
            append("szczyt ${p.second} o ${hm.format(Date(p.first))}")
            if (periods.isNotEmpty()) {
                append("; wysoki (≥76): ")
                append(periods.joinToString(", ") { "${hm.format(Date(it.first))}–${hm.format(Date(it.second))} (maks. ${it.third})" })
            }
        }
    }
}
