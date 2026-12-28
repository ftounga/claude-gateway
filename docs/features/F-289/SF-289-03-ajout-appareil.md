# Mini-spec — F-289 / SF-289-03 Ajouter un appareil : lien à usage unique, QR code, secours (backend)

## Identifiant
`F-289 / SF-289-03`

## Feature parente
`F-289` — Mode « appareils approuvés » (mode privé)

## Statut
`in-progress`

## Date de création
2026-12-08

## Branche Git
`feat/SF-289-03-ajout-appareil`

---

## Objectif
Depuis un appareil approuvé, le PO émet un lien (et son QR code) à usage unique valable 10 minutes qui, ouvert sur un
nouvel appareil — y compris le Chrome d'un poste client —, lui donne son badge ; le code de secours fait de même.

## Comportement attendu

### Cas nominal
- **`POST /api/devices/enrollment-links`** (JWT) → `{url, expiresAt, qrSvg}` : jeton de 32 octets aléatoires
  (base64url) dans l'URL `…/api/devices/enroll/<jeton>`, empreinte SHA-256 en base (`device_enrollment_links`),
  échéance = maintenant + 10 min, QR code SVG de l'URL (ZXing, correction M, un seul `<path>`).
- **`GET /api/devices/enroll/<jeton>`** (sans session) : jeton connu, jamais utilisé, non expiré → page minimale
  « Approuver cet appareil » (aucun nom, aucune marque, aucune méta d'aperçu, aucun script ; `Cache-Control:
  no-store`, `Referrer-Policy: strict-origin` depuis SF-289-06, `X-Robots-Tag: noindex`) avec l'heure d'échéance. **Ne consomme rien.**
- **`POST /api/devices/enroll/<jeton>`** (le bouton de la page) : consommation **atomique** (une seule requête
  gagne) → badge posé pour le **compte émetteur** (origine `LINK`) → `303 Location: /`.
- **`GET|POST /api/devices/recover/<code>`** : idem avec le code de secours en vigueur (mode actif) ; le badge est
  rattaché au compte qui a **activé** le mode (origine `RECOVERY`). Le code reste valable jusqu'à la prochaine
  activation ; tirets, espaces et casse ignorés.
- Ces deux familles sont exemptées de la garde (SF-289-02, catégorie `BADGE_ISSUING`) et `permitAll` dans la chaîne
  principale : c'est le jeton du chemin qui autorise.
- Purge quotidienne des liens expirés depuis plus d'un jour ; purge à la suppression du compte.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Émettre un lien sans session | refusé | 401 |
| Jeton inconnu, expiré ou déjà utilisé (GET ou POST) | 404 neutre | 404 |
| Deuxième POST du même jeton | 404 neutre, aucun second badge | 404 |
| Code de secours faux, ou mode désactivé | 404 neutre | 404 |

## Critères d'acceptation
- [ ] Le lien émis contient `/api/devices/enroll/`, expire 10 min après l'émission, le QR est un SVG ; le jeton en
      clair n'est pas en base.
- [ ] Mode actif, appareil sans badge : le GET rend la page (200, `text/html`), sans « NG Portal », « Claude »,
      « passerelle », `og:` ni `<script` ; deux GET ne consomment rien.
- [ ] Le POST rend 303 vers `/` avec le cookie de badge ; l'appareil appartient au compte émetteur (isolation : un
      lien de bob donne un appareil de bob) ; ce badge ouvre ensuite l'application.
- [ ] Rejouer le POST, ou un lien expiré, ou un jeton inconnu → 404 neutre.
- [ ] Code de secours : bon code → page puis badge (origine `RECOVERY`, compte activateur) ; faux code ou mode
      désactivé → 404 neutre.

## Contraintes de validation
| Élément | Contrainte |
|---|---|
| Jeton | ≤ 64 caractères ; sinon 404 neutre sans lecture en base |
| Durée du lien | 10 minutes |

## Plan de test
- **Unitaires** : `QrSvgTest` (SVG bien formé, carré, sans script) ; `ApprovalPageTest` (aucun mot interdit,
  formulaire POST, heure de Paris).
- **Intégration** : `DeviceEnrollmentIntegrationTest` (MockMvc, mode actif, `X-Forwarded-For`) : critères ci-dessus.
- **Isolation utilisateur** : lien émis par bob → appareil de bob, absent de la liste d'alice.

## Impacts
- **Table** : `device_enrollment_links` (migration `289-03`, nouvelle table → compatible rollout).
- **Endpoints** : `POST /devices/enrollment-links`, `GET|POST /devices/enroll/{jeton}`, `GET|POST /devices/recover/{code}`.
- **Composants** : `DeviceEnrollmentService`, `DeviceEnrollmentController`, `ApprovalPage`, `QrSvg`,
  `PrivateModeService.recoveryOwner()`, `PrivateModeAccountPurger`, `SecurityConfig` (+1 `permitAll`),
  `backend/pom.xml` (+ `com.google.zxing:core:3.5.3`, Apache-2.0, sans transitive).

## Préoccupations transversales
- [x] **Auth / Principal** — deux routes sans session (`permitAll`) qui ne posent aucun `SecurityContext` et
  n'authentifient personne : elles délivrent un badge, pas une session (l'utilisateur se connecte ensuite
  normalement). Composants vérifiés : `SecurityConfig`, `PrivateGateExemptions` (`BADGE_ISSUING`), `JwtAuthenticationFilter`
  (inchangé).
- [x] **Contexte tenant** — l'appareil est rattaché au compte émetteur du lien (ou activateur du mode) ; jamais au
  compte d'un autre.
- [ ] Plans / limites — non concerné.
- [x] **Navigation / routing** — le POST renvoie à `/` (303) : la coquille Angular se charge avec le badge neuf.

## Hors périmètre
L'écran qui émet le lien et affiche le QR (SF-289-05).
