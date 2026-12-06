# Mini-spec — F-285 / SF-285-01 Aperçu Teams structuré, consommé à l'envoi, garde-fou du mauvais sujet

## Identifiant
`F-285 / SF-285-01`

## Feature parente
`F-285` — Voir et valider ce qui part de Teams (cadrage `CADRAGE-F-285-voir-et-valider-ce-qui-part-de-teams.md`)

## Statut
`done`

## Date de création
2026-12-06

## Branche Git
`feat/SF-285-01-apercu-teams-backend`

---

## Objectif
La lecture Teams du sujet rend un **aperçu structuré** (une « collecte ») sans rien consommer ; c'est l'**envoi du
message** qui consomme les messages et rattache la collecte au message pour son rendu en carte (D2, D3, D4).

## Comportement attendu

### Cas nominal
1. `POST /api/workspaces/{id}/teams-uia/collect[?all=true]` lit la conversation (SF-283-02) et enregistre une
   **collecte** `PREVIEW` (table `teams_uia_collections`, `user_id` + `workspace_id`) : tous les messages visibles,
   chacun marqué `fresh` (pas encore envoyé à ce sujet), la sélection (les nouveaux, ou tous si `all`), le bloc
   (texte **identique** à F-283 : `TeamsUiaBlockFormatter`), la capture déposée si un message sélectionné a une
   image. **Aucune ligne n'est écrite dans `teams_uia_sent_messages`.**
2. Réponse (champs F-283 conservés, champs ajoutés) :
   `{id, title, newCount, totalCount, block, deposits[], imageNotice, messages[], usualSubject, includeAll}` —
   `messages[]` = messages **sélectionnés** `{id, author, mine, timestamp, timestampIso, time, text, links[],
   hasImage}` ; `usualSubject` = `{id, name}` du sujet où cette conversation est partie **en dernier** s'il est
   **différent** du sujet courant (D3), sinon `null`. Rien de nouveau ⇒ `newCount = 0`, `block = null`,
   `messages = []`, la collecte existe quand même (l'écran propose « Tout inclure »).
3. `POST /api/workspaces/{id}/teams-uia/collections/{cid}/include-all` : la sélection devient tous les messages
   visibles (sans relire Teams ; capture prise si une image entre dans la sélection et qu'aucune ne l'est déjà).
4. `DELETE /api/workspaces/{id}/teams-uia/collections/{cid}` : collecte `CANCELLED` ; ses captures sont marquées
   consommées (elles ne repartent pas par la fenêtre F-115 au tour suivant). **Rien n'est consommé** côté Teams.
5. **Envoi** : `POST …/chat/stream`, `POST …/chat`, `POST …/chat/steer` acceptent `teamsCollectionId`. Le contrôleur
   **valide** la collecte (sujet + compte, `PREVIEW` ou `PENDING`), retient ses messages sélectionnés comme envoyés
   (`teams_uia_sent_messages`), la passe `SENT`, puis pose une **marque invisible** (`U+2064 id U+2064`) dans le texte
   transporté — même patron que la marque « suite » de SF-282-04 : elle traverse file de précisions, relais pair et
   tour de suite, et elle est **retirée avant toute persistance, tout envoi au modèle et toute publication**
   (`ComplementFollowUp.withoutMark`). Au moment où le message (ou la précision) est enregistré, l'identifiant est
   posé sur `atelier_messages.teams_collection_id`.
6. `GET /api/workspaces/{id}/chat` rend, pour un tel message, `teams` =
   `{id, title, origin, newCount, includeAll, messages[], block, deposits[]}` (un lot, filtré `user_id` +
   `workspace_id`). L'écran remplace le bloc par une carte (SF-285-02) ; **l'agent reçoit le même texte qu'avant**.
7. Raccourci du poste (SF-283-04, inchangé pour l'utilisateur jusqu'à SF-285-03) : collecte, puis consommation et
   envoi de la même manière (marque posée ⇒ carte dans le fil).
8. `GET /api/workspaces/{id}/teams-uia` ajoute `hostName` (« Lecture de Teams sur *poste*… »).

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Sujet d'un autre compte | Introuvable | 404 |
| Collecte d'un autre compte / d'un autre sujet / inconnue (include-all, delete) | « Aperçu Teams introuvable. » | 404 |
| Collecte déjà envoyée ou annulée (include-all, delete) | « Cet aperçu a déjà été envoyé ou annulé. » | 409 |
| `teamsCollectionId` d'autrui, inconnu, déjà envoyé à l'envoi | référence **ignorée** : le message part, sans carte ni consommation | 200 |
| Poste hors ligne / Teams fermé / sujet sans poste | messages de F-283 inchangés | 409 |
| Deux envois concurrents de la même collecte | transition `PREVIEW→SENT` gardée : un seul consomme | 200 |
| Marque `U+2064` saisie par l'utilisateur | retirée avant transport (un texte ne se marque jamais lui-même) | — |

## Contraintes de validation
- Titre ≤ 500 caractères ; clé de conversation ≤ 300 ; id de message ≤ 200 ; bloc ≤ 60 000 (règle F-283).
- `messages_json` : au plus 200 messages (les plus récents).
- Statuts : `PREVIEW`, `PENDING` (raccourci, SF-285-03), `SENT`, `CANCELLED`. Origine : `SUJET`, `RACCOURCI`.
- Purge quotidienne : collectes non envoyées de plus de 7 jours. Les collectes `SENT` restent (carte du fil).

## Valeurs initiales
- `created_at` = maintenant ; `user_id` = utilisateur connecté (ou du jeton du poste) ; `status` = `PREVIEW`.

## Critères d'acceptation
- [x] Collecter puis annuler : une nouvelle collecte rend les mêmes messages comme nouveaux.
- [x] Collecter puis envoyer : la collecte suivante ne les rend plus ; le message enregistré porte la collecte.
- [x] Le texte envoyé au modèle et le contenu enregistré sont ceux de F-283 (bloc identique, sans marque).
- [x] Conversation envoyée en dernier dans le sujet B, lue depuis A ⇒ `usualSubject = B` ; depuis B ⇒ `null`.
- [x] Isolation : collecte, consommation, carte et sujet habituel filtrés `user_id` (+ `workspace_id`) ; référence
  d'autrui ignorée.
- [x] Le raccourci du poste continue d'envoyer (carte posée).

## Technique

### Endpoint(s)
- `POST /api/workspaces/{id}/teams-uia/collect` (réponse enrichie, ne consomme plus)
- `POST /api/workspaces/{id}/teams-uia/collections/{cid}/include-all` (nouveau)
- `DELETE /api/workspaces/{id}/teams-uia/collections/{cid}` (nouveau)
- `GET /api/workspaces/{id}/teams-uia` (+ `hostName`)
- `POST /api/workspaces/{id}/chat`, `/chat/stream`, `/chat/steer` (+ `teamsCollectionId`, optionnel)
- `GET /api/workspaces/{id}/chat` (+ `teams` par message, additif)

### Tables impactées
- **`teams_uia_collections`** (nouvelle) ; `atelier_messages` (+ `teams_collection_id`, nullable) ;
  `teams_uia_sent_messages` (+ index `user_id, conversation_key, sent_at` pour D3).

### Migration Liquibase
- [x] Oui — `285-01-teams-uia-collections.xml` (additive, rollback : table, colonne et index retirés)

## Plan de test

### Tests unitaires
- [x] `TeamsUiaCollectServiceTest` : collecte sans consommation, sélection nouveaux / tous, `include-all`, capture /
  échec de capture, sujet habituel (autre sujet / même sujet / sujet supprimé), `commit` (consomme, passe SENT,
  idempotence, référence d'autrui ignorée), `cancel` (captures consommées, déjà envoyée ⇒ refus), carte.
- [x] `TeamsCardRefTest` : marque posée / lue / retirée, marque saisie retirée, `withoutMark` la retire.
- [x] `TeamsUiaHotkeyServiceTest` : l'appui collecte, consomme et envoie avec la marque.

### Tests d'intégration
- [x] `TeamsUiaCollectApiIntegrationTest` (MockMvc + H2) : `include-all` / `DELETE` ⇒ 404 pour un autre compte et un
  autre sujet, 409 pour une collecte envoyée ; `commit` réel en base (sent messages, statut) ; sujet habituel
  cloisonné par compte ; carte rendue par l'historique du chat (`teams`) et absente pour un autre compte.

### Isolation workspace
- [x] Applicable — collecte d'autrui : 404 ; référence d'autrui à l'envoi : ignorée ; sujet habituel : jamais un sujet
  d'un autre compte.

## Préoccupations transversales
- **Contexte tenant** : coché. Composants qui résolvent compte/sujet : `TeamsUiaCollectService` (sujet par
  `WorkspaceService.requireOwned`, collecte par `findByIdAndUserIdAndWorkspaceId`), `TeamsUiaSentMessageRepository`
  (`user_id`), `AtelierChatController` (`currentUser.requireId()` → `commit`), `AtelierChatService` (persistance du
  message : l'id lu dans la marque n'est rendu en carte qu'au travers de `cardsFor(userId, workspaceId, …)`),
  `TeamsUiaHotkeyService` (compte et poste du jeton).
- Auth / Plans / Navigation : non concernés.

## Dépendances
### Subfeatures bloquantes
- SF-283-02/03/04/05/06 — done.
### Questions ouvertes impactées
- Aucune.

## Hors scope
- Composants d'écran (SF-285-02) ; carte en attente du raccourci, push, bulle Windows, réglage « sans confirmation »
  (SF-285-03).

## Notes et décisions
- **Marque invisible plutôt qu'un champ propagé** : le texte d'un envoi traverse cinq chemins (tour, précision,
  coalescence, pod pair, tour de suite). La marque « suite » (SF-282-04) a prouvé ce patron ; on le réutilise, et la
  marque est retirée par la même fonction (`withoutMark`) que tous ces chemins appellent déjà.
- **Consommation au contrôleur** (à la réception de l'envoi) : c'est l'instant de l'envoi ; le tour peut ensuite
  échouer pour une autre raison, comme un message tapé.
