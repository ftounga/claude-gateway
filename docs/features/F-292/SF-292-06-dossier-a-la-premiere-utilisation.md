# Mini-spec — [F-292 / SF-292-06] Un sujet préparé poste éteint obtient son dossier à la première utilisation

**Statut** : done — **Date** : 2026-12-28 — **Branche** : `feat/SF-292-06-dossier-premiere-utilisation`

## Objectif

Un sujet créé quand le poste était éteint obtient son dossier dès sa première utilisation, et l'agent n'annonce plus
jamais « disparu » un dossier qui n'a jamais existé.

## Constat (28/12)

Un sujet créé par l'API le 25/12, poste éteint, n'a pas eu de dossier : `openOnHost` n'écrit qu'en base, et le dépôt de
gouvernance hérité est abandonné en silence. Au rallumage, tous les outils ont répondu `not_found` « Dossier de projet
introuvable ». L'agent a conclu que le dossier « n'existe plus » et a demandé à l'utilisateur de recopier ses étapes.

## Comportement nominal

1. À l'ouverture d'un tour, si rien ne prouve que le dossier a déjà été vu sur ce poste, la passerelle le vérifie
   (un listage). Présent : c'est noté, on ne vérifiera plus.
2. Absent et **jamais vu** : la passerelle le crée (`SubjectFolderOps.ensureFolder`, journalisé), rejoue le dépôt de
   gouvernance hérité **pour ce sujet seulement** (création de ce qui manque, aucun remplacement), et le message du
   tour dit à l'agent : dossier créé à l'instant, vide, rien n'a été perdu.
3. Poste rallumé **pendant** un tour : l'outil qui reçoit ce `not_found` déclenche la même création puis est rejoué une
   fois ; son résultat porte le même fait.
4. Même chose pour un fichier déposé dans le terminal et pour une commande de la file du poste.
5. `create_subject` note le dossier qu'il vient de créer.

## La garde « jamais vu »

Le dossier est réputé **déjà vu** dès qu'il existe, pour ce compte, ce sujet **et ce poste**, l'une de ces preuves :

| Preuve | Pourquoi elle suffit |
|---|---|
| `runner_audit` : appel abouti, ou refusé par un code que seul un dossier présent permet | l'outil a démarré dans le dossier |
| `prompt_source_files` hors chemins `/__host…` | copie d'un fichier ou du listage du dossier |
| `repo_index_paths` | listage abouti du dossier |
| `governance_deposited_files` | fichier écrit dans le dossier |

Écartés parce qu'ils ne prouvent rien : la ligne `bootstrap` et les chemins `/__host…` (lus à la **racine du poste**),
`subject_folder` (la tentative de création), et les codes neutres (`not_found`, transport, refus avant émission).
Une preuve trouvée = **aucune création**, jamais.

## Cas d'erreur

| Situation | Comportement |
|---|---|
| Dossier déjà vu, absent maintenant | rien n'est créé ; message exact à l'agent et à l'écran : absent de cet emplacement (renommé, déplacé, supprimé), données de l'application intactes, ne pas faire recopier |
| Panne de transport, poste éteint | rien n'est créé, message d'avant |
| Autre `not_found` (un fichier) | rien n'est créé |
| Écriture interdite par une règle, ou mode plan | rien n'est créé ; le message dit que le dossier n'a jamais été créé |
| Écriture soumise à accord | créé seulement par un outil d'écriture que l'utilisateur vient d'autoriser |
| Nom hors liste blanche, commande refusée | rien n'est garanti, le message le dit |
| Dossier apparu entre-temps | l'appel est rejoué, aucun message |
| Worktree d'un chantier ou d'une sous-tâche | hors sujet, jamais créé ici |

## Critères d'acceptation

- [x] Cas réel : sujet créé poste éteint, première demande → dossier créé, outils utilisables, fait juste dans le message.
- [x] Un sujet dont le dossier a déjà servi ne voit jamais son dossier recréé.
- [x] Une preuve venue d'un autre compte, d'un autre sujet ou d'un autre poste ne compte pas.
- [x] Aucune commande de suppression ni d'écrasement.
- [x] Le dépôt de gouvernance rejoué ne vise que ce sujet.

## Hors périmètre

Retrouver un dossier déplacé. Créer le dossier en ouvrant simplement l'écran du sujet (lecture : message exact seulement).

## Technique

- **Endpoints, tables, migration, runner, composants Angular** : aucun changement.
- **Composant** : `SubjectFolderFirstUse` ; appelé par `AtelierChatService`, `WorkspaceDepositService`,
  `HostCommandService`, `RunnerWorkspaceBrowser` (message seulement).
- **Journal** : `subject_folder` (création), `subject_folder_seen` (dossier constaté).
- **Contraintes de validation** : liste blanche de chemins existante (`SubjectFolderOps.safePath`).
- **Préoccupations transversales** : aucune (auth, tenant, plans et navigation inchangés ; lectures sous `user_id`).

## Plan de test

- **Unitaires** : création, disparu, transport, autre `not_found`, permission, course, échec de création, worktree.
- **Boucle** : fait dans le message du tour ; outil rejoué ; mode plan.
- **Intégration** : les preuves sur la base de test ; contexte Spring complet.
- **Isolation utilisateur** : preuve d'un autre compte ignorée ; sujet d'un autre compte jamais touché.
