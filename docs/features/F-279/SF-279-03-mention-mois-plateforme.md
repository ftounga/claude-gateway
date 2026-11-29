# Mini-spec — F-279 / SF-279-03 La mention « novembre, toute la plateforme » à côté des jauges

## Identifiant
`F-279 / SF-279-03`

## Feature parente
`F-279` — Les deux jauges Anthropic / Bedrock

## Statut
`in-review`

## Date de création
2026-11-29

## Branche Git
`feat/SF-279-03-mention-mois-plateforme`

---

## Objectif
Dire, dans la barre du terminal, que les montants des jauges couvrent le mois en cours et toute la plateforme, pour ne plus les confondre avec le budget hebdomadaire du poste (F-133).

## Origine (besoin observé)
Le 29/11, le PO a vu « Anthropic ~1 040 € » à côté de son budget de 200 €/semaine, chez CAGIP, et a cru à une dérive. Les jauges sont un cumul du mois, tous postes et tous clients confondus. Rien ne le disait à l'écran, seulement l'infobulle.

## Comportement attendu

### Cas nominal
- Devant les deux pots, une mention courte : `<mois en toutes lettres>, toute la plateforme` (ex. `novembre, toute la plateforme`), tirée du champ `month` (`YYYY-MM`) que la passerelle renvoie déjà.
- Le nom du mois vient d'une table française fixe, sans dépendre de la locale du navigateur.
- L'infobulle commence par la même mention (« Novembre, toute la plateforme, hors TVA — … »).

### Cas d'erreur
| Situation | Comportement attendu |
|-----------|---------------------|
| `month` absent ou mal formé | Mention repliée sur « ce mois, toute la plateforme » |
| Pas de droit admin (403) / erreur | Rien ne s'affiche (inchangé) |

## Critères d'acceptation
- [ ] Avec `month = 2026-11`, la barre affiche `novembre, toute la plateforme` avant les montants.
- [ ] Avec `month = 2026-12`, elle affiche `décembre, toute la plateforme`.
- [ ] Avec un `month` invalide, elle affiche `ce mois, toute la plateforme`.
- [ ] L'infobulle reprend la mention.
- [ ] Sans droit admin, rien ne s'affiche (non-régression).

## Plan de test
- Unitaires (Jasmine, `provider-gauges.component.spec.ts`) : les trois cas de mention + l'infobulle ; tests existants inchangés.
- Intégration : sans objet (aucun changement côté passerelle).
- Isolation utilisateur : inchangée. La jauge reste réservée à l'admin (endpoint `assertAdmin`), testée par le cas 403 existant.

## Impact
- Composant : `frontend/src/app/shared/provider-gauges/provider-gauges.component.ts` (+ spec).
- Tables / endpoints : aucun.
- Préoccupations transversales : aucune (ni auth, ni tenant, ni limites, ni routage).
- Design system : couleur `--cg-text-secondary` existante, taille 12 px de la barre.

## Hors scope
- La carte « Les deux pots » de l'écran Coût réel, qui affiche déjà le mois.
- Toute modification du calcul ou du budget hebdomadaire.
