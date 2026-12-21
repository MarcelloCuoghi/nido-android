# Istruzioni per agenti AI: nido-android

Vale anche il `CLAUDE.md` del workspace (cartella superiore). Specifica principale: `../opennest-specs/docs/rfcs/RFC-005-android-runtime.md`.

- Lavoro in corso in `scaffolding/features/AAAA-MM-GG-slug/`; citare milestone M1–M6 e test AND-T* coperti.
- Il runtime emette eventi normalizzati verso il Core (availability, fault, link), **mai** osservazioni di occupazione inventate.
- Ogni requisito dipendente dalla versione Android va verificato sulla documentazione ufficiale corrente prima di implementarlo; le API cambiano.
- Gestire esplicitamente `SecurityException`, `ForegroundServiceStartNotAllowedException`, errori GATT, morte del processo.
- Mai stringhe UI che dichiarino protezione garantita; seguire RFC-005 §12 e RFC-006 §11.

## Comandi

_Da definire quando esiste il build Gradle_ (es. `./gradlew :app:assembleDebug`, `./gradlew check`, `./gradlew connectedCheck`).

## Git

- Mai commit su `master`: crea un branch `<tipo>/<n-issue>-<slug>` (vedi `CONTRIBUTING.md`).
- Messaggi in Conventional Commits; un commit = una modifica coerente.
- Non fare push, merge su `master`, tag o release senza richiesta esplicita del curatore.
- Non modificare `CHANGELOG.md` a mano: lo genera release-please.
