package pl.localagent

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Czat z agentem: historia z lokalnej bazy, odpowiedzi Gemmy strumieniowane na bieżąco. */
class ChatActivity : Activity() {

    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var send: Button
    private lateinit var mic: Button
    private lateinit var status: TextView
    private lateinit var voice: VoiceChat
    private val hm = SimpleDateFormat("HH:mm", Locale.getDefault())
    @Volatile private var lastUi = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        scroll = ScrollView(this).apply { addView(list) }
        input = EditText(this).apply { hint = "Napisz do agenta…"; minLines = 1; maxLines = 4 }
        send = Button(this).apply { text = "Wyślij"; setOnClickListener { onSend() } }
        status = TextView(this).apply { textSize = 13f; setPadding(dp(16), 0, dp(16), 0) }
        voice = VoiceChat(
            this,
            onHeard = { text -> runOnUiThread { sendMessage(text, spoken = true) } },
            onState = { s -> runOnUiThread { status.text = s.orEmpty(); mic.text = if (voice.live) "⏹" else "🎤" } },
        )
        mic = Button(this).apply {
            text = "🎤"
            contentDescription = "Rozmowa głosowa"
            setOnClickListener { toggleVoice() }
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
            addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(mic)
            addView(send)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(status)
            addView(bar)
        }
        // Edge-to-edge: odsuń od pasków systemowych i klawiatury.
        root.setOnApplyWindowInsetsListener { v, insets ->
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            insets
        }
        setContentView(root)
        title = "Czat z agentem"
        loadHistory()
    }

    override fun onResume() {
        super.onResume()
        if (!voice.live) {
            status.text = if (AgentControl.isEnabled(this)) "" else
                "Agent wyłączony — obserwacja wstrzymana. Czat działa na danych zebranych do tej pory."
        }
    }

    private fun loadHistory() {
        list.removeAllViews()
        val history = AgentDb.get(this).latest("chat", 40)
        if (history.isEmpty()) bubble("Agent", "Cześć! Znam Twój dzisiejszy dzień z telefonu i zegarka. O co chcesz zapytać?")
        history.forEach { bubble(if (it.kind == "user") "Ty" else "Agent", it.data, it.ts) }
        scrollDown()
    }

    private fun onSend() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        input.setText("")
        sendMessage(text, spoken = false)
    }

    /** Rozmowa głosowa: start/stop (wymaga zgody na mikrofon). */
    private fun toggleVoice() {
        if (voice.live) { voice.stop("Rozmowa zakończona."); return }
        if (Llm.modelName(this) == null) { status.text = "Najpierw wskaż model w sekcji „Model” na ekranie głównym."; return }
        if (!AmbientListener.hasPermission(this)) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        voice.start()
    }

    /** Wiadomość użytkownika → odpowiedź Gemmy (strumieniowana); przy rozmowie głosowej czytana na głos. */
    private fun sendMessage(text: String, spoken: Boolean) {
        if (Llm.modelName(this) == null) {
            bubble("Agent", "Nie mam jeszcze modelu — wskaż go na ekranie głównym w sekcji „Model”.")
            return
        }
        send.isEnabled = false
        AgentDb.get(this).log("chat", "user", text)
        bubble("Ty", text)
        val answer = bubble("Agent", "…")
        scrollDown()
        Thread {
            val result = try {
                Assistant.reply(this, text) { partial ->
                    if (spoken) voice.onPartial(partial)
                    val now = System.currentTimeMillis()
                    if (now - lastUi > 250) { lastUi = now; runOnUiThread { answer.text = partial; scrollDown() } }
                }
            } catch (t: Throwable) {
                AgentDb.get(this).log("error", "chat", t.toString())
                "Błąd modelu: ${t.message}"
            }
            if (spoken) voice.onFinal(result)
            runOnUiThread {
                answer.text = result
                send.isEnabled = true
                scrollDown()
            }
        }.start()
    }

    override fun onDestroy() {
        voice.destroy()
        super.onDestroy()
    }

    /** Dymek w stylu komunikatora: tekst + mała godzina HH:mm w prawym dolnym rogu. Zwraca pole tekstu. */
    private fun bubble(who: String, text: String, ts: Long = System.currentTimeMillis()): TextView {
        val mine = who == "Ty"
        val body = TextView(this).apply {
            this.text = text
            textSize = 16f
            setTextIsSelectable(true)
        }
        val time = TextView(this).apply {
            this.text = hm.format(Date(ts))
            textSize = 11f
            alpha = 0.6f
            gravity = Gravity.END
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(if (mine) 0x4025D366 else 0x26888888) // półprzezroczyste: działa w jasnym i ciemnym motywie
            }
            addView(body)
            addView(time, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            contentDescription = "${hm.format(Date(ts))} $who: $text"
        }
        list.addView(box, LinearLayout.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.8).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = if (mine) Gravity.END else Gravity.START
            topMargin = dp(6)
        })
        return body
    }

    private fun scrollDown() = scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
