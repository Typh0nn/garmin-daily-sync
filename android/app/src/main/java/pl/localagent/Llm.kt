package pl.localagent

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Handler
import android.os.Looper
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Gemma 4 na telefonie (LiteRT-LM). Model leży w prywatnym katalogu aplikacji.
 * Backend: TPU/NPU dla pliku skompilowanego pod Google Tensor, potem GPU, na końcu CPU.
 */
object Llm {
    private const val KEY_NAME = "model_name"
    private val idle = Handler(Looper.getMainLooper())
    private var engine: Engine? = null
    var backend: String? = null
        private set

    fun modelFile(ctx: Context) = File(ctx.filesDir, "models/model.litertlm")

    fun modelName(ctx: Context): String? =
        AgentControl.prefs(ctx).getString(KEY_NAME, null)?.takeIf { modelFile(ctx).exists() }

    /** Kopiuje wybrany plik .litertlm do katalogu aplikacji (LiteRT-LM potrzebuje ścieżki pliku). */
    fun importModel(ctx: Context, uri: Uri, onProgress: (copied: Long, total: Long) -> Unit) {
        unload()
        var name = "model.litertlm"
        var total = -1L
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { c -> if (c.moveToFirst()) { name = c.getString(0) ?: name; total = c.getLong(1) } }
        val target = modelFile(ctx).apply { parentFile?.mkdirs() }
        val tmp = File(target.path + ".part")
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(1 shl 20)
                var copied = 0L
                var lastReport = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    copied += n
                    if (copied - lastReport >= 50L shl 20) { onProgress(copied, total); lastReport = copied }
                }
                onProgress(copied, total)
            }
        } ?: error("Nie można otworzyć pliku")
        if (!tmp.renameTo(target)) error("Nie można zapisać modelu")
        AgentControl.prefs(ctx).edit().putString(KEY_NAME, name).apply()
    }

    fun deleteModel(ctx: Context) {
        unload()
        modelFile(ctx).delete()
        AgentControl.prefs(ctx).edit().remove(KEY_NAME).apply()
    }

    /** Moduł obrazu: włączony, gdy kamera jest włączona; null = jeszcze nie sprawdzono. */
    @Volatile var visionError: String? = null
        private set
    private var withVision = false

    /** Ładuje model (kilka–kilkanaście sekund). Zwraca nazwę użytego backendu. */
    @Synchronized
    fun ensureLoaded(ctx: Context): String {
        val wantVision = CameraSense.isEnabled(ctx) && visionError == null
        engine?.let { if (withVision || !wantVision) return backend!! else unload() }
        val path = modelFile(ctx).path
        val npu = { Backend.NPU(nativeLibraryDir = ctx.applicationInfo.nativeLibraryDir) }
        // Plik skompilowany pod Google Tensor działa tylko na TPU; plik ogólny: GPU, potem CPU.
        val candidates = if (modelName(ctx)?.contains("Tensor", ignoreCase = true) == true) {
            listOf("TPU (NPU)" to npu())
        } else {
            listOf("GPU" to Backend.GPU(), "CPU" to Backend.CPU())
        }
        val errors = StringBuilder()
        for ((label, b) in candidates) {
            // Najpierw z modułem obrazu (dla kamery), w razie porażki bez niego — czat ma działać zawsze.
            val visionOptions = if (wantVision) listOf("TPU" to npu(), "GPU" to Backend.GPU(), "CPU" to Backend.CPU()) else emptyList()
            for ((vLabel, vb) in visionOptions) {
                try {
                    val e = Engine(EngineConfig(modelPath = path, backend = b, visionBackend = vb, cacheDir = ctx.cacheDir.path))
                    e.initialize()
                    return loaded(ctx, e, "$label, obraz: $vLabel", vision = true)
                } catch (t: Throwable) {
                    errors.append("$label + obraz $vLabel: ${chain(t).take(500)}\n")
                }
            }
            try {
                val e = Engine(EngineConfig(modelPath = path, backend = b, cacheDir = ctx.cacheDir.path))
                e.initialize()
                if (wantVision) {
                    visionError = "Model nie obsługuje obrazu na tym telefonie:\n$errors"
                    AgentDb.get(ctx).log("error", "llm_vision", errors.toString())
                }
                return loaded(ctx, e, label, vision = false)
            } catch (t: Throwable) {
                // Pełny łańcuch przyczyn: pierwsza linia komunikatu bywa ogólna, sedno jest głębiej.
                errors.append("$label: ${chain(t).take(1500)}\n")
            }
        }
        AgentDb.get(ctx).log("error", "llm_load", errors.toString())
        error("Nie udało się załadować modelu:\n$errors")
    }

    private fun loaded(ctx: Context, e: Engine, label: String, vision: Boolean): String {
        engine = e
        backend = label
        withVision = vision
        AgentDb.get(ctx).log("llm", "loaded", label)
        return label
    }

    private fun chain(t: Throwable) = generateSequence(t) { it.cause }.joinToString(" ← ") { it.message.orEmpty() }

    /** Opis zdjęcia (JPEG w pamięci) jednym zdaniem; wymaga modułu obrazu. */
    @Synchronized
    fun describeImage(ctx: Context, jpeg: ByteArray, prompt: String): String {
        ensureLoaded(ctx)
        idle.removeCallbacksAndMessages(null)
        if (!withVision) error(visionError ?: "Moduł obrazu jest wyłączony")
        val eng = engine ?: error("Model nie jest załadowany")
        val text = eng.createConversation().use { c ->
            c.sendMessage(Contents.of(Content.ImageBytes(jpeg), Content.Text(prompt))).toString()
        }
        idle.postDelayed({ unload() }, 10 * 60_000L)
        return text
    }

    @Synchronized
    fun unload() {
        engine?.close()
        engine = null
        backend = null
    }

    class Result(val text: String, val ttftMs: Long, val tokensPerSec: Double, val chunks: Int)

    /** Jedna wymiana bez historii; strumieniuje odpowiedź do [onText] i mierzy prędkość. */
    fun ask(ctx: Context, prompt: String, onText: (String) -> Unit = {}): Result =
        run(ctx, null, prompt, onText)

    /**
     * Rozmowa: instrukcja systemowa (rola + kontekst dnia), historia (user/model) i nowa wiadomość.
     * Historia pochodzi z lokalnej bazy, więc rozmowa przetrwa zwolnienie modelu i restart.
     */
    fun chat(
        ctx: Context,
        system: String,
        history: List<Pair<Boolean, String>>, // true = użytkownik
        message: String,
        onText: (String) -> Unit = {},
    ): Result = run(
        ctx,
        ConversationConfig(
            systemInstruction = Contents.of(system),
            initialMessages = history.map { (user, text) -> if (user) Message.user(text) else Message.model(text) },
            samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = 0.7),
        ),
        message, onText
    )

    @Synchronized
    private fun run(ctx: Context, config: ConversationConfig?, prompt: String, onText: (String) -> Unit): Result {
        ensureLoaded(ctx)
        idle.removeCallbacksAndMessages(null)
        val eng = engine ?: error("Model nie jest załadowany")
        val sb = StringBuilder()
        val done = CountDownLatch(1)
        var error: Throwable? = null
        var first = 0L
        var chunks = 0
        val start = System.nanoTime()
        (if (config != null) eng.createConversation(config) else eng.createConversation()).use { conversation ->
            conversation.sendMessageAsync(prompt, object : MessageCallback {
                override fun onMessage(message: Message) {
                    val piece = message.toString()
                    if (piece.isEmpty()) return
                    if (chunks == 0) first = System.nanoTime()
                    chunks++
                    sb.append(piece)
                    onText(sb.toString())
                }
                override fun onDone() = done.countDown()
                override fun onError(throwable: Throwable) { error = throwable; done.countDown() }
            })
            done.await(5, TimeUnit.MINUTES)
        }
        // Model zajmuje ~3 GB: zwalniamy go po 10 min bez użycia (ponowne ładowanie ~2 s).
        idle.postDelayed({ unload() }, 10 * 60_000L)
        error?.let { throw it }
        val end = System.nanoTime()
        val ttft = if (first > 0) (first - start) / 1_000_000 else -1
        val rate = if (chunks > 1 && end > first) (chunks - 1) / ((end - first) / 1e9) else 0.0
        return Result(sb.toString(), ttft, rate, chunks)
    }
}
