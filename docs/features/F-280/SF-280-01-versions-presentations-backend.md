# Mini-spec — F-280 / SF-280-01 — Les versions des présentations, côté passerelle

## Identifiant
`F-280 / SF-280-01`

## Feature parente
`F-280` — Les présentations ont des versions, et la dernière s'affiche
(cadrage `CADRAGE-F-280-versions-des-presentations.md`)

## Statut
`in-progress`

## Date de création
2026-12-04

## Branche Git
`feat/SF-280-01-versions-presentations-backend`

---

## Objectif
Chaque republication d'une présentation crée une version N+1 immuable (`.pptx` + slides), servie à une adresse
versionnée que le navigateur ne peut plus confondre avec la précédente.

---

## Comportement attendu

### Cas nominal
1. `presentation_publish` **sans** `presentation_id` : crée la présentation et sa **version 1** (`.pptx` + slides
   éventuelles), `current_version = 1`.
2. `presentation_publish` **avec** `presentation_id` : crée la **version N+1** ; la présentation (titre, description,
   `pptx_bytes`, `slide_count`, `pptx_key`, `current_version`) reflète la nouvelle version. Les versions précédentes
   restent intactes. Le résultat d'outil dit « version N+1 ».
3. Publication **d'un seul geste** : `.pptx` et slides validés, puis écrits sous `v{N}/`, puis la ligne de version
   enregistrée — aucune version visible sans son aperçu.
4. Au-delà de `max-versions` (défaut 10), la plus ancienne est purgée (ligne + objets).
5. `GET /api/presentations/{id}/versions` : les versions conservées, la plus récente d'abord
   (`version`, `pptxBytes`, `slideCount`, `createdAt`).
6. `GET /api/presentations/{id}/slides/{n}?version=N` et `/pptx?version=N` : le contenu de la version N,
   `Cache-Control: private, max-age=86400` (immuable). Sans `version` : la version courante, `Cache-Control:
   no-cache, private`.
7. Le nom du fichier téléchargé porte la version : `{titre}-v{N}.pptx`.
8. `GET /api/presentations` et `/{id}` exposent `currentVersion`.
9. Présentations antérieures : migrées en version 1 ; leurs objets restent à l'ancienne adresse, relue en repli pour
   la version 1.

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Présentation d'un autre compte (`versions`, `slides`, `pptx`) | introuvable | 404 |
| Version inconnue ou purgée | introuvable | 404 |
| Slide hors bornes de la version demandée | introuvable | 404 |
| `version` ≤ 0 | version courante (comme les pages) | 200 |
| `presentation_id` inconnu (outil) | résultat d'outil en erreur, rien d'écrit | — |
| Trop de slides / slide trop lourde / .pptx invalide | résultat d'outil en erreur, **aucune version créée** | — |

---

## Critères d'acceptation
- [ ] Trois publications sur le même id ⇒ `current_version = 3`, trois lignes `presentation_versions`, slides de la
      v2 toujours lisibles via `?version=2`.
- [ ] Les octets servis par `?version=N` sont ceux publiés en version N (test : contenu v2 ≠ v3).
- [ ] En-têtes : `?version=N` ⇒ `max-age=86400, private` ; sans version ⇒ `no-cache`.
- [ ] Au-delà de 10 versions, la plus ancienne disparaît (404) et ses objets sont effacés.
- [ ] Une publication refusée (slide invalide) ne crée aucune version et ne touche pas la courante.
- [ ] Une présentation migrée (objets à l'ancienne adresse) reste lisible en version 1.
- [ ] Isolation : un autre compte reçoit 404 sur `versions`, `slides?version`, `pptx?version`.
- [ ] Suite backend complète verte.

---

## Périmètre

### Hors scope (explicite)
- Écran (SF-280-02).
- PDF / espace Documents (F-281).
- Restaurer une ancienne version comme courante ; supprimer une version isolée.

---

## Valeurs initiales

| Champ | Valeur initiale | Règle |
|-------|----------------|-------|
| `presentations.current_version` | 1 | migration : 1 pour l'existant ; incrémenté à chaque publication |
| `presentation_versions.version` | 1 | dernière conservée + 1 |
| `presentation_versions.id` (migration) | = `presentations.id` | portable H2/PostgreSQL, unique |

---

## Contraintes de validation

| Champ | Obligatoire | Max | Format | Unicité | Normalisation |
|-------|-------------|-----|--------|---------|---------------|
| `version` (query) | Non | — | entier ; ≤ 0 ou absent = courante | — | — |
| `presentation_versions(presentation_id, version)` | Oui | — | — | **Unique** | — |
| `app.presentations.max-versions` | Non | — | entier > 0, défaut 10 | — | ≤ 0 ⇒ 10 |

Inchangées : titre 120, description 300, `.pptx` 25 Mo (en-tête ZIP), 100 slides, 5 Mo par slide.

---

## Technique

### Endpoint(s)

| Méthode | URL | Auth | Rôle minimum |
|---------|-----|------|-------------|
| GET | `/api/presentations/{id}/versions` | Oui | USER (propriétaire) |
| GET | `/api/presentations/{id}/slides/{n}?version=N` | Oui | USER (propriétaire) |
| GET | `/api/presentations/{id}/pptx?version=N` | Oui | USER (propriétaire) |
| GET | `/api/presentations`, `/api/presentations/{id}` | Oui | + `currentVersion` |

### Tables impactées

| Table | Opération | Notes |
|-------|-----------|-------|
| `presentation_versions` | CREATE / INSERT / SELECT / DELETE | nouvelle, FK `presentations` CASCADE, `user_id` |
| `presentations` | ALTER (+ `current_version`) / UPDATE | |

### Migration Liquibase
- [x] Oui — `280-01-presentation-versions.xml` (création, reprise de l'existant en v1, rollback `dropTable` +
      `dropColumn`).

### Composants touchés
`Presentation`, `PresentationVersion` (nouveau), `PresentationVersionRepository` (nouveau), `PresentationStore`,
`PresentationService`, `PresentationController`, `PresentationResponse`, `PresentationVersionResponse` (nouveau),
`PresentationLimits`, `PresentationToolExecutor`, `PresentationToolCatalog` (textes), `JarvisPieceContentService`
(appel inchangé : slide 1 de la version courante).

---

## Plan de test

### Tests unitaires (`PresentationServiceTest`, `PresentationToolExecutorTest`)
- [ ] nouvelle publication ⇒ v1 ; republication ⇒ v2, v1 intacte.
- [ ] purge au-delà de `max-versions`.
- [ ] slide invalide ⇒ aucune version, aucune écriture.
- [ ] repli ancienne adresse pour la v1 migrée.
- [ ] outil : le résultat cite la version.

### Tests d'intégration (`PresentationApiIntegrationTest`)
- [ ] `GET /versions` (ordre, champs).
- [ ] `slides?version=2` ≠ `slides?version=3` ; en-têtes de cache.
- [ ] `pptx?version=1` : nom `-v1.pptx`.
- [ ] version inconnue ⇒ 404.

### Isolation utilisateur
- [x] Applicable — un second compte reçoit 404 sur `versions`, `slides?version`, `pptx?version`.

---

## Préoccupations transversales
- Auth / Principal : non touchée.
- Contexte tenant : non touché (toutes les lectures restent `findBy…AndUserId`).
- Plans / limites : non (la garde de l'outil est inchangée).
- Navigation / routing : non.

## Dépendances
- F-129 (Terminée), F-109 (modèle).
- Questions ouvertes : aucune.

## Notes et décisions
- D2/D3/D4 du cadrage. `attachSlides` disparaît au profit d'une publication atomique (seul appelant : l'outil).
