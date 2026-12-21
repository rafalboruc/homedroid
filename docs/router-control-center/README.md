# HomeDroid Router — centrum dowodzenia siecią

> Status: docelowa architektura i UX, nie opis kompletnego Router Engine. Na `main` istnieje już pierwszy read-only etap `RouterCore` / `RouterInterfaceManager`; nie oznacza to jeszcze routingu, NAT, failover ani sterowania firewall. Aktualny, ograniczony stan implementacji i jego ograniczenia opisuje [sekcja 13 audytu](AUDIT.md#13-weryfikacja-implementacji-na-main--2026-12-18).

> Profil bez ROOT i jawna macierz dostępności funkcji: [NO-ROOT-BASELINE.md](NO-ROOT-BASELINE.md).

## Cel produktu

**HomeDroid Router to system zarządzania siecią telefonu z profesjonalnym panelem WWW oraz bezpośrednim panelem w aplikacji Android.**

Telefon z HomeDroid jest jednocześnie:
- hostem uruchamiającym własne aplikacje i usługi;
- potencjalną bramą Internetu dla innych urządzeń;
- platformą wykonawczą dla routingu, NAT, DNS, firewalla i monitoringu — w zakresie rzeczywiście dostępnym na danym urządzeniu.

Komputer z przeglądarką ma być głównym, wygodnym stanowiskiem administracyjnym. Aplikacja Android zachowuje własny dostęp do Routera: do konfiguracji, podglądu, szybkich operacji i obsługi alertów. Żaden z interfejsów nie jest atrapą ani osobnym systemem.

## Dwa interfejsy, jeden silnik

- **Router Engine / RouterCore** — wspólny model stanu, polityk, zdarzeń i operacji.
- **Router API** — kontrolowany kontrakt pomiędzy silnikiem a klientami UI.
- **Web Control Center** — pełny panel administracyjny dla komputera; responsywny również na mniejszych ekranach.
- **Android Control** — wejście bezpośrednio z aplikacji HomeDroid, z dostępem do tych samych danych i dozwolonych operacji.
- **Event & Notification Service** — wspólny strumień zdarzeń, historia, priorytety i powiadomienia Androida oraz alerty w WWW.

Nie implementujemy logiki routingu osobno w WWW i Androidzie. Klient UI wysyła intencję przez API; Router Engine sprawdza uprawnienia, capabilities, waliduje zmianę, wykonuje ją przez odpowiedni adapter i zwraca rzeczywisty wynik.

## Model topologii: trzy strefy

- **HOST** — sam Android i aplikacje uruchomione na telefonie.
- **UPLINK / WAN** — źródła dostępu do sieci: modem komórkowy (np. rmnet*), Wi-Fi jako klient, USB upstream, VPN i inne wykryte źródła.
- **DOWNLINK / LAN** — interfejsy, którym telefon udostępnia łączność: Wi-Fi hotspot/AP, USB tethering do klientów, Ethernet i inne wspierane interfejsy.

Nazwy interfejsów są dynamiczne. `rmnet1`, `rmnet2`, `wlan0`, `rndis0` i `tun0` są przykładami, nie identyfikatorami do zakodowania na stałe.

Nie utożsamiamy:
1. fizycznego źródła (SIM/modem/Wi-Fi/USB),
2. logicznego `Network` Androida,
3. linuksowego interfejsu `netdev`.

To powiązane, ale różne obiekty.

## Docelowe obszary centrum dowodzenia

1. **Przegląd** — stan HOST/WAN/LAN, aktywny uplink, transfery, alerty i kondycja usług.
2. **Interfejsy** — wykryte źródła, role, adresy, MTU, capabilities i poziom dostępu.
3. **WAN / Uplink** — źródła Internetu, priorytety, dostępność, wybór i failover, jeśli adapter systemowy to obsługuje.
4. **LAN / Klienci** — udostępniane interfejsy, widoczne urządzenia, adresacja i stan klientów.
5. **Routing** — tablice i reguły tras, routing między strefami, NAT i forwarding; kontrolki tylko dla operacji faktycznie dostępnych.
6. **Firewall** — osobne polityki HOST INPUT/OUTPUT oraz FORWARD między strefami, IPv4/IPv6, reguły i log zdarzeń.
7. **DNS** — konfiguracja resolvera, AdGuard, statystyki i weryfikacja, kto rzeczywiście korzysta z usługi.
8. **Połączenia** — kto z kim, kiedy, protokół, interfejs, kierunek, źródło danych i widoczny transfer.
9. **Zdarzenia** — historia zmian i incydentów, filtrowanie, priorytety, potwierdzanie i szczegóły.
10. **System** — stan Router Engine, adapterów, root/system access, błędy, kopie konfiguracji i diagnostyka.

## Przepływy i polityka bezpieczeństwa

Panel powinien osobno modelować:
- HOST → WAN
- LAN → WAN
- LAN ↔ LAN
- WAN → HOST
- WAN → LAN

Punkt wyjścia polityki: **DEFAULT DENY dla niezamówionego ruchu przychodzącego i forwarding’u**, jawne wyjątki oraz kontrolowane dopuszczanie ruchu ESTABLISHED/RELATED. Ruch wychodzący HOST i LAN wymaga osobnych polityk.

Każda reguła powinna mieć kierunek, strefę/interfejs, źródło i cel, protokół/port (jeśli dostępne), decyzję, właściciela, powód, zakres obowiązywania i informację o poziomie egzekwowania. Nie wolno przedstawiać reguły aplikacyjnej dla dashboardu/Caddy jako systemowego firewalla pakietowego.

## Root jako docelowe środowisko

Docelowym wariantem pełnej kontroli jest telefon z rootem lub odpowiednią integracją systemową. Architektura ma jednak zachować czytelny tryb ograniczony dla zwykłej instalacji HomeDroid.

Każda funkcja i adapter deklaruje poziom:
- **OBSERVE** — odczyt stanu/statystyk.
- **APP API** — operacja dostępna przez publiczne API Androida.
- **SPECIAL ACCESS** — wymaga zgody użytkownika, VPNService lub specjalnej roli.
- **ROOT / SYSTEM** — wymaga roota, uprawnień systemowych lub integracji ROM/OEM.
- **UNAVAILABLE** — urządzenie/Android nie udostępnia funkcji.

Root nie oznacza bezwarunkowego wykonywania poleceń. Trzeba uwzględnić Android `netd`, Tethering, SELinux i reguły zarządzane przez system. Adapter ma wykrywać środowisko, wykonywać tylko jawnie obsługiwane operacje, sprawdzać rezultat i zapewniać bezpieczne odtworzenie konfiguracji. Nie może bezmyślnie nadpisywać systemowych tabel ani reguł.

## Zdarzenia i powiadomienia

Jedno źródło zdarzeń dla WWW i Androida. Przykładowe klasy:
- uplink utracony/przywrócony, zmiana aktywnej trasy lub failover;
- nowe albo znikające urządzenie LAN;
- odrzucone połączenie, naruszenie polityki lub nietypowy ruch;
- zmiana konfiguracji, reguły firewalla, DNS lub routingu;
- awaria Router Engine, adaptera, DNS, DHCP lub innej usługi;
- utrata dostępu root/system albo zmiana capabilities.

Zdarzenie powinno zawierać stabilny identyfikator, czas, kategorię, poziom ważności, źródło, dotknięty interfejs/strefę, opis, decyzję, dane diagnostyczne i status obsługi. Powiadomienia muszą respektować priorytety i preferencje użytkownika; kliknięcie prowadzi bezpośrednio do szczegółów zdarzenia. Historia zdarzeń pozostaje dostępna w WWW i aplikacji, nawet gdy powiadomienie systemowe zostało pominięte.

## Architektura modułów

- **RouterCore / Control Plane** — wspólny model stref, interfejsów, capabilities, polityk, zdarzeń i operacji.
- **Interface Manager** — agreguje ConnectivityManager, NetworkInterface, Device i NetworkTools.
- **Network Controller** — aktywny uplink, priorytety, trasy i failover przez adaptery.
- **Routing / NAT Adapter** — kontrola routingu, NAT i forwarding w środowisku ROOT/SYSTEM.
- **Security Controller** — integruje obecny Firewall dla dashboard/Caddy; osobne adaptery dla host VPN i system firewall.
- **Live Monitor** — wykorzystuje Metrics, proxy counters, NetworkDiscovery i dodatkowe źródła per-UID/flow, z jawnym zakresem widoczności.
- **DNS Controller** — integruje DnsConfig i AdGuard Home.
- **Event Service** — normalizacja, historia, filtrowanie i dystrybucja zdarzeń.
- **Notification Adapter** — powiadomienia Androida i alerty w panelu WWW.
- **Web API / Android API Client** — wspólny kontrakt dostępu; autoryzacja, sesje i audyt operacji.

## Dostęp i bezpieczeństwo panelu

Panel WWW jest interfejsem administracyjnym do bramy, więc nie może być wystawiony bez ochrony. Wymagane są uwierzytelnianie, role/uprawnienia, ochrona sesji, ochrona przed CSRF i audyt zmian. Dostęp zdalny powinien być świadomie konfigurowany (np. przez zaufany VPN), a nie automatycznie otwierany na WAN. Usługa API nie może przyjmować dowolnych poleceń powłoki z przeglądarki.

## Tryby pracy

- **OBSERVE** — bez zmiany konfiguracji; inwentaryzacja, monitoring, audyt.
- **CONTROL** — tylko dostępne i jawnie autoryzowane operacje; każda zmiana walidowana, wykonywana przez adapter, potwierdzana odczytem stanu i zapisywana w dzienniku.
- **SAFE / RECOVERY** — ograniczony zestaw operacji odzyskiwania, gdy część usług lub łączności jest niedostępna; nie oznacza automatycznego otwarcia ruchu.

## Kolejność prac

1. Uzgodnić kontrakty RouterCore, modeli i zdarzeń.
2. Read-only Interface Manager i katalog interfejsów.
3. Wspólne API oraz integracja widoku WWW i wejścia Android.
4. Monitoring i Event Service; historia i powiadomienia.
5. Integracja istniejących DNS, Firewall, Metrics, Discovery i Proxy bez dublowania.
6. Prototyp adapterów ROOT/SYSTEM: najpierw odczyt i testy, następnie pojedyncze operacje z rollbackiem.
7. Routing/NAT/firewall i polityki produkcyjne dopiero po testach na docelowym telefonie.

## Kontrakt techniczny

`CONTRACT.md` definiuje wspólne modele RouterCore, capabilities, komendy, API, Event Service, powiadomienia i minimalny zestaw testów. Jest to projekt kontraktu v0.1, nie gotowa implementacja.

## Makieta

Otwórz `index.html` obok tego pliku. Zawiera wyłącznie przykładowe dane i lokalne przełączanie zakładek; nie zmienia ustawień Androida ani reguł sieciowych.

## USB, urządzenia zewnętrzne i usługi plikowe

Zakres Routera obejmuje również **USB & Device Management** oraz **Storage & File Services**: wykrywanie urządzeń USB, pendrive'ów i dysków, rozpoznawanie trybu host/peripheral, inwentaryzację woluminów, integrację z istniejącym File Managerem i usługami transferu, a docelowo także telefon jako NAS oraz hub przesyłania plików do klientów sieciowych.

Nie budujemy drugiego File Managera ani kolejnego serwera plików. Router ma integrować istniejące elementy HomeDroid (Storage, FileBrowser, SSH/SFTP, FileX/WebDAV, Direct Share, Cluster i moduły NAS), pokazywać ich stan i możliwości oraz orkiestrację udostępniać przez wspólny silnik. Tryby MTP/PTP, USB Mass Storage i USB networking są odrębnymi scenariuszami; nie zakładamy, że każdy telefon/NAS je obsługuje.

Szczegółowy zakres, model danych, ograniczenia Androida, bezpieczeństwo i kolejność audytu opisuje [USB-DEVICE-STORAGE-FILE-SERVICES.md](USB-DEVICE-STORAGE-FILE-SERVICES.md). Najpierw read-only audit, potem capability matrix i testy na fizycznych urządzeniach — bez atrap kontrolek i bez operacji na nośnikach bez jawnej zgody.

## Telephony Identifiers & Modem Mapping

Wymagania i wstępna macierz dostępu do IMEI, IMSI, ICCID, numeru telefonu, subskrypcji i danych UICC opisane są w [TELEPHONY-IDENTIFIERS-AUDIT.md](TELEPHONY-IDENTIFIERS-AUDIT.md). Dokument rozdziela publiczne API, uprawnienia specjalne i ograniczenia aplikacji zwykłej. Na tym etapie nie dodajemy uprawnień ani kodu — najpierw test runtime bez ujawniania samych identyfikatorów.

## SIM Inventory & SIM History

Router rozdziela bieżący inwentarz fizycznych slotów, kart/UICC i aktywnych subskrypcji od historii wcześniej obserwowanych kart. Rekord bez aktualnego przypisania do slotu nie jest usuwany, ale nie wolno zgadywać jego poprzedniego slotu. `LAST_KNOWN_SLOT` wymaga wcześniejszej, potwierdzonej obserwacji zapisanej przez HomeDroid; w przeciwnym razie rekord pozostaje nieprzypisany. Szczegółowy model, statusy, lokalna historia, prywatność i plan audytu opisuje [SIM-INVENTORY-HISTORY.md](SIM-INVENTORY-HISTORY.md).

## Android 17 / API 37

Audyt wpływu Android 17 na dostęp do LAN, mDNS/SSDP, Wi-Fi i tethering znajduje się w `ANDROID-17-API37-AUDIT.md`. Dokument rozdziela obecny tryb `targetSdk=36` od migracji do `targetSdk=37`.

## 12. Doprecyzowanie architektury: Android jako centralny router

Nadrzędny model produktu: **Android jest centralnym węzłem sieciowym HomeDroid**. Nie jest wyłącznie hostem aplikacji ani panelem do ustawień systemowych. HomeDroid Router ma inwentaryzować, monitorować i — w granicach potwierdzonych uprawnień — zarządzać przepływem ruchu przez telefon.

### Dwa modemy LTE jako wejścia WAN

- Docelowo dwa logiczne tory/modemy LTE są traktowane jako niezależne źródła WAN: `CELLULAR_1` i `CELLULAR_2`.
- Fizyczny slot SIM, karta/subskrypcja, modem/phoneId, obiekt Android `Network` i kernelowy netdev są osobnymi obiektami. Powiązanie między nimi musi wynikać z obserwacji, a nie z numeru `subId` lub nazwy `rmnet*`.
- Router ma wykrywać stan każdej kieszeni/slotu SIM (m.in. ABSENT, LOADED/READY), stan subskrypcji, rejestrację sieci, dostępność transmisji danych oraz rzeczywisty interfejs.
- Brak karty SIM w slocie nie oznacza awarii modemu. Analogicznie obecność rekordu subskrypcji w bazie nie oznacza, że karta jest obecna lub aktywna.
- Priorytet WAN, wybór aktywnego źródła, failover i ewentualne rozdzielanie ruchu są funkcjami docelowymi, ale tylko wtedy, gdy potwierdzą je API, firmware, kernel i uprawnienia urządzenia. Nie zakładamy automatycznie agregacji/przyspieszania dwóch łączy.

### Interfejsy wyjściowe i przekazywanie ruchu

HomeDroid ma docelowo zarządzać udostępnianiem łączności z WAN przez dostępne interfejsy:
- **Wi-Fi** — hotspot/AP, tethering i obsługa klientów;
- **Bluetooth** — tethering/PAN, jeśli wspiera go urządzenie i system;
- **USB** — USB tethering/network gadget (np. RNDIS/NCM, zależnie od urządzenia), a niezależnie od tego USB host/peripheral i wykrywanie podłączonych urządzeń.

USB obejmuje również scenariusze urządzeń pamięci masowej i telefonów: wykrywanie pendrive'ów/dysków, dostęp do udostępnionych zasobów i transfer plików. Docelowo telefon może działać jako magazyn/NAS lub pośrednik plikowy dla innych urządzeń, o ile pozwolą na to tryb USB, sterowniki, system plików i uprawnienia. Funkcje te są odrębne od routingu IP i nie mogą być prezentowane jako jego część.

### Płaszczyzna sterowania i docelowy root

Android pozostaje centralnym systemem wykonawczym. RouterCore zarządza topologią HOST/WAN/LAN, politykami, wyborem uplinku, forwardingiem i zdarzeniami. WWW na komputerze jest głównym stanowiskiem administracyjnym, a aplikacja Android pozostaje równoległym, bezpośrednim panelem.

Docelowym środowiskiem pełnej kontroli jest urządzenie z rootem lub odpowiednią integracją systemową. Rozwój jest etapowy:
1. audyt i monitoring read-only bez roota;
2. operacje dostępne przez publiczne API Androida i jawne zgody użytkownika;
3. integracje uprzywilejowane/systemowe;
4. adapter ROOT dla operacji potwierdzonych na konkretnym urządzeniu.

Root nie gwarantuje automatycznie kontroli nad modemem/basebandem, HAL, SELinux, tetheringiem ani sterownikami. Capabilities są wykrywane per operacja, a nie deklarowane globalnym przełącznikiem `root=true`.

### Zasada projektowa

Najpierw szeroki audyt źródeł danych i możliwości Androida, potem korelacja Android Network ↔ netdev ↔ źródło fizyczne, następnie ocena poziomu uprawnień i realnych operacji. Dopiero po tym powstają kontrolki. Interfejs ma pokazywać osobno stan sprzętu, stan sieci, stan routingu i poziom kontroli; nigdy nie udawać funkcji niedostępnej na danym urządzeniu.
