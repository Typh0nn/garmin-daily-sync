package pl.localagent

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.io.IOException
import java.nio.channels.FileChannel
import kotlin.math.sqrt

/** Czyste funkcje (testowalne bez Androida): wektory odcisku głosu. */
object VoiceprintMath {
    fun normalize(v: FloatArray): FloatArray {
        val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat()
        return if (n == 0f) v.copyOf() else FloatArray(v.size) { v[it] / n }
    }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        return if (na == 0.0 || nb == 0.0) 0f else (dot / sqrt(na * nb)).toFloat()
    }

    fun centroid(vs: List<FloatArray>): FloatArray =
        normalize(FloatArray(vs.first().size) { i -> vs.sumOf { it[i].toDouble() }.toFloat() / vs.size })

    /** Próg „to Ty”: średnie podobieństwo nagrań wzorcowych do wzorca minus 2 odchylenia, w granicach 0,35–0,75. */
    fun threshold(selfSims: List<Float>): Float {
        val mean = selfSims.average()
        val sd = sqrt(selfSims.sumOf { (it - mean) * (it - mean) } / selfSims.size)
        return (mean - 2 * sd).toFloat().coerceIn(0.35f, 0.75f)
    }

    fun rms(s: FloatArray, from: Int = 0, len: Int = s.size): Float {
        var sum = 0.0
        for (i in from until from + len) sum += s[i] * s[i]
        return sqrt(sum / len).toFloat()
    }

    /** Okna 2 s (krok 1 s) z mową (RMS powyżej progu) z dłuższego nagrania. */
    fun speechWindows(pcm: FloatArray, window: Int = 32_000, step: Int = 16_000, minRms: Float = 0.01f): List<FloatArray> =
        (0..(pcm.size - window) step step).filter { rms(pcm, it, window) >= minRms }
            .map { pcm.copyOfRange(it, it + window) }
}

/**
 * Rozpoznawanie, czy mówisz Ty (Etap 4c). Model WeSpeaker ResNet34 (LiteRT, CC BY 4.0),
 * pobierany w CI ze sprawdzeniem SHA-256. Wzorzec głosu = uśredniony wektor z ~45 s czytania;
 * zapisywane są tylko liczby (wektor + próg), nigdy nagranie.
 */
object SpeakerId {
    private const val MODEL = "speaker.tflite"
    const val WINDOW = 32_000 // 2 s, 16 kHz
    private const val KEY_PRINT = "voiceprint"
    private const val KEY_THRESHOLD = "voiceprint_threshold"
    private var interpreter: Interpreter? = null

    fun modelAvailable(ctx: Context): Boolean = try {
        ctx.assets.open(MODEL).close(); true
    } catch (e: IOException) {
        false
    }

    fun enrolled(ctx: Context): Pair<FloatArray, Float>? {
        val p = AgentControl.prefs(ctx)
        val print = p.getString(KEY_PRINT, null)?.split(',')?.map { it.toFloat() }?.toFloatArray() ?: return null
        return print to p.getFloat(KEY_THRESHOLD, 0.5f)
    }

    fun clear(ctx: Context) = AgentControl.prefs(ctx).edit().remove(KEY_PRINT).remove(KEY_THRESHOLD).apply()

    @Synchronized
    fun embed(ctx: Context, pcm2s: FloatArray): FloatArray {
        val interp = interpreter ?: ctx.assets.openFd(MODEL).use { fd ->
            val buf = FileInputStream(fd.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            Interpreter(buf, Interpreter.Options().setNumThreads(2))
        }.also { interpreter = it }
        val out = Array(1) { FloatArray(interp.getOutputTensor(0).shape().last()) }
        interp.run(arrayOf(pcm2s), out)
        return VoiceprintMath.normalize(out[0])
    }

    /** Nauka głosu z nagrania (16 kHz, mono, ~45 s). Zwraca komunikat dla użytkownika. */
    fun enroll(ctx: Context, recording: FloatArray): String {
        val windows = VoiceprintMath.speechWindows(recording)
        if (windows.size < 10) return "Za mało mowy w nagraniu (${windows.size} fragmentów) — spróbuj czytać głośniej, w ciszy."
        val embeddings = windows.map { embed(ctx, it) }
        val print = VoiceprintMath.centroid(embeddings)
        val threshold = VoiceprintMath.threshold(embeddings.map { VoiceprintMath.cosine(it, print) })
        AgentControl.prefs(ctx).edit()
            .putString(KEY_PRINT, print.joinToString(","))
            .putFloat(KEY_THRESHOLD, threshold)
            .apply()
        AgentDb.get(ctx).log("voice", "enrolled", "${windows.size}|$threshold")
        return "Zapisano wzorzec głosu (${windows.size} fragmentów, próg ${"%.2f".format(threshold)})."
    }

    /** true = mówisz Ty, false = ktoś inny, null = brak wzorca/modelu albo cisza. */
    fun isUser(ctx: Context, pcm2s: FloatArray): Boolean? {
        val (print, threshold) = enrolled(ctx) ?: return null
        if (!modelAvailable(ctx) || VoiceprintMath.rms(pcm2s) < 0.01f) return null
        return VoiceprintMath.cosine(embed(ctx, pcm2s), print) >= threshold
    }
}
