# Feature: scadenze a schermo spento (M4, passo 1)

- **Stato:** codice pronto, **mai misurato su un telefono**
- **Data apertura:** 2026-12-24
- **Repo / moduli coinvolti:** nido-android (`foreground-service`, `monitoring-coordinator`, `app`)
- **RFC e requisiti:** RFC-005 §8.1; AND-004, AND-011; H-20
- **Test di accettazione:** prepara AND-T22, AND-T25, AND-T30; nessuno coperto finché non si misura

## Obiettivo

`WakeDeadlineScheduler` al posto del timer del processo, che si ferma con la CPU sospesa.

## Non-obiettivi

Consegna degli allarmi (audio, vibrazione, notifiche), test d'avviso, ripartenza del servizio (M5).

## Decisioni prese

| Data | Decisione | Motivo |
|---|---|---|
| 2026-12-24 | Timer, wake lock e allarme di sistema insieme; vince il primo | Nessuno dei tre basta da solo |
| 2026-12-24 | Alla consegna un secondo wake lock breve | L'engine elabora il `Tick` su un altro thread: senza, la CPU potrebbe fermarsi prima |
| 2026-12-24 | Il receiver prende il proprio wake lock | Android documenta quello del sistema solo durante `onReceive` |
| 2026-12-24 | Avvio da allarme: `goAsync` fino al ripristino e un allarme di riserva dopo 150 s | L'allarme è già consumato: se il processo termina prima che l'engine ripianifichi, la scadenza andrebbe persa |
| 2026-12-24 | L'allarme di riserva vale anche dopo ogni consegna, finché l'engine non ripianifica | Senza servizio il processo può terminare prima che il `Tick` sia elaborato |
| 2026-12-24 | Il timer si rifà a ogni ripianificazione, anche della stessa scadenza | Dopo una sospensione è in ritardo di quanto è durata |
| 2026-12-24 | Un lock nuovo a ogni finestra | Che un secondo `acquire(timeout)` sostituisca il timeout precedente non è documentato |
| 2026-12-24 | `PendingIntent` verso un receiver nel manifest, mai `OnAlarmListener` | §8.1; l'allarme fa anche ripartire un processo terminato |
| 2026-12-24 | Allarme non esatto se il permesso manca | §8.1: il blocco è già nella prontezza (`EXACT_ALARM_PERMISSION_MISSING`), il ritardo si legge in `DeadlineFired` |
| 2026-12-24 | `setAlarmClock` non usato | §16: da valutare con le misure |

## Questioni aperte

- **Eventi ricevuti a schermo spento.** Il wake lock parte quando l'engine pianifica una scadenza critica. Tra il callback Bluetooth e quel momento nessuno tiene sveglia la CPU per conto di Nido. Da misurare; il rimedio sarebbe un wake lock breve all'arrivo dell'evento.
- **Consegna in corso.** È tra le finestre critiche di §8.1, ma lo scheduler non la vede: spetta a `PlatformAlarmDelivery`.
- **Ripartenza da allarme.** Il processo riparte e recupera la scadenza, ma il servizio in foreground resta spento finché l'utente non apre l'app: è lavoro di M5 (AND-T03). Senza servizio il sistema può terminarlo di nuovo; dopo il ripristino resta solo l'allarme della scadenza successiva. L'allarme di riserva ritenta un avvio fallito, ma non all'infinito: in AOSP i crash ripetuti bloccano gli avvii dal background finché l'utente non apre l'app.
- **Quota in Doze.** Anche nelle finestre critiche si imposta un allarme: se scatta insieme al timer consuma quota. Da misurare (AND-T25).
- **Viaggi lunghi.** Con una perdita in viaggio le finestre critiche si susseguono: il wake lock può durare quanto il viaggio (soglia di Play: 2 h in 24 h).
- **Valori.** Margine di 5 s, elaborazione di 20 s e riserva di 150 s sono di simulazione. In AOSP un allarme a meno di 5 s viene spostato a 5 s: sotto quella soglia conta solo il wake lock.
- **Permesso di allarme esatto revocato in sessione.** Android termina il processo e toglie la scadenza esatta. Se poi l'allarme della prova di vitalità avvia il processo e questo termina di nuovo prima del ripristino, nessun allarme lo riavvia. Caso raro, da riprendere in M5 con la ripartenza del servizio.
- **`goAsync`** non è coperto da un test: Robolectric non termina i processi.

## Misure da fare

Sul telefono, app installata e schermo spento, con il dispositivo simulato: ritardo di `DeadlineFired` in finestra critica e normale, con e senza permesso di allarme esatto, anche in Doze forzato (`adb shell dumpsys deviceidle force-idle`).
