# HomeDroid Router — USB, urządzenia zewnętrzne i usługi plikowe

> Status: kierunek produktowy i plan audytu. Dokument nie deklaruje, że wszystkie funkcje są dostępne na każdym telefonie. Najpierw inwentaryzacja read-only i weryfikacja uprawnień na urządzeniu docelowym.

## Cel

HomeDroid Router ma zarządzać nie tylko łącznością sieciową telefonu, ale również urządzeniami podłączanymi do jego interfejsów oraz usługami, które te urządzenia udostępniają.

Telefon może pełnić kilka ról:
- **USB HOST** — przyjmuje urządzenia, np. pendrive, SSD/HDD, czytnik kart, drugi telefon, aparat, klawiaturę, mysz lub adapter sieciowy;
- **USB DEVICE / PERIPHERAL** — sam jest urządzeniem podłączonym do komputera, NAS-a lub innego hosta;
- **NETWORK GATEWAY** — przekazuje łączność przez Wi-Fi hotspot, USB tethering, Bluetooth lub inne dostępne interfejsy;
- **FILE SERVER / NAS** — udostępnia wybrane zasoby pamięci klientom sieciowym;
- **FILE TRANSFER HUB** — pośredniczy w przesyłaniu plików między pamięcią telefonu, nośnikami USB i klientami HomeDroid.

Rzeczywista rola zależy od kontrolera USB, trybu portu, kabla/adaptera, zasilania, Androida, producenta i uprawnień aplikacji.

## Zakres funkcjonalny

### 1. USB inventory

Read-only wykrywanie i prezentacja:
- podłączenia/odłączenia urządzeń oraz czasu obserwacji;
- trybu host/peripheral i dostępnej roli portu, jeśli system ją ujawnia;
- producenta, produktu, klasy urządzenia, VID/PID, interfejsów i endpointów — w zakresie udostępnionym przez Android USB Host API;
- obsługiwanych protokołów/klas, np. mass storage, MTP/PTP, HID, CDC/network;
- stanu zasilania i ograniczeń OTG, jeśli można je wiarygodnie odczytać;
- wymaganych zgód użytkownika i poziomu dostępu.

Nie zakładamy, że każdy telefon obsługuje USB host, USB peripheral, OTG, USB Ethernet lub wszystkie klasy urządzeń. Samo wykrycie urządzenia nie oznacza prawa do jego obsługi.

### 2. External storage

Dla nośników, które Android rzeczywiście udostępnia:
- nazwa/etykieta, typ i identyfikator woluminu;
- pojemność, wolne/zajęte miejsce, stan i dostępność;
- system plików, jeśli system go ujawnia;
- lokalizacja/źródło (USB, microSD, pamięć współdzielona, provider dokumentów);
- uprawnienia odczytu/zapisu i zakres przyznanej zgody;
- powiązanie z usługami, które aktualnie używają danego woluminu.

Przeglądanie i operacje na plikach mają korzystać z istniejących mechanizmów HomeDroid oraz Android Storage Access Framework. Nie zakładamy, że zwykła aplikacja może montować, odmontowywać, formatować lub naprawiać dowolny system plików. Takie operacje wymagają osobnego audytu i mogą być niedostępne bez uprawnień systemowych/root.

### 3. Other USB devices

Rozpoznawanie i klasyfikacja urządzeń, które nie są magazynem:
- drugi telefon/tablet (MTP/PTP lub inne udostępnione tryby);
- aparat/fotograficzne PTP;
- adapter Ethernet/USB network;
- HID: klawiatura, mysz i kontrolery;
- audio, serial/CDC i urządzenia specjalizowane.

Router ma prezentować wykryte możliwości, nie udawać uniwersalnego menedżera wszystkich klas USB. Dostęp do interfejsu urządzenia wymaga osobnej obsługi klasy/protokołu i zgody, jeśli Android jej wymaga.

### 4. Phone ↔ NAS over USB

Należy rozróżnić:
- telefon podłączony do NAS jako urządzenie MTP/PTP;
- telefon udostępniający pamięć w trybie USB, który NAS potrafi obsłużyć;
- NAS podłączony do telefonu jako USB host i udostępniający nośnik;
- połączenie sieciowe przez USB tethering/RNDIS lub USB Ethernet.

MTP nie jest tym samym co klasyczny USB Mass Storage. To, czy NAS potrafi przeglądać telefon, zależy od obsługiwanych trybów i protokołów po obu stronach. Router ma wykrywać i jasno opisywać aktywny tryb; nie może obiecywać, że każdy NAS zobaczy pamięć telefonu jako zwykły dysk USB.

### 5. Storage & File Services — telefon jako NAS

Docelowo administrator może wybrać do udostępnienia konkretne katalogi/zasoby z:
- pamięci współdzielonej telefonu;
- kart microSD;
- pamięci USB;
- innych źródeł dokumentów, którym użytkownik przyznał dostęp.

Kandydaci na protokoły/usługi:
- SMB — kompatybilność z komputerami i NAS;
- WebDAV — dostęp do zasobów przez sieć;
- SFTP/SSH — bezpieczny transfer i zarządzanie plikami;
- HTTP/HTTPS — pobieranie i wysyłanie przez przeglądarkę oraz klienta HomeDroid.

Nie wybieramy jeszcze jednego protokołu jako obowiązkowego. Router ma integrować istniejące usługi HomeDroid i pokazywać ich stan, endpoint, zakres udostępnienia, uprawnienia oraz klientów.

### 6. File Transfer Hub — wysyłanie plików do klientów

Docelowe przepływy:
- telefon → wybrany klient LAN/Wi-Fi;
- USB storage → wybrany klient;
- klient → telefon lub USB storage;
- telefon ↔ telefon / sparowane urządzenia HomeDroid;
- NAS ↔ telefon, jeżeli dostępny protokół pozwala na transfer.

Transfer wymaga jawnego wyboru źródła, celu i zakresu danych, autoryzacji odbiorcy, kontroli dostępu oraz raportowania postępu i wyniku. Nie wolno wysyłać plików do urządzeń w sieci bez świadomego wskazania celu i zgody administratora/odbiorcy.

## Integracja z istniejącym HomeDroid — bez dublowania

Repozytorium ma już funkcje związane z plikami i magazynami, m.in.:
- `Storage.kt` / `StorageCore.kt` — istniejący obszar magazynów;
- `FileBrowser.kt` — przeglądanie plików;
- SSH/SFTP — transfer i dostęp do plików;
- FileX — udostępnianie plików i WebDAV;
- Direct Share — transfery między przeglądarkami/klientami;
- Cluster — transfer plików między sparowanymi telefonami;
- istniejące moduły NAS i obsługa nośników USB.

Router nie ma tworzyć równoległego File Managera, kolejnego serwera NAS ani drugiego mechanizmu transferu. Jego rolą jest **inwentaryzacja, korelacja, kontrola dostępności, prezentacja topologii i orkiestracja istniejących usług**. Brakującą funkcję można dodać jako osobny adapter/usługę dopiero po audycie istniejących komponentów.

## Model architektoniczny

Oddzielne obiekty:
- `UsbPort` — fizyczny port/rola/stan, jeżeli Android go ujawnia;
- `UsbDevice` — podłączone urządzenie i jego deskryptory;
- `UsbInterface` — interfejs/klasa urządzenia;
- `StorageVolume` — wolumin/nośnik udostępniony przez Androida;
- `DocumentTreeGrant` — zgoda SAF na konkretny zasób;
- `FileService` — istniejąca usługa udostępniania/transferu;
- `TransferSession` — źródło, cel, postęp, wynik i autoryzacja.

Każdy obiekt powinien zawierać źródło danych, czas obserwacji, poziom pewności i poziom dostępu. Nie utożsamiamy urządzenia USB z woluminem pamięci ani z usługą plikową. Jedno urządzenie może udostępniać wiele interfejsów, a nie każde urządzenie USB jest magazynem.

Capabilities dla operacji powinny używać wspólnego modelu Routera, np.:
- `OBSERVE` — wykrycie i odczyt;
- `APP_API` — publiczne API Androida;
- `USER_CONSENT` — zgoda użytkownika / SAF / USB permission;
- `SYSTEM` / `ROOT` — uprawnienia uprzywilejowane;
- `UNAVAILABLE` — brak wsparcia lub dostępu.

## Bezpieczeństwo i niezawodność

- Domyślnie audyt i inwentarz są read-only.
- Nie wykonujemy automatycznego formatowania, kasowania, naprawiania ani odmontowywania nośników.
- Operacje zapisu/usuwania wymagają jawnego wskazania zasobu i potwierdzenia.
- Nie odłączamy woluminu, gdy korzysta z niego aktywna usługa lub transfer.
- Obsługujemy odłączenie kabla/nośnika w trakcie transferu i raportujemy częściowy wynik.
- Ograniczamy ekspozycję plików do wybranych katalogów; nie udostępniamy całej pamięci telefonu domyślnie.
- Dostęp do usług plikowych wymaga uwierzytelnienia i kontroli klientów; nie otwieramy automatycznie dostępu z WAN.
- Rejestrujemy zdarzenia urządzeń i transferów, ale nie zapisujemy treści plików ani sekretów w logach.
- Prezentujemy ograniczenia zasilania USB/OTG i nie zakładamy, że telefon może zasilić dowolny dysk.

## Kolejność audytu i wdrożenia

1. **Read-only audit USB** — UsbManager, lista urządzeń, deskryptory, klasy, zgody, attach/detach, role host/peripheral.
2. **Read-only storage audit** — StorageManager, StorageVolume, SAF, obecne mounty i istniejące źródła danych HomeDroid.
3. **Protocol audit** — MTP/PTP, mass storage, USB networking/RNDIS, USB Ethernet; osobno telefon jako host i jako peripheral.
4. **Existing services correlation** — Storage, FileBrowser, SSH/SFTP, FileX/WebDAV, Direct Share, Cluster i NAS modules; wskazać co już działa, czego brakuje i gdzie Router ma integrować.
5. **Device-level tests** — Galaxy A16 i rzeczywiste urządzenia: pendrive, dysk z własnym zasilaniem, telefon, adapter USB Ethernet oraz NAS, jeśli dostępny.
6. **Capability matrix** — osobno dla wykrywania, odczytu, zapisu, udostępniania i operacji administracyjnych.
7. Dopiero po audycie: UI, kontrola usług i transfery. Każda operacja ma być potwierdzona rzeczywistym wynikiem.

## Aktualna decyzja

USB & Device Management oraz Storage & File Services stają się częścią docelowego zakresu HomeDroid Router. Najpierw kontynuujemy rozpoczęty audyt sieci/SIM; audyt USB jest kolejnym obszarem read-only. Nie zmieniamy teraz działającego kodu Routera i nie dodajemy atrap kontrolek.
