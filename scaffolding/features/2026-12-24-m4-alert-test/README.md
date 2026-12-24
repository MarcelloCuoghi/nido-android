# Feature: prova dell'avviso (M4, passo 3)

- **Stato:** codice pronto, **mai provato su un telefono**
- **Data apertura:** 2026-12-24
- **Repo / moduli coinvolti:** nido-android (`app`, `foreground-service`, `notification-delivery`, `recovery`)
- **RFC e requisiti:** RFC-005 §9.5 nella revisione 0.4 (`opennest-specs` PR 20, testo da approvare); AND-027; H-33
- **Test di accettazione:** AND-T21

## Obiettivo

L'utente prova suono, vibrazione e notifica sullo stesso percorso di un allarme vero: allarme esatto, schermo spento, servizio avviato dal background. Superata la prova, il blocco `ALERT_TEST_NOT_PASSED` sparisce.

## Non-obiettivi

Prova dei contatti remoti, avviso a schermo intero, avvio dalla presenza CDM o dopo un riavvio.

## Come funziona

1. «Prova dell'avviso» in Configura. Senza le condizioni (nessun dispositivo abilitato, permessi, volume) non si avvia.
2. L'allarme si imposta quando l'app non è più visibile e si annulla se torna visibile.
3. All'allarme si ricontrollano schermo, app e servizio: se il percorso non è quello vero la prova non è valida e non suona.
4. Il servizio parte, l'avviso suona finché l'utente apre l'app, al massimo 45 secondi. Se la apre prima di 5 secondi la prova non è superata.
5. Tre domande separate. Superata solo con tre canali accettati e tre «sì».

## Decisioni prese

| Data | Decisione | Motivo |
|---|---|---|
| 2026-12-24 | Solo a monitoraggio disattivato, con conferma della percezione | Principio approvato dal curatore |
| 2026-12-24 | L'esito vecchio si cancella all'avvio della prova | Allarme mai scattato, processo terminato e domande senza risposta valgono come non superato |
| 2026-12-24 | App aperta prima di 5 s: non superata | Ad app visibile il suono può partire anche dove in background è bloccato |
| 2026-12-24 | L'ora prevista dell'allarme si salva | Un allarme in ritardo si riconosce anche in un processo nuovo |
| 2026-12-24 | Un'istanza a parte di `PlatformAlarmDelivery` | Stesso codice degli allarmi, ma gli esiti della prova non arrivano all'engine |
| 2026-12-24 | Un allarme non scattato, o scattato oltre 30 s dopo l'ora prevista, è un fallimento | Il telefono non lo farebbe scattare nemmeno per una scadenza vera |
| 2026-12-24 | Abilitare un dispositivo ferma prima la prova | Un allarme vero non deve confondersi con la prova |
| 2026-12-24 | Il servizio vive finché dura la prova | Senza dispositivi si fermerebbe subito (§5) |

## Questioni aperte

- **Tempi.** 30 s di attesa, 30 s di tolleranza, 5 s minimi e 45 s massimi sono di simulazione. L'attesa deve superare il periodo in cui Android considera l'app ancora visibile: da misurare.
- **Senza vibratore** la prova non si supera: limite dichiarato nella RFC.
- **Volume** a zero blocca la prova; un volume basso lo giudica solo l'utente.

## Misure da fare

Sui telefoni della matrice: prova a schermo spento, con schermo acceso, con musica, in Non disturbare, e dopo un aggiornamento dell'app (AND-T21).
