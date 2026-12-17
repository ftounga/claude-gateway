# Mini-spec — F-277 / SF-277-06 Après une panne, un message resté sans réponse ne dérange plus le fil

## Identifiant
`F-277 / SF-277-06`

## Feature parente
`F-277` — Second accès à Claude via AWS Bedrock (touche la règle d'ordre de F-221 / SF-221-01)

## Statut
`in-review`

## Date de création
2026-12-17

## Branche Git
`feat/SF-277-06-message-sans-reponse`

---

## Objectif
Un nouveau message est toujours le **dernier** de la conversation envoyée à Claude, même quand des messages précédents sont
restés sans réponse.

## Constat (prod, CAGIP, 17/12 10 h 52)
Trois « continue » sans réponse (panne de 10 h 06) laissent un tour ouvert dans le fil commun. Le tour suivant, réussi, est
rattaché au chantier 25. Le message de 10 h 52, du fil commun, « prolonge » alors le tour resté ouvert : il est classé
**avant** la réponse du chantier 25. La reconstruction d'après refus se termine donc par une réponse :
400 « The conversation must end with a user message », « service IA interrompu » à chaque essai. Même sans refus, les tours
suivants seraient relus dans le désordre (2 cas dans toute la base).

## Comportement attendu

### Cas nominal
1. Un message arrive dans un fil dont le tour est resté ouvert : si un autre fil a, depuis, **commencé et fini** un tour,
   il ouvre un tour neuf, à sa place dans le temps. Les messages sans réponse restent où ils étaient.
2. Une précision envoyée pendant un tour reste dans son tour (fils entrelacés : inchangé).

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Reconstruction (refus ou contexte débordé) finissant malgré tout par une réponse | Le message du tour est ajouté à la fin | — |
| Deux tours réellement parallèles, précision envoyée après que l'autre a fini | Le tour est rejoué sans son ruban, dans l'ordre du temps | — |

## Critères d'acceptation
- [x] Le fil du 17/12 rejoué : le message de 10 h 52 est le dernier, les trois « continue » n'ont pas bougé.
- [x] Fil unique et fils entrelacés : ordre inchangé.
- [x] Après un refus, la relance finit par le message de l'utilisateur.

## Périmètre
### Hors scope (explicite)
- Retirer les messages sans réponse ; les rejouer automatiquement.

## Valeurs initiales
Non applicable.

## Contraintes de validation
Aucun champ saisi.

## Technique
### Endpoint(s)
Aucun.
### Tables impactées
Aucune.
### Migration Liquibase
- [x] Non applicable
### Classes
`ChantierThread.byTurn`, `AtelierChatService` (deux reconstructions).

## Plan de test
### Tests unitaires
- [x] `ChantierThreadTest` — fil du 17/12, précision en parallèle.
### Tests d'intégration
- [x] `AtelierChatServiceMalformedSequenceTest` — relance après refus sur ce fil.
### Isolation
- [x] Inchangée : les lectures restent filtrées par `user_id` et par projet.

## Dépendances
F-221, F-276.

## Préoccupations transversales
| Préoccupation | Cochée | Composants impactés |
|---|---|---|
| Auth / Principal | Non | — |
| Contexte tenant | Non | — |
| Plans / limites | Non | — |
| Navigation / routing | Non | — |
