# Mini-spec — [F-118 / SF-118-04] L'application tourne sur deux serveurs fixes

## Identifiant
`F-118 / SF-118-04` — branche `feat/SF-118-04-deux-serveurs-fixes` — demande PO du 2026-12-17.

## Objectif
Le backend tourne toujours sur exactement 2 pods, pour que la mise à l'échelle automatique ne coupe plus un poste en plein travail.

## Constat
Le 2026-12-17, après un déploiement, l'HPA (min 2, max 3, CPU 70 %) a créé puis détruit plusieurs fois un 3e pod. Les
« Relais injoignable » de 11 h 19, 11 h 22 et 11 h 24 coïncident avec ces destructions ; un tour a été arrêté à 11 h 24.
La cause est déduite de la concordance des horaires, pas d'une reproduction.

## Comportement nominal
- `maxReplicas` passe de 3 à 2, égal à `minReplicas` : l'HPA ne crée ni ne retire plus de pod.
- Un déploiement ajoute toujours un pod temporaire (`maxSurge: 1`) : ce comportement ne change pas.

## Cas d'erreur
| Cas | Comportement |
|---|---|
| Un pod tombe | Le Deployment le recrée ; l'autre sert pendant ce temps |
| Forte charge CPU | Pas de 3e pod ; chaque pod dispose de 2 cœurs au plus |
| Quelqu'un remonte le plafond | `KubernetesCapacityManifestTest` échoue avant le déploiement |

## Critères d'acceptation
- [x] En production, l'HPA affiche min 2 / max 2 et 2 pods sont prêts, sans redémarrage.
- [x] Le manifeste porte la même valeur : une application des manifestes ne la change pas (le script de déploiement, lui, ne touche pas à l'HPA).
- [x] Un test échoue si plafond et plancher diffèrent.
- [x] Pool × plafond reste sous le budget de 30 connexions (20).

## Plan de test
- Unitaire : `KubernetesCapacityManifestTest` (nombre de pods fixe, budget base, plancher).
- Intégration : lecture de l'HPA et des pods en production.
- Isolation utilisateur : sans objet, aucun accès aux données.

## Contraintes de validation
Plancher = plafond = 2 (décision PO).

## Impact
`k8s/base/backend/hpa.yaml`, commentaires de `configmap.yaml`, `KubernetesCapacityManifestTest`. Aucune table, aucun
endpoint, aucun écran. Préoccupations transversales : aucune.

## Hors périmètre
- Le retrait d'un **nœud** AWS par le cluster-autoscaler, qui peut aussi emporter un pod. Couvert aujourd'hui par une
  annotation `safe-to-evict=false` posée à la main sur les deux pods, perdue au prochain déploiement.
- La reprise d'un tour quand le pod du poste disparaît.

## Retour arrière
`kubectl -n claude-gateway-staging patch hpa claude-gateway-backend --type merge -p '{"spec":{"maxReplicas":3}}'`,
et revert de la PR.
