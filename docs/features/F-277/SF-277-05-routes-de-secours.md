# Mini-spec — F-277 / SF-277-05 Quand un modèle tombe, l'application essaie les autres chemins

## Identifiant
`F-277 / SF-277-05`

## Feature parente
`F-277` — Second accès à Claude via AWS Bedrock

## Statut
`in-review`

## Date de création
2026-12-17

## Branche Git
`feat/SF-277-05-routes-de-secours`

---

## Objectif
Quand Bedrock répond « surchargé » pour un modèle, l'appel est rejoué seul sur une autre route — d'abord le **même
modèle** par un autre accès, puis un modèle de repli — au lieu d'échouer. (Demande PO du 17/12 : « on ne devrait pas avoir
à le faire nous-mêmes ».)

## Constat mesuré (17/12, 10 h 06 → 10 h 21)
Opus 5.5 en 503 par `global.` (6 régions) et `eu.` ; au même moment `us.` depuis `us-east-1` et Opus 5 répondaient. La
passerelle abandonnait après 3 essais en ≈ 5 s. Compte Anthropic direct sans crédit : aucun autre canal.

## Comportement attendu

### Cas nominal
1. Routes d'Opus 5.5 : `global.…opus-5-5` (eu-west-3) → `us.…opus-5-5` (us-east-1) → `global.…opus-5` (eu-west-3).
   Sonnet 5.5 et Haiku 5.5 : `global.` → `us.`, sans changer de modèle.
2. Réponse 429 / 503 / 529 : route suivante, tout de suite, dans le même appel. La première qui aboutit sert la réponse.
3. La route qui a abouti est **gardée 5 min** pour ce modèle (cache et raisonnement stables), puis la route normale est
   réessayée ; si elle répond, on y revient.
4. Toutes en échec : l'erreur de la route normale suit le chemin habituel, avec 6 essais (≈ 15 à 30 s) au lieu de 3.
5. Repli sur un autre modèle : les consignes d'effort glissées dans la conversation (refusées par Opus 5) sont retirées, la
   dernière est posée à la racine ; le raisonnement d'Opus 5.5 est écarté par la liaison (SF-277-04).
6. Une réponse écrite par un autre modèle le **dit** : note en fin de réponse. Le coût suit le modèle servi (F-172).

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Erreur de requête (400, prompt trop long) sur un accès au même modèle | Rendue telle quelle, aucune autre route | 400 |
| Route de secours interdite, inconnue, injoignable | Ignorée, route suivante | — |
| Modèle de repli qui refuse la requête | Ignoré ; l'erreur d'origine est rendue | 529 |
| Liste de routes vide | Comportement d'avant (coupe-circuit) | — |

## Critères d'acceptation
- [x] 503 sur la route normale → réponse servie par `us.`, sans attente ni erreur visible.
- [x] `us.` en 503 aussi → Opus 5, corps sans consigne d'effort intercalée, note dans la réponse.
- [x] Route tenue 5 min, puis retour à la route normale.
- [x] Un 400 ne déclenche aucune route ; une route interdite ne masque pas l'erreur d'origine.
- [x] Chaque route est signée pour SA région.
- [x] Canal Anthropic direct inchangé (3 essais) : la bascule vers Bedrock reste rapide.

## Périmètre
### Hors scope (explicite)
- Coupure au milieu d'une réponse déjà commencée à l'écran (la rejouer la dupliquerait, cadrage D8).
- Autres fournisseurs (ADR-011) ; routes pour les clés personnelles (BYOK), qui ne passent pas par Bedrock.

## Valeurs initiales
Routes ci-dessus ; tenue 5 min ; 6 essais.

## Contraintes de validation
| Champ | Obligatoire | Format | Normalisation |
|-------|-------------|--------|---------------|
| `APP_AI_BEDROCK_ROUTES_OPUS_5_5` / `_SONNET_5_5` / `_HAIKU_5_5` | Non | `profil@région`, séparés par des virgules | entrée mal formée ignorée, jamais bloquante |
| `APP_AI_BEDROCK_ROUTE_HOLD_MINUTES` | Non | entier ≥ 1 | défaut 5 |
| `APP_AI_BEDROCK_AGENT_MAX_ATTEMPTS` | Non | entier 1 à 8 | défaut 6 |

## Technique
### Endpoint(s)
Aucun.
### Tables impactées
Aucune.
### Migration Liquibase
- [x] Non applicable
### Classes
`BedrockProperties`, `BedrockRequestAdapter`, `BedrockChannel`, `AnthropicProperties` (plafond d'essais 5 → 8),
`AtelierChatService` (note), `application.yml`.
### Droits IAM
Rôle `claude-gateway-backend-staging-irsa` : `InvokeModel*` sur `inference-profile/us.anthropic.*` en `us-east-1`
(les modèles sous-jacents sont déjà autorisés dans toutes les régions).

## Plan de test
### Tests unitaires
- [x] `BedrockRoutesTest` — ordre, tenue, retour, 400, route interdite, injoignable, tout en échec, consigne d'effort.
- [x] `AnthropicPropertiesTest` — nouveau plafond ; `ServedModelNoteTest` — note.
### Tests d'intégration
- [x] `BedrockChannelAgentTest` — relances du canal ; `BedrockLiveTest` (manuel) — route `us.` et Opus 5 réels.
### Isolation
- [x] Non applicable : aucun accès aux données.

## Dépendances
SF-277-04.

## Préoccupations transversales
| Préoccupation | Cochée | Composants impactés |
|---|---|---|
| Auth / Principal | Non | — |
| Contexte tenant | Non | — |
| Plans / limites | Non (le coût suit déjà le modèle servi) | — |
| Navigation / routing | Non | — |

## Notes et décisions
- `global.` peut déjà servir depuis toute région du monde : `us.` n'élargit pas où la donnée peut être traitée.
- Même fournisseur, même famille de modèles : conforme à ADR-011 et ADR-022 (point 5 ajouté).
