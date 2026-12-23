# Mini-spec — F-308 / SF-308-03 — Fraîcheur de l'état des tâches de fond

## Identifiant
`F-308 / SF-308-03`

## Feature parente
`F-308` — Maîtriser les tâches de fond

## Statut
`ready`

## Date de création
2026-12-23

## Branche Git
`feat/SF-308-03-fraicheur-etat`

---

## Objectif

> Dans `process_status`, l'âge d'une tâche **terminée** est le temps écoulé **depuis sa fin** (recalculé à l'appel), et non la durée pendant laquelle elle a tourné — pour qu'un relevé de la veille ne s'affiche plus « fini depuis 3 min ».

---

## Comportement attendu

### Le défaut (constat PO, vérifié dans le code)

`ProcessDigest.describe(...)` compose, pour **chaque** tâche : `… — depuis <durée>` où
`durée = between(startedAt, endedAt != null ? endedAt : now)`. Pour une tâche **terminée**, cette durée est son **temps d'exécution** (`endedAt − startedAt`), mais le mot « depuis » la fait lire comme « il y a N ». Une tâche qui a tourné 3 min hier s'affiche donc encore « fini — depuis 3 min » aujourd'hui. `now` est pourtant déjà frais (`OffsetDateTime.now(clock)`) : le défaut est le **sens du nombre**, pas une donnée figée.

### Cas nominal (après correctif)

- Tâche **en cours** (`RUNNING`, `endedAt` nul) : inchangé — `depuis <now − startedAt>` (temps écoulé depuis le début).
- Tâche **terminée** (`DONE`/`FAILED`/`KILLED`/`LOST`, `endedAt` présent) : `terminée il y a <now − endedAt>` (recalculé à l'appel), avec le temps d'exécution conservé entre parenthèses : `(a tourné <endedAt − startedAt>)`. En dessous d'une minute depuis la fin : « à l'instant » au lieu de « il y a 0 s ».
  - Exemple veille : `Relevé WAF AWS — fini — terminé il y a 17 h (a tourné 3 min) — code 0`.
- `turnNote` (SF-308-02) ne liste que les tâches `RUNNING` → inchangé.

### Cas d'erreur / variantes

| Situation | Comportement attendu |
|-----------|---------------------|
| `endedAt` nul alors que l'état n'est pas `RUNNING` (donnée incohérente) | Repli sûr : traité comme « à l'instant » (pas de durée négative, jamais d'exception) |
| `now` antérieur à `endedAt` (horloge/instantané) | Durée bornée à 0 → « à l'instant » (jamais de négatif) |
| Tâche en cours | Aucune régression : « depuis N » = temps écoulé depuis le début |

---

## Critères d'acceptation

- [ ] Une tâche terminée dont `endedAt` est « hier » affiche « terminée il y a <~17 h> », pas « depuis 3 min ».
- [ ] Le temps d'exécution reste lisible : « (a tourné <endedAt − startedAt>) ».
- [ ] Une tâche terminée il y a moins d'une minute affiche « à l'instant ».
- [ ] Une tâche en cours reste à « depuis <temps écoulé depuis le début> » (aucune régression).
- [ ] L'âge est recalculé à chaque appel à partir de `now` (horloge injectée) — prouvé par un test avec deux `now` différents.
- [ ] `turnNote` (tâches en cours) et l'isolation `(user_id, host_id, workspace_id)` inchangés.

---

## Périmètre

### Hors scope (explicite)
- L'affichage **frontend** des process (F-293 / SF-293-01) calcule ses propres durées côté navigateur ; le besoin PO vise `process_status` (outil agent) → hors scope ici, noté pour suivi.
- Transitions d'état (déjà fidèles — F-293, « un instantané en retard ne ressuscite pas un process fini »).
- kill / bouton / note de fin de tour (SF-308-01/02/04/05).

---

## Technique

### Composants impactés (backend uniquement)

| Fichier | Opération | Notes |
|---|---|---|
| `backend/.../runner/process/ProcessDigest.java` | modif | `describe()` : âge d'une tâche terminée = `now − endedAt` (« terminée il y a … (a tourné …) » / « à l'instant ») ; `RUNNING` inchangé. Fonctions pures. |
| `backend/.../runner/process/ProcessDigestFreshnessTest.java` | **création** | test pur, horloge/`now` injectés |

Aucun endpoint, aucune table, aucune migration, aucun composant Angular.

### Migration Liquibase
- [x] Non applicable

---

## Plan de test

### Tests unitaires (`ProcessDigestFreshnessTest`, pur)
- [ ] Tâche terminée hier (`endedAt = now − 17 h`, `startedAt = endedAt − 3 min`) ⇒ « terminée il y a 17 h » + « (a tourné 3 min) », **pas** « depuis 3 min ».
- [ ] Même tâche lue à deux `now` différents ⇒ « il y a » augmente (preuve du recalcul).
- [ ] Terminée il y a 20 s ⇒ « à l'instant ».
- [ ] Tâche en cours ⇒ « depuis <écoulé> », inchangé.
- [ ] `now` < `endedAt` ⇒ « à l'instant » (jamais négatif).

### Isolation workspace
- [ ] Non applicable (fonction pure d'affichage ; l'isolation est faite en amont par `ProcessToolExecutor`, inchangé).

---

## Dépendances
- SF-308-02 (a ajouté `ProcessDigest.turnNote`) — mergée, à ne pas casser.

## Notes et décisions
- **D1** On garde le temps d'exécution (« a tourné N ») en plus du « il y a N » : la fraîcheur ne doit pas faire perdre l'info de durée.
- **D2** Scope limité à `process_status` (outil agent) ; l'écran F-293 a sa propre horloge côté navigateur (hors scope, signalé).
