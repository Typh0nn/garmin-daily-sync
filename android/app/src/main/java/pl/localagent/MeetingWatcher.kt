package pl.localagent

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Scenariusz spotkania: rozmowa (mikrofon) ≥ 5 min → po jej końcu synchronizacja zegarka,
 * stres w trakcie na tle normy z 7 dni i krótka wiadomość od Gemmy.
 * Podwyższony stres → popup (także na zegarku); spokojna rozmowa → tylko wpis w czacie.
 */
object MeetingWatcher {

    private const val KEY_DONE = "meeting_processed_end"
    private const val DAY = 86_400_000L

    /** Rozmowa w toku — agent wstrzymuje wtedy własne powiadomienia. */
    @Volatile var active = false
        private set

    /** Agent wyłączony: nie ma rozmowy w toku (stan liczy się na nowo po włączeniu). */
    fun reset() { active = false }

    /** Wywoływane co minutę z usługi agenta (wątek agenta). */
    fun tick(ctx: Context, db: AgentDb) {
        val now = System.currentTimeMillis()
        val states = db.since("audio", now - 6 * 3_600_000L).filter { it.kind == "state" }.map { it.ts to it.data }
        val episodes = Episodes.find(states, now)
        active = episodes.lastOrNull()?.ongoing == true
        val prefs = AgentControl.prefs(ctx)
        val done = prefs.getLong(KEY_DONE, 0)
        val next = episodes.lastOrNull { !it.ongoing && it.end > done } ?: return
        prefs.edit().putLong(KEY_DONE, next.end).apply() // raz na rozmowę, także po restarcie
        Thread { process(ctx, next) }.start()
    }

    /** Ręczne „analizuj teraz” (ekran główny): oznacza rozmowę jako przetworzoną, żeby nie było duplikatu. */
    fun processNow(ctx: Context, ep: Episodes.Episode) {
        AgentControl.prefs(ctx).edit().putLong(KEY_DONE, ep.end).apply()
        Thread { process(ctx, ep) }.start()
    }

    /** Analiza zakończonej rozmowy (osobny wątek: czekanie na zegarek i generowanie trwa). */
    fun process(ctx: Context, ep: Episodes.Episode) {
        val db = AgentDb.get(ctx)
        try {
            freshWatchData(ctx, ep.end)
            val stressAll = db.since("watch", ep.start - 7 * DAY)
                .filter { it.kind == "stress" }.mapNotNull { e -> e.data.toIntOrNull()?.let { e.ts to it } }
            val stats = Episodes.stress(stressAll, ep.start, ep.end)
            val baselineSamples = stressAll.filter { it.first !in ep.start..ep.end }.map { it.second }
            val baseline = if (baselineSamples.size >= 20) baselineSamples.average().toInt() else null
            val title = CalendarReader.between(ctx, ep.start, ep.end)
                .maxByOrNull { minOf(it.end, ep.end) - maxOf(it.begin, ep.start) }?.title
            val hm = SimpleDateFormat("HH:mm", Locale.getDefault())
            val span = "${hm.format(Date(ep.start))}–${hm.format(Date(ep.end))}"
            db.log(
                "episode", "talk",
                "$span|${title.orEmpty()}|${stats?.avg ?: ""}|${stats?.max ?: ""}|${stats?.highMinutes ?: ""}|${stats?.samples ?: 0}"
            )

            val elevated = stats != null && stats.samples >= 3 && Episodes.elevated(stats, baseline)
            val text = compose(ctx, span, title, ep, stats, baseline)
            Notifier.flushHeld(ctx) // to, co czekało w trakcie rozmowy
            if (elevated) Notifier.nudge(ctx, text) else db.log("chat", "agent", text)
        } catch (t: Throwable) {
            db.log("error", "meeting", t.toString())
        }
    }

    /** Synchronizacja zegarka teraz; czekamy na import najwyżej 4 min. */
    private fun freshWatchData(ctx: Context, since: Long) {
        if (!Gadgetbridge.isConfigured(ctx)) return
        Gadgetbridge.requestSync(ctx)
        val prefs = AgentControl.prefs(ctx)
        val deadline = System.currentTimeMillis() + 4 * 60_000L
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(15_000)
            if (prefs.getLong(Gadgetbridge.KEY_LAST_IMPORT, 0) > since) return
        }
    }

    private fun compose(
        ctx: Context, span: String, title: String?, ep: Episodes.Episode,
        stats: Episodes.Stats?, baseline: Int?,
    ): String {
        val minutes = ep.durationMs / 60_000
        val next = CalendarReader.between(ctx, ep.end, ep.end + 6 * 3_600_000L).firstOrNull { it.begin >= ep.end }
        val facts = buildString {
            appendLine("Rozmowa/spotkanie: $span ($minutes min)" + (title?.let { ", w kalendarzu: „$it”" } ?: ""))
            AgentDb.get(ctx).since("place", ep.start - 86_400_000L).lastOrNull { it.kind == "state" && it.ts <= ep.end }
                ?.let { appendLine("Miejsce: ${it.data}") }
            if (stats == null || stats.samples < 3) {
                appendLine("Stres w trakcie: za mało pomiarów z zegarka (mierzy stres tylko w bezruchu).")
            } else {
                appendLine("Stres w trakcie: średnio ${stats.avg}, szczyt ${stats.max}, wysoki (≥76) przez ${stats.highMinutes} min.")
            }
            val shares = AgentDb.get(ctx).since("voice", ep.start - 60_000L)
                .filter { it.kind == "share" && it.ts <= ep.end }.map { it.data.split('|').map(String::toInt) }
            val mine = shares.sumOf { it[0] }
            val total = shares.sumOf { it[0] + it[1] }
            if (total >= 3) appendLine("Twój udział w mówieniu: ok. ${100 * mine / total}% (szacunek z rozpoznawania głosu).")
            appendLine("Twoja norma (średni stres z 7 dni): ${baseline ?: "jeszcze za mało danych"}")
            next?.let {
                appendLine("Następny punkt w kalendarzu: „${it.title}” za ${(it.begin - System.currentTimeMillis()) / 60_000} min.")
            } ?: appendLine("Brak kolejnych punktów w kalendarzu w najbliższych godzinach.")
        }
        if (Llm.modelName(ctx) == null) return facts.trim()
        val prompt = facts + "\nNapisz do użytkownika 2–3 zdania po polsku zaraz po tej rozmowie: " +
            "obserwacja o stresie z liczbami (porównaj z normą, jeśli jest), jeden mały krok dopasowany do czasu " +
            "do następnego punktu, na końcu krótkie pytanie „Jak poszło?”. Nie zmyślaj danych."
        return try {
            Llm.chat(ctx, Assistant.SYSTEM, emptyList(), prompt).text.trim().ifEmpty { facts.trim() }
        } catch (t: Throwable) {
            AgentDb.get(ctx).log("error", "meeting_llm", t.toString())
            facts.trim()
        }
    }
}
