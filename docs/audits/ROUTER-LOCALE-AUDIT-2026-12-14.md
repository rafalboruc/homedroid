# Router — audyt integracji lokalizacji HomeDroid

Data: 2026-12-14
Zakres: wyłącznie audyt lokalizacji Routera.
Status: pozytywny — test praktyczny zaliczony.

## 1. Założenia architektoniczne

- Router korzysta z istniejącego mechanizmu lokalizacji HomeDroid.
- Nie tworzymy drugiego LocaleCore ani osobnego przełącznika języka.
- Polski słownik Routera pozostaje niezależny od natywnej listy języków aplikacji.
- Nie rozszerzamy natywnego LocaleCore tylko na potrzeby Routera.
- Zmiany lokalizacji Routera nie powinny wpływać na pozostałe moduły dashboardu.

## 2. Ustalenia dotyczące LocaleCore

- LocaleCore oferuje SYSTEM, ENGLISH, PORTUGUESE_BRAZIL,
  ARABIC, TRADITIONAL_CHINESE, SPANISH i RUSSIAN.
- Polski nie należy do natywnej listy offered.
- Nieobsługiwane preferencje są normalizowane do SYSTEM.
- AppLocale.wrap() stosuje kontekst językowy dla obsługiwanych
  języków, a dla SYSTEM może pozostawić bazowy kontekst Androida.
- MobileActivity wykrywa zmianę Config.language i wykonuje recreate().

Nie ma potrzeby modyfikowania tych mechanizmów dla Routera.

## 3. Przekazywanie języka do WebView

DashboardActivity:
- pobiera język z resources.configuration.locales[0];
- przekazuje go do osadzonego dashboardu przez parametr appLocale;
- nie przekazuje appLocale przy otwieraniu dashboardu w zewnętrznej
  przeglądarce.

Router w dashboard.html:
- routerLocale() odczytuje appLocale, jeśli parametr jest obecny;
- rozpoznaje polski i wybiera routerCopy.pl;
- w przypadku braku parametru korzysta z języka przeglądarki
  przez moduleConnectionLocale().

Dzięki temu osadzony WebView respektuje kontekst aplikacji,
a zewnętrzna przeglądarka zachowuje własne ustawienia języka.

## 4. Test praktyczny

Konfiguracja testowa:
- język systemu Android: polski;
- język HomeDroid: SYSTEM;
- urządzenie: SM-A165F.

Wynik:
- Router w osadzonym dashboardzie wyświetla język polski;
- Router w zewnętrznym dashboardzie wyświetla język polski.

Wniosek: obecna integracja działa zgodnie z założeniami.
Test praktyczny zaliczony.

## 5. Testy automatyczne

LocaleCoreTest obejmuje:
- normalizację preferencji;
- mapowanie języków;
- zachowanie SYSTEM;
- listę oferowanych języków;
- obsługę języków nieobsługiwanych.

Polski nie jest testowany jako natywny język LocaleCore,
ponieważ nie należy do jego listy offered.

## 6. Obserwacje UI do osobnego backlogu

Podczas testu Routera zauważono:
- powtórzoną informację „Internet — Wybrano” przy SIM 1;
- powtórzoną sekcję „Sprzęt Wi-Fi”;
- część statusów technicznych pozostaje po angielsku
  (np. CELLULAR, UP, DISABLED, APP_API, USER_CONSENT);
- nazwy interfejsów i identyfikatory (rmnet0, rmnet1, swlan0)
  powinny pozostać nazwami technicznymi;
- opis ograniczeń dostępu do konfiguracji MMS można uprościć;
- deklaracje standardów Wi-Fi wymagają osobnej weryfikacji
  względem danych Androida i sterownika.

Są to obserwacje prezentacji danych, niezwiązane z poprawnością
integracji lokalizacji.

## 7. Decyzja

Audyt integracji lokalizacji Routera zamknięty pozytywnie.

Nie wprowadzać zmian do LocaleCore, Config.language ani
natywnego mechanizmu AppLocale w ramach dalszych prac nad
polskim słownikiem Routera.

Przyszłe poprawki lokalizacji ograniczać do Routera i jego
własnego słownika.
