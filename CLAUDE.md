# Istruzioni per agenti AI: nido-android

Vale anche il `CLAUDE.md` del workspace (cartella superiore). Specifica principale: `../opennest-specs/docs/rfcs/RFC-005-android-runtime.md`.

- Lavoro in corso in `scaffolding/features/AAAA-MM-GG-slug/`; citare milestone M1–M6 e test AND-T* coperti.
- Il runtime invia al Core solo `PlatformEvent` (collegamento e condizioni di piattaforma, RFC-002 §6), **mai** osservazioni di seduta o di ritenuta (INV-011).
- Ogni requisito dipendente dalla versione Android va verificato sulla documentazione ufficiale corrente prima di implementarlo; le API cambiano.
- Gestire esplicitamente `SecurityException`, `ForegroundServiceStartNotAllowedException`, errori GATT, morte del processo.
- Mai stringhe UI che dichiarino o lascino intendere una protezione: niente «sicura», «garantita», «certificata», «omologata», «funziona sempre in background». Seguire RFC-005 §12 e RFC-006 §11; sotto L3 lo stato massimo è `EXPERIMENTAL_ACTIVE`, mai verde (AND-022).
- Radio e permessi: inviare sempre `ConditionsChanged` con l'insieme completo; non aspettare i callback GATT per sapere che il Bluetooth è spento (AND-018). La revoca di un permesso termina il processo: non esiste un evento di revoca in-process.
- Contesto di viaggio: inviare `MotionChanged` a ogni cambio di categoria e `UNKNOWN` quando la sorgente manca; mai coordinate o velocità nei log, nel database o nell'esportazione (AND-023).
- Una terminazione voluta dall'utente non disattiva il monitoraggio (AND-016); solo `disableMonitoring` lo fa.
- Prove solo con carichi rappresentativi, mai con bambini, e sotto L3 mai su un dispositivo usato come protezione reale (AND-013).

## Comandi

`./gradlew check` compila, testa (Robolectric) e controlla con lint; `./gradlew :android-runtime:recovery:testDebugUnitTest` solo i test di un modulo. Serve `../opennest-core` sulla versione compatibile. Nomi brevi nei test che scrivono file: su Windows SQLite si ferma a 260 caratteri di percorso.

## Git

- Mai commit su `master`: crea un branch `<tipo>/<n-issue>-<slug>` (vedi `CONTRIBUTING.md`).
- Messaggi in Conventional Commits; un commit = una modifica coerente.
- Non fare push, merge su `master`, tag o release senza richiesta esplicita del curatore.
- Non modificare `CHANGELOG.md` a mano: lo genera release-please.
