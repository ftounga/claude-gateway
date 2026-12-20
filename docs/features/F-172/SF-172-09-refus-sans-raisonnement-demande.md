# Mini-spec — [F-172 / SF-172-09] La consigne ne demande plus le raisonnement, et le refus dit sa vraie cause

## Identifiant
`F-172 / SF-172-09` — branche `feat/SF-172-09-refus-sans-raisonnement-demande` — accord PO (« GO ») du 2026-12-20.

## Statut
`done`

## Constat (prod, 2026-12-17)
- 13 h 37, EDENRED/waf : « Où en est-on ? … » refusé, catégorie `reasoning_extraction` (pas cyber), facturé 1,56 $.
- La consigne de toutes les réponses (`ESSENTIAL_ANSWER_DOCTRINE`, SF-126-01) demande : « Écris ENSUITE le détail
  (**le raisonnement**, les preuves, les nuances) ». La documentation du fournisseur cite ce type de demande comme cause de
  `reasoning_extraction` ; ce refus n'a pas de modèle de secours : seule la consigne se corrige. Lien non prouvé (un seul cas).
- Le message affiché parle de « filtre de sécurité » et invite à « préciser le contexte légitime du travail » pour toutes les
  catégories : faux pour `reasoning_extraction`, et vexant pour un professionnel de la sécurité.
- Hors code, fait le même jour : Opus 4.8 activé sur Bedrock (abonnement AWS Marketplace, accord PO). La relance des refus
  `cyber` (SF-172-08) échouait en 403 depuis le 29/11 (12 refus non rattrapés).

## Objectif
Ne plus demander au modèle d'écrire son raisonnement, et dire à l'utilisateur la vraie cause d'un refus.

## Comportement attendu
- La consigne demande « les explications, les preuves, les nuances » : une explication de la réponse reste permise
  par le fournisseur.
- Message de refus par catégorie :
  - `reasoning_extraction` : le filtre a cru qu'on demandait au modèle d'écrire son raisonnement interne. Ce n'est pas une
    question de sécurité. Renvoyer la demande telle quelle suffit souvent ; sinon la reformuler.
  - `cyber` : filtre cybersécurité du fournisseur, la relance sur un autre modèle a échoué ou a été refusée aussi. Découper la
    demande ou décrire l'objectif défensif aide. Pas d'invitation à prouver sa légitimité.
  - autres catégories : message actuel (catégorie nommée), sans la phrase sur le « contexte légitime ».

## Cas d'erreur
| Situation | Comportement |
|---|---|
| Catégorie absente | « non précisée », message générique |
| Catégorie inconnue | nommée telle quelle |

## Critères d'acceptation
- [x] Plus aucune consigne système ne demande « le raisonnement » dans la réponse.
- [x] Message `reasoning_extraction` sans « sécurité » ni « contexte légitime ».
- [x] Message `cyber` sans « contexte légitime ».
- [x] Tests du refus verts.

## Plan de test
- Unitaires `AtelierChatServiceTest` : messages par catégorie ; garde sur la consigne (aucun « le raisonnement »).
- Intégration : refus simulé → message (test existant, ligne 607).
- Isolation utilisateur : sans objet.

## Impact
`AtelierChatService` (consigne + `refusalReply`). Le préfixe de consigne change une fois : un cache réécrit par
conversation au premier tour suivant le déploiement. Aucune table, aucun endpoint, aucun écran nouveau.
Préoccupations transversales : aucune.

## Hors périmètre
Le Cyber Verification Program (fermé sur Bedrock sauf exception), toute tentative de contourner un filtre.
