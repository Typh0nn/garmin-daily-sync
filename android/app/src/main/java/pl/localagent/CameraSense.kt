package pl.localagent

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.PowerManager
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Kamera (Etap 4a): jedno zdjęcie przednim aparatem po odblokowaniu telefonu (patrzysz w ekran)
 * albo przy zmianie dźwięku otoczenia ([onAudioContext]), najwyżej co 10 min. Gemma opisuje je jednym zdaniem; ZDJĘCIE NIE JEST ZAPISYWANE — tylko opis (camera/summary).
 * Domyślnie wyłączona; nie działa w trybie oszczędzania energii.
 */
object CameraSense {
    private const val KEY_ON = "camera_enabled"
    private const val KEY_LAST = "camera_last_shot"
    private const val MIN_INTERVAL_MS = 10 * 60_000L
    private val busy = AtomicBoolean(false)

    private const val PROMPT = "Opisz jednym zdaniem po polsku (maks. 20 słów), gdzie jest użytkownik i co robi: " +
        "miejsce, oświetlenie (dzień/noc), czy je lub pije, czy jest przy komputerze, w łóżku, w ruchu. " +
        "Nie opisuj wyglądu osób ani ich twarzy."

    fun hasPermission(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun isEnabled(ctx: Context) = hasPermission(ctx) && AgentControl.prefs(ctx).getBoolean(KEY_ON, false)

    fun setEnabled(ctx: Context, on: Boolean) = AgentControl.prefs(ctx).edit().putBoolean(KEY_ON, on).apply()

    /** Odblokowanie ekranu: zdjęcie po 3 s (telefon już w dłoni), jeśli minęło 10 min od poprzedniego. */
    fun onUnlock(ctx: Context, handler: Handler) {
        if (!isEnabled(ctx) || ctx.getSystemService(PowerManager::class.java).isPowerSaveMode) return
        val prefs = AgentControl.prefs(ctx)
        if (System.currentTimeMillis() - prefs.getLong(KEY_LAST, 0) < MIN_INTERVAL_MS) return
        handler.postDelayed({ shootAndDescribe(ctx, handler) { } }, 3_000)
    }

    /** Etykiety otoczenia, przy których zdjęcie dodaje kontekst (bez chrapania, rozmów telefonicznych i ciszy). */
    private val AUDIO_TRIGGERS = setOf("rozmowa", "TV/radio", "kuchnia", "muzyka", "pisanie na klawiaturze")

    /**
     * Zmiana dźwięku otoczenia (np. zaczyna się rozmowa): zdjęcie, jeśli telefon nie leży ekranem w dół,
     * nie jest w ruchu ani w ciemności (kieszeń, noc). Wspólny limit z odblokowaniem: najwyżej co 10 min.
     */
    fun onAudioContext(ctx: Context, handler: Handler, label: String) {
        if (label !in AUDIO_TRIGGERS || !isEnabled(ctx)) return
        if (ctx.getSystemService(PowerManager::class.java).isPowerSaveMode || Notifier.isQuiet(ctx)) return
        if (System.currentTimeMillis() - AgentControl.prefs(ctx).getLong(KEY_LAST, 0) < MIN_INTERVAL_MS) return
        Posture.check(ctx, handler) { ok, why ->
            AgentDb.get(ctx).log("camera", if (ok) "trigger" else "skipped", "$label|$why")
            if (ok) shootAndDescribe(ctx, handler) { }
        }
    }

    /** Zdjęcie + opis; [done] dostaje opis albo komunikat błędu (wątek tła). */
    fun shootAndDescribe(ctx: Context, handler: Handler, done: (String) -> Unit) {
        if (!busy.compareAndSet(false, true)) { done("Zdjęcie już jest w trakcie."); return }
        AgentControl.prefs(ctx).edit().putLong(KEY_LAST, System.currentTimeMillis()).apply()
        capture(ctx, handler) { jpeg ->
            if (jpeg == null) {
                busy.set(false)
                AgentDb.get(ctx).log("error", "camera", "brak zdjęcia")
                done("Nie udało się zrobić zdjęcia.")
                return@capture
            }
            Thread {
                val result = try {
                    val text = Llm.describeImage(ctx, jpeg, PROMPT).trim().lines().first().take(200)
                    AgentDb.get(ctx).log("camera", "summary", text)
                    text
                } catch (t: Throwable) {
                    AgentDb.get(ctx).log("error", "camera_describe", t.toString())
                    "Błąd opisu zdjęcia: ${t.message}"
                } finally {
                    busy.set(false)
                }
                done(result)
            }.start()
        }
    }

    /**
     * Jedno zdjęcie JPEG (~640×480) z przedniego aparatu, tylko w pamięci.
     * Kilka klatek podglądu, żeby automatyczna ekspozycja zdążyła się ustawić; limit 6 s.
     */
    @SuppressLint("MissingPermission")
    private fun capture(ctx: Context, handler: Handler, done: (ByteArray?) -> Unit) {
        if (!hasPermission(ctx)) { done(null); return }
        val cm = ctx.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        } ?: run { done(null); return }
        val size = cm.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.JPEG)?.filter { it.width >= 480 }?.minByOrNull { it.width * it.height }
        val reader = ImageReader.newInstance(size?.width ?: 640, size?.height ?: 480, ImageFormat.JPEG, 3)
        val finished = AtomicBoolean(false)
        var device: CameraDevice? = null
        fun finish(bytes: ByteArray?) {
            if (!finished.compareAndSet(false, true)) return
            try { device?.close() } catch (_: Exception) {}
            reader.close()
            done(bytes)
        }
        var frames = 0
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                frames++
                if (frames >= 6) {
                    val buf = img.planes[0].buffer
                    finish(ByteArray(buf.remaining()).also { buf.get(it) })
                }
            } finally {
                img.close()
            }
        }, handler)
        handler.postDelayed({ finish(null) }, 6_000)
        try {
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(cam: CameraDevice) {
                    device = cam
                    val config = SessionConfiguration(
                        SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(reader.surface)),
                        { handler.post(it) },
                        object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                try {
                                    val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(reader.surface) }.build()
                                    session.setRepeatingRequest(req, null, handler)
                                } catch (e: Exception) {
                                    finish(null)
                                }
                            }
                            override fun onConfigureFailed(session: CameraCaptureSession) = finish(null)
                        }
                    )
                    try { cam.createCaptureSession(config) } catch (e: Exception) { finish(null) }
                }
                override fun onDisconnected(cam: CameraDevice) = finish(null)
                override fun onError(cam: CameraDevice, error: Int) = finish(null)
            }, handler)
        } catch (e: Exception) {
            finish(null)
        }
    }
}
