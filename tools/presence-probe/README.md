# Sonda di presenza

App di sviluppo per misurare la strategia A di RFC-005 §4.5: quando Android segnala che la periferica di prova è vicina, e se lascia partire un servizio in foreground dal background. Usa il modulo `companion-association` di Nido, ma non è Nido: non rileva nulla e non dà allarmi. Richiede Android 13 o successivo.

## Prova

1. Sul secondo telefono: installare e accendere `tools/test-peripheral`.
2. Sul telefono da misurare: `./gradlew :tools:presence-probe:assembleDebug`, installare, poi toccare nell'ordine i pulsanti 1, 2 e 3. L'associazione richiede i servizi di localizzazione attivi.
3. Uscire dalla sonda, spegnere lo schermo, accendere e spegnere la periferica da adb.
4. Leggere il registro:

```
adb exec-out run-as org.opennest.nido.tools.probe cat files/events.csv
```

Ogni riga è `millisecondi dal boot;ora;evento`:

| Evento | Significato |
|---|---|
| `PROCESS_START` | Il processo è nato, anche solo per ricevere un evento |
| `NEARBY`, `GONE`, `CONNECTED`, `DISCONNECTED` | Presenza riferita dal sistema |
| `SERVICE_FOREGROUND`, `SERVICE_DENIED` | Avvio riuscito o rifiutato |
| `ALIVE` | Battito ogni 10 s: i vuoti mostrano sospensioni o terminazioni |

## Misure

| Test | Come | Che cosa si legge |
|---|---|---|
| AND-T16 | Accendere la periferica con la sonda in background | Ritardo tra accensione e `NEARBY`, poi `SERVICE_FOREGROUND` |
| AND-T36 | Riavviare la misura o il telefono con la periferica già accesa | Se arriva comunque un `NEARBY` |
| AND-T37, in parte | Spegnere la periferica con il servizio attivo | Ritardo di `GONE`; `ALIVE` continua |

L'accoppiamento va provato anche nell'ordine opposto, prima dell'associazione: la documentazione lo raccomanda ma non dice quando.
