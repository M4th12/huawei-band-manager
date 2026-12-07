# Huawei Band Manager

App Android in **Kotlin + Jetpack Compose (Material You)** per monitorare il segnale radio e gestire bande LTE, modalità di rete e stato dei router Huawei HiLink (4G/4G+/5G CPE) tramite le API `/api/*`, basata sulla logica di **Miononno** (`v5.0`).

## Funzionalità principali

- **Dashboard Segnale & Cella**:
  - Metriche **RSRP**, **RSRQ**, **SINR** (e **NR RSRP/RSRQ/SINR** sui router 5G) con grafici sparkline a 30 campioni.
  - Badge **4G / 4G+ / 5G NR**, banda principale, larghezza di banda DL/UL, bande consentite, **RSSI**, stato antenne (`INT`/`EXT`), **eNB ID**, **Cell ID**, **PCI**, **TxPower** e frequenze DL/UL.
  - Collegamento diretto alla BTS su **LTE Italy** con normalizzazione PLMN italiani (`22201`, `22299`, `22250`).
- **Traffico & Velocità**: velocità DL/UL istantanea, tempo di connessione e traffico di sessione/totale.
- **Selezione Bande LTE (`/api/net/net-mode`)**:
  - Chip interattivi (`B1`–`B43`): tocco per attivare/disattivare, pressione prolungata per impostare la banda primaria (`m`) con blocco preliminare e attesa di aggregazione (2s).
  - Supporto espressioni personalizzate (`1+3+20`, `3m+1+7`, `AUTO`), **Force 4G** (`NetworkMode 03`) e **Preset rapidi** a 1 tap.
- **Modalità Rete**: lettura dinamica da `/api/net/net-mode-list` con selezione rapida (`Auto`, `Solo 4G`, `5G + 4G`, `Solo 5G`, `4G + 3G`, `Solo 3G`, `Solo 2G`).
- **Profili Router Multipli & Backup JSON**: salvataggio di più router con cambio rapido dalla barra superiore ed export/import della configurazione (`routers` + `presets`) in formato JSON (`huawei-band-backup.json`).
- **Autenticazione HiLink completa**: supporto sessioni con `SesTokInfo` / `csrf_token`, login `password_type=4` (SHA-256 + Base64), fallback Base64 e **SCRAM-SHA256** (`challenge_login` / `authentication_login`) per CPE 4G+/5G recenti, più riavvio remoto (`/api/device/control`).

## Struttura del progetto

- `app/src/main/java/it/huaweiband/manager/huawei/`
  - `HuaweiRouterClient.kt`: client HTTP OkHttp per autenticazione HiLink/SCRAM, polling XML, cambio bande, modalità rete e riavvio.
  - `HuaweiCrypto.kt`: funzioni crittografiche SHA-256, Base64 e SCRAM-SHA256.
  - `HuaweiBandUtils.kt`: parsing espressioni bande, decodifica bitmask esadecimali, parsing XML, calcolo eNB ID, formattazione metriche.
  - `HuaweiModels.kt`: modelli dati per profili, snapshot segnale, preset ed eccezioni API.
- `app/src/main/java/it/huaweiband/manager/data/`
  - `RouterPreferences.kt`: persistenza locale in `SharedPreferences` ed export/import backup.
  - `ConfigBackupCodec.kt`: serializzazione/parsing JSON pure-Kotlin.
- `app/src/main/java/it/huaweiband/manager/ui/`
  - `BandManagerViewModel.kt` & `BandManagerScreen.kt`: stato UI, polling automatico e interfaccia Compose Material 3 / Material You.

## Compilazione e Test

Requisiti: **JDK 17** e **Android SDK (API 35)**.

```bash
# Esegui tutti gli unit test (incluse simulazioni MockWebServer)
./gradlew testDebugUnitTest

# Compila l'APK debug
./gradlew assembleDebug
```

### Build Release firmata

Il progetto è configurato in `app/build.gradle.kts` per usare R8 (`isMinifyEnabled = true`, `isShrinkResources = true`) leggendo un file `keystore.properties` nella root (escluso da Git insieme a `keystore/`):

```properties
storeFile=keystore/huawei-release.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=YOUR_KEY_ALIAS
keyPassword=YOUR_KEY_PASSWORD
```

Poi compila con:

```bash
./gradlew assembleRelease
```

## Crediti

- Logica di gestione bande LTE e calcolo eNB ID/LTE Italy basata sullo [script](https://miononno.it/files/HUAWEI/latest/v5.0.min.js) `v5.0` di [Miononno](https://youtube.com/@miononno).
