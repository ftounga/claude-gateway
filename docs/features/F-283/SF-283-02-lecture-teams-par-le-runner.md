# Mini-spec — F-283 / SF-283-02 Lire la conversation Teams ouverte (runner) + voyant « Teams lisible »

## Identifiant
`F-283 / SF-283-02`

## Feature parente
`F-283` — Envoyer la conversation Teams ouverte au sujet (accessibilité Windows)

## Statut
`in-review`

## Date de création
2026-12-06

## Branche Git
`feat/SF-283-02-lecture-teams-uia`

---

## Objectif
Le runner d'un poste Windows (ou WSL sur Windows) lit **à la demande, en lecture seule**, par UI Automation, la
conversation Teams ouverte et la rend structurée par identifiant de message ; la carte du poste montre si Teams
est lisible et propose « Tester ».

## Comportement attendu

### Cas nominal
1. **Runner** — capacité `teams-uia` annoncée dans la trame `ready` quand le volet Teams est permis (pas de
   `--no-teams`) **et** qu'un Windows PowerShell est joignable : `powershell.exe` de `%SystemRoot%` sous Windows ;
   sous WSL (`WSL_DISTRO_NAME` / `WSLInterop`), `powershell.exe` du `PATH` ou `/mnt/c/Windows/System32/…`.
   Un runner récent qui ne peut pas lire annonce `teams-uia-off` (poste non Windows) : la gateway distingue ainsi
   « poste non Windows » de « runner ancien » (aucune des deux).
2. Outil runner **`uia_teams_read`** (aucun paramètre) : lance `powershell.exe -NoProfile -NonInteractive
   -EncodedCommand <script embarqué>` ; le script parcourt l'arbre UI Automation de la fenêtre principale du
   processus `ms-teams` (ou `Teams`) — 20 000 nœuds, profondeur 80 au plus, second passage si l'arbre est maigre
   (WebView2) — et rend une ligne `CGUIA:<base64 JSON>` (type, nom, AutomationId, classe, profondeur, valeur des liens).
   Le **runner** (Java) structure : un message par groupe `message-body-<id>` (ordre d'affichage, doublons écartés),
   `author-<id>`, `timestamp-<id>` (texte brut + date ISO si lisible), `mine` = ancêtre de classe `fui-ChatMyMessage`
   (`fui-ChatMessage` ⇒ autre), texte = paragraphes `Text` du corps, liens = `Hyperlink` (valeur sinon nom),
   `hasImage` = un nœud `Image` ou nommé « image ». Titre = titre de la fenêtre sans « Microsoft Teams » ni la
   rubrique (« Conversation », « Chat »…). Rendu : `{title, windowTitle, nodes, durationMs, messages:[{id, author,
   mine, timestamp, timestampIso, text, links, hasImage}]}`.
3. Outil runner **`uia_teams_capture`** : capture JPEG de la fenêtre Teams (PrintWindow, repli copie d'écran du
   rectangle), largeur ≤ 1 600 px, ≤ 600 Kio (qualité dégressive) ⇒ `{mime, width, height, base64}`. Servira à
   SF-283-03 (messages avec image) ; livré ici parce que c'est le même script et la même capacité.
4. **Gateway** — `GET /api/runner-hosts/{hostId}/teams-uia` : `{state, message}` avec `state` ∈ `READY`,
   `OFFLINE`, `UPDATE_RUNNER`, `NOT_WINDOWS`, sans appeler le poste. `POST /api/runner-hosts/{hostId}/teams-uia/test` :
   lecture réelle ⇒ `{readable, title, messageCount, durationMs, message}` (jamais le texte des messages : le test
   ne transporte pas le contenu). Journal du poste (`runner_audit`, outil `uia_teams_read`).
   `TeamsUiaService.read(userId, hostId)` rend la conversation structurée (réutilisée par SF-283-03/04/05).
5. **Carte du poste** (`/postes`, postes non hébergés) : ligne « Teams lisible : oui / non / à vérifier » + raison +
   bouton **Tester** (résultat : « oui — Conversation X, N messages lus en 1,9 s » ou la raison).

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Poste d'un autre compte / inconnu | Introuvable | 404 |
| Poste hors ligne | `OFFLINE` « Poste hors ligne : allumez-le et lancez le runner. » ; test : `readable=false` | 200 |
| Runner sans `teams-uia` ni `teams-uia-off` | `UPDATE_RUNNER` « Mettez à jour le runner de ce poste… » | 200 |
| Runner `teams-uia-off` | `NOT_WINDOWS` « Ce poste n'est pas sous Windows : Teams ne peut pas y être lu. » | 200 |
| Teams fermé (aucune fenêtre `ms-teams`/`Teams`) | runner `teams_closed` « Teams n'est pas ouvert sur ce poste. » | 200 (test) / 409 (`read`) |
| Aucune conversation ouverte (0 `message-body-*`) | runner `no_conversation` « Ouvrez une conversation dans Teams… » | idem |
| PowerShell bloqué / script en échec / sortie illisible | runner `uia_failed` + fin de l'erreur PowerShell | idem |
| Délai dépassé (25 s runner, 35 s gateway) | `timeout` « Teams n'a pas répondu à temps. » | idem |

## Contraintes de validation
- Script : 20 000 nœuds, profondeur 80, noms coupés à 4 000 caractères ; ≤ 500 messages rendus ; texte d'un message
  ≤ 20 000 caractères. Capture ≤ 600 Kio (trame runner ≤ 1 Mio). Délai runner 25 s ; gateway 35 s.
- Aucune écriture dans Teams, aucun clic, aucun fichier écrit sur le poste ; rien en arrière-plan.

## Critères d'acceptation
- [ ] Sur un arbre simulé conforme au cadrage, `TeamsUiaTree` rend id, auteur, mine/autre, horodatage brut + ISO,
  texte multi-paragraphe exact, liens complets, `hasImage`, titre de conversation.
- [ ] `teams-uia` annoncé seulement si PowerShell Windows est joignable et Teams permis ; `teams-uia-off` sinon ;
  rien avec `--no-teams`.
- [ ] Teams fermé, conversation absente, délai, sortie illisible ⇒ code et message explicites.
- [ ] `GET …/teams-uia` rend `READY`/`OFFLINE`/`UPDATE_RUNNER`/`NOT_WINDOWS` sans appeler le runner.
- [ ] `POST …/teams-uia/test` lit, journalise, ne rend aucun texte de message.
- [ ] Un autre compte reçoit 404 sur les deux routes.
- [ ] La carte du poste affiche le voyant et « Tester » (charte : `--cg-*`, MatSnackBar, espacements 4 px).

## Plan de test
- Runner : `TeamsUiaTreeTest` (arbre simulé : reçu/envoyé, multi-paragraphe, lien, image, doublon, conversation
  vide, titre), `TeamsUiaToolsTest` (ProcessRunner simulé : succès, `teams_closed`, délai, sortie illisible, code ≠ 0 ;
  localisation PowerShell Windows / WSL / Linux), `ToolRouterTest` (capacité et aiguillage).
- Gateway : `TeamsUiaServiceTest` (états, lecture, erreurs, parse), `TeamsUiaApiIntegrationTest` (MockMvc : états,
  test, **isolation** autre compte ⇒ 404).
- Front : `host-teams-uia.component.spec.ts` (états, Tester ok / ko, hors ligne masque Tester).

## Impact
- Runner : `fr.claudegateway.runner.teamsuia` (`TeamsUiaTools`, `TeamsUiaTree`, `WindowsPowerShell`), scripts
  `teams-uia-read.ps1` / `teams-uia-capture.ps1` (ressources), `ToolRouter`, `ProjectScopes`, `ToolStack`.
- Gateway : `fr.claudegateway.teamsuia` (`TeamsUiaService`, `TeamsUiaController`, `TeamsUiaConversation`).
  Endpoints : `GET /api/runner-hosts/{hostId}/teams-uia`, `POST /api/runner-hosts/{hostId}/teams-uia/test` (droit Forge).
- Front : `TeamsUiaService` (core), `HostTeamsUiaComponent` (shared), `postes.component.html/.ts`.
- **Aucune table** ni migration.
- Préoccupation transversale **Contexte tenant** : appartenance du poste par `RunnerHostService.requireOwned`
  (seul point) ; l'état runner par `RunnerStatusService.statusOf`. Pas d'auth nouvelle, pas de plan/limite, pas de route front.
- **Runner à mettre à jour** sur le poste pour la capacité.

## Hors scope
- Bouton « Teams » du sujet et mémoire des messages envoyés (SF-283-03), raccourci clavier (SF-283-04), outil de
  l'agent (SF-283-05). Liste des conversations, Teams réduit (à vérifier en vrai), Teams web, Graph, macOS/Linux.
