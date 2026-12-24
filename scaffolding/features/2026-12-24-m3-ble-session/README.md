# Feature: sessione BLE (M3)

- **Stato:** in corso
- **Data apertura:** 2026-12-24
- **Repo / moduli coinvolti:** nido-android (`ble-transport`, `monitoring-coordinator`)
- **RFC e requisiti:** RFC-005 §7, §15 (M3); RFC-002 §7.2; AND-014, AND-017, AND-018, AND-019, AND-025, AND-026; H-21, H-25
- **Test di accettazione:** AND-T04, AND-T12, AND-T13, AND-T14, AND-T19, AND-T29, AND-T31, AND-T38, AND-T49

## Obiettivo

Un `DeviceTransport` BLE: coda GATT, `GattLink`, riconnessione persistente, vitalità. Non dipende dalla strategia di attivazione, ancora da decidere in M2.

## Non-obiettivi

- Adattatori di seggiolini reali (M6) e scelta della strategia di attivazione (M2).
- Collegare il trasporto a Nido: serve l'associazione CDM salvata nella configurazione, quindi la decisione di M2.

## Punto di partenza

`DeviceConnection` (M1) tiene già l'ordine di §7.2, il `connectionId` persistente, l'identificazione a ogni connessione, l'attesa a radio spenta e il ritardo tra i tentativi. Restano il trasporto e le prove con callback GATT.

## Piano

Ogni passo è una PR a sé.

1. **Sessione GATT, parte pura.** Coda con timeout, callback in ritardo, sottoscrizioni, vitalità, tentativi diretti e poi richiesta persistente. Si prova sulla JVM con una radio finta, da sola e sotto il coordinatore.
2. **Driver Android.** `BluetoothGatt` dietro la stessa porta, provato con Robolectric.
3. **Misure sul telefono** con la periferica di prova: AND-T13, AND-T29, AND-T31, AND-T38. Servono i due telefoni.

## Decisioni prese

| Data | Decisione | Motivo |
|---|---|---|
| 2026-12-24 | Un'operazione scaduta chiude il collegamento con `TIMEOUT` | Android non permette di annullarla: la risposta in ritardo si confonderebbe con quella dell'operazione successiva |
| 2026-12-24 | Annullare chi ha chiesto un'operazione non libera la coda | L'operazione è ancora in corso nella radio |
| 2026-12-24 | Una sottoscrizione fallita è un errore del flusso, non una fine normale | Una fine normale vuol dire collegamento caduto (RFC-002 §7.2); in silenzio un sensore `ON_CHANGE` sembrerebbe corrente (H-25) |
| 2026-12-24 | Servizi cambiati (`onServiceChanged`) dopo la scoperta: si chiude con `REQUESTED` e si riconnette | Le sottoscrizioni possono non valere più. Il Core la tratta come una perdita non locale (§7.3) |
| 2026-12-24 | Ogni `connect` è un solo tentativo GATT | Ogni tentativo ha il suo `connectionId` (§7.1) |
| 2026-12-24 | La prova di vitalità gira per tutto il collegamento, non solo in sessione | Il trasporto non conosce le sessioni. Più prudente, costa più batteria |
| 2026-12-24 | La prova di vitalità è la lettura della caratteristica indicata dal profilo, solo per i segnali primari `ON_CHANGE`; l'RSSI non si usa più | AND-017 (RFC-005 0.3): l'RSSI lo dà il controller del telefono. Un profilo che non la indica si connette lo stesso, con un fatto diagnostico: lo ferma il gate G0 |
| 2026-12-24 | L'allarme della prova non è mai esatto e vale solo in sessione | In AOSP (Android 16) gli allarmi esatti e non esatti hanno in Doze quote separate, 72 e 7 l'ora: con il permesso la prova non toglie nulla alle scadenze |
| 2026-12-24 | Una scadenza che cade poco dopo la prova la porta con sé: l'allarme della prova si sposta, non si toglie | §7.4: un solo risveglio per entrambe. La scadenza potrebbe però essere annullata |
| 2026-12-24 | L'allarme della prova si distingue da quello delle scadenze: l'allarme di riserva parte solo con il secondo | Se il processo parte per la prova, la scadenza può essere ancora impostata e la riserva la ritarderebbe |
| 2026-12-24 | Ogni prova sposta avanti l'allarme | A telefono sveglio non scatta mai e non consuma quota |
| 2026-12-24 | Senza un `heartbeatSilenceMs` nei limiti di AND-026 un profilo `HEARTBEAT` non si collega | Un collegamento morto non rilevato sarebbe peggio |
| 2026-12-24 | Senza sottoscrizioni attive, allo scadere del silenzio si ripete l'ultima lettura riuscita prima di chiudere | Con un firmware non supportato Nido non si iscrive: chiuderebbe di continuo un collegamento che funziona, fino all'allarme critico. Una periferica che non risponde si rileva comunque |
| 2026-12-24 | I dati ricevuti spostano avanti l'allarme del silenzio, a passi di un decimo del limite | Finché arrivano non scatta e non consuma quota. Se scatta poco prima della scadenza si reimposta |
| 2026-12-24 | Nessun valore predefinito per i tempi | §16: `linkLivenessMs` è da misurare |
| 2026-12-24 | Il driver riceve da fuori la corrispondenza tra `DeviceId` e `BluetoothDevice` | L'associazione salvata dipende da M2; l'indirizzo non entra nella diagnostica (AND-T40) |
| 2026-12-24 | Resta `connectGatt` con `TRANSPORT_LE` | È deprecato da API 37, ma la variante nuova esiste solo da Android 37 e `minSdk` è 31 |
| 2026-12-24 | Un UUID presente più volte viene rifiutato | Scegliere il primo leggerebbe in silenzio il sensore sbagliato |
| 2026-12-24 | Prima di API 33 non si scrive su una caratteristica che invia anche notifiche | Il sistema usa lo stesso campo per i due valori: un comando potrebbe sembrare una lettura del sensore. Da rivedere se un adattatore reale ne ha bisogno |

## Questioni aperte

- **Bond.** AND-019 lo chiede se il profilo lo richiede. Il driver non lo avvia: va fatto durante l'associazione, con le prove di M2.
- **Tipo di indirizzo.** Con `autoConnect` un indirizzo casuale mai visto dal telefono può non connettersi: chi fornisce il `BluetoothDevice` deve indicarne il tipo (`getRemoteLeDevice`, API 33). Da provare (AND-T13).
- **Collegamento a Nido.** `onWakeAlarm` deve chiamare anche `BleTransport.onWake`: va aggiunto quando il trasporto si collega all'app.
- **Tempi a schermo spento.** La prova di vitalità ha un allarme di sistema (AND-025); in Doze può comunque arrivare tardi. Il ritardo si legge in `LivenessProbed` e va misurato (AND-T48). Senza permesso di allarme esatto la prova condivide la quota delle scadenze: in AOSP 7 allarmi l'ora, quindi `LivenessAlarm` non la chiede prima di `minSharedQuotaMs`, da scegliere con le misure. In AOSP un allarme non esatto può arrivare anche ben oltre l'istante chiesto, pure senza Doze.
- **Configurazione non valida.** Il coordinatore riprova soltanto: il dispositivo sembra fuori portata. Prima di collegare il trasporto all'app va controllata all'avvio e mostrata come blocco.
- **Silenzio `HEARTBEAT` a schermo spento.** Usa lo stesso allarme non esatto della prova: può arrivare tardi. Senza permesso di allarme esatto non arriva prima di `minSharedQuotaMs`. Il ritardo si legge in `HeartbeatSilent` (AND-T49 e).
- **Richiesta persistente rimasta appesa.** Se lo stack Bluetooth riparte senza `ACTION_STATE_CHANGED`, la richiesta aperta potrebbe non connettersi più e nulla se ne accorge. Da misurare (AND-T31 b); il rimedio sarebbe rinnovarla ogni tanto.
- **Una prova di vitalità a cui la periferica risponde con un errore** chiude il collegamento, come chiede AND-017 alla lettera, anche se la risposta dimostra che è viva. Una caratteristica scelta male, mancante o ambigua darebbe riconnessioni continue: prima di un adattatore reale va trattata come errore di configurazione.
- **Chiusura durante la registrazione del client (Android 12–14).** Se il tentativo si annulla in quell'istante con il dispositivo fuori portata, una richiesta senza proprietario resta aperta finché il dispositivo non torna; allora viene chiusa. Le API pubbliche non offrono un rimedio completo.

## Esito

Passi 1 e 2 pronti: coda, trasporto e driver Android, provati solo sulla JVM con una radio finta. **Mai provati con una radio vera.** Il trasporto non è collegato a Nido.

Restano le misure del passo 3 e il collegamento all'app, dopo la decisione di M2.
