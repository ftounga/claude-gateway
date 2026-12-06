# Mini-spec — F-285 / SF-285-03 Raccourci Teams en attente de validation

## Identifiant
`F-285 / SF-285-03`

## Feature parente
`F-285` — Voir et valider ce qui part de Teams (cadrage `CADRAGE-F-285-voir-et-valider-ce-qui-part-de-teams.md`, D5)

## Statut
`done`

## Date de création
2026-12-06

## Branche Git
`feat/SF-285-03-raccourci-en-attente`

---

## Objectif
Le raccourci clavier Teams (F-283 / SF-283-04) **ne transmet plus directement** à l'agent : il dépose une carte
**en attente de validation** dans le sujet choisi, que l'utilisateur valide d'un geste là où il est (bulle Windows
sur le poste, sujet ouvert, notification sur le téléphone) ; un réglage par poste garde l'envoi direct.

## Comportement attendu

### Cas nominal
1. **Appui** sur le raccourci ⇒ la gateway lit Teams comme aujourd'hui et enregistre une **collecte `PENDING`**
   (origine `RACCOURCI`) dans le sujet choisi. **Aucun tour, aucune précision, rien de consommé.**
2. **Bulle Windows** sur le poste (runner) : « Teams → *sujet* · N messages, à valider » avec **Valider** (bouton par
   défaut : Entrée ou clic) et **Plus tard** (Échap), fermée seule après 60 s. Valider ⇒ le runner appelle la
   gateway (jeton du poste) ⇒ commit + tour (ou précision) exactement comme l'ancien raccourci.
   « Plus tard » laisse la carte en attente dans le sujet.
3. **Notification push** (F-185) : nouvel événement `TEAMS_AWAITING_VALIDATION`, « Des messages Teams attendent
   votre validation » / « Ouvrez le sujet pour les voir et les envoyer », lien `/atelier/{sujet}`. Événement
   « attend une action » (reste affiché jusqu'au geste) mais non critique (peut être coupé dans les préférences).
4. **Dans le sujet** : chaque carte en attente s'affiche au-dessus de la saisie (même aperçu en bulles que
   SF-285-02, mention « Raccourci · en attente de validation »), avec **Valider** (Entrée) et **Écarter** (Échap).
   Valider ⇒ même chemin serveur que la bulle ; Écarter ⇒ collecte annulée (rien consommé).
   Les cartes en attente sont relues à l'ouverture du sujet puis toutes les 60 s tant que le bouton Teams est
   montré (le raccourci peut être pressé pendant que l'écran est ouvert).
5. **Réglage par poste** « Envoyer sans confirmation » (carte du poste, section raccourci), **éteint par défaut** :
   allumé ⇒ l'appui envoie directement (comportement F-283 + carte du fil SF-285-01).

### Cas d'erreur
- Validation d'une carte déjà envoyée ou écartée ⇒ 409 « Cet aperçu a déjà été envoyé ou annulé. » (la bulle
  l'écrit dans la console du runner ; l'écran retire la carte).
- Carte d'un autre compte / d'un autre sujet / d'un sujet d'un autre poste (validation par le runner) ⇒ 404.
- Rien de nouveau dans Teams ⇒ pas de carte, pas de bulle, pas de push (message console comme aujourd'hui).
- File de précisions pleine à la validation ⇒ la carte reste en attente, message « réessayez ».
- Runner ancien (sans la bulle) ⇒ la carte attend dans le sujet + le push : rien n'est perdu ni envoyé seul.

## Contraintes de validation
- **Jamais de tour d'agent avant validation** (test dédié : appui ⇒ `launcher` jamais appelé).
- Le texte du push ne contient **ni nom ni contenu** (D4 de F-153 : rien de personnel chez le fournisseur de push) ;
  le libellé détaillé « 3 messages de *Naïma* → *sujet* » est montré par la bulle du poste et par la carte du sujet.
- Le texte de la bulle (titre Teams, nom du sujet) part au script PowerShell **encodé en Base64** : aucune
  injection possible dans le script.
- Rien dans la consigne système ; isolation `user_id` partout.

## Critères d'acceptation
- [x] Appui (réglage par défaut) ⇒ collecte `PENDING`, push `TEAMS_AWAITING_VALIDATION`, réponse au runner
      `pending=true` + `collectionId` + libellé ; aucun tour.
- [x] Réglage « Envoyer sans confirmation » allumé ⇒ comportement direct inchangé.
- [x] Validation (runner ou écran) ⇒ commit + tour/précision avec la carte rattachée au message (SF-285-01).
- [x] Écran : cartes en attente listées, Valider / Écarter, clavier, deux peaux, mobile.
- [x] Runner : bulle Windows Valider / Plus tard ; Valider appelle la gateway.
- [x] Isolation : un autre compte ne peut ni lister, ni valider, ni écarter ; un poste ne valide que les cartes
      de ses sujets.

## Technique

### Endpoint(s)
| Méthode | URL | Description | Auth |
|---------|-----|-------------|------|
| GET | `/api/workspaces/{id}/teams-uia/pending` | Cartes en attente du sujet | JWT |
| POST | `/api/workspaces/{id}/teams-uia/collections/{cid}/validate` | Valide (commit + tour) | JWT |
| POST | `/api/runner/teams-uia/collections/{cid}/validate` | Valide depuis la bulle du poste | Jeton du poste |
| (existant) DELETE | `/api/workspaces/{id}/teams-uia/collections/{cid}` | Écarter | JWT |
| (modifié) POST | `/api/runner/teams-uia/hotkey` | Réponse + `pending`, `collectionId`, `summary` | Jeton du poste |
| (modifié) GET/PUT | `/api/runner-hosts/{id}/teams-uia/hotkey` | + `sendWithoutConfirm` | JWT |

### Tables impactées
| Table | Opération | Notes |
|-------|-----------|-------|
| `teams_uia_hotkeys` | ALTER | `send_without_confirm boolean not null default false` |
| `teams_uia_collections` | INSERT/UPDATE | statut `PENDING` (déjà prévu par SF-285-01) |

### Migration Liquibase
- [x] Oui — `285-03-teams-uia-hotkey-confirm.xml`

### Composants
- Gateway : `TeamsUiaHotkeyService` (appui en attente, `validate`), `TeamsUiaCollectService` (`pending`,
  `requirePending`), contrôleurs sujet + runner, `PushEvent.TEAMS_AWAITING_VALIDATION`.
- Front : `TeamsUiaService` (`pending`, `validate`), `TeamsPreviewComponent` (mode « en attente »),
  `AtelierComponent` / `AtelierTerminalComponent` (liste, gestes, relecture), `HostTeamsUiaComponent` (réglage),
  `ACTION_EVENTS` (+ l'événement).
- Runner : `TeamsHotkeyLink` (lecture de la réponse, bulle, validation), `TeamsConfirmBubble` +
  `teams-uia-confirm.ps1` (WinForms).

## Plan de test

### Tests unitaires
- [x] `TeamsUiaHotkeyServiceTest` : appui par défaut ⇒ `PENDING` + push, jamais `launcher` ni `commit` ; réglage
      direct ⇒ commit + launch ; `validate` ⇒ commit + launch + carte ; validation d'une carte fermée ⇒ 409.
- [x] `TeamsUiaCollectServiceTest` : `pending` ne rend que les `PENDING` du compte et du sujet.
- [x] Runner : lecture de la réponse (`pending`/`collectionId`/`summary`), script de bulle (Base64, pas de texte
      brut), appel de validation.
- [x] Front : aperçu en mode « en attente » (libellés, Entrée/Échap) ; Atelier (relecture, Valider, Écarter) ;
      carte du poste (case « Envoyer sans confirmation »).

### Tests d'intégration
- [x] API : appui runner ⇒ `pending=true` ; liste ; validation par l'écran et par le runner ; écarter.

### Isolation utilisateur
- [x] Applicable — autre compte : liste vide, validation 404 ; poste B ne valide pas une carte d'un sujet du poste A.

## Préoccupations transversales
- [ ] Auth / Principal : non (jeton du poste existant, `X-Runner-Token`).
- [ ] Contexte tenant : non (résolution `user_id` inchangée).
- [ ] Plans / limites : non.
- [x] **Navigation / routing** : le push ouvre `/atelier/{sujet}` (route existante, aucune nouvelle route, aucun
      guard modifié). Composants : `PushNotificationService` (lien), `AtelierComponent.loadTeamsUia` (relecture des
      cartes à l'ouverture).

## Dépendances
- SF-285-01 (collectes, carte du fil) et SF-285-02 (aperçu en bulles) — done.

## Hors scope
- Validation depuis la notification elle-même (bouton d'action dans le push) : la notification ouvre le sujet.
- Bulle sur un poste non Windows (le raccourci n'existe que sous Windows).

## Estimation
1,5 j
