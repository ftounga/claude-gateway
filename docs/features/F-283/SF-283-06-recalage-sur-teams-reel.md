# Mini-spec — F-283 / SF-283-06 Recalage du parseur sur l'arbre Teams réel

## Identifiant
`F-283 / SF-283-06`

## Feature parente
`F-283` — Envoyer la conversation Teams ouverte au sujet (accessibilité Windows)

## Statut
`done`

## Date de création
2026-12-06

## Branche Git
`feat/SF-283-06-recalage-teams-reel`

---

## Objectif
Corriger le parseur `TeamsUiaTree` (runner) pour que l'auteur, l'image et la date de chaque message soient justes
sur l'arbre UI Automation **réel** du nouveau Teams, relevé lors du premier essai sur poste (06/12).

## Comportement attendu

### Cas nominal
1. **Auteur** : le groupe `author-<id>` (classe `fui-StyledText`) a un nom vide ; l'auteur est le nom du groupe
   s'il est renseigné, sinon le premier `Text` non vide de son sous-arbre. Un message reçu sans auteur lisible
   hérite de l'auteur du message reçu précédent (déjà en place, désormais effectif).
2. **Auteur introuvable, tête-à-tête** : un message reçu sans aucun auteur lisible (avant le premier auteur affiché
   à l'écran) prend le **titre** de la conversation si c'est un tête-à-tête : titre sans virgule ni « | »,
   différent du repli « Conversation Teams », et tous les auteurs reçus lisibles de l'écran égaux à ce titre (ou
   aucun). Sinon l'auteur reste `null` (la gateway affiche « Inconnu »).
3. **Image** : `hasImage` est vrai seulement pour une vraie image du corps du message. Sont ignorés : tout ce qui
   est sous un nœud de classe `*__reactions` (réactions 👍 ❤️), et les `Image` dont le nom, non vide, ne contient
   ni lettre ni chiffre (émojis en ligne). Une `Image` nommée « image », « image … », de façon descriptive, ou
   sans nom, compte — y compris dans une carte citée (`fui-Card`).
4. **Date relative** : « Aujourd'hui à HH:MM », « Hier à HH:MM » et « <jour de semaine> à HH:MM » sont résolues
   par rapport à la **date du poste au moment de la lecture** (jour de semaine = l'occurrence passée la plus
   récente, 1 à 7 jours avant). La date complète (« mercredi 2 décembre 2026 10:39 ») reste prioritaire. La date
   du jour est injectable (`structure(raw, mapper, today)`), `LocalDate.now()` sinon.

### Cas d'erreur
| Situation | Comportement attendu |
|-----------|---------------------|
| Groupe `author-<id>` sans `Text` lisible ni nom | hérite / repli titre / `null` (gateway : « Inconnu ») |
| Conversation de groupe sans auteur lisible en haut d'écran | `null`, pas d'attribution au titre |
| Date relative illisible (heure hors bornes, libellé inconnu) | `timestampIso` = `null`, `timestamp` brut conservé |
| Réaction ou émoji seul dans un message | `hasImage` = `false`, aucune capture |

## Critères d'acceptation
- [x] Sur la fixture anonymisée dérivée de l'arbre réel : tous les messages reçus ont un auteur (lu ou hérité).
- [x] Le premier message reçu sans auteur d'un tête-à-tête prend le titre ; en groupe il reste `null`.
- [x] Réactions et émojis n'activent pas `hasImage` ; les 2 vraies images (dont une dans une carte citée) l'activent.
- [x] « Hier à 08:56 », « Aujourd'hui à 14:12 », « mardi à 09:00 » donnent l'ISO attendu pour une date injectée.
- [x] Les tests existants de `TeamsUiaTreeTest` restent verts ; suite runner complète verte.

## Périmètre

### Hors scope (explicite)
- Aucun changement backend : `TeamsUiaBlockFormatter` affiche l'ISO s'il est présent, sinon la date brute ;
  le dédoublonnage se fait sur l'`id` (vérifié, aucune dépendance à l'ISO).
- Teams en anglais, dates sans année (« 2 décembre 10:39 ») : non observés, non traités.
- Aucune donnée réelle n'est versionnée : la fixture est anonymisée (structure, classes, ids conservés ; textes,
  noms, contenus fictifs).

## Valeurs initiales
Sans objet.

## Contraintes de validation
Sans objet (aucune saisie utilisateur).

## Technique

### Endpoint(s)
Aucun.

### Tables impactées
Aucune.

### Migration Liquibase
Aucune.

### Composants Angular (si applicable)
Aucun.

## Plan de test

### Tests unitaires
- `TeamsUiaTreeTest` (arbre simulé existant + cas ajoutés) : repli titre 1:1 vs groupe, image sans nom comptée,
  dates relatives (aujourd'hui, hier, jour de semaine, même jour de semaine ⇒ J-7, heure invalide ⇒ `null`).
- `TeamsUiaTreeRealTest` (fixture `runner/src/test/resources/teamsuia/conversation-reelle-anonymisee.json`) :
  auteur lu dans l'enfant `Text`, auteurs reçus tous renseignés (lus ou hérités), repli titre, exactement 2
  messages image (réactions et émojis ignorés), dates « Hier »/« Aujourd'hui » résolues.

### Tests d'intégration
- Suite runner complète (`TeamsUiaToolsTest` couvre l'appel `structure` depuis l'outil).

### Isolation workspace
Sans objet côté runner (lecture locale du poste) ; le filtre `user_id` reste porté par `TeamsUiaService.read`
(inchangé).

## Dépendances

### Subfeatures bloquantes
SF-283-02 (Done).

### Questions ouvertes impactées
Aucune.

## Notes et décisions
- Repli titre limité au tête-à-tête pour ne jamais attribuer à tort un message de groupe.
- Image sans nom comptée (défensif : une vraie image sans texte alternatif ne doit pas être perdue) ; seuls les noms
  non vides sans lettre ni chiffre (émojis) sont écartés.
- Préoccupations transversales : aucune (ni auth, ni tenant, ni limites, ni navigation).
- Runner à mettre à jour sur les postes après merge.
