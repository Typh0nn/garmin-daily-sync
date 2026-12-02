package pl.localagent

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager

/**
 * Serce agenta: usługa pierwszoplanowa, która co minutę (w trybie oszczędzania
 * energii co 5 minut) zbiera dane do lokalnej osi dnia, a w tle rozpoznaje otoczenie
 * z mikrofonu (wstrzymane w trybie oszczędzania energii).
 */
class AgentService : Service() {

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var db: AgentDb
    private var ambient: AmbientListener? = null
    // Typy usługi pierwszoplanowej (mikrofon, kamera) Android nadaje tylko przy starcie z pierwszego planu.
    private var fgTypes = 0
    private val micType get() = fgTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0
    private val cameraType get() = fgTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA != 0
    @Volatile private var ambientPaused = false // na czas rozmowy głosowej z agentem

    private var lastTick = 0L
    private var expectedMs = 60_000L

    private val tick = object : Runnable {
        override fun run() {
            // Przerwa w pętli (np. głęboki sen telefonu) — do diagnozy importu z zegarka i reguł.
            val now = System.currentTimeMillis()
            if (lastTick > 0 && now - lastTick > 3 * expectedMs) db.log("system", "gap", ((now - lastTick) / 60_000).toString())
            lastTick = now
            collect()
            expectedMs = if (powerSave()) 5 * 60_000L else 60_000L
            handler.postDelayed(this, expectedMs)
        }
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                    db.log("system", "power_save", powerSave().toString())
                    handler.post { updateMic() }
                }
                Intent.ACTION_USER_PRESENT -> if (cameraType) CameraSense.onUnlock(ctx, handler)
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                    val quiet = Notifier.isQuiet(ctx)
                    db.log("system", "quiet", quiet.toString())
                    if (!quiet) Notifier.flushHeld(ctx)
                }
            }
        }
    }

    // Zdarzenia z Gadgetbridge (inna aplikacja, więc odbiornik musi być eksportowany).
    // Najgorsze, co obca aplikacja może tu wywołać, to dodatkowy eksport/import.
    private val watchReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                Gadgetbridge.EV_SYNC_DONE -> {
                    db.log("watch_sync", "sync_done")
                    Gadgetbridge.requestExport(ctx)
                }
                Gadgetbridge.EV_EXPORT_OK -> {
                    db.log("watch_sync", "export_ok")
                    handler.post { importWatch() }
                }
                Gadgetbridge.EV_EXPORT_FAIL -> db.log("error", "watch_export")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        db = AgentDb.get(this)
        if (!applyForeground("Uruchamiam…")) {
            Notifier.stopped(this)
            AgentControl.prefs(this).edit().putBoolean("enabled", false).apply()
            stopSelf()
            return
        }
        thread = HandlerThread("agent").apply { start() }
        handler = Handler(thread.looper)
        ambient = AmbientListener(this, handler, db) { label -> if (cameraType) CameraSense.onAudioContext(this, handler, label) }
        registerReceiver(
            systemReceiver,
            IntentFilter().apply {
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            Context.RECEIVER_NOT_EXPORTED
        )
        registerReceiver(
            watchReceiver,
            IntentFilter().apply {
                addAction(Gadgetbridge.EV_SYNC_DONE)
                addAction(Gadgetbridge.EV_EXPORT_OK)
                addAction(Gadgetbridge.EV_EXPORT_FAIL)
            },
            Context.RECEIVER_EXPORTED
        )
        db.log("agent", "started")
        instance = this
        handler.post { updateMic() }
        handler.post(tick)
    }

    /** Typy, których agent potrzebuje: zawsze specialUse, plus mikrofon i kamera, jeśli włączone i dozwolone. */
    private fun wantedTypes(): Int {
        var t = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if (AgentControl.micEnabled(this) && AmbientListener.hasPermission(this)) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (CameraSense.isEnabled(this)) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        return t
    }

    /**
     * Mikrofon i kamera wymagają uruchomienia z pierwszego planu. Gdy to niemożliwe (np. restart przez system),
     * agent działa dalej z mniejszym zestawem, dopóki użytkownik nie otworzy aplikacji.
     */
    private fun applyForeground(text: String): Boolean {
        val wanted = wantedTypes()
        val attempts = listOf(wanted, wanted and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA.inv(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE).distinct()
        for (types in attempts) {
            try {
                startForeground(Notifier.ID_STATUS, Notifier.status(this, text), types)
                fgTypes = types
                return true
            } catch (e: Exception) {
                db.log("error", "foreground", "$types: $e")
            }
        }
        return false
    }

    /** Włącza/wyłącza nasłuch zależnie od trybu oszczędzania energii i aktualizuje status. */
    private fun updateMic() {
        val listener = ambient ?: return
        val detail = when {
            !AgentControl.micEnabled(this) -> "Obserwuję (mikrofon wyłączony)"
            !micType -> "Obserwuję. Mikrofon: otwórz aplikację, aby wznowić"
            ambientPaused -> { listener.stop(); "Rozmowa z agentem: nasłuch otoczenia wstrzymany" }
            powerSave() -> { listener.stop(); "Oszczędzanie energii: mikrofon wstrzymany" }
            else -> try {
                if (listener.start()) "Obserwuję, słucham otoczenia" else "Obserwuję (brak zgody na mikrofon)"
            } catch (e: Exception) {
                db.log("error", "ambient_start", e.toString())
                "Obserwuję (błąd mikrofonu)"
            }
        }
        getSystemService(NotificationManager::class.java).notify(Notifier.ID_STATUS, Notifier.status(this, detail))
    }

    /** Ponowny start z otwartej aplikacji: okazja, by dołożyć mikrofon/kamerę albo je zdjąć po zmianie ustawień. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (::handler.isInitialized && wantedTypes() != fgTypes) {
            applyForeground("Aktualizuję…")
            handler.post { updateMic() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (::thread.isInitialized) {
            handler.removeCallbacksAndMessages(null)
            ambient?.stop()
            unregisterReceiver(systemReceiver)
            unregisterReceiver(watchReceiver)
            thread.quitSafely()
            db.log("agent", "stopped")
            instance = null
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun powerSave(): Boolean = getSystemService(PowerManager::class.java).isPowerSaveMode

    private fun collect() {
        try {
            UsageCollector.collect(this, db)
        } catch (e: Exception) {
            db.log("error", "usage", e.toString())
        }
        // Zegarek: synchronizacja co 15 min (oszczędzanie energii: co godzinę).
        // Gdyby Gadgetbridge nie zgłosił końca synchronizacji, eksport i tak ruszy po 3 min.
        if (Gadgetbridge.requestSyncIfDue(this, if (powerSave()) 60 * 60_000L else 15 * 60_000L)) {
            handler.postDelayed({ Gadgetbridge.requestExport(this) }, 3 * 60_000L)
        }
        importWatch()
        try {
            Places.tick(this, db)
        } catch (e: Exception) {
            db.log("error", "places_tick", e.toString())
        }
        try {
            Profile.tick(this)
        } catch (e: Exception) {
            db.log("error", "profile_tick", e.toString())
        }
        try {
            ScreenSummarizer.tick(this)
        } catch (e: Exception) {
            db.log("error", "screen_tick", e.toString())
        }
        try {
            MeetingWatcher.tick(this, db)
        } catch (e: Exception) {
            db.log("error", "meeting_tick", e.toString())
        }
        try {
            Rules.tick(this)
        } catch (e: Exception) {
            db.log("error", "rules_tick", e.toString())
        }
        try {
            Reports.tick(this)
        } catch (e: Exception) {
            db.log("error", "report_tick", e.toString())
        }
    }

    private fun importWatch() {
        try {
            Gadgetbridge.importIfChanged(this, db)
        } catch (e: Exception) {
            db.log("error", "watch_import", e.toString())
        }
    }

    /**
     * Odpowiedź na wiadomość wpisaną w powiadomieniu: Gemma odpisuje kolejnym popupem.
     * Osobny wątek: generowanie trwa kilka sekund i nie może wstrzymywać nasłuchu otoczenia ani zbierania danych.
     */
    fun enqueueAnswer(text: String) = Thread { answer(this, text) }.start()

    /** Wstrzymanie nasłuchu otoczenia na czas rozmowy głosowej z agentem (mikrofon zajmuje rozpoznawanie mowy). */
    fun setAmbientPaused(paused: Boolean) {
        ambientPaused = paused
        handler.post { updateMic() }
    }

    companion object {
        /** Działająca usługa (ten sam proces) — odbiornik powiadomień przekazuje jej wiadomości bez ponownego startu. */
        @Volatile var instance: AgentService? = null

        /** Odpowiedź agenta jako popup; błąd też trafia do czatu i popupu, zamiast znikać po cichu. */
        fun answer(ctx: Context, text: String) {
            try {
                Notifier.nudge(ctx, Assistant.reply(ctx, text), logChat = false)
            } catch (t: Throwable) {
                AgentDb.get(ctx).log("error", "answer", t.toString())
                Notifier.nudge(ctx, "Nie udało się odpowiedzieć: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }
}
