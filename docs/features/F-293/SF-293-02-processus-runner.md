# Mini-spec — F-293 / SF-293-02 Le runner suit les process de fond et en pousse l'avancement

## Identifiant
`F-293 / SF-293-02`

## Feature parente
`F-293` — Suivre les process qui tournent en arrière-plan

## Statut
`in-progress`

## Date de création
2026-12-09

## Branche Git
`feat/SF-293-02-processus-runner`

---

## Objectif
Le runner lit la convention `CG_PROGRESS` (fichiers et sortie des commandes de fond), suit a minima toute commande
`run_in_background`, et pousse l'instantané à la gateway ; il pose `CG_PROGRESS_DIR` dans l'environnement de chaque
commande.

## Comportement attendu

### Cas nominal
1. **Environnement** : toute commande `bash` (synchrone ou de fond) reçoit
   `CG_PROGRESS_DIR = ~/.claude-gateway/progress/<appel>` (identifiant de l'appel d'outil, `[A-Za-z0-9_-]{1,64}`) ;
   hors appel, la racine. Le dossier n'est pas créé par le runner (le script fait `mkdir -p`).
2. **Convention** (`ProgressConvention`) : une ligne = un objet JSON (préfixe `CG_PROGRESS ` facultatif dans un
   fichier, obligatoire sur la sortie) ; champs facultatifs `name`, `step`, `done`, `total`, `unit`, `msg`, `state`,
   `exit`, `pid`, `log` ; fusion ligne à ligne ; ligne invalide ignorée ; dernière ligne sans saut de ligne ignorée ;
   bonus OSC 9;4 sur la sortie.
3. **Fichiers** (`ProgressFiles`) : `<racine>/*.jsonl` (sans appel) et `<racine>/<appel>/*.jsonl`. Lecture des 64
   derniers Ko. État : `done`/`failed` déclarés ; `LOST` si `pid` déclaré mort et silence > 2 min ; sinon `RUNNING`.
   Montré si modifié depuis moins de 24 h. `log` déclaré : ses 8 dernières lignes. Ménage horaire : finis > 7 j,
   tout fichier > 30 j, dossiers d'appel vides > 1 j.
4. **Commandes de fond** : suivies même muettes — état (`RUNNING`, `DONE` code 0, `FAILED` sinon, `KILLED`),
   début/fin, dernier signe, 8 dernières lignes (lignes de convention et séquences ANSI retirées), appel d'outil ;
   lignes `CG_PROGRESS {…}` et OSC 9;4 lues au fil de la sortie.
5. **Remontée** (`ProcessWatcher`) : toutes les 5 s, instantané (en cours d'abord, 30 au plus) ; envoyé à
   `POST /runner/processes` s'il a changé, ou toutes les 60 s tant qu'un process est montré ; à vide : un seul envoi.
6. **Capacité** `process_progress` annoncée avec `bash_background`.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Gateway ancienne (route inconnue) | Pause de 10 min, un seul message console | 404/405 |
| Réseau / 5xx | Réessai au relevé suivant | — |
| Pas de jeton | Rien ne part (401 local) | — |
| Fichier illisible, dossier hors forme, nom de fichier exotique | Ignoré / nom assaini, le reste continue | — |
| Fichier énorme | Seuls les 64 derniers Ko sont lus | — |
| Environnement non modifiable | La commande part sans `CG_PROGRESS_DIR` | — |

## Critères d'acceptation
- [ ] `CG_PROGRESS_DIR` posé (sous-dossier de l'appel ; racine hors appel).
- [ ] Parseur : lignes valides, invalides, partielles, champs mal typés, bornes, OSC 9;4.
- [ ] Fichier → clé `file:<appel>/<nom>`, état déclaré / perdu / en cours, journal déclaré, ménage.
- [ ] Commande de fond muette suivie (état, code, fin, dernières lignes, appel) ; avec convention : avancement lu.
- [ ] Instantané poussé seulement s'il change ou toutes les 60 s ; repli propre d'une gateway ancienne.
- [ ] Capacité `process_progress` annoncée.
- [ ] Démonstration **en vrai** : un script bash lancé en `nohup … &` et un script Python en `run_in_background`
  publient leur progression, vus en cours puis finis / en échec.

## Périmètre
### Hors scope (explicite)
- Découvrir un `nohup` qui ne publie rien (invisible par construction ; la doctrine SF-293-03 l'évite).
- Arrêter un process de fichier depuis l'application.
- Contrat runner ↔ gateway par WebSocket (la remontée est HTTP, comme la Vigie).

## Valeurs initiales
| Champ | Valeur initiale | Règle |
|-------|----------------|-------|
| startedAt (fichier) | création du fichier, sinon première vue | fixé à la première vue |
| state | RUNNING | sauf fin déclarée / pid mort |

## Contraintes de validation
| Champ | Obligatoire | Longueur max | Format | Unicité | Normalisation |
|-------|-------------|-------------|--------|---------|---------------|
| name / step / unit / msg / log | Non | 80 / 120 / 16 / 200 / 500 | texte | — | contrôles retirés, strip |
| done / total | Non | — | nombre ≥ 0 (nombre ou texte numérique) | — | sinon ignoré |
| state | Non | — | running, done, failed | — | minuscules |
| pid | Non | — | entier > 0 | — | — |
| ligne | — | 4 096 | objet JSON | — | sinon ignorée |
| nom de fichier | — | 80 | `*.jsonl` | — | `[^A-Za-z0-9._-]` → `_` |

## Technique
### Endpoint(s)
| Méthode | URL | Auth | Rôle minimum |
|---------|-----|------|-------------|
| POST (appelé) | `/api/runner/processes` | `X-Runner-Token` | runner |

### Tables impactées
Aucune (runner).

### Migration Liquibase
- [x] Non applicable

## Plan de test
### Tests unitaires
- [ ] `ProgressConventionTest` — valides, invalides, partielles, mal typées, bornes, préfixe obligatoire sur la sortie, OSC.
- [ ] `ProgressFilesTest` — appel / sans appel, états, perdu, silencieux sans pid, vieux masqués, journal, noms
  exotiques, gros fichier, ménage.
- [ ] `ProcessWatcherTest` — change/ne change pas, battement, vide une fois, 404 → pause, 5xx → réessai, tri et borne.
### Tests d'intégration
- [ ] `BackgroundProgressTest` — commande muette, lignes CG_PROGRESS, arrêt, `CG_PROGRESS_DIR`.
- [ ] `ProgressDemoScriptsTest` — scripts réels bash (`nohup`) et Python (fond, échec ; synchrone, succès).
- [ ] `ToolRouterTest`, `ProjectScopesTest` — capacité annoncée.
### Isolation
- [x] Non applicable côté runner — le compte et le poste viennent du jeton côté gateway (SF-293-01).

## Dépendances
- SF-293-01 (route gateway) — sans elle, le runner se met en pause 10 min (aucune régression).

## Préoccupations transversales
| Préoccupation | Cochée | Composants impactés |
|---|---|---|
| Auth / Principal | Non (jeton existant réemployé) | — |
| Contexte tenant | Non (porté par la gateway) | — |
| Plans / limites | Non | — |
| Navigation / routing | Non | — |

## Notes et décisions
- `ToolContext.callId()` (méthode par défaut, nulle) porté par l'aiguilleur : seule voie pour nommer le dossier.
- Le runner doit être **mis à jour sur les postes** pour bénéficier de F-293.
