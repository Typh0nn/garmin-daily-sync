package pl.localagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowseTest {
    @Test fun stripsSchemeWwwQueryAndFragment() =
        assertEquals("onet.pl/wiadomosci/kraj", Browse.normalize("https://www.onet.pl/wiadomosci/kraj?utm=x&token=abc#top"))

    @Test fun chromeShowsBareDomain() = assertEquals("youtube.com", Browse.normalize("youtube.com/"))

    @Test fun ignoresHintsAndSearchQueries() {
        assertNull(Browse.normalize("Wyszukaj lub wpisz adres"))
        assertNull(Browse.normalize("pogoda warszawa"))
        assertNull(Browse.normalize(""))
        assertNull(Browse.normalize("localhost"))
    }

    @Test fun domainOfEntry() = assertEquals("onet.pl", Browse.domain("onet.pl/wiadomosci"))
}
