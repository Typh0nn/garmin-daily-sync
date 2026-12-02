package pl.localagent

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Ekran główny: wł./wył., uprawnienia, oś dzisiejszego dnia, ostatnie wiadomości czatu. */
class MainActivity : Activity() {

    private lateinit var content: LinearLayout
    private var importResult: String? = null
    private var llmStatus: String? = null
    private var profileStatus: String? = null
    private var placeStatus: String? = null
    private var cameraStatus: String? = null
    private var voiceStatus: String? = null
    private var reportStatus: String? = null
    private var rulesStatus: String? = null
    @Volatile private var lastLlmUi = 0L
    private val hm = SimpleDateFormat("HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val scroll = ScrollView(this).apply { addView(content) }
        // Edge-to-edge (Android 15+): odsuń treść od pasków systemowych.
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        // Agent włączony, ale usługa nie działa (np. po restarcie telefonu) albo bez mikrofonu:
        // otwarcie aplikacji to moment, w którym Android pozwala ją (ponownie) uruchomić.
        if (AgentControl.isEnabled(this)) AgentControl.start(this)
        render()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    private fun render() {
        content.removeAllViews()
        val on = AgentControl.isEnabled(this)

        header("Agent")
        text(if (on) "Status: włączony" else "Status: wyłączony")
        button(if (on) "Wyłącz agenta" else "Włącz agenta") {
            if (on) AgentControl.stop(this) else AgentControl.start(this)
            render()
        }
        text("Szybki dostęp: dodaj kafelek „Agent” w szybkich ustawieniach.")
        button("💬 Czat z agentem") { startActivity(Intent(this, ChatActivity::class.java)) }

        header("Uprawnienia")
        permission("Powiadomienia", granted(Manifest.permission.POST_NOTIFICATIONS)) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        permission("Mikrofon (rozpoznawanie otoczenia, bez nagrywania)", AmbientListener.hasPermission(this)) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 3)
        }
        permission("Kalendarz", CalendarReader.hasAccess(this)) {
            requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), 2)
        }
        permission("Historia aplikacji", UsageCollector.hasAccess(this)) {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        if (!UsageCollector.hasAccess(this)) {
            text(
                "Jeśli Android pokaże „Aplikacja nie otrzymała dostępu”: " +
                    "Informacje o aplikacji → ⋮ → „Zezwól na ograniczone ustawienia”, potem wróć tutaj."
            )
            button("Informacje o aplikacji") {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                )
            }
        }
        permission(
            "Praca w tle bez ograniczeń baterii",
            getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        ) {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        }

        watchSection()
        profileSection()
        rulesSection()
        placesSection()
        ambientSection()
        voiceSection()
        meetingSection()
        screenSection()
        cameraSection()
        modelSection()
        reportsSection()

        header("Test")
        button("Wyślij testowy popup") {
            Notifier.nudge(this, "Test: tak będą wyglądać podpowiedzi agenta. Odpowiedz, żeby sprawdzić czat.")
        }

        header("Dziś: kalendarz")
        val dayStart = startOfToday()
        val now = System.currentTimeMillis()
        val meetings = CalendarReader.between(this, dayStart, dayStart + 86_400_000L)
        if (meetings.isEmpty()) text("—")
        meetings.forEach { text("${hm.format(Date(it.begin))}–${hm.format(Date(it.end))}  ${it.title}") }

        header("Dziś: aplikacje")
        val usage = UsageCollector.durations(AgentDb.get(this), dayStart, now).take(12)
        if (usage.isEmpty()) text("Brak danych (włącz agenta i nadaj dostęp do historii aplikacji).")
        usage.forEach { (pkg, ms) -> text("${minutes(ms)}  ${label(pkg)}") }

        header("Czat (ostatnie)")
        val chat = AgentDb.get(this).latest("chat", 10)
        if (chat.isEmpty()) text("—")
        chat.forEach { text("${hm.format(Date(it.ts))} ${if (it.kind == "user") "Ty" else "Agent"}: ${it.data}") }
    }

    @Deprecated("Activity API frameworku; wystarczy do jednego wyboru pliku.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == PICK_GB_EXPORT && resultCode == RESULT_OK && uri != null) {
            Gadgetbridge.setExportUri(this, uri)
            render()
        }
        if (requestCode == PICK_MODEL && resultCode == RESULT_OK && uri != null) {
            showLlm("Kopiuję model do Agenta…")
            Thread {
                try {
                    Llm.importModel(this, uri) { copied, total ->
                        showLlm("Kopiuję model: ${copied shr 20} / ${if (total > 0) total shr 20 else "?"} MB")
                    }
                    showLlm("Model gotowy. Stuknij „Test modelu”. Pobrany plik możesz teraz usunąć z Pobranych.")
                } catch (e: Exception) {
                    showLlm("Błąd kopiowania: ${e.message}")
                }
            }.start()
        }
    }

    private fun modelSection() {
        header("Model (Gemma 4 na telefonie)")
        val name = Llm.modelName(this)
        if (name == null) {
            text(
                "Brak modelu. Pobierz w przeglądarce z Hugging Face plik " +
                    "gemma-4-E2B-it_Google_Tensor_G5.litertlm (TPU, ok. 3,1 GB; może wymagać zalogowania i akceptacji licencji), " +
                    "potem wskaż go tutaj."
            )
            button("Otwórz stronę modelu") {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(MODEL_PAGE)))
            }
            button("Wskaż pobrany plik modelu") {
                @Suppress("DEPRECATION")
                startActivityForResult(
                    Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                    PICK_MODEL
                )
            }
        } else {
            text("Model: $name (${Llm.modelFile(this).length() shr 20} MB)" + (Llm.backend?.let { ", działa na: $it" } ?: ""))
            button("Test modelu (prędkość, po polsku)") { testModel() }
            button("Usuń model z Agenta") { Llm.deleteModel(this); llmStatus = null; render() }
        }
        llmStatus?.let { text(it) }
    }

    private fun testModel() {
        showLlm("Ładuję model (pierwszy raz do ~30 s)…")
        Thread {
            try {
                val t0 = System.currentTimeMillis()
                val backend = Llm.ensureLoaded(this)
                val loadS = (System.currentTimeMillis() - t0) / 1000.0
                val r = Llm.ask(this, TEST_PROMPT) { partial -> showLlm("[$backend] $partial", throttle = true) }
                showLlm(
                    "Działa na: $backend · ładowanie %.1f s · pierwszy token %d ms · ~%.1f tok/s\n\n%s"
                        .format(loadS, r.ttftMs, r.tokensPerSec, r.text)
                )
            } catch (t: Throwable) {
                showLlm("Błąd modelu: ${t.message}")
            }
        }.start()
    }

    /** Aktualizacja statusu modelu z dowolnego wątku; przy strumieniowaniu najwyżej co 300 ms. */
    private fun showLlm(text: String, throttle: Boolean = false) {
        val now = System.currentTimeMillis()
        if (throttle && now - lastLlmUi < 300) return
        lastLlmUi = now
        runOnUiThread { llmStatus = text; render() }
    }

    private fun watchSection() {
        header("Zegarek (Gadgetbridge)")
        if (!Gadgetbridge.isInstalled(this)) {
            text("Gadgetbridge nie jest zainstalowany.")
            return
        }
        if (Gadgetbridge.exportUri(this) == null) {
            text(
                "W Gadgetbridge: Ustawienia → Opcje programisty → Intent API (włącz synchronizację i eksport bazy), " +
                    "oraz Zarządzanie danymi → Auto export (ustaw plik eksportu). Potem wskaż ten sam plik tutaj."
            )
            button("1. Zleć eksport w Gadgetbridge (tworzy plik)") {
                Gadgetbridge.requestExport(this)
                text("Wysłano. Za kilka sekund plik powinien być w wybranej lokalizacji eksportu.")
            }
            button("2. Wskaż plik eksportu Gadgetbridge") {
                @Suppress("DEPRECATION")
                startActivityForResult(
                    Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                    PICK_GB_EXPORT
                )
            }
            return
        }
        val prefs = AgentControl.prefs(this)
        val lastImport = prefs.getLong(Gadgetbridge.KEY_LAST_IMPORT, 0)
        text(
            "Ostatni import: " + if (lastImport > 0) {
                "${hm.format(Date(lastImport))} (${prefs.getInt(Gadgetbridge.KEY_LAST_COUNT, 0)} nowych próbek)"
            } else "jeszcze nie było"
        )
        prefs.getString(Gadgetbridge.KEY_MISSING, "").takeUnless { it.isNullOrEmpty() }
            ?.let { text("Nie znaleziono w eksporcie: $it") }
        button("Synchronizuj teraz") {
            Gadgetbridge.requestSync(this)
            text("Wysłano. Dane pojawią się po synchronizacji i eksporcie (do kilku minut).")
        }
        button("Importuj teraz (z obecnego pliku)") {
            importResult = "Importuję…"
            render()
            Thread {
                val result = try {
                    "Zaimportowano: ${Gadgetbridge.importIfChanged(this, AgentDb.get(this), force = true)} próbek"
                } catch (e: Exception) {
                    "Błąd importu: $e"
                }
                runOnUiThread { importResult = result; render() }
            }.start()
        }
        importResult?.let { text(it) }

        // Diagnostyka: stan pliku eksportu i ostatnie zdarzenia synchronizacji.
        val info = Gadgetbridge.exportUri(this)?.let { Gadgetbridge.fileInfo(this, it) }
        text(
            if (info == null) "Plik eksportu: brak dostępu (wskaż go ponownie)"
            else "Plik eksportu: ${info.first?.let { "${it / 1024} KB" } ?: "?"}, zmieniony " +
                (info.second?.let { hm.format(Date(it)) } ?: "?")
        )
        val db = AgentDb.get(this)
        (db.latest("watch_sync", 6) + db.latest("error", 3)).sortedBy { it.ts }.forEach {
            text("· ${hm.format(Date(it.ts))} ${it.source}/${it.kind} ${it.data.take(120)}")
        }

        val today = AgentDb.get(this).since("watch", startOfToday())
        if (today.isEmpty()) {
            text("Brak danych z zegarka z dzisiaj.")
            return
        }
        fun last(kind: String) = today.lastOrNull { it.kind == kind }
        last("stress")?.let { text("Stres: ${it.data} (${hm.format(Date(it.ts))})") }
        today.filter { it.kind == "stress" }.mapNotNull { it.data.toDoubleOrNull() }
            .takeIf { it.isNotEmpty() }?.let { text("Stres dziś średnio: ${it.average().toInt()}") }
        last("body_battery")?.let { text("Body Battery: ${it.data} (${hm.format(Date(it.ts))})") }
        last("hr")?.let { text("Tętno: ${it.data} (${hm.format(Date(it.ts))})") }
        today.filter { it.kind == "steps" }.sumOf { it.data.toLongOrNull() ?: 0L }
            .takeIf { it > 0 }?.let { text("Kroki dziś: $it") }
        last("sleep_score")?.let { text("Wynik snu: ${it.data}") }
    }

    private fun ambientSection() {
        header("Otoczenie (mikrofon)")
        val micOn = AgentControl.micEnabled(this)
        button(if (micOn) "Wyłącz słuchanie otoczenia" else "Włącz słuchanie otoczenia") {
            AgentControl.setMicEnabled(this, !micOn)
            if (AgentControl.isEnabled(this)) {
                AgentControl.stop(this)
                AgentControl.start(this)
            }
            render()
        }
        text("Dźwięk jest analizowany na bieżąco w pamięci; zapisywana jest tylko etykieta otoczenia.")

        val events = AgentDb.get(this).since("audio", startOfToday())
        val totals = LinkedHashMap<String, Long>()
        var current: String? = null
        var since = 0L
        fun close(at: Long) {
            current?.let { totals[it] = (totals[it] ?: 0L) + (at - since) }
            current = null
        }
        for (e in events) {
            when {
                e.kind == "state" -> { close(e.ts); current = e.data; since = e.ts }
                e.kind == "listening" && e.data == "off" -> close(e.ts)
            }
        }
        current?.let { text("Teraz: $it (od ${hm.format(Date(since))})") }
        close(System.currentTimeMillis())
        if (totals.isEmpty()) text("Brak danych z dzisiaj.")
        totals.entries.sortedByDescending { it.value }.forEach { (label, ms) -> text("${minutes(ms)}  $label") }
    }

    private fun profileSection() {
        header("Profil dnia (nauka)")
        val day = Profile.learningDay(this)
        text(
            if (day <= Profile.LEARNING_DAYS) "Dzień nauki $day z ${Profile.LEARNING_DAYS}: agent obserwuje i nie wtrąca się (poza spotkaniami)."
            else "Nauka zakończona — na podstawie profilu przyjdą propozycje reguł do zatwierdzenia."
        )
        val p = Profile.current(this)
        if (p == null) text("Profil powstanie automatycznie po 4:00 (albo odśwież teraz).")
        else text("${if (p.kind == "user") "Twoja wersja" else "Wersja agenta"} z ${hm.format(Date(p.ts))}:\n${p.data}")
        profileStatus?.let { text(it) }
        button("Odśwież profil teraz") {
            profileStatus = "Aktualizuję profil (Gemma, kilkanaście sekund)…"
            render()
            Thread {
                val r = Profile.update(this)
                runOnUiThread { profileStatus = if (r.startsWith("Błąd") || r.startsWith("Za mało")) r else null; render() }
            }.start()
        }
        button("Popraw profil") {
            val edit = EditText(this).apply { setText(Profile.current(this@MainActivity)?.data.orEmpty()); minLines = 6 }
            AlertDialog.Builder(this)
                .setTitle("Profil dnia")
                .setView(edit)
                .setPositiveButton("Zapisz") { _, _ -> Profile.saveUser(this, edit.text.toString()); render() }
                .setNegativeButton("Anuluj", null)
                .show()
        }
    }

    private fun placesSection() {
        header("Miejsca (dom / w drodze / poza domem)")
        if (!Places.hasForeground(this)) {
            button("✗ Lokalizacja — nadaj") {
                requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 4)
            }
            return
        }
        if (!Places.hasBackground(this)) {
            text("Agent sprawdza miejsce w tle: w następnym oknie wybierz „Zezwalaj zawsze”.")
            button("✗ Lokalizacja w tle — nadaj") {
                requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 5)
            }
        }
        Places.current(AgentDb.get(this))?.let { text("Teraz: ${it.data} (od ${hm.format(Date(it.ts))})") }
        val saved = Places.saved(this).associateBy { it.name }
        Places.NAMES.forEach { name ->
            val s = saved[name]
            text(if (s == null) "„$name”: nie zapisano" else "„$name”: zapisano" + (s.ssid?.let { " (Wi-Fi: $it)" } ?: ""))
            button(if (s == null) "To jest $name (zapisz obecne miejsce)" else "Zapisz $name ponownie tutaj") {
                placeStatus = "Ustalam położenie…"
                render()
                Places.saveCurrent(this, name) { msg -> placeStatus = msg; render() }
            }
        }
        placeStatus?.let { text(it) }
    }

    private fun voiceSection() {
        header("Twój głos (kto mówi w rozmowie)")
        if (!SpeakerId.modelAvailable(this)) {
            text("Model rozpoznawania mówcy nie jest dołączony do tej wersji.")
            return
        }
        val e = SpeakerId.enrolled(this)
        text(
            if (e == null) "Brak wzorca. Przeczytasz na głos tekst przez 45 s w cichym miejscu; zapisujemy tylko liczby (wektor), nie nagranie."
            else "Wzorzec zapisany (próg %.2f). W rozmowach agent liczy, ile mówisz Ty, a ile inni.".format(e.second)
        )
        button(if (e == null) "Nagraj wzorzec głosu (45 s)" else "Nagraj wzorzec ponownie") { recordVoiceprint() }
        if (e != null) button("Usuń wzorzec głosu") { SpeakerId.clear(this); render() }
        voiceStatus?.let { text(it) }
        text("Model: WeSpeaker ResNet34 (CC BY 4.0), konwersja LiteRT: Fertroll10/cyanbridge-models.")
    }

    private fun recordVoiceprint() {
        if (!AmbientListener.hasPermission(this)) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 3)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Przeczytaj na głos (45 s)")
            .setMessage(ENROLL_TEXT)
            .setPositiveButton("Start") { _, _ -> startVoiceRecording() }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun startVoiceRecording() {
        val seconds = 45
        Thread {
            AgentService.instance?.setAmbientPaused(true)
            try {
                val rate = 16_000
                val min = android.media.AudioRecord.getMinBufferSize(
                    rate, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_FLOAT
                )
                val rec = android.media.AudioRecord(
                    android.media.MediaRecorder.AudioSource.MIC, rate,
                    android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_FLOAT, maxOf(min, rate * 4)
                )
                val pcm = FloatArray(rate * seconds)
                rec.startRecording()
                var got = 0
                while (got < pcm.size) {
                    val n = rec.read(pcm, got, minOf(rate, pcm.size - got), android.media.AudioRecord.READ_BLOCKING)
                    if (n <= 0) break
                    got += n
                    val left = (pcm.size - got) / rate
                    runOnUiThread { voiceStatus = "🎙 Czytaj tekst… zostało $left s"; render() }
                }
                rec.stop(); rec.release()
                runOnUiThread { voiceStatus = "Liczę wzorzec głosu…"; render() }
                val msg = SpeakerId.enroll(this, pcm.copyOf(got)) // nagranie znika po tej linii
                runOnUiThread { voiceStatus = msg; render() }
            } catch (t: Throwable) {
                AgentDb.get(this).log("error", "voiceprint", t.toString())
                runOnUiThread { voiceStatus = "Błąd nagrywania: ${t.message}"; render() }
            } finally {
                AgentService.instance?.setAmbientPaused(false)
            }
        }.start()
    }

    private fun meetingSection() {
        header("Rozmowy i spotkania dziś")
        val talks = AgentDb.get(this).since("episode", startOfToday()).filter { it.kind == "talk" }
        if (talks.isEmpty()) text("Brak (liczą się rozmowy ≥ 5 min wykryte przez mikrofon).")
        talks.forEach {
            val f = it.data.split('|') // przedział|tytuł|śr|maks|min wysokiego|próbki
            val stress = if (f.getOrNull(2).isNullOrEmpty()) "za mało danych o stresie"
            else "stres śr. ${f[2]}, szczyt ${f[3]}, wysoki ${f[4]} min"
            text("${f[0]} ${f.getOrNull(1).orEmpty()} — $stress")
        }
        if (MeetingWatcher.active) text("Teraz trwa rozmowa — powiadomienia agenta czekają.")
        button("Przeanalizuj ostatnią rozmowę teraz") {
            val now = System.currentTimeMillis()
            val states = AgentDb.get(this).since("audio", now - 6 * 3_600_000L)
                .filter { it.kind == "state" }.map { it.ts to it.data }
            val last = Episodes.find(states, now).lastOrNull()
            if (last == null) {
                text("Nie znalazłem rozmowy ≥ 5 min z ostatnich 6 godzin.")
            } else {
                text("Analizuję (synchronizacja zegarka do ~4 min, potem wiadomość w czacie/popupie)…")
                MeetingWatcher.processNow(this, last.copy(end = minOf(last.end, now), ongoing = false))
            }
        }
    }

    private fun cameraSection() {
        header("Kamera (opis zamiast zdjęcia)")
        if (!CameraSense.hasPermission(this)) {
            text("Po odblokowaniu telefonu (najwyżej co 10 min) jedno zdjęcie przednim aparatem → Gemma opisuje je jednym zdaniem; zdjęcie nie jest zapisywane.")
            button("✗ Aparat — nadaj") { requestPermissions(arrayOf(Manifest.permission.CAMERA), 6) }
            return
        }
        val on = CameraSense.isEnabled(this)
        button(if (on) "Wyłącz kamerę" else "Włącz kamerę") {
            CameraSense.setEnabled(this, !on)
            if (AgentControl.isEnabled(this)) AgentControl.start(this) // dołożenie/zdjęcie typu „camera” z pierwszego planu
            render()
        }
        text("Aparat: przedni (selfie) — po odblokowaniu patrzysz w ekran, więc widzi Ciebie i otoczenie za Tobą; wyglądu osób nie opisuje.")
        text(
            "Zdjęcie także przy zmianie dźwięku otoczenia (rozmowa, TV/radio, kuchnia, muzyka, klawiatura), " +
                "gdy telefon nie leży ekranem w dół, nie jest w ruchu ani w ciemności. Wspólny limit: najwyżej co 10 min."
        )
        Llm.backend?.let { text("Model: $it") }
        Llm.visionError?.let { text("Uwaga: ${it.take(300)}") }
        AgentDb.get(this).since("camera", startOfToday()).filter { it.kind == "summary" }.takeLast(4)
            .forEach { text("${hm.format(Date(it.ts))} ${it.data}") }
        if (on) button("Zrób próbne zdjęcie i opisz") {
            cameraStatus = "Robię zdjęcie i opisuję (do ~20 s przy pierwszym razie)…"
            render()
            val h = android.os.Handler(mainLooper)
            CameraSense.shootAndDescribe(this, h) { r -> runOnUiThread { cameraStatus = r; render() } }
        }
        cameraStatus?.let { text(it) }
    }

    private fun screenSection() {
        header("Ekran (odczyt treści)")
        if (!ScreenReader.isEnabled(this)) {
            text(
                "Wyłączony. Ułatwienia dostępu → Pobrane aplikacje → „Agent: odczyt ekranu” → włącz. " +
                    "Bank i menedżer haseł są pomijane."
            )
            button("Otwórz ułatwienia dostępu") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        } else {
            text("Włączony. Tekst zostaje tylko w pamięci; zapisywane są przewijanie i krótkie opisy (Gemma).")
            ScreenContext.pkg?.let {
                text("Ostatni odczyt: ${label(it)} o ${hm.format(Date(ScreenContext.at))} (${ScreenContext.text.length} znaków)")
            } ?: text("Ostatni odczyt: jeszcze żaden (otwórz dowolną aplikację).")
        }

        // Historia przeglądania (pasek adresu; domena + ścieżka, bez parametrów).
        AgentDb.get(this).since("browse", startOfToday()).filter { it.kind == "visit" }.takeLast(5)
            .forEach { text("🌐 ${hm.format(Date(it.ts))} ${it.data}") }

        // Opisy ekranu (Gemma, bez surowego tekstu).
        AgentDb.get(this).since("screen", startOfToday()).filter { it.kind == "summary" }.takeLast(5).forEach {
            val p = it.data.split('|', limit = 2)
            text("${hm.format(Date(it.ts))} ${label(p[0])}: ${p.getOrNull(1).orEmpty()}")
        }

        // Przewijanie dziś (podstawa do wykrywania doomscrollingu).
        val scrolls = HashMap<String, Int>()
        AgentDb.get(this).since("screen", startOfToday()).filter { it.kind == "scroll" }.forEach {
            val (pkg, n) = it.data.split('|').let { p -> p[0] to (p.getOrNull(1)?.toIntOrNull() ?: 0) }
            scrolls[pkg] = (scrolls[pkg] ?: 0) + n
        }
        scrolls.entries.sortedByDescending { it.value }.take(5)
            .forEach { (pkg, n) -> text("Przewinięcia: $n  ${label(pkg)}") }

        // Czarna lista: dzisiejsze aplikacje z przełącznikiem „czytaj / nie czytaj”.
        text("Czarna lista (dotknij, aby zmienić):")
        UsageCollector.durations(AgentDb.get(this), startOfToday(), System.currentTimeMillis())
            .map { it.first }.filter { it != packageName }.take(10).forEach { pkg ->
                val toggle: () -> Unit = { Blocklist.toggle(this, pkg); render() }
                when {
                    Blocklist.isDefaultBlocked(pkg) -> text("⛔ ${label(pkg)} (zawsze pomijana)")
                    Blocklist.isBlocked(this, pkg) -> button("⛔ ${label(pkg)}: nie czytam", toggle)
                    else -> button("👁 ${label(pkg)}: czytam", toggle)
                }
            }
    }

    private fun rulesSection() {
        header("Reguły")
        val rules = Rules.load(this)
        if (rules.isEmpty()) {
            text(
                "Propozycje przyjdą same po ${Profile.LEARNING_DAYS}. dniu nauki (dziś dzień ${Profile.learningDay(this)}). " +
                    "Możesz je zobaczyć wcześniej — policzone z dotychczasowych dni. Żadna reguła nie działa bez Twojego „tak”."
            )
        } else {
            text("Działają tylko zatwierdzone. W ciszy (Nie przeszkadzać, Pora snu) i w trakcie rozmów reguły milczą.")
        }
        for (r in rules.values) {
            text("\n${Rules.title(r.id)} — ${Rules.stateName(r.state)}\n${Rules.describe(r)}\n${r.reason}")
            val change = "Zmień próg" to { editRule(r) }
            when (r.state) {
                Rules.PROPOSED -> row(
                    "Zatwierdź" to { Rules.setState(this, r.id, Rules.ACTIVE); render() },
                    change,
                    "Odrzuć" to { Rules.setState(this, r.id, Rules.REJECTED); render() },
                )
                Rules.ACTIVE -> row("Wyłącz" to { Rules.setState(this, r.id, Rules.OFF); render() }, change)
                else -> row("Włącz" to { Rules.setState(this, r.id, Rules.ACTIVE); render() }, change)
            }
        }
        rulesStatus?.let { text(it) }
        button(if (rules.isEmpty()) "Pokaż propozycje teraz" else "Przelicz niezatwierdzone propozycje") {
            rulesStatus = "Liczę propozycje z Twoich danych…"
            render()
            Thread {
                val r = Rules.propose(this)
                runOnUiThread { rulesStatus = r; render() }
            }.start()
        }
    }

    private fun editRule(r: Rules.Rule) {
        val params = Rules.PARAMS[r.id].orEmpty()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val fields = params.map { p ->
            box.addView(TextView(this).apply { text = p.label })
            EditText(this).apply {
                isSingleLine = true
                val v = r.params[p.key] ?: 0
                setText(if (p.clock) RuleMath.formatHm(v) else v.toString())
                if (!p.clock) inputType = InputType.TYPE_CLASS_NUMBER
                box.addView(this)
            }
        }
        AlertDialog.Builder(this)
            .setTitle(Rules.title(r.id))
            .setView(box)
            .setPositiveButton("Zapisz") { _, _ ->
                val values = params.zip(fields).associate { (p, f) ->
                    val s = f.text.toString()
                    p.key to (if (p.clock) RuleMath.parseHm(s) else RuleMath.parseNumber(s, p.range))
                }
                rulesStatus = if (values.values.any { it == null }) "Nie zapisano: popraw wartości (zakres podany przy polu)."
                else { Rules.setParams(this, r.id, values.mapValues { it.value!! }); null }
                render()
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    /** Kilka przycisków w jednym rzędzie. */
    private fun row(vararg items: Pair<String, () -> Unit>) = content.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        items.forEach { (t, onClick) ->
            addView(Button(this@MainActivity).apply { text = t; setOnClickListener { onClick() } },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    })

    private fun reportsSection() {
        header("Raporty dla Claude")
        text(
            "Tylko na prośbę Claude: gdy agent jest włączony, co 30 min zagląda do Twojego prywatnego repo " +
                "i przy nowej prośbie sam wysyła raport. Zawartość: diagnostyka, podsumowania dnia, rozmowy z czatu. " +
                "Nigdy: treść i opisy ekranu, odwiedzone strony, kamera. Dane na telefonie zostają."
        )
        val repo = Reports.repo(this)
        text(if (repo == null) "Nieskonfigurowane." else "Repo: $repo · token zapisany")
        Reports.status(this)?.let { text("Ostatnio: $it") }
        reportStatus?.let { text(it) }
        button(if (repo == null) "Skonfiguruj" else "Zmień repo lub token") { configureReports() }
        if (repo != null) {
            button("Sprawdź prośbę teraz") {
                reportStatus = "Sprawdzam…"
                render()
                Thread {
                    Reports.check(this)
                    runOnUiThread { reportStatus = null; render() }
                }.start()
            }
            button("Usuń konfigurację") { Reports.clear(this); reportStatus = null; render() }
        }
    }

    private fun configureReports() {
        val configured = Reports.repo(this) != null
        val repo = EditText(this).apply {
            hint = "właściciel/nazwa, np. Typh0nn/agent-reports"
            isSingleLine = true
            setText(Reports.repo(this@MainActivity).orEmpty())
        }
        val token = EditText(this).apply {
            hint = if (configured) "token (puste = bez zmian)" else "token github_pat_…"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
            addView(repo)
            addView(token)
        }
        AlertDialog.Builder(this)
            .setTitle("Skrzynka raportów")
            .setView(box)
            .setPositiveButton("Zapisz") { _, _ ->
                reportStatus = Reports.configure(this, repo.text.toString().trim(), token.text.toString().trim())
                    ?: "Zapisane. Stuknij „Sprawdź prośbę teraz”, żeby sprawdzić dostęp."
                render()
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun label(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        pkg
    }

    private fun minutes(ms: Long): String {
        val m = ms / 60_000
        return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
    }

    private fun header(t: String) = content.addView(TextView(this).apply {
        text = t
        textSize = 20f
        setPadding(0, dp(16), 0, dp(4))
    })

    private fun text(t: String) = content.addView(TextView(this).apply {
        text = t
        textSize = 15f
    })

    private fun button(t: String, onClick: () -> Unit) = content.addView(Button(this).apply {
        text = t
        setOnClickListener { onClick() }
    })

    private fun permission(name: String, ok: Boolean, request: () -> Unit) {
        if (ok) text("✓ $name") else button("✗ $name — nadaj", request)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val PICK_GB_EXPORT = 10
        const val PICK_MODEL = 11
        const val MODEL_PAGE = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/tree/main"
        const val ENROLL_TEXT = "Dzień dobry. Czytam ten tekst, żeby mój agent nauczył się rozpoznawać mój głos. " +
            "Mówię spokojnie i wyraźnie, tak jak zwykle rozmawiam przy biurku albo przez telefon. " +
            "Dzisiaj rano wypiłem kawę, sprawdziłem kalendarz i zaplanowałem kilka spotkań. " +
            "Po południu chcę znaleźć chwilę na spacer i krótką przerwę od ekranu. " +
            "Wieczorem przygotuję się do snu trochę wcześniej niż zwykle. " +
            "Liczę powoli: jeden, dwa, trzy, cztery, pięć, sześć, siedem, osiem, dziewięć, dziesięć. " +
            "Na koniec kilka zdań o pogodzie: jest chłodno, ale słonecznie, a wiatr jest słaby. " +
            "Jeśli skończę wcześniej, czytam ten tekst od początku, aż minie czas."
        const val TEST_PROMPT = "Odpowiedz po polsku w 2–3 zdaniach: dlaczego regularny sen jest ważny?"
    }
}
