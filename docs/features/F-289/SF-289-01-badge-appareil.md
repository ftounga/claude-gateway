# Mini-spec — F-289 / SF-289-01 Badge d'appareil et pré-badgeage (backend)

## Identifiant
`F-289 / SF-289-01`

## Feature parente
`F-289` — Mode « appareils approuvés » (mode privé)

## Statut
`in-progress`

## Date de création
2026-12-08

## Branche Git
`feat/SF-289-01-badge-appareil`

---

## Objectif
Chaque navigateur où le PO a une session reçoit, sans aucun geste, un badge d'appareil (cookie opaque vérifié en
base) qu'il peut lister, renommer et retirer — fondation du mode privé, livrée mode désactivé.

## Comportement attendu

### Cas nominal
- **`POST /api/devices/badge`** (JWT requis) — le pré-badgeage :
  - cookie `__Host-cg_d` présent, valide (non révoqué) et du **même compte** → l'appareil est reconduit :
    dernière visite = maintenant, cookie reposé (Max-Age 1 an) ; réponse `200 {"deviceId", "created": false}` ;
  - sinon (absent, inconnu, révoqué, d'un autre compte) → nouvel appareil `approved_devices` (empreinte SHA-256
    du badge, libellé déduit du User-Agent, origine `PREBADGE`), cookie posé ; `200 {"deviceId","created":true}` ;
  - les « appareils vus sans badge » du même compte et du même User-Agent sont effacés.
- Cookie : `__Host-cg_d=<32 octets aléatoires base64url>; Path=/; Max-Age=31536000; Secure; HttpOnly; SameSite=Lax`.
- **`GET /api/devices`** — les appareils **non retirés** du compte : id, libellé, appareil/navigateur, origine,
  ajouté le, dernière visite, `current` (vrai pour l'appareil qui porte le badge de la requête). Tri : dernière
  visite décroissante.
- **`PATCH /api/devices/{id}`** `{"label"}` — renommer (1 à 60 caractères, espaces rognés).
- **`DELETE /api/devices/{id}`** — retirer : `revoked_at` = maintenant (le badge ne vaut plus rien) ; 204.
- **Appareils vus sans badge** : un intercepteur MVC note, pour toute requête **authentifiée par un JWT de
  compte** (pas compagnon, pas ticket vocal) sans badge valide, (compte, empreinte du User-Agent, User-Agent,
  dernière vue) dans `unbadged_sightings` — au plus une écriture par minute par couple (cache mémoire). Ne
  touche pas `POST /devices/badge` lui-même. Lignes de plus de 30 jours purgées (tâche quotidienne).
- Service lisible par les SF suivantes : `resolveValid(request)` (appareil valide porté par la requête),
  `issue(userId, request, response, origin)`, `touch(device)` (dernière visite, au plus toutes les 5 min),
  `recentSightings(userId, since)`.
- **Compagnon Android** : `POST /devices/badge` ajouté à la liste fermée `JarvisCompanionScope` (la WebView a
  son propre pot de cookies).
- **Suppression du compte** : appareils et notes purgés (`AccountDataPurger` + FK `ON DELETE CASCADE`).

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| `POST /devices/badge` sans JWT (visiteur anonyme) | Aucun cookie posé, aucun appareil créé | 401 |
| Ticket de session vocale `jarvis-voice` | Refusé par la portée vocale | 403 |
| `DELETE`/`PATCH` sur l'appareil d'un autre compte | Indistinguable d'un id inconnu | 404 |
| `PATCH` libellé vide ou > 60 | `{"error":"invalid_label"}` | 400 |
| Badge révoqué présenté à `POST /devices/badge` | Nouvel appareil créé (l'ancien reste retiré) | 200 |

## Critères d'acceptation
- [ ] Une session valide sans cookie reçoit un `Set-Cookie` `__Host-cg_d` avec `HttpOnly`, `Secure`,
      `SameSite=Lax`, `Path=/`, `Max-Age=31536000`, et une ligne `approved_devices` dont `badge_hash` = SHA-256 du
      cookie (le clair n'est jamais stocké).
- [ ] Un second appel avec le cookie ne crée pas d'appareil et met à jour la dernière visite.
- [ ] Un visiteur anonyme ne reçoit ni cookie ni appareil (401).
- [ ] `GET /devices` ne rend que les appareils du compte appelant ; `current` est vrai pour celui de la requête.
- [ ] Retirer l'appareil d'un autre compte → 404 et l'appareil reste valide ; retirer le sien → `resolveValid`
      ne le reconnaît plus.
- [ ] Une requête authentifiée sans badge crée une note « vu sans badge » ; le badgeage du même User-Agent l'efface.
- [ ] La suppression du compte efface ses appareils et ses notes.

## Contraintes de validation
| Champ | Contrainte |
|---|---|
| `label` | 1–60 caractères après rognage |
| User-Agent stocké | tronqué à 400 caractères |
| Badge | 32 octets aléatoires `SecureRandom`, base64url sans remplissage |

## Plan de test
- **Unitaires** : `DeviceLabelsTest` (libellé depuis User-Agent : Chrome/Edge/Firefox/Safari, Windows/macOS/
  Linux/Android/iPhone, WebView du compagnon, PWA inconnue → « Navigateur ») ; `DeviceBadgeServiceTest`
  (empreinte, reconduction, badge d'un autre compte, révoqué).
- **Intégration** (`DeviceApiIntegrationTest`, MockMvc) : cookie et attributs ; anonyme 401 sans cookie ;
  reconduction ; liste/`current` ; isolation alice/bob (liste, retrait, renommage) ; retrait ; note « vu sans
  badge » puis effacement ; purge de compte.
- **Isolation utilisateur** : alice ne voit, ne renomme ni ne retire les appareils de bob.

## Impacts
- **Tables** : `approved_devices`, `unbadged_sightings` (migration `289-01-approved-devices.xml`, nouvelles
  tables seulement → compatible rollout).
- **Endpoints** : `POST /devices/badge`, `GET /devices`, `PATCH /devices/{id}`, `DELETE /devices/{id}`.
- **Composants** : paquet `fr.claudegateway.privatemode` (noyau `backend/`), `WebConfig` (intercepteur),
  `JarvisCompanionScope` (`backend-jarvis/`).

## Préoccupations transversales
- [x] **Auth / Principal** — aucun changement du JWT ni des chaînes ; la nouvelle route est sous la chaîne
  principale (`authenticated()`). Composants vérifiés : `SecurityConfig`, `JwtAuthenticationFilter` (portées
  `jarvis-compagnon` → +1 route ; `jarvis-voice` → refusée), `RunnerSecurityConfig` (non concerné).
- [x] **Contexte tenant** — `CurrentUser.requireId()` sur toutes les routes ; requêtes filtrées `user_id`.
- [ ] Plans / limites — non concerné.
- [ ] Navigation / routing — non concerné (SF-289-04/05).

## Hors périmètre
La garde et le mode (SF-289-02), le lien d'ajout et le secours (SF-289-03), nginx (SF-289-04), l'écran et l'appel
au chargement (SF-289-05).
