# Mini-spec — F-283 / SF-283-03 Bouton « Teams » du sujet : les messages nouveaux de la conversation ouverte

## Identifiant
`F-283 / SF-283-03`

## Feature parente
`F-283` — Envoyer la conversation Teams ouverte au sujet (accessibilité Windows)

## Statut
`in-review`

## Date de création
2026-12-06

## Branche Git
`feat/SF-283-03-bouton-teams-du-sujet`

---

## Objectif
Un bouton « Teams » près de la zone de saisie du sujet lit la conversation Teams ouverte sur le poste du sujet et
insère dans le message un bloc « Conversation X — N messages » ne portant **que les messages nouveaux** depuis le
dernier envoi vers ce sujet, avec une capture de la fenêtre quand un message contient une image.

## Comportement attendu

### Cas nominal
1. À l'ouverture d'un sujet rattaché à un poste, l'écran lit `GET /api/workspaces/{id}/teams-uia`
   (`{state, message}`, `state` ∈ `READY`, `OFFLINE`, `UPDATE_RUNNER`, `NOT_WINDOWS`, `NO_HOST`). Le bouton
   **Teams** (icône `forum`, à côté du trombone, mobile compris) est montré sauf `NOT_WINDOWS` / `NO_HOST`.
2. Clic ⇒ `POST /api/workspaces/{id}/teams-uia/collect` : la gateway lit la conversation (SF-283-02, origine
   « sujet »), écarte les messages dont l'identifiant a déjà été envoyé **à ce sujet pour cette conversation**
   (table `teams_uia_sent_messages`, filtre `user_id` + `workspace_id` + clé de conversation = titre normalisé),
   retient les nouveaux comme envoyés, et rend `{title, newCount, totalCount, block, deposits[], imageNotice}`.
3. `block` (texte exact, ordre d'affichage) :
   ```
   Conversation Teams « David Martin » — 2 nouveaux messages
   — David Martin, 02/12 10:39 :
   Salut, le ticket ER1J-588480 bloque.
   Liens : https://…            (seulement les liens absents du texte)
   — Moi, 02/12 10:41 :
   Je regarde.
   ```
4. Si au moins un message nouveau a une image : capture de la fenêtre Teams (`uia_teams_capture`) déposée dans le
   sujet par le dépôt existant (F-115, `.atelier/entrees/teams-….jpg`, `atelier_deposited_files`) ; l'écran la
   traite comme un fichier joint (marqueur `[Image #N = chemin]` + puce), exactement comme un dépôt du trombone.
5. L'écran insère le bloc (puis les marqueurs) au curseur ; l'utilisateur relit et envoie. Pendant un tour, l'envoi
   est une précision : F-282 rattache la capture à la même réponse et l'agent traite une **suite**.
6. Aucun message nouveau ⇒ snackbar « Aucun nouveau message dans « X » » avec l'action **Tout insérer**
   (`?all=true` : tous les messages visibles, sans filtre).

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Sujet d'un autre compte / inconnu | Introuvable | 404 |
| Sujet sans poste (hébergé) | `no_host` « Ce sujet n'est rattaché à aucun poste. » | 409 |
| Poste hors ligne / runner ancien / non Windows | message de SF-283-02 | 409 |
| Teams fermé, aucune conversation, délai | message du runner (« Teams n'est pas ouvert sur ce poste. »…) | 409 |
| Capture impossible (Teams réduit…) | le bloc part quand même ; `imageNotice` « Image non jointe : … » ajoutée au bloc | 200 |
| Deux clics simultanés | contrainte d'unicité : un message n'est retenu qu'une fois | 200 |

## Contraintes de validation
- Clé de conversation : titre en minuscules, espaces réduits, ≤ 300 caractères. Identifiant de message ≤ 200.
- Bloc ≤ 60 000 caractères (au-delà : les plus récents gardés, mention « (N messages plus anciens omis) »).
- Mémoire conservée 90 jours (purge quotidienne).

## Critères d'acceptation
- [ ] Deux lectures successives : la seconde ne rend que les messages apparus entre-temps.
- [ ] La mémoire est propre au sujet : le même message peut partir vers un autre sujet ; un autre compte n'y lit rien.
- [ ] Un message avec image ⇒ capture déposée et rendue en `deposits` ; échec de capture ⇒ bloc + `imageNotice`.
- [ ] `all=true` rend tous les messages visibles.
- [ ] Le bouton insère le bloc au curseur et les marqueurs des captures ; erreurs en snackbar.
- [ ] Charte : `mat-icon-button`, tooltip, MatSnackBar.

## Plan de test
- `TeamsUiaCollectServiceTest` (Mockito) : filtre des nouveaux, `all`, mémoire enregistrée, image ⇒ dépôt, capture
  en échec ⇒ notice, sujet sans poste, bloc (format, liens, borne).
- `TeamsUiaCollectApiIntegrationTest` (MockMvc + H2) : état par sujet, collecte d'un sujet hors ligne ⇒ 409 lisible,
  **isolation** (autre compte ⇒ 404), migration appliquée, mémoire filtrée `user_id`/`workspace_id`.
- Front : spec du terminal (bouton visible/masqué, émission), spec de l'Atelier (bloc inséré, dépôts, « Tout insérer »).

## Impact
- Table **`teams_uia_sent_messages`** (migration `283-03-teams-uia-sent-messages.xml`).
- Gateway : `TeamsUiaCollectService`, `TeamsUiaBlockFormatter`, `TeamsUiaSentMessage(+Repository)`,
  `WorkspaceTeamsUiaController` (`GET /api/workspaces/{id}/teams-uia`, `POST /api/workspaces/{id}/teams-uia/collect`).
  Réutilise `TeamsUiaService` (SF-283-02) et `WorkspaceDepositService` (F-115).
- Front : `TeamsUiaService` (2 méthodes), `AtelierTerminalComponent` (bouton, entrées/sortie), `AtelierComponent`
  (état, collecte, insertion).
- Préoccupation transversale **Contexte tenant** : sujet par `WorkspaceService.requireOwned`, poste par
  `RunnerHostService.requireOwned` (via `TeamsUiaService`), mémoire par `user_id` + `workspace_id`. Pas de route front.

## Hors scope
- Raccourci clavier du poste (SF-283-04), outil de l'agent (SF-283-05), envoi automatique sans relecture.
