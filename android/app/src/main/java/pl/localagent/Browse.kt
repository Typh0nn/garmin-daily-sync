package pl.localagent

/**
 * Własna historia przeglądania (Android nie udostępnia historii Chrome innym aplikacjom):
 * odczyt paska adresu przeglądarki przez usługę ułatwień dostępu. Zapis: domena + ścieżka,
 * bez parametrów („?…”) i fragmentu („#…”), które mogą zawierać tokeny i identyfikatory.
 */
object Browse {

    /** Pakiet przeglądarki → identyfikator pola adresu. */
    val URL_BARS = mapOf(
        "com.android.chrome" to "com.android.chrome:id/url_bar",
        "com.chrome.beta" to "com.chrome.beta:id/url_bar",
        "com.chrome.dev" to "com.chrome.dev:id/url_bar",
        "com.brave.browser" to "com.brave.browser:id/url_bar",
        "com.microsoft.emmx" to "com.microsoft.emmx:id/url_bar",
        "org.mozilla.firefox" to "org.mozilla.firefox:id/mozac_browser_toolbar_url_view",
        "com.sec.android.app.sbrowser" to "com.sec.android.app.sbrowser:id/location_bar_edit_text",
    )

    /** Tekst z paska adresu → „domena/ścieżka” albo null (podpowiedź, zapytanie wyszukiwania, pusty). */
    fun normalize(raw: String?): String? {
        var s = raw?.trim()?.lowercase() ?: return null
        if (s.isEmpty() || ' ' in s) return null // „Wyszukaj lub wpisz adres”, zapytanie w trakcie pisania
        s = s.substringAfter("://")
        s = s.substringBefore('?').substringBefore('#').removePrefix("www.").trimEnd('/')
        val host = s.substringBefore('/')
        if ('.' !in host || host.length < 4) return null
        return s.take(120)
    }

    fun domain(entry: String) = entry.substringBefore('/')
}
