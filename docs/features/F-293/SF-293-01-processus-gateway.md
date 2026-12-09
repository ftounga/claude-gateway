# Mini-spec — F-293 / SF-293-01 La gateway reçoit, range et rend les process de fond

## Identifiant
`F-293 / SF-293-01`

## Feature parente
`F-293` — Suivre les process qui tournent en arrière-plan (cadrage `CADRAGE-F-293-suivi-des-process-en-arriere-plan.md`)

## Statut
`in-progress`

## Date de création
2026-12-09

## Branche Git
`feat/SF-293-01-processus-gateway`

---

## Objectif
La gateway reçoit l'instantané des process de fond d'un poste, le range par compte et par poste (sujet retrouvé par
l'appel d'outil), le rend à l'écran, et notifie la fin ou l'échec d'un long process.

## Comportement attendu

### Cas nominal
1. Le runner envoie `POST /runner/processes` (`X-Runner-Token`) avec `{"processes":[{…}]}` — l'instantané **complet**
   des process qu'il suit. Chaque entrée : `key` (obligatoire), `source` (`FILE`/`BACKGROUND`), `name`, `callId`,
   `state` (`RUNNING`/`DONE`/`FAILED`/`KILLED`/`LOST`), `step`, `done`, `total`, `unit`, `message`, `exitCode`,
   `startedAt`, `lastSignalAt`, `endedAt`, `tail` (lignes).
2. Pour chaque entrée : upsert de `background_processes` par (`host_id`, `process_key`), compte et poste **du jeton**.
3. Sujet : si `callId` est fourni et le sujet pas encore connu, `workspace_id` = celui de la ligne `runner_audit` du
   même compte, même poste, même `call_id` (48 h). Retenté aux instantanés suivants tant qu'il manque.
4. Une ligne `RUNNING` de ce poste absente de l'instantané passe `LOST` (« Perdu de vue : le runner a redémarré ou le
   suivi s'est arrêté »), `ended_at` = maintenant.
5. Transition `RUNNING` → `DONE` d'un process d'au moins 2 min → `PushEvent.PROCESS_DONE` ; → `FAILED`/`LOST` →
   `PROCESS_FAILED` (lien `/atelier/{sujet}` ou `/forge/voir`). Une seule notification par process (`notified`).
6. Ménage à l'ingestion : lignes du poste finies depuis plus de 7 jours supprimées.
7. `GET /api/processes?hostId=&workspaceId=` (droit runner : Forge ou Vigie, `requireRunnerAccess`) : process du compte en cours, ou finis depuis 24 h,
   en cours d'abord puis plus récents ; filtres facultatifs ; nom du poste et du sujet joints ; `now` serveur.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Jeton runner absent / invalide / révoqué | `{"error":"Jeton runner refusé."}`, rien rangé | 401 |
| Corps absent ou sans `processes` | `{"error":…}` | 400 |
| Plus de 30 entrées | Les 30 premières seulement sont rangées | 200 |
| Entrée sans `key` ou `key` hors forme | Entrée ignorée, les autres rangées | 200 |
| Champs trop longs | Tronqués aux bornes | 200 |
| `hostId`/`workspaceId` d'un autre compte en lecture | Liste vide (rien ne fuit) | 200 |
| Ni Forge ni Vigie | Refus standard d'`AtelierAccessService.requireRunnerAccess` | 403 |
| Non authentifié | Refus standard | 401 |

## Critères d'acceptation
- [ ] Un instantané valide crée puis met à jour (même clé) une ligne par process, compte/poste du jeton.
- [ ] Le sujet est retrouvé par `call_id` seulement depuis `runner_audit` du même compte ET même poste.
- [ ] Un process en cours disparu de l'instantané passe `LOST`.
- [ ] Notification `PROCESS_DONE` / `PROCESS_FAILED` une seule fois, seulement pour une durée ≥ 2 min.
- [ ] `GET /api/processes` ne rend que les process du compte connecté ; filtres respectés ; finis > 24 h exclus.
- [ ] 401 sans jeton ; 400 sans corps ; entrées invalides ignorées sans faire échouer l'instantané.
- [ ] Migration additive (nouvelle table), compatible rollout à deux versions.
- [ ] `POST /runner/processes` déclaré explicitement dans `RunnerSecurityConfig` (pas de joker).

## Périmètre

### Hors scope (explicite)
- Le runner (SF-293-02), l'outil agent (SF-293-03), l'écran (SF-293-04).
- Arrêter un process depuis l'écran (déjà possible par l'agent avec `kill_shell`).
- Historique au-delà de 7 jours.

## Valeurs initiales
| Champ | Valeur initiale | Règle |
|-------|----------------|-------|
| state | celui de l'entrée, `RUNNING` par défaut | `LOST` posé par la gateway seulement |
| notified | false | true après la notification de fin |
| first_seen_at | maintenant | jamais modifié |
| started_at | entrée, sinon maintenant | jamais reculé |

## Contraintes de validation
| Champ | Obligatoire | Longueur max | Format | Unicité | Normalisation |
|-------|-------------|-------------|--------|---------|---------------|
| key | Oui | 200 | `[A-Za-z0-9:._@/-]+` | (host_id, key) | strip |
| source | Non | — | FILE, BACKGROUND (défaut FILE) | — | majuscules |
| name | Non | 80 | texte | — | strip, défaut = key |
| callId | Non | 64 | `[A-Za-z0-9_-]+` | — | strip |
| state | Non | — | RUNNING, DONE, FAILED, KILLED, LOST | — | majuscules, inconnu = RUNNING |
| step | Non | 120 | texte | — | strip |
| unit | Non | 16 | texte | — | strip |
| message | Non | 200 | texte | — | strip |
| done / total | Non | — | nombre fini ≥ 0 | — | négatif/NaN = absent |
| tail | Non | 8 lignes × 240, 2 000 au total | texte | — | caractères de contrôle retirés |
| processes | Oui | 30 entrées | liste | — | au-delà ignorées |

## Technique

### Endpoint(s)
| Méthode | URL | Auth | Rôle minimum |
|---------|-----|------|-------------|
| POST | `/api/runner/processes` | `X-Runner-Token` (contrôleur) | runner du poste |
| GET | `/api/processes` | JWT | droit runner (Forge ou Vigie) |

### Tables impactées
| Table | Opération | Notes |
|-------|-----------|-------|
| `background_processes` | INSERT / UPDATE / SELECT / DELETE | nouvelle |
| `runner_audit` | SELECT | `call_id` → `workspace_id` (user + host) |
| `user_notifications` | INSERT | via `PushNotificationService` |

### Migration Liquibase
- [x] Oui — `293-01-background-processes.xml` (nouvelle table, FK cascade `users`, `runner_hosts`)

### Composants Angular
- Aucun (SF-293-04).

## Plan de test

### Tests unitaires
- [ ] `BackgroundProcessServiceTest` — création, mise à jour, normalisation/bornes, entrée sans clé ignorée, >30
  entrées, `LOST` d'un absent, sujet par `call_id`, notification ≥ 2 min une seule fois, pas de notification < 2 min,
  ménage 7 j.

### Tests d'intégration
- [ ] `RunnerProcessControllerTest` (MockMvc) — 401 sans jeton, 400 sans corps, 200 et rangement.
- [ ] `BackgroundProcessControllerIT` — `GET /api/processes` : les siens seulement, filtres, finis > 24 h exclus.

### Isolation
- [x] Applicable — un compte B ne voit jamais les process du compte A (même en passant le `hostId` de A) ; un
  `call_id` d'un autre compte ne donne jamais de sujet.

## Dépendances
### Subfeatures bloquantes
- Aucune.
### Questions ouvertes impactées
- Aucune.

## Préoccupations transversales
| Préoccupation | Cochée | Composants impactés |
|---|---|---|
| Auth / Principal | Oui | `RunnerSecurityConfig` (route runner déclarée une par une), `RunnerTokenAuthenticator` réemployé ; les autres `/runner/**` inchangés |
| Contexte tenant | Oui | `BackgroundProcessService` (jeton → user/host ; lecture `runner_audit` filtrée user+host) ; `BackgroundProcessController` (`CurrentUser`) |
| Plans / limites | Non | — |
| Navigation / routing | Non | — |

## Notes et décisions
- Mode privé F-289 : `/api/runner/**` déjà exempté ; `/api/processes` passe sous la garde sans exemption.
- `PushEvent` gagne `PROCESS_DONE`, `PROCESS_FAILED` (non critiques, soumis aux préférences et à D7 de F-185).
