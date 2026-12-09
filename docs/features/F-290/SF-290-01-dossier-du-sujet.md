# Mini-spec — [F-290 / SF-290-01] Le dossier du sujet créé à la création, gouvernance héritée

## Identifiant
`F-290 / SF-290-01`

## Feature parente
`F-290` — Gérer les sujets depuis le terminal (cadrage `CADRAGE-F-290-gerer-les-sujets-depuis-le-terminal.md`)

## Statut
`in-progress`

## Date de création
2026-12-09

## Branche Git
`feat/SF-290-01-dossier-du-sujet`

---

## Objectif
`create_subject` crée le dossier du sujet sur le poste **avant** d'enregistrer le sujet, pour que le dépôt de
gouvernance hérité (GOUVERNANCE.md, `.claude/skills`) le trouve et s'y pose.

## Comportement attendu

### Cas nominal
1. L'agent du terminal du poste appelle `create_subject(name)`.
2. Le nom est normalisé (`RunnerProjectPath`) puis filtré par une liste blanche (`SubjectFolderOps.safePath` :
   lettres, chiffres, espace, `. _ -`, pas de segment caché ni de quote).
3. La gateway fait exécuter par le runner, **à la racine du poste**, une commande de création écrite par elle pour
   le shell déclaré du poste (posix `mkdir -p`, PowerShell `New-Item`, cmd `mkdir`), qui rend un marqueur
   (`CG_DONE` / `CG_ALREADY`). L'appel est journalisé (`runner_audit`, outil `subject_folder`).
4. Le sujet est enregistré (`openOnHost`) ; après validation, le dépôt de gouvernance existant (F-75,
   `CREATE_ONLY`) trouve le dossier et y pose les fichiers du paquet.
5. Le résultat rendu au modèle dit « dossier créé sur le poste » (ou « déjà présent »).

### Cas d'erreur
| Situation | Comportement attendu |
|-----------|---------------------|
| Nom invalide (remontée, absolu, quote, `$`, `&`…) | Refus « Nom de sujet inexploitable », **aucune** commande envoyée, aucun sujet créé |
| Poste injoignable | Le sujet est créé ; le résultat dit que le dossier n'a pas pu être créé et que la gouvernance n'a pas été déposée (« Appliquer » à faire) |
| `bash` désactivé sur le runner (`--no-bash`) ou issue sans marqueur | Idem, « commande refusée » |
| Sujet déjà existant | Refus existant (« Ce sujet existe déjà ») ; la création du dossier, idempotente, n'a rien abîmé |
| Hors terminal du poste | Refus existant, rien n'est envoyé |

## Critères d'acceptation
- [ ] `create_subject` appelle la création du dossier **avant** `openOnHost`, à la racine du poste du terminal possédé.
- [ ] La commande est propre au shell déclaré (posix par défaut) et ne contient aucune suppression.
- [ ] Un nom hors liste blanche n'atteint jamais le runner.
- [ ] L'échec (injoignable / refus) est dit au modèle, jamais tu ; le sujet est quand même créé.
- [ ] Non-régression : sans le composant (formes historiques), le texte rendu est inchangé et l'id du sujet est rendu.
- [ ] Isolation : la cible est le poste du terminal **possédé** (`requireOwned`), le shell est lu sous `user_id`.

## Plan de test
- Unitaires `SubjectFolderOpsTest` : liste blanche (accepte/refuse), commande posix/PowerShell/cmd, lecture des
  marqueurs, injoignable vs refus, exception absorbée, chemin invalide jamais envoyé, journal d'audit.
- `AtelierChatServiceHandoffTest` : ordre création du dossier → `openOnHost` (InOrder), cible racine du poste,
  message d'échec, nom invalide sans aucun appel ; test historique « create_subject rend l'id » toujours vert.
- Isolation : le shell est lu par `findByIdAndUserId(hostId, userId)` ; la cible vient du terminal possédé.

## Impacts
- Tables : aucune. Endpoints : aucun. Composants : `AtelierChatService.executeCreateSubject`, nouveau
  `atelier/sujets/SubjectFolderOps`.
- Runner : **aucune mise à jour** (outil `bash` existant).
- Préoccupations transversales : Contexte tenant — composants résolvant le poste : `executeCreateSubject`
  (poste du terminal possédé), `SubjectFolderOps.shellOf` (`findByIdAndUserId`). Auth, plans, navigation : non concernés.

## Contraintes de validation
| Champ | Règle |
|---|---|
| `name` | normalisé `RunnerProjectPath` (≤ 512, relatif, sans `..`) puis segments `[\p{L}\p{N}_][\p{L}\p{N} ._-]{0,119}`, ≤ 255, ni `.`/espace final |

## Hors périmètre
Les autres gestes de F-290 (corbeille, renommer, fusion…) ; rattrapage des sujets déjà créés sans dossier (le
geste « Appliquer » de la gouvernance existe).
