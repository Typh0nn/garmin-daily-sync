package pl.localagent

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.roundToInt

/** Czyste obliczenia reguł (testowalne bez Androida). */
object RuleMath {
    const val MIN = 60_000L

    /** „HH:mm” → minuty od północy; null przy złym formacie. */
    fun parseHm(s: String): Int? {
        val m = Regex("(\\d{1,2}):(\\d{2})").matchEntire(s.trim()) ?: return null
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        return if (h in 0..23 && min in 0..59) h * 60 + min else null
    }

    fun formatHm(minutes: Int): String {
        val m = ((minutes % 1440) + 1440) % 1440
        return "%02d:%02d".format(m / 60, m % 60)
    }

    /** Liczba z pola edycji w zakresie [range]; null przy złej wartości. */
    fun parseNumber(s: String, range: IntRange): Int? = s.trim().toIntOrNull()?.takeIf { it in range }

    /** Typowa pora zaśnięcia: mediana liczona od 18:00 (żeby północ nie dzieliła nocy); null przy < 3 nocach. */
    fun typicalSleep(startsMinOfDay: List<Int>): Int? {
        if (startsMinOfDay.size < 3) return null
        val shifted = startsMinOfDay.map { (it - 18 * 60 + 1440) % 1440 }.sorted()
        return (shifted[shifted.size / 2] + 18 * 60) % 1440
    }

    /** Okno wyciszenia: od [startMin] przez 4 h, także po północy. */
    fun inWindDown(nowMin: Int, startMin: Int): Boolean = ((nowMin - startMin + 1440) % 1440) < 240

    /**
     * Aplikacja, którą „głównie przewijasz”: minuty z przewijaniem w ≥ 60% z ostatnich [minutes],
     * ostatnie przewinięcie ≤ 3 min temu. [scrolls] = (czas, pakiet) z minutowych liczników.
     */
    fun doomscroll(scrolls: List<Pair<Long, String>>, now: Long, minutes: Int): String? {
        val need = (minutes * 0.6).toInt().coerceAtLeast(1)
        return scrolls.filter { it.first in (now - minutes * MIN)..now }
            .groupBy { it.second }
            .entries.firstOrNull { (_, ev) ->
                ev.map { it.first / MIN }.toSet().size >= need && now - ev.maxOf { it.first } <= 3 * MIN
            }?.key
    }

    /** Średni stres w oknie [minutes] kończącym się na ostatniej próbce → (czas ostatniej próbki, średnia). */
    fun sustained(samples: List<Pair<Long, Int>>, minutes: Int): Pair<Long, Int>? {
        val last = samples.maxByOrNull { it.first } ?: return null
        val window = samples.filter { it.first > last.first - minutes * MIN }
        if (window.size < 3 || last.first - window.minOf { it.first } < minutes * MIN * 0.7) return null
        return last.first to window.map { it.second }.average().toInt()
    }

    /** Ile razy (okna nienakładające się) średni stres trzymał się ≥ [threshold] przez [minutes]. */
    fun episodes(samples: List<Pair<Long, Int>>, threshold: Int, minutes: Int): Int {
        val s = samples.sortedBy { it.first }
        val w = minutes * MIN
        var count = 0
        var lo = 0
        var sum = 0L
        var nextAllowed = Long.MIN_VALUE
        for (hi in s.indices) {
            sum += s[hi].second
            while (s[lo].first <= s[hi].first - w) { sum -= s[lo].second; lo++ }
            val n = hi - lo + 1
            if (s[hi].first >= nextAllowed && n >= 3 && s[hi].first - s[lo].first >= w * 0.7 && sum / n >= threshold) {
                count++
                nextAllowed = s[hi].first + w
            }
        }
        return count
    }

    fun percentile(values: List<Int>, p: Double): Int {
        val s = values.sorted()
        return s[((s.size - 1) * p).roundToInt()]
    }
}

/**
 * Reguły (Etap 2, po nauce). Trzy typy o stałej logice; ich parametry agent proponuje z Twoich danych,
 * a Ty je zatwierdzasz, zmieniasz albo odrzucasz. Działa wyłącznie reguła zatwierdzona.
 * W ciszy (Nie przeszkadzać, Pora snu) i w trakcie rozmów reguły milczą — bez odkładania na później.
 */
object Rules {
    const val WIND_DOWN = "wind_down"
    const val DOOMSCROLL = "doomscroll"
    const val STRESS = "stress"
    val IDS = listOf(WIND_DOWN, DOOMSCROLL, STRESS)

    const val PROPOSED = "proposed"
    const val ACTIVE = "active"
    const val OFF = "off"
    const val REJECTED = "rejected"

    private const val KEY_RULES = "rules"
    private const val KEY_AUTO = "rules_auto_proposed"
    private const val DAY = 86_400_000L
    private const val LEAD_MIN = 45 // przypomnienie przed typową porą snu

    class Param(val key: String, val label: String, val range: IntRange, val clock: Boolean = false)

    val PARAMS = mapOf(
        WIND_DOWN to listOf(Param("time", "Godzina przypomnienia (GG:MM)", 0..1439, clock = true)),
        DOOMSCROLL to listOf(Param("minutes", "Minuty przewijania (5–120)", 5..120)),
        STRESS to listOf(
            Param("threshold", "Próg stresu (26–100)", 26..100),
            Param("minutes", "Przez ile minut (10–120)", 10..120),
        ),
    )

    data class Rule(val id: String, val state: String, val params: Map<String, Int>, val reason: String)

    fun title(id: String) = when (id) {
        WIND_DOWN -> "Wyciszenie przed snem"
        DOOMSCROLL -> "Przewijanie (doomscrolling)"
        else -> "Przerwa przy stresie"
    }

    fun stateName(state: String) = when (state) {
        PROPOSED -> "propozycja"
        ACTIVE -> "działa"
        OFF -> "wyłączona"
        else -> "odrzucona"
    }

    fun describe(r: Rule): String = when (r.id) {
        WIND_DOWN -> "Od ${RuleMath.formatHm(r.params["time"] ?: 0)} (przez 4 h), gdy używasz odblokowanego telefonu: jedno przypomnienie na wieczór."
        DOOMSCROLL -> "Gdy przez ${r.params["minutes"]} min głównie przewijasz jedną aplikację: przypomnienie (najwyżej co 45 min)."
        else -> "Gdy stres z zegarka średnio ≥ ${r.params["threshold"]} przez ${r.params["minutes"]} min: propozycja krótkiej przerwy (najwyżej co 90 min)."
    }

    fun load(ctx: Context): Map<String, Rule> {
        val json = JSONObject(AgentControl.prefs(ctx).getString(KEY_RULES, "{}") ?: "{}")
        return IDS.filter { json.has(it) }.associateWith { id ->
            val o = json.getJSONObject(id)
            val p = o.getJSONObject("params")
            Rule(id, o.getString("state"), p.keys().asSequence().associateWith { p.getInt(it) }, o.optString("reason"))
        }
    }

    private fun save(ctx: Context, rules: Map<String, Rule>) {
        val json = JSONObject()
        rules.values.forEach { r ->
            json.put(r.id, JSONObject().put("state", r.state).put("params", JSONObject(r.params)).put("reason", r.reason))
        }
        AgentControl.prefs(ctx).edit().putString(KEY_RULES, json.toString()).apply()
    }

    fun setState(ctx: Context, id: String, state: String) {
        val rules = load(ctx).toMutableMap()
        val r = rules[id] ?: return
        rules[id] = r.copy(state = state)
        save(ctx, rules)
        AgentDb.get(ctx).log("rule", state, id)
    }

    fun setParams(ctx: Context, id: String, params: Map<String, Int>) {
        val rules = load(ctx).toMutableMap()
        val r = rules[id] ?: return
        rules[id] = r.copy(params = r.params + params)
        save(ctx, rules)
        AgentDb.get(ctx).log("rule", "changed", "$id|${params.entries.joinToString(",") { "${it.key}=${it.value}" }}")
    }

    /** Zatwierdzone reguły jednym zdaniem — do kontekstu czatu. */
    fun activeSummary(ctx: Context): String? =
        load(ctx).values.filter { it.state == ACTIVE }.takeIf { it.isNotEmpty() }
            ?.joinToString("; ") { "${title(it.id)}: ${describe(it)}" }

    /**
     * Propozycje z danych (zegarek, przewijanie). Reguły już rozstrzygnięte (działa / wyłączona / odrzucona)
     * zostają bez zmian; nowe wartości dostają tylko te jeszcze niezatwierdzone.
     */
    fun propose(ctx: Context): String {
        val db = AgentDb.get(ctx)
        val today = startOfToday()
        val rules = load(ctx).toMutableMap()
        val fresh = mapOf(WIND_DOWN to proposeWindDown(db, today), DOOMSCROLL to proposeDoomscroll(ctx, db, today), STRESS to proposeStress(db, today))
        var changed = 0
        for ((id, rule) in fresh) {
            if (rules[id]?.state.let { it == null || it == PROPOSED }) {
                rules[id] = rule
                changed++
            }
        }
        save(ctx, rules)
        db.log("rule", "proposed", changed.toString())
        return if (changed == 0) "Wszystkie reguły są już rozstrzygnięte — bez zmian." else "Propozycje gotowe ($changed)."
    }

    private fun minuteOfDay(ts: Long): Int =
        Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).toLocalTime().toSecondOfDay() / 60

    private fun proposeWindDown(db: AgentDb, today: Long): Rule {
        val stages = db.since("watch", today - 15 * DAY).filter { it.kind == "sleep_stage" }.map { it.ts }
        val starts = (1..14).mapNotNull { back -> DayParts.sleepWindow(stages, today - back * DAY + DAY)?.first?.let(::minuteOfDay) }
        val typical = RuleMath.typicalSleep(starts)
        return if (typical == null) {
            Rule(WIND_DOWN, PROPOSED, mapOf("time" to 22 * 60 + 30),
                "Za mało nocy z zegarka (${starts.size}) — ustawiona 22:30; zmień na swoją porę.")
        } else {
            Rule(WIND_DOWN, PROPOSED, mapOf("time" to (typical - LEAD_MIN + 1440) % 1440),
                "Zasypiasz zwykle ok. ${RuleMath.formatHm(typical)} (mediana z ${starts.size} nocy); przypomnienie $LEAD_MIN min wcześniej.")
        }
    }

    private fun proposeDoomscroll(ctx: Context, db: AgentDb, today: Long): Rule {
        val scrolls = db.since("screen", today - 7 * DAY).filter { it.kind == "scroll" && it.ts < today }
        val days = scrolls.map { it.ts / DAY }.toSet().size.coerceAtLeast(1)
        val top = scrolls.groupingBy { it.data.substringBefore('|') }.eachCount().entries.sortedByDescending { it.value }.take(3)
        val reason = if (top.isEmpty()) "Brak danych o przewijaniu (odczyt ekranu wyłączony albo za krótko działa)."
        else "Najwięcej minut z przewijaniem (średnio dziennie): " +
            top.joinToString(", ") { "${ScreenSummarizer.label(ctx, it.key)} ${it.value / days}" } + "."
        return Rule(DOOMSCROLL, PROPOSED, mapOf("minutes" to 20), reason)
    }

    private fun proposeStress(db: AgentDb, today: Long): Rule {
        val samples = db.since("watch", today - 7 * DAY)
            .filter { it.kind == "stress" && it.ts < today }.mapNotNull { e -> e.data.toIntOrNull()?.let { e.ts to it } }
        val days = samples.map { it.first / DAY }.toSet().size
        if (samples.size < 200 || days < 2) {
            return Rule(STRESS, PROPOSED, mapOf("threshold" to 60, "minutes" to 20),
                "Za mało pomiarów stresu z zegarka — próg domyślny 60; zmień, jeśli przeszkadza.")
        }
        // Próg = Twoje 20% najwyższych wartości, podnoszony, aż przerw będzie najwyżej ~2 dziennie.
        var threshold = RuleMath.percentile(samples.map { it.second }, 0.8).coerceIn(51, 76)
        var n = RuleMath.episodes(samples, threshold, 20)
        while (n > 2 * days && threshold < 76) {
            threshold = (threshold + 5).coerceAtMost(76)
            n = RuleMath.episodes(samples, threshold, 20)
        }
        val avg = samples.map { it.second }.average().toInt()
        return Rule(STRESS, PROPOSED, mapOf("threshold" to threshold, "minutes" to 20),
            "Średni stres z $days dni: $avg. Przy progu $threshold stres trzymał się wysoko przez 20 min $n razy (ok. ${"%.1f".format(n.toDouble() / days)} dziennie).")
    }

    /** Co minutę z usługi agenta: po nauce jednorazowo propozycje, potem sprawdzanie zatwierdzonych reguł. */
    fun tick(ctx: Context) {
        val prefs = AgentControl.prefs(ctx)
        if (!prefs.getBoolean(KEY_AUTO, false) && Profile.learningDay(ctx) > Profile.LEARNING_DAYS) {
            prefs.edit().putBoolean(KEY_AUTO, true).apply()
            propose(ctx)
            Notifier.nudge(
                ctx,
                "Koniec nauki. Mam propozycje reguł: wyciszenie przed snem, przewijanie, przerwy przy stresie. " +
                    "Zatwierdź, zmień albo odrzuć je w aplikacji (sekcja „Reguły”). Bez Twojego „tak” żadna nie działa."
            )
            return
        }
        val active = load(ctx).values.filter { it.state == ACTIVE }
        if (active.isEmpty() || Notifier.isQuiet(ctx) || MeetingWatcher.active) return
        val now = System.currentTimeMillis()
        for (r in active) {
            try {
                when (r.id) {
                    WIND_DOWN -> windDown(ctx, r)
                    DOOMSCROLL -> doomscroll(ctx, r, now)
                    STRESS -> stress(ctx, r, now)
                }
            } catch (t: Throwable) {
                AgentDb.get(ctx).log("error", "rule_${r.id}", t.toString())
            }
        }
    }

    private fun fire(ctx: Context, id: String, text: String, detail: String) {
        AgentControl.prefs(ctx).edit().putLong("rule_last_$id", System.currentTimeMillis()).apply()
        AgentDb.get(ctx).log("rule", "fired", "$id|$detail")
        Notifier.nudge(ctx, text)
    }

    private fun cooledDown(ctx: Context, id: String, ms: Long) =
        System.currentTimeMillis() - AgentControl.prefs(ctx).getLong("rule_last_$id", 0) >= ms

    private fun windDown(ctx: Context, r: Rule) {
        val start = r.params["time"] ?: return
        val nowMin = LocalTime.now().toSecondOfDay() / 60
        if (!RuleMath.inWindDown(nowMin, start)) return
        // Raz na wieczór; po północy to nadal wieczór z poprzedniego dnia.
        val evening = (if (nowMin >= start) LocalDate.now() else LocalDate.now().minusDays(1)).toEpochDay()
        val prefs = AgentControl.prefs(ctx)
        if (prefs.getLong("rule_evening_$WIND_DOWN", -1) == evening) return
        val inUse = ctx.getSystemService(PowerManager::class.java).isInteractive &&
            !ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (!inUse) return
        prefs.edit().putLong("rule_evening_$WIND_DOWN", evening).apply()
        fire(ctx, WIND_DOWN,
            "Jest ${RuleMath.formatHm(nowMin)} — Twoja pora wyciszenia (zasypiasz zwykle ok. ${RuleMath.formatHm(start + LEAD_MIN)}). Odłożysz już telefon?",
            RuleMath.formatHm(nowMin))
    }

    private fun doomscroll(ctx: Context, r: Rule, now: Long) {
        val minutes = r.params["minutes"] ?: return
        if (!cooledDown(ctx, DOOMSCROLL, 45 * RuleMath.MIN)) return
        val scrolls = AgentDb.get(ctx).since("screen", now - (minutes + 1) * RuleMath.MIN)
            .filter { it.kind == "scroll" }.map { it.ts to it.data.substringBefore('|') }
        val pkg = RuleMath.doomscroll(scrolls, now, minutes) ?: return
        fire(ctx, DOOMSCROLL,
            "Od ok. $minutes min przewijasz ${ScreenSummarizer.label(ctx, pkg)}. Krótka przerwa albo jedna konkretna rzecz do zrobienia?",
            pkg)
    }

    private fun stress(ctx: Context, r: Rule, now: Long) {
        val threshold = r.params["threshold"] ?: return
        val minutes = r.params["minutes"] ?: return
        if (!cooledDown(ctx, STRESS, 90 * RuleMath.MIN)) return
        val samples = AgentDb.get(ctx).since("watch", now - (minutes + 30) * RuleMath.MIN)
            .filter { it.kind == "stress" }.mapNotNull { e -> e.data.toIntOrNull()?.let { e.ts to it } }
        val (end, avg) = RuleMath.sustained(samples, minutes) ?: return
        if (now - end > 30 * RuleMath.MIN || avg < threshold) return // dane z zegarka za stare albo stres niżej
        fire(ctx, STRESS,
            "Od ok. $minutes min stres z zegarka średnio $avg (Twój próg $threshold). 2 minuty spokojnego oddechu albo krótki spacer?",
            "$avg")
    }
}
