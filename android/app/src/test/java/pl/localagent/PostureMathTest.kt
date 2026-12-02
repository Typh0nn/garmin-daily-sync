package pl.localagent

import org.junit.Assert.assertEquals
import org.junit.Test

class PostureMathTest {
    private fun still(x: Float, y: Float, z: Float) = List(20) { floatArrayOf(x, y, z) }

    @Test fun faceUpOnTableIsOk() = assertEquals(true to "ekranem do góry", PostureMath.decide(still(0f, 0.3f, 9.8f), 120f))

    @Test fun uprightInStandIsOk() = assertEquals(true, PostureMath.decide(still(0f, 9.6f, 1.5f), 80f).first)

    @Test fun faceDownSkipped() = assertEquals(false to "ekranem w dół", PostureMath.decide(still(0f, 0f, -9.8f), 50f))

    @Test fun darkOrPocketSkipped() = assertEquals(false, PostureMath.decide(still(0f, 9.6f, 1f), 1f).first)

    @Test fun movingSkipped() {
        val shaky = List(20) { i -> floatArrayOf(0f, 9f + (if (i % 2 == 0) 4f else -4f), 2f) }
        assertEquals(false to "w ruchu", PostureMath.decide(shaky, 200f))
    }
}
