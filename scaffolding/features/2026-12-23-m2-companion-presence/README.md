# Feature: presenza CDM (M2, passo 3)

- **Stato:** codice pronto, **misure da fare** con il secondo telefono
- **Data apertura:** 2026-12-23
- **Repo / moduli coinvolti:** nido-android (`companion-association`, `tools/presence-probe`)
- **RFC e requisiti:** RFC-005 §4.1, §4.5, §5; AND-002, AND-020
- **Test di accettazione:** nessuno coperto; prepara AND-T16, AND-T36, AND-T37

## Decisioni prese

| Data | Decisione | Motivo |
|---|---|---|
| 2026-12-23 | Presenza solo da Android 13 | L'identificativo di associazione, che §4.1 chiede di memorizzare, esiste da API 33. Su Android 12 ci sarebbe solo il MAC |
| 2026-12-23 | Da Android 16 si ascolta solo `onDevicePresenceEvent` | I vecchi callback sono deprecati: contarli entrambi raddoppierebbe gli eventi |
| 2026-12-23 | Misure con un'app separata | Nido usa solo adattatori con un profilo: la periferica di prova non ne ha uno |
| 2026-12-23 | Il modulo non è collegato a Nido | La strategia si decide con le misure (passo 6) |
| 2026-12-23 | Permesso `REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND` | È il meno ampio dei due; quello maggiore solo se le misure lo giustificano (§4.1) |

API verificate il 2026-12-23 sulla documentazione ufficiale e in `api-versions.xml` dell'SDK 36.

## Questioni aperte

- **RFC-005 §3.2 e §4.5** indicano la presenza CDM da API 31. Su Android 12 va usata la strategia B, oppure `minSdk` sale a 33: decide il curatore al passo 6.
- L'accoppiamento va fatto prima o dopo l'associazione? E `createBond` basta, o serve leggere la caratteristica cifrata? Da provare.
