# Lokalny agent na Pixel 10 Pro — plan

Agent działa na telefonie i obserwuje stres, sen, jedzenie, doomscrolling, spotkania i pracę.
Dane bierze z Garmin fenix 7 (przez Bluetooth) i z Pixela. Reaguje na bieżąco powiadomieniem,
czatem albo rozmową głosową.

## Zasady (ustalone z użytkownikiem)

1. **Wszystko lokalnie.** Dane zdrowotne i obserwacje nigdy nie trafiają do repo ani do chmury.
   Repo służy tylko jako miejsce na kod.
   **Jedyny wyjątek** (decyzja użytkownika z 2026-12-02): raport dla Claude na jego prośbę, do prywatnego repo-skrzynki
   (sekcja „Raporty dla Claude”). Aktualizacje aplikacji nigdy nie usuwają zebranych danych.
2. **Agent obserwuje sam.** Użytkownik ma niczego nie raportować; liczba wymaganych interakcji ma być minimalna.
3. **Bez surowych zapisów:** dźwięk, tekst z ekranu i zdjęcia są przetwarzane w pamięci.
   Do bazy trafiają tylko etykiety i krótkie opisy.
   **Wyjątek:** rozmowy z agentem (czat i rozmowa na żywo) są zapamiętywane w całości.
4. **Głos tylko w rozmowie na żywo.** Agent nie odzywa się sam przez głośnik.
5. **Cisza:** respektuje tryb „Nie przeszkadzać” i „Porę snu” Pixela. W tym czasie wstrzymuje wiadomości i wysyła je później.
6. **Wł./wył. jednym ruchem:** kafelek w szybkich ustawieniach i przycisk w powiadomieniu.
   W trybie oszczędzania energii agent ogranicza działanie.
   **Wyłączony** = nic nie obserwuje: stoją usługa (mikrofon, kamera, zbieranie co minutę), odczyt ekranu
   i historia przeglądania. Popupy i wstrzymane wiadomości znikają (zostają w czacie), a model zwalnia pamięć.
   Czat działa dalej, z informacją, że obserwacja jest wstrzymana.
   **Po ponownym włączeniu** historia aplikacji (z Androida) i dane z zegarka (z Gadgetbridge) są dociągane
   także za czas wyłączenia. Ekranu, dźwięku i kamery nie da się uzupełnić wstecz.
7. **Zmiany zachowania na trzech poziomach:**
   - pamięć i profil: zmienia sam, z dziennikiem zmian;
   - reguły, progi i prompty: proponuje, użytkownik zatwierdza;
   - kod: agent formułuje prośbę, Claude ją realizuje, użytkownik zatwierdza.
8. **Bezpieczniki:** bez zgody użytkownika agent nie zmienia gwarancji prywatności, uprawnień ani historii.

## Źródła danych

| Źródło | Co daje | Jak |
|---|---|---|
| fenix 7 przez **Gadgetbridge** (zastępuje Garmin Connect) | tętno, stres, Body Battery, HRV, SpO2, oddech, tętno spoczynkowe, kroki, sen (fazy, wynik), treningi | Intent API: `ACTIVITY_SYNC` → `ACTIVITY_SYNC_FINISH` → `TRIGGER_EXPORT` → odczyt wyeksportowanej bazy SQLite |
| Historia aplikacji | która aplikacja i jak długo | `UsageStatsManager` |
| Treść ekranu | tekst w aplikacjach, przewijanie | usługa ułatwień dostępu; czarna lista: bank, menedżer haseł |
| Mikrofon | rodzaj otoczenia (rozmowa, TV, cisza, naczynia…), bez zapisu | YAMNet (MediaPipe Audio), usługa pierwszoplanowa typu microphone |
| Głos użytkownika | „Ty mówisz” / „inna osoba” | własny wzorzec głosu (jednorazowe nagranie, zapisany tylko wektor). Voice Match z Gemini nie ma publicznego API |
| Kamera | opis sceny, posiłek | zdjęcie przy używaniu telefonu i z kontekstu dźwięku; bramkowanie czujnikiem zbliżeniowym, światła i orientacją |
| Kalendarz | spotkania | `CalendarContract` (lokalnie) |
| Lokalizacja / Wi-Fi | praca, dom, w drodze | lokalizacja w tle (rzadko, oszczędnie) + nazwa sieci Wi-Fi |
| Zadania | Google Tasks | Google Tasks API (OAuth); jedyny odczyt z chmury, to dane użytkownika |
| Komputer | czas pracy | później: ActivityWatch przez LAN; na start kalendarz i dźwięk klawiatury |
| Metatracker | projekty | później, przez miejsce na kolejne źródła danych |

## Modele

- **Gemma 4 E2B** (LiteRT-LM, akcelerator TPU — w AI Edge Gallery działa na Pixelu użytkownika): mózg w tle, czat i rozmowa na żywo.
- **Gemini Nano (AICore):** tylko gdy aplikacja jest na ekranie (`BACKGROUND_USE_BLOCKED` w tle). Opcjonalnie.
- **YAMNet:** lekki, ciągły klasyfikator dźwięku. Gemma uruchamia się tylko na zdarzenie.
- Model **nie jest douczany**. „Nauka” to statystyki dnia plus tekstowy profil dnia, który użytkownik może przeczytać i poprawić.

## Etapy i kryteria sukcesu

| Etap | Zakres | Kryterium |
|---|---|---|
| 0 | Testy na telefonie: Gadgetbridge + fenix 7; prędkość Gemmy 4 E2B na TPU | widać stres, Body Battery i sen w Gadgetbridge; znana prędkość decode (tokeny/s) |
| 1a | Szkielet: usługa w tle, wł./wył. (kafelek, powiadomienie), historia aplikacji do lokalnej bazy, kalendarz, popup z akcjami, cisza (Nie przeszkadzać), oszczędzanie energii | APK z CI instaluje się; po kilku godzinach widać oś dnia; testowy popup dociera na zegarek |
| 1b | Gadgetbridge: cykliczna synchronizacja i import danych z zegarka | stres i Body Battery w bazie agenta z opóźnieniem ≤ 15 min, bez internetu |
| 1c | Dźwięk otoczenia (YAMNet) | etykiety „rozmowa / cisza / TV…” w osi dnia, reakcja ≤ 5 s |
| 1d | Treść ekranu + czarna lista; Google Tasks | opis „co robisz w telefonie” w osi dnia |
| 2 | Tryb nauki (ok. 10 dni) → profil dnia → propozycje reguł do zatwierdzenia | profil i reguły czytelne i edytowalne |
| 3 | Gemma 4 na TPU: rekomendacje, czat (pamiętany), rozmowa na żywo; **scenariusz spotkania** | po spotkaniu wiadomość z danymi o stresie ≤ ~3 min od jego końca |
| 4 | Kamera kontekstowa, rozpoznawanie głosu, komputer, metatracker; na końcu jedzenie (niski priorytet) | — |

## Blokery i ryzyka

- **Gadgetbridge:** wsparcie fenix 7 jest eksperymentalne (znany problem: zawieszająca się synchronizacja na fenix 7S).
  Pogoda na zegarku wymaga uwierzytelnienia zegarka (opcja „fake OAuth” utrudnia powrót do Garmin Connect).
  **Fallback:** własna aplikacja Connect IQ.
- **Mikrofon i kamera w tle:** usługa musi wystartować z otwartej aplikacji. Po restarcie telefonu trzeba raz otworzyć aplikację.
  Zielona kropka jest zawsze widoczna. W kieszeni kamera nic nie widzi.
- **Instalacja spoza Sklepu Play:** przed włączeniem ułatwień dostępu trzeba zezwolić na „ograniczone ustawienia”.
  Play Protect może ostrzegać. Ochrona zaawansowana może blokować.
- **Aplikacje bankowe** mogą reagować na samo włączenie usługi ułatwień dostępu, nawet jeśli agent ich nie czyta.
- **Gemma na TPU we własnej aplikacji:** trzeba potwierdzić, z jakim plikiem modelu i backendem działa (w AI Edge Gallery działa).
- **Klucz podpisu APK:** przed trybem nauki potrzebny jest stały klucz. Inaczej aktualizacja wymaga reinstalacji i kasuje dane.
- **Google Tasks:** potrzebny projekt Google Cloud z klientem OAuth (tryb testowy, jeden użytkownik).

## Konfiguracja Gadgetbridge (Etap 1b)

1. **Gadgetbridge → Ustawienia → Opcje programisty → Intent API:** włącz Intent API, synchronizację aktywności i eksport bazy.
   Jeśli tak zostało oznaczone, włącz je też w ustawieniach urządzenia → Ustawienia programisty.
2. **Gadgetbridge → Zarządzanie danymi → Auto export:** ustaw plik eksportu (np. `Download/Gadgetbridge.db`) i włącz auto export.
3. **Agent → sekcja „Zegarek” → „Wskaż plik eksportu Gadgetbridge”:** wskaż ten sam plik.
4. Agent co 15 min (w trybie oszczędzania co godzinę) wysyła `ACTIVITY_SYNC`, potem `TRIGGER_EXPORT`, a po `DATABASE_EXPORT_SUCCESS` importuje nowe próbki.
   Kopia bazy jest usuwana zaraz po imporcie.

## Otoczenie z mikrofonu (Etap 1c)

- **Model:** YAMNet (MediaPipe Audio 1.2.3, w assets bez kompresji). Okna ~1 s; stan zmienia się, gdy ta sama etykieta wygra 3 z 4 ostatnich okien.
- **Etykiety:** rozmowa, TV/radio, pisanie na klawiaturze, kuchnia, muzyka, pojazd/ulica, cisza, chrapanie, telefon (rozmowa telefoniczna), mikrofon zajęty, inne.
  Mapowanie jest w `AmbientListener.toLabel`, testy w `AmbientLabelTest`.
- **Zapis:** do bazy trafiają tylko zmiany stanu (`audio/state`). Dźwięku nie zapisujemy.
- **Usługa:** typ `specialUse|microphone`. Mikrofon można włączyć tylko z otwartej aplikacji.
  Po restarcie wystarczy otworzyć Agenta. W trybie oszczędzania energii nasłuch jest wstrzymany.
- **APK:** tylko arm64. Biblioteki MediaPipe są wyrównane do stron 16 KB.

## Odczyt ekranu (Etap 1d)

- **Usługa:** `ScreenReader` (ułatwienia dostępu). Czyta zdarzenia zmiany okna, zmiany treści i przewijania.
- **Czarna lista:**
  - domyślna: banki, BLIK, menedżery haseł, aplikacje uwierzytelniające;
  - dodatkowa: wybrana przez użytkownika na ekranie Agenta.
  Pola haseł są pomijane zawsze.
- **Zapis:**
  - w bazie tylko minutowe liczniki przewijania per aplikacja (`screen/scroll`);
  - tekst ekranu (do 2000 znaków, ostatnia aplikacja) wyłącznie w pamięci (`ScreenContext`), na potrzeby Etapu 3.
- **Ryzyko:** aplikacje bankowe mogą reagować na samo włączenie usługi ułatwień dostępu.
- **BLOKER (2026-11-29):** Play Protect („rozszerzona ochrona przed oszustwami”) blokuje instalację z przeglądarki,
  komunikatora lub menedżera plików aplikacji z usługą ułatwień dostępu (także z dostępem do powiadomień lub SMS).
  Wyłączenie Play Protect jest u użytkownika niemożliwe, komputera brak.
- **Rozwiązanie (2026-11-29):** instalacja przez **Obtainium** nie jest blokowana. Test zrobiony na osobnym module „Agent Ekran” w wersji 0.1.13.
  Dlatego Agent jest **jedną aplikacją** z odczytem ekranu, instalowaną i aktualizowaną **wyłącznie przez Obtainium**:
  - repozytorium: `https://github.com/Typh0nn/garmin-daily-sync`;
  - z przeglądarki ta wersja się już nie zainstaluje.
- **Wydania:** każdy build tworzy wydanie `v0.1.N` z `agent.apk` (versionName `0.1.N`, po nim Obtainium wykrywa aktualizacje).
  Trzymamy 5 ostatnich wydań.
- **Zapas, gdyby Obtainium zostało zablokowane:** instalacja przez Shizuku (debugowanie bezprzewodowe, bez komputera).

## Gemma w Agencie (Etap 3a)

- **Biblioteki:**
  - `litertlm-android` 0.20.0 i `litert-npu-runtime-google-tensor` 2.4.1 (`libLiteRtDispatch_GoogleTensor.so`);
  - Kotlin 2.4.21, bo LiteRT-LM jest zbudowany Kotlinem 2.4.
- **Model:**
  - plik `gemma-4-E2B-it_Google_Tensor_G5.litertlm` (TPU, ~3,1 GB) z `huggingface.co/litert-community/gemma-4-E2B-it-litert-lm`;
  - użytkownik pobiera go w przeglądarce i wskazuje w Agencie;
  - Agent kopiuje go do `filesDir/models/model.litertlm`, bo LiteRT-LM potrzebuje ścieżki pliku.
- **Backend:** NPU (gdy nazwa pliku zawiera „Tensor”) → GPU → CPU. Użyty backend widać na ekranie.
- **Kryterium:** odpowiedź po polsku na TPU, pierwszy token ≤ ~1,5 s
  (AI Edge Gallery: 773 ms na krótką wiadomość), płynne strumieniowanie.
- **Znane ryzyka z GitHuba:**
  - gemma-4-E4B wywala się na Tensor G5, a E2B działa;
  - starsze wersje LiteRT-LM ładowały bibliotekę Qualcomma zamiast Tensora.
- **Budowanie lokalne:** proxy kontenera nie oddaje części nowych artefaktów Maven Central (404),
  więc kompiluje CI. Gotowe wydanie powstaje tylko po udanym buildzie i testach.

**Wynik 3a (Pixel 10 Pro, 2026-11-29, wersja 0.1.16):**
- TPU (NPU), ładowanie 2,2 s, pierwszy token 489 ms, ~19 tok/s, poprawny polski → **zaliczone**.
- Co trzeba było dodać:
  - `uses-native-library` dla `libedgetpu_*` (jak w AI Edge Gallery);
  - `useLegacyPackaging = true`, bo dispatch jest ładowany po ścieżce z `nativeLibraryDir`.

## Czat z agentem (Etap 3b)

- `ChatActivity`: historia z bazy (`chat`), odpowiedzi Gemmy strumieniowane na bieżąco.
- **Odpowiedź z powiadomienia** („Odpowiedz”):
  `ActionReceiver` → `AgentService.ACTION_ANSWER` → `Assistant.reply` → odpowiedź kolejnym popupem (także na zegarku).
- **`Assistant`:**
  - instrukcja systemowa: rola, zasady, skale stresu i Body Battery;
  - `DayContext`: kalendarz, zegarek, otoczenie, aplikacje, przewijanie;
  - ostatnie 8 wiadomości jako historia.
- **Pamięć modelu:** zwalniany po 10 min bezczynności, ponowne ładowanie trwa ~2 s.

## Twój głos — kto mówi (Etap 4c)

- **Model:** WeSpeaker ResNet34-LM (CC BY 4.0), konwersja LiteRT z `huggingface.co/Fertroll10/cyanbridge-models`.
  Plik `wespeaker_resnet34_lm_2s_int8w.tflite`, 11,6 MB.
  - Pobierany w CI, przypięty do commitu `fb76d9f…`.
  - SHA-256 `56afd341…c4c53a`; inny plik przerywa build.
  - Wejście: 2 s, 16 kHz, float; wyjście: wektor mówcy.
  - Repozytorium konwersji jest świeże (2026-11-19, społeczność) — przypięcie chroni przed podmianą.
- **Nauka (`SpeakerId.enroll`):** 45 s czytania podanego tekstu.
  - Okna 2 s z mową → wektory → średni wzorzec.
  - Próg = średnie podobieństwo − 2 odchylenia, w granicach 0,35–0,75.
  - Zapis: tylko wektor i próg (prefs); nagranie zostaje w pamięci i znika.
- **W rozmowach:** `AmbientListener` trzyma ostatnie 2 s w pamięci.
  - Przy etykiecie „rozmowa” co ~4 s sprawdza mówcę.
  - Co minutę zapisuje `voice/share` = „Ty|inni” (liczby okien).
- **Spotkania:** wiadomość po rozmowie zawiera „Twój udział w mówieniu: ok. X%”.
- **Testy:** czyste funkcje w `VoiceprintMath`, testy w `VoiceprintMathTest`.

## Historia przeglądania (Etap 4b)

- **Dlaczego własna:** historia Chrome jest niedostępna dla innych aplikacji (Android ≥ 6, brak API Chrome).
  Konto Google to chmura bez API, więc nie korzystamy.
- **Odczyt:** `ScreenReader` czyta pasek adresu (`Browse.URL_BARS`: Chrome/Beta/Dev, Brave, Edge, Firefox, Samsung Internet).
  Wymaga `flagReportViewIds`; co najwyżej co 3 s; pomija pasek z fokusem (wpisywanie).
- **Zapis:** `browse/visit` = domena + ścieżka, bez „?…” i „#…” (`Browse.normalize`, testy w `BrowseTest`).
  Czarna lista działa jak dla całej aplikacji.
- **Ograniczenia:** tylko strony faktycznie otwarte od tej wersji; karty incognito nie są wiarygodnie rozpoznawane.
- **Czat:** top 5 domen dziś + 3 ostatnie strony.

## Kamera (Etap 4a)

- **Kiedy:** po odblokowaniu telefonu (`ACTION_USER_PRESENT`) + 3 s, najwyżej co 10 min, jedno zdjęcie przednim aparatem.
  Camera2, JPEG ~640×480, 6 klatek na ustawienie ekspozycji, tylko w pamięci.
- **Opis:** Gemma z modułem obrazu (`visionBackend`: TPU → GPU → CPU) pisze jedno zdanie: miejsce, światło, czynność.
  Bez opisu wyglądu osób. **Zdjęcie nie jest zapisywane**, tylko opis (`camera/summary`).
- **Gdy model nie obsługuje obrazu:** `Llm.visionError` widoczny w sekcji „Kamera”; czat działa dalej bez obrazu.
- **Włączanie:** domyślnie wyłączona — przełącznik + uprawnienie aparatu.
  Typ usługi `camera` nadawany tylko z pierwszego planu, jak mikrofon. Nie działa w trybie oszczędzania energii.
- **Czat** dostaje 4 ostatnie opisy z kamery.
- **Wynik (2026-11-29):** analiza obrazu działa na Pixelu 10 Pro; użytkownik ocenia opisy jako trafne.
- **Z kontekstu dźwięku (2026-12-02):** nowa etykieta otoczenia (rozmowa, TV/radio, kuchnia, muzyka, klawiatura)
  → ok. 1 s odczytu akcelerometru i czujnika światła (`PostureMath`).
  Zdjęcie tylko, gdy telefon nie leży ekranem w dół, nie jest w ruchu i nie jest w ciemności (kieszeń, noc).
  Nie działa w ciszy (Nie przeszkadzać / Pora snu) ani w oszczędzaniu energii. Wspólny limit z odblokowaniem: co 10 min.
  Do bazy trafia powód zdjęcia albo pominięcia (`camera/trigger`, `camera/skipped`).

## Rozmowa głosowa na żywo (Etap 3e)

- **Start:** przycisk 🎤 w czacie (⏹ kończy).
- **Rozpoznawanie mowy:** `SpeechRecognizer.createOnDeviceSpeechRecognizer`, pl-PL, wyłącznie na urządzeniu.
  Brak polskiego modelu → `triggerModelDownload`.
- **Odpowiedź:** Gemma; `TextToSpeech` pl-PL czyta zdanie po zdaniu w trakcie generowania.
- **Po odpowiedzi** agent znów słucha; cisza / brak rozpoznania kończy rozmowę.
- **Na czas rozmowy** nasłuch otoczenia jest wstrzymany (`AgentService.setAmbientPaused`), żeby rozmowa z agentem nie liczyła się jako spotkanie.
- **Głos** agenta słychać tylko w tym trybie (zasada 4).

## Miejsca (Etap 1d, cz. 2)

- **Użytkownik pracuje z domu** → śledzimy tylko **dom** (2026-11-29).
  Pracę rozpoznajemy z kalendarza, dźwięku klawiatury i opisów ekranu, nie z miejsca.
- **Rozpoznawanie** co 15 min (oszczędzanie energii: co 60 min): jedna lokalizacja (dostawca fused) + nazwa sieci Wi-Fi → etykieta:
  - Wi-Fi domu albo ≤150 m od niego → `dom`,
  - ruch >2 m/s → `w drodze`,
  - w pozostałych przypadkach → `poza domem`.

  Logika w `PlaceLogic`, testy w `PlaceLogicTest`.
- **Zapis:** tylko zmiana etykiety (`place/state`); współrzędnych nie zapisujemy, poza punktem domu wskazanym przez użytkownika.
- **Uprawnienia:** lokalizacja dokładna + „Zezwalaj zawsze” (Android wymaga tego dla Wi-Fi i lokalizacji w tle).
- **Użycie:** czat, profil dnia (godziny w domu, w drodze i poza domem), scenariusz spotkania.
- **Mikrofon:** 2026-11-29 użytkownik potwierdził wariant B (bez transkrypcji); notatki ze spotkań na żądanie — nie.

## Profil dnia (Etap 2)

- **Nauka:** dni liczone od pierwszego uruchomienia; dni 1–10 to tylko obserwacja (wyjątek: scenariusz spotkania).
- **Codziennie po 4:00** (i przyciskiem „Odśwież”) `Profile.update` robi skróty 7 ostatnich dni:
  - sen (okno faz snu 18:00–14:00, wynik),
  - stres w porach dnia, kroki,
  - telefon (suma, top 3, ostatnie użycie po 22:00),
  - rozmowy ≥5 min,
  - opisy ekranu.

  Gemma na tej podstawie pisze profil (maks. 120 słów, sekcje Sen / Poranek / Praca i spotkania / Telefon / Stres / Wieczór / Do obserwacji).
- **Wersje:** `profile/auto` (agent) i `profile/user` (poprawka użytkownika, ważniejsza przy kolejnej aktualizacji); historia zostaje w bazie.
- **Czat** dostaje profil w kontekście.
- **Reguły (2026-12-02):** po 10. dniu agent sam proponuje reguły (popup + sekcja „Reguły”); wcześniej przyciskiem.
  Trzy typy o stałej logice, parametry policzone z danych:
  - **Wyciszenie przed snem:** mediana zasypiania z zegarka (min. 3 noce) minus 45 min.
    Jedno przypomnienie na wieczór, gdy używasz odblokowanego telefonu.
  - **Przewijanie:** ≥ 60% minut z ostatnich 20 min przewijania jednej aplikacji → przypomnienie, najwyżej co 45 min.
  - **Przerwa przy stresie:** próg = Twoje 20% najwyższych wartości (51–76), podnoszony o 5,
    aż takich sytuacji będzie najwyżej ~2 dziennie. 20 min, najwyżej co 90 min.
    Nie działa, gdy dane z zegarka mają ponad 30 min.

  Użytkownik może regułę zatwierdzić, zmienić jej próg, odrzucić, a później wyłączyć lub włączyć.
  Działa tylko zatwierdzona. W ciszy i w trakcie rozmów reguły milczą (bez odkładania na później).
  Zatwierdzone reguły trafiają do kontekstu czatu. Historia zmian i wyzwoleń: `rule/*` w bazie.

## Opisy ekranu (Etap 3d)

- **`ScreenSummarizer`:** Gemma zamienia bieżący tekst ekranu (tylko w pamięci) w jedno zdanie „czym zajmuje się użytkownik”.
  - Najwyżej co 5 min na aplikację, od razu po zmianie aplikacji.
  - Nie działa w trybie oszczędzania energii.
  - Aplikacje z czarnej listy nie są w ogóle czytane.
- **Zapis:** `screen/summary` = „pakiet|opis”; surowego tekstu nie zapisujemy.
- **Czat:** dostaje 8 ostatnich opisów z dzisiaj.
  Zmiana po pytaniu użytkownika „o czym pisałem z Claude?” — agent widział tylko czas w aplikacjach.

## Raporty dla Claude

Służą do ulepszania aplikacji. Agent wysyła raport tylko na prośbę Claude, nigdy samoczynnie.

- **Skrzynka:** prywatne repo użytkownika (osobne od tego, publicznego).
  Token fine-grained ma dostęp tylko do niego (Contents: read/write), nie do kodu aplikacji.
  Repo i token wpisuje się w sekcji „Raporty dla Claude” na ekranie głównym.
- **Prośba:** Claude zapisuje w skrzynce `request.json`, np.
  `{"id": "r20261202-1", "days": 7, "scope": ["diag", "summary", "chat"]}`.
  - `id`: tylko litery, cyfry, `-` i `_`; nowa prośba = nowe id.
  - `days`: 1–30 (domyślnie 7).
  - `scope`: pusty = cały dozwolony zakres.
- **Odpowiedź:**
  - Agent, gdy jest włączony, sprawdza skrzynkę co 30 min (nie w trybie oszczędzania energii) albo przyciskiem „Sprawdź prośbę teraz”.
  - Na nową prośbę sam zapisuje `reports/<id>.json` i zostawia w czacie wpis „📤 Wysłałem raport…”.
  - Raport nie usuwa niczego z telefonu.
- **Zawartość (twardy limit w `ReportRules.ALLOWED`):**
  - `diag`: wersja, uprawnienia i przełączniki, model i backend, status Gadgetbridge,
    liczba zdarzeń per dzień, źródło i rodzaj (bez treści), błędy (do 200).
    Do diagnozy importu z zegarka dochodzą:
    - świeżość danych z zegarka (czas ostatniej próbki per rodzaj),
    - stan pliku eksportu,
    - oś czasu bez treści: synchronizacja, start/stop agenta, przerwy w pętli (`system/gap`),
      cisza, oszczędzanie energii, mikrofon, reguły, kamera.
  - `summary`: na każdy dzień:
    - skrót dnia (sen, stres w porach dnia, kroki, telefon, rozmowy; **bez** miejsc i opisów ekranu),
    - przewijanie per aplikacja,
    - minuty etykiet otoczenia,
    - rozmowy ≥5 min ze stresem (bez tytułów z kalendarza).

    Do tego profil dnia (wersja agenta i użytkownika).
  - `chat`: rozmowy z czatu agenta.
  - **Nigdy:** treść i opisy ekranu, historia przeglądania, opisy z kamery.
- **Dane przy aktualizacji:**
  - Baza `agent.db` zostaje: ten sam klucz podpisu, a zmiany schematu tylko dodają tabele lub kolumny, nigdy DROP.
  - Dane usuwa tylko odinstalowanie (kopia zapasowa Androida jest wyłączona).

## Scenariusz spotkania (Etap 3c)

- **Spotkanie** = rozmowa z mikrofonu (`rozmowa`/`telefon`) ≥ 5 min.
  - Przerwy ≤ 3 min łączymy w jedną rozmowę; koniec to 3 min bez rozmowy (`Episodes.find`, testy w `EpisodesTest`).
  - Sam kalendarz to za mało (bloki typu „Bufor”), ale z niego bierzemy tytuł.
- **Po końcu rozmowy:**
  1. synchronizacja zegarka i czekanie na import (≤ 4 min);
  2. stres w trakcie: średnia, szczyt, minuty ≥76, porównanie z normą (średnia z 7 dni poza rozmową);
  3. Gemma pisze 2–3 zdania: obserwacja z liczbami, jeden krok dopasowany do czasu do następnego punktu w kalendarzu, „Jak poszło?”.
- **Kanał:** podwyższony stres (≥5 min ≥76, średnia ≥50 albo norma +10) → popup (także na zegarku); spokojna rozmowa → tylko czat.
- **W trakcie rozmowy** powiadomienia agenta czekają (`MeetingWatcher.active`).
- **Zapis:** `episode/talk` = przedział|tytuł|śr|maks|min wysokiego|próbki; widoczne w sekcji „Rozmowy i spotkania dziś”.
- **Wymaga** włączonego mikrofonu (w trybie oszczędzania energii nasłuch jest wstrzymany, więc spotkań nie wykrywa).

## Notatki techniczne: baza Gadgetbridge (schemat 163)

Tabele greenDAO (nazwy kolumn w UPPER_SNAKE), wspólne kolumny: `TIMESTAMP`, `DEVICE_ID`, `USER_ID`.

- `GARMIN_ACTIVITY_SAMPLE` — `TIMESTAMP` w **sekundach**; `HEART_RATE`, `STEPS`, `RAW_INTENSITY`, `RAW_KIND`, `DISTANCE_CM`, `ACTIVE_CALORIES`
- `GARMIN_STRESS_SAMPLE` — `TIMESTAMP` w ms; `STRESS`
- `GARMIN_BODY_ENERGY_SAMPLE` — `TIMESTAMP` w ms; `ENERGY` (Body Battery)
- `GARMIN_SLEEP_STAGE_SAMPLE` — ms; `STAGE`
- `GARMIN_SLEEP_STATS_SAMPLE` — ms; `SLEEP_SCORE` i składowe
- `GARMIN_HRV_SUMMARY_SAMPLE` — ms; `WEEKLY_AVERAGE`, `LAST_NIGHT_AVERAGE`, `STATUS_NUM`
- `GARMIN_HRV_VALUE_SAMPLE` — ms; `VALUE`
- `GARMIN_SPO2_SAMPLE` — ms; `SPO2`
- `GARMIN_RESPIRATORY_RATE_SAMPLE` — ms; `RESPIRATORY_RATE`
- `GARMIN_HEART_RATE_RESTING_SAMPLE` — ms; `HEART_RATE`
- `DEVICE` — `_id`, `NAME`, `IDENTIFIER` (MAC)

Źródło: `GBDaoGenerator.java` w repo Gadgetbridge (Codeberg). Schemat się zmienia, więc odczyt musi tolerować brak tabel i kolumn.

## Decyzje późniejsze

- **Jedzenie: niski priorytet.** Wykrywanie wyłącznie pasywne, robione na końcu.
- **Zdjęcia:** nie zapisujemy, tylko opis.
- **Lokalizacja w tle i Wi-Fi z pracy:** dozwolone. Pomagają wykrywać pracę i spotkania.
- **Gemma 4 E2B na TPU:** ok. 773 ms na krótką wiadomość w AI Edge Gallery. To wystarcza do czatu i rozmowy na żywo; w aplikacji zmierzymy to sami.
- **APK na GitHubie:** wydanie `agent-latest`, stały link do pobrania.
  - Workflow uruchamia się tylko po pushu właściciela albo ręcznie. Nie reaguje na PR-y ani forki.
  - Android przyjmie aktualizację tylko z tym samym kluczem podpisu.
  - Przyszła samoaktualizacja: tylko z tego repo i zawsze z potwierdzeniem użytkownika.
- **Budowanie lokalne:** licencja Android SDK zaakceptowana przez użytkownika. Nie dotyczy telefonu ani gwarancji.

## Otwarte kwestie

- System operacyjny komputera: nieznany (potrzebny dopiero do ActivityWatch).
- Import z zegarka: użytkownik podejrzewa, że nie działa regularnie (2026-12-02).
  Do sprawdzenia na pierwszym raporcie (`diag.timeline`, `watch_latest`, `gb_export`, `system/gap`).
  Hipotezy:
  - pętla agenta staje w głębokim śnie telefonu,
  - import pomijany, bo plik eksportu nie zmienia daty,
  - Gadgetbridge nie odpowiada na prośby o synchronizację.
- Kolejność do końca: komputer i metatracker (do ustalenia), jedzenie; **Google Tasks na samym końcu** —
  przed tym krokiem pauza i instrukcja dla użytkownika (projekt Google Cloud, klient OAuth).
