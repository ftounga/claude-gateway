# Mini-spec — F-285 / SF-285-02 Aperçu Teams dans le composer et carte Teams dans le fil

## Identifiant
`F-285 / SF-285-02`

## Feature parente
`F-285` — Voir et valider ce qui part de Teams (cadrage `CADRAGE-F-285-voir-et-valider-ce-qui-part-de-teams.md`)

## Statut
`done`

## Date de création
2026-12-06

## Branche Git
`feat/SF-285-02-apercu-et-carte-teams`

---

## Objectif
Le bouton « Teams » montre **joliment** ce qui va partir (bulles façon Teams) avant tout envoi, et le fil montre une
**carte Teams** à la place du bloc texte — pour le message de l'utilisateur comme pour la lecture faite par l'agent.

## Comportement attendu

### Cas nominal
1. **Lecture** (D1) : clic sur « Teams » ⇒ un **aperçu** s'ouvre au-dessus de la zone de saisie, d'abord à l'état
   « Lecture de Teams sur *poste*… » avec trois **bulles fantômes** animées (animation coupée si l'utilisateur
   préfère moins de mouvement).
2. **Aperçu prêt** : en-tête = avatar à initiales, titre de la conversation, « → *sujet* », badge « N nouveaux » ;
   puis les bulles des messages sélectionnés : les autres à **gauche** (avatar à initiales, auteur et heure
   discrets), les miens (« Moi ») à **droite** ; texte exact (retours à la ligne gardés), liens web cliquables
   (`http(s)` seulement, `rel="noopener noreferrer"`), mention « image » sur un message qui en contient, et la
   **vignette** de la capture jointe (clic = aperçu existant F-228).
3. Actions : **Ajouter** (bouton principal, focalisé, **Entrée**), **Annuler** (**Échap**), **Tout inclure** (quand
   des messages visibles ne sont pas sélectionnés). Rien de nouveau ⇒ « Aucun nouveau message dans « X » » et
   **Tout inclure** mis en avant.
4. **Garde-fou** (D3) : `usualSubject` présent ⇒ bandeau orange « Cette conversation part d'habitude dans « *Y* » »
   et bouton « Ouvrir *Y* » (annule l'aperçu et ouvre le sujet Y).
5. **Ajouter** ⇒ l'aperçu se replie en une **puce Teams** dans le composer (« Teams · *titre* · N messages », croix
   pour retirer) ; les captures rejoignent les pièces jointes. L'utilisateur peut écrire sa demande puis envoyer ;
   un envoi avec la seule carte est permis. À l'envoi : texte = saisie + bloc + marqueurs des captures
   (**identique** à F-283), `teamsCollectionId` joint (tour comme précision, et précision renvoyée en message).
6. **Annuler** / croix de la puce ⇒ `DELETE` de la collecte : rien n'est consommé ; les puces des captures partent.
7. **Fil** (D4) : un message portant `teams` montre son texte propre (sans le bloc) puis la **carte** : en-tête
   (avatar, titre, « N messages »), les **3 derniers** messages en bulles, « Voir les N messages » pour déplier.
   Le message optimiste (avant rechargement) montre la même carte.
8. **Agent** (D6) : un bloc de l'outil `teams_conversation_ouverte` dont le texte a la forme du bloc F-283 est rendu
   en même carte (lecture seule, mention « Lu par l'agent ») ; le texte brut reste dépliable.
9. Charte (D7) : deux peaux du terminal — Forge (sombre) et Teams (« Papier », clair ; l'ancienne « Prune » n'existe
   plus depuis SF-89-09) —, jetons existants seulement, AA ; mobile : aperçu pleine largeur, bulles à 88 %, actions
   en pied.

### Cas d'erreur
| Situation | Comportement attendu |
|-----------|---------------------|
| Lecture impossible (poste hors ligne, Teams fermé…) | l'aperçu se ferme ; snackbar avec le message de la gateway |
| « Tout inclure » ou annulation refusés (404/409) | snackbar ; l'aperçu se ferme |
| Le sujet change pendant la lecture | la réponse est ignorée (l'aperçu appartient au sujet) |
| Texte Teams contenant du HTML / un lien `javascript:` | rendu en texte ; lien non cliquable |
| Texte d'outil qui n'a pas la forme du bloc | texte brut, sans carte |

## Contraintes de validation
- Aucune donnée réelle dans les captures et tests (données fictives).
- Aucune couleur hors jetons `--cg-*` ; espacements multiples de 4 px ; polices Inter / JetBrains Mono / Space Grotesk.

## Critères d'acceptation
- [x] Clic « Teams » ⇒ état de lecture puis aperçu en bulles (gauche / droite), badge, sujet visé.
- [x] Entrée ajoute, Échap annule (rien consommé), Tout inclure élargit la sélection.
- [x] Avertissement « part d'habitude dans Y » + « Ouvrir Y ».
- [x] Envoi : texte envoyé identique à F-283 + `teamsCollectionId` ; carte dans le fil (optimiste et rechargé).
- [x] Outil de l'agent rendu en carte en lecture seule.
- [x] Contenu tiers échappé ; liens non web non cliquables.
- [x] Captures headless : aperçu, avertissement, carte, deux peaux, desktop + mobile (`captures/`).
- [x] Le bouton « ↪ Suite » (SF-282-04) n'est pas affecté.

## Technique

### Endpoint(s)
- Consommés : `POST …/teams-uia/collect`, `POST …/collections/{cid}/include-all`, `DELETE …/collections/{cid}`,
  `POST …/chat/stream` et `…/chat/steer` (`teamsCollectionId`), `GET …/chat` (`teams`). Aucun nouvel endpoint.

### Tables impactées
- Aucune (SF-285-01).

### Migration Liquibase
- [x] Non applicable

### Composants Angular
- `TeamsBubblesComponent` (`shared/teams-uia/teams-bubbles.component.ts`) — les bulles (avatars, auteur, heure,
  liens, image), avec « voir les N ».
- `TeamsPreviewComponent` (`shared/teams-uia/teams-preview.component.ts`) — l'aperçu du composer (lecture, garde-fou,
  actions, clavier).
- `TeamsCardComponent` (`shared/teams-uia/teams-card.component.ts`) — la carte du fil (message, outil de l'agent).
- `teams-view.ts` — fonctions pures (initiales, liens sûrs, retrait du bloc, relecture du bloc d'outil).
- `AtelierTerminalComponent` (aperçu, puce, carte dans la bulle et dans le bloc d'outil), `AtelierComponent`
  (état, collecte, annulation, envoi), `AtelierService` (`teamsCollectionId`), `TeamsUiaService` (2 méthodes).

## Plan de test

### Tests unitaires
- [x] `teams-view.spec.ts` : initiales, ton, liens sûrs, retrait du bloc et des marqueurs, relecture du bloc
  (titre, auteurs, « Moi », liens, image, forme inconnue ⇒ `null`).
- [x] `teams-preview.component.spec.ts` : état de lecture (bulles fantômes, poste), bulles gauche/droite, badge,
  avertissement + « Ouvrir Y », Entrée ⇒ Ajouter, Échap ⇒ Annuler, Tout inclure, HTML échappé, lien `javascript:` inerte.
- [x] `teams-card.component.spec.ts` : 3 derniers, « voir les N », mention de l'agent.
- [x] Spec de l'Atelier : lecture ⇒ aperçu ; Ajouter ⇒ puce + captures ; envoi ⇒ texte F-283 + `teamsCollectionId` ;
  Annuler / retirer ⇒ `cancel` ; carte optimiste.
- [x] Spec du terminal : carte dans la bulle (texte propre), carte du bloc d'outil.

### Tests d'intégration
- Côté gateway (SF-285-01). Ici : `atelier.service` envoie `teamsCollectionId` seulement s'il est présent.

### Isolation workspace
- [x] Applicable — l'aperçu appartient au sujet ouvert (réponse ignorée si le sujet a changé) ; la gateway filtre
  `user_id` (SF-285-01).

## Préoccupations transversales
- **Navigation / routing** : coché — « Ouvrir *Y* » navigue vers `/atelier/{id}` (route existante, aucune nouvelle).
  Composants : `TeamsPreviewComponent` (émission), `AtelierComponent.onTeamsOpenSubject` (`router.navigate`). Aucun
  guard modifié.
- Auth / tenant / plans : non concernés.

## Dépendances
- SF-285-01 — done.

## Hors scope
- Raccourci du poste, carte en attente, push, bulle Windows (SF-285-03).
