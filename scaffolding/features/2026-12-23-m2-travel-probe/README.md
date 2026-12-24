# Feature: sonda di viaggio (M2, passo 5)

- **Stato:** strumento pronto, **misure su strada da fare**; mai provato su un telefono
- **Data apertura:** 2026-12-23
- **Repo / moduli coinvolti:** nido-android (`tools/travel-probe`)
- **RFC e requisiti:** RFC-005 §6.3; AND-013, AND-023, H-34
- **Test di accettazione:** nessuno coperto; prepara AND-T45, AND-T46 e il ritardo di AND-T43

## Decisioni prese

| Data | Decisione | Motivo |
|---|---|---|
| 2026-12-23 | Google Play services solo in questa app | Approvato dal curatore. Se entra in Nido si decide con le misure |
| 2026-12-23 | Velocità dal GPS della piattaforma, non dal servizio di Google | Un candidato deve poter funzionare senza Google Play services |
| 2026-12-23 | Si salvano solo totali | La sequenza delle categorie descrive gli spostamenti di una persona (§6.3) |
| 2026-12-23 | Un valore non riconfermato scade come nel Core | Si misura ciò che il Core userebbe davvero |
| 2026-12-23 | Servizio di tipo `location`, avviato dalla schermata | La posizione è un permesso «mentre è in uso» |
| 2026-12-23 | `play-services-location` 21.3.0 | La 21.4.0 è compilata con Kotlin 2.3: il nostro 2.0.21 non la legge. Si aggiorna insieme a Kotlin |
| 2026-12-24 | Kotlin 2.5.0 | Il limite sulla 21.4.0 non c'è più: la propone Dependabot |

## Da tenere presente per la decisione

- **Avvio dal background.** Un servizio `location` avviato dal background richiede anche il permesso di posizione in background (documentazione ufficiale, 2026-12-23). Con l'attivazione automatica la velocità dal GPS costa quindi un permesso in più, molto invasivo e soggetto a revisione su Play. Il riconoscimento dell'attività non chiede la posizione.
- Il riconoscimento dell'attività non esiste sui telefoni senza Google Play services: lì il contesto resta `UNKNOWN` e vale l'allarme critico.
- I timer si fermano a CPU sospesa: nella prova lo si vede in `riconferma_max_s`.
