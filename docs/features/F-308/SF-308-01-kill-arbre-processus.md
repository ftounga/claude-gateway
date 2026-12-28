# Mini-spec — F-308 / SF-308-01 — `kill_shell` tue l'arbre de processus

## Identifiant
`F-308 / SF-308-01`

## Feature parente
`F-308` — Maîtriser les tâches de fond

## Statut
`ready`

## Date de création
2026-12-23

## Branche Git
`feat/SF-308-01-kill-arbre-processus`

---

## Objectif

> Quand `kill_shell` arrête une tâche de fond, tuer **tout l'arbre** de processus (le shell **et** ses descendants), pour qu'aucun enfant (ex. `aws sso login`) ne survive comme orphelin.

---

## Comportement attendu

### Cas nominal

`BackgroundShell.kill()` (appelé par `kill_shell` via `BackgroundShells`) : si la tâche est `RUNNING`, tuer d'abord les **descendants** du processus, puis le processus lui-même, exactement comme le fait déjà le chemin synchrone de `BashTool` (`process.descendants().forEach(ProcessHandle::destroyForcibly); process.destroyForcibly();`). L'état passe `KILLED`, le message de confirmation est inchangé (« Commande `<id>` arrêtée. »).

### Cas d'erreur / variantes

| Situation | Comportement attendu |
|-----------|---------------------|
| Tâche déjà `EXITED` | Inchangé : « était déjà terminée (…) », aucun kill |
| Second appel `kill()` (déjà `KILLED`) | Idempotent : redit l'état, ne relance pas de kill |
| Processus sans descendant | Inchangé fonctionnellement : seul le processus est tué |
| Descendant déjà mort entre le relevé et le kill | Sans effet (`destroyForcibly` sur un handle mort est sans conséquence) |

---

## Critères d'acceptation

- [ ] Un `BackgroundShell` dont le processus a lancé un enfant de longue durée (`sleep … & wait`) : après `kill()`, l'enfant **n'est plus vivant** (prouvé par `ProcessHandle.isAlive()` sur le handle relevé avant le kill).
- [ ] Après `kill()`, le processus lui-même n'est plus vivant et l'état est `KILLED`.
- [ ] `kill()` sur une tâche déjà terminée ne tue rien et rend le message « déjà terminée ».
- [ ] Un second `kill()` est idempotent.
- [ ] Le message de confirmation et la ligne d'état sont inchangés (pas de régression de forme).

---

## Périmètre

### Hors scope (explicite)
- Fin de vie échec/expiré et orphelins de fin de tour (**SF-308-02**).
- Fraîcheur de `process_status` (**SF-308-03**).
- Geste « tout arrêter » (**SF-308-04**).
- Le chemin synchrone de `BashTool` (déjà correct).

---

## Technique

### Composants impactés (runner uniquement)

| Fichier | Opération | Notes |
|---|---|---|
| `runner/.../BackgroundShell.java` | modif | `kill()` : tuer `process.descendants()` puis `process` |
| `runner/.../BackgroundShellKillTreeTest.java` | **création** | prouve la mort de l'arbre avec un vrai process |

Aucun endpoint, aucune table, aucune migration, aucun composant Angular.

### Migration Liquibase
- [x] Non applicable

---

## Plan de test

### Tests unitaires / intégration locale
- [ ] `BackgroundShellKillTreeTest` : un process `bash -c 'sleep 300 & wait'`, relever un descendant vivant, `kill()`, prouver que le descendant et le process sont morts ; idempotence ; tâche déjà terminée.
- [ ] (Assume un environnement POSIX avec `bash` — déjà requis par les tests runner existants ; sinon test ignoré proprement.)

### Isolation workspace
- [ ] Non applicable (purement local au runner, pas d'accès données).

---

## Dépendances
- Aucune subfeature bloquante. F-121/F-293 (tâches de fond) livrées.

## Notes et décisions
- **D1** On reproduit la séquence de `BashTool` (descendants **puis** process) : relever les descendants pendant que le parent vit, sinon l'arbre n'est plus traversable une fois le parent mort.
