package pl.localagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceprintMathTest {
    @Test fun cosineOfSameAndOrthogonal() {
        assertEquals(1f, VoiceprintMath.cosine(floatArrayOf(1f, 2f), floatArrayOf(2f, 4f)), 1e-5f)
        assertEquals(0f, VoiceprintMath.cosine(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 1e-5f)
    }

    @Test fun centroidIsNormalizedMean() {
        val c = VoiceprintMath.centroid(listOf(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)))
        assertEquals(0.7071f, c[0], 1e-3f)
        assertEquals(0.7071f, c[1], 1e-3f)
    }

    @Test fun thresholdIsClampedAndBelowMean() {
        val t = VoiceprintMath.threshold(listOf(0.8f, 0.82f, 0.78f, 0.81f))
        assertTrue(t in 0.35f..0.8f)
        assertEquals(0.35f, VoiceprintMath.threshold(listOf(0.1f, 0.2f)), 1e-5f)
    }

    @Test fun speechWindowsSkipSilence() {
        val pcm = FloatArray(16_000 * 6) // 6 s: 2 s ciszy, 4 s „mowy”
        for (i in 32_000 until pcm.size) pcm[i] = if (i % 2 == 0) 0.2f else -0.2f
        val w = VoiceprintMath.speechWindows(pcm)
        assertTrue(w.isNotEmpty())
        assertTrue(w.all { VoiceprintMath.rms(it) >= 0.01f })
        assertEquals(32_000, w.first().size)
    }
}
