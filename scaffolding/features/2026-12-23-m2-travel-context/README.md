# Feature: contesto di viaggio, traduzione (M2, passo 1)

- **Stato:** concluso, da revisionare
- **Data apertura:** 2026-12-23
- **Repo / moduli coinvolti:** nido-android (`travel-context`)
- **RFC e requisiti:** RFC-005 §6.3; RFC-003 §5.5; AND-023, H-34
- **Test di accettazione coperti:** AND-T44, solo per la parte pura (sorgente persa)

## Obiettivo

Tradurre attività e velocità in `PhoneMotion` senza Android, così le regole si provano sulla JVM prima delle misure su strada.

## Decisioni prese

| Data | Decisione | Motivo |
|---|---|---|
| 2026-12-23 | `IN_VEHICLE` con velocità sotto la soglia vale `STATIONARY` | Può essere una coda, o l'adulto che cammina con il riconoscimento in ritardo. Così il Core limita il rinvio con `vehicleStopToleranceMs`. Confermato dal curatore; RFC-005 §6.3 aggiornata |
| 2026-12-23 | Il solo `IN_VEHICLE` conta dopo letture ripetute | Una transizione isolata non riconferma il movimento (§6.3) |
| 2026-12-23 | L'incertezza della velocità conta sempre contro il viaggio | Un falso `VEHICLE_MOVING` ritarda un allarme critico (H-34) |
| 2026-12-23 | Riconferma solo se è arrivata una lettura nuova | Altrimenti un dato vecchio durerebbe di più nel Core |
| 2026-12-23 | Nessun valore predefinito nella policy | Si decide con le misure di M2 |

## Limiti

- Il modulo non è collegato all'app: mancano le sorgenti Android e i permessi (passo 5 di M2). Oggi il coordinatore invia solo `UNKNOWN`.
- Senza velocità, un riconoscimento fermo su `IN_VEHICLE` mentre l'adulto cammina dà ancora `VEHICLE_MOVING`: è il rischio residuo di H-34, da misurare (AND-T45).
