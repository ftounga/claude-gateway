# Mini-spec — F-291 / SF-291-03 L'écran d'une page héberge un site

## Identifiant
`F-291 / SF-291-03`

## Feature parente
`F-291` — Publier un site HTML multi-pages comme une seule page (cadrage `CADRAGE-F-291-site-multi-pages.md`)

## Statut
`in-progress`

## Date de création
2026-12-09

## Branche Git
`feat/SF-291-03-ecran-site`

---

## Objectif
Dans `/pages/:id`, naviguer entre les pages d'un site ouvre la page cible avec un ticket frais, et l'adresse de
l'écran (`?file=…#ancre`) dit la page affichée — partageable, rouvrable, retour arrière compris.

## Comportement attendu

### Cas nominal
- `PageFrameComponent` gagne `siteHost` (faux par défaut : vignette, panneau, page partagée inchangés). Vrai : il
  écoute `message` sur `window`, n'accepte que les messages dont la source est **son** `iframe`, de forme
  `{cgSite:'at'|'go', file, hash}` validée (nom plat `.html` ou vide ; ancre `#…` sans `..`, 256 caractères au plus).
  À chaque `at`, il répond `{cgSite:'host'}` au cadre et émet `siteAt` ; à chaque `go`, il émet `siteGo`.
- `PageViewerComponent` :
  - lit `?file=` et le fragment : le cadre ouvre `viewUrl + file + #ancre` ;
  - `siteAt` → adresse mise à jour **sans** recharger le cadre (`replaceUrl`) ; `index.html` = l'entrée (pas de
    `file`) ;
  - `siteGo` → navigation de l'écran (entrée d'historique) → ticket frais (`GET /api/pages/:id`) → cadre sur la
    cible ;
  - retour arrière : l'adresse change, le cadre suit (ticket frais).
  - `?version=N` conservé.

### Cas d'erreur
| Situation | Comportement |
|---|---|
| Message d'une autre source (autre fenêtre, autre cadre) | ignoré |
| `file` hors forme (`../x`, `a/b.html`, `x.js`) ou ancre avec `..` | ignoré |
| `?file=` invalide dans l'adresse | entrée affichée |
| Page sœur absente | 404 neutre dans le cadre (backend) ; l'écran reste intact |
| Page introuvable / autre compte | « Cette page est introuvable » (inchangé) |

## Critères d'acceptation
- [ ] CA1 — `?file=findings.html#F-12` ouvre `…/findings.html#F-12` dans le cadre.
- [ ] CA2 — `siteGo` : nouveau ticket demandé, cadre sur la cible, adresse mise à jour (historique).
- [ ] CA3 — `siteAt` : adresse mise à jour en `replaceUrl`, cadre non rechargé, aucun appel API.
- [ ] CA4 — messages d'une autre source ou mal formés ignorés ; `host` répondu au seul cadre.
- [ ] CA5 — sans `siteHost`, aucun écouteur : vignette/panneau/page partagée inchangés ; sandbox inchangé.
- [ ] CA6 — non-régression : page simple, `?version=N`, PDF, page introuvable.

## Périmètre
### Hors scope
Panneau du terminal et page partagée en hôte (navigation native) ; barre de navigation propre au site.

## Contraintes de validation
| Champ | Format |
|---|---|
| file | `^[A-Za-z0-9][A-Za-z0-9._-]*\.html$` ou vide, 100 caractères au plus |
| hash | vide ou `#…`, 256 caractères au plus, sans `..` ni espace |

## Technique
Endpoint : `GET /api/pages/{id}` (existant). Tables : aucune. Migration : non.
Composants : `PageFrameComponent`, `PageViewerComponent`.

### Préoccupations transversales
- Navigation / routing : **cochée**. Composants impactés : route `pages/:id` (paramètres de requête `file`, fragment)
  — seul `PageViewerComponent` les lit ; les liens existants vers `/pages/:id` et `/pages/:id?version=N`
  (terminal, bibliothèque, liste des versions) restent valides (sans `file` = l'entrée). Aucun guard modifié ; la
  route reste sous le parent authentifié et sous l'`auth_request` nginx (mode privé F-289).

## Plan de test
### Unitaires
- [ ] `page-frame.component.spec.ts` : `readSiteMessage` (formes valides/invalides) ; source étrangère ignorée ; `host` répondu ; sans `siteHost` rien.
- [ ] `page-viewer.component.spec.ts` : CA1, CA2, CA3, CA6.
### Intégration
- Backend déjà couvert (SF-291-01/02). 
### Isolation
- Non applicable côté écran (le ticket est émis par `GET /api/pages/:id`, borné à l'utilisateur).

## Dépendances
SF-291-01 (routeur côté page). Indépendante de SF-291-02.

## Notes et décisions
Cadrage D3. Couleurs/polices : aucune nouvelle (pas de nouvel élément visuel).
