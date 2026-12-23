# Sonda di viaggio

App di sviluppo per scegliere la sorgente del contesto di viaggio (RFC-005 §6.3). Fa girare insieme tre candidati, con le stesse regole di Nido (`android-runtime/travel-context`), e li confronta con ciò che la persona dichiara di fare:

- `ACTIVITY`: riconoscimento dell'attività di Google Play services;
- `SPEED`: velocità dal GPS del telefono;
- `BOTH`: entrambi.

Non è Nido, non rileva nulla e non dà allarmi. **Usa una libreria Google non open source**, che Nido non contiene.

## Prova

**Il telefono non si tocca alla guida.** Si indica che cosa si fa prima di partire e dopo aver parcheggiato, oppure lo fa un passeggero. Mai con un bambino a bordo per la prova (AND-013).

1. `./gradlew :tools:travel-probe:assembleDebug`, installare, aprire, «Avvia la prova», concedere attività fisica e posizione precisa. Google Play services può scaricare ciò che gli serve: la prima prova può partire in ritardo.
2. Toccare «Ora: in auto» da fermi, prima di partire.
3. Dopo aver parcheggiato, toccare «Ora: a piedi» nel momento in cui si comincia a camminare, per almeno 5 minuti.
4. Per i falsi allarmi al contrario, prove separate a piedi, di corsa, in bici e sui mezzi (AND-T45).
5. «Termina la prova»: compare il resoconto.

## Resoconto

`FOOT/BOTH minuti=6 VEHICLE_MOVING=4% ON_FOOT=90% UNKNOWN=6% riconosciuto=1/1 ritardo_s=15..15 falsi_in_auto=0`

| Voce | Significato |
|---|---|
| `VEHICLE_MOVING` mentre si è a piedi | Tempo in cui un allarme critico sarebbe rinviato: è il numero più importante (H-34) |
| `falsi_in_auto` | Quante volte «in auto» è comparso quando non lo era |
| `riconosciuto`, `ritardo_s` | Cambi riconosciuti sul totale; ritardo minimo e massimo dal tocco |
| `riconferma_max_s` | Intervallo più lungo tra due conferme di «in auto» (AND-T46) |

Si salvano **solo totali**, sovrascritti a ogni cambio: mai posizione, velocità, orari o ordine delle attività (AND-023). Con una sola tappa per categoria i totali dicono comunque quanto è durata: il resoconto si condivide solo se si è d'accordo. Le soglie sono valori di partenza per la prova, non una proposta.
