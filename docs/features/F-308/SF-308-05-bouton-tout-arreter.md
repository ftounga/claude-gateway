# Mini-spec — F-308 / SF-308-05 — Bouton « Tout arrêter »

## Identifiant
`F-308 / SF-308-05`

## Feature parente
`F-308` — Maîtriser les tâches de fond

## Statut
`ready`

## Date de création
2026-12-23

## Branche Git
`feat/SF-308-05-bouton-tout-arreter`

---

## Objectif

> Donner au PO, à l'écran, un bouton « Tout arrêter » qui déclenche le même arrêt que la commande agent `kill_all_shells` (SF-308-04) : toutes les commandes de fond en cours et leurs enfants, avec confirmation et retour visible.

Carve-out de SF-308-04 (validé par le PO) : SF-308-04 a livré la **commande agent** ; SF-308-05 livre le **bouton**.

---

## Comportement attendu

### Cas nominal

1. Dans le bandeau des travaux de fond (`app-background-processes`, variante `terminal`), quand **au moins une** tâche est en cours (`runningCount() > 0`), un bouton **« Tout arrêter »** apparaît dans l'en-tête.
2. Au clic : **confirmation `MatDialog`** (`ConfirmDialogComponent`, action destructive) — « Arrêter toutes les commandes de fond ? Les processus et leurs enfants seront arrêtés ; ce qui tourne sera perdu. »
3. Si confirmé : appel `POST /api/processes/stop-all?workspaceId=<sujet>`. La gateway charge le sujet (`WorkspaceService.requireOwned(userId, workspaceId)`), construit la cible (`RunnerTargets.of`), appelle `RunnerToolGateway.killAllShells(target, callId)`, et rend `{ ok, message }` (la confirmation du runner, ou un message d'erreur propre — jamais de stacktrace).
4. Retour via **`MatSnackBar`** (le message rendu), puis **`refresh()`** du bandeau pour refléter l'arrêt.

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Confirmation annulée | Rien n'est appelé | — |
| `workspaceId` d'un sujet non possédé | 404 indiscernable (`requireOwned`) ; rien n'est arrêté | 404 |
| Runner indisponible / outil non activé | `{ ok:false, message }` lisible en snack-bar ; aucune stacktrace | 200 |
| Aucune tâche en cours | Le bouton n'est pas affiché | — |

---

## Critères d'acceptation

- [ ] Le bouton « Tout arrêter » n'apparaît que lorsque `runningCount() > 0` (variante terminal).
- [ ] Le clic ouvre une confirmation `MatDialog` ; annuler n'appelle pas le backend.
- [ ] Confirmer appelle `POST /api/processes/stop-all` avec le `workspaceId` du sujet, puis affiche un `MatSnackBar` et rafraîchit le bandeau.
- [ ] L'endpoint lit sous `WorkspaceService.requireOwned(userId, workspaceId)` : un sujet d'autrui rend 404, rien n'est arrêté.
- [ ] L'endpoint ne renvoie jamais de stacktrace ; une erreur runner devient `{ ok:false, message }`.
- [ ] Aucune nouvelle scène Jarvis (l'outil `kill_all_shells` existe déjà, SF-308-04) ; couleurs/polices/espacements conformes à `DESIGN_SYSTEM.md` ; pas de `window.confirm`.

---

## Périmètre

### Hors scope (explicite)
- La commande agent `kill_all_shells` (livrée en SF-308-04).
- La fraîcheur de l'état `process_status` (SF-308-03).
- Variante `panel` (« Voir travailler », multi-postes) : le bouton est réservé au terminal d'un sujet.
- Relancer/reprendre une tâche arrêtée.

---

## Technique

### Endpoint
| Méthode | URL | Auth | Rôle |
|---|---|---|---|
| POST | `/api/processes/stop-all?workspaceId={id}` | Oui | accès runner (`AtelierAccessService.requireRunnerAccess`) + `requireOwned` |

### Composants
- Backend : `BackgroundProcessStopService` (nouveau : `requireOwned` → `RunnerTargets.of` → `killAllShells`), endpoint dans `BackgroundProcessController`, DTO `StopAllResponse(ok, message)`.
- Frontend : `background-process.service.ts` (`stopAll(hostId, workspaceId)`), `background-processes.component.ts` (bouton en-tête + `MatDialog` + `MatSnackBar` + `refresh`), modèle `StopAllResponse`.

### Tables / migration
- Aucune. (La table `background_processes` n'est pas touchée.)

---

## Plan de test

### Backend (`BackgroundProcessStopServiceTest`, `BackgroundProcessControllerStopAllTest`)
- [ ] `stopAll` d'un sujet possédé → appelle `killAllShells` avec la cible du sujet, rend `{ ok, message }` .
- [ ] Sujet non possédé → `requireOwned` lève (404), `killAllShells` jamais appelé (isolation).
- [ ] Erreur runner → `{ ok:false, message }`, aucune exception propagée.

### Frontend (`background-processes.component.spec.ts`)
- [ ] Bouton présent si une tâche RUNNING, absent sinon.
- [ ] Annuler la confirmation n'appelle pas `stopAll`.
- [ ] Confirmer appelle `stopAll(hostId, workspaceId)`, affiche le snack-bar, rafraîchit.

### Isolation workspace
- [ ] Applicable — `requireOwned(userId, workspaceId)` côté endpoint (testé).

---

## Dépendances
- **SF-308-04** (commande `kill_all_shells` + `RunnerToolGateway.killAllShells` + `BackgroundShells.killAll`) — **mergée** (#1980).
- SF-308-01 (kill de l'arbre) — mergée (#1978).

## Notes et décisions
- **D1** Réutilise `ConfirmDialogComponent` existant (design system), aucun dialog neuf.
- **D2** La portée de l'arrêt est celle de `kill_all_shells` (SF-308-04) ; le bouton ne fait que la déclencher depuis l'écran.
