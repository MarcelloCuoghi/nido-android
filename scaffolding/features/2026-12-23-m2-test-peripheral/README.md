# Feature: periferica di prova (M2, passo 2)

- **Stato:** concluso, da revisionare
- **Data apertura:** 2026-12-23
- **Repo / moduli coinvolti:** nido-android (`tools/test-peripheral`)
- **RFC e requisiti:** RFC-005 §4.1, §4.5; AND-013
- **Test di accettazione:** nessuno coperto; serve a misurare AND-T16, AND-T36, AND-T37

## Decisioni prese

| Data | Decisione | Motivo |
|---|---|---|
| 2026-12-23 | App separata in `tools/`, non un modulo del runtime | Nido non deve mai contenere un dispositivo finto che trasmette |
| 2026-12-23 | Server GATT con una caratteristica cifrata | La presenza CDM cerca l'indirizzo del dispositivo. Quello di un telefono cambia e il sistema lo risolve solo dopo l'accoppiamento (documentazione di `startObservingDevicePresence`, verificata il 2026-12-23) |
| 2026-12-23 | Trasmette solo a schermata aperta | In secondo piano il sistema può congelare il processo: si misurerebbe quello, non la presenza |
| 2026-12-23 | `minSdk` 27 | Può girare su un secondo telefono più vecchio di quelli supportati da Nido |

## Verifiche

- Pixel 9a, Android 17, 2026-12-23: accensione, spegnimento a tempo e a comando, arresto uscendo dalla schermata.
- Non ancora provati: ricezione da un altro telefono, accoppiamento, altri modelli.
