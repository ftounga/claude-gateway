# Mini-spec — F-184 / SF-184-05 Le nom du PDF téléchargé, sans caractères parasites

## Identifiant
`F-184 / SF-184-05`

## Feature parente
`F-184` — Pages en PDF

## Statut
`in-review`

## Date de création
2026-12-01

## Branche Git
`feat/SF-184-05-nom-pdf-propre`

---

## Objectif
Enregistrer chaque fichier téléchargé sous son vrai nom (`mon-rapport-v3.pdf`), sans les caractères parasites `=_UTF-8_Q_` devant et `_=` derrière.

## Origine (bug observé)
Le PO, le 01/12 : « à chaque fois qu'on télécharge des PDF, ça sort avec un nom qui n'est pas bien formaté ».
Cause : avec un jeu de caractères, Spring 6.2 écrit
`attachment; filename="=?UTF-8?Q?mon-rapport-v3.pdf?="; filename*=UTF-8''mon-rapport-v3.pdf`.
Le frontend prenait le premier `filename=` (forme RFC 2047), et le navigateur remplaçait `?` par `_`.
Le défaut est vérifié en exécutant `ContentDisposition` de spring-web 6.2.7.

## Comportement attendu

### Cas nominal
Un lecteur partagé `filenameFromDisposition` (`shared/content-disposition.ts`) :
1. lit d'abord `filename*` (RFC 6266/5987), qu'il décode en pourcentage ;
2. sinon il lit `filename`, avec ou sans guillemets, en décodant les mots RFC 2047 UTF-8 (Q et B).

`ExportService.triggerDownload` (PDF des pages, conversations, réponses) et l'export du Radar l'utilisent.

### Cas d'erreur
| Situation | Comportement attendu |
|-----------|---------------------|
| Pas d'en-tête, ou en-tête sans nom | `null` → nom de repli de l'appelant (inchangé) |
| Encodage pourcentage invalide | Valeur brute gardée, pas d'exception |
| Mot RFC 2047 d'un autre jeu que UTF-8, ou mal formé | Laissé tel quel |

## Critères d'acceptation
- [ ] L'en-tête Spring réel `filename="=?UTF-8?Q?mon-rapport-v3.pdf?="; filename*=UTF-8''mon-rapport-v3.pdf` donne `mon-rapport-v3.pdf`.
- [ ] `filename*=UTF-8''r%C3%A9sum%C3%A9%20final.pdf` donne `résumé final.pdf`.
- [ ] Les formes RFC 2047 seules, Q et B, sont décodées.
- [ ] Un `filename="x.md"` simple reste inchangé (non-régression des exports existants).
- [ ] Sans nom, on retombe sur le repli.

## Plan de test
- Unitaires : `content-disposition.spec.ts` (5 cas) ; specs existantes `export.service`, `page-pdf-download.service`, `radar-export`, `vigie.service` vertes.
- Intégration : sans objet (aucun changement backend ; en-tête vérifié en exécutant spring-web 6.2.7).
- Isolation utilisateur : inchangée (aucun accès aux données).

## Impact
- `frontend/src/app/shared/content-disposition.ts` (+ spec), créé.
- `core/services/export.service.ts` et `vigie/radar-export/radar-export.ts` : ils utilisent le lecteur partagé.
- Tables / endpoints : aucun. Préoccupations transversales : aucune.

## Hors scope
- Le backend : l'en-tête Spring est conforme, c'est la lecture qui était fausse.
- Les téléchargements par lien direct, que le navigateur résout déjà via `filename*`.
