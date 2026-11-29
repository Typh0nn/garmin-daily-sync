package pl.localagent

import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager

/**
 * Opisy ekranu: Gemma zamienia bieżący tekst z ekranu (tylko w pamięci, ScreenContext) w jedno zdanie
 * „czym zajmuje się użytkownik”. Do bazy trafia wyłącznie opis (screen/summary = „pakiet|opis”), nie surowy tekst.
 * Najwyżej co 5 min na aplikację; od razu po przełączeniu aplikacji; nie w trybie oszczędzania energii.
 */
object ScreenSummarizer {

    private const val MIN_INTERVAL_MS = 5 * 60_000L
    private const val MAX_AGE_MS = 10 * 60_000L
    @Volatile private var running = false
    private var lastPkg: String? = null
    private var lastAt = 0L
    private val lastPerPkg = HashMap<String, Long>()

    private const val SYSTEM = """Streszczasz w jednym zdaniu po polsku (maks. 20 słów), czym zajmuje się użytkownik
na ekranie podanej aplikacji: temat, czynność, z kim (imię wystarczy). Nie przepisuj numerów, haseł, adresów
ani kwot. Jeśli tekst jest pusty lub nieczytelny, odpowiedz: „brak treści”."""

    /** Wywoływane co minutę z usługi agenta. */
    fun tick(ctx: Context) {
        if (running || Llm.modelName(ctx) == null || !ScreenReader.isEnabled(ctx)) return
        if (ctx.getSystemService(PowerManager::class.java).isPowerSaveMode) return
        val pkg = ScreenContext.pkg ?: return
        val at = ScreenContext.at
        val text = ScreenContext.text
        val now = System.currentTimeMillis()
        if (now - at > MAX_AGE_MS || text.length < 40 || at <= lastAt) return
        val switched = pkg != lastPkg
        if (!switched && now - (lastPerPkg[pkg] ?: 0L) < MIN_INTERVAL_MS) return

        running = true
        lastPkg = pkg
        lastAt = at
        lastPerPkg[pkg] = now
        Thread {
            try {
                val prompt = "Aplikacja: ${label(ctx, pkg)}\nTekst z ekranu:\n${text.take(1_500)}"
                val summary = Llm.chat(ctx, SYSTEM, emptyList(), prompt).text.trim().lines().first().take(200)
                if (summary.isNotEmpty() && !summary.contains("brak treści", ignoreCase = true)) {
                    AgentDb.get(ctx).log("screen", "summary", "$pkg|$summary", ts = at)
                }
            } catch (t: Throwable) {
                AgentDb.get(ctx).log("error", "screen_summary", t.toString())
            } finally {
                running = false
            }
        }.start()
    }

    fun label(ctx: Context, pkg: String): String = try {
        ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        pkg
    }
}
