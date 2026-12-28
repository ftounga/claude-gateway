# Mini-spec — [F-289 / SF-289-06] Le bouton « Approuver cet appareil » marche dans un vrai navigateur

- **Feature parente** : F-289 — Mode « appareils approuvés »
- **Créée le** : 2026-12-28 — **Branche** : `fix/SF-289-06-approbation-navigateur` (correctif)

## Objectif

Ajouter un appareil par lien, QR code ou code de secours aboutit depuis un vrai navigateur.

## Constat

Le 28/12, le téléphone du PO a affiché la page d'approbation (200), puis quatre appuis sur le bouton ont rendu la
404 neutre. La page portait `Referrer-Policy: no-referrer` : le navigateur envoie alors `Origin: null` avec le
formulaire, le filtre CORS répond 403 « Invalid CORS request », et la garde le remplace par la 404. Rejoué en
production avec un jeton factice : `Origin: null` → 403 CORS ; origine du portail → la requête atteint le contrôleur.
Les tests d'origine n'envoyaient pas d'en-tête `Origin`.

## Comportement

- La page porte `strict-origin` (en-tête et méta) : `Origin` vaut l'adresse du portail ; le `Referer` ne porte que
  l'origine, donc jamais le jeton ni le code.
- **Erreurs** : origine étrangère ou `null` → 404 neutre, lien **non consommé** ; lien expiré ou déjà utilisé →
  404 neutre (inchangé).

## Critères d'acceptation

- [x] Lien et code de secours : page puis POST avec l'origine du portail → 303 et badge posé.
- [x] Origine étrangère ou `null` → 404 neutre, le lien reste utilisable ensuite.
- [x] Aucune page d'approbation ne porte `no-referrer`.

## Plan de test

- Intégration : les deux tests `SF-289-06` de `DeviceEnrollmentIntegrationTest`, et les tests existants du paquet.
- Navigateur : Chrome réel, valeur de `Origin` envoyée par un formulaire sous chaque politique.
- Isolation : inchangée, le badge va au compte émetteur (test existant).

## Impacts

- Endpoints : `GET /api/devices/enroll/*` et `GET /api/devices/recover/*` (en-tête seulement). Aucune table, aucun champ.
- Préoccupations transversales : Auth — composants vérifiés : `DeviceEnrollmentController`, `ApprovalPage`,
  `PrivateGateFilter`, `WebConfig` (CORS), tous inchangés sauf les deux premiers.

## Hors périmètre

Assouplir la règle CORS ; les pages partagées (`PageContentPolicy`), qui gardent `no-referrer`.
