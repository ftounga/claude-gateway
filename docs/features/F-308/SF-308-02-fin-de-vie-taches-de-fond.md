# Mini-spec — F-308 / SF-308-02 — Fin de vie fidèle des tâches de fond + pas d'orphelin en fin de tour

## Identifiant
`F-308 / SF-308-02`

## Feature parente
`F-308` — Maîtriser les tâches de fond

## Statut
`ready`

## Date de création
2026-12-23

## Branche Git
`feat/SF-308-02-fin-de-vie-taches-de-fond`

---

## Objectif

> Qu'une tâche de fond morte ne soit jamais affichée « en cours » (un échec dit comme échec), et qu'un tour ne se **termine pas en silence** en laissant une tâche de fond encore en cours.

---

## Constat de l'existant (vérifié dans le code `origin/main`) — le point 1 est **déjà couvert**

Le besoin (point 1) demande qu'une tâche morte cesse d'être « en cours » et qu'un échec soit dit comme tel. **C'est déjà le cas** et je ne le réimplémente pas :

- `runner/.../BackgroundShell.refreshState()` : dès que `!process.isAlive()`, l'état passe `RUNNING → EXITED` et le code de sortie est lu.
- `runner/.../BackgroundShell.snapshot()` : `EXITED` avec code `0 → "DONE"`, code ≠ 0 `→ "FAILED"`.
- `backend/.../process/ProcessDigest.stateLabel()` : `FAILED → « échec »`, `DONE → « fini »`, `KILLED → « arrêté »`, `LOST → « perdu de vue »`.
- `BackgroundProcessService` : un process en cours absent du dernier instantané passe `LOST` ; un instantané en retard ne « ressuscite » pas un process fini.

Le cas « `aws sso login` dont le code device a expiré » n'exite **pas** : le process reste réellement vivant (il attend), donc « en cours » est correct. Marquer « expiré » une tâche simplement silencieuse serait un faux positif (une tâche longue légitime existe) — **hors scope** (ce serait de l'heuristique). Ce qui manquait vraiment, c'est le **point 2**.

## Comportement attendu (point 2)

### Cas nominal

À la **fin normale** d'un tour (assemblage de la réponse, après les notes existantes : lecture déléguée, modèle servi, contrat de sortie, contrôle des faits), si des tâches de fond **du sujet** sont encore `RUNNING`, la réponse se termine par une note du relevé :

```
N tâche(s) de fond encore en cours :
- <nom> — en cours (ou « en cours, silencieux depuis 8 min ») — depuis 12 min
```

Ainsi le tour ne finit jamais en laissant filer une tâche en silence. **Pas de kill automatique** (le PO garde la main — SF-308-04 fera « tout arrêter »).

### Cas d'erreur / variantes

| Situation | Comportement attendu |
|-----------|---------------------|
| Aucune tâche `RUNNING` du sujet | Aucune note ajoutée, réponse inchangée |
| Terminal Teams | Pas de note (pas d'encart/relevé — comme F-211/F-304) |
| Tour vocal (Jarvis) | Pas de note (elle serait lue à voix haute) |
| Suivi des process indisponible (`processToolExecutor` absent) ou poste inconnu | Pas de note ; jamais d'échec du tour (best-effort) |
| Panne de lecture (base) | Note vide ; le tour continue |
| Plus de 5 tâches en cours | 5 listées, puis « … (K de plus) » |

---

## Critères d'acceptation

- [ ] Une tâche `RUNNING` du sujet ⇒ la réponse se termine par la note qui la nomme, avec « depuis N » et, si muette > 5 min, « silencieux depuis N min ».
- [ ] Aucune tâche `RUNNING` ⇒ réponse inchangée à l'octet près (note vide).
- [ ] Les tâches `DONE`/`FAILED`/`KILLED`/`LOST` ne sont pas listées par la note (elles ont déjà leur état fidèle — point 1, F-293).
- [ ] Rien n'est ajouté sur terminal Teams ni sur un tour vocal.
- [ ] La lecture est filtrée `(user_id, host_id, workspace_id)` (périmètre du sujet possédé).
- [ ] Best-effort : une panne de lecture ne fait jamais échouer le tour.

---

## Périmètre

### Hors scope (explicite)
- Point 1 (état terminal fidèle) : **déjà livré** par F-293, aucun code.
- Détecter « n'aboutira plus » une tâche vivante mais silencieuse (heuristique) — non retenu.
- Fraîcheur de `process_status` resservi périmé → **SF-308-03**.
- Geste « tout arrêter » (commande + bouton) → **SF-308-04**.
- Tuer automatiquement une tâche en fin de tour.

---

## Technique

### Composants impactés (backend / gateway)

| Fichier | Opération | Notes |
|---|---|---|
| `runner/process/ProcessDigest.java` | modif | `turnNote(List<BackgroundProcessView>, now)` pur : note des `RUNNING`, réutilise `stateLabel`/`duration`, cap 5 |
| `runner/process/ProcessToolExecutor.java` | modif | `runningTurnNote(userId, workspace)` : `service.list(userId, hostId, workspaceId)` → `ProcessDigest.turnNote` ; garde d'isolation ; ne lève jamais |
| `atelier/AtelierChatService.java` | modif | à l'assemblage de la réponse, hors Teams et hors voix, `reply += processToolExecutor.runningTurnNote(userId, workspace)` |
| tests | création/màj | `ProcessDigestTurnNoteTest`, `ProcessToolExecutorTest` (cas note) |

### Migration Liquibase
- [x] Non applicable (aucun schéma ; colonne/état existants)

---

## Plan de test

### Tests unitaires
- [ ] `ProcessDigestTurnNoteTest` : une `RUNNING` listée (nom, « depuis N ») ; « silencieux depuis N » si `lastSignalAt` vieux ; `DONE`/`FAILED` exclues ; vide si aucune ; cap 5 + « … de plus ».
- [ ] `ProcessToolExecutorTest` : `runningTurnNote` rend la note pour le poste/sujet (service mocké) ; `""` si mauvais compte, poste absent, ou panne (jamais d'exception).

### Tests d'intégration
- [ ] Non applicable (le câblage dans `AtelierChatService` suit le patron des notes de tour existantes — `ReadDelegationFailures.turnNote`, `ServedModelNote`, `MessageFacts.banner` — non testées en intégration dans cette classe).

### Isolation workspace
- [ ] Applicable — `service.list` filtré `(user_id, host_id, workspace_id)` ; vérifié par mock.

---

## Dépendances
- F-293 (suivi des tâches de fond) — livrée. SF-308-01 (kill de l'arbre) — indépendante.

## Notes et décisions
- **D1** Point 1 déjà satisfait par F-293 (preuves ci-dessus) : SF-308-02 se concentre sur le point 2.
- **D2** Note **informative**, pas de kill : le PO décide (SF-308-04).
- **D3** La note passe par `ProcessToolExecutor` (déjà injecté dans `AtelierChatService`), pas une nouvelle dépendance.
