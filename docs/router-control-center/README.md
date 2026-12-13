# HomeDroid Router — koncepcja centrum sterowania siecią

> Status: szkic architektury i UX. To nie jest implementacja firewalla ani obietnica uprawnień, których zwykła aplikacja Android nie ma.

## Cel

HomeDroid Router ma być centralnym **control plane** sieci samego telefonu i sieci, którą telefon udostępnia. Telefon jest jednocześnie hostem, potencjalną bramą oraz punktem uruchamiania usług. Panel ma pokazywać te role oddzielnie, a nie udawać klasyczny router z pełnym dostępem do kernela.

## Model: trzy strefy

- **HOST** — sam Android i aplikacje uruchomione na telefonie.
- **UPLINK / WAN** — źródła dostępu do sieci: modem komórkowy (np. rmnet*), Wi-Fi jako klient, USB tethering jako upstream, VPN i inne wykryte źródła.
- **DOWNLINK / LAN** — interfejsy, którym telefon udostępnia łączność: Wi-Fi hotspot/AP, USB tethering do klientów i inne wspierane interfejsy.

Nazwy interfejsów są dynamiczne. `rmnet1`, `rmnet2`, `wlan0`, `rndis0` i `tun0` są przykładami, nie identyfikatorami do zakodowania na stałe.

Nie utożsamiamy:
1. fizycznego źródła (SIM/modem/Wi-Fi/USB),
2. logicznego `Network` Androida,
3. linuksowego interfejsu `netdev`.

To powiązane, ale różne obiekty.

## Przepływy i polityka bezpieczeństwa

Panel powinien osobno modelować:

| Przepływ | Znaczenie |
|---|---|
| HOST → WAN | ruch aplikacji i usług telefonu |
| LAN → WAN | forwarding klientów hotspotu / USB |
| LAN ↔ LAN | ruch pomiędzy segmentami/klientami |
| WAN → HOST | ruch przychodzący do telefonu |
| WAN → LAN | ruch przychodzący do klientów |

Punkt wyjścia polityki: **DEFAULT DENY dla niezamówionego ruchu przychodzącego i forwarding’u**, jawne wyjątki, oraz kontrolowane dopuszczanie ruchu `ESTABLISHED/RELATED`. Ruch wychodzący HOST i LAN wymaga osobnych polityk — nie wolno zakładać, że jedna reguła obejmuje oba.

Każda reguła powinna mieć: kierunek, strefę/interfejs, źródło i cel, protokół/port (jeśli dostępne), decyzję, właściciela, powód, zakres obowiązywania i informację o poziomie egzekwowania.

## Moduły

1. **Interface Manager** — wykrywanie interfejsów i mapowanie ich do ról; status, adresy, MTU, liczniki, capabilities.
2. **Network Controller** — aktywny uplink, priorytety, stan połączeń, przełączanie/failover tylko tam, gdzie API/system pozwala.
3. **Security Controller** — polityki HOST i forwarding’u; reguły, wyjątki, zdarzenia i tryb obserwacji.
4. **Live Monitor** — połączenia, transfer, klient, aplikacja, kierunek i historia w zakresie danych udostępnianych przez Androida lub uprawnienia rozszerzone.

## Kontrakt możliwości

Każdy interfejs i funkcja musi jawnie raportować jeden z poziomów:

- **OBSERVE** — można odczytać stan/statystyki.
- **APP API** — operacja dostępna przez publiczne API Androida.
- **SPECIAL ACCESS** — wymaga zgody użytkownika, VPNService, uprawnienia specjalnego lub roli systemowej.
- **ROOT / SYSTEM** — wymaga roota albo integracji systemowej.
- **UNAVAILABLE** — urządzenie/Android nie udostępnia funkcji.

Nie pokazujemy aktywnego przełącznika, jeśli HomeDroid nie ma rzeczywistej ścieżki wykonania. Nie obiecujemy filtrowania klientów hotspotu przez sam `VpnService`: ruch hosta i ruch przekazywany przez tethering to odrębne ścieżki.

## Tryby pracy

- **OBSERVE** — bez zmiany konfiguracji; inwentaryzacja, monitoring, audyt.
- **CONTROL** — tylko dostępne i jawnie autoryzowane operacje; każda zmiana walidowana, z wynikiem i możliwością cofnięcia, o ile platforma pozwala.

Awaria HomeDroid nie może być pretekstem do automatycznego otwarcia ruchu. Aplikacja nie powinna modyfikować polityk systemowych, których nie potrafi odtworzyć lub bezpiecznie przywrócić.

## Propozycja nawigacji

- **Przegląd** — stan hosta, WAN, LAN, tryb, alerty.
- **Interfejsy** — lista wykrytych źródeł i portów z rolą oraz capabilities.
- **Trasy** — aktywny uplink, priorytety i dostępne opcje.
- **Klienci** — urządzenia połączone przez hotspot/USB, jeśli Android udostępnia dane.
- **Firewall** — strefy, polityki, reguły i zdarzenia.
- **Połączenia** — podgląd ruchu hosta i forwarding’u z oznaczeniem zakresu widoczności.
- **Zdarzenia** — blokady, nowe interfejsy, zmiany sieci i błędy.

## Kolejność prac

1. Audyt istniejących Network, DNS, Firewall, Device Discovery, ModuleConnection, Wi-Fi repeater i Tailscale.
2. Spis API, permissions, root/system assumptions oraz realnych możliwości na docelowym Androidzie.
3. Model danych interfejsów i stref — najpierw tylko odczyt.
4. Prototyp UI i testy na urządzeniu.
5. Dopiero potem kontrola wybranych funkcji, po jednej, z testem rollbacku.

## Makieta

Otwórz `index.html` obok tego pliku. Zawiera wyłącznie przykładowe dane i lokalne przełączanie zakładek; nie zmienia ustawień Androida ani reguł sieciowych.
