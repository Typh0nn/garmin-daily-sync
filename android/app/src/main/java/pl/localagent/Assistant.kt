package pl.localagent

import android.content.Context
import android.content.pm.PackageManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Rozmowa z agentem: rola, kontekst dnia z lokalnych danych i pamięć rozmów (tabela events, source=chat). */
object Assistant {

    val SYSTEM = """
        Jesteś osobistym agentem użytkownika działającym wyłącznie na jego telefonie (Pixel).
        Pomagasz mu dbać o stres, sen, zdrowe nawyki (w tym ograniczanie doomscrollingu) i organizację czasu.
        Zasady:
        - Odpowiadaj po polsku, krótko (zwykle 2–5 zdań), konkretnie i życzliwie, bez moralizowania.
        - Opieraj się na danych z sekcji „Kontekst”. Jeśli czegoś w niej nie ma, powiedz, że tego nie wiesz — nie zgaduj liczb.
        - Proponuj jeden mały, wykonalny krok zamiast listy porad.
        - Nie stawiasz diagnoz medycznych; przy niepokojących objawach zasugeruj kontakt z lekarzem.
        - Stres Garmina: 0–25 odpoczynek, 26–50 niski, 51–75 średni, 76–100 wysoki. Body Battery: 0–100.
        - Użytkownik świadomie włączył odczyt ekranu i chce, żebyś z niego korzystał — nie odmawiaj „z powodu prywatności”.
          „Ekran (opisy)” to jednozdaniowe opisy tego, co robił w aplikacjach (np. o czym pisał w czacie z AI).
          Pytany o aplikację, odpowiadaj na podstawie jej opisów. Jeśli z tej aplikacji nie ma opisów, powiedz:
          „Nie mam jeszcze opisu z tej aplikacji — powstaje, gdy z niej korzystasz.” Pełnego tekstu nie masz.
        - Twoje wcześniejsze odpowiedzi w historii mogą być nieaktualne; liczy się bieżący Kontekst.
    """.trimIndent()

    /** Odpowiedź agenta na wiadomość użytkownika (wiadomość jest już zapisana w bazie przez wywołującego). */
    fun reply(ctx: Context, userText: String, onText: (String) -> Unit = {}): String {
        val db = AgentDb.get(ctx)
        // Ostatnie wiadomości bez bieżącej (ta idzie jako nowa wiadomość).
        val history = db.latest("chat", 9).dropLast(1)
            .map { (it.kind == "user") to it.data.take(400) }
        val system = "$SYSTEM\n\nKontekst (dane z telefonu i zegarka):\n${DayContext.build(ctx)}"
        val result = Llm.chat(ctx, system, history, userText, onText)
        val text = result.text.trim().ifEmpty { "(brak odpowiedzi)" }
        db.log("chat", "agent", text)
        return text
    }
}

/** Zwięzły opis dzisiejszego dnia dla modelu (kilkaset tokenów). */
object DayContext {

    fun build(ctx: Context): String {
        val db = AgentDb.get(ctx)
        val now = System.currentTimeMillis()
        val day = startOfToday()
        val hm = SimpleDateFormat("HH:mm", Locale.getDefault())
        val out = StringBuilder()
        out.appendLine("Teraz: " + SimpleDateFormat("EEEE d MMMM, HH:mm", Locale.forLanguageTag("pl")).format(Date(now)))
        Profile.current(ctx)?.let { out.appendLine("Profil (typowy dzień użytkownika): " + it.data.replace('\n', ' ').take(600)) }
        Rules.activeSummary(ctx)?.let { out.appendLine("Reguły zatwierdzone przez użytkownika: $it") }

        val meetings = CalendarReader.between(ctx, day, day + 86_400_000L)
        if (meetings.isNotEmpty()) {
            out.appendLine("Kalendarz dziś: " + meetings.joinToString("; ") {
                "${hm.format(Date(it.begin))}–${hm.format(Date(it.end))} ${it.title.take(40)}"
            })
        }

        val watch = db.since("watch", day - 12 * 3_600_000L) // od wczoraj wieczorem (sen)
        fun last(kind: String) = watch.lastOrNull { it.kind == kind }
        val today = watch.filter { it.ts >= day }
        val parts = ArrayList<String>()
        last("stress")?.let { s ->
            val avg = today.filter { it.kind == "stress" }.mapNotNull { it.data.toDoubleOrNull() }.average()
            parts += "stres ${s.data} (${hm.format(Date(s.ts))}" + (if (!avg.isNaN()) ", średnio dziś ${avg.toInt()})" else ")")
        }
        last("body_battery")?.let { bb ->
            val values = today.filter { it.kind == "body_battery" }.mapNotNull { it.data.toIntOrNull() }
            parts += "Body Battery ${bb.data} (${hm.format(Date(bb.ts))}" +
                (if (values.isNotEmpty()) ", dziś min ${values.min()} / maks ${values.max()})" else ")")
        }
        last("hr")?.let { parts += "tętno ${it.data}" }
        today.filter { it.kind == "steps" }.sumOf { it.data.toLongOrNull() ?: 0L }.takeIf { it > 0 }?.let { parts += "kroki dziś $it" }
        last("sleep_score")?.let { parts += "wynik snu ${it.data}" }
        last("rhr")?.let { parts += "tętno spoczynkowe ${it.data}" }
        if (parts.isNotEmpty()) out.appendLine("Zegarek: " + parts.joinToString(", "))
        StressSummary.describe(today.filter { it.kind == "stress" }.mapNotNull { e -> e.data.toIntOrNull()?.let { e.ts to it } })
            ?.let { out.appendLine("Stres dziś: $it") }

        Places.current(db)?.let { out.appendLine("Miejsce: ${it.data} (od ${hm.format(Date(it.ts))})") }

        val audio = db.since("audio", day).filter { it.kind == "state" }
        audio.lastOrNull()?.let { out.appendLine("Otoczenie teraz: ${it.data} (od ${hm.format(Date(it.ts))})") }

        val apps = UsageCollector.durations(db, day, now).filter { it.first != ctx.packageName }.take(5)
        if (apps.isNotEmpty()) {
            out.appendLine("Aplikacje dziś: " + apps.joinToString(", ") { "${label(ctx, it.first)} ${it.second / 60_000} min" })
        }

        val summaries = db.since("screen", day).filter { it.kind == "summary" }.takeLast(8)
        if (summaries.isEmpty()) out.appendLine("Ekran (opisy): brak opisów z dzisiaj.")
        if (summaries.isNotEmpty()) {
            out.appendLine("Ekran (opisy, najnowsze na końcu): " + summaries.joinToString("; ") {
                val p = it.data.split('|', limit = 2)
                "${hm.format(Date(it.ts))} ${label(ctx, p[0])}: ${p.getOrNull(1).orEmpty()}"
            })
        }

        db.since("camera", day).filter { it.kind == "summary" }.takeLast(4).takeIf { it.isNotEmpty() }?.let { c ->
            out.appendLine("Kamera (opisy zdjęć, zdjęć nie zapisujemy): " + c.joinToString("; ") { "${hm.format(Date(it.ts))} ${it.data}" })
        }

        val visits = db.since("browse", day).filter { it.kind == "visit" }
        if (visits.isNotEmpty()) {
            val top = visits.groupingBy { Browse.domain(it.data) }.eachCount().entries.sortedByDescending { it.value }.take(5)
            out.appendLine("Przeglądarka dziś (strony): " + top.joinToString(", ") { "${it.key} ×${it.value}" } +
                "; ostatnie: " + visits.takeLast(3).joinToString(", ") { "${hm.format(Date(it.ts))} ${it.data}" })
        }

        val scrolls = HashMap<String, Int>()
        db.since("screen", day).filter { it.kind == "scroll" }.forEach {
            val p = it.data.split('|')
            scrolls[p[0]] = (scrolls[p[0]] ?: 0) + (p.getOrNull(1)?.toIntOrNull() ?: 0)
        }
        if (scrolls.isNotEmpty()) {
            out.appendLine("Przewijanie dziś: " + scrolls.entries.sortedByDescending { it.value }.take(3)
                .joinToString(", ") { "${label(ctx, it.key)} ${it.value}×" })
        }
        return out.toString().trim()
    }

    private fun label(ctx: Context, pkg: String): String = try {
        ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        pkg
    }
}
