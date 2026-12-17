# Mini-spec — F-277 / SF-277-04 Le raisonnement survit aussi sur Bedrock

## Identifiant
`F-277 / SF-277-04`

## Feature parente
`F-277` — Second accès à Claude via AWS Bedrock

## Statut
`in-review`

## Date de création
2026-12-17

## Branche Git
`feat/SF-277-04-raisonnement-sur-bedrock`

---

## Objectif
Sur Bedrock, un bloc de raisonnement devenu invalide est écarté **seul** ; il ne fait plus échouer l'appel ni perdre tout
le raisonnement des tours passés.

## Constat mesuré (prod)
- Depuis le 26/11 : ≈ 1 « Invalid `signature` in `thinking` block » par tour (16/12 : 51 pour 49 tours). La boucle relance
  alors **sans aucun** raisonnement et ne range pas le ruban du tour (F-276) ; le tour suivant est donc rebâti autrement,
  et refusé à son tour. Tours rangés : 57/60 le 25/11 (Anthropic), ≈ 0 ensuite (Bedrock).
- Cause : SF-277-01 retirait `thinking.block_binding`, refusé par Bedrock le 26/11. **Essai du 17/12 : accepté** avec la bêta
  `thinking-binding-controls-2026-08-01` ; `input_transformations` dit ce qui est écarté. Rejeu identique : rien d'écarté.

## Comportement attendu

### Cas nominal
1. Le canal transmet `thinking.block_binding` et la bêta `thinking-binding-controls-2026-08-01`.
2. Un tour passé non rejouable à l'identique perd ses seuls blocs invalides ; l'appel aboutit, le ruban du tour est rangé,
   et le tour suivant garde son raisonnement.
3. `thinking_dropped` (SF-276-01) est de nouveau mesuré sur Bedrock.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Bêta retirée de `APP_AI_BEDROCK_ALLOWED_BETAS` | `block_binding` retiré aussi : comportement d'avant (coupe-circuit) | — |
| Séquence refusée pour une autre raison | Filet F-117 / SF-117-08 inchangé ; le journal garde 600 caractères du motif (300 coupaient la cause) | 400 |

## Critères d'acceptation
- [x] Corps envoyé à Bedrock : `block_binding` présent avec la bêta, absent sans elle.
- [x] Essai réel : un préfixe modifié aboutit, avec un bloc écarté compté ; un rejeu identique n'écarte rien.
- [ ] En prod à J+1 : plus de « bound to a different conversation », rubans de nouveau rangés.

## Périmètre
### Hors scope (explicite)
- Surcharges et routes de secours : SF-277-05.
- Récupérer le raisonnement des tours passés depuis le 26/11 : il n'est plus rejouable.
- Le diagnostic de cache (`diagnostics`), toujours retiré.

## Valeurs initiales
Non applicable.

## Contraintes de validation
Aucun champ saisi. Variable `APP_AI_BEDROCK_ALLOWED_BETAS` : liste séparée par des virgules, inchangée de forme.

## Technique
### Endpoint(s)
Aucun.
### Tables impactées
Aucune.
### Migration Liquibase
- [x] Non applicable
### Classes
`BedrockRequestAdapter`, `BedrockProperties`, `application.yml`, `AnthropicAgentProvider` (longueur du motif journalisé).

## Plan de test
### Tests unitaires
- [x] `BedrockRequestAdapterTest` — liaison gardée avec la bêta, retirée sans.
### Tests d'intégration
- [x] `BedrockChannelAgentTest` — corps transmis, blocs écartés comptés.
- [x] `BedrockLiveTest` (manuel) — vrai appel, préfixe modifié.
### Isolation
- [x] Non applicable : aucun accès aux données ; les clés personnelles (BYOK) ne passent jamais par ce canal.

## Dépendances
F-276, SF-277-01 (livrées).

## Préoccupations transversales
| Préoccupation | Cochée | Composants impactés |
|---|---|---|
| Auth / Principal | Non | — |
| Contexte tenant | Non | — |
| Plans / limites | Non | — |
| Navigation / routing | Non | — |
