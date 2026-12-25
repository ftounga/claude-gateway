# Mini-spec — F-310 / SF-310-01 Images aux limites du fournisseur

## Identifiant
`F-310 / SF-310-01`

## Feature parente
`F-310` — Un long fil reste fiable

## Statut
`in-review`

## Date de création
2026-12-25

## Branche Git
`feat/SF-310-01-images-plusieurs`

---

## Objectif
Toute image envoyée au modèle par l'Atelier, y compris rejouée depuis un ruban, respecte les limites du fournisseur, et un refus portant sur une image n'est plus relancé à l'identique.

## Faits
- Refus mesurés en production : 21/12 à 06:20 et 23/12 à 15:16 (heure de Paris), canal Bedrock. Motif : « At least one of the image dimensions exceed max allowed size for many-image requests: 3000 pixels ». Classé « séquence malformée », relancé à l'identique, tour perdu.
- Documentation du fournisseur (page « Vision », lue le 2026-12-25) :
  - 8 000 px par côté au plus ;
  - au-delà de 20 images dans la requête (images rejouées et images de `tool_result` comprises), 3 000 px par côté au plus. Sur Bedrock, les documents PDF comptent aussi dans ces 20 ;
  - poids par image, en base64 : 10 Mo sur l'API, **5 Mo sur Bedrock** ;
  - au-delà de 2 576 px de côté ou de 4 784 jetons visuels (carreaux de 28 px), le fournisseur réduit lui-même l'image avant que le modèle la voie (modèles 4.7 et suivants).
- Une image rejouée relevée en base mesurait 3022×1744 : à peine au-dessus de la limite.

## Comportement attendu

### Cas nominal
1. Au point de passage unique vers le fournisseur (`AnthropicAgentProvider.toApiBlock`, commun aux canaux Anthropic et Bedrock), une image dont un côté dépasse **3 000 px**, ou dont le base64 dépasse **5 000 000** caractères, est réduite. La règle vaut **toujours**, pas seulement au-delà de 20 images : sinon la même image changerait de forme en cours de fil et casserait le cache.
2. Taille cible : celle que le fournisseur calcule lui-même (2 576 px, 4 784 jetons visuels, même algorithme que sa documentation). Le modèle ne perd donc aucune définition par rapport à l'image d'origine.
3. Une image dans les limites part **à l'octet près** comme avant.
4. PNG et GIF restent sans perte (PNG) ; JPEG reste JPEG (qualité 0,92, orientation EXIF appliquée). Si le résultat dépasse encore le poids admis : JPEG.
5. À la lecture d'un fichier du poste, l'image est réduite **avant** d'entrer dans la conversation : le ruban range la version réduite. Le fichier de l'utilisateur n'est jamais modifié. La réduction est idempotente.
6. Résultat déterministe à l'octet pour une même image ; un petit cache en mémoire évite de recalculer à chaque appel.

### Cas d'erreur
| Situation | Comportement attendu |
|---|---|
| Image hors limites que le serveur ne sait pas décoder (WebP, fichier abîmé) | Remplacée par une note texte qui le dit et propose de convertir ou réduire l'image ; le tour continue. |
| Image dont les dimensions sont illisibles mais au poids admis | Envoyée telle quelle, comme avant. |
| Refus 400 du fournisseur portant sur une image | Exception propre `AgentImageRejectedException`. La boucle relance **une** fois, les images remplacées par une note (jamais à l'identique). |
| Second refus d'image | Message clair à l'utilisateur, cause d'arrêt « image refusée par le fournisseur ». |
| Autre 400 | Inchangé. |

## Critères d'acceptation
- [x] Une image de 3022×1744 est envoyée avec les deux côtés ≤ 3 000 px, y compris depuis un ruban rejoué et dans un `tool_result`.
- [x] Deux envois de la même image donnent les mêmes octets.
- [x] Une image dans les limites est inchangée à l'octet.
- [x] Une photo JPEG avec orientation EXIF reste à l'endroit.
- [x] Un texte de capture d'écran reste net (contrôle visuel).
- [x] Le refus « many-image » n'est plus une séquence malformée ; la relance ne porte plus d'image.
- [x] Une séquence réellement malformée garde sa réparation.

## Périmètre
### Hors scope
- Images du chat simple (envoyées par identifiant de fichier, F-25).
- PDF : le fournisseur les convertit lui-même.
- Découper une capture très allongée en plusieurs tuiles (aucun cas relevé).
- Taille totale de la requête.

## Contraintes de validation
| Champ | Règle |
|---|---|
| Côté maximal envoyé | 3 000 px |
| Poids base64 maximal envoyé | 5 000 000 caractères |

## Technique
- Endpoints : aucun. Tables : aucune. Migration : non applicable. Écran : aucun.
- Composants : `AgentImageFitter` (nouveau, fonction pure), `AnthropicAgentProvider`, `AgentImageRejectedException`, `AtelierChatService` (lecture d'image, relance, cause d'arrêt).
- Préoccupations transversales : aucune (ni authentification, ni tenant, ni plans, ni navigation).

## Plan de test
- Unitaires : `AgentImageFitterTest` (limites, taille cible, octets identiques, idempotence, EXIF, transparence, WebP, fichier abîmé, poids) ; `AnthropicAgentProviderTest` (corps envoyé, refus classé) ; `AtelierChatServiceMalformedSequenceTest` (relance sans image, second refus).
- Intégration : aucun endpoint touché.
- Isolation : non applicable, aucun accès aux données ajouté.

## Dépendances
Aucune.

## Notes et décisions
- Effet de bord unique : pour un fil déjà ouvert contenant une image hors limites, le premier tour après déploiement réécrit le cache à partir de cette image et peut écarter le raisonnement qui la suit.
