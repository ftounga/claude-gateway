# Mini-spec — F-289 / SF-289-05 Pré-badgeage silencieux et écran « Appareils approuvés »

## Identifiant
`F-289 / SF-289-05`

## Feature parente
`F-289` — Mode « appareils approuvés » (mode privé)

## Statut
`in-progress`

## Date de création
2026-12-08

## Branche Git
`feat/SF-289-05-ecran-appareils`

---

## Objectif
Chaque navigateur connecté reçoit son badge sans geste du PO, et le PO voit, ajoute, retire ses appareils et
active/désactive le mode privé en sachant d'avance qui serait coupé.

## Comportement attendu

### Cas nominal
- **Pré-badgeage** (`DeviceBadgeService`, branché par `provideAppInitializer`) : dès qu'un jeton existe (chargement,
  connexion, session livrée par le pont du compagnon), `POST /api/devices/badge` avec `Authorization: Bearer`, une
  fois par jeton. Client HTTP **sans intercepteurs** : un refus n'envoie pas vers `/login`. Échec → silence, nouvel
  essai au jeton suivant.
- **Paramètres › Appareils approuvés** (carte de la page Paramètres, déjà sous `authGuard`) :
  - état du mode (actif / désactivé / coupé depuis le cluster) ;
  - liste : nom, « cet appareil », date d'ajout, origine, dernière visite ; **Renommer** (dialogue, 1–60 car.) ;
    **Retirer** (confirmation `MatDialog`, message adapté à l'état du mode et à l'appareil courant) ;
  - **Ajouter un appareil** : lien 10 min à usage unique + QR code (SVG du backend affiché en `<img>` data-URL, donc
    inerte) + « Copier le lien ».
- **Bloc Mode privé (ADMIN seulement)** :
  - désactivé : avertissement listant les appareils **vus sans badge** (14 j) « ils seraient coupés », ou
    confirmation explicite qu'il n'y en a aucun ; nombre d'appareils badgés ; **Activer** (confirmation) ;
  - après activation : **code de secours affiché une seule fois** + lien, « Copier », « Je l'ai noté » (efface) ;
  - actif : date d'activation, **Désactiver** (confirmation).
- `docs/ops/mode-prive.md` : guide d'activation pas à pas, pré-badgeage, ajout/retrait, secours, coupure d'urgence
  `APP_PRIVATE_MODE_FORCE_OFF`, exemptions, limites.

### Cas d'erreur
| Situation | Comportement attendu |
|---|---|
| Pas de session (visiteur anonyme) | Aucun appel `POST /api/devices/badge` |
| Badge refusé (jeton périmé, réseau) | Silence, aucune redirection ; retenté au prochain jeton |
| Création de lien / renommage / retrait / activation en échec | Snackbar, état inchangé |
| Mode coupé depuis le cluster | Mention explicite, bouton Activer désactivé |

## Critères d'acceptation
- [ ] Sans session : aucun appel de badge (test).
- [ ] Avec session : un appel, porteur du jeton ; nouveau jeton → nouvel appel ; refus → pas de `/login`.
- [ ] La liste montre nom, « cet appareil », origine, dernière visite.
- [ ] Retirer passe par `MatDialog` ; annuler ne retire rien.
- [ ] Ajouter affiche lien + QR.
- [ ] Non-ADMIN : pas de bloc Mode privé, pas d'appel `/api/admin/private-mode`.
- [ ] ADMIN : avertissement des appareils vus sans badge ; code de secours affiché une fois puis effaçable ;
      désactivation proposée en mode actif.
- [ ] Couleurs/espacements uniquement via les jetons `--cg-*` du design system ; aucun `window.confirm`.

## Plan de test
- **Unitaires** : `device-badge.service.spec.ts` (4), `approved-devices-settings.component.spec.ts` (9),
  `settings.component.spec.ts` (inchangé, carte bouchonnée).
- **Intégration** : contrats backend couverts par SF-289-01/02/03 (`DeviceApiIntegrationTest`,
  `PrivateGateIntegrationTest`, `DeviceEnrollmentIntegrationTest`).
- **Isolation utilisateur** : côté backend (SF-289-01/03) ; l'écran n'affiche que la réponse de `/api/devices`.

## Impacts
- **Composants** : `app.config.ts`, `core/services/device-badge.service.ts`, `core/services/approved-devices.service.ts`,
  `core/models/approved-devices.models.ts`, `settings/approved-devices/*`, `settings/settings.component.*`.
- **Endpoints consommés** : `POST /devices/badge`, `GET|PATCH|DELETE /devices…`, `POST /devices/enrollment-links`,
  `GET /private-mode`, `GET /admin/private-mode`, `POST /admin/private-mode/activate|deactivate`.

## Préoccupations transversales
- [x] **Auth / Principal** — le pré-badgeage lit `AuthService.token()` (localStorage ou pont du compagnon) ; il ne
  modifie ni la session ni l'intercepteur. Composants vérifiés : `auth.interceptor.ts` (contourné volontairement pour
  cet appel), `AuthService` (connexion locale, OAuth Google via `storeToken`, compagnon via `adoptCompanionSession`
  — les trois passent par le signal du jeton, donc déclenchent le badge), `JarvisCompanionScope` (route ajoutée en
  SF-289-01).
- [ ] Contexte tenant — non concerné (le backend résout `user_id` depuis la session).
- [ ] Plans / limites — non concerné.
- [x] **Navigation / routing** — aucune route ajoutée : l'écran est une carte de `/settings` (déjà sous `authGuard`).
  Le lien d'ajout et le lien de secours pointent sur `/api/devices/…` (servis par le backend, hors routeur Angular).

## Décision prise en cours de dev
Écran en **carte de la page Paramètres** plutôt qu'en route dédiée `/settings/appareils` : même garde, aucune
nouvelle route ni entrée de menu à maintenir, cohérent avec « Voile discret » et « Notifications ».

## Hors périmètre
Backend (SF-289-01→03), garde nginx (SF-289-04).
