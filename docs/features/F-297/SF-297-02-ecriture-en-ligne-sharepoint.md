# Mini-spec — F-297 / SF-297-02 — Écrire cellule par cellule dans un classeur SharePoint/OneDrive co-édité

## Identifiant
`F-297 / SF-297-02` — feature parente `F-297`

## Statut
`blocked` — **en attente d'accès SharePoint en écriture** (aucun code tant que l'accès n'existe pas)

## Date de création
2026-12-11

---

## Objectif
Quand le classeur Groupe vit sur SharePoint/OneDrive et que d'autres l'ont ouvert, écrire **en ligne**, cellule
par cellule, sans télécharger ni redéposer le fichier (ce qui écraserait les saisies concurrentes).

## Pourquoi pas SF-297-01 ici
SF-297-01 modifie un **fichier** : sur un document co-édité, redéposer le fichier entier écrase les saisies
faites entre la lecture et l'écriture, et casse la co-édition. Le modèle juste est l'**API Excel de Microsoft
Graph**, qui écrit dans la session de classeur ouverte.

## Le modèle visé (API Excel de Microsoft Graph)
- Trouver l'élément : `GET /sites/{site-id}/drive/root:/{chemin}` ou `GET /me/drive/root:/{chemin}` → `driveItem.id`.
- Ouvrir une session persistante : `POST /drives/{drive-id}/items/{item-id}/workbook/createSession`
  `{"persistChanges": true}` → en-tête `workbook-session-id` sur les appels suivants ; `closeSession` à la fin.
- Lire : `GET …/workbook/worksheets/{nom}/range(address='A1:H40')` (`values`, `formulas`, `numberFormat`) ;
  trouver une ligne : lecture de la colonne libellé puis recherche côté gateway.
- Écrire une plage : `PATCH …/workbook/worksheets/{nom}/range(address='B12:D12')` `{"values": [[…]]}`.
- Ajouter à un tableau : `POST …/workbook/tables/{nom}/rows` `{"values": [[…]]}` — Excel étend le tableau,
  ses validations et ses colonnes calculées.
- Diff : lire la plage avant, écrire, relire après — même format de diff que SF-297-01.
- Limites : 429 / 503 (`Retry-After`), sessions expirant après ~5 min d'inactivité, fichiers > 100 Mo et
  classeurs chiffrés (étiquette avec chiffrement) non pris en charge par l'API.

## Ce qu'il faut pour démarrer (pré-requis, côté client EDENRED)
1. **Une application Entra ID** (inscription d'app) autorisée par l'admin du tenant EDENRED, OU l'usage d'une
   app déjà consentie ; flux **délégué** (l'utilisateur agit en son nom, ses droits SharePoint s'appliquent).
2. **Permissions Graph déléguées** : `Files.ReadWrite` (ses fichiers OneDrive et ceux partagés) ; pour un site
   d'équipe : `Sites.ReadWrite.All`, ou mieux **`Sites.Selected`** (accès limité au seul site du classeur Groupe,
   accordé par l'admin) ; `offline_access` pour le jeton de rafraîchissement.
3. **Consentement administrateur** du tenant (les permissions `Sites.*` l'exigent).
4. Le stockage du jeton côté gateway (chiffré, par utilisateur, comme les autres connecteurs) ou un appel
   depuis le poste (runner) avec le jeton de la session Microsoft de l'utilisateur, si la DSI refuse une app
   tierce — à trancher avec la DSI EDENRED.

Aujourd'hui le poste EDENRED n'a **aucun** accès SharePoint en écriture par API : rien de ce qui précède n'est
en place. **Aucun code n'est écrit tant que ce n'est pas le cas.**

## Critères d'acceptation (à valider au démarrage)
- [ ] CA1 Sur un classeur SharePoint ouvert par un autre utilisateur, `set_cells` écrit sans écraser ses saisies.
- [ ] CA2 L'ajout à un tableau passe par `tables/{nom}/rows` (validations et colonnes calculées étendues par Excel).
- [ ] CA3 Diff avant/après identique au format de SF-297-01.
- [ ] CA4 Jeton absent, expiré, permission refusée, 429 : erreurs nommées, jamais un faux succès.
- [ ] CA5 Isolation : un utilisateur n'écrit qu'avec ses propres droits SharePoint (flux délégué).

## Plan de test (à valider au démarrage)
- Unitaires : client Graph simulé (session, PATCH range, POST rows, 429 + Retry-After, 401/403).
- Intégration : un tenant de test avec un classeur partagé, deux sessions concurrentes.
- Isolation : le jeton d'un utilisateur n'est jamais utilisé pour un autre.

## Hors périmètre
- Le flux de consentement lui-même côté EDENRED (décision DSI).
- Les classeurs chiffrés par étiquette (non lisibles par l'API Excel).
