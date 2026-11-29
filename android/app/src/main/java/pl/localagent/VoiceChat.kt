package pl.localagent

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Rozmowa głosowa na żywo: rozpoznawanie mowy na urządzeniu (pl-PL) → Gemma → polski głos offline.
 * Odpowiedź jest czytana zdanie po zdaniu w trakcie generowania; po niej agent znów słucha,
 * aż do „stop” albo ciszy. Agent mówi przez głośnik tylko w tym trybie.
 */
class VoiceChat(
    private val activity: Activity,
    private val onHeard: (String) -> Unit,
    private val onState: (String?) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private var spokenUpTo = 0
    private var utterance = 0

    @Volatile var live = false
        private set

    private val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pl-PL")
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)

    fun start() {
        if (live) return
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(activity)) {
            onState("Rozpoznawanie mowy na urządzeniu jest niedostępne na tym telefonie.")
            return
        }
        live = true
        AgentService.instance?.setAmbientPaused(true) // inaczej rozmowa z agentem liczyłaby się jako spotkanie
        ensureTts()
        listen()
    }

    fun stop(message: String? = null) {
        live = false
        recognizer?.cancel()
        tts?.stop()
        AgentService.instance?.setAmbientPaused(false)
        onState(message)
    }

    fun destroy() {
        stop()
        recognizer?.destroy()
        recognizer = null
        tts?.shutdown()
        tts = null
    }

    private fun ensureTts() {
        if (tts != null) return
        tts = TextToSpeech(activity) { status ->
            val engine = tts ?: return@TextToSpeech
            if (status != TextToSpeech.SUCCESS) return@TextToSpeech
            ttsReady = engine.setLanguage(Locale.forLanguageTag("pl-PL")) >= TextToSpeech.LANG_AVAILABLE
            if (!ttsReady) main.post { onState("Brak polskiego głosu: Ustawienia → System → Zamiana tekstu na mowę → zainstaluj polski.") }
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) = afterUtterance(utteranceId)
                @Deprecated("Wymagane przez starsze API")
                override fun onError(utteranceId: String?) = afterUtterance(utteranceId)
            })
        }
    }

    private fun afterUtterance(id: String?) {
        if (id?.startsWith("last") == true) main.post { if (live) listen() }
    }

    private fun listen() {
        if (!live) return
        val rec = recognizer ?: SpeechRecognizer.createOnDeviceSpeechRecognizer(activity).also {
            it.setRecognitionListener(listener)
            recognizer = it
        }
        onState("🎤 Słucham…")
        rec.startListening(intent)
    }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (text.isNullOrBlank()) { stop("Nie usłyszałem — rozmowa zakończona."); return }
            synchronized(this@VoiceChat) { spokenUpTo = 0 }
            onState("💭 Myślę…")
            onHeard(text)
        }

        override fun onError(error: Int) {
            when (error) {
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    recognizer?.triggerModelDownload(intent)
                    stop("Pobieram polski model rozpoznawania mowy — spróbuj ponownie za chwilę.")
                }
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                    stop("Nie usłyszałem — rozmowa zakończona.")
                else -> stop("Błąd rozpoznawania mowy (kod $error).")
            }
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    /** Strumień odpowiedzi (cały dotychczasowy tekst): czytamy każde pełne zdanie, gdy tylko się pojawi. */
    @Synchronized
    fun onPartial(text: String) {
        if (!live) return
        val end = text.lastIndexOfAny(charArrayOf('.', '!', '?', '\n'))
        if (end + 1 > spokenUpTo) {
            speak(text.substring(spokenUpTo, end + 1), last = false)
            spokenUpTo = end + 1
        }
    }

    /** Koniec odpowiedzi: czytamy resztę, a po niej agent znowu słucha. */
    @Synchronized
    fun onFinal(text: String) {
        if (!live) return
        val rest = if (spokenUpTo < text.length) text.substring(spokenUpTo) else ""
        spokenUpTo = text.length
        speak(rest, last = true)
    }

    private fun speak(part: String, last: Boolean) {
        val id = (if (last) "last-" else "part-") + (++utterance)
        val engine = tts
        if (!ttsReady || engine == null) {
            if (last) main.post { if (live) listen() }
            return
        }
        main.post { onState("🔊 Mówię…") }
        engine.speak(part.trim().ifEmpty { " " }, TextToSpeech.QUEUE_ADD, null, id)
    }
}
