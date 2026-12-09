# Mini-spec — [F-292 / SF-292-03] Fusionner des sujets, déplacer un chantier, signaler les références

## Identifiant
`F-292 / SF-292-03`

## Feature parente
`F-292` — Gérer les sujets depuis le terminal

## Statut
`in-progress`

## Date de création
2026-12-09

## Branche Git
`feat/SF-292-03-fusionner-deplacer`

---

## Objectif
Au terminal du poste, l'agent fusionne un ou plusieurs sujets dans un autre (fichiers, chantiers, attentes, routines,
historique) après confirmation, et déplace un chantier d'un sujet à un autre, sans laisser d'identifiant orphelin.

## Comportement attendu

### Cas nominal
- **`fusionner_sujets(sources[{sujet, sous_dossier}], cible, dossiers=true)`** : résolution (poste du terminal,
  compte), refus si une source est la cible, est citée deux fois, ou si un sujet travaille. **Porte « Autoriser /
  Refuser »** (sans « toujours »), dont le détail liste les sources et leurs destinations. Puis, **source par source** :
  1. dossier : `SubjectFolderOps.move(source, cible/sous_dossier)` (parent créé, jamais d'écrasement) ;
  2. base (`SubjectMergeService.merge`, une transaction par source) : chaque chantier (ouvert et clos, focus compris)
     passe à la cible sous le numéro suivant de la cible (`max(focus, max(lignes)) + 1`), avec l'historique de son
     plan, ses attentes, sa mise en sourdine et ses courses ; puis les autres attentes (rattachement de chantier effacé)
     et les routines ; enfin la source devient une **pierre tombale** (`archived_at`, `merged_into_id` = cible),
     les sujets déjà fusionnés dans la source étant repointés sur la cible (chaîne aplatie) ;
  3. références : `grep` littéral du runner à la racine du poste (`files_with_matches`, 15 fichiers au plus) —
     **signalées, jamais réécrites**.
- La conversation de la source **reste sur sa ligne** (rejeu, cache F-134 intacts) ; `recall` dans la cible cherche
  aussi dans les historiques repris (mot-clé), `recall` au poste les inclut.
- Un sujet fusionné désigné par son ancien nom → « fusionné dans « X » : vise ce sujet ».
- **`deplacer_chantier(sujet, chantier, vers)`** : sans confirmation (réversible) ; le chantier prend le numéro
  suivant de la cible. Source : si c'était le focus, le plus récent des autres ouverts prend le focus, sinon retour en
  Libre (numérotation conservée). Cible : un chantier ouvert prend le focus s'il n'y en a pas (mode Guidé), sinon il
  s'ajoute aux ouverts. Les fichiers du poste ne bougent pas.
- **Suppression de la cible** (écran F-69, purge corbeille, purge du compte) : ses pierres tombales partent avec elle.

### Cas d'erreur
| Situation | Comportement attendu |
|---|---|
| Refus / silence à la porte | Rien n'est touché (ni dossier, ni base) |
| Poste injoignable / commande refusée pour une source | Source NON fusionnée, rien ne change pour elle ; les autres continuent |
| Échec en base après déplacement du dossier | Dossier remis en place ; source non fusionnée (transaction annulée) |
| Destination déjà présente (cas pentests) | Rien déplacé ni écrasé ; base fusionnée ; ancien dossier signalé « toujours sur le poste » |
| Source absente du disque | Base fusionnée ; dit « déjà déplacé ? » |
| Course autonome en cours sur la source / le chantier | Refus |
| Sujets de postes différents, archivés, terminal | Refus |
| Chantier inconnu | Refus |
| Sujet d'un autre compte | Introuvable (404) |

## Critères d'acceptation
- [ ] Fusion confirmée : chantiers renumérotés à la suite sans collision, attentes et routines rattachées à la cible, source en pierre tombale lisible par id et absente des listes.
- [ ] Aucune attente ni aucun chantier ne pointe un sujet inexistant après fusion (test SQL).
- [ ] Refus à la porte : ni dossier ni base touchés.
- [ ] Le cas pentests (destinations déjà présentes) fusionne la base sans rien écraser et signale les anciens dossiers.
- [ ] Références aux anciens noms signalées, jamais modifiées.
- [ ] `deplacer_chantier` : numéro suivant, focus géré des deux côtés, attentes suivent.
- [ ] Chaîne aplatie ; suppression de la cible emporte les pierres tombales.
- [ ] `recall` lit les historiques repris.
- [ ] Isolation `user_id` + même poste.

## Plan de test
- Intégration (H2 + migrations) `SubjectMergeIntegrationTest` : fusion sans orphelin (SQL), focus et ouverts,
  déplacement du focus (source Libre, cible sans parcours), chantier inconnu, chaîne aplatie, pierre tombale non
  refusionnable, isolation alice/bob, suppression en cascade, postes différents.
- Unitaires `SubjectToolExecutorTest` : confirmation (refus, absence), cas pentests (TARGET_EXISTS + références),
  injoignable + échec base avec remise en place, renvoi vers la cible d'un sujet fusionné, déplacement de chantier.
- Non-régression : `AtelierChatServiceHandoffTest`, `JarvisSceneRegistryGuardTest`, `AccountServiceTest`,
  `SubjectArchiveIntegrationTest`, `WorkspaceServiceSubjectArchiveTest`.

## Impacts
- Tables : aucune nouvelle (colonnes de SF-292-02). Mises à jour SQL ciblées (`user_id`) de
  `subject_journey_chantiers`, `subject_journey_plan_versions`, `terminal_actions`, `chantier_snoozes`,
  `chantier_autonomy_runs`, `subject_routines`.
- Composants : `ChantierRelocationStore` (nouveau), `SubjectJourneyService.relocateChantier/chantierNumbers`,
  `SubjectMergeService` (nouveau), `SubjectToolCatalog/Executor`, `SubjectFolderOps.references`,
  `WorkspaceService` (`markMerged`, `mergedInto`, `mergedOfHost`, `findOwned`, `delete` en cascade),
  `WorkspaceRepository.findMergedOfHost`, `AccountService`, `AtelierChatService` (recall), `SceneStepLabels`,
  registre des scènes Jarvis.
- Runner : **aucune mise à jour** (shell + `grep` existants).

### Préoccupations transversales
- **Contexte tenant** (coché) : `SubjectToolExecutor.resolve` (poste du terminal possédé + `user_id`),
  `SubjectMergeService` (`requireOwned` des deux sujets + même poste), `ChantierRelocationStore` (chaque `UPDATE`
  filtre `user_id`), `mergedInto/mergedOfHost/findOwned` (`user_id`), recall (ensemble résolu côté serveur,
  `user_id` refiltré).
- **Navigation** (coché, écran en SF-292-04) : `/atelier/:id` d'un sujet fusionné se lit encore par id ; la
  redirection vers `merged_into_id` est posée par SF-292-04.

## Hors périmètre
Réécriture des références ; suppression de dossiers sur le poste ; déplacement des artefacts (pages, documents,
images) — ils restent attachés à l'historique repris ; écran (SF-292-04).
