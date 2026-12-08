# Cadrage F-289 — Mode « appareils approuvés » (mode privé)

**Besoin PO du 2026-12-07/08.** L'application n'est vendue à personne d'autre que lui. Pour la confidentialité,
un inconnu qui tape `https://portal.ng-itconsulting.com` ne doit **rien** apprendre du site. Le mode est
**désactivable** et **désactivé au déploiement** ; le PO l'active lui-même.

**Exigence prioritaire ajoutée le 2026-12-08** : le passage en mode privé ne demande au PO **aucune
manipulation** et ne le coupe d'**aucun** de ses appareils (PC, Chrome EDENRED, Chrome CAGIP, téléphone, PWA,
compagnon Android) → **pré-badgeage silencieux** dès le déploiement, mode encore désactivé.

Écartés par le PO : filtrage IP (IP changeante : domicile, proxys d'entreprise, 4G), certificat client mTLS
(cassé par l'inspection TLS des proxys, dont CAGIP), Cloudflare Access (un tiers verrait le trafic).

## 1. Ce qui fuit aujourd'hui (relevé du rendu servi, `frontend/src/index.html`, `nginx.conf`)

- `<title>NG Portal — passerelle professionnelle vers Claude</title>`, meta description, `og:*` complets,
  favicon, manifest PWA, bundle JS (qui contient tous les libellés) ;
- `robots.txt` qui invite à l'indexation, `sitemap.xml` ;
- toute route `/api/...` répond en JSON Spring (`{"error":...}`), ce qui signe l'application.

## 2. Architecture réelle (relevé `k8s/base/ingress/ingress.yaml`, `frontend/nginx.conf`)

```
Internet ─► ingress-nginx (TLS) ─┬─ /api/**        ─► backend Spring (8080, context-path /api)
                                 ├─ /voice/**      ─► service jarvis-voice (FastAPI, WebSocket /voice/ws)
                                 ├─ /oauth2, /login/oauth2 ─► backend HORS context-path (routes mortes*)
                                 └─ /              ─► frontend nginx (statique Angular)
```
\* Google se connecte par `/api/oauth2/authorization/google` et revient sur `/api/login/oauth2/code/google` :
les entrées `/oauth2` et `/login/oauth2` sans `/api` n'atteignent aucune route ; elles rendent la page 404 de
Tomcat (qui signe la pile). Elles sont retirées (SF-289-04).

Troisième porte : **`/voice/**` → `jarvis-voice`** (ingress à part). Son seul point d'entrée est le WebSocket
`/voice/ws`, qui exige un ticket émis par la passerelle à une session badgée. Mais ses 404/405 rendent le JSON de
FastAPI (`{"detail":"Not Found"}`) : SF-289-04 les remplace par la même 404 neutre.

L'ingress envoie **directement** `/api/**` au backend : une garde posée seulement dans le nginx du frontend
laisserait l'API ouverte. Il faut donc couvrir **deux portes**.

## 3. Point d'application de la garde — décision

**Une seule décision, prise par le backend ; deux points d'application qui la consultent.**

1. **Backend : un filtre servlet `PrivateGateFilter`, de plus haute priorité**, AVANT Spring Security et toutes
   ses chaînes (principale, runner `@Order(1)`, MCP, serveur d'autorisation, relais). Il voit 100 % du trafic
   `/api/**`, y compris la poignée de main WebSocket du runner, les flux SSE et les erreurs. Il répond
   lui-même la 404 neutre sans appeler la suite : aucun en-tête Spring (X-Content-Type-Options, Cache-Control,
   Vary…) ne trahit l'application.
2. **Frontend nginx : `auth_request`** vers `GET /api/private-gate/check` (même filtre, même décision, même
   cookie) pour TOUT le statique (`/`, index, chunks, favicon, manifest, `ngsw.json`, `/vad/`, `/p/`,
   `sitemap.xml`). Refus → **la 404 intégrée de nginx** (`return 404;` dans un emplacement nommé), octet pour
   octet celle d'un nginx vide, `server_tokens off` pour qu'elle ne porte pas la version.

**Pourquoi pas autre chose :**
- `nginx.ingress.kubernetes.io/auth-url` sur l'ingress : imposerait de couper l'ingress en plusieurs objets
  (exemptions), ajoute un saut ingress→backend sur chaque requête API, et les annotations `*-snippet` sont
  souvent désactivées par le contrôleur mutualisé (cluster `legalcase-shared`, partagé : on n'y touche pas).
- Garde Angular (guard/route) : le HTML, ses balises `og:*` et le bundle partent AVANT que le JS tourne
  (leçon F-110 : « vérifier le rendu SERVI »). Inutile seule.
- Filtre Spring seul : ne couvre pas le statique servi par le pod frontend.

**Panne du backend** (rollout, base indisponible) : `auth_request` échoue → nginx rend la même 404 neutre
(**fermé par défaut**). Mode désactivé, cela ne change rien en pratique : sans backend, l'application est de
toute façon inutilisable (et le service worker sert la coquille en cache).

**Coût** : une sous-requête par fichier statique demandé. Les chunks hachés sont en cache navigateur un an :
après le premier chargement, seuls `index.html`, `main.js` et `ngsw.json` repassent. Côté backend : l'état du
mode est mis en cache **3 s** par pod (bascule visible partout en ≤ 3 s) ; le badge est relu en base à chaque
requête (index unique sur l'empreinte) — **la révocation est immédiate**, sans cache.

## 4. La 404 neutre

Corps (CRLF, `Content-Type: text/html`, aucun autre en-tête applicatif) :
```
<html>
<head><title>404 Not Found</title></head>
<body>
<center><h1>404 Not Found</h1></center>
<hr><center>nginx</center>
</body>
</html>
```
- C'est la page intégrée de nginx `server_tokens off` (celle de l'ingress-nginx pour un chemin inconnu).
- Le backend écrit ces octets exacts (`NeutralNotFound`) : `Content-Type: text/html`, `Content-Length`, rien
  d'autre (pas de `Set-Cookie`, pas de `Vary`, pas de JSON).
- `robots.txt` reste servi à tous en mode actif, mais **`User-agent: *` / `Disallow: /`** à qui n'a pas de badge
  (une 404 sur `robots.txt` est aussi neutre, mais « Disallow » éloigne les robots pour de bon).
- **Temps de réponse** : la décision (lecture d'un booléen en cache + au plus une lecture indexée) est la même
  pour une route existante ou non ; aucune exécution de contrôleur. Raisonnable, sans plus (pas de lissage
  artificiel).
- **Garde CI** : un test (backend : MockMvc ; frontend : `nginx` du Dockerfile lancé contre un faux backend,
  `curl`) échoue si une réponse sans badge contient « NG Portal », « Claude », « passerelle », « og: »,
  « manifest », « favicon » ou un `<script>`.

## 5. Le badge d'appareil

- Cookie **`__Host-cg_d`** : `HttpOnly; Secure; SameSite=Lax; Path=/`, sans `Domain` (le préfixe `__Host-`
  l'impose), **Max-Age 1 an, glissant** (reposé à chaque chargement de l'application).
- Valeur **opaque** : 32 octets aléatoires (base64url). En base : son **SHA-256** seulement (`approved_devices`),
  jamais le clair, jamais journalisé.
- Vérifié **en base** à chaque requête quand le mode est actif ; un appareil **retiré** (`revoked_at`) n'ouvre
  plus rien dès la requête suivante.
- **Isolation `user_id`** : un appareil appartient au compte qui l'a badgé ; liste, retrait, renommage filtrent
  `user_id`. La garde, elle, n'exige qu'**un** badge valide (n'importe quel compte) : elle répond à « cet
  appareil est-il connu ? », pas à « qui est-ce ? ».
- **Distinct de la session** : le badge n'authentifie personne. Il s'ajoute DEVANT l'authentification
  (JWT inchangé) ; un appareil badgé sans session voit l'écran de connexion, rien de plus.
- `SameSite=Lax` (et pas `Strict`) : les retours de navigation de premier niveau (Google OAuth, retour
  Stripe Checkout, consentement MCP, ouverture d'une notification push) emportent le cookie.
- Dernière visite : mise à jour au plus une fois toutes les 5 min par appareil (pas une écriture par requête).

## 6. Pré-badgeage silencieux (exigence PO prioritaire)

**Constat dans le code** : le JWT vit dans `localStorage` et part en en-tête `Authorization` (intercepteur
`auth.interceptor.ts`) ; **aucun cookie de session**. La première requête HTML ne porte donc aucune preuve : si
le badge n'est pas posé AVANT l'activation, la page statique répond 404 avant que le JS puisse présenter la
session. D'où :

- Dès le déploiement (mode **désactivé**), l'application appelle au chargement, **si une session existe**,
  `POST /api/devices/badge` (authentifié par le JWT). Le backend : badge valide du même compte → il le
  reconduit (Max-Age 1 an, dernière visite) ; sinon → il crée l'appareil (libellé déduit du User-Agent :
  « Chrome · Windows », « Application · Android »…) et pose le cookie. Appel aussi juste après chaque connexion.
- Valable pour : le PC du PO, Chrome EDENRED, Chrome CAGIP (navigateurs où il est connecté), le téléphone et la
  **PWA** (sur Android, la PWA installée partage le pot de cookies de Chrome), et le **compagnon Android** (sa
  WebView a son propre pot de cookies, persistant ; la route est ajoutée à la liste fermée de la portée
  `jarvis-compagnon`).
- **Aucun badge pour un visiteur anonyme** : la route exige un JWT valide (test dédié) ; un ticket de session
  vocale (`jarvis-voice`) ne l'ouvre pas.
- **Appareils vus sans badge** : quand une requête authentifiée arrive SANS badge valide (cookies bloqués,
  ancien bundle encore en cache…), le backend note un « appareil vu sans badge » (compte, User-Agent, dernière
  vue ; au plus une écriture par minute). Le badgeage du même User-Agent efface la note. L'écran d'activation
  les affiche comme **avertissement** (« vu il y a 2 h, sans badge : il sera coupé »).

## 7. Activation sûre

- Interrupteur **« Mode privé »** réservé à l'ADMIN, sur l'écran **Appareils approuvés**.
- Avant d'activer, l'écran liste les appareils **déjà badgés** (libellé, dernière visite) et les
  **avertissements** des 14 derniers jours (appareils vus sans badge).
- `POST /api/admin/private-mode/activate` : **dans le même geste**, l'appareil qui active reçoit (ou
  reconduit) son badge — impossible de s'enfermer dehors depuis l'appareil d'où l'on active — puis le mode
  passe actif et un **code de secours** est généré, **montré une seule fois** (stocké en SHA-256).
- `POST /api/admin/private-mode/deactivate` : réversible à tout moment. Réactiver génère un nouveau code.

## 8. Ajouter un appareil (nouveaux appareils, postes clients)

- Depuis un appareil approuvé : **« Ajouter un appareil »** → lien **à usage unique, valable 10 min**
  (`https://portal…/api/devices/enroll/<jeton>`) + **QR code** du même lien.
- Ouvert sur le nouvel appareil : `GET` rend une **page minimale** (sans nom ni marque) avec un bouton
  « Approuver cet appareil » ; `POST` consomme le jeton, pose le badge, redirige vers `/`. Le `GET` ne consomme
  rien : un aperçu de lien (Teams, Outlook, Slack) n'use pas le jeton.
- Jeton inconnu, expiré ou déjà utilisé → **404 neutre**.
- **Postes clients (EDENRED, CAGIP)** : le PO ouvre le lien (ou scanne… ou recopie l'URL courte) dans le Chrome
  du poste client. Les **runners** de ces postes ne sont pas concernés (jeton runner, §9).
- Liste des appareils : libellé (renommable), appareil/navigateur, ajouté le, dernière visite, origine
  (pré-badgé, lien, secours, activation), bouton **Retirer** (confirmation `MatDialog`) → révocation immédiate.
  Retirer l'appareil courant est permis (il est alors prévenu qu'il sera coupé si le mode est actif).

## 9. Inventaire des accès sans badge (exemptions) — chemins relatifs au context-path `/api`

Règle : un chemin exempté passe la garde **sans badge**, mais si la suite le refuse (statut ≥ 400 : jeton
absent, faux, signature invalide), la réponse est **remplacée par la même 404 neutre** (enveloppe de réponse :
le corps d'erreur JSON n'est jamais écrit). Ainsi « exempté » ne veut jamais dire « bavard ».

| Catégorie | Chemins | Authentifié par | Pourquoi |
|---|---|---|---|
| **Runner** | `/runner/**` (appairage `POST /runner/pair`, WebSocket `/runner/ws`, repli `poll/send/disconnect/departure`, remontées Teams/Radar/Vigie/mail, raccourci Teams UIA, chaîne vidéo, compagnon `/runner/jarvis/pair|announcements|session`, téléchargements, mise à jour, relais `px`) | jeton runner (`X-Runner-Token`, `?token=`), code d'appairage, jeton du compagnon (`X-Jarvis-Token`), ou artefact **signé** (Ed25519) | machine à machine ; la chaîne runner refuse tout le reste (`denyAll` → 403 → 404 neutre). Les téléchargements/mises à jour restent publics par **chemin exact** : le runner déployé ne présente aucun jeton pour se mettre à jour, et les commandes `curl` de remède (F-45) tournent hors navigateur. Exposition résiduelle acceptée : binaires signés atteignables seulement par qui connaît le chemin exact ; aucune page, aucun titre. |
| **Relais interne** | `/internal/**` | secret partagé entre pods | appel pod à pod |
| **Paiement** | `POST /webhook/**` | signature Stripe | serveur Stripe |
| **MCP (machine)** | `/mcp`, `/mcp/**`, `POST /oauth2/token`, `POST /oauth2/revoke`, `POST /oauth2/introspect`, `GET /oauth2/jwks`, `POST /connect/register`, `GET /.well-known/oauth-authorization-server[/**]`, `GET /.well-known/openid-configuration`, `GET /.well-known/oauth-protected-resource[/**]` | jeton d'accès OAuth / client OAuth | serveurs du client MCP (claude.ai). `GET /oauth2/authorize` et l'écran de consentement restent **sous badge** (navigation du PO). |
| **Trafic interne au cluster** | tout chemin, quand la requête ne porte **ni** `X-Forwarded-For`, **ni** `X-Real-IP`, **ni** `Forwarded` | origine réseau (pod → pod) | sondes kubelet (`/actuator/health/**`), service vocal `jarvis-voice` (appelle `http://claude-gateway-backend:8080/api` avec son ticket `jarvis-voice`), relais entre pods. L'ingress-nginx pose **toujours** `X-Forwarded-For`/`X-Real-IP`, et le nginx du frontend les transmet dans sa sous-requête : rien de ce qui vient d'Internet n'entre dans cette catégorie. Le refus de la suite devient quand même la 404 neutre. |
| **Badge par lien / secours** | `/devices/enroll/*`, `/devices/recover/*` | jeton à usage unique 10 min / code de secours | délivrent un badge ; invalides → 404 neutre |

**Sous badge (non exemptés), avec la raison :**
- Callback OAuth Google (`/login/oauth2/code/google`), callback agenda Jarvis, retour Stripe Checkout, consentement
  MCP : navigations de premier niveau → `SameSite=Lax` emporte le cookie.
- Web push : les services de push n'appellent pas la gateway ; l'abonnement part du navigateur badgé ; le clic
  sur une notification ouvre un navigateur badgé.
- `/auth/**` (connexion, inscription, mot de passe oublié, vérification d'e-mail) : seulement depuis un appareil
  badgé. Un lien d'e-mail ouvert sur un appareil inconnu rend la 404 (voulu).
- **Pages partagées `/p/**`, `/pages/lib/**`, vidéo `/video-media/**`, `/hello`** : sous badge. **Conséquence
  assumée** : en mode actif, une page partagée à un client (F-110) ne s'ouvre plus chez lui (sa coquille charge
  le bundle de l'application, qui nomme l'outil). Pour partager, désactiver le mode ou attendre une feature dédiée.

## 10. Secours et coupure d'urgence

- **Code de secours** (montré une fois à l'activation) : `https://portal…/api/devices/recover/<code>` ouvert sur
  n'importe quel appareil → page minimale « Approuver cet appareil » → badge. Le code reste valable jusqu'à la
  prochaine activation (désactiver/réactiver en génère un neuf). Chaque usage crée un appareil d'origine
  « secours », visible dans la liste.
- **Coupure d'urgence depuis le cluster** : variable `APP_PRIVATE_MODE_FORCE_OFF=true` sur le déploiement backend
  (lue au démarrage) → la garde laisse tout passer quel que soit l'état en base. Procédure dans
  `docs/ops/mode-prive.md`.

## 11. Ce que le mode ne cache pas (assumé)

- Le certificat TLS (nom d'hôte `portal.ng-itconsulting.com`, visible dans les journaux de transparence) et le
  DNS ; le site vitrine `www.ng-itconsulting.com` (hors périmètre).
- Les chemins exacts des binaires signés du runner (§9).
- Un appareil badgé reste badgé un an sans visite (glissant) : la liste montre la dernière visite pour faire le
  ménage.

## 12. Limites connues

- **Compagnon Android appairé APRÈS l'activation** : sa WebView neuve n'a pas de badge et ne peut pas ouvrir un
  lien d'ajout. Contournement : désactiver le mode, ouvrir le compagnon une fois (pré-badgeage), réactiver.
  Le compagnon déjà installé est pré-badgé avant l'activation.
- **Service worker d'un appareil retiré** : il peut servir la coquille en cache une dernière fois ; `ngsw.json`
  répondant 404, le service worker Angular se désinscrit et vide ses caches (comportement documenté d'Angular).
  L'API, elle, répond 404 : aucune donnée ne sort.

## 13. Décisions par défaut (tranchées sans solliciter le PO)

| # | Décision |
|---|---|
| D1 | Mode **global** (instance), réservé à l'ADMIN ; appareils **par compte** (`user_id`). |
| D2 | Cookie `__Host-cg_d`, opaque, SHA-256 en base, 1 an glissant, `SameSite=Lax`. |
| D3 | État du mode en cache 3 s par pod ; badge relu en base à chaque requête (révocation immédiate). |
| D4 | Exemptions = §9 ; tout refus sur un chemin exempté devient la 404 neutre. |
| D5 | Pages partagées sous badge en mode actif (§9). |
| D6 | Lien d'ajout : `GET` = page de confirmation, `POST` = consommation (anti-aperçu de lien). |
| D7 | QR généré côté backend (ZXing `core`, Apache-2.0) en SVG : aucune dépendance npm ajoutée. |
| D8 | Code de secours réutilisable jusqu'à la prochaine activation. |
| D9 | Sonde du pod frontend : `tcpSocket` (une sonde HTTP sur `/` rendrait 404 en mode actif). |
| D10 | Routes ingress `/oauth2` et `/login/oauth2` (hors `/api`, mortes) retirées, ainsi que leurs proxys nginx. |
| D12 | Requête sans en-tête de transfert (`X-Forwarded-For`/`X-Real-IP`/`Forwarded`) = trafic interne au cluster, exempté (§9). |
| D11 | Appareils vus sans badge : notés au plus une fois par minute et par (compte, User-Agent), purgés après 30 jours. |

## 14. Préoccupations transversales

- **Auth / Principal** — le badge s'ajoute devant, sans toucher au JWT. Composants : `PrivateGateFilter` (avant
  `springSecurityFilterChain`), chaînes `SecurityConfig` (principale), `RunnerSecurityConfig`,
  `RelaySecurityConfig`, `McpResourceServerConfig`, `AuthorizationServerConfig`,
  `ProtectedResourceMetadataConfig` ; `JwtAuthenticationFilter` (inchangé) ; `JarvisCompanionScope` (+1 route) ;
  `OAuth2LoginSuccessHandler` / callback agenda (navigation Lax) ; webhook Stripe ; `auth.interceptor.ts`.
- **Contexte tenant** — `approved_devices`, `device_enrollment_links`, `unbadged_sightings` filtrés `user_id` ;
  purge à la suppression du compte (`AccountDataPurger` + FK `ON DELETE CASCADE`).
- **Navigation / routing** — `nginx.conf` (toutes les `location`), ingress (2 routes retirées), sonde frontend,
  service worker (`ngsw.json` gardé), deep links (`/p/…`, liens d'e-mail, notifications push), PWA (manifest
  gardé), WebView du compagnon, écran en carte de `/settings` (déjà sous guard d'authentification, aucune route nouvelle — choix de SF-289-05).

## 15. Découpage (≤ 2 jours chacune)

| SF | Contenu |
|---|---|
| **SF-289-01** | Backend — badge d'appareil, pré-badgeage `POST /devices/badge`, liste/renommer/retirer, appareils vus sans badge, purge de compte, portée compagnon. |
| **SF-289-02** | Backend — la garde (`PrivateGateFilter`, 404 neutre, inventaire des exemptions, `/private-gate/check`), état du mode, activation sûre + code de secours, coupure `APP_PRIVATE_MODE_FORCE_OFF`. |
| **SF-289-03** | Backend — lien d'ajout à usage unique (10 min) + QR, pages minimales d'approbation, secours par code. |
| **SF-289-04** | Frontend nginx — `auth_request`, 404 neutre, `robots.txt` fermé, `server_tokens off`, sonde `tcpSocket`, routes mortes retirées, garde CI `curl` sur l'image ; 404 neutre de `jarvis-voice`. |
| **SF-289-05** | Angular — pré-badgeage au chargement et après connexion, écran **Appareils approuvés** (liste, retirer, ajouter + QR, activation avec avertissements et code de secours) ; `docs/ops/mode-prive.md` (mode d'emploi + coupure d'urgence). |

Aucun déploiement par l'agent ; le mode est livré **désactivé**.
