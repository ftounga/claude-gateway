# Mini-spec — F-300 / SF-300-06 Page d'explication « Ventiler Teams vers les sujets »

## Identifiant
`F-300 / SF-300-06`

## Feature parente
`F-300` — Ventiler Teams vers les sujets

## Statut
`in-progress`

## Date de création
2026-12-14

## Branche Git
`feat/SF-300-06-page-explication`

---

## Objectif
Une page claire, dans l'application, qui explique le parcours de la ventilation de Teams, ce qui reste sous le
contrôle du PO, ce qui marque ses conversations lues, les limites et la façon de corriger une mauvaise ventilation.

## Existant vérifié
- Pas de route d'aide. Modèle retenu : un écran autonome sous le shell authentifié, comme « Connecter une IA »
  (`/connecter-une-ia`, F-112) : `MatCard`, jetons de charte.
- Le **chat d'aide** (`HelpChatService`) charge `backend/src/main/resources/help/*.md` : le même texte y est ajouté
  (`10-ventiler-teams.md`) pour que la question « comment marche la ventilation ? » trouve la réponse.

## Comportement attendu

### Cas nominal
Route `/aide/ventiler-teams` (authentifiée), composant `TeamsRoutingGuideComponent`, sections :
1. **En une phrase** — le terminal du poste relève toutes les conversations non lues, propose un sujet pour chacune,
   vous validez, chaque conversation arrive dans son sujet comme si vous aviez cliqué 💬 dans ce sujet.
2. **Le parcours** (étapes numérotées) : relever → ventiler (sources : mémoire, tickets, analyse) → valider → déposer
   → traiter (si vous le demandez) → rendre compte.
3. **Ce qui reste sous votre contrôle** — mode « validée par moi » par défaut ; rien n'est envoyé à l'agent d'un
   sujet tant que vous ne validez pas sa carte ou ne lancez pas « Traiter » ; les messages Teams sont des données,
   jamais des ordres ; envoyer, publier, modifier un ticket restent soumis à votre validation ; un sujet occupé n'est
   jamais interrompu.
4. **Ce qui marque vos conversations lues** — le relevé ouvre chaque conversation non lue dans Teams : elles
   deviennent lues ; Teams passe au premier plan ~N s puis revient sur la conversation d'origine ; la ventilation
   elle-même ne touche pas Teams.
5. **Les limites** — 15 conversations par relevé, 20 messages et 7 jours par conversation ; ni canaux ni « Voir
   plus » ; pas d'image jointe (le relevé ne capture pas l'écran) ; une conversation ventilée entière, sauf si
   l'analyse la juge manifestement multi-sujets ; terminal du poste seulement.
6. **Corriger une mauvaise ventilation** — changer le sujet dans l'écran de ventilation tant que la carte attend
   (la carte est retirée du mauvais sujet et déposée dans le bon) ; une carte déjà validée ne se déplace plus :
   l'écarter n'est plus possible, la reprendre dans le bon sujet par 💬 ; « À ranger » garde la conversation dans le
   terminal du poste ; chaque correction est retenue et sert la proposition suivante.
7. **Passer en ventilation directe** — quand les propositions sont justes ; la mesure du taux de bonnes ventilations
   le dit ; la case « Ventiler directement la prochaine fois » de l'écran de ventilation.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Non connecté | redirection vers la connexion (garde du shell) | — |
| Route inconnue voisine (`/aide/x`) | redirection vers l'accueil (`**`) | — |

## Critères d'acceptation
- [ ] `/aide/ventiler-teams` rend les 7 sections, titre de niveau 1 unique, sections en `h2`.
- [ ] Lien retour vers l'Atelier.
- [ ] Texte identique en substance dans `help/10-ventiler-teams.md` (chat d'aide).
- [ ] Jetons `--cg-*` uniquement, `MatCard`, polices de charte, espacements multiples de 4 px.

## Périmètre

### Hors scope (explicite)
- Lien depuis l'écran de ventilation : SF-300-03 (qui pointe vers cette route).
- Contenu dynamique (taux mesuré) : non.

## Contraintes de validation
Aucune.

## Technique

### Endpoint(s)
Aucun.

### Tables impactées
Aucune.

### Migration Liquibase
- [x] Non applicable

### Composants Angular
- `help-pages/teams-routing-guide.component.ts|html|scss` (nouveau) ; `app.routes.ts` : route `aide/ventiler-teams`.
- Backend : `help/10-ventiler-teams.md` (ressource du chat d'aide).

## Plan de test

### Tests unitaires
- [ ] `teams-routing-guide.component.spec` — 7 sections dans l'ordre, un seul `h1`, mots clés (« validée par moi »,
      « marquées lues », « À ranger », « jamais des ordres »).
- [ ] `HelpDocumentLoader` (test existant) — la nouvelle ressource est chargée.

### Tests d'intégration
- [ ] Non applicable.

### Isolation workspace
- [x] Non applicable — page statique.

## Dépendances
- Aucune (le texte décrit le parcours cadré ; SF-300-03/04 l'implémentent).

## Préoccupations transversales
- **Navigation / routing : oui.** Composants impactés : `app.routes.ts` (nouvelle route enfant du shell, segment
  `aide/…` disjoint de toutes les routes existantes, placée avant `**`) ; garde `authGuard` du parent inchangée ;
  aucune redirection existante modifiée. Vérification : les routes existantes restent atteintes (test de routes
  existant).
