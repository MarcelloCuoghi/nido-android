# nido-android

App Android **Nido** e runtime di monitoraggio Android per OpenNest (RFC-005).

> Prototipo sperimentale. Android può terminare processi, bloccare foreground service e sopprimere notifiche: Nido non garantisce monitoraggio continuo né consegna degli allarmi. Non sostituire l'app del produttore.

## Moduli

| Modulo | Ruolo (RFC-005) |
|---|---|
| `app/` | UI (Compose), onboarding/setup wizard, schermata diagnostica |
| `android-runtime/monitoring-coordinator/` | `MonitoringCoordinator`, `ProtectionReadiness`, permessi e capability (§2, §6) |
| `android-runtime/companion-association/` | `CompanionDeviceManager`, scan filtrato con `PendingIntent` (§4) |
| `android-runtime/ble-transport/` | Scan, GATT, coda operazioni, subscription, reconnect (§7) |
| `android-runtime/foreground-service/` | `MonitoringService` di tipo `connectedDevice` (§5) |
| `android-runtime/recovery/` | Boot, package replaced, presence callback, gap di monitoraggio (§8) |
| `android-runtime/notification-delivery/` | Canali `nido.monitoring`/`warning`/`critical`, `PlatformAlarmDelivery` (§9) |
| `android-runtime/diagnostics/` | Health snapshot, export log redatto (§12) |

Dipende da `opennest-core` (composite build `includeBuild("../opennest-core")`).

## Test

- **Unit** in `<modulo>/src/test/kotlin` (JVM, Robolectric dove serve).
- **Instrumented** in `<modulo>/src/androidTest/kotlin`: permessi, canali di notifica, Room, lifecycle del service.
- **Scenari ADB** in `tools/adb/`: standby, process kill, revoca permessi (matrice AND-T01…24).
- I risultati delle prove su telefoni reali vanno in `opennest-specs/docs/validation/results/`.

## Build

_Da creare:_ `settings.gradle.kts`, version catalog, `minSdk` 26 provvisorio (RFC-005 §16).

## Contribuire

Segnalazioni, idee e contributi sono benvenuti: leggi [CONTRIBUTING.md](CONTRIBUTING.md) e il [Codice di condotta](CODE_OF_CONDUCT.md). Problemi di sicurezza o che possono causare un mancato allarme: **non** aprire una issue pubblica, segui [SECURITY.md](SECURITY.md).

## Rilasci

Versioni [SemVer](https://semver.org/lang/it/) `0.x`. Il [CHANGELOG](CHANGELOG.md) è generato automaticamente dai Conventional Commits; i rilasci li decide il curatore ([RELEASING.md](RELEASING.md)).

## Licenza

[Apache-2.0](LICENSE).
