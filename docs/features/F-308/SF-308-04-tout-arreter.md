# Mini-spec — F-308 / SF-308-04 — « Tout arrêter » (commande à l'agent)

## Identifiant
`F-308 / SF-308-04`

## Feature parente
`F-308` — Maîtriser les tâches de fond

## Statut
`ready`

## Date de création
2026-12-23

## Branche Git
`feat/SF-308-04-tout-arreter`

---

## Objectif

> Un geste **« tout arrêter »** qui tue d'un coup **toutes** les tâches de fond du poste (arbre de processus compris) et le confirme, pour repartir d'une base saine — sans avoir à lister et tuer chaque `kill_shell` une par une.

---

## Décision de périmètre (importante)

Le cadrage F-308 (point 3) vise **deux entrées** : une **commande dite à l'agent** et un **bouton** dans l'écran. Ce sont deux responsabilités séparables (back vs front + endpoint). Pour livrer du **vérifié** plutôt que du non-testé :

- **SF-308-04 (cette mini-spec) = la commande à l'agent** : outil `kill_all_shells`, de bout en bout (runner → gateway → modèle), avec tests réels. C'est l'ask premier du PO (« lui demander de stopper tout »).
- **Le bouton UI « Tout arrêter » (MatDialog de confirmation + MatSnackBar + endpoint gateway) est porté en SF-308-05** — à cadrer/implémenter ensuite. Il réutilisera `kill_all_shells`.

---

## Comportement attendu

### Cas nominal

L'utilisateur dit « arrête tout » / « stoppe tout ». Le modèle appelle l'outil **`kill_all_shells`** (sans paramètre). La gateway relaie au runner (`RunnerToolGateway.killAllShells`), qui exécute `BackgroundShells.killAll()` : chaque tâche encore en cours est tuée **avec son arbre de processus** (via `BackgroundShell.kill()`, SF-308-01), puis un récapitulatif confirme : `Arrêté N tâche(s) de fond : bash_1 (…), bash_2 (…).`

### Cas d'erreur / variantes

| Situation | Comportement attendu |
|-----------|---------------------|
| Aucune tâche de fond en cours | « Aucune tâche de fond en cours à arrêter. » (idempotent, pas d'erreur) |
| Arrière-plan non activé sur le poste | L'outil n'est pas offert (déclaré seulement sous la capacité `bash_background`) ; un appel relayé rend `unsupported_tool` |
| Une tâche déjà terminée | Ignorée (seules les tâches en cours sont tuées) |

---

## Critères d'acceptation

- [ ] `kill_all_shells` est offert au modèle **seulement** quand le poste annonce `bash_background` ; absent sinon.
- [ ] Un appel `kill_all_shells` route vers `RunnerToolGateway.killAllShells`, qui appelle le runner avec le tool `kill_all_shells`.
- [ ] `BackgroundShells.killAll()` tue toutes les tâches en cours **et leurs enfants**, et rend un récapitulatif (nombre + id + commande courte).
- [ ] Aucune tâche en cours ⇒ message explicite, sans erreur (idempotent).
- [ ] L'outil figure au registre de scènes Jarvis (garde SF-234-04 verte).

---

## Périmètre

### Hors scope (explicite)
- **Le bouton UI** et son endpoint → **SF-308-05**.
- Le ciblage par sujet fin : le runner agit sur **toutes** les tâches de fond du poste (registre machine F-121) ; c'est le sens voulu de « repartir d'une base saine ».
- Relancer/reprendre une tâche tuée.

---

## Technique

### Composants impactés

| Fichier | Opération |
|---|---|
| `runner/.../BackgroundShells.java` | `killAll()` (tue l'arbre de chaque tâche en cours, récapitulatif) |
| `runner/.../BackgroundShell.java` | accès `commandLabel()` (commande courte pour le récap) |
| `runner/.../BashTool.java` | `killAllShells()` (ToolOutcome) |
| `runner/.../ToolRouter.java` | route `kill_all_shells` |
| `backend/.../runner/exec/RunnerToolGateway.java` | `killAllShells(target, callId)` |
| `backend/.../atelier/AtelierChatService.java` | déclaration `AgentTool("kill_all_shells")` (sous `bash_background`), routage, outcome, libellé, step-event |
| `frontend/.../jarvis/scenes/jarvis-scene-registry.json` | entrée `kill_all_shells` → scène S3 |

### Migration Liquibase
- [x] Non applicable

---

## Plan de test

### Tests
- [x] `BackgroundShellsKillAllTest` (runner, POSIX) : toutes les tâches + enfants tués, récap, idempotent, sans tâche.
- [x] `RunnerToolGatewayTest.killAllShellsCallsTheRunner`.
- [x] `AtelierChatServiceBackgroundBashTest` : déclaré sous capacité uniquement ; route vers la gateway et rend la confirmation.
- [x] `JarvisSceneRegistryGuardTest` (garde registre) verte avec le nouvel outil.

### Isolation workspace
- [ ] Non applicable directement (le runner agit sur le poste de l'utilisateur ; l'appel passe par la cible runner déjà résolue sous l'isolation existante).

---

## Dépendances
- SF-308-01 (kill de l'arbre) — **mergée** (#1978), réutilisée.

## Notes et décisions
- **D1** Le bouton UI est séparé en SF-308-05 pour livrer la commande vérifiée sans pousser de frontend non testé (discipline besoin #2).
- **D2** `kill_all_shells` rend une scène Jarvis S3 (famille `bash`), comme `kill_shell` — pas de nouvelle scène ni de rendu 3D à créer.
