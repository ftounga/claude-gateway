# Mini-spec — F-296 / SF-296-07 — Un contrat de sortie applicable au vrai skill

## Identifiant
`F-296 / SF-296-07` — feature parente `F-296`

## Statut
`done`

## Date de création
2026-12-11

## Branche Git
`feat/SF-296-07-contrat-par-declencheur`

---

## Objectif
Rendre le contrat de sortie (SF-296-06) posable sur un vrai skill de routine : lire le format réel du fichier
d'actions (lignes rangées sous des titres de section) et déclarer un contrat **par déclencheur**.

## Constat (essai du PO sur le skill de suivi, 11/12)
1. Le fichier d'actions range ses lignes sous des titres `## message (10)`, puis
   `- Destinataire | 2 point(s) | statut | texte du message`. Le parseur prenait le premier champ pour la catégorie :
   toutes les lignes devenaient des actions exigées, aucun bloc message n'était reconnu.
2. Le skill a quatre modes sur quatre déclencheurs. Seuls « suivi du jour » et « point hebdo » lancent le contrôle
   et publient des pages, et pas les mêmes. Un contrat unique par skill donnait des INCOMPLET à tort.

---

## Comportement attendu

### Fichier d'actions
- Un titre `#…` de la forme « catégorie (N) » fixe la catégorie des lignes qui suivent. Un autre titre la remet à
  zéro.
- Sous une section, une ligne garde sa propre catégorie si elle en déclare une (`cat : …` ou `[cat] …`, sans `|`
  avant les deux-points).
- Clé d'une ligne rangée sous une section :
  - sa première clé de ticket ;
  - sinon, pour une ligne en champs `a | b | … | texte` : le **début du texte** (40 caractères) pour un message, que
    le bloc ```` ```message ```` doit reprendre mot pour mot, et le **premier champ** pour les autres catégories ;
  - sinon, le texte (60 caractères).
- Sans section, la forme d'avant ne change pas.

### Contrat par déclencheur
```
sortie:
  suivi du jour: {controle: …, actions: …/{date}/…, pages: [Vue 360]}
  point hebdo:
    controle: …
    pages: [Vue 360, Dossier du comité]
```
- Formes en ligne (`{…}`) ou en bloc indenté. Le nom du déclencheur est normalisé : casse et espaces ignorés,
  guillemets « » retirés.
- La forme globale (`controle` / `actions` / `pages` directement sous `sortie:`) reste valable et s'applique à tous.
- Le contrat du déclencheur l'emporte sur la forme globale.
- Un déclencheur sans contrat et sans forme globale : pas de contrat.
- `/nom` (pas de déclencheur) : la forme globale seule.

### Cas d'erreur
Les mêmes que SF-296-06. Une clé inconnue est ignorée. Une valeur trop longue (plus de 500 caractères) est ignorée.

---

## Critères d'acceptation
- [x] L'extrait au format réel donne les catégories jeton, message, relance (déclarée par la ligne) et
  application Azure, avec leurs clés.
- [x] Réponse conforme (blocs message recopiés) : 0 KO. Réponse « Aucun message » : 5 KO nommés.
- [x] « suivi du jour », « point hebdo », « après comité » donnent respectivement leur contrat, le leur, et aucun.
- [x] Forme globale : s'applique à `/nom` et aux déclencheurs sans contrat propre.
- [x] Aucun nom de client dans le code.

## Plan de test
- `OutputContractCheckTest` (+4) : contrat par déclencheur (en ligne, en bloc, absent, `/nom`) ; forme globale et
  priorité ; sections et clés ; contrôle d'un fichier à sections.
- Non-régression : tests SF-296-06 inchangés (`OutputContractCheckTest`, `OutputContractGateTest`,
  `AtelierChatServiceOutputContractTest`) et `AtelierChatServiceSkillInvocationTest`.

## Impact
- **Composants** : `SkillOutputContract` (lecture par déclencheur), `OutputContractCheck` (sections),
  `AtelierChatService` (passe le déclencheur du tour au contrat).
- **Runner, tables, endpoints, frontend** : non modifiés.

## Préoccupations transversales
Aucune cochée.

## Hors périmètre
- Poser l'en-tête sur le skill client : c'est le PO qui le fait (l'en-tête proposé figure dans la PR).
