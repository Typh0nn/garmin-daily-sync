package pl.localagent

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import kotlin.math.sqrt

/** Czysta decyzja „czy zdjęcie ma sens” z odczytów czujników (testowalna bez Androida). */
object PostureMath {
    /**
     * [acc]: próbki przyspieszenia (x, y, z) w m/s²; [lux]: ostatni odczyt światła albo null (brak czujnika).
     * Zwraca (czy robić zdjęcie, powód).
     */
    fun decide(acc: List<FloatArray>, lux: Float?): Pair<Boolean, String> {
        if (lux != null && lux < 5f) return false to "ciemno albo zakryty"
        if (acc.isEmpty()) return true to "brak odczytu położenia"
        val z = acc.map { it[2].toDouble() }.average()
        if (z < -7) return false to "ekranem w dół"
        val mags = acc.map { sqrt((it[0] * it[0] + it[1] * it[1] + it[2] * it[2]).toDouble()) }
        val mean = mags.average()
        val sd = sqrt(mags.sumOf { (it - mean) * (it - mean) } / mags.size)
        if (sd > 1.5) return false to "w ruchu"
        return true to if (z > 7) "ekranem do góry" else "pionowo"
    }
}

/** Położenie telefonu: ok. 1 s odczytu akcelerometru i czujnika światła (bez uprawnień), potem [done]. */
object Posture {
    fun check(ctx: Context, handler: Handler, done: (Boolean, String) -> Unit) {
        val sm = ctx.getSystemService(SensorManager::class.java)
        val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val light = sm.getDefaultSensor(Sensor.TYPE_LIGHT)
        val samples = ArrayList<FloatArray>()
        var lux: Float? = null
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                when (e.sensor.type) {
                    Sensor.TYPE_ACCELEROMETER -> samples += e.values.copyOf()
                    Sensor.TYPE_LIGHT -> lux = e.values[0]
                }
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        acc?.let { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME, handler) }
        light?.let { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL, handler) }
        handler.postDelayed({
            sm.unregisterListener(listener)
            val (ok, why) = PostureMath.decide(samples, lux)
            done(ok, why)
        }, 1_000)
    }
}
