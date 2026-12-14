# Mini-spec — F-302 / SF-302-01 Détecter les messages envoyés dans la capture Teams (gateway)

## Identifiant
`F-302 / SF-302-01`

## Feature parente
`F-302` — « Envoyé détecté » par la capture Teams 💬 (lecture seule)

## Statut
`in-review`

## Date de création
2026-12-14

## Branche Git
`feat/SF-302-01-envoye-detecte`

---

## Objectif
À chaque capture 💬 d'un sujet, la gateway rapproche les messages « Moi » des blocs ```` ```message ```` proposés
dans ce sujet, marque envoyés ceux qui correspondent (mécanisme F-211) et le dit à l'agent au tour suivant.

## Comportement attendu

### Cas nominal
1. `POST /api/workspaces/{id}/teams-uia/collect` (toutes portées, dont `unread`) lit Teams comme aujourd'hui.
2. Après la lecture : candidats = blocs `MESSAGE` des réponses `ASSISTANT` de ce sujet (200 derniers messages, 14
   jours), sans envoi actif ; messages Teams = ceux de la capture avec `mine=true`.
3. Score (`SentDetector`, pur) = Dice sur trigrammes de caractères des textes normalisés (minuscules, accents ôtés,
   Markdown ôté, ponctuation ⇒ espace, espaces réduits). Paires ignorées : texte normalisé < 20 caractères ; message
   Teams antérieur au bloc de plus de 5 min (heure du poste, Europe/Paris). Appariement glouton par score décroissant :
   un message Teams ↔ un bloc.
4. Score ≥ 0,75, destinataire compatible, envoi jamais annulé ⇒ `MessageBlockSendService.markDetected` : même effet
   que « Marquer envoyé » (attente liée « Demandée ») + `origin=DETECTED`, `detected_score`, `teams_message_id`,
   `detected_received` (« 2 message(s) de Monica (14:32, 14:40) » : messages des autres, postérieurs, même
   conversation).
5. 0,50 ≤ score < 0,75, ou destinataire « À : » sans aucun mot dans le titre de la conversation, ou envoi annulé ⇒
   **proposé** (rien n'est écrit).
6. La réponse de la collecte gagne `detection : { detected: [...], proposed: [...] }` (messageId, blockIndex, extrait,
   score en %, conversation, heure Teams) ; absente (`null`) quand il n'y a rien.
7. `noteFor` : les envois `DETECTED` récents vont sous un en-tête à part « Envoyés détectés dans la capture Teams » :
   `- « extrait … » (message, à X, conversation « T », Teams 14:05, 92 %) — attente key=… passée à « demandé » ;
   reçus depuis : …`. Les envois manuels gardent l'en-tête F-211.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| La détection lève une exception | journalisée en `warn`, collecte rendue sans `detection` | 200 |
| Aucun message « Moi » ou aucun bloc candidat | `detection = null`, rien écrit | 200 |
| Deux messages Teams proches du même bloc | le meilleur score gagne, l'autre peut servir un autre bloc | 200 |
| Envoi du bloc annulé par l'utilisateur (F-211) | jamais re-marqué : proposé seulement | 200 |
| Sujet d'autrui | 404 (inchangé, `requireOwned` avant tout) | 404 |

## Critères d'acceptation
- [ ] Un message « Moi » identique ou retouché (≥ 0,75) marque le bloc envoyé, origine `DETECTED`, attente liée passée
      « Demandée ».
- [ ] Entre 0,50 et 0,75 : proposé, rien écrit.
- [ ] Un bloc déjà marqué (actif) n'est ni re-marqué ni proposé ; un bloc annulé n'est jamais re-marqué.
- [ ] Les blocs ```` ```mail ```` ne sont jamais candidats.
- [ ] La note du tour suivant contient « Envoyés détectés » avec « reçus depuis ».
- [ ] Aucun appel au poste de plus ; une erreur de détection ne casse pas la capture.

## Périmètre

### Hors scope (explicite)
- L'écran (SF-302-02).
- Écrire `contacts-journal.tsv` (fichier du poste : l'agent le tient par son skill).
- Détection hors d'une capture (aucune lecture en arrière-plan).

## Contraintes de validation
| Champ | Obligatoire | Valeurs |
|---|---|---|
| `origin` | Oui (défaut `MANUAL`) | `MANUAL` \| `DETECTED` |
| `detected_score` | Non | 0..100 |
| `teams_message_id` | Non | ≤ 200 car. |
| `detected_received` | Non | ≤ 300 car. |

## Technique

### Endpoint(s)
| Méthode | URL | Auth | Rôle minimum |
|---|---|---|---|
| POST | `/api/workspaces/{id}/teams-uia/collect` (réponse enrichie) | Oui | accès Atelier |
| GET | `/api/workspaces/{id}/messages/sends` (réponse enrichie : `origin`, `detectedScore`) | Oui | accès Atelier |

### Tables impactées
`message_block_sends` : colonnes `origin` (varchar 16, non nul, défaut `MANUAL`), `detected_score` (int),
`teams_message_id` (varchar 200), `detected_received` (varchar 300).

### Migration Liquibase
- [x] `302-01-message-block-sends-detected.xml` — ajout de colonnes ; rollback = `dropColumn`.

### Classes
- `atelier/sends/SentDetector` (pur : normalisation, score, appariement).
- `atelier/sends/SentDetectionService` (candidats, seuils, marquage, vue).
- `MessageBlockSendService.markDetected`, `noteFor` (section détectée), `MessageBlockSend` (+4 champs).
- `TeamsUiaCollectService.collect / collectUnread` : branchement best-effort ; `CollectResult.detection`.

## Plan de test

### Tests unitaires
- [ ] `SentDetectorTest` : identique = 1 ; retouche légère ≥ 0,75 ; message différent < 0,5 ; Markdown et accents
      neutres ; texte court ignoré ; antériorité ; appariement un-à-un.
- [ ] `TeamsUiaCollectServiceTest` : la capture passe ses messages au détecteur ; rien reconnu ⇒ pas de champ ;
      erreur de détection ⇒ capture rendue.

### Tests d'intégration
- [ ] `SentDetectionIntegrationTest` (base de test) : reconnu ⇒ ligne `DETECTED`, identifiant Teams, « reçus depuis »,
      note « Envoyés détectés » ; mail jamais candidat ; seconde capture sans effet ; annulé ou destinataire absent du
      titre ⇒ proposé ; isolation entre comptes.

### Isolation workspace
- [ ] Le bloc d'un autre utilisateur (même texte) n'est jamais candidat (lecture sous `user_id` + `workspace_id`).

## Dépendances
- F-211 (Terminée), F-283/F-298/F-299 (Terminées).

## Préoccupations transversales
- Contexte tenant : **oui** — nouvelles lectures de `atelier_messages` et `message_block_sends` : composants impactés
  `SentDetectionService` (lecture `findTop200ByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqual…`, filtre
  `user_id`), `MessageBlockSendService.markDetected` (après `requireOwned`, déjà fait par `collect`). Test
  d'isolation ci-dessus.
- Auth : non. Plans / limites : non. Navigation : non.
