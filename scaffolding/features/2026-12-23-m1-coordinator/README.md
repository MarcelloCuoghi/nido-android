# Feature: coordinatore, prontezza e configurazione (M1, seconda parte)

- **Stato:** concluso, da revisionare
- **Data apertura:** 2026-12-23
- **Repo / moduli coinvolti:** nido-android (`monitoring-coordinator`, `recovery`)
- **RFC e requisiti:** RFC-005 §5, §6, §7.2, §10, §11, §15 (M1); AND-001, AND-014, AND-016, AND-018, AND-019, AND-022, AND-024; RFC-007 §3, §4.3
- **Test di accettazione coperti:** AND-T23, AND-T47. Lato runtime e con dispositivi simulati, parte di AND-T19 (M3)

## Obiettivo

`MonitoringCoordinator` ospita l'engine, gli invia configurazione, condizioni e collegamenti, e calcola la prontezza. `RoomConfigStore` conserva i dispositivi associati e il contatore `connectionId`.

## Decisioni prese

| Data | Decisione | Motivo |
|---|---|---|
| 2026-12-23 | Configurazione in un database distinto dallo stato di sicurezza | Una corruzione non coinvolge entrambi. Le regole comuni stanno in `DurableDatabase` |
| 2026-12-23 | Il ripristino dell'engine non aspetta la lettura della configurazione | Un allarme salvato riparte anche con una configurazione lenta o illeggibile |
| 2026-12-23 | Disattivazione: prima l'engine, poi il salvataggio, poi il collegamento | Un'interruzione a metà lascia il monitoraggio abilitato |
| 2026-12-23 | Se il flusso dell'adattatore finisce a collegamento attivo, il collegamento si chiude e si riapre | Un sensore `ON_CHANGE` resterebbe «corrente» senza più letture |
| 2026-12-23 | Identificazione ripetuta fino a 3 volte, ignorata se il collegamento cade | Una lettura fallita ha lo stesso esito di un firmware non supportato, che sospende il monitoraggio |
| 2026-12-23 | Un canale di notifica non ancora creato conta come bloccato | Non può consegnare nulla |
| 2026-12-23 | Ibernazione letta con `isAutoRevokeWhitelisted` e non con `PackageManagerCompat` | Con `minSdk` 31 basta l'API di piattaforma, senza una dipendenza in più |

## Prontezza e stato dell'engine

La tabella dei blocchi di §6.1 non copriva lo stato dell'engine. Scelta prudente, confermata dal curatore il 2026-12-23 e aggiunta alla RFC-005 §6.1:

- engine non in esecuzione, dispositivo non valutato o solo `RESEARCH_ONLY` → `UNAVAILABLE`;
- salvataggio degradato, stato perso, sessione con valutazione diversa da `MONITORING` → `DEGRADED`;
- configurazione non leggibile → `UNAVAILABLE`; persa → `SETUP_REQUIRED`.

Questi casi non hanno un `RuntimeBlocker`: l'interfaccia deve ricavare il motivo dallo snapshot dell'engine.

## Limiti

- Provato solo sulla JVM, con dispositivi simulati: nessun BLE e nessun telefono.
- `ALERT_TEST_NOT_PASSED` e `TRAVEL_CONTEXT_UNAVAILABLE` sono sempre presenti fino a M4 e M2; `PHONE_BATTERY_LOW` e `LOCATION_SERVICES_OFF` non sono ancora rilevati.
- Con una configurazione persa l'engine continua a valutare i dispositivi salvati, ma il runtime non si ricollega: serve una nuova associazione.
- Non c'è ancora la rimozione di un dispositivo. L'associazione CDM e le versioni degli adattatori si salvano da M2.
- Le attese tra i tentativi usano `delay`, che si ferma con il telefono in sospensione: si rivede in M3.
- L'avviso di ripresa di AND-016 richiede la consegna degli allarmi (M4).

## Prossimi passi di M1

`MonitoringService` (AND-T15), app minima con trasporto finto, canali di notifica e `data_extraction_rules` (AND-T39), log senza dati personali (AND-T40).
