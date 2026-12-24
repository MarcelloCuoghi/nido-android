# Feature: build Android e archivio dello stato (M1, prima parte)

- **Stato:** concluso, da revisionare
- **Data apertura:** 2026-12-23
- **Repo / moduli coinvolti:** nido-android (`android-runtime/recovery`); opennest-core (`AuditFormat`)
- **RFC e requisiti:** RFC-005 §10, §15 (M1); RFC-007 §3; ENG-003, ENG-014, ENG-016; H-30
- **Test di accettazione coperti:** nessun AND-T completo. Lato archivio, parte di ENG-T02 e di AND-T39 (posizione dei file)

## Obiettivo

Il build Gradle e i pezzi di `recovery` che servono per ospitare l'engine: `RoomStateStore`, identità del boot, causa della terminazione precedente.

## Decisioni prese

| Data | Decisione | Motivo |
|---|---|---|
| 2026-12-23 | AGP 8.13, Kotlin 2.0.21, Gradle 8.14.3 | Le stesse versioni di `opennest-core`, che si compila nello stesso build; AGP 9 richiede Gradle 9 |
| 2026-12-23 | SQLite incluso nell'app (`sqlite-bundled`) | Il gestore predefinito di Android cancella un database corrotto; una riga oltre 2 MB non si rilegge |
| 2026-12-23 | Journal `TRUNCATE`, `synchronous = FULL`, su ogni connessione | Un riavvio improvviso non deve perdere un commit già confermato. Room imposta il journal solo sulla prima connessione |
| 2026-12-23 | Un file segna che uno stato è esistito | Distingue il primo avvio da un database sparito o spostato (ENG-016) |
| 2026-12-23 | Quarantena solo per corruzione e contenuto non decodificabile; ultimi 3 database | Gli altri errori possono essere temporanei: si propagano e l'engine riprova |
| 2026-12-23 | Audit limitato alle ultime 20.000 voci | Limite di spazio, non una soglia di sicurezza |
| 2026-12-23 | Causa della terminazione cercata con il PID del processo precedente | La cronologia di Android conserva anche uscite più vecchie |
| 2026-12-24 | Gradle 9.9.4, AGP 9.5.3, Kotlin 2.5.0, KSP 2.3.16, coroutines 1.11.0, Compose BOM 2026.12.00, tutti insieme | Dipendono l'uno dall'altro: separati non compilano. `compileSdk` 37.1 lo richiede Compose; `targetSdk` resta 36, quindi le regole di Android 37 non si applicano. `opennest-core` si aggiorna subito dopo: un Kotlin vecchio non legge i moduli compilati con quello nuovo, il contrario sì |

## Limiti

- Provato solo sulla JVM (Robolectric, API 31 e 36), mai su un telefono: tempi di commit, spegnimento improvviso e cronologia di uscita reale sono da misurare.
- Se una versione più vecchia dell'app trova un database con uno schema Room più recente, `load()` lancia: l'engine non sovrascrive nulla, ma resta senza salvataggio.
- Un guasto permanente del disco ha lo stesso effetto. Lo snapshot lo dichiara (`persistenceDegraded`).
- La CI compila `opennest-core` da `master`: una modifica incompatibile del Core può rompere questo build.

## Prossimi passi di M1

Configurazione del runtime (tabelle proprie), `MonitoringCoordinator` con prontezza, `MonitoringService`, trasporto finto, app minima con `data_extraction_rules`.
