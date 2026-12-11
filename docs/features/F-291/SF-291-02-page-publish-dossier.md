# Mini-spec — F-291 / SF-291-02 `page_publish` en mode dossier

## Identifiant
`F-291 / SF-291-02`

## Feature parente
`F-291` — Publier un site HTML multi-pages comme une seule page (cadrage `CADRAGE-F-291-site-multi-pages.md`)

## Statut
`in-progress`

## Date de création
2026-12-09

## Branche Git
`feat/SF-291-02-publier-dossier`

---

## Objectif
L'agent publie (ou republie) un dossier du poste ou du projet hébergé en un seul appel `page_publish`, avec des bornes
claires.

## Comportement attendu

### Cas nominal
- `page_publish` accepte `folder` (chemin relatif d'un dossier) et `entry` (facultatif, nom du point d'entrée).
  Exactement un de `html`, `path`, `folder`. `attachments` est refusé avec `folder` (le dossier les fournit).
- Listing en **un appel** : poste → `glob` du runner (motif `{dossier}/**`, portée `{dossier}`) ; projet hébergé →
  arborescence du stockage (`WorkspaceService.tree`, isolation `user_id`).
- Retenus : les fichiers **directs** du dossier dont le nom est plat et l'extension acceptée
  (`html`, css, js, mjs, json, svg, csv, txt, md, png, jpg, jpeg, gif, webp, woff2). Ignorés et dits : les fichiers
  des sous-dossiers, les extensions non servies.
- Point d'entrée : `entry` s'il est donné, sinon `index.html`, sinon `dashboard.html`, sinon l'unique `.html`.
  Rangé en entrée ; s'il ne s'appelle pas `index.html`, il est aussi rangé sous son nom (cadrage D1).
- Lecture : texte par `read_file` (html compris), images et polices en binaire par tranches ; chaque lecture
  tracée dans le journal du runner, comme aujourd'hui.
- `page_id` : republication en nouvelle version (campagne suivante).
- Résultat : « Site publié : « titre » — version N, P pages, F fichiers. page_id : … », plus les fichiers ignorés.

### Cas d'erreur
| Situation | Message à l'agent |
|---|---|
| `folder` avec `html`/`path` ou `attachments` | « Donne exactement un de html, path ou folder… » / « folder publie tout le dossier : retire attachments. » |
| Chemin absolu, `..`, vide | « Dossier invalide : un chemin relatif au projet… » |
| Dossier vide / introuvable / sans `.html` | « Aucune page .html directement dans … » |
| Plusieurs `.html` sans `index.html` ni `dashboard.html` et sans `entry` | liste des candidats, « précise entry » |
| `entry` absent du dossier | « entry … n'est pas une page .html du dossier » |
| Plus de 200 fichiers retenus | « Dossier trop grand : 200 fichiers au plus (N retenus)… » avant toute lecture |
| Plus de 8 Mo | « Dossier trop volumineux : 8 Mo au plus… » dès le dépassement |
| Listing tronqué par le runner | « Dossier trop grand pour être listé… » |
| Runner hors ligne / fichier illisible | message de lecture existant |

## Critères d'acceptation
- [ ] CA1 — Un dossier de 43 pages + css + image (fixture F-291) est publié en un appel : entrée `dashboard.html`, 45 pièces jointes dont `dashboard.html`.
- [ ] CA2 — `index.html` est préféré comme entrée et n'est pas joint ; `entry` l'emporte.
- [ ] CA3 — Sous-dossiers et extensions non servies ignorés et dits.
- [ ] CA4 — Bornes 200 fichiers / 8 Mo : refus avec un message clair, aucune publication.
- [ ] CA5 — `page_id` republie en nouvelle version.
- [ ] CA6 — Projet hébergé : listing par le stockage, sous l'utilisateur du tour.
- [ ] CA7 — Non-régression : `html` et `path` inchangés.
- [ ] CA8 — Bout en bout (service réel) : le site publié par l'outil est servi et ses liens ouvrent leurs cibles.

## Périmètre
### Hors scope
- Sous-dossiers ; écran (SF-291-03) ; changement du runner (le `glob` existant suffit).

## Contraintes de validation
| Champ | Obligatoire | Max | Format |
|---|---|---|---|
| folder | un de html/path/folder | 1024 | relatif, sans `..` ni `/` initial |
| entry | Non | 100 | nom plat `.html` présent dans le dossier |

## Technique
Endpoint : aucun (outil de l'agent). Tables : aucune. Migration : non.
Composants : `PageToolExecutor`, `PageToolCatalog` (schéma + guide).

### Préoccupations transversales
Contexte tenant : `userId` du tour ; hébergé via `WorkspaceService.tree(userId, …)` (requireOwned). Aucune autre.

## Plan de test
### Unitaires (`PageToolExecutorFolderTest`)
- [ ] dossier de 43 pages via glob mocké → publish appelé avec entrée + 45 pièces jointes
- [ ] index.html préféré ; entry l'emporte ; ambiguïté → erreur ; entry inconnue → erreur
- [ ] ignorés (sous-dossier, .py) dits ; exclusivité html/path/folder ; attachments refusé ; chemin invalide
- [ ] bornes 200 / 8 Mo ; listing tronqué ; dossier vide
- [ ] projet hébergé : tree filtré
- [ ] catalogue : propriétés `folder`, `entry`
### Intégration
- [ ] `PageToolSiteIntegrationTest` : executor réel + PageService réel, runner mocké → site servi, liens OK, republication v2
### Isolation
- [ ] Hébergé : `tree(userId, workspaceId)` appelé avec l'utilisateur du tour.

## Dépendances
SF-291-01 (mergée).

## Notes et décisions
Cadrage D4.
