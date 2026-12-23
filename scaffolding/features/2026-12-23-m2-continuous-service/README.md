# Feature: servizio continuo (M2, passo 4)

- **Stato:** strumento pronto, **misure lunghe da fare**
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

## Da fare

- Notte con il servizio e notte di confronto: consumo, vuoti, ricreazioni.
- Bluetooth spento e riacceso: la richiesta persistente va probabilmente riaperta.
- Riavvio del telefono: la sonda non riparte da sola, `BOOT_COMPLETED` non è implementato.
- «Stop» dal Task Manager (AND-T03), a mano.

## Per M3

`BluetoothDevice.connectGatt(context, autoConnect, …)`, citato da AND-019, è deprecato da API 37 a favore di `BluetoothGattConnectionSettings` (documentazione ufficiale, 2026-12-23). Con `compileSdk` 36 non cambia nulla; va deciso prima di passare a 37.
