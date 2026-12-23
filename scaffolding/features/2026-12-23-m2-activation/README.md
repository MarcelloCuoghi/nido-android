# Feature: attivazione e scoperta (M2)

- **Stato:** proposta
- **Data apertura:** 2026-12-23
- **Repo / moduli coinvolti:** nido-android (`companion-association`, `travel-context`, `foreground-service`, `app`)
- **RFC e requisiti:** RFC-005 §4, §5, §6.3, §15 (M2); AND-013, AND-016, AND-020, AND-023
- **Test di accettazione:** AND-T16, AND-T17, AND-T24, AND-T28, AND-T36, AND-T37, AND-T43…T46

## Obiettivo

Raccogliere le misure per decidere come il monitoraggio parte da solo a ogni viaggio: presenza CDM (strategia A) o servizio continuo (strategia B). Decidere anche la sorgente del contesto di viaggio.

## Non-obiettivi

- Leggere un seggiolino vero: coda GATT, sottoscrizioni e riconnessione sono M3, gli adattatori reali M6.
- Suono e vibrazione: M4.
- Una versione da distribuire.

## Piano

Ogni passo è una PR a sé.

1. **Contesto di viaggio, parte pura.** Traduzione delle sorgenti in `PhoneMotion` con le regole prudenti di §6.3, provata sulla JVM: sorgenti in disaccordo, dato vecchio, permesso revocato, `UNKNOWN` dopo ogni ripristino. Non serve hardware.
2. **Periferica di prova.** Un dispositivo BLE generico che si annuncia e si può spegnere a comando, per esempio un secondo telefono o una scheda di sviluppo. Non è un seggiolino e non passa dagli adattatori.
3. **Strategia A, prova di concetto.** Associazione CDM, eventi di presenza, avvio del servizio dal background. Si misurano latenza di comparsa e scomparsa, dispositivo già presente (AND-T36), scomparsa durante un incidente (AND-T37).
4. **Strategia B, prova di concetto.** Servizio sempre attivo con il monitoraggio abilitato. Si misurano consumo, sopravvivenza a schermo spento e notifica permanente.
5. **Contesto di viaggio sul telefono.** Le due sorgenti candidate a confronto: falsi `VEHICLE_MOVING`, ritardo del passaggio a piedi, consumo (AND-T43…T46).
6. **Decisione.** Rapporto con le misure in `opennest-specs/docs/validation/results/`, poi nuova revisione della RFC-005 su strategia, permesso companion, tipo di servizio e sorgente del contesto.

Le API di CDM, dei servizi in foreground e del riconoscimento dell'attività si riverificano sulla documentazione ufficiale all'inizio di ogni passo.

## Regole delle prove

- Solo carichi rappresentativi, mai un bambino, e mai un dispositivo usato come protezione reale (AND-013).
- Nelle prove su strada il telefono non si tocca alla guida: le misure si registrano da sole o le segue un passeggero.
- Nei risultati solo ritardi, conteggi e consumi: mai coordinate, velocità, sequenze di spostamenti o indirizzi MAC (AND-023).
- Un solo telefono non basta per generalizzare: i risultati del Pixel 9a valgono per il Pixel 9a (§13).

## Decisioni prese

Nessuna: il piano è da approvare.

## Questioni aperte

- Quale periferica di prova è disponibile per il passo 2?
- Ci sono altri telefoni, meglio di marche diverse e con una versione di Android precedente?
- Il riconoscimento dell'attività dipende da Google Play services: è accettabile come sorgente facoltativa?

## Esito

Da compilare.
