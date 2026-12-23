# Feature: servizio in foreground e app minima (M1, terza parte)

- **Stato:** concluso, da revisionare
- **Data apertura:** 2026-12-23
- **Repo / moduli coinvolti:** nido-android (`foreground-service`, `simulated-transport`, `app`, `monitoring-coordinator`)
- **RFC e requisiti:** RFC-005 §4.5, §5, §9.1, §12, §15 (M1); AND-001, AND-003, AND-007, AND-015, AND-022
- **Test di accettazione coperti:** AND-T15; AND-T39 (regole e posizione dei file); AND-T40 (log e file: l'esportazione non esiste ancora)

## Obiettivo

Un'app installabile che ospita il runtime con dispositivi simulati: associazione, conferma, abilitazione, sessione, perdita del collegamento, disattivazione.

## Decisioni prese

| Data | Decisione | Motivo |
|---|---|---|
| 2026-12-23 | Consegna degli allarmi assente: ogni richiesta è `BLOCKED` | Arriva in M4; accettarla per finta nasconderebbe il limite. L'app lo scrive in evidenza |
| 2026-12-23 | Scadenze con un timer del processo | Wake lock e allarmi esatti arrivano in M4. A schermo spento possono slittare (H-20) |
| 2026-12-23 | Il servizio parte solo con l'app visibile; un rifiuto diventa `BACKGROUND_RESTRICTED` e non si riprova dal background | RFC-005 §4.5, AND-T15 |
| 2026-12-23 | Senza `BLUETOOTH_CONNECT` il servizio non parte nemmeno | `startForeground` lancerebbe a servizio già avviato |
| 2026-12-23 | Il manifest dichiara solo i permessi usati in M1 | Gli altri entrano con le parti che li usano |
| 2026-12-23 | Compose BOM 2025.05.01 | Compatibile con Kotlin 2.0.21 e `compileSdk` 36 |
| 2026-12-23 | Stile e schermate dai mockup approvati dal curatore: variante A, a schede | La variante B, a fasce, è stata scartata |
| 2026-12-23 | Un rischio critico riporta allo stato da qualunque schermata; le sezioni restano raggiungibili | Nella simulazione serve tornare ai comandi per riavvicinare il telefono |
| 2026-12-23 | «Ho visto» e verifica di persona sono comandi separati; il secondo passo si chiude solo quando il Core non ha più incidenti del dispositivo | ALM-015; un rifiuto non deve sembrare riuscito |
| 2026-12-23 | Nido apre le impostazioni ma non le cambia, nemmeno il volume | RFC-005 §9.2 |
| 2026-12-23 | Carattere Atkinson Hyperlegible Next incluso nell'app | Leggibilità; licenza SIL OFL 1.1 in `app/src/main/assets/licenses/` |

## Da portare nella RFC-005

- §5 dice che il servizio non si ferma con «un incidente irrisolto». Nel codice contano solo gli incidenti di un dispositivo: `ALERT_PATH_COMPROMISED` riguarda il telefono e, senza dispositivi abilitati, terrebbe il servizio attivo senza nulla da seguire.
- §14: manca il modulo `simulated-transport`.

## Limiti

- Sul Pixel 9a (Android 17) verificati installazione, avvio, servizio in foreground `connectedDevice` e schermata di attestazione. Restano da provare terminazioni, schermo spento a lungo e altri telefoni.
- Non è il monitoraggio di M2: niente ripartenza dopo un riavvio, niente attivazione automatica.
- Dopo la morte del processo il dispositivo simulato riparte con lo stato della seduta sconosciuto.
