# nido-android

App Android **Nido** e runtime di monitoraggio Android per OpenNest (RFC-005).

> Progetto sperimentale: non usarlo come protezione antiabbandono, né da solo né in aggiunta al dispositivo del produttore, e mai con un bambino a bordo (RFC-006 §6). Android può terminare processi, bloccare i servizi in foreground e sopprimere notifiche e audio: Nido non garantisce né un monitoraggio continuo né la consegna degli allarmi.

## Moduli

| Modulo | Ruolo (RFC-005) |
|---|---|
| `app/` | Interfaccia (Compose), configurazione guidata, schermata diagnostica |
| `android-runtime/monitoring-coordinator/` | `MonitoringCoordinator` (ospita `OpenNestEngine`, RFC-007), `ProtectionReadiness` con la tabella normativa, permessi, `Configure` (§1, §2, §6) |
| `android-runtime/companion-association/` | `CompanionDeviceManager`, eventi di presenza, `CompanionDeviceService`, fuori dal percorso d'allarme (AND-020); la scansione con `PendingIntent` è solo un segnale ausiliario (§4) |
| `android-runtime/ble-transport/` | Implementazione di `GattLink`: GATT, coda operazioni, `connectionId`, sottoscrizioni, riconnessione persistente, vitalità del collegamento e stato dell'adattatore Bluetooth (§7, AND-017…019) |
| `android-runtime/foreground-service/` | `MonitoringService` di tipo `connectedDevice`, `WakeDeadlineScheduler` (§5, §8.1) |
| `android-runtime/simulated-transport/` | Trasporto finto per M1 e per i test: dispositivi simulati, nessuna radio (§15) |
| `android-runtime/recovery/` | Boot, aggiornamento, cronologia di uscita e `RecoveryGap`, `RoomStateStore`, Direct Boot in valutazione (§8.2, §8.3, §10) |
| `android-runtime/notification-delivery/` | Canali `nido.monitoring`/`session`/`warning`/`critical`, audio `USAGE_ALARM` e vibrazione con conteggio per incidente, `PlatformAlarmDelivery`, test d'avviso (§9) |
| `android-runtime/diagnostics/` | Snapshot di salute, stato dell'ibernazione, esportazione redatta dei log (§10, §12) |
| `android-runtime/travel-context/` | Contesto di viaggio facoltativo: riconoscimento dell'attività o velocità della posizione tradotti in `PhoneMotion`; mai coordinate fuori dalla memoria del processo (§6.3, AND-023) |

Dipende da `opennest-core` (composite build `includeBuild("../opennest-core")`).

## Test

- **Test unitari** in `<modulo>/src/test/kotlin` (JVM, Robolectric dove serve).
- **Test strumentali** in `<modulo>/src/androidTest/kotlin`: permessi, canali di notifica, Room, ciclo di vita del servizio.
- **Scenari ADB** in `tools/adb/`: standby, terminazione del processo, revoca dei permessi (matrice AND-T01…47).
- **Periferica di prova** in `tools/test-peripheral/`: app di sviluppo che fa apparire un secondo telefono come dispositivo BLE generico, per le misure di M2.
- **Sonda di presenza** in `tools/presence-probe/`: registra quando Android segnala la periferica e se il servizio parte dal background.
- **Sonda di viaggio** in `tools/travel-probe/`: confronta le sorgenti del contesto di viaggio e salva solo totali. Usa Google Play services, che Nido non contiene.
- Le prove su telefoni reali usano solo carichi rappresentativi, mai un bambino, e mai un dispositivo usato come protezione reale (AND-013). I risultati vanno in `opennest-specs/docs/validation/results/`, nel formato di RFC-006 §10.

## Build

Servono un JDK 21, l'Android SDK (`local.properties` con `sdk.dir`, oppure `ANDROID_HOME`) e `opennest-core` clonato nella cartella accanto a questa.

```
./gradlew check
```

`minSdk` 31, `targetSdk` 36 (RFC-005 §3.2). `compileSdk` 37.1, richiesto da Compose. Gli altri moduli entrano in `settings.gradle.kts` quando hanno codice.

`./gradlew :app:assembleDebug` produce l'app della milestone M1: funziona **solo con dispositivi simulati**, suona e vibra solo per prova e non va usata come protezione.

Il carattere incluso, Atkinson Hyperlegible Next, ha licenza SIL Open Font License 1.1 (`app/src/main/assets/licenses/`).

## Contribuire

Segnalazioni, idee e contributi sono benvenuti: leggi [CONTRIBUTING.md](CONTRIBUTING.md) e il [Codice di condotta](CODE_OF_CONDUCT.md). Problemi di sicurezza o che possono causare un mancato allarme: **non** aprire una issue pubblica, segui [SECURITY.md](SECURITY.md).

## Rilasci

Versioni [SemVer](https://semver.org/lang/it/) `0.x`. Il [CHANGELOG](CHANGELOG.md) è generato automaticamente dai Conventional Commits; i rilasci li decide il curatore ([RELEASING.md](RELEASING.md)).

## Licenza

[Apache-2.0](LICENSE).
