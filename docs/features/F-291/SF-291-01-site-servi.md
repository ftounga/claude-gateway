# Mini-spec — F-291 / SF-291-01 Servir un site : pages sœurs rangées, servies, routées

## Identifiant
`F-291 / SF-291-01`

## Feature parente
`F-291` — Publier un site HTML multi-pages comme une seule page (cadrage `CADRAGE-F-291-site-multi-pages.md`)

## Statut
`in-progress`

## Date de création
2026-12-09

## Branche Git
`feat/SF-291-01-site-servi`

---

## Objectif
Une version de page peut porter des pages sœurs `.html` ; chacune est servie sous le ticket ou le lien de la page,
avec la même politique et le même rendu que l'entrée, et un routeur injecté qui rend la navigation pilotable par
l'écran.

## Comportement attendu

### Cas nominal
- `PageAttachments` accepte l'extension `html` (`text/html; charset=utf-8`). `index.html` est **réservé** à l'entrée.
- `PageService.publish` : une version qui joint au moins un `.html` est un **site** ; borne de fichiers
  `maxSiteFiles` (200, `app.pages.max-site-files`) au lieu de `maxAttachments` (20) ; borne de taille 8 Mo inchangée.
- `GET /p/{jeton}/{nom}.html` (route existante) : la page sœur, passée par `PageImageInliner` (images en `data:`) et
  `PageMermaidRuntime`, sous `PageContentPolicy`, plus le routeur (`PageSiteRouter`).
- `GET /p/{jeton}/index.html` : l'entrée (comme `/p/{jeton}/`), sans compter d'ouverture.
- `GET /p/{jeton}/` d'un site : l'entrée **avec** le routeur ; d'une page simple : octet pour octet inchangée.
- Routeur (script en ligne, autorisé par `script-src 'unsafe-inline'`) : seulement dans un cadre ; annonce au parent
  `{cgSite:'at', file, hash}` au chargement et à chaque `hashchange` ; après réception de `{cgSite:'host'}` venu du
  parent, intercepte les clics gauches sans modificateur sur un lien vers une **autre** page sœur `.html` du même
  dossier (sans `target`) et envoie `{cgSite:'go', file, hash}` au parent. Ancre de la même page : navigation native.
- PDF (`PagePdfService`) : les pièces jointes `text/html` n'entrent pas dans le lot du moteur ; l'entrée s'imprime.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Pièce jointe nommée `index.html` | Refus explicite (« réservé au point d'entrée ») | — (exception de service) |
| Site de plus de 200 fichiers | Refus : « Site trop grand : 200 fichiers au plus » | — |
| Site de plus de 8 Mo | Refus existant (taille) | — |
| Page sœur absente | 404 neutre de page, sous la politique | 404 |
| Ticket expiré / d'un autre compte | 404 neutre | 404 |
| Mode privé actif, sans badge | 404 neutre F-289 | 404 |

## Critères d'acceptation
- [ ] CA1 — Un site de 43 pages liées (fixture réaliste, liens croisés + ancres) se publie et chaque page sœur est servie 200, `text/html`, sous la CSP.
- [ ] CA2 — Chaque lien relatif de chaque page de la fixture désigne une page servie (200), sauf les liens volontairement cassés (404 neutre).
- [ ] CA3 — Les images jointes d'une page sœur sont embarquées en `data:` ; Mermaid rendu.
- [ ] CA4 — Une page simple est servie octet pour octet comme avant (pas de routeur).
- [ ] CA5 — `/p/{jeton}/index.html` sert l'entrée ; une pièce jointe `index.html` est refusée.
- [ ] CA6 — Bornes : 21 pièces jointes sans `.html` refusées (20) ; 150 fichiers d'un site acceptés ; 201 refusés.
- [ ] CA7 — Republier le dossier crée la version 2 ; un ticket de la v1 sert la v1, un ticket courant la v2.
- [ ] CA8 — Isolation : un ticket d'Alice ne sert aucune page sœur de Bob.
- [ ] CA9 — Mode privé actif : `/api/p/{ticket}/findings.html` sans badge → 404 neutre F-289 ; avec badge → 200.
- [ ] CA10 — Le PDF d'un site n'envoie pas les pages sœurs au moteur.

## Périmètre
### Hors scope (explicite)
- L'outil `page_publish` (SF-291-02) ; l'écran hôte (SF-291-03).
- Sous-dossiers ; impression de tout le site.

## Contraintes de validation
| Champ | Obligatoire | Longueur max | Format | Unicité | Normalisation |
|---|---|---|---|---|---|
| nom de page sœur | Oui | 100 | nom plat `[A-Za-z0-9][A-Za-z0-9._-]*\.html`, pas `index.html` | par version | — |
| nombre de fichiers | — | 200 (site) / 20 (page simple) | — | — | — |

## Technique
### Endpoint(s)
| Méthode | URL | Auth | Rôle |
|---|---|---|---|
| GET | `/api/p/{jeton}/{nom}` (existant, étendu à `.html`) | ticket / lien | — |

### Tables impactées
Aucune. ### Migration Liquibase : Non applicable.

### Préoccupations transversales
- Navigation / routing : aucune route Angular touchée ici. Auth : aucune. Contexte tenant : `PageService.attachment`
  reste borné par `findByIdAndUserId`. Mode privé : `/p/**` non exempté (vérifié par test).

## Plan de test
### Tests unitaires
- [ ] `PageSiteRouterTest` : injection avant `</body>`, sinon en fin ; idempotence ; contenu du script (cadre, `host`, `go`, `at`).
- [ ] `PageServiceTest` : bornes 20/200, `index.html` réservé, `isSite`.
### Tests d'intégration
- [ ] `PageSitePublicRouteIntegrationTest` : fixture 43 pages, liens et ancres, images, simple page inchangée, `index.html`, republication v2, isolation, mode privé.
- [ ] `PagePdfService` : html exclus du lot.
### Isolation
- [ ] Applicable — ticket d'Alice sur la page de Bob → 404 ; page de Bob introuvable sous le ticket d'Alice.

## Dépendances
Aucune SF bloquante. F-289 livrée (garde réemployée). Aucune question ouverte impactée.

## Notes et décisions
Voir cadrage D1, D2, D3, D5, D6.
