# SIM Inventory & SIM History

> Status: wymaganie architektoniczne dla pełnego SIM Inventory / SIM History; pełna funkcja nie jest zaimplementowana. `main` ma jedynie ograniczone metadane subskrypcji i nie ustanawia trwałej historii kart ani wiarygodnego mapowania SIM ↔ slot ↔ modem. Aktualny zakres read-only RouterCore opisuje [sekcja 13 audytu](AUDIT.md#13-weryfikacja-implementacji-na-main--2026-12-18). Nie zakładaj dostępności identyfikatorów, których Android nie udostępnia zwykłej aplikacji.

## Cel

Router ma prezentować zarówno bieżący inwentarz fizycznych slotów SIM/modemów, jak i historię wcześniej obserwowanych kart/subskrypcji. Rekord historyczny nie może znikać tylko dlatego, że Android przestał przypisywać go do aktywnego slotu.

To są dwa odrębne widoki i modele:
- **SIM Inventory** — stan bieżący: fizyczne sloty, wykryte karty/UICC, aktywne subskrypcje, modem i bieżące przypisania.
- **SIM History** — wcześniej obserwowane karty/subskrypcje oraz potwierdzone przypisania do slotów.

## Zasada nadrzędna: nie zgadujemy slotu

Rekord Androida z `simSlotIndex=-1` jest nieprzypisany. Sam w sobie nie dowodzi, w którym slocie karta była wcześniej używana.

Przypisanie historyczne do slotu można pokazać jako **LAST_KNOWN_SLOT** wyłącznie wtedy, gdy HomeDroid sam wcześniej zaobserwował i zapisał wiarygodne powiązanie konkretnej karty/subskrypcji z konkretnym slotem. W przeciwnym razie rekord pozostaje **UNASSIGNED / UNKNOWN**.

Przykład z audytu Galaxy A16:
- aktualny slot 1 (index 0): karta Play, stan LOADED;
- slot 2 (index 1): ABSENT;
- zachowany rekord T-Mobile z `simSlotIndex=-1`: rekord historyczny/nieprzypisany; nie wolno przedstawiać go jako ostatnio używanego w slocie 2 bez wcześniejszego potwierdzonego zapisu HomeDroid.

## Model prezentacji

### SIM Inventory

Dla każdego fizycznego slotu pokazywać niezależnie:
- stabilny indeks slotu i numer prezentacyjny (SIM 1, SIM 2 itd.);
- stan slotu/karty, np. LOADED, ABSENT, PIN_REQUIRED, PUK_REQUIRED, ERROR, UNKNOWN — zgodnie z rzeczywiście dostępnym źródłem;
- obecność obiektu UICC/karty, jeśli API ją udostępnia;
- przypisaną aktywną subskrypcję, operatora i dostępne identyfikatory;
- modem/port UICC, jeśli powiązanie jest potwierdzone;
- źródło danych, poziom pewności i czas ostatniej obserwacji.

Brak obiektu w `getUiccCardsInfo()` nie może powodować ukrycia fizycznego slotu. Liczba fizycznych slotów, stan slotu, obecność karty, obiekt UICC i aktywna subskrypcja to odrębne fakty.

### SIM History

Dla rekordu historycznego pokazywać, zależnie od dostępności:
- nazwę operatora/brand;
- identyfikator karty lub subskrypcji w zakresie, na jaki pozwalają uprawnienia;
- ostatni potwierdzony slot (`LAST_KNOWN_SLOT`) albo jawny brak przypisania;
- ostatni znany stan i czas obserwacji;
- pochodzenie informacji: obserwacja HomeDroid, bieżące API Androida albo niezweryfikowany rekord systemowy.

Przykładowy opis UI:
- `T-Mobile · ostatnio obserwowana w SIM 2 · [data]` — tylko gdy HomeDroid ma zapis potwierdzający tę relację.
- `T-Mobile · rekord historyczny · slot nieustalony` — gdy Android zwraca rekord bez wiarygodnego przypisania.

## Statusy relacji

- `CURRENT_SLOT` — karta/subskrypcja jest obecnie przypisana do slotu na podstawie aktualnego, wiarygodnego odczytu.
- `LAST_KNOWN_SLOT` — ostatni slot potwierdzony przez wcześniejszą obserwację HomeDroid; nie oznacza obecnej obecności karty.
- `UNASSIGNED` — rekord istnieje, ale nie ma potwierdzonego przypisania do slotu.
- `HISTORY_ONLY` — rekord zachowany wyłącznie jako historia, bez aktywnego przypisania.
- `UNKNOWN` — źródła są niepełne lub sprzeczne; nie wyciągać wniosków.

Statusy opisują relację rekordu do slotu, a nie stan radiowy modemu ani stan karty SIM.

## Gromadzenie historii przez HomeDroid

HomeDroid powinien zapisywać lokalną obserwację wtedy, gdy ma wystarczające dane do wiarygodnego powiązania karty/subskrypcji z fizycznym slotem. Minimalny rekord obserwacji powinien zawierać:
- czas obserwacji;
- wewnętrzny identyfikator rekordu karty/subskrypcji (preferować stabilny identyfikator dostępny w danym zakresie uprawnień);
- indeks fizycznego slotu;
- operatora i inne dostępne, niesekretne metadane;
- źródło danych oraz poziom pewności;
- informację, czy przypisanie było bezpośrednie, czy wywnioskowane — w tym drugim przypadku nie używać go do `LAST_KNOWN_SLOT` bez jawnej, zweryfikowanej reguły.

Historia ma być lokalna dla urządzenia, z kontrolą retencji i możliwością wyczyszczenia przez użytkownika. Nie wysyłać identyfikatorów SIM do zewnętrznych usług ani nie umieszczać ich w niepotrzebnych logach. Dostęp do wrażliwych identyfikatorów powinien być kontrolowany; szczegóły widoczności i maskowania ustalimy w modelu uprawnień UI.

## Zakres dalszego audytu — bez implementacji na tym etapie

Sprawdzić osobno publiczne API, poziomy uprawnień i rzeczywiste wyniki na Androidzie 17 / API 37:
- liczbę modemów i slotów oraz stan każdego slotu;
- IMEI/device identifiers per modem;
- ICCID, IMSI, MSISDN i dane SubscriptionInfo;
- MCC/MNC, operatora, stan SIM/USIM;
- UICC cards, ports, eUICC i profile;
- mapowanie slot ↔ modem ↔ port ↔ subscription;
- zachowanie po wyjęciu/włożeniu karty i po restarcie;
- ograniczenia zwykłej aplikacji, role, special access, uprawnienia systemowe i różnice OEM.

Nie zakładać, że `READ_PHONE_STATE` zapewnia dostęp do wszystkich identyfikatorów. Każde pole w inwentarzu powinno mieć źródło, warunek dostępu i stan dostępności.

## Kolejność

1. Dokończyć read-only audyt publicznych API i uprawnień.
2. Zweryfikować odczyty na fizycznym Galaxy A16, w tym oba sloty i cykl wyjęcia/włożenia karty.
3. Zdefiniować model danych Inventory/History oraz lokalną retencję.
4. Dopiero potem implementować kolektor obserwacji i prezentację UI.
5. Operacje zarządzania SIM/eSIM rozpatrywać oddzielnie; nie mieszać ich z inwentaryzacją i historią.
