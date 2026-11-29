package pl.localagent

import android.app.Activity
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
    private val hm = SimpleDateFormat("HH:mm", Locale.getDefault())
    @Volatile private var lastUi = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        scroll = ScrollView(this).apply { addView(list) }
        input = EditText(this).apply { hint = "Napisz do agenta…"; minLines = 1; maxLines = 4 }
        send = Button(this).apply { text = "Wyślij"; setOnClickListener { onSend() } }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
            addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(send)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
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
        if (Llm.modelName(this) == null) {
            bubble("Agent", "Nie mam jeszcze modelu — wskaż go na ekranie głównym w sekcji „Model”.")
            return
        }
        input.setText("")
        send.isEnabled = false
        AgentDb.get(this).log("chat", "user", text)
        bubble("Ty", text)
        val answer = bubble("Agent", "…")
        scrollDown()
        Thread {
            val result = try {
                Assistant.reply(this, text) { partial ->
                    val now = System.currentTimeMillis()
                    if (now - lastUi > 250) { lastUi = now; runOnUiThread { answer.text = "Agent: $partial"; scrollDown() } }
                }
            } catch (t: Throwable) {
                AgentDb.get(this).log("error", "chat", t.toString())
                "Błąd modelu: ${t.message}"
            }
            runOnUiThread {
                answer.text = "Agent: $result"
                send.isEnabled = true
                scrollDown()
            }
        }.start()
    }

    private fun bubble(who: String, text: String, ts: Long = System.currentTimeMillis()): TextView {
        val view = TextView(this).apply {
            this.text = "$who: $text"
            textSize = 16f
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setTextIsSelectable(true)
            gravity = if (who == "Ty") Gravity.END else Gravity.START
            contentDescription = "${hm.format(Date(ts))} $who"
        }
        list.addView(view)
        return view
    }

    private fun scrollDown() = scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
