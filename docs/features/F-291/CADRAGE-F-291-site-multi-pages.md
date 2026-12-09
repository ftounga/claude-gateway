# Cadrage — F-291 Publier un site HTML multi-pages comme une seule page

Besoin du registre `3f5a62c3-7ebb-42ed-aa99-da16be22bcf9` [EVOLUTION], 2026-12-09.

## 1. Le besoin

`page_publish` ne publie qu'un document HTML ; ses pièces jointes refusent les autres `.html`. Le PO veut publier un
**dossier** : un point d'entrée (`index.html` ou `dashboard.html`) et des pages sœurs liées en relatif, consultable
comme un mini-site privé, et republié en nouvelle version à chaque campagne.

Critère du PO : `security-assessment/reports/` (43 pages, 2,1 Mo, `findings.html` référencé 113 fois, aucun CDN)
s'ouvre dans l'application, et chaque lien relatif (`findings.html`, `policy.html#…`) ouvre la page cible.

## 2. Ce qui existe et qu'on réemploie (aucun système parallèle)

| Mécanisme | Où | Réemploi |
|---|---|---|
| Une page = des versions, chacune `index.html` + `files/{nom}` | `PageService`, `PageStore` (`pages/{user}/{page}/v{N}/`) | Une page « site » est une page dont la version porte des pièces jointes `.html` |
| Lecture par ticket signé 10 min ou lien de partage | `PagePublicController` `GET /p/{jeton}/` et `/p/{jeton}/{nom}` | Les pages sœurs sont servies par la route de pièce jointe **existante** |
| Politique : sandbox `allow-scripts allow-popups`, origine opaque, `connect-src 'none'` | `PageContentPolicy` | Inchangée, posée sur chaque page sœur |
| Images embarquées en `data:` à la livraison | `PageImageInliner` (F-142 / SF-142-22) | Appliqué à chaque page sœur |
| Mermaid rendu à la livraison | `PageMermaidRuntime` | Appliqué à chaque page sœur |
| Bornes 8 Mo / version, 500 Mo / compte, 10 versions | `PageLimits` | Inchangées ; seule la borne du **nombre** de fichiers change pour un site |
| Garde du mode privé (F-289) | `PrivateGateFilter` sur `/api/**`, `auth_request` nginx sur le statique | `/p/**` n'est pas exempté : les pages sœurs y passent sans rien ajouter |

## 3. Décisions

- **D1 — Stockage.** Le point d'entrée est rangé en `index.html` (comme aujourd'hui) ; les pages sœurs sont des pièces
  jointes d'extension `html`. Un point d'entrée nommé autrement qu'`index.html` (`dashboard.html`) est **aussi** rangé
  sous son nom, pour que les liens des pages sœurs vers lui marchent. Le nom `index.html` est réservé à l'entrée ;
  `/p/{jeton}/index.html` sert l'entrée. Pas de migration : rien de nouveau en base.
- **D2 — Bornes.** Une version qui contient au moins une page `.html` jointe est un site : **200 fichiers** au plus
  (`app.pages.max-site-files`), sous les **8 Mo** existants. Une page simple garde ses 20 pièces jointes. Messages qui
  disent la borne et quoi faire.
- **D3 — Navigation : routage dans le cadre, pas réécriture au service.** Pourquoi :
  - La CSP ne bloque **pas** la navigation d'un cadre vers sa propre adresse (`navigate-to` n'existe dans aucun
    navigateur ; le bac à sable sans `allow-top-navigation` permet au cadre de se naviguer lui-même). Contrairement aux
    images (`img-src 'self'` bloqué en origine opaque, d'où `PageImageInliner`), un lien relatif `findings.html` sous
    `/p/{jeton}/` résout déjà vers `/p/{jeton}/findings.html` : **aucune réécriture des liens n'est nécessaire**, et
    réécrire les 113 liens par page serait fragile (liens fabriqués en JS, `<base>`, ancres).
  - Le vrai obstacle est le **ticket de 10 minutes** : une visite de l'audit dure plus. Et le cadre, en origine
    opaque, est illisible par l'application : elle ne peut pas savoir quelle page sœur est affichée.
  - Donc un petit script, **injecté à la livraison** dans chaque page d'un site (jamais dans une page simple, qui reste
    octet pour octet identique), dit à l'écran parent « je suis `findings.html#F-12` » (`postMessage`) et, **seulement
    si l'écran a répondu qu'il sait héberger un site**, lui confie les clics vers une page sœur : l'écran demande un
    ticket frais et ouvre la page cible. Sans hôte (page partagée, vignette, panneau du terminal), la navigation reste
    celle du navigateur — elle marche aussi, dans la durée du ticket ou du lien.
  - L'écran `/pages/:id` reflète la page affichée : `/pages/:id?file=findings.html#F-12` — adresse partageable (au
    propriétaire, la page restant privée) et rouvrable, retour arrière compris.
  - Lien vers un fichier absent : la route rend sa 404 neutre de page, **dans le cadre** ; l'application n'est pas
    touchée.
- **D4 — Outil de l'agent.** `page_publish` gagne un paramètre `folder` (exclusif de `html`/`path`) : le dossier du
  poste (ou du projet hébergé) est listé en **un appel** (`glob` borné au dossier), ses fichiers directs d'extension
  acceptée sont lus, l'entrée est `entry` si donné, sinon `index.html`, sinon `dashboard.html`, sinon l'unique `.html`.
  Les sous-dossiers sont ignorés (et dits).
- **D5 — Mode privé.** Aucune route nouvelle côté API : les pages sœurs passent par `GET /api/p/{jeton}/{nom}`, déjà
  gardée par `PrivateGateFilter` (non exemptée). Côté statique, `/pages/:id?file=…` est servi par le repli SPA, sous
  l'`auth_request` du serveur. Règle D5 de F-289 inchangée. Testé (SF-291-01).
- **D6 — PDF.** Le PDF d'un site imprime son **entrée** ; les pages sœurs n'entrent pas dans le lot du moteur (elles
  évinceraient les vraies ressources sous `MAX_RESOURCES`). Imprimer tout le site = hors périmètre.

## 4. Découpage

| SF | Objet | Estimation |
|---|---|---|
| SF-291-01 | Servir un site : pages sœurs `.html` rangées, servies (images, Mermaid, politique), routeur injecté, `index.html`, bornes, PDF, garde mode privé | 1 j |
| SF-291-02 | `page_publish` mode dossier (poste et hébergé), choix de l'entrée, bornes, messages | 0,5 j |
| SF-291-03 | Écran `/pages/:id` hôte de site : ticket frais par navigation, `?file=…#ancre` partageable, retour arrière | 0,5 j |

## 5. Hors périmètre

Sous-dossiers dans un site ; impression PDF de toutes les pages ; navigation hébergée dans le panneau du terminal et
la page partagée (navigation native seulement) ; recherche plein texte dans le site ; diff entre campagnes.
