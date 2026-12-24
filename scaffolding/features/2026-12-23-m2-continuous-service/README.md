# Feature: servizio continuo (M2, passo 4)

- **Stato:** strumento pronto, prima notte misurata, **confronto da fare**
- **Data apertura:** 2026-12-23
- **Repo / moduli coinvolti:** nido-android (`tools/presence-probe`)
- **RFC e requisiti:** RFC-005 §4.5 (strategia B), §5, §7.3; AND-003, AND-019
- **Test di accettazione:** nessuno coperto; prepara AND-T28 e AND-T38

## Decisioni prese

| Data | Decisione | Motivo |
|---|---|---|
| 2026-12-23 | Stessa sonda del passo 3 | Le due strategie si confrontano con lo stesso registro |
| 2026-12-23 | Senza periferica si cerca un indirizzo inventato | È la condizione di quasi tutta la giornata, e il consumo che conta |
| 2026-12-23 | `START_STICKY` solo in questa modalità | Nella A una ripartenza del sistema falserebbe la misura dell'avvio per presenza |

## Verifiche

Pixel 9a, Android 17, 2026-12-23, una prova sola: servizio in foreground con l'app in secondo piano; processo ucciso con `kill -9`, servizio ricreato dal sistema in circa due secondi. Non dice nulla di terminazioni fatte dall'utente o per memoria, né di altri telefoni.

## Misura: notte con il servizio

Pixel 9a, Android 17, 23–24 dicembre 2026, telefono di uso quotidiano, periferica assente, nessuna ricarica durante la misura. Una sola notte.

| Voce | Valore |
|---|---|
| Durata totale | 16,9 h, giorno compreso |
| Interruzioni o ricreazioni del servizio | nessuna |
| Notifica tolta dall'utente | il servizio è rimasto in foreground |
| Tratto a schermo spento più lungo | 5,95 h: batteria −5 punti (0,84 punti/ora, tutto il telefono) |
| Pausa più lunga del battito di 60 s | circa 27 minuti in quel tratto, 30 minuti in tutto il periodo |
| Consumo stimato da Android per la sonda | 0,49 mAh su 4835: solo CPU, **non** comprende la ricerca Bluetooth, attribuita al sistema |

Il consumo della ricerca Bluetooth si ricava solo dal confronto con una notte senza sonda. Con una batteria letta a punti interi, su sei ore si distinguono solo differenze di almeno 1–2 punti.

**Conseguenza per il runtime:** con servizio in foreground e richiesta di connessione attiva, un timer del processo può tardare circa mezz'ora a schermo spento. Conferma H-20: le scadenze critiche hanno bisogno degli allarmi esatti (RFC-005 §8.1, M4).

## Da fare

- Notte di confronto senza sonda, nelle stesse condizioni.
- Bluetooth spento e riacceso: la richiesta persistente va probabilmente riaperta.
- Riavvio del telefono: la sonda non riparte da sola, `BOOT_COMPLETED` non è implementato.
- «Stop» dal Task Manager (AND-T03), a mano.

## Per M3

`BluetoothDevice.connectGatt(context, autoConnect, …)`, citato da AND-019, è deprecato da API 37 a favore di `BluetoothGattConnectionSettings` (documentazione ufficiale, 2026-12-23). Con `compileSdk` 37 (2026-12-24) si resta su `connectGatt`: la variante nuova esiste solo da Android 37 e `minSdk` è 31.
