package pl.localagent

import android.content.Context
import android.os.PowerManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Czyste funkcje (testowalne bez Androida) do skrótu dnia. */
object DayParts {
    const val HOUR = 3_600_000L
    val NAMES = listOf("noc", "rano", "popołudnie", "wieczór") // 0–6, 6–12, 12–18, 18–24

    /** Średnia wartość w porach dnia (indeks jak w [NAMES]); null, gdy brak próbek. */
    fun averages(samples: List<Pair<Long, Int>>, dayStart: Long): List<Int?> =
        (0 until 4).map { part ->
            val from = dayStart + part * 6 * HOUR
            samples.filter { it.first >= from && it.first < from + 6 * HOUR }
                .map { it.second }.takeIf { it.isNotEmpty() }?.average()?.toInt()
        }

    /** Okno snu przypisane do dnia: próbki faz snu od 18:00 dnia poprzedniego do 14:00 → (początek, koniec). */
    fun sleepWindow(stageTimes: List<Long>, dayStart: Long): Pair<Long, Long>? {
        val inWindow = stageTimes.filter { it >= dayStart - 6 * HOUR && it < dayStart + 14 * HOUR }
        return if (inWindow.isEmpty()) null else inWindow.min() to inWindow.max()
    }
}

/**
 * Profil dnia (Etap 2): codziennie po 4:00 Gemma aktualizuje krótki opis typowego rytmu użytkownika
 * na podstawie skrótów 7 ostatnich dni. Wersje w tabeli events (source = profile, kind = auto | user).
 * Pierwsze 10 dni to nauka: agent obserwuje i nie wtrąca się (poza scenariuszem spotkania).
 */
object Profile {
    private const val DAY = 86_400_000L
    const val LEARNING_DAYS = 10
    private const val KEY_FIRST = "learning_first_day"
    private const val KEY_DONE = "profile_updated_day"
    @Volatile private var running = false

    fun learningDay(ctx: Context): Int {
        val prefs = AgentControl.prefs(ctx)
        val first = prefs.getLong(KEY_FIRST, 0L).takeIf { it > 0 }
            ?: startOfToday().also { prefs.edit().putLong(KEY_FIRST, it).apply() }
        return ((startOfToday() - first) / DAY).toInt() + 1
    }

    fun current(ctx: Context): Event? =
        AgentDb.get(ctx).latest("profile", 1).lastOrNull()

    fun saveUser(ctx: Context, text: String) = AgentDb.get(ctx).log("profile", "user", text.trim())

    /** Raz dziennie po 4:00 (wywoływane co minutę z usługi agenta). */
    fun tick(ctx: Context) {
        val today = startOfToday()
        val prefs = AgentControl.prefs(ctx)
        if (running || prefs.getLong(KEY_DONE, 0) == today) return
        if (System.currentTimeMillis() - today < 4 * DayParts.HOUR) return
        if (Llm.modelName(ctx) == null || ctx.getSystemService(PowerManager::class.java).isPowerSaveMode) return
        prefs.edit().putLong(KEY_DONE, today).apply()
        Thread { update(ctx) }.start()
    }

    /** Generuje nową wersję profilu. Zwraca tekst albo komunikat błędu. */
    fun update(ctx: Context): String {
        if (running) return "Aktualizacja już trwa."
        running = true
        try {
            val today = startOfToday()
            val digests = (1..7).mapNotNull { back -> digest(ctx, today - back * DAY) }.reversed()
                .ifEmpty { listOfNotNull(digest(ctx, today)) }
            if (digests.isEmpty()) return "Za mało danych na profil — wróć jutro."
            val previous = current(ctx)?.data
            val prompt = buildString {
                appendLine("Skróty ostatnich dni (od najstarszego):")
                digests.forEach { appendLine(it) }
                previous?.let { appendLine("\nDotychczasowy profil (popraw go, zachowując to, co nadal prawdziwe; poprawki użytkownika są ważniejsze):\n$it") }
                appendLine(
                    "\nNapisz zaktualizowany profil typowego dnia użytkownika po polsku, maks. 120 słów, krótkie linie:\n" +
                        "Sen: … / Poranek: … / Praca i spotkania: … / Telefon: … / Stres: … / Wieczór: … / Do obserwacji: …\n" +
                        "Tylko na podstawie danych; gdzie danych brak, napisz „za mało danych”."
                )
            }
            val text = Llm.chat(ctx, Assistant.SYSTEM, emptyList(), prompt).text.trim()
            if (text.isEmpty()) return "Model nie zwrócił profilu."
            AgentDb.get(ctx).log("profile", "auto", text)
            return text
        } catch (t: Throwable) {
            AgentDb.get(ctx).log("error", "profile", t.toString())
            return "Błąd profilu: ${t.message}"
        } finally {
            running = false
        }
    }

    /** Zwięzły skrót jednego dnia (null, gdy brak danych). [forReport]: bez miejsc i opisów ekranu (raport dla Claude). */
    fun digest(ctx: Context, dayStart: Long, forReport: Boolean = false): String? {
        val db = AgentDb.get(ctx)
        val dayEnd = dayStart + DAY
        val hm = SimpleDateFormat("HH:mm", Locale.getDefault())
        val parts = ArrayList<String>()

        val watch = db.since("watch", dayStart - 6 * DayParts.HOUR).filter { it.ts < dayEnd }
        DayParts.sleepWindow(watch.filter { it.kind == "sleep_stage" }.map { it.ts }, dayStart)?.let { (a, b) ->
            parts += "sen ${hm.format(Date(a))}–${hm.format(Date(b))}"
        }
        watch.lastOrNull { it.kind == "sleep_score" && it.ts < dayStart + 14 * DayParts.HOUR }?.let { parts += "wynik snu ${it.data}" }
        val stress = watch.filter { it.kind == "stress" && it.ts >= dayStart }.mapNotNull { e -> e.data.toIntOrNull()?.let { e.ts to it } }
        DayParts.averages(stress, dayStart).mapIndexedNotNull { i, v -> v?.let { "${DayParts.NAMES[i]} $it" } }
            .takeIf { it.isNotEmpty() }?.let { parts += "stres: " + it.joinToString(", ") }
        watch.filter { it.kind == "steps" && it.ts >= dayStart }.sumOf { it.data.toLongOrNull() ?: 0L }
            .takeIf { it > 0 }?.let { parts += "kroki $it" }

        val places = PlaceLogic.durations(
            db.since("place", dayStart - 7 * DAY).filter { it.kind == "state" }.map { it.ts to it.data }, dayStart, dayEnd
        ).filter { it.value >= 30 * 60_000L }
        if (!forReport && places.isNotEmpty()) parts += "miejsca: " + places.entries.joinToString(", ") { "${it.key} ${it.value / 3_600_000L} h" }

        val apps = UsageCollector.durations(db, dayStart, dayEnd).filter { it.first != ctx.packageName }
        if (apps.isNotEmpty()) {
            parts += "telefon ${apps.sumOf { it.second } / 60_000} min; najwięcej: " +
                apps.take(3).joinToString(", ") { "${ScreenSummarizer.label(ctx, it.first)} ${it.second / 60_000} min" }
        }
        db.since("usage", dayStart).lastOrNull { it.kind == "resumed" && it.ts < dayEnd && it.data != ctx.packageName }
            ?.takeIf { it.ts - dayStart >= 22 * DayParts.HOUR }?.let { parts += "ostatnie użycie telefonu ${hm.format(Date(it.ts))}" }

        val talks = db.since("episode", dayStart).filter { it.kind == "talk" && it.ts < dayEnd + 6 * DayParts.HOUR }
        if (talks.isNotEmpty()) parts += "rozmowy ≥5 min: ${talks.size} (" + talks.joinToString(", ") { it.data.substringBefore('|') } + ")"

        if (!forReport) db.since("screen", dayStart).filter { it.kind == "summary" && it.ts < dayEnd }.takeLast(4)
            .takeIf { it.isNotEmpty() }?.let { s -> parts += "ekran: " + s.joinToString("; ") { it.data.substringAfter('|').take(80) } }

        if (parts.isEmpty()) return null
        val label = SimpleDateFormat("EEEE d.MM", Locale.forLanguageTag("pl")).format(Date(dayStart))
        return "- $label: " + parts.joinToString("; ")
    }
}
