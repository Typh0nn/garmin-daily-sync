package pl.localagent.screen

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Wspólne nazwy z głównym Agentem (pl.localagent). */
object Contract {
    const val MAIN_PKG = "pl.localagent"
    const val PERMISSION = "pl.localagent.permission.INTERNAL"
    const val ACTION_SCROLLS = "pl.localagent.action.SCREEN_SCROLLS"
    const val EXTRA_TS = "ts"
    const val EXTRA_ROWS = "rows" // "pakiet|liczba przewinięć"
    const val EXTRA_PKG = "pkg"
}

/**
 * Odczyt ekranu (usługa ułatwień dostępu).
 *
 * Prywatność:
 * - aplikacje z czarnej listy (bank, menedżer haseł itp.) są całkowicie pomijane,
 * - pola haseł są pomijane zawsze,
 * - tekst z ekranu nie jest zapisywany: ostatni zrzut jest tylko w pamięci tego procesu
 *   (główny Agent może o niego zapytać przez ScreenProvider); do Agenta idą co minutę
 *   tylko liczniki przewijania (doomscrolling).
 */
class ScreenReader : AccessibilityService() {

    private val scrolls = HashMap<String, Int>()
    private var minuteStart = System.currentTimeMillis()
    private var lastSnapshot = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName || pkg == Contract.MAIN_PKG || Blocklist.isBlocked(this, pkg)) return
        val now = System.currentTimeMillis()

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> scrolls[pkg] = (scrolls[pkg] ?: 0) + 1
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> snapshot(pkg, now)
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> if (now - lastSnapshot > 10_000) snapshot(pkg, now)
        }
        if (now - minuteStart >= 60_000) flush(now)
    }

    private fun snapshot(pkg: String, now: Long) {
        lastSnapshot = now
        val root = rootInActiveWindow ?: return
        val sb = StringBuilder()
        collect(root, sb)
        ScreenContext.update(pkg, sb.toString(), now)
    }

    private fun collect(node: AccessibilityNodeInfo, sb: StringBuilder, depth: Int = 0) {
        if (sb.length >= ScreenContext.MAX_CHARS || depth > 40) return
        if (!node.isPassword) {
            node.text?.takeIf { it.isNotBlank() }?.let { sb.append(it).append('\n') }
                ?: node.contentDescription?.takeIf { it.isNotBlank() }?.let { sb.append(it).append('\n') }
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { collect(it, sb, depth + 1) }
    }

    private fun flush(now: Long) {
        if (scrolls.isNotEmpty()) {
            sendBroadcast(
                Intent(Contract.ACTION_SCROLLS)
                    .setPackage(Contract.MAIN_PKG)
                    .putExtra(Contract.EXTRA_TS, minuteStart)
                    .putStringArrayListExtra(Contract.EXTRA_ROWS, ArrayList(scrolls.map { (p, n) -> "$p|$n" })),
                Contract.PERMISSION
            )
            scrolls.clear()
        }
        minuteStart = now
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        flush(System.currentTimeMillis())
        super.onDestroy()
    }
}

/** Ostatni tekst z ekranu — tylko w pamięci procesu, nigdy na dysku. */
object ScreenContext {
    const val MAX_CHARS = 2_000

    @Volatile var pkg: String? = null
        private set
    @Volatile var text: String = ""
        private set
    @Volatile var at: Long = 0
        private set

    fun update(pkg: String, text: String, at: Long) {
        this.pkg = pkg
        this.text = text.take(MAX_CHARS)
        this.at = at
    }
}

/** Aplikacje, których moduł nie czyta: domyślne (banki, hasła, uwierzytelnianie) + wybrane przez użytkownika. */
object Blocklist {
    private const val KEY = "screen_blocklist"
    private val DEFAULT_HINTS = listOf(
        "bank", "pko", "mbank", "pl.ing.", "santander", "pekao", "millennium", "alior", "citibank", "revolut",
        "paypal", "blik", "1password", "bitwarden", "lastpass", "keepass", "dashlane", "proton.pass",
        "authenticator", "authy", "google.android.apps.walletnfcrel"
    )

    fun isDefaultBlocked(pkg: String) = DEFAULT_HINTS.any { pkg.contains(it, ignoreCase = true) }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("screen", Context.MODE_PRIVATE)

    fun userBlocked(ctx: Context): Set<String> = prefs(ctx).getStringSet(KEY, emptySet()).orEmpty()

    fun isBlocked(ctx: Context, pkg: String) = isDefaultBlocked(pkg) || pkg in userBlocked(ctx)

    /** 0 = czytam, 1 = zablokowana przez użytkownika, 2 = zablokowana zawsze. */
    fun state(ctx: Context, pkg: String) = when {
        isDefaultBlocked(pkg) -> 2
        pkg in userBlocked(ctx) -> 1
        else -> 0
    }

    fun toggle(ctx: Context, pkg: String) {
        val set = userBlocked(ctx).toMutableSet()
        if (!set.remove(pkg)) set.add(pkg)
        prefs(ctx).edit().putStringSet(KEY, set).apply()
    }
}

/**
 * Dla głównego Agenta (tylko z tym samym podpisem):
 * - content://pl.localagent.screen.provider/context — ostatni tekst z ekranu (pkg, text, at),
 * - content://pl.localagent.screen.provider/blocklist, selectionArgs = pakiety — stan czarnej listy (pkg, state).
 */
class ScreenProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? {
        val ctx = context ?: return null
        return when (uri.lastPathSegment) {
            "context" -> MatrixCursor(arrayOf("pkg", "text", "at")).apply {
                ScreenContext.pkg?.let { addRow(arrayOf<Any>(it, ScreenContext.text, ScreenContext.at)) }
            }
            "blocklist" -> MatrixCursor(arrayOf("pkg", "state")).apply {
                args?.forEach { addRow(arrayOf<Any>(it, Blocklist.state(ctx, it))) }
            }
            else -> null
        }
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}

/** Przełączenie aplikacji na czarnej liście — wysyłane z ekranu głównego Agenta. */
class BlockReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        intent.getStringExtra(Contract.EXTRA_PKG)?.let { Blocklist.toggle(ctx, it) }
    }
}

/** Ikona „Agent Ekran”: prowadzi prosto do ustawień ułatwień dostępu. */
class OpenSettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        finish()
    }
}
