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

## Da portare nella RFC-005

- §5 dice che il servizio non si ferma con «un incidente irrisolto». Nel codice contano solo gli incidenti di un dispositivo: `ALERT_PATH_COMPROMISED` riguarda il telefono e, senza dispositivi abilitati, terrebbe il servizio attivo senza nulla da seguire.
- §14: manca il modulo `simulated-transport`.

## Limiti

- Provato solo sulla JVM (Robolectric), mai su un telefono: avvio del servizio, notifica, schermata e terminazioni sono da verificare.
- Non è il monitoraggio di M2: niente ripartenza dopo un riavvio, niente attivazione automatica.
- Presa visione e attestazione non hanno ancora un comando nell'interfaccia; un incidente si chiude disabilitando il monitoraggio.
- Dopo la morte del processo il dispositivo simulato riparte con lo stato della seduta sconosciuto.
