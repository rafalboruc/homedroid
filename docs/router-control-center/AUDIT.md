# HomeDroid Router — audyt istniejącej architektury

Data audytu bazowego: 2026-12-13  
Audytowany kod w audycie bazowym: `rafalboruc/homedroid`, branch `feature/homedroid-improvements`  
Punkt bazowy audytu: commit `a4d4959cdf2d701c310434436f9e61492b7e8bcd`  
Zakres: Android manifest, dashboard API, NetworkTools, NetworkCore, NetworkDiscovery, Device, Metrics, Firewall, WifiRepeater, ProxyServer, RepeaterCore, DnsConfig, Ddns, Tailscale, ModuleConnectionCore, SettingsActivity oraz testy rdzeni sieciowych.

> **Status dokumentu:** sekcje 1–12 poniżej zachowują audyt historyczny z 13.12.2026 i snapshot urządzenia z 14.12.2026. Nie opisują już kompletnego stanu bieżącego `main`. Aktualizacja stanu implementacji znajduje się w sekcji 13; historyczne obserwacje i ograniczenia pozostają kontekstem, a nie aktualnym audytem wszystkich plików.

## 13. Weryfikacja implementacji na `main` — 2026-12-18

Zakres tej aktualizacji jest celowo ograniczony do aktualnych plików `RouterCore.kt` i `RouterInterfaceManager.kt` oraz modelu testowanego w `RouterCoreTest.kt`. Nie jest to ponowny pełny audyt wszystkich usług sieciowych wymienionych w sekcji 2.

### 13.1 Co jest już zaimplementowane

- `RouterCore.API_VERSION = 1` i niezależny od Android Framework model domenowy.
- Osobne modele `PhysicalSource`, `AndroidNetwork` i `KernelInterface`; powiązania przechowują identyfikatory opcjonalne, strefę i poziom pewności.
- `RouterInterfaceManager.snapshot()` jest adapterem obserwacyjnym: odczytuje dostępne obiekty `ConnectivityManager` (sieci, capabilities, `LinkProperties`), interfejsy `java.net.NetworkInterface`, adresy, trasy, DNS oraz — gdy platforma udostępnia API — liczniki interfejsów.
- Model uwzględnia metadane sprzętu komórkowego i Wi-Fi, subskrypcje bez utrwalania identyfikatorów subskrypcji/SIM, inventory tetheringu oraz stan uprawnienia lokalnej sieci.
- Powiązanie Android Network ↔ netdev jest tworzone na podstawie jawnej nazwy interfejsu. Interfejsy tetheringu mogą zostać oznaczone jako `DOWNLINK`; brak dowodu mapowania pozostaje `UNKNOWN`. Kod nie wyprowadza SIM z nazwy `rmnet*` ani roli WAN z nazwy interfejsu.
- Dostępność jest raportowana osobno dla operacji. Bieżący adapter oznacza `routes.apply`, `firewall.rules.apply`, `nat.configure` i `forwarding.configure` jako niedostępne; nie wykonuje tych zmian.

### 13.2 Granice obecnej implementacji

- Jest to warstwa inventory/obserwacji, a nie działający silnik routingu, NAT, failover ani firewall pakietowego.
- `Zone.UPLINK` nie jest automatycznie przypisywane na podstawie samego transportu komórkowego lub aktywności sieci. Nieznane relacje pozostają nieznane.
- Tethering inventory zależy od publicznego API i wersji Androida; brak danych lub timeout nie może być interpretowany jako brak fizycznego interfejsu.
- Odczyty telephony/subscription i części danych Wi-Fi zależą od wersji platformy, funkcji urządzenia i uprawnień. `UNKNOWN`/`UNAVAILABLE` jest prawidłowym wynikiem.
- Model możliwości adaptera nie oznacza, że operacja jest dostępna na danym urządzeniu. W szczególności nie należy prezentować kontrolek zapisu, dopóki adapter wykonujący i weryfikujący operację nie istnieje.
- Ta aktualizacja nie potwierdza wdrożenia wspólnego Event Service, routingu między WAN/LAN, sterowania SIM, USB NAS ani zarządzania klientami hotspotu.

### 13.3 Testy i pliki będące punktem odniesienia

- `app/src/main/java/dev/homedroid/RouterCore.kt`
- `app/src/main/java/dev/homedroid/RouterInterfaceManager.kt`
- `app/src/test/java/dev/homedroid/RouterCoreTest.kt`

`RouterCoreTest.kt` sprawdza m.in. rozdzielenie modeli źródła fizycznego/sieci/netdev, rozdzielenie logicznych modemów i aktywnych subskrypcji, wartości nieznane, integralność powiązań oraz raportowanie dostępności per operacja. Sama obecność testów modelu nie zastępuje testów na docelowym urządzeniu Android ani weryfikacji zachowania OEM.

### 13.4 Aktualny wniosek

Pierwszy etap read-only RouterCore/Interface Manager jest obecny w `main`. Następny audyt powinien weryfikować jego zachowanie na docelowym telefonie i kompletność ekspozycji w dashboardzie/API. Aktywne sterowanie trasami, NAT, forwardingiem i firewall pozostaje poza zakresem obecnego adaptera.

## 1. Wniosek wykonawczy

HomeDroid ma już użyteczne komponenty sieciowe, ale nie ma jeszcze jednego routera ani centralnego modelu interfejsów, stref i przepływów.

Najważniejsze rozróżnienie:

- istniejący `Firewall` chroni HTTP dashboardu i reguły dostępu do stron Caddy;
- `NetworkTools` diagnozuje sieć, skanuje LAN i mierzy łączność;
- `WifiRepeater` udostępnia Wi-Fi Direct przez proxy aplikacyjne;
- `Tailscale` działa w userspace i publikuje usługi telefonu w tailnecie;
- `Metrics` mierzy łączny transfer telefonu.

Żaden z tych elementów samodzielnie nie zarządza routingiem Androida, NAT-em ani filtrowaniem pakietów przekazywanych przez tethering. Nie należy przemianowywać istniejącego Firewall na routerowy firewall ani dublować obecnych funkcji.

## 2. Inwentaryzacja istniejących elementów

| Element | Co rzeczywiście robi | Czego nie robi |
|---|---|---|
| `NetworkTools.kt` | Diagnostyka: ping, traceroute, DNS, TCP, nmap, iperf, test prędkości; zwraca interfejsy, DNS i bramę aktywnej sieci. | Nie wybiera WAN, nie ustawia tras, nie filtruje ruchu. |
| `NetworkDiscovery.kt` | On-demand mDNS/DNS-SD, SSDP i ograniczony skan TCP lokalnego IPv4; wiąże sondy z wybraną siecią Androida. | Nie jest ciągłym monitorem przepływów ani pełną mapą wszystkich podsieci/interfejsów. |
| `NetworkCore.kt` | Walidacja celów i argumentów narzędzi, parsowanie wyników. Skan TCP działa w trybie unprivileged. | Nie jest silnikiem routingu ani firewall. |
| `Device.kt` | Lokalne IPv4 telefonu; wybór adresu dashboardu; odczyt wybranych sieci Wi-Fi/Ethernet. | Nie tworzy katalogu wszystkich interfejsów z rolami i capabilities. |
| `Metrics.kt` | Łączny RX/TX telefonu przez `TrafficStats.getTotalRxBytes/getTotalTxBytes`; liczniki są próbkowane jako szybkość. | Brak rozbicia na aplikację, interfejs, klienta hotspotu lub przepływ. |
| `Firewall.kt` + `FirewallCore` | Reguły IP allow/deny dla zakresów `dashboard`, `web`, `all`; reguły web trafiają do konfiguracji Caddy. Zapis ma walidację i rollback po błędzie Caddy. | Nie ingeruje w netfilter, ruch wychodzący aplikacji, forwarding, NAT ani pakiety na interfejsach. |
| `WifiRepeater.kt` | Tworzy grupę Wi-Fi Direct, wykrywa klientów i uruchamia lokalny proxy. | To nie jest IP forwarding/router/NAT. Klient musi używać proxy; aplikacje ignorujące proxy omijają tę ścieżkę. |
| `ProxyServer.kt` | HTTP CONNECT/HTTP, SOCKS5 (w tym UDP ASSOCIATE), PAC; liczy bajty i połączenia proxy; może blokować lokalne adresy docelowe. | Liczniki i polityka dotyczą wyłącznie połączeń przechodzących przez proxy. |
| `DnsConfig.kt` | Dobiera serwery DNS i buduje konfigurację resolvera dla usług w Alpine/proot. | Nie zmienia globalnego DNS Androida ani DNS klientów hotspotu. |
| `AdGuard Home` w `apps.json` | Lokalny DNS na porcie 1053; może filtrować zapytania urządzeń, które rzeczywiście kierują DNS do tej usługi. | Samo uruchomienie nie wymusza używania tego DNS przez wszystkie aplikacje/klientów. |
| `Ddns.kt` | Wykrywa publiczny IPv4/IPv6 i aktualizuje rekordy DuckDNS/Cloudflare. | Nie steruje bramą ani trasami. |
| `Tailscale.kt` | Tailscale `--tun=userspace-networking`; przekazuje ruch tailnet do lokalnych portów usług HomeDroid; mapuje DNS 53 do AdGuard 1053. | Nie jest systemowym VPN-em Androida ani routerem tetheringu. |
| `ModuleConnectionCore.kt` | Odczytuje wygenerowane hasła modułów i bezpiecznie podstawia je do powiadomień. | Nazwa może mylić: to nie jest rejestr połączeń sieciowych. |
| `Dashboard.kt` | Jedno API i dashboard; rejestruje NetworkTools, repeater, firewall, DDNS i pozostałe usługi. | Nie ma jeszcze routerowego control plane. |

## 3. Firewall — ważne zachowanie obecnego kodu

Obecny model ma tylko trzy scope'y: `dashboard`, `web`, `all`. Reguły zawierają `action` (allow/deny), CIDR i notatkę.

- `dashboard`: decyzja wykonywana przez HTTP server HomeDroid.
- `web`: reguły są generowane jako matchery Caddy i zwracają HTTP 403.
- `all`: skrót obejmujący oba scope'y aplikacyjne, a nie wszystkie pakiety systemowe.

Test `defaultAllowsEverything` potwierdza, że pusta lista reguł zezwala na dostęp. To jest aktualna semantyka obecnego firewalla, a nie polityka DEFAULT DENY.

Istniejący mechanizm ma dobre elementy do ponownego użycia: parser IPv4/IPv6/CIDR, pierwszeństwo deny, allow-list, walidację limitu reguł, ochronę przed odcięciem własnej sesji dashboardu i rollback zapisu przy błędzie Caddy. Nie należy jednak rozciągać tych reguł na ruch IP bez zaprojektowania nowego silnika i modelu egzekwowania.

## 4. Interfejsy i topologia — co wiemy

Kod już korzysta z dwóch poziomów Androida:

- `ConnectivityManager`: `activeNetwork`, `allNetworks`, `NetworkCapabilities`, `LinkProperties`;
- `java.net.NetworkInterface`: nazwa interfejsu i adresy widziane przez proces aplikacji.

Obecnie nie ma wspólnego katalogu, który wiąże obiekt `Network` Androida z konkretnym netdev, fizycznym modemem/SIM i rolą WAN/LAN. `NetworkTools.state()` pokazuje listę netdevów, ale bramę i DNS bierze z aktywnego `Network`. `NetworkDiscovery` wybiera pierwszą sieć Wi-Fi, a jeśli jej nie ma — sieć aktywną. Nie jest to jeszcze wielo-uplinkowy model.

Nie wolno zakładać stałych nazw `rmnet*`, `wlan*`, `rndis*` ani `tun*`. Należy wykrywać obiekty i capabilities dynamicznie oraz oznaczać niepewne mapowanie.

## 5. Uprawnienia i granice platformy

Manifest obecnie deklaruje m.in. `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `NEARBY_WIFI_DEVICES` oraz uprawnienia lokalizacyjne dla starszych Androidów. Target SDK to 36, min SDK 26.

W przejrzanym manifeście nie ma usługi `VpnService` ani uprawnień/komponentów do uprzywilejowanego zarządzania tetheringiem. Nie znaleziono też w audytowanych klasach implementacji `TetheringManager`, systemowego NAT ani reguł iptables/nftables.

Praktyczne konsekwencje:

- Zwykła aplikacja może obserwować część sieci i wykonywać własne połączenia.
- `VpnService` może być osobną, opcjonalną drogą filtrowania ruchu aplikacji telefonu, po zgodzie użytkownika. Zajmuje systemowy slot VPN i musi współistnieć z innymi VPN-ami według ograniczeń Androida.
- Nie wolno zakładać, że lokalny VPN automatycznie obejmie ruch przekazywany klientom hotspotu.
- Pełna kontrola NAT, routingu, forwarding'u i systemowego firewalla wymaga uprawnień systemowych, roota lub integracji producenta/ROM-u.
- Samo `CHANGE_WIFI_STATE` i Wi-Fi Direct nie daje prawa do zmiany globalnego routingu ani do sterowania standardowym hotspotem.

## 6. Co można zbudować bez roota

| Funkcja | Ocena | Uwagi |
|---|---|---|
| Katalog interfejsów i status | **TAK, obserwacja** | ConnectivityManager + NetworkInterface; nie wszystkie szczegóły będą dostępne. |
| Aktywna sieć, DNS, brama, adresy | **TAK, obserwacja** | Rozszerzyć istniejący odczyt o wszystkie dostępne obiekty Network. |
| Statystyki całego telefonu | **TAK** | Już istnieją przez TrafficStats. |
| Statystyki per aplikacja | **DO WERYFIKACJI** | Sprawdzić dostępność UID/NetworkStats na docelowych Androidach i wymagane zgody. |
| Odkrywanie klientów i urządzeń LAN | **CZĘŚCIOWO** | Obecny skan jest aktywny, ograniczony i nie daje pełnej listy klientów hotspotu. |
| Monitoring przepływów hosta | **CZĘŚCIOWO** | Możliwy własny VPN lokalny lub ograniczone statystyki; nie obiecywać pełnego podglądu bez testów. |
| DNS filtering | **CZĘŚCIOWO** | AdGuard Home już istnieje; potrzebna jawna konfiguracja klienta i testy obejścia DoH/DoT. |
| Proxy dla klientów | **TAK, ograniczony** | Istniejący Wi-Fi Direct repeater; tylko aplikacje respektujące proxy. |
| Pełny firewall hosta | **NIE przez obecny Firewall** | Możliwy osobny moduł VpnService z ograniczeniami. |
| Firewall i NAT klientów tetheringu | **NIE jako zwykła aplikacja** | Wymaga system/root/OEM. |
| Wybór dowolnego WAN i reguły routingu | **OGRANICZONE** | Publiczne API nie daje ogólnej kontroli tabel routingu. |

## 7. Zalecana architektura — bez dublowania

Nowy moduł ma być warstwą orkiestracji nad istniejącymi usługami, a nie kolejnym zestawem niezależnych narzędzi.

- **RouterCore / Control Plane** — wspólny model stref, interfejsów, capabilities, źródeł danych i poziomu egzekwowania.
- **Interface Manager** — agreguje dane z ConnectivityManager, NetworkInterface, Device i NetworkTools.
- **Network Controller** — na początku tylko obserwacja aktywnej sieci i kandydatów uplink; nie pokazuje fikcyjnych kontrolek tras.
- **Security Controller** — integruje obecny Firewall dla dashboard/Caddy; osobne adaptery dla host VPN i system firewall, jeśli będą dostępne.
- **Live Monitor** — wykorzystuje Metrics, proxy counters, NetworkDiscovery i ewentualne źródła per-UID; każda metryka ma etykietę zakresu widoczności.
- **DNS Controller** — integruje DnsConfig i AdGuard Home; jasno pokazuje, które urządzenia faktycznie korzystają z lokalnego DNS.

Wspólne modele powinny odróżniać:
1. `PhysicalSource` — modem/SIM, Wi-Fi, USB, Ethernet;
2. `AndroidNetwork` — obiekt Network, capabilities, LinkProperties;
3. `KernelInterface` — nazwa netdev, adresy i flagi;
4. `Zone` — HOST, UPLINK, DOWNLINK;
5. `EnforcementCapability` — OBSERVE, APP_API, VPN_CONSENT, SYSTEM, ROOT, UNAVAILABLE.

Nie zakładać relacji 1:1 między tymi obiektami. Każde mapowanie może być nieznane lub tymczasowe.

## 8. UX — korekta makiety

Makieta w `index.html` jest dobrym kierunkiem, ale prawdziwy dashboard powinien użyć istniejących tokenów, komponentów i layoutu HomeDroid (Bento/grid, responsywność, obecna nawigacja). Nie wprowadzać drugiego systemu wizualnego.

Docelowe sekcje:
- Przegląd: trzy strefy HOST / UPLINK / DOWNLINK, status i ostrzeżenia o ograniczonej widoczności.
- Interfejsy: fizyczne źródła, Android Networks i netdevy jako powiązane, ale osobne warstwy.
- Trasy: najpierw aktywna sieć i priorytety obserwowane; kontrolki tylko dla operacji faktycznie dostępnych.
- Klienci: urządzenia widoczne przez hotspot/proxy/odkrywanie, z podaniem źródła i czasu ostatniej obserwacji.
- Firewall: osobne karty Dashboard/Caddy, Host VPN, System/Forwarding; niedostępne sekcje nie udają aktywnej ochrony.
- Połączenia: rozróżnienie HOST i PROXY/FORWARDED; nie przedstawiać danych proxy jako pełnego ruchu LAN.
- Zdarzenia: źródło, czas, decyzja i poziom pewności.

## 9. Plan wdrożenia

1. **Read-only foundation** — RouterCore + katalog interfejsów; bez zmian routingu i firewall.
2. **Dashboard integration** — nowa sekcja Router w istniejącym dashboardzie, reuse obecnego UI i API.
3. **Monitoring** — aktywna sieć, DNS, brama, liczniki total, proxy, odkryte urządzenia; źródła danych jawnie oznaczone.
4. **DNS policy** — integracja AdGuard/DnsConfig, opt-in i weryfikacja rzeczywistego użycia.
5. **Optional host filtering** — osobny prototyp VpnService, tylko po testach konfliktów z Tailscale i innymi VPN.
6. **System/root adapter** — poza domyślną ścieżką aplikacji; dopiero gdy użytkownik świadomie wybierze środowisko z wymaganymi uprawnieniami.

## 10. Pliki źródłowe do dalszej pracy

- `app/src/main/AndroidManifest.xml`
- `app/src/main/java/dev/homedroid/Dashboard.kt`
- `app/src/main/java/dev/homedroid/NetworkTools.kt`
- `app/src/main/java/dev/homedroid/NetworkCore.kt`
- `app/src/main/java/dev/homedroid/NetworkDiscovery.kt`
- `app/src/main/java/dev/homedroid/Device.kt`
- `app/src/main/java/dev/homedroid/Metrics.kt`
- `app/src/main/java/dev/homedroid/Firewall.kt`
- `app/src/main/java/dev/homedroid/WifiRepeater.kt`
- `app/src/main/java/dev/homedroid/ProxyServer.kt`
- `app/src/main/java/dev/homedroid/RepeaterCore.kt`
- `app/src/main/java/dev/homedroid/DnsConfig.kt`
- `app/src/main/java/dev/homedroid/Ddns.kt`
- `app/src/main/java/dev/homedroid/Tailscale.kt`
- `app/src/main/java/dev/homedroid/ModuleConnectionCore.kt`
- `app/src/test/java/dev/homedroid/FirewallCoreTest.kt`
- `app/src/test/java/dev/homedroid/NetworkCoreTest.kt`

---
**Wniosek:** pierwszy etap HomeDroid Router powinien być read-only Interface Manager + centralny widok HOST/WAN/LAN. Największą wartością jest uporządkowanie i pokazanie rzeczywistego stanu sieci. Aktywne sterowanie wprowadzamy dopiero przez adapter, który ma potwierdzone uprawnienia i potrafi raportować wynik.


## 11. Uzupełnienie wizji produktu — WWW + Android + zdarzenia

Po doprecyzowaniu celu HomeDroid Router jest traktowany jako kompletny system zarządzania siecią telefonu, a nie wyłącznie nowa zakładka w aplikacji.

### Dwa równorzędne klienty sterujące

- **Web Control Center** jest głównym, rozbudowanym stanowiskiem administracyjnym używanym z komputera.
- **Android Control** pozostaje bezpośrednim panelem w aplikacji: podgląd, konfiguracja dostępnych funkcji, szybkie operacje i obsługa powiadomień.
- Oba klienty korzystają z jednego RouterCore i wspólnego API. Nie mogą posiadać osobnych implementacji routingu, firewalla ani polityk.
- Operacje są wykonywane przez silnik i adaptery, a nie przez kod UI. API nie może udostępniać dowolnego wykonania poleceń powłoki.

### Docelowe środowisko ROOT/SYSTEM

Root jest docelowym wariantem pełnej kontroli. Tryb bez roota nadal ma oferować prawdziwe funkcje obserwacyjne i te operacje, które publiczne API Androida rzeczywiście umożliwia.

Adapter ROOT/SYSTEM musi:
- wykrywać dostępność roota, uprawnienia i ograniczenia urządzenia;
- uwzględniać Android `netd`, Tethering, SELinux i reguły systemowe;
- rozdzielać odczyt od modyfikacji;
- walidować zmianę, wykonać ją, ponownie odczytać stan i raportować rezultat;
- obsługiwać rollback lub bezpieczny tryb odzyskiwania;
- nie nadpisywać nieznanych reguł i tabel bez jawnej strategii integracji.

### Wspólny model zdarzeń i powiadomień

Należy dodać centralny Event Service, z którego korzystają panel WWW i aplikacja Android. Minimalne kategorie:
- zmiany uplinku, utrata Internetu, odzyskanie połączenia i failover;
- pojawienie się/zanik klienta LAN;
- DROP/ALLOW i naruszenia polityk;
- zmiany tras, NAT, DNS i reguł;
- awarie usług, adapterów i utrata wymaganych uprawnień.

Każde zdarzenie powinno mieć identyfikator, timestamp, kategorię, severity, źródło, kontekst interfejsu/strefy, opis i status obsługi. Powiadomienie Androida ma prowadzić do szczegółów zdarzenia; panel WWW ma pokazywać ten sam dziennik i alerty. Powiadomienia nie zastępują trwałej historii.

### Bezpieczeństwo dostępu administracyjnego

Panel WWW jest panelem administracyjnym bramy. Wymaga uwierzytelniania, autoryzacji operacji, ochrony sesji/CSRF i audytu zmian. Dostęp zdalny ma być opt-in i preferować zaufany kanał (np. VPN); nie wolno automatycznie wystawiać API na WAN. Każda operacja sterująca musi być ograniczona rolą i capabilities adaptera.

### Zaktualizowana kolejność prac

1. Kontrakt RouterCore, modeli i Event Service.
2. Read-only Interface Manager.
3. Wspólne API i integracja obu klientów UI.
4. Monitoring, dziennik zdarzeń i powiadomienia.
5. Integracja istniejących usług HomeDroid bez dublowania.
6. Adapter ROOT/SYSTEM — najpierw odczyt, potem pojedyncze operacje z testem rollbacku.
7. Dopiero po testach: polityki firewall pakietowego, routing, NAT i forwarding.

## 12. Doprecyzowanie topologii docelowej i obserwacje z urządzenia

### 12.1 Android jako centralny węzeł

Docelowa architektura HomeDroid Router traktuje Androida jako centralny router/bramę i płaszczyznę zarządzania. Modemy komórkowe są źródłami WAN; Wi-Fi, Bluetooth i USB są potencjalnymi interfejsami udostępniania/wyjścia. Ruch między tymi strefami ma być zarządzany przez RouterCore i adaptery systemowe, a nie przez niezależną logikę w panelu WWW lub aplikacji.

### 12.2 Snapshot diagnostyczny — 2026-12-14

Na badanym urządzeniu wyniki `dumpsys isub`, `dumpsys connectivity` i właściwości `gsm.sim.*` wskazały:

| Obszar | Zaobserwowany stan |
|---|---|
| Liczba aktywnych logicznych modemów | `Active modem count=2` |
| Slot 0 | `LOADED`, fizyczna SIM Play, `subId=2`, `simSlotIndex=0` |
| Slot 1 | `ABSENT`, brak ICCID w slocie |
| Rekord T-Mobile | `subId=1`, `simSlotIndex=-1`, nieobecny na liście aktywnych subskrypcji |
| Domyślna transmisja danych/głos/SMS | `subId=2` |
| `rmnet0` | Android Network z `INTERNET` i `VALIDATED`, powiązany z `subId=2` |
| `rmnet1` | Sieć/usługa z capabilities IMS/MMTEL i `VALIDATED`, powiązana z `subId=2` |
| `swlan0` | Lokalny interfejs; nie jest dowodem mobilnego WAN |

Właściwości systemowe raportowały `gsm.sim.state=[LOADED,ABSENT]`, `gsm.sim.operator.alpha=[Play]` i `gsm.sim.operator.numeric=[26006,]`. `gsm.current.phone-type=[1,1]` potwierdza dwa wpisy typu telefonu, ale samo w sobie nie dowodzi niezależności fizycznych torów radiowych.

**Wniosek ograniczony do tego snapshotu:** działa mobilne połączenie danych PLAY na slocie 0. Drugi slot nie ma obecnie wykrytej karty. Rekord T-Mobile z `subId=1` jest nieaktywnym rekordem bazy, a nie dowodem działania drugiej SIM. `subId` nie jest numerem slotu. Nie wolno na tej podstawie uznać drugiego modemu za uszkodzony ani potwierdzić jego pełnej niezależności.

Dane identyfikacyjne SIM (ICCID/IMSI i numery telefonu) nie są częścią dokumentacji ani logów RouterCore. W diagnostyce należy je maskować.

### 12.3 Docelowe źródła WAN i wyjścia

Model ma obsłużyć co najmniej dwa kandydaty komórkowe WAN, niezależnie od aktualnej obecności kart. Nie zakładać, że `rmnet0` oznacza SIM 1 albo `rmnet1` oznacza SIM 2. Interfejsy IMS, SUPL i inne sieci pomocnicze nie mogą być mylone z niezależnym uplinkiem Internetu.

Potencjalne drogi udostępniania:
- Wi-Fi AP/hotspot i klienci tetheringu;
- Bluetooth PAN/tethering;
- USB network tethering/gadget;
- inne interfejsy wykryte na urządzeniu.

USB wymaga osobnego audytu dwóch ról: **USB networking** oraz **USB host/peripheral i urządzenia danych** (pamięci masowe, dyski, inne telefony). Scenariusz telefonu jako NAS/pośrednika plikowego należy traktować jako funkcję magazynowania/transferu, a nie automatycznie jako routing.

### 12.4 Wymagany dalszy audyt

Przed aktywnym sterowaniem należy zebrać read-only:
1. mapowanie `phoneId` / logic modem ↔ slot SIM ↔ subskrypcja;
2. pełną listę Android `Network`, capabilities, `LinkProperties` i przypisanych netdevów;
3. listę kernelowych interfejsów, adresów, tras i liczników;
4. stan oraz możliwości tetheringu Wi-Fi, Bluetooth i USB;
5. role USB host/device, wykrywanie urządzeń i dostęp do pamięci;
6. zakres widoczności i uprawnień bez roota;
7. różnice po uzyskaniu root/system access, bez zakładania, że każda operacja będzie możliwa.

Nie budować kontrolek wyboru SIM/WAN, failover, NAT ani forwarding, dopóki mapowanie i możliwość wykonania operacji nie zostaną potwierdzone. Każda funkcja musi raportować poziom OBSERVE / APP API / USER CONSENT / SYSTEM / ROOT / UNAVAILABLE.

