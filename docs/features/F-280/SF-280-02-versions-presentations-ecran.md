# Mini-spec — F-280 / SF-280-02 — Les versions des présentations, à l'écran

## Identifiant
`F-280 / SF-280-02`

## Feature parente
`F-280` — Les présentations ont des versions, et la dernière s'affiche
(cadrage `CADRAGE-F-280-versions-des-presentations.md`)

## Statut
`in-progress`

## Date de création
2026-12-04

## Branche Git
`feat/SF-280-02-versions-presentations-ecran`

---

## Objectif
L'onglet Présentations et la visionneuse montrent toujours la dernière version, avec son numéro, et laissent rouvrir
et télécharger les versions précédentes.

---

## Comportement attendu

### Cas nominal
1. **Carte** (onglet Présentations, Forge et Vigie) : la méta affiche « Version N » à côté de la date et des slides.
2. **Ouvrir l'aperçu** relit la présentation (`GET /presentations/{id}`) avant d'ouvrir la visionneuse : un onglet
   resté ouvert pendant une republication ouvre quand même la dernière version (nombre de slides et numéro à jour) ;
   la carte est mise à jour au passage.
3. **Visionneuse** : en-tête « Version N · X slides » avec le badge « dernière » quand N est la courante ; chaque
   slide est lue à l'adresse **versionnée** `…/slides/{n}?version=N` (jamais l'adresse nue : la cause du bug).
4. Quand la présentation a plusieurs versions, une rangée « Versions » (v N … v 1, la plus récente d'abord, date au
   survol/étiquette) permet d'en choisir une : la visionneuse recharge les slides de cette version (son propre nombre
   de slides) et revient à la slide 1.
5. **Télécharger le .pptx** télécharge la version affichée (`…/pptx?version=N`) ; le menu de la carte télécharge la
   courante (`?version=currentVersion`).
6. Une version sans rendu affiche l'état de repli existant (« aperçu pas encore disponible »), téléchargement offert.

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Relecture à l'ouverture échoue | la visionneuse s'ouvre sur les données de la carte (repli), sans bloquer | — |
| Liste des versions illisible | la rangée « Versions » ne s'affiche pas ; la version courante reste lisible | — |
| Slide d'une version manquante (404) | vignette vide, le deck ne casse pas (existant) | 404 |
| Téléchargement en échec | message « La présentation n'a pas pu être téléchargée. » | — |

---

## Critères d'acceptation
- [ ] Chaque requête de slide de la visionneuse porte `version=N` (test du service et du composant).
- [ ] La carte affiche « Version N ».
- [ ] L'ouverture relit la présentation et ouvre la visionneuse sur la version et le nombre de slides relus.
- [ ] Avec 3 versions : la rangée affiche v3, v2, v1 ; choisir v2 recharge les slides de la v2 (son nombre) et le
      téléchargement part avec `version=2`.
- [ ] Avec 1 version : pas de rangée « Versions ».
- [ ] Design system : jetons `--cg-*` seulement, aucune couleur ni police hors charte.
- [ ] Tests frontend de la zone verts ; build de production vert.

---

## Périmètre

### Hors scope (explicite)
- PDF / espace Documents (F-281).
- Visionneuse Jarvis (lit l'adresse nue, désormais en `no-cache` côté serveur : toujours la dernière).
- Comparaison de versions, restauration.

---

## Valeurs initiales
Sans objet (aucune entité créée).

## Contraintes de validation
Sans objet (lecture seule).

---

## Technique

### Endpoint(s) consommés
`GET /api/presentations/{id}`, `GET /api/presentations/{id}/versions`,
`GET /api/presentations/{id}/slides/{n}?version=N`, `GET /api/presentations/{id}/pptx?version=N` (SF-280-01).

### Tables impactées
Aucune.

### Migration Liquibase
- [x] Non applicable

### Composants Angular
- `PresentationService` — `versions()`, `slide(id, n, version)`, `download(id, version)`.
- `presentation.models.ts` — `currentVersion`, `PresentationVersion`.
- `PresentationsPanelComponent` — « Version N », relecture à l'ouverture, téléchargement versionné.
- `DeckViewerComponent` — entrée `version`, rangée « Versions », slides et téléchargement de la version affichée.

---

## Plan de test

### Tests unitaires (Angular)
- [ ] `PresentationService` : URL `?version=N` pour slide et pptx ; `versions()`.
- [ ] `DeckViewerComponent` : slides demandées avec la version ; rangée absente à 1 version ; choix d'une version
      recharge avec son nombre de slides ; téléchargement versionné.
- [ ] `PresentationsPanelComponent` : « Version N » ; ouverture relit la présentation.

### Tests d'intégration
- Couverts côté passerelle (SF-280-01).

### Isolation utilisateur
- [x] Non applicable côté écran — l'isolation est portée par la passerelle (JWT), testée en SF-280-01.

---

## Préoccupations transversales
- Auth / Principal, Contexte tenant, Plans / limites, Navigation / routing : non touchés (aucune route, aucun guard).

## Dépendances
- SF-280-01 — mergée.

## Notes et décisions
- La rangée de versions est un groupe de boutons (pas de dialogue) : un geste de moins, la visionneuse reste plein
  écran.
