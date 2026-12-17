# Telephony Identifiers & Modem Mapping — Read-only Audit

> **Historical device audit (2026-12-14):** runtime observations below belong to the Galaxy A16 and Android build tested on that date, and the source review refers to `feature/router-engine-readonly`. They are not a fresh test of current `main` or a claim that privileged identifiers are now available. The current RouterCore inventory boundary is summarized in [the main audit](AUDIT.md#13-weryfikacja-implementacji-na-main--2026-12-18); device-specific access must be re-tested before changing permissions or making mapping claims.

> Status: wstępny audyt dokumentacji Android 17 / API 37 i manifestu HomeDroid. To nie jest jeszcze wynik testu runtime na Galaxy A16. Nie dodano żadnego kodu ani nowych uprawnień.

## Cel

Ustalić rzeczywistą dostępność danych identyfikacyjnych modemów, kart SIM/UICC i subskrypcji. Router ma prezentować pełne dane, jeśli system legalnie je udostępnia, ale każde pole musi mieć rozpoznane źródło, wymagane uprawnienia i zachowanie przy braku dostępu.

## Stan manifestu HomeDroid

Na branchu `feature/router-engine-readonly`, w `app/src/main/AndroidManifest.xml`, obecnie zadeklarowano:
- `READ_PHONE_STATE`
- `READ_BASIC_PHONE_STATE`

Nie są obecnie zadeklarowane:
- `READ_PHONE_NUMBERS`
- `USE_ICC_AUTH_WITH_DEVICE_IDENTIFIER`
- `READ_PRIVILEGED_PHONE_STATE`

Nie dodawać ich automatycznie. Część jest uprawnieniem uprzywilejowanym, a część może wymagać osobnej decyzji produktowej i runtime permission flow.

## Wstępna macierz publicznych API

### IMEI / MEID

- API: `TelephonyManager.getImei()`, `getImei(slotIndex)`, `getMeid()`.
- Od Android 10 identyfikatory trwałe podlegają ograniczeniom.
- Dostęp jest możliwy m.in. dla aplikacji uprzywilejowanej/systemowej, Device Owner, określonych Profile Owner, aplikacji z carrier privileges, default SMS role lub z odpowiednim `USE_ICC_AUTH_WITH_DEVICE_IDENTIFIER` — zależnie od konkretnej metody i wersji.
- Zwykła aplikacja targetująca nowoczesny SDK nie uzyskuje IMEI tylko przez `READ_PHONE_STATE`; brak dostępu może skutkować `SecurityException`.
- `getImei(slotIndex)` wiąże IMEI z indeksem slotu, ale nie wolno utożsamiać tego automatycznie z fizycznym slotem SIM bez potwierdzonego mapowania.

### IMSI

- API: `TelephonyManager.getSubscriberId()` lub wariant dla konkretnej subskrypcji.
- Od Android 10 dostęp ograniczony do uprzywilejowanych/systemowych i określonych wyjątków (m.in. Device/Profile Owner, carrier privileges, default SMS role, odpowiednie uprawnienie ICC/device identifier).
- `READ_PHONE_STATE` samo nie wystarcza dla zwykłej aplikacji targetującej API 29+.
- Traktować IMSI jako pole opcjonalne z jawnie raportowanym statusem dostępu.

### ICCID

- API: `SubscriptionInfo.getIccId()`; dla historii subskrypcji również `SubscriptionManager.getAllSubscriptionInfoList()` (API 34+).
- Od poprawki bezpieczeństwa Android 10 z 2021-04-05 ICCID jest zwracany, gdy aplikacja ma `READ_PRIVILEGED_PHONE_STATE`, carrier privileges albo jest Device Owner/Profile Owner z `READ_PHONE_STATE` (dokumentacja zaznacza ograniczenia/deprecację ścieżki Profile Owner).
- `getAllSubscriptionInfoList()` wymaga `READ_PHONE_STATE` lub carrier privileges, ale bez `USE_ICC_AUTH_WITH_DEVICE_IDENTIFIER` pole ICCID może zostać wyczyszczone.
- Nie zakładać, że dostęp do listy rekordów oznacza dostęp do ICCID.

### Numer telefonu (MSISDN)

- API: `SubscriptionManager.getPhoneNumber(subscriptionId)` (API 33+), albo wariant ze źródłem.
- Wymaga `READ_PHONE_NUMBERS`, `READ_PRIVILEGED_PHONE_STATE` lub carrier privileges.
- Zwrócona wartość może być pusta; Android nie gwarantuje poprawności ani formatu. Źródła mogą obejmować carrier, UICC, TS43 i IMS.
- Nie używać numeru jako pewnego identyfikatora karty ani do uwierzytelniania.

### Operator / MCC / MNC / subskrypcja

- Aktywne rekordy: `SubscriptionManager.getActiveSubscriptionInfoList()`; wymaga `READ_PHONE_STATE` lub carrier privileges.
- Rekordy obecne i historyczne: `getAllSubscriptionInfoList()` (API 34+), z ograniczeniami widoczności i pól wrażliwych.
- `SubscriptionInfo` udostępnia m.in. nazwę operatora, indeks slotu, identyfikator subskrypcji i metadane. Dostępność poszczególnych pól trzeba weryfikować niezależnie.
- Numer subskrypcji nie jest stabilnym identyfikatorem fizycznej karty i nie powinien samodzielnie stanowić klucza SIM History.

### UICC / eUICC / card ID / port

- `TelephonyManager.getUiccCardsInfo()` zwraca karty, które system udostępnia; lista kart nie musi enumerować pustych fizycznych slotów.
- Zakres pól `UiccCardInfo` zależy od uprawnień.
- Card ID jest identyfikatorem karty w obrębie urządzenia, ale nie jest tym samym co ICCID ani fizyczny slot.
- Mapowanie slot ↔ port ↔ modem ↔ subscription musi być osobnym, jawnie potwierdzanym wynikiem audytu.
- Nie opierać uniwersalnej enumeracji slotów na vendor properties.

## Aktualne wnioski dla HomeDroid

Na podstawie manifestu:
- Odczyt podstawowych danych telephony i aktywnych subskrypcji jest już częścią obecnej architektury.
- Pełny numer telefonu nie jest obecnie zagwarantowany, bo manifest nie deklaruje `READ_PHONE_NUMBERS`.
- ICCID nie jest obecnie zagwarantowany; samo `READ_PHONE_STATE` nie wystarczy w zwykłej aplikacji.
- IMEI i IMSI nie są obecnie zagwarantowane; nie należy zakładać, że da się je odczytać z uprawnieniami obecnie zadeklarowanymi.
- Nie dodawać na tym etapie nowych permissions ani próbować omijać ograniczeń systemu.

## Wyniki runtime — Galaxy A16 (14.12.2026)

Odczyt ADB z pakietu `dev.homedroid`:

| Kontrola | Wynik |
|---|---|
| `READ_PHONE_STATE` | zadeklarowane i przyznane |
| `READ_BASIC_PHONE_STATE` | zadeklarowane i przyznane |
| `READ_PHONE_NUMBERS` | brak deklaracji w zainstalowanym pakiecie |
| `USE_ICC_AUTH_WITH_DEVICE_IDENTIFIER` | brak deklaracji w zainstalowanym pakiecie |
| `READ_PRIVILEGED_PHONE_STATE` | brak deklaracji w zainstalowanym pakiecie |
| Rola default SMS | `com.samsung.android.messaging`; HomeDroid jej nie posiada |
| Device Owner | brak wpisów / nie jest Device Owner |
| Profile Owner | brak wpisów w wyniku `dpm list-owners`; nie wykazano Profile Owner |
| Ścieżka APK | `/data/app/...`; zwykła instalacja użytkownika, nie lokalizacja systemowej aplikacji |

Wnioski:
- HomeDroid ma przyznany podstawowy dostęp do stanu telefonu i podstawowych metadanych UICC.
- Nie ma aktualnie ścieżki dostępu wynikającej z roli default SMS, Device Owner ani instalacji systemowej.
- Nie zadeklarowano uprawnień związanych z numerem telefonu ani ICC/device identifiers.
- Wynik nie rozstrzyga jeszcze carrier privileges. Należy sprawdzić je przez API `TelephonyManager.hasCarrierPrivileges()` dla odpowiednich instancji/subskrypcji; nie wyciągać wniosku z samego statusu aplikacji.
- Sama obecność `READ_PHONE_STATE` i `READ_BASIC_PHONE_STATE` nie potwierdza dostępu do IMEI, IMSI ani pełnego ICCID.

## Wyniki inspekcji reguł UICC — Galaxy A16 (14.12.2026)

Read-only wynik filtrowania `dumpsys isub` i `dumpsys phone`:

- Aktywna subskrypcja Play (slot 0 / SIM 1): pola `nativeAccessRules` i `carrierConfigAccessRules` są puste w widocznym rekordzie.
- Historyczna subskrypcja T-Mobile (bez przypisanego slotu, `simSlotIndex=-1`): oba pola zawierają zakodowane reguły UICC.
- W `dumpsys phone` nie znaleziono dodatkowych czytelnych wpisów potwierdzających uprawnienia carrier dla HomeDroid.

Interpretacja:
- Reguły historycznej karty T-Mobile nie są dowodem uprawnień dla aktywnej karty Play ani dla aktualnej instancji subskrypcji.
- Puste pola reguł Play w tym zrzucie nie stanowią samodzielnego, ostatecznego dowodu braku Carrier Privileges.
- Nie ujawniać ani nie kopiować do dokumentacji surowych ICCID/IMSI/MSISDN ani zakodowanych skrótów/certyfikatów reguł UICC.
- Rozstrzygający test aplikacyjny: `TelephonyManager.hasCarrierPrivileges()` dla domyślnej instancji oraz instancji utworzonych dla aktywnych subskrypcji; zapisać wyłącznie wynik logiczny/status, bez identyfikatorów.

## Następny test runtime — Galaxy A16

Wykonać wyłącznie odczyt stanu uprawnień i ról aplikacji. Nie wyświetlać ani nie kopiować wartości IMEI/ICCID/IMSI/numeru telefonu do logów.

Sprawdzić:
1. czy `READ_PHONE_STATE` jest przyznane;
2. czy `READ_BASIC_PHONE_STATE` jest przyznane;
3. czy aplikacja jest Device Owner/Profile Owner/system app;
4. czy aplikacja ma carrier privileges dla aktywnej subskrypcji;
5. czy HomeDroid jest default SMS role holder (tylko odczyt roli).

Następnie przygotować kontrolowany test API, który raportuje wyłącznie `AVAILABLE`, `EMPTY`, `SECURITY_EXCEPTION`, `UNSUPPORTED` lub `ERROR`, bez wypisywania samych identyfikatorów.

## Źródła Android

- TelephonyManager: https://developer.android.com/reference/android/telephony/TelephonyManager
- SubscriptionManager: https://developer.android.com/reference/android/telephony/SubscriptionManager
- SubscriptionInfo: https://developer.android.com/reference/android/telephony/SubscriptionInfo
- Android device identifiers: https://source.android.com/docs/core/connect/device-identifiers
- Android 17 platform source: https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-release/telephony/java/android/telephony/TelephonyManager.java

## Kolejność

1. Odczytać przyznane uprawnienia/role HomeDroid na Galaxy A16.
2. Przetestować API bez ujawniania wartości identyfikatorów.
3. Dla każdej właściwości oznaczyć: dostępne, puste, zablokowane, nieobsługiwane lub nieznane.
4. Dopiero po macierzy wyników ustalić, czy i jakie dodatkowe uprawnienia/role mają sens.
5. Oddzielnie przeprowadzić audyt zarządzania SIM/eSIM — odczyt identyfikatorów nie oznacza prawa do zmiany profilu, PIN, preferencji czy aktywacji.


### Doprecyzowanie inspekcji reguł UICC — 14.12.2026

Pełniejszy wynik filtrowania `dumpsys isub` ujawnił:
- Aktywna karta Play (subskrypcja w fizycznym slocie 0, port 0) ma puste `nativeAccessRules` i `carrierConfigAccessRules` w raporcie.
- Historyczny rekord T-Mobile (`simSlotIndex=-1`, `portIndex=-1`) ma puste `nativeAccessRules`, ale niepuste `carrierConfigAccessRules`. Są to zakodowane reguły/certyfikaty; nie kopiować ich treści do dokumentacji ani logów.
- `dumpsys phone` pokazał tylko ogólny wpis `CarrierIdentifier` bez danych pozwalających przypisać przywileje do HomeDroid.

Interpretacja pozostaje ograniczona: reguły T-Mobile nie potwierdzają uprawnień dla aktywnej karty Play ani dla HomeDroid. Puste pola Play w `dumpsys` nie są ostatecznym dowodem braku Carrier Privileges. Nie ustalono jeszcze wyniku `TelephonyManager.hasCarrierPrivileges()`.

Następny test aplikacyjny powinien sprawdzić `hasCarrierPrivileges()`:
- na domyślnym `TelephonyManager`;
- na instancjach `TelephonyManager.createForSubscriptionId(subscriptionId)` dla każdej dostępnej aktywnej subskrypcji.

Raportować wyłącznie `true/false` lub status błędu, bez numerów subskrypcji, ICCID, IMSI, IMEI, MSISDN ani danych reguł UICC. Test ma być read-only i nie wymaga dodawania nowych uprawnień.


## Wyniki diagnostyki aplikacyjnej — Galaxy A16 / Android 17 (14.12.2026)

Dodano read-only endpoint `GET /api/router/v1/diagnostics/telephony`. Diagnostyka sprawdza wartości identyfikatorów lokalnie, zwraca wyłącznie statusy i nie emituje samych identyfikatorów.

Wynik z urządzenia:

| Pole | Wynik |
|---|---|
| Android API | 37 |
| `READ_PHONE_STATE` | `true` |
| `READ_BASIC_PHONE_STATE` | `true` |
| `READ_PHONE_NUMBERS` | `false` |
| Telephony service | `AVAILABLE` |
| Default carrier privileges | `NOT_GRANTED` |
| Active subscriptions query | `AVAILABLE` |
| Active subscription count | 1 |
| Bieżący slot subskrypcji | 0 (SIM 1) |
| Carrier privileges dla aktywnej subskrypcji | `NOT_GRANTED` |
| IMEI | `SECURITY_EXCEPTION` |
| IMSI | `SECURITY_EXCEPTION` |
| ICCID | `EMPTY` |
| Phone number | `SECURITY_EXCEPTION` |

Wartość `EMPTY` oznacza wyłącznie pustą wartość zwróconą przez użyte API. Nie dowodzi fizycznego braku identyfikatora ani nie rozstrzyga, czy system ukrył go z przyczyn bezpieczeństwa.

## Porównanie z interfejsem systemowym Samsung — Galaxy A16 (14.12.2026)

Użytkownik sprawdził dane bezpośrednio na telefonie:

- Ekran `Telefon — informacje` udostępnia pozycje IMEI, adres IP, adresy MAC Wi-Fi/Bluetooth/Ethernet, numer seryjny, czas aktywacji i stan oficjalny.
- Kod systemowy `*#06#` wyświetlił dwa wpisy IMEI oraz numer seryjny (SN). Wartości nie zostały przepisane do dokumentacji.
- Ekran stanu karty SIM pokazał operatora PLAY, stan usługi działający, siłę sygnału `-111 dBm`, typ sieci głosowej LTE, typ sieci danych LTE oraz roaming wyłączony.
- Na ekranie stanu karty SIM nie było dalszych pól ICCID ani numeru telefonu.
- IMSI nie został znaleziony w standardowym interfejsie ustawień.

Interpretacja:
- Interfejs systemowy Samsunga prezentuje dwa IMEI, podczas gdy zwykła aplikacja HomeDroid otrzymuje `SECURITY_EXCEPTION` przez testowane publiczne API.
- Jest to potwierdzenie różnicy między informacjami prezentowanymi przez uprzywilejowany komponent systemowy a dostępem przyznanym zwykłej aplikacji. Nie oznacza, że HomeDroid może legalnie odczytać te same wartości przez inne publiczne API.
- Dwa IMEI nie mogą być automatycznie przypisywane do `rmnet0` i `rmnet1`. Mapowanie IMEI ↔ modem ↔ slot/port SIM wymaga osobnego, wiarygodnego źródła.
- Wynik `ICCID=EMPTY` w HomeDroid pozostaje nierozstrzygający; brak ICCID na ekranie stanu karty SIM również nie dowodzi, że karta nie ma ICCID.

## Zaktualizowany wniosek i dalsza kolejność

1. Runtime baseline dla obecnych uprawnień i carrier privileges został zebrany.
2. Nie dodawać `READ_PHONE_NUMBERS` ani innych uprawnień automatycznie. Ewentualny test `READ_PHONE_NUMBERS` powinien być osobną, świadomą decyzją i nie może zakładać, że przyznanie permission zapewni dostęp.
3. Nie zmieniać obecnie `RouterCore` ani nie próbować obchodzić ograniczeń identyfikatorów.
4. Zachować statusy dostępności w diagnostyce; nie logować ani nie zapisywać rzeczywistych IMEI, IMSI, ICCID, MSISDN ani SN.
5. Następny obszar audytu może dotyczyć mapowania fizycznych slotów SIM ↔ portów UICC ↔ modemów ↔ subskrypcji, bez utożsamiania ich z nazwami interfejsów `rmnet*`.
