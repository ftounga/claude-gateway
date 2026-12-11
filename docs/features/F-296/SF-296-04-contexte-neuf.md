# Mini-spec — F-296 / SF-296-04 — Le tour de routine part d'un contexte neuf

## Identifiant
`F-296 / SF-296-04` — feature parente `F-296`

## Statut
`done`

## Date de création
2026-12-11

## Branche Git
`feat/SF-296-04-contexte-neuf`

---

## Objectif
Un tour lancé par le déclencheur d'un skill (action rapide, phrase de routine) ne rejoue ni l'historique du fil ni
son résumé : il démarre avec la consigne système, les sources du sujet et le skill, au lieu de ~155 k tokens.

## Constat (audit C4)
Les routines démarraient à 150-166 k tokens (12 derniers tours rejoués avec leurs sorties, résumé de 20 k
caractères) ; l'écartement des sorties d'outils (seuil 200 k, garde 3) se déclenchait en route et la réponse
s'écrivait « de mémoire ». L'agent s'appuyait aussi sur des décisions anciennes du fil (retenue J.J. « décidée le
02/12 »).

---

## Comportement attendu

### Cas nominal
1. Le tour a chargé un skill **par son déclencheur** (SF-296-02) : la liste des messages envoyés au modèle part
   **vide** (ni résumé de compaction, ni historique) ; puis le message du tour (skill chargé + demande).
2. La **consigne système** est inchangée : préfixe de cache identique, sources du sujet (`STATE.md`,
   `PLAN-ACTION.md`, `CLAUDE.md`…) présentes comme à chaque tour. Les outils sont inchangés : l'agent peut relire le
   fil (`recall`) s'il en a besoin.
3. La question et la réponse s'ajoutent au fil comme aujourd'hui ; le tour suivant au clavier rejoue l'historique
   normalement (routine comprise).
4. La trace du skill le dit : `… · contexte neuf (historique du fil non rejoué)`.
5. Mesure : `max_context_tokens` de `atelier_turn_measures` (cible < 60 k au lieu de ~155 k).

### Exclusions
- `/nom texte` garde l'historique : c'est une demande au fil de la conversation.
- Coupe-circuit : `APP_ROUTINE_FRESH_CONTEXT=false` (propriété `app.routine.fresh-context`, défaut `true`).

### Cas d'erreur
Aucun nouveau : la liste vide est un état de départ valide (premier tour d'un fil).

---

## Critères d'acceptation
- [x] « suivi du jour » (déclencheur) : aucune trace de l'historique dans la requête, skill présent.
- [x] `/suivi-hebdo …` : historique rejoué.
- [x] Coupe-circuit à `false` : historique rejoué.
- [x] Consigne système et outils inchangés (justesse : rien n'est retiré à l'agent, il peut rappeler le fil).

## Plan de test
- `AtelierChatServiceSkillInvocationTest` (+2) : contexte neuf par déclencheur ; `/nom` et coupe-circuit gardent
  l'historique.
- Non-régression : `AtelierChatServiceOutputContractTest`, `AtelierChatServiceTurnMeasureTest`,
  `AtelierChatServiceCheckpointTest`, `AtelierChatServiceParallelExploreTest`.
- Isolation : inchangée (même terminal possédé, même `user_id`).

## Impact
- **Composants** : `AtelierChatService` (choix du rejeu), `application.yml` (`app.routine.fresh-context`).
- **Runner, tables, endpoints, frontend** : non modifiés.

## Préoccupations transversales
Aucune cochée.

## Risques
- Le tour clavier qui suit une routine voit son ruban différer de celui du tour précédent (la routine n'a rien
  rejoué) : une écriture de cache une fois, mesurable par `prefix_divergence_index`.
- Une routine qui avait besoin d'une décision prise plus tôt dans le fil doit la retrouver dans les sources du sujet
  ou par `recall` : c'est voulu (audit : les décisions anciennes du fil faisaient retenir des actions dues).

## Hors périmètre
- Routines F-183 (demande = nom + consigne, pas un déclencheur) et passage par sujet : SF-296-05.
