# Mirto-Launcher v1.9.6 — Release Notes

> Contenuto pronto per la descrizione della release GitHub (`gh release create --notes`).

---

## 🇮🇹 Italiano

**v1.9.6 — Sicurezza, affidabilità e comportamento nativo su macOS/Windows**

Release di hardening: il modo in cui configuri le connessioni non cambia.

- **TLS per-connessione** — l'opzione "Trust self-signed certificate" vale solo per la connessione che la abilita, con timeout di connessione/lettura (15 s / 30 s). Il bypass globale che disattivava la verifica per tutto il processo è stato rimosso.
- **Download più sicuri** — il parsing JNLP disabilita le entità esterne (XXE), il pulsante Cancel interrompe davvero il lancio e la barra di avanzamento segue i JAR effettivamente scaricati.
- **Password cifrate a riposo** — AES-GCM con chiave custodita nel keyring di sistema (Credential Manager su Windows, Keychain su macOS, keyring su Linux).
- **Caricamento profili resiliente** — una connessione salvata malformata non nasconde più tutte le altre; il launcher segnala cosa ha saltato.
- **Cartelle dati native** — se la cartella dell'app non è scrivibile, i dati vivono in `%APPDATA%\MirtoLauncher` (Windows), `~/Library/Application Support/MirtoLauncher` (macOS) o `$XDG_DATA_HOME/mirto-launcher` (Linux); le vecchie cartelle `.mirto-launcher` / `.bridgelink-launcher` vengono migrate una sola volta.
- **Pre-check SSH** — configurare un tunnel senza un client OpenSSH nel PATH mostra un avviso con le istruzioni di installazione, invece di fallire al lancio.
- **Aggiornamento consapevole della piattaforma** — il banner propone direttamente l'asset giusto per OS e architettura (dmg arm64/x64, setup.exe, deb/AppImage, jar).

---

## 🇬🇧 English

**v1.9.6 — Security, reliability and native behaviour on macOS/Windows**

A hardening release; how connections are configured is unchanged.

- **Per-connection TLS** — "Trust self-signed certificate" applies only to the connection that enables it, with connect/read timeouts (15 s / 30 s). The process-wide trust-all bypass was removed.
- **Hardened downloads** — JNLP parsing disables external entities (XXE), Cancel really stops a launch, and the progress bar follows the JARs actually downloaded.
- **Encrypted passwords at rest** — AES-GCM with the data key stored in the OS keyring (Windows Credential Manager, macOS Keychain, Linux keyring).
- **Resilient profile loading** — one malformed saved connection no longer hides the others; the launcher reports what it skipped.
- **Native data folders** — when the install folder is read-only, data lives in `%APPDATA%\MirtoLauncher` (Windows), `~/Library/Application Support/MirtoLauncher` (macOS) or `$XDG_DATA_HOME/mirto-launcher` (Linux); older `.mirto-launcher` / `.bridgelink-launcher` folders are migrated once.
- **SSH pre-check** — configuring a tunnel without an OpenSSH client in PATH shows a warning with install instructions instead of failing at launch.
- **Platform-aware update** — the update banner offers the release asset matching the current OS and architecture (dmg arm64/x64, setup.exe, deb/AppImage, jar).
