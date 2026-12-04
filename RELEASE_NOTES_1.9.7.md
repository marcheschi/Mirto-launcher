# Mirto-Launcher v1.9.7 — Release Notes

> Contenuto pronto per la descrizione della release GitHub (`gh release create --notes`).

---

## 🇮🇹 Italiano

**v1.9.7 — Refactor interno del launcher**

Nessun cambiamento funzionale: la release rende la base di codice più chiara e manutenibile, con lo stesso comportamento della 1.9.6.

- **Launcher scomposto** — la classe da ~2.400 righe ora compone tre componenti dedicati: `RailView` (barra laterale e albero delle connessioni), `ConnectionForm` (pannello dettaglio) e `ConnectionActions` (nuova/salva/duplica/elimina, import/export, revert).
- **Logica isolata** — mapping form↔connessione, dirty-tracking di Save/Revert e gestione dell'albero vivono nelle rispettive classi, più facili da rivedere e da testare.
- **Verifiche invariate** — 142 test headless verdi, gate JaCoCo al 50% superato, SpotBugs pulito; build CI su Ubuntu, macOS e Windows.

---

## 🇬🇧 English

**v1.9.7 — Internal launcher refactor**

No functional change: this release makes the codebase easier to review and maintain, with the same behaviour as 1.9.6.

- **Launcher split** — the ~2,400-line class now composes three focused components: `RailView` (left rail + connection tree), `ConnectionForm` (detail form) and `ConnectionActions` (new/save/duplicate/delete, import/export, revert).
- **Isolated logic** — form↔connection mapping, Save/Revert dirty-tracking and tree handling live in their own classes, which are easier to review and test.
- **Checks unchanged** — 142 headless tests green, 50% JaCoCo gate met, SpotBugs clean; CI build on Ubuntu, macOS and Windows.
