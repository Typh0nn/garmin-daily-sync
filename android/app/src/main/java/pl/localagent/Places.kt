package pl.localagent

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.PowerManager
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Czyste funkcje (testowalne bez Androida): rozpoznanie miejsca. */
object PlaceLogic {
    data class Saved(val name: String, val lat: Double, val lon: Double, val ssid: String?)

    /** Odległość w metrach (wzór haversine). */
    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(a))
    }

    /** Wi-Fi zapisanego miejsca > promień od zapisanego punktu > ruch („w drodze”) > „poza domem”. */
    fun classify(
        lat: Double?, lon: Double?, speedMps: Float?, ssid: String?,
        saved: List<Saved>, radiusM: Double = 150.0,
    ): String {
        if (ssid != null) saved.firstOrNull { it.ssid == ssid }?.let { return it.name }
        if (lat != null && lon != null) {
            saved.filter { distanceM(lat, lon, it.lat, it.lon) <= radiusM }
                .minByOrNull { distanceM(lat, lon, it.lat, it.lon) }?.let { return it.name }
        }
        if (speedMps != null && speedMps > 2f) return "w drodze"
        return "poza domem"
    }

    /** Czas w miejscach w oknie [from, to) z przejść stanu (czas, etykieta) posortowanych rosnąco. */
    fun durations(states: List<Pair<Long, String>>, from: Long, to: Long): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        var label: String? = states.lastOrNull { it.first < from }?.second
        var since = from
        for ((ts, l) in states.filter { it.first in from until to }) {
            label?.let { out[it] = (out[it] ?: 0L) + (ts - since) }
            label = l
            since = ts
        }
        label?.let { out[it] = (out[it] ?: 0L) + (to - since) }
        return out
    }
}

/**
 * Miejsca: co 15 min (oszczędzanie energii: co godzinę) jedna lokalizacja + nazwa sieci Wi-Fi → etykieta.
 * Do bazy trafia tylko zmiana etykiety (place/state); surowych współrzędnych nie zapisujemy.
 * Zapisany jest tylko punkt wskazany przez użytkownika („To jest dom”).
 */
object Places {
    // Użytkownik pracuje z domu: śledzimy tylko dom (praca wynika z kalendarza, klawiatury i ekranu).
    val NAMES = listOf("dom")
    private const val KEY_LAST_CHECK = "place_last_check"

    fun hasForeground(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackground(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun saved(ctx: Context): List<PlaceLogic.Saved> = NAMES.mapNotNull { name ->
        AgentControl.prefs(ctx).getString("place_$name", null)?.split('|')?.let { p ->
            PlaceLogic.Saved(name, p[0].toDouble(), p[1].toDouble(), p.getOrNull(2)?.takeIf { it.isNotEmpty() })
        }
    }

    /** Zapisuje bieżące położenie (i Wi-Fi) jako [name]; wynik w [done] na wątku głównym. */
    fun saveCurrent(ctx: Context, name: String, done: (String) -> Unit) {
        locate(ctx) { loc ->
            if (loc == null) { done("Nie udało się ustalić położenia — włącz lokalizację i spróbuj ponownie."); return@locate }
            val ssid = currentSsid(ctx)
            AgentControl.prefs(ctx).edit().putString("place_$name", "${loc.latitude}|${loc.longitude}|${ssid.orEmpty()}").apply()
            done("Zapisano „$name”" + (ssid?.let { " (Wi-Fi: $it)" } ?: " (bez Wi-Fi)") + ".")
        }
    }

    fun clear(ctx: Context, name: String) = AgentControl.prefs(ctx).edit().remove("place_$name").apply()

    /** Wywoływane co minutę z usługi agenta; samo sprawdzenie co 15 min (oszczędzanie: co 60 min). */
    fun tick(ctx: Context, db: AgentDb) {
        if (!hasForeground(ctx) || !hasBackground(ctx)) return
        val prefs = AgentControl.prefs(ctx)
        val interval = if (ctx.getSystemService(PowerManager::class.java).isPowerSaveMode) 60 * 60_000L else 15 * 60_000L
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST_CHECK, 0) < interval) return
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
        locate(ctx) { loc ->
            val label = PlaceLogic.classify(
                loc?.latitude, loc?.longitude, loc?.takeIf { it.hasSpeed() }?.speed, currentSsid(ctx), saved(ctx)
            )
            if (loc == null && label == "poza domem") return@locate // brak danych — nie zgadujemy
            if (current(db)?.data != label) db.log("place", "state", label)
        }
    }

    fun current(db: AgentDb): Event? = db.latest("place", 1).lastOrNull()

    private fun locate(ctx: Context, done: (Location?) -> Unit) {
        if (!hasForeground(ctx)) { done(null); return }
        val lm = ctx.getSystemService(LocationManager::class.java)
        val provider = when {
            lm.hasProvider(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
            else -> LocationManager.NETWORK_PROVIDER
        }
        try {
            lm.getCurrentLocation(provider, null, ctx.mainExecutor) { done(it) }
        } catch (e: SecurityException) {
            done(null)
        }
    }

    /** Nazwa bieżącej sieci Wi-Fi (wymaga zgody na lokalizację); null, gdy brak. */
    @Suppress("DEPRECATION")
    fun currentSsid(ctx: Context): String? = try {
        ctx.applicationContext.getSystemService(WifiManager::class.java).connectionInfo?.ssid
            ?.trim('"')?.takeIf { it.isNotEmpty() && it != "<unknown ssid>" }
    } catch (e: Exception) {
        null
    }
}
