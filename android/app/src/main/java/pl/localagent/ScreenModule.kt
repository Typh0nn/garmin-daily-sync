package pl.localagent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings

/**
 * Most do modułu „Agent Ekran” (pl.localagent.screen) — osobny APK z odczytem ekranu.
 * Komunikacja wyłącznie z uprawnieniem „signature” (ten sam klucz podpisu).
 */
object ScreenModule {
    const val PKG = "pl.localagent.screen"
    private const val PERMISSION = "pl.localagent.permission.INTERNAL"
    const val ACTION_SCROLLS = "pl.localagent.action.SCREEN_SCROLLS"
    private const val ACTION_BLOCK_TOGGLE = "pl.localagent.screen.action.BLOCK_TOGGLE"
    private val PROVIDER = Uri.parse("content://pl.localagent.screen.provider")

    fun isInstalled(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo(PKG, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    fun isEnabled(ctx: Context): Boolean =
        Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.split(':')?.any { it.startsWith("$PKG/") } == true

    /** pakiet → 0 czytam, 1 zablokowana przez użytkownika, 2 zablokowana zawsze. */
    fun blocklist(ctx: Context, pkgs: List<String>): Map<String, Int> = try {
        ctx.contentResolver.query(Uri.withAppendedPath(PROVIDER, "blocklist"), null, null, pkgs.toTypedArray(), null)
            ?.use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getInt(1)) } }.orEmpty()
    } catch (e: Exception) {
        emptyMap()
    }

    fun toggleBlock(ctx: Context, pkg: String) =
        ctx.sendBroadcast(Intent(ACTION_BLOCK_TOGGLE).setPackage(PKG).putExtra("pkg", pkg), PERMISSION)

    /** Ostatni tekst z ekranu (tylko w pamięci modułu) — dla modelu w Etapie 3. */
    fun currentText(ctx: Context): Triple<String, String, Long>? = try {
        ctx.contentResolver.query(Uri.withAppendedPath(PROVIDER, "context"), null, null, null, null)
            ?.use { c -> if (c.moveToFirst()) Triple(c.getString(0), c.getString(1), c.getLong(2)) else null }
    } catch (e: Exception) {
        null
    }
}

/** Liczniki przewijania co minutę z modułu „Agent Ekran” → oś dnia. */
class ScreenStatsReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != ScreenModule.ACTION_SCROLLS) return
        val ts = intent.getLongExtra("ts", System.currentTimeMillis())
        val rows = intent.getStringArrayListExtra("rows").orEmpty()
        AgentDb.get(ctx).insertAll(rows.map { Event(ts, "screen", "scroll", it) })
    }
}
