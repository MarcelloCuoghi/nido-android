# Feature: consegna degli allarmi (M4, passo 2)

- **Stato:** codice pronto, **mai provato su un telefono**
- **Data apertura:** 2026-12-24
- **Repo / moduli coinvolti:** nido-android (`notification-delivery`, `app`)
- **RFC e requisiti:** RFC-005 §9; RFC-004 §8–9; AND-007, AND-012; ALM-014, ALM-017, ALM-020; ENG-015, ENG-018
- **Test di accettazione:** AND-T06 e AND-T07 per la parte di consegna; prepara AND-T08, AND-T18, AND-T26

## Obiettivo

`PlatformAlarmDelivery`: notifiche, suono e vibrazione al posto della consegna mancante. Con il dispositivo simulato Nido ora suona davvero.

## Non-obiettivi

Test d'avviso (AND-T21, passo 3), avviso a schermo intero, avviso di ripresa di AND-016, contatti remoti.

## Decisioni prese

| Data | Decisione | Motivo |
|---|---|---|
| 2026-12-24 | Suono generato, in loop dentro il sistema audio (`AudioTrack` statico) | Nessun file e nessuna suoneria dell'utente che può mancare; il loop non dipende dai thread dell'app |
| 2026-12-24 | Senza audio focus si suona comunque e si dichiara `BLOCKED` | Il rifiuto può voler dire audio soppresso (§9.3): si tenta, ma non si finge |
| 2026-12-24 | Se un'altra app prende il focus il suono continua, con un esito `FAILED` | Un allarme non cede il posto; l'engine richiede il focus con la riemissione |
| 2026-12-24 | Ogni 1,5 s si controlla che la posizione del suono avanzi | Nessun callback segnala un'interruzione (ENG-015) |
| 2026-12-24 | Un avviso breve non sostituisce la vibrazione continua | Android tiene solo l'ultima richiesta di ogni app |
| 2026-12-24 | La vibrazione continua si richiede di nuovo allo spegnimento dello schermo e ogni 5 s | In AOSP il tasto di accensione annulla le vibrazioni delle app, anche d'allarme, senza avvisare |
| 2026-12-24 | Stato e lock separati per canale; chi attende non occupa un thread | Un audio bloccato non deve fermare vibrazione e notifiche |
| 2026-12-24 | La conferma di sessione parla al passato e sparisce dopo 10 minuti o al primo avviso | Descrive l'avvio: più tardi sarebbe falsa |
| 2026-12-24 | Notifiche visibili a schermo bloccato | I testi non hanno dati personali e chi trova il telefono deve poterli leggere |
| 2026-12-24 | `IN_APP` è sempre accettato | L'interfaccia legge gli incidenti dall'engine: non c'è una consegna che possa fallire |

## Questioni aperte

- **Volume a zero.** La consegna risulta accettata; il limite compare solo nella prontezza (`ALARM_VOLUME_MUTED`), come da RFC.
- **Vibrazione ignorata.** Se l'utente disattiva la vibrazione degli allarmi, Android non lo dice.
- **Tasto di accensione.** Dopo lo spegnimento la vibrazione manca per circa mezzo secondo. Da provare sui telefoni della matrice.
- **Durante una telefonata** il focus viene di norma negato: `BLOCKED` ripetuto a ogni riemissione. Da misurare.
- **CPU durante l'allarme.** Che il sistema audio la tenga sveglia mentre suona è un comportamento AOSP, non documentato: da misurare con le scadenze (AND-T25).
- **Avviso a schermo intero.** Richiede `USE_FULL_SCREEN_INTENT` e una dichiarazione Play: decisione del curatore.
- **Valori.** Guadagni 0,5 / 0,75 / 1 e timbro sono di simulazione.

## Misure da fare

Con il dispositivo simulato, servizio attivo e schermo spento: suono e vibrazione partono e si fermano con «Ho visto»; poi con volume a zero, modalità silenziosa, Non disturbare, musica in riproduzione e telefonata (AND-T08, AND-T26 a).
