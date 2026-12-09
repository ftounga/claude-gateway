# Mini-spec — [F-292 / SF-292-02] Corbeille, restauration, renommer, périmètre (outils de l'agent)

## Identifiant
`F-292 / SF-292-02`

## Feature parente
`F-292` — Gérer les sujets depuis le terminal

## Statut
`in-progress`

## Date de création
2026-12-09

## Branche Git
`feat/SF-292-02-corbeille-renommer`

---

## Objectif
Au terminal du poste, l'agent peut mettre un sujet à la corbeille (après confirmation, restaurable 30 jours), le
restaurer, le renommer (étiquette et dossier) et redéfinir son périmètre ; un sujet archivé disparaît de toutes les
listes.

## Comportement attendu

### Cas nominal
- **Modèle** : `workspaces.archived_at` (corbeille ou fusion), `merged_into_id` (posé par SF-292-03),
  `scope_description` (≤ 1 000). Les quatre lectures de liste de `WorkspaceRepository` excluent `archived_at`
  non nul ; la lecture par id (`findByIdAndUserId`) les voit toujours (D2).
- **`supprimer_sujet(sujet)`** : résolution parmi les sujets vivants du poste du terminal (id, nom ou dossier,
  casse ignorée) → refus si le sujet travaille (`HostTurnActivity.subjectBusy`) → **porte « Autoriser /
  Refuser »** (détail : corbeille, 30 jours, dossier non touché ; pas de « toujours autoriser ») → accord :
  `archived_at = now`. Rien n'est envoyé au poste. Résultat : date limite de restauration, rappel que le dossier
  reste sur le poste.
- **`restaurer_sujet(sujet)`** : résolution dans la corbeille du poste → `archived_at = null` ; refus si un sujet
  vivant occupe le même dossier.
- **`renommer_sujet(sujet, nom, dossier=true)`** : nom en liste blanche (`SubjectFolderOps.safePath`, sans `/`) ;
  refus si un sujet vivant occupe déjà le dossier cible ou si le sujet travaille ; déplacement du dossier par le
  runner (`SubjectFolderOps.move`, même parent) puis `name` + `project_path` en base. `dossier=false` : étiquette
  seule, aucun appel au poste. Échec de la base après déplacement → le dossier est remis en place.
- **`perimetre_sujet(sujet, perimetre)`** : posé (vide = effacé) ; montré par `sujets_etat` (« - Périmètre : … »).
- **Purge** quotidienne (`SubjectTrashPurge`, 03:40) : corbeille de plus de 30 jours → `WorkspaceService.delete`
  (chemin F-69). Les sujets fusionnés ne sont pas purgés.
- **Suppression du poste** : ses sujets archivés sont purgés (ils ne bloquent pas la suppression).
- **Purge du compte** : archivés compris.

### Cas d'erreur
| Situation | Comportement attendu |
|---|---|
| Outil appelé hors du terminal du poste | Refus, rien ne s'exécute (et l'outil n'est pas déclaré) |
| Sujet introuvable / d'un autre poste / d'un autre compte | « Aucun sujet … » + liste des sujets du poste ; rien ne change |
| Nom ambigu | « désigne plusieurs sujets » + ids |
| Refus ou silence à la porte | « Suppression non autorisée » ; sujet intact |
| Sujet occupé (tour, routine) | Refus explicite ; rien ne change |
| Renommer : dossier cible existant sur le poste | `TARGET_EXISTS` → rien renommé ni écrasé |
| Renommer : poste injoignable / commande refusée | Rien ne change ; proposition « étiquette seule » |
| Restaurer : dossier repris par un sujet vivant | Refus (`HostProjectExistsException`) |
| Périmètre > 1 000 caractères | Refus |
| Terminal du poste, Teams, relevé, projet hébergé visé | Refus « seul un sujet d'un poste » |

## Critères d'acceptation
- [ ] Un sujet à la corbeille n'apparaît dans aucune liste (`listByHost`, `list`, `findByUserIdAndHostId`, sans poste) mais se lit par son id.
- [ ] `supprimer_sujet` ne met à la corbeille qu'après « Autoriser » ; refus / délai = rien ; l'option « toujours autoriser » n'est pas offerte.
- [ ] `restaurer_sujet` rend le sujet ; refus si le dossier est repris.
- [ ] `renommer_sujet` déplace le dossier par le runner puis le sujet suit ; aucun écrasement ; échec = rien ne change.
- [ ] `perimetre_sujet` pose le périmètre, visible dans `sujets_etat`.
- [ ] Purge à J+30 par le chemin F-69 ; un sujet fusionné n'est pas purgé.
- [ ] Isolation : résolution limitée au poste du terminal possédé et au compte ; test dédié.
- [ ] Les 4 outils ont leur scène Jarvis (S10).
- [ ] Non-régression : `create_subject`, suppression F-69 depuis l'écran, `sujets_etat`.

## Plan de test
- Unitaires : `SubjectToolExecutorTest` (garde, confirmation accord/refus/absence, occupé, isolation poste/compte,
  restaurer, renommer nominal/refus/rollback/étiquette seule, périmètre) ; `WorkspaceServiceSubjectArchiveTest`
  (corbeille, double corbeille, non-sujets, isolation, restauration et collision, fusionné non restaurable,
  renommage + doublon, périmètre) ; `SubjectFolderOpsTest`.
- Boucle : `AtelierChatServiceHandoffTest` (outils déclarés au poste seulement, porte traversée avec accord,
  silence = refus, pas de « toujours autoriser »).
- Intégration (base H2 + migration) : `SubjectArchiveIntegrationTest` (listes vs id, corbeille du poste, isolation
  alice/bob, restauration, purge J+30 vs récent vs fusionné, purge à la suppression du poste).
- Garde : `JarvisSceneRegistryGuardTest`.

## Impacts
- Table `workspaces` : 3 colonnes nullables + index `archived_at` (migration `292-02-workspace-archive.xml`,
  compatible rollout à deux versions ; rollback = retrait des colonnes).
- Endpoints : aucun (SF-292-04 pour l'écran). Runner : **aucune mise à jour**.
- Composants : `WorkspaceRepository`, `WorkspaceService`, `AccountService` (purge), `RunnerHostController.delete`,
  `SubjectsStateService`, `AtelierChatService` (déclaration, aiguillage, porte), `atelier/sujets/*`,
  `SceneStepLabels`, registre des scènes Jarvis.

### Préoccupations transversales
- **Contexte tenant** (coché) — composants qui résolvent un sujet ou un poste : `SubjectToolExecutor.resolve`
  (poste du terminal possédé + `user_id`), `WorkspaceService.trash/restore/renameSubject/setScope`
  (`requireOwned`), `findTrashOfHost` (`user_id` + `host_id`), `SubjectTrashPurge` (requête système, suppression
  par le propriétaire de chaque ligne), `purgeArchivedOfHost` (`user_id`).
- **Navigation / routing** (coché, traité en SF-292-04) — un lien profond `/atelier/:id` vers un sujet à la
  corbeille se lit encore par id : l'écran ajoutera le bandeau / la redirection.
- Auth, plans/limites : non concernés.

## Contraintes de validation
| Champ | Règle |
|---|---|
| `sujet` | id, nom ou dossier exact (casse ignorée) parmi les sujets du poste |
| `nom` (dossier) | `safePath`, sans `/` ni `\`, ≤ 255 ; étiquette seule : non vide, ≤ 255 |
| `perimetre` | ≤ 1 000, vide = effacé |
| rétention | 30 jours (`TRASH_RETENTION_DAYS`) |

## Hors périmètre
Fusion, déplacement de chantier, références aux anciens noms (SF-292-03) ; écran (SF-292-04) ; suppression du
dossier du poste (jamais).
