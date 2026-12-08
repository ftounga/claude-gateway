# Mini-spec — F-289 / SF-289-04 La garde du statique : nginx du frontend, ingress, service vocal

## Identifiant
`F-289 / SF-289-04`

## Feature parente
`F-289` — Mode « appareils approuvés » (mode privé)

## Statut
`in-progress`

## Date de création
2026-12-08

## Branche Git
`feat/SF-289-04-garde-statique`

---

## Objectif
En mode privé, ce que sert le pod frontend (HTML, métadonnées d'aperçu, bundle, favicon, manifest, service worker)
et le service vocal à un visiteur sans badge se réduit à la 404 intégrée de nginx — vérifié en CI sur le rendu servi.

## Comportement attendu

### Cas nominal
- `frontend/nginx.conf` :
  - `auth_request /__private_gate` au niveau du serveur : chaque requête statique déclenche une sous-requête interne
    `GET ${BACKEND_URL}/api/hello` (corps retiré, `X-Forwarded-For`/`X-Real-IP` toujours posés pour
    que le backend la traite comme venue d'Internet ; le cookie du badge suit les en-têtes du client) ;
  - backend `204` → le fichier est servi comme aujourd'hui (mode désactivé : toujours 204) ;
  - backend `404` (mode actif, sans badge) → `auth_request` rend 500 → `error_page 500 502 503 504 =
    @private_denied` → `return 404` : la **404 intégrée de nginx** ; backend injoignable → même 404 (fermé par
    défaut) ;
  - `server_tokens off` : la 404 dit « nginx » sans version — octet pour octet `NeutralNotFound` du backend ;
  - `robots.txt` : sans badge → `200 text/plain` « `User-agent: *` / `Disallow: /` » ; avec badge → le fichier
    d'origine ;
  - `/api` (proxy docker compose) : `auth_request off` (le backend se garde lui-même) ;
  - proxys morts `/oauth2` et `/login/oauth2` (hors `/api`) retirés.
- `k8s/base/ingress/ingress.yaml` : routes `/oauth2` et `/login/oauth2` (hors `/api`) retirées — elles rendaient la
  page 404 de Tomcat ; ces chemins tombent désormais sur le frontend, sous la garde.
- `k8s/base/frontend/deployment.yaml` : sonde de disponibilité `tcpSocket:80` (une sonde HTTP sur `/` rendrait 404
  en mode actif et retirerait le pod du Service).
- `jarvis-voice` (exposé sur `/voice/**` du même hôte) : toute erreur HTTP rend la 404 neutre (plus de
  `{"detail":"Not Found"}` FastAPI).
- **Garde CI** `frontend/scripts/garde-mode-prive.sh`, jouée par le job « Frontend (build) » : le nginx réel
  (`nginx:alpine`, même `nginx.conf`, même commande que le Dockerfile) devant un faux backend ; racine statique =
  vrai `src/index.html`, vrai `robots.txt`, faux bundle qui nomme l'application.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Sans badge : `/`, `/index.html`, `/main.js`, chunk, `/ngsw.json`, `/manifest.webmanifest`, `/favicon.ico`, `/sitemap.xml`, `/vad/…`, `/p/…`, route SPA, `/oauth2/…`, chemin inconnu | 404 intégrée de nginx | 404 |
| Backend injoignable | 404 intégrée (même avec badge) | 404 |
| `jarvis-voice` : chemin inconnu, méthode refusée, `GET /voice/ws` sans upgrade | 404 neutre | 404 |

## Critères d'acceptation
- [ ] Sans badge, chaque chemin listé rend exactement les octets de la 404 nginx, sans `Set-Cookie`,
      `X-Frame-Options`, `Cache-Control`, ni `Server: nginx/<version>`, et sans « NG Portal », « Claude »,
      « passerelle », « og: », `<script`, « manifest », « favicon », « description ».
- [ ] Sans badge, `robots.txt` = `User-agent: *` / `Disallow: /`.
- [ ] Avec badge, `/` sert le vrai `index.html` et `robots.txt` le fichier d'origine (la garde prouve quelque chose).
- [ ] Le script échoue sur la configuration d'avant (vérifié : 74 échecs sur `origin/main`).
- [ ] `jarvis-voice` : test pytest des 404 neutres ; suite existante verte.
- [ ] `verify-nginx-mime.mjs` et `verify-public-metadata.mjs` restent verts.

## Contraintes de validation
Aucune saisie : sans objet.

## Plan de test
- **Garde CI** : `frontend/scripts/garde-mode-prive.sh` (docker) — 15 chemins sans badge, robots, avec badge,
  backend arrêté. Négatif vérifié à la main sur l'ancienne configuration (`CG_GARDE_NGINX_CONF`).
- **jarvis-voice** : `tests/test_app.py::test_unknown_paths_render_the_neutral_nginx_404` (12 tests verts, joués
  dans `python:3.12-slim`).
- **Isolation utilisateur** : sans objet (aucune donnée ; la décision est celle du backend, SF-289-02).

## Impacts
- **Composants** : `frontend/nginx.conf`, `frontend/scripts/garde-mode-prive.sh`, `.github/workflows/ci.yml`
  (une étape), `k8s/base/ingress/ingress.yaml`, `k8s/base/frontend/deployment.yaml`, `jarvis-voice/app/main.py`.
- **Tables / endpoints** : aucun (consomme la garde de SF-289-02 via `GET /api/hello`).

## Préoccupations transversales
- [ ] Auth / Principal — non concerné (aucune authentification ici ; décision déléguée au backend).
- [ ] Contexte tenant — non concerné.
- [ ] Plans / limites — non concerné.
- [x] **Navigation / routing** — composants vérifiés : toutes les `location` de `nginx.conf` (index/main.js, `/vad/`,
  `.mjs`, assets hachés, `robots.txt`, `sitemap.xml`, `manifest.webmanifest`, `/p/`, repli SPA `/`, proxy `/api`) ;
  ingress (`/api`, `/` ; `/oauth2` et `/login/oauth2` retirés) ; ingress `jarvis-voice` (`/voice`) ; service worker
  (`ngsw.json` gardé : un appareil retiré voit `ngsw.json` en 404, le SW Angular se désinscrit) ; PWA (manifest
  gardé) ; deep links (`/p/…`, liens d'e-mail, notifications push : servis seulement à un appareil badgé — mode
  désactivé : inchangés) ; sonde frontend. Mode désactivé : comportement identique à aujourd'hui (204 à chaque
  sous-requête).

## Hors périmètre
Le backend (SF-289-02/03), les écrans (SF-289-05).

## Décision prise en cours de dev : la cible de la sous-requête
La sous-requête vise **`/api/hello`** (et non `/api/private-gate/check`, gardé côté backend pour les vérifications à
la main) : un backend d'avant F-289 répond 401 à une route inconnue sans JWT, ce qui aurait rendu **401 sur tout le
statique** si le frontend était déployé avant le backend. `/hello` est `permitAll` depuis F-01 : l'ordre de
déploiement n'importe plus. La garde du backend décide avant le contrôleur, exactement comme pour le check.
