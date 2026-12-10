# Mini-spec — F-293 / SF-293-03 L'agent instrumente ses scripts longs et lit leur avancement

## Identifiant
`F-293 / SF-293-03`

## Feature parente
`F-293` — Suivre les process qui tournent en arrière-plan

## Statut
`in-progress`

## Date de création
2026-12-09

## Branche Git
`feat/SF-293-03-processus-agent`

---

## Objectif
Quand le poste suit les travaux de fond, l'agent reçoit la convention `CG_PROGRESS` dans la description (stable) de
`bash` et un outil `process_status` qui lui rend l'avancement des travaux du poste.

## Comportement attendu

### Cas nominal
1. Terminal sur poste, hors Teams, poste annonçant `process_progress` : la description de `bash` gagne le littéral
   `ProcessToolCatalog.BASH_CONVENTION` (lancer un long process en `run_in_background`, jamais en `nohup` muet ;
   publier `name`/`total`/`pid`, puis `done`/`step`, puis `state` final ; exemples bash, Python, PowerShell).
2. Même condition : l'outil `process_status` (`nom` facultatif) est déclaré, après `kill_shell`.
3. Appel : servi par la gateway (`ProcessToolExecutor`) — process du compte du tour sur le poste du terminal, filtrés
   par nom ; texte par process : état (en cours / silencieux depuis N / fini / échec / arrêté / perdu de vue),
   « 12/48 comptes (25 %) », étape, durée, fin estimée, code, sujet (`[ce sujet]` ou nom), message, dernières lignes.
4. Admis en mode plan (lecture seule). Scène Jarvis : `GENERIQUE`, « Avancement des travaux de fond ».

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Poste sans `process_progress` (runner ancien) | Ni outil, ni convention (rien ne change) | — |
| Terminal d'un autre compte / sans poste | Résultat d'erreur, aucune lecture | — |
| Lecture en échec | « momentanément indisponible », la boucle continue | — |
| Aucun process | « Aucun travail de fond suivi… » | — |

## Critères d'acceptation
- [ ] Outil et convention déclarés seulement avec la capacité ; déclaration identique d'un tour à l'autre (cache).
- [ ] L'appel est servi par la gateway, sans aller-retour poste.
- [ ] Texte : pourcentage, fin estimée, silence, sujet, filtre par nom.
- [ ] Isolation : terminal d'un autre compte refusé sans lecture.
- [ ] Scène Jarvis déclarée (garde `JarvisSceneRegistryGuardTest`).

## Périmètre
### Hors scope (explicite)
- Écran (SF-293-04). Arrêter un travail de fichier.
- Consigne système : rien n'y est ajouté (la convention vit dans la description d'outil, stable).

## Valeurs initiales
Non applicable (aucune entité).

## Contraintes de validation
| Champ | Obligatoire | Longueur max | Format | Unicité | Normalisation |
|-------|-------------|-------------|--------|---------|---------------|
| nom | Non | — | texte | — | strip, minuscules, sous-chaîne |

## Technique
### Endpoint(s)
Aucun (outil d'agent).
### Tables impactées
| Table | Opération | Notes |
|-------|-----------|-------|
| `background_processes` | SELECT | via `BackgroundProcessService.list` (filtre `user_id`) |
### Migration Liquibase
- [x] Non applicable
### Composants Angular
- `jarvis-scene-registry.json` — entrée `process_status`.

## Plan de test
### Tests unitaires
- [ ] `ProcessToolExecutorTest` — texte (%, fin estimée, sujet, dernières lignes), silencieux, filtre, vide, isolation.
### Tests d'intégration
- [ ] `AtelierChatServiceProcessToolTest` — déclaration conditionnelle, stabilité, appel servi par la gateway.
- [ ] `JarvisSceneRegistryGuardTest`, `AtelierChatServiceBackgroundBashTest` (non-régression).
### Isolation
- [x] Applicable — `ProcessToolExecutorTest.isolationTerminalDUnAutreCompte`.

## Dépendances
- SF-293-01 (service et table) — mergée.
- SF-293-02 (capacité runner) — la déclaration attend que le poste l'annonce.

## Préoccupations transversales
| Préoccupation | Cochée | Composants impactés |
|---|---|---|
| Auth / Principal | Non | — |
| Contexte tenant | Oui | `ProcessToolExecutor` (compte du tour = propriétaire du terminal ; poste du terminal) |
| Plans / limites | Non | — |
| Navigation / routing | Non | — |

## Notes et décisions
- Préfixe caché (F-134) : la description de `bash` change **une fois** quand le poste se met à annoncer la capacité,
  puis reste stable. Aucun contenu volatil dans la consigne système.
