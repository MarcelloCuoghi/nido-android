# Contribuire a nido-android

- Nessun ramo specifico di produttore nel runtime: i protocolli stanno negli adattatori di `opennest-core` (AND-008).
- Mai `WorkManager`/`JobScheduler` per tempistiche safety-critical (AND-004).
- Niente bypass non documentati (overlay, accessibility, esenzioni batteria non giustificate) (RFC-005 §8).
- `notify()` senza eccezioni non vuol dire «consegnato»; la percezione umana è un evento separato.
- Testi UI: mai promettere sicurezza («Seggiolino rilevato vuoto», non «Bambino al sicuro»).
