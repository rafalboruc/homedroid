# HomeDroid Router — kontrakt RouterCore i Event Service

> Status: historyczny projekt kontraktu v0.1 i docelowy model. Dokument nie jest bieżącą specyfikacją publicznego API ani dowodem implementacji wszystkich modeli, zdarzeń i operacji. `main` zawiera obecnie ograniczony read-only `RouterCore` / `RouterInterfaceManager`; aktualny zakres i różnice względem tego kontraktu opisuje [sekcja 13 audytu](AUDIT.md#13-weryfikacja-implementacji-na-main--2026-12-18).

## 1. Zasady nadrzędne

1. WWW i Android są klientami jednego RouterCore. Nie zawierają własnej logiki routingu, firewalla ani DNS.
2. RouterCore nie wykonuje poleceń bezpośrednio z żądań UI. Operacje przechodzą przez typowane komendy i adaptery.
3. Stan obserwowany jest oddzielony od konfiguracji żądanej i od konfiguracji faktycznie zastosowanej.
4. Każda wartość ma źródło, czas obserwacji i poziom pewności/dostępności.
5. Brak danych nie oznacza zera, braku ruchu ani braku urządzeń.
6. Funkcja niedostępna nie może wyglądać na aktywną. UI pokazuje wymagany poziom dostępu i przyczynę ograniczenia.
7. Root jest adapterem możliwości, nie powodem do pomijania walidacji, audytu i rollbacku.

## 2. Model identyfikacji i topologii

Nie wolno scalać fizycznego źródła, Android Network i kernelowego netdev w jeden obiekt.

### 2.1 PhysicalSource

Opisuje fizyczne lub logiczne źródło łączności: modem/SIM, Wi-Fi, USB, Ethernet, VPN, inne.

Pola:
- `id: SourceId` — stabilny identyfikator nadany przez RouterCore;
- `kind: CELLULAR | WIFI | USB | ETHERNET | VPN | OTHER`;
- `label: String` — nazwa prezentacyjna;
- `subscriptionRef: Optional<String>` — tylko gdy system udostępnia bezpieczny, nieprywatny identyfikator potrzebny do rozróżnienia subskrypcji; nie logować IMSI/ICCID;
- `state: AVAILABLE | CONNECTED | DISCONNECTED | UNKNOWN`;
- `observedAt: Instant`;
- `source: DataSource`.

### 2.2 AndroidNetwork

Reprezentuje obiekt `android.net.Network`.

Pola:
- `id: NetworkId` — identyfikator sesyjny, nie trwała tożsamość;
- `transports: Set<Transport>`;
- `capabilities: Set<NetworkCapability>`;
- `linkProperties: Optional<LinkPropertiesSnapshot>`;
- `isActiveDefault: Boolean?`;
- `mappedSourceIds: Set<SourceId>`;
- `mappingConfidence: CONFIRMED | PROBABLE | UNKNOWN`;
- `observedAt: Instant`.

### 2.3 KernelInterface

Reprezentuje netdev widziany przez system/Linux.

Pola:
- `id: InterfaceId` — identyfikator sesyjny RouterCore;
- `name: String` — nazwa dynamiczna, np. rmnet*, wlan*, rndis*, tun*;
- `ifIndex: Int?`;
- `addresses: List<IpPrefix>`;
- `mtu: Int?`;
- `flags: Set<InterfaceFlag>`;
- `rxBytes: CounterSnapshot?`;
- `txBytes: CounterSnapshot?`;
- `mappedNetworkIds: Set<NetworkId>`;
- `mappedSourceIds: Set<SourceId>`;
- `mappingConfidence: CONFIRMED | PROBABLE | UNKNOWN`;
- `observedAt: Instant`.

### 2.4 ZoneAssignment

Przypisanie jest osobnym obiektem, bo ten sam interfejs może zmieniać rolę.

- `zone: HOST | UPLINK | DOWNLINK | TRANSIT | UNKNOWN`;
- `targetId: SourceId | NetworkId | InterfaceId`;
- `role: HOST_STACK | WAN_CANDIDATE | WAN_ACTIVE | LAN_ACCESS | VPN_TUNNEL | OTHER`;
- `state: ACTIVE | CANDIDATE | INACTIVE | UNKNOWN`;
- `validFrom / observedAt`;
- `confidence`.

Nie wymuszamy mapowania 1:1 ani nie przypisujemy automatycznie roli WAN/LAN wyłącznie na podstawie nazwy netdev.

## 3. Capabilities i adaptery

Każdy adapter raportuje możliwości niezależnie dla operacji i obiektów.

### AccessLevel

- `OBSERVE`
- `APP_API`
- `USER_CONSENT`
- `ROOT`
- `SYSTEM`
- `UNAVAILABLE`

### Capability

Pola:
- `id: CapabilityId`;
- `operation: String` — np. `interfaces.read`, `routes.read`, `routes.apply`, `firewall.rules.apply`, `nat.configure`, `dns.configure`;
- `accessLevel: AccessLevel`;
- `available: Boolean`;
- `reason: String?`;
- `adapterId: String`;
- `verifiedAt: Instant`;
- `deviceScope: String?`.

Nie wystarczy ogólne `rootAvailable=true`. Dostępność musi być określona per operacja, ponieważ część poleceń może być zablokowana przez SELinux, ROM, netd lub politykę producenta.

## 4. Stan, konfiguracja i operacje

Rozróżniamy trzy reprezentacje:
- **ObservedState** — stan odczytany z Androida/kernelu/usługi.
- **DesiredConfig** — konfiguracja, której oczekuje administrator.
- **AppliedState** — stan, którego zastosowanie adapter potwierdził odczytem.

Nie wolno pokazywać konfiguracji żądanej jako aktywnej, dopóki adapter nie potwierdzi wyniku.

### RouterCommand

Wspólny envelope komendy:
- `commandId: UUID`;
- `operation: String` — typowana nazwa operacji;
- `targetId: String?`;
- `payload: TypedPayload` — walidowany schemat operacji, nigdy surowy shell;
- `requestedBy: Principal`;
- `reason: String`;
- `expectedRevision: Long?` — optimistic concurrency;
- `dryRun: Boolean`;
- `createdAt: Instant`.

### CommandResult

- `commandId`;
- `status: ACCEPTED | REJECTED | APPLYING | APPLIED | FAILED | ROLLED_BACK | PARTIAL`;
- `beforeRevision / afterRevision`;
- `appliedState: Optional<Snapshot>`;
- `errorCode: String?`;
- `message: String`;
- `startedAt / completedAt`;
- `rollbackStatus: NOT_NEEDED | SUCCEEDED | FAILED | UNAVAILABLE`.

Operacje zmieniające stan wymagają autoryzacji, walidacji capabilities, walidacji payloadu, ochrony przed konfliktem rewizji, audytu i weryfikacji po wykonaniu. Operacje ryzykowne powinny wspierać dry-run i jawny plan zmian. Nie każda operacja może mieć rollback; brak rollbacku musi być pokazany przed zatwierdzeniem.

## 5. Bezpieczeństwo i polityki

Model polityk musi rozróżniać co najmniej:
- `HOST_INPUT` — ruch kierowany do telefonu;
- `HOST_OUTPUT` — ruch inicjowany przez telefon;
- `FORWARD` — ruch przekazywany przez telefon;
- `LAN_TO_LAN` — ruch pomiędzy segmentami LAN;
- `WAN_TO_LAN` — ruch przychodzący do klientów.

Reguła:
- `ruleId`, `enabled`, `priority`;
- `family: IPV4 | IPV6 | DUAL`;
- `chain` / `direction`;
- `sourceZone`, `destinationZone`;
- `sourceMatch`, `destinationMatch`;
- `protocol`, `sourcePort`, `destinationPort`;
- `action: ACCEPT | DROP | REJECT | LOG`;
- `connectionState: Set<NEW, ESTABLISHED, RELATED, INVALID>`;
- `owner`, `reason`, `createdAt`, `updatedAt`;
- `enforcement: DASHBOARD_APP | HOST_VPN | SYSTEM_NETFILTER | UNKNOWN`.

Obecny Firewall HomeDroid pozostaje adapterem ochrony dashboardu/Caddy. Nie może być prezentowany jako systemowy firewall pakietowy.

## 6. Event Service

Event Service jest jedynym źródłem historii zdarzeń dla WWW i Androida. Moduły publikują zdarzenia do niego; klienci subskrybują i pobierają historię.

### RouterEvent

Wymagane pola:
- `eventId: UUID` — globalnie unikalny;
- `occurredAt: Instant` — czas zdarzenia;
- `recordedAt: Instant` — czas przyjęcia przez Event Service;
- `type: String` — stabilny typ maszynowy, np. `uplink.lost`;
- `category: CONNECTIVITY | SECURITY | DEVICE | ROUTING | DNS | SERVICE | CONFIG | SYSTEM`;
- `severity: DEBUG | INFO | NOTICE | WARNING | ERROR | CRITICAL`;
- `source: componentId + adapterId`;
- `subjectId: String?`;
- `zone: HOST | UPLINK | DOWNLINK | TRANSIT | UNKNOWN`;
- `interfaceId: String?`;
- `decision: ALLOW | DROP | REJECT | CHANGE | DETECTED | RECOVERED | NONE`;
- `title: String`;
- `message: String`;
- `details: Map<String, SafeValue>`;
- `confidence: CONFIRMED | PROBABLE | UNKNOWN`;
- `correlationId: UUID?`;
- `acknowledgement: UNACKNOWLEDGED | ACKNOWLEDGED | RESOLVED`.

Dane w `details` nie mogą zawierać haseł, tokenów, kluczy, IMSI/ICCID ani pełnych danych uwierzytelniających. Adresy i identyfikatory klientów powinny podlegać polityce prywatności i retencji.

### Minimalne typy zdarzeń

- `uplink.connected`, `uplink.lost`, `uplink.changed`, `uplink.failover`;
- `downlink.client_seen`, `downlink.client_lost`;
- `firewall.rule_added`, `firewall.rule_changed`, `firewall.packet_dropped`;
- `route.changed`, `nat.changed`;
- `dns.service_unavailable`, `dns.policy_changed`;
- `service.failed`, `service.recovered`;
- `capability.changed`, `root.access_lost`;
- `config.apply_started`, `config.apply_succeeded`, `config.apply_failed`, `config.rollback_failed`.

Zdarzenia pakietowe o dużej częstotliwości wymagają agregacji/rate limiting. Nie wolno tworzyć osobnego powiadomienia Androida dla każdego odrzuconego pakietu.

### Powiadomienia

Powiadomienie jest projekcją zdarzenia, nie osobnym źródłem prawdy. Reguły powiadomień określają:
- typy i poziomy zdarzeń wysyłane do Androida;
- kanały powiadomień i priorytety;
- grupowanie powtarzalnych alertów;
- wyciszanie i okresy ciszy;
- akcję otwarcia szczegółów zdarzenia przez `eventId`.

Zdarzenia pozostają w historii, nawet jeśli powiadomienia są wyłączone, zgrupowane lub niedostarczone. WWW prezentuje ten sam dziennik i stan obsługi.

## 7. Kontrakt API — szkic zasobów

Wersjonowany prefiks: `/api/router/v1`.

Odczyt:
- `GET /overview`
- `GET /interfaces`
- `GET /networks`
- `GET /sources`
- `GET /routes`
- `GET /capabilities`
- `GET /clients`
- `GET /connections`
- `GET /firewall/policies`
- `GET /events?cursor=...&limit=...`
- `GET /events/{eventId}`

Operacje:
- `POST /commands` — przyjmuje wyłącznie znane typowane komendy;
- `GET /commands/{commandId}` — stan i wynik operacji;
- `POST /events/{eventId}/acknowledge` — potwierdzenie obsługi;
- `POST /events/{eventId}/resolve` — oznaczenie rozwiązania, jeśli typ zdarzenia wspiera taki stan.

Strumień na żywo:
- SSE lub WebSocket po uwierzytelnieniu;
- komunikaty `event.created`, `event.updated`, `state.changed`, `command.updated`;
- obsługa reconnect i cursor/sequence, aby klient nie gubił zdarzeń.

API nie udostępnia endpointu typu `/shell`, dowolnego wykonania poleceń ani bezpośredniego zapisu do plików systemowych.

## 8. Tożsamość, sesje i role

Każde żądanie sterujące ma Principal z identyfikatorem sesji, kanałem (`WEB` lub `ANDROID`), rolą, zakresem uprawnień i czasem uwierzytelnienia. Autoryzacja odbywa się po stronie serwera, nie wyłącznie przez ukrywanie przycisków UI.

Wymagane: ochrona sesji, CSRF dla cookie-based web sessions, ograniczenie prób logowania, audyt zmian, bezpieczne przechowywanie sekretów i jawny opt-in dla dostępu zdalnego. Nie wystawiać administracyjnego API na WAN domyślnie.

## 9. Minimalny zestaw testów kontraktu

1. Dwa klienty (WWW i Android) widzą tę samą rewizję stanu.
2. Brak capability powoduje odrzucenie komendy bez próby wykonania.
3. Nieaktualne `expectedRevision` powoduje konflikt, nie ciche nadpisanie.
4. `APPLIED` wymaga potwierdzenia stanu po wykonaniu.
5. Błąd adaptera publikuje zdarzenie i nie udaje sukcesu.
6. Nieudany rollback publikuje zdarzenie CRITICAL i wskazuje stan niepewny.
7. Utrata połączenia klienta nie usuwa zdarzeń; cursor pozwala wznowić strumień.
8. Wysoka częstotliwość DROP jest agregowana.
9. Sekrety i wrażliwe identyfikatory są usuwane z logów i payloadów zdarzeń.
10. Zwykły Firewall dashboard/Caddy nie jest raportowany jako SYSTEM_NETFILTER.

## 10. Kolejność implementacji wynikająca z kontraktu

1. Typy bazowe, identyfikatory, revision i DataSource.
2. Interface Manager tylko do odczytu.
3. Event Service + trwała historia i testy cursor.
4. API read-only oraz wspólne modele WWW/Android.
5. Powiadomienia Androida i live events w WWW.
6. Komendy bezpieczne/niezmieniające systemu, następnie adaptery ROOT/SYSTEM w trybie dry-run.
7. Jedna operacja systemowa na raz, z testami urządzeniowymi, audytem i planem odzyskiwania.

Ten dokument jest kontraktem projektowym. Nazwy i typy mogą zostać dopasowane do konwencji repozytorium podczas implementacji, ale semantyka bezpieczeństwa i rozdzielenie modeli powinny zostać zachowane.

## 11. Model WAN, SIM, modemów i interfejsów udostępniania

### 11.1 Rozdzielenie tożsamości

RouterCore musi przechowywać osobne encje i relacje dla:
- **SimSlot** — fizyczny slot/port, indeksowany przez platformę; stan karty, np. `ABSENT`, `LOADED`, `READY`, `UNKNOWN`;
- **Subscription** — Android `subscriptionId`, operator i dozwolone metadane; subId nie jest indeksem slotu;
- **ModemEndpoint** — logiczny modem/phoneId i możliwości raportowane przez platformę;
- **PhysicalSource** — fizyczne źródło łączności, np. konkretna karta/modem;
- **AndroidNetwork** — obiekt `android.net.Network`;
- **KernelInterface** — netdev z dynamiczną nazwą;
- **WanCandidate** — źródło potencjalnego uplinku wraz z oceną dostępności i walidacji.

Powiązania między tymi encjami mają kardynalność i pewność jawnie opisane. Nie wolno wnioskować slotu z `subscriptionId`, modemu z nazwy `rmnet*` ani aktywnego Internetu z samego faktu obecności interfejsu.

### 11.2 Minimalne modele

**SimSlot**
- `slotIndex: Int`
- `state: ABSENT | LOADED | READY | PIN_REQUIRED | PUK_REQUIRED | ERROR | UNKNOWN`
- `subscriptionIds: Set<SubscriptionId>`
- `observedAt: Instant`
- `source: DataSource`

**ModemEndpoint**
- `phoneId: Int`
- `logicalModemId: String?`
- `slotIndex: Int?`
- `state: AVAILABLE | ENABLED | DISABLED | UNKNOWN`
- `capabilities: Set<CapabilityId>`
- `observedAt: Instant`

**WanCandidate**
- `sourceId: SourceId`
- `networkId: NetworkId?`
- `interfaceId: InterfaceId?`
- `kind: CELLULAR | WIFI_UPSTREAM | USB_UPSTREAM | VPN | ETHERNET | OTHER`
- `internetValidated: Boolean?`
- `isDefault: Boolean?`
- `priority: Int?`
- `state: AVAILABLE | CONNECTED | VALIDATED | DEGRADED | LOST | UNKNOWN`
- `mappingConfidence: CONFIRMED | PROBABLE | UNKNOWN`

Identyfikatory ICCID/IMSI i pełne numery abonenta nie są wymagane w modelu. Jeśli platforma wymaga ich chwilowo do mapowania, pozostają w pamięci procesu, są maskowane w diagnostyce i nie trafiają do logów/eventów.

### 11.3 Routing i forwarding

Topologia ma wspierać wiele kandydatów WAN i wiele interfejsów DOWNLINK. Model rozdziela:
- wybór aktywnego WAN;
- priorytety i polityki wyboru;
- failover;
- policy routing / routing per klient lub klasa ruchu, jeśli system to umożliwia;
- forwarding między WAN i DOWNLINK;
- NAT oraz firewall pakietowy;
- routing pomiędzy segmentami LAN.

Nie zakładać agregacji dwóch łączy LTE ani jednoczesnego użycia obu modemów dla jednego przepływu. Multi-WAN może oznaczać wybór/failover lub rozdział różnych przepływów — dokładna semantyka zależy od modemu, Androida, kernela i adaptera. Każda funkcja ma osobną capability i test urządzeniowy.

### 11.4 Downlink i transporty

**DownlinkInterface** opisuje drogę udostępniania:
- `transport: WIFI | BLUETOOTH | USB | ETHERNET | OTHER`;
- `mode: AP_TETHERING | PAN_TETHERING | USB_TETHERING | GADGET | BRIDGE | PROXY | UNKNOWN`;
- `state: AVAILABLE | ENABLED | CONNECTED | DISABLED | BLOCKED | UNKNOWN`;
- `clientVisibility: FULL | PARTIAL | NONE | UNKNOWN`;
- `capabilityIds: Set<CapabilityId>`.

Proxy aplikacyjny nie jest równoważny IP forwarding/NAT. Klienci proxy muszą być oznaczeni jako ruch PROXY; forwarding klientów tetheringu jako FORWARDED, jeśli źródło danych pozwala je rozróżnić.

### 11.5 USB — sieć i urządzenia danych

USB jest jednocześnie możliwym transportem sieciowym i osobną magistralą urządzeń. RouterCore nie może scalać tych zastosowań.

- **USB networking:** tethering/gadget (np. RNDIS/NCM, zależnie od urządzenia), upstream lub downstream; wymaga osobnego mapowania netdev i capabilities.
- **USB host:** wykrywanie podłączonych urządzeń, pamięci masowych i innych telefonów; informacje o klasie urządzenia, stanie montowania i dostępie tylko w zakresie dozwolonym przez system.
- **USB peripheral/device:** tryb, w którym telefon udostępnia funkcje urządzenia USB hostowi; dostępność funkcji zależy od kontrolera i konfiguracji OEM.
- **File bridge / NAS:** opcjonalna usługa udostępniania i pośredniczenia w transferze plików. To osobny moduł Storage/File Service z autoryzacją, zakresem udostępnienia i audytem, nie funkcja Router NAT.

### 11.6 Poziomy dostępu i zachowanie

Capabilities sprawdzamy osobno dla każdej operacji i transportu. Przykładowo odczyt stanu SIM może być dostępny, podczas gdy wybór danych SIM, włączenie tetheringu, modyfikacja tras lub montowanie nośnika mogą wymagać innych uprawnień. Root jest docelowym środowiskiem szerszej kontroli, ale nie omija ograniczeń sprzętowych, firmware, HAL, SELinux ani usług systemowych.

Każda operacja zmieniająca routing lub udostępnianie wymaga: preflight capabilities, walidacji topologii, jawnego planu, autoryzacji, wykonania przez adapter, ponownego odczytu stanu, zdarzenia audytowego i — gdy to możliwe — rollbacku.

