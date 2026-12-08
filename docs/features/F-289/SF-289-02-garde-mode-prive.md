# Mini-spec — F-289 / SF-289-02 La garde du mode privé et son activation (backend)

## Identifiant
`F-289 / SF-289-02`

## Feature parente
`F-289` — Mode « appareils approuvés » (mode privé)

## Statut
`in-progress`

## Date de création
2026-12-08

## Branche Git
`feat/SF-289-02-garde-mode-prive`

---

## Objectif
Quand l'ADMIN active le mode privé, toute requête `/api/**` venue d'Internet sans badge valide reçoit la 404 neutre
de nginx — sauf les accès machine authentifiés autrement (inventaire du cadrage §9) — et l'activation ne peut pas
enfermer l'ADMIN dehors.

## Comportement attendu

### Cas nominal
- **État du mode** : ligne unique `private_mode_settings` (absente = désactivé). Lu par la garde avec un cache de
  **3 s** par pod ; toute bascule sur ce pod invalide le cache.
- **Coupure d'urgence** : `app.private-mode.force-off` (`APP_PRIVATE_MODE_FORCE_OFF`, défaut `false`, lu au
  démarrage) → le mode est considéré désactivé quoi que dise la base ; l'écran l'affiche.
- **`PrivateGateFilter`** (filtre servlet, ordre `HIGHEST_PRECEDENCE + 10`, avant `springSecurityFilterChain`),
  sur le dispatch REQUEST :
  1. mode désactivé → la requête passe, inchangée ;
  2. requête **sans** en-tête de transfert (`X-Forwarded-For`, `X-Real-IP`, `Forwarded`) → trafic interne au
     cluster (sondes, `jarvis-voice`, relais) → passe ;
  3. badge valide (cookie `__Host-cg_d`, appareil non retiré) → passe ; dernière visite (≤ 1 écriture / 5 min) ;
  4. chemin **exempté** (`PrivateGateExemptions`, cadrage §9 : `/runner/**`, `/internal/**`, `POST /webhook/**`,
     MCP machine, `/devices/enroll/*`, `/devices/recover/*`) → passe dans une **enveloppe** : si la suite répond
     ≥ 400 (ou lève), la réponse est remplacée par la 404 neutre ; la poignée de main WebSocket
     (`GET /runner/ws` + `Upgrade: websocket`) n'est pas enveloppée ;
  5. sinon → **404 neutre**, sans appeler la suite.
- **404 neutre** (`NeutralNotFound`) : statut 404, `Content-Type: text/html`, `Content-Length`, corps octet pour
  octet celui de nginx `server_tokens off` (CRLF) ; aucun autre en-tête, aucun cookie.
- **`GET /api/private-gate/check`** (`permitAll`) → 204 vide : la sous-requête `auth_request` du nginx du frontend
  (SF-289-04) ; la garde décide avant lui.
- **`GET /api/private-mode`** (JWT) → `{active, forcedOff}` pour l'écran de tout compte.
- **`GET /api/admin/private-mode`** (ADMIN) → `{active, forcedOff, activatedAt, devices[], sightings[],
  currentDeviceBadged}` : appareils du compte appelant, appareils vus sans badge des 14 derniers jours.
- **`POST /api/admin/private-mode/activate`** (ADMIN) → **dans le même geste** : l'appareil de la requête reçoit
  ou reconduit son badge (origine `ACTIVATION` s'il est créé), le mode passe actif, un **code de secours** est tiré
  (`XXXXX-XXXXX-XXXXX-XXXXX`, alphabet base32 sans caractères ambigus, ~100 bits), stocké en SHA-256, rendu
  **une seule fois** avec son URL `…/api/devices/recover/<code>`. Réactiver génère un nouveau code.
- **`POST /api/admin/private-mode/deactivate`** (ADMIN) → mode désactivé, code de secours effacé.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Mode actif, aucun badge, route existante ou non (`/api/hello`, `/api/auth/login`, `/api/xyz`) | 404 neutre | 404 |
| Mode actif, badge retiré | 404 neutre dès la requête suivante | 404 |
| Mode actif, chemin exempté sans jeton valide (`POST /runner/poll`, webhook mal signé, `/mcp` sans jeton) | 404 neutre (jamais le JSON d'erreur) | 404 |
| Activation/désactivation par un non-ADMIN | `{"error":"forbidden"}` (badgé) | 403 |
| `force-off` vrai | garde inopérante ; activation refusée `{"error":"private_mode_forced_off"}` | 409 |
| Chemin exempté avec `;`, `%`, `..`, `//` | pas d'exemption (→ 404 neutre sans badge) | 404 |

## Critères d'acceptation
- [ ] Mode désactivé (défaut, aucune ligne) : aucune réponse ne change (test sur `/api/hello`, `/api/devices`).
- [ ] Mode actif sans badge : `/api/hello`, `/api/auth/login`, `/api/inexistant`, `/api/actuator/health` (venu de
      l'ingress) rendent **exactement** les mêmes octets ; ni `Set-Cookie`, ni `X-Content-Type-Options`, ni JSON ;
      le corps ne contient ni « NG Portal », ni « Claude », ni « passerelle », ni « og: », ni `<script`.
- [ ] Mode actif avec badge valide : la route répond normalement ; le check rend 204.
- [ ] Un test par catégorie d'exemption : runner (`/runner/download/formats` 200 sans badge ; `POST /runner/poll`
      sans jeton → 404 neutre), webhook Stripe mal signé → 404 neutre, MCP (`/.well-known/oauth-protected-resource`
      200 ; `/mcp` sans jeton → 404 neutre), relais `/internal/**` sans secret → 404 neutre, trafic interne (sans
      `X-Forwarded-For`) → passe.
- [ ] L'activation par l'ADMIN pose le badge dans la même réponse et rend le code de secours une seule fois
      (seule l'empreinte en base) ; un non-ADMIN reçoit 403.
- [ ] `force-off` : la garde laisse passer même mode actif en base (test unitaire du service).

## Contraintes de validation
| Élément | Contrainte |
|---|---|
| Code de secours | 20 caractères `[ABCDEFGHJKMNPQRSTVWXYZ23456789]`, 4 groupes de 5 séparés par `-` |
| Cache d'état | 3 s |

## Plan de test
- **Unitaires** : `PrivateGateExemptionsTest` (chaque chemin exempté, voisins non exemptés, `;`/`%`/`..`),
  `NeutralNotFoundTest` (octets exacts), `PrivateModeServiceTest` (force-off, cache, format du code).
- **Intégration** : `PrivateGateIntegrationTest` (MockMvc, `X-Forwarded-For` posé pour simuler Internet) : critères
  ci-dessus ; nettoyage systématique (mode désactivé après chaque test : la base H2 est partagée entre contextes).
- **Isolation utilisateur** : le statut admin ne liste que les appareils et notes du compte appelant.

## Impacts
- **Table** : `private_mode_settings` (migration `289-02-private-mode-settings.xml`, nouvelle table → compatible
  rollout ; l'ancienne version l'ignore).
- **Endpoints** : `GET /private-gate/check`, `GET /private-mode`, `GET|POST /admin/private-mode[/activate|/deactivate]`.
- **Composants** : `PrivateGateFilter`, `PrivateGateExemptions`, `NeutralizingResponse`, `NeutralNotFound`,
  `PrivateModeService`, `PrivateModeProperties`, contrôleurs ; `SecurityConfig` (+1 `permitAll`) ;
  `application.yml`.

## Préoccupations transversales
- [x] **Auth / Principal** — le filtre précède toutes les chaînes ; il ne lit ni ne pose de `SecurityContext`.
  Chaînes vérifiées une à une (cadrage §9) : `RelaySecurityConfig` (`/internal/**`, exempté),
  `RunnerSecurityConfig` (`/runner/**`, exempté), `AuthorizationServerConfig` (token/jwks/revoke/introspect/
  register exemptés ; authorize/consentement sous badge), `ProtectedResourceMetadataConfig` (exempté),
  `McpResourceServerConfig` (`/mcp`, exempté), `SecurityConfig` principale (tout le reste sous badge ; +
  `permitAll` du check). JWT, portées compagnon/vocale : inchangés.
- [x] **Contexte tenant** — statut admin filtré par le compte appelant ; l'état du mode est global (D1).
- [ ] Plans / limites — non concerné.
- [x] **Navigation / routing** — côté API seulement : callback Google, callback agenda, retour Stripe, consentement
  MCP, liens d'e-mail (`/auth/**`) restent sous badge (navigation de premier niveau → `SameSite=Lax`) ; pages
  partagées `/p/**` sous badge (décision D5). Le statique est traité en SF-289-04.

## Hors périmètre
Lien d'ajout / secours (SF-289-03), nginx (SF-289-04), écrans (SF-289-05).
