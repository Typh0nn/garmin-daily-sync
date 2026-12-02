package pl.localagent

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64
import java.util.Date
import java.util.Locale

/** Czyste reguły raportów (testowalne bez Androida). */
object ReportRules {
    /** Twardy limit tego, co może wyjść z telefonu. Treść i opisy ekranu, strony i kamera — nigdy. */
    val ALLOWED = listOf("diag", "summary", "chat")
    const val DEFAULT_DAYS = 7
    const val MAX_DAYS = 30

    private val REPO = Regex("[A-Za-z0-9-]{1,39}/[A-Za-z0-9._-]{1,100}")
    private val ID = Regex("[A-Za-z0-9_-]{1,64}")

    fun validRepo(s: String) = REPO.matches(s) && s.substringAfter('/') !in setOf(".", "..")

    /** Id trafia do ścieżki pliku w repo — tylko bezpieczne znaki. */
    fun validId(s: String) = ID.matches(s)

    fun days(n: Int?) = (n ?: DEFAULT_DAYS).coerceIn(1, MAX_DAYS)

    /** Pusta prośba = cały dozwolony zakres; inaczej tylko część wspólna z dozwolonym. */
    fun scope(requested: List<String>) = if (requested.isEmpty()) ALLOWED else ALLOWED.filter { it in requested }
}

/**
 * Raporty dla Claude (do ulepszania aplikacji) — wyłącznie na jego prośbę, nigdy samoczynnie.
 *
 * Skrzynka: Twoje prywatne repo GitHub. Claude zapisuje w nim `request.json` ({"id", "days", "scope"}).
 * Agent (gdy włączony) zagląda tam co 30 min; nowa prośba → sam odkłada `reports/<id>.json`
 * i zostawia wpis w czacie. Token ma dostęp tylko do tego repo, nie do kodu aplikacji.
 * Z telefonu nic nie jest usuwane.
 */
object Reports {
    private const val API = "https://api.github.com"
    private const val KEY_REPO = "report_repo"
    private const val KEY_TOKEN = "report_token"
    private const val KEY_LAST_ID = "report_last_id"
    private const val KEY_LAST_CHECK = "report_last_check"
    private const val KEY_STATUS = "report_status"
    private const val EVERY = 30 * 60_000L
    private const val DAY = 86_400_000L
    private const val OFF = "—"
    private val NAMES = mapOf("diag" to "diagnostyka", "summary" to "podsumowania dnia", "chat" to "rozmowy z czatu")
    @Volatile private var running = false

    fun repo(ctx: Context): String? = AgentControl.prefs(ctx).getString(KEY_REPO, null)

    fun status(ctx: Context): String? = AgentControl.prefs(ctx).getString(KEY_STATUS, null)

    /** Zapisuje skrzynkę; pusty token = zostaw obecny. Zwraca błąd albo null. */
    fun configure(ctx: Context, repo: String, token: String): String? {
        if (!ReportRules.validRepo(repo)) return "Repo w formacie właściciel/nazwa, np. Typh0nn/agent-reports."
        val prefs = AgentControl.prefs(ctx)
        val t = token.ifBlank { prefs.getString(KEY_TOKEN, null).orEmpty() }
        if (t.isBlank()) return "Wklej token."
        prefs.edit().putString(KEY_REPO, repo).putString(KEY_TOKEN, t).remove(KEY_STATUS).apply()
        return null
    }

    fun clear(ctx: Context) =
        AgentControl.prefs(ctx).edit().remove(KEY_REPO).remove(KEY_TOKEN).remove(KEY_STATUS).apply()

    /** Co minutę z usługi agenta: skrzynka najwyżej co 30 min, nie w trybie oszczędzania energii. */
    fun tick(ctx: Context) {
        if (running || repo(ctx) == null) return
        val prefs = AgentControl.prefs(ctx)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST_CHECK, 0) < EVERY) return
        if (ctx.getSystemService(PowerManager::class.java).isPowerSaveMode) return
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
        Thread { check(ctx) }.start()
    }

    /** Sprawdza prośbę i w razie potrzeby wysyła raport (wątek w tle). Wynik trafia też do statusu. */
    fun check(ctx: Context): String {
        if (running) return "Sprawdzanie już trwa."
        running = true
        val result = try {
            checkOnce(ctx)
        } catch (t: Throwable) {
            AgentDb.get(ctx).log("error", "report", t.toString())
            "Błąd: ${t.message ?: t.javaClass.simpleName}"
        } finally {
            running = false
        }
        val hm = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        AgentControl.prefs(ctx).edit().putString(KEY_STATUS, "$hm — $result").apply()
        return result
    }

    private fun checkOnce(ctx: Context): String {
        val prefs = AgentControl.prefs(ctx)
        val repo = repo(ctx) ?: return "Nieskonfigurowane."
        val token = prefs.getString(KEY_TOKEN, null) ?: return "Brak tokenu."
        val (code, body) = http("GET", "$API/repos/$repo/contents/request.json", token, raw = true)
        when {
            code == 404 -> return if (http("GET", "$API/repos/$repo", token).first == 200) "Brak nowej prośby."
                else "Brak dostępu do repo — sprawdź nazwę i token."
            code == 401 -> return "Token nieważny albo wygasł."
            code != 200 -> return "GitHub: błąd $code."
        }
        val req = JSONObject(body)
        val id = req.optString("id")
        if (!ReportRules.validId(id)) return "Prośba bez poprawnego id."
        if (id == prefs.getString(KEY_LAST_ID, null)) return "Brak nowej prośby."
        val days = ReportRules.days(if (req.has("days")) req.optInt("days") else null)
        val asked = req.optJSONArray("scope")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        val scope = ReportRules.scope(asked)

        val report = build(ctx, id, days, scope).toString(1)
        val put = JSONObject()
            .put("message", "Raport $id")
            .put("content", Base64.getEncoder().encodeToString(report.toByteArray()))
        val (putCode, _) = http("PUT", "$API/repos/$repo/contents/reports/$id.json", token, put.toString())
        if (putCode == 422) { // plik już jest: wysłany wcześniej
            prefs.edit().putString(KEY_LAST_ID, id).apply()
            return "Raport $id był już wysłany."
        }
        if (putCode !in 200..201) return "Wysyłka nieudana: błąd $putCode."
        prefs.edit().putString(KEY_LAST_ID, id).apply()
        val db = AgentDb.get(ctx)
        db.log("report", "sent", "$id|$days|${scope.joinToString(",")}|${report.length}")
        val what = scope.joinToString(", ") { NAMES.getValue(it) }.ifEmpty { "tylko metadane" }
        db.log("chat", "agent", "📤 Wysłałem raport dla Claude ($id): $what, ostatnie $days dni.")
        return "Wysłano raport $id (${report.length / 1024} KB)."
    }

    private fun dayStart(back: Int): Long =
        LocalDate.now().minusDays(back.toLong()).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun build(ctx: Context, id: String, days: Int, scope: List<String>): JSONObject {
        val db = AgentDb.get(ctx)
        val from = dayStart(days - 1)
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
        val ymd = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        val out = JSONObject()
            .put("id", id)
            .put("generated", iso.format(Date()))
            .put("app", "${info.versionName} (${info.longVersionCode})")
            .put("from", ymd.format(Date(from)))
            .put("days", days)
            .put("scope", JSONArray(scope))

        if ("diag" in scope) {
            val lastImport = AgentControl.prefs(ctx).getLong(Gadgetbridge.KEY_LAST_IMPORT, 0)
            out.put(
                "diag", JSONObject()
                    .put("learning_day", Profile.learningDay(ctx))
                    .put("agent_enabled", AgentControl.isEnabled(ctx))
                    .put("mic_enabled", AgentControl.micEnabled(ctx))
                    .put("mic_permission", AmbientListener.hasPermission(ctx))
                    .put("camera_enabled", CameraSense.isEnabled(ctx))
                    .put("screen_reader", ScreenReader.isEnabled(ctx))
                    .put("usage_access", UsageCollector.hasAccess(ctx))
                    .put("calendar_permission", ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED)
                    .put("power_save", ctx.getSystemService(PowerManager::class.java).isPowerSaveMode)
                    .put("model", Llm.modelName(ctx) ?: JSONObject.NULL)
                    .put("model_backend", Llm.backend ?: JSONObject.NULL)
                    .put("vision_error", Llm.visionError ?: JSONObject.NULL)
                    .put("gadgetbridge_configured", Gadgetbridge.isConfigured(ctx))
                    .put("gadgetbridge_last_import", if (lastImport > 0) iso.format(Date(lastImport)) else JSONObject.NULL)
                    // [dzień, źródło, rodzaj, liczba] — bez treści zdarzeń
                    .put("event_counts", JSONArray(db.counts(from).map { c ->
                        JSONArray(listOf(ymd.format(Date(from + c.day * DAY + 12 * 3_600_000L)), c.source, c.kind, c.n))
                    }))
                    .put("errors", JSONArray(db.since("error", from).takeLast(200).map { e ->
                        JSONObject().put("ts", iso.format(Date(e.ts))).put("kind", e.kind).put("data", e.data.take(500))
                    }))
                    // Świeżość danych z zegarka (czas ostatniej próbki per rodzaj) i stan pliku eksportu.
                    .put("watch_latest", JSONObject(db.latestTs("watch").mapValues { iso.format(Date(it.value)) }))
                    .put("gb_export", JSONObject().apply {
                        Gadgetbridge.exportUri(ctx)?.let { Gadgetbridge.fileInfo(ctx, it) }?.let { (size, modified) ->
                            put("size", size ?: JSONObject.NULL)
                            put("modified", modified?.let { iso.format(Date(it)) } ?: JSONObject.NULL)
                        }
                        val imported = AgentControl.prefs(ctx).getLong(Gadgetbridge.KEY_IMPORTED_MOD, 0)
                        put("imported_modified", if (imported > 0) iso.format(Date(imported)) else JSONObject.NULL)
                    })
                    // Oś czasu bez treści: synchronizacja zegarka, start/stop agenta, przerwy w pętli, cisza,
                    // oszczędzanie energii, mikrofon wł./wył., reguły, kamera (powód zdjęcia/pominięcia).
                    .put("timeline", JSONArray(timeline(db, from).takeLast(3000).map { e ->
                        JSONArray(listOf(iso.format(Date(e.ts)), e.source, e.kind, e.data.take(80)))
                    }))
            )
        }

        if ("summary" in scope) {
            val now = System.currentTimeMillis()
            val list = JSONArray()
            for (back in days - 1 downTo 0) {
                val start = dayStart(back)
                val end = dayStart(back - 1)
                val day = JSONObject().put("day", ymd.format(Date(start)))
                Profile.digest(ctx, start, forReport = true)?.let { day.put("digest", it) }

                val scrolls = HashMap<String, Int>()
                db.since("screen", start).filter { it.kind == "scroll" && it.ts < end }.forEach {
                    val p = it.data.split('|')
                    scrolls[p[0]] = (scrolls[p[0]] ?: 0) + (p.getOrNull(1)?.toIntOrNull() ?: 0)
                }
                if (scrolls.isNotEmpty()) {
                    day.put("scrolls", JSONObject(scrolls.entries.sortedByDescending { it.value }.take(8).associate { it.key to it.value }))
                }

                // Minuty etykiet otoczenia (wyłączony mikrofon się nie liczy).
                val audio = db.since("audio", start - DAY)
                    .filter { it.ts < end && (it.kind == "state" || (it.kind == "listening" && it.data == "off")) }
                    .map { it.ts to if (it.kind == "state") it.data else OFF }
                val minutes = PlaceLogic.durations(audio, start, minOf(end, now))
                    .filterKeys { it != OFF }.mapValues { it.value / 60_000 }.filterValues { it > 0 }
                if (minutes.isNotEmpty()) day.put("audio_minutes", JSONObject(minutes))

                // Rozmowy ≥5 min ze stresem (bez tytułu z kalendarza).
                val talks = db.since("episode", start).filter { it.kind == "talk" && it.ts < end }.map { e ->
                    val p = e.data.split('|')
                    JSONObject().put("span", p[0]).put("stress_avg", p.getOrNull(2)).put("stress_max", p.getOrNull(3))
                        .put("high_min", p.getOrNull(4)).put("samples", p.getOrNull(5))
                }
                if (talks.isNotEmpty()) day.put("talks", JSONArray(talks))
                list.put(day)
            }
            val summary = JSONObject().put("days", list)
            val profiles = db.latest("profile", 50)
            profiles.lastOrNull { it.kind == "auto" }?.let { summary.put("profile_agent", it.data) }
            profiles.lastOrNull { it.kind == "user" }?.let { summary.put("profile_user", it.data) }
            out.put("summary", summary)
        }

        if ("chat" in scope) {
            out.put("chat", JSONArray(db.since("chat", from).map { e ->
                JSONObject().put("ts", iso.format(Date(e.ts))).put("from", e.kind).put("text", e.data)
            }))
        }
        return out
    }

    private fun timeline(db: AgentDb, from: Long): List<Event> =
        (listOf("watch_sync", "agent", "system", "rule", "report").flatMap { db.since(it, from) } +
            db.since("audio", from).filter { it.kind == "listening" } +
            db.since("camera", from).filter { it.kind == "trigger" || it.kind == "skipped" })
            .sortedBy { it.ts }

    private fun http(method: String, url: String, token: String, body: String? = null, raw: Boolean = false): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Accept", if (raw) "application/vnd.github.raw+json" else "application/vnd.github+json")
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            c.setRequestProperty("User-Agent", "local-agent")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return code to text
        } finally {
            c.disconnect()
        }
    }
}
