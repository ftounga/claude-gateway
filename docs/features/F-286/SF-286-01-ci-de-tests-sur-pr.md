# Mini-spec — F-286 / SF-286-01 La CI de tests tourne sur chaque PR et chaque push sur `main`

## Identifiant

`F-286 / SF-286-01`

## Feature parente

`F-286` — La suite complète tourne sur GitHub, pas sur le poste

## Statut

`in-progress`

## Date de création

2026-12-06

## Branche Git

`feat/SF-286-01-ci-tests-sur-pr`

---

## Objectif

Jouer automatiquement, sur GitHub, la suite complète (backend + contrats, runner, frontend tests + build)
à chaque PR vers `main` et à chaque push sur `main`, sans jamais déployer.

---

## Comportement attendu

### Cas nominal

1. Nouveau workflow `.github/workflows/ci.yml` (« CI »), déclenché sur `pull_request` → `main`,
   `push` → `main`, `workflow_dispatch` et `workflow_call`.
2. Un job `Changements` lit les fichiers modifiés (`git diff` du commit de fusion de la PR, ou
   `before..sha` du push) et décide quelles zones jouer : backend (`backend/`, `runner/`,
   `contract-tests/`, `scripts/contract-tests.sh`), runner (`runner/`), frontend (`frontend/`).
   Toute modification de `.github/workflows/ci.yml`, un déclenchement manuel / appelé, ou un diff
   illisible → **tout** est joué (on ne saute jamais un test par doute).
3. Jobs parallèles, chacun avec son cache :
   - **Backend** : JDK 21 (cache Maven), `./mvnw -B verify`, puis `./scripts/contract-tests.sh` ;
   - **Runner** : JDK 21, `./mvnw -B verify` dans `runner/` ;
   - **Frontend — tests** : Node 22 (cache npm), `npm ci`, `npm test -- --watch=false` (configuration
     Karma du projet, `ChromeHeadlessNoSandbox` disponible sur `ubuntu-latest`) ;
   - **Frontend — build** : `npm ci`, `npm run build` (avec ses gardes `prebuild` / `postbuild`).
4. Un job final **`CI ok`** agrège : vert si chaque job est vert **ou sauté par le filtre**, rouge sinon.
   C'est le seul check à exiger dans la protection de branche (SF-286-02) : un nom stable, et une PR
   documentaire ne reste pas bloquée en attente d'un check qui ne viendra jamais.
5. `concurrency` par PR : un nouveau push sur la PR **annule** l'exécution précédente ; sur `main`,
   rien n'est annulé.
6. Rapports surefire téléversés en artefact quand un job backend ou runner échoue.
7. Déploiement **séparé et toujours manuel** : `backend.yml` et `frontend.yml` gardent
   `workflow_dispatch` seul ; leur job de test est remplacé par un appel à `ci.yml`
   (`uses: ./.github/workflows/ci.yml`) — une seule définition des tests, aucun déclencheur ajouté.
8. Aucun secret : `permissions: contents: read`, aucun `secrets.*` dans `ci.yml`.

### Cas d'erreur

| Situation | Comportement attendu |
|-----------|---------------------|
| Un test échoue | Job rouge, `CI ok` rouge, rapports téléversés |
| Job annulé (nouveau push sur la PR) | Le run est remplacé par le suivant |
| Diff impossible à calculer (premier push, historique absent) | Toutes les zones sont jouées |
| PR documentaire seule | Jobs lourds sautés, `CI ok` vert en ~1 min |
| Test instable reconnu qui échoue sur GitHub | Analysé ; isolé seulement par tag/exclusion **documentée** (jamais supprimé) |

---

## Critères d'acceptation

- [ ] CA1 — Une PR touchant `backend/` déclenche Backend (verify + contrats) ; `frontend/` déclenche Frontend tests + build ; `runner/` déclenche Runner + Backend.
- [ ] CA2 — Sur la PR de cette SF (qui touche `ci.yml`), les 4 jobs tournent et sont **verts** ; durée de bout en bout notée dans la PR.
- [ ] CA3 — Un second push sur la PR annule le run précédent (`concurrency`).
- [ ] CA4 — `backend.yml` / `frontend.yml` / `jarvis-voice.yml` n'ont **que** `workflow_dispatch` comme déclencheur ; aucun job de déploiement ne peut partir sur PR ou push.
- [ ] CA5 — `ci.yml` ne lit aucun secret ; `permissions` minimales.
- [ ] CA6 — Le job `CI ok` existe, agrège tous les jobs et réussit quand les jobs sont sautés.

---

## Périmètre

### Hors scope (explicite)

- Protection de branche et règles de travail (SF-286-02).
- Réduction des contextes Spring / plafond mémoire (F-287).
- `jarvis-voice` (Python) et `diagram-renderer` : hors de la suite visée par la décision PO, inchangés.
- Tout déploiement.

---

## Contraintes de validation

Sans objet (aucun champ utilisateur). Déclencheurs, permissions et noms de jobs figés ci-dessus.

---

## Technique

### Endpoint(s)

Aucun.

### Tables impactées

Aucune. Pas de migration.

### Composants

`.github/workflows/ci.yml` (nouveau), `.github/workflows/backend.yml`, `.github/workflows/frontend.yml`
(job `test` → appel de `ci.yml`). Code applicatif : inchangé, sauf correctifs de tests rendus
nécessaires par l'environnement GitHub (documentés dans la PR).

---

## Plan de test

### Tests unitaires / intégration

La SF **est** l'exécution de la suite : critère = les 4 jobs verts sur GitHub sur la PR (CA2).
CA1/CA6 : vérifiés par la PR elle-même (tout joué car `ci.yml` modifié) puis par une PR
documentaire (jobs sautés, `CI ok` vert). CA3 : deux pushes successifs sur la PR.

### Isolation utilisateur

Sans objet (aucun accès données). Les tests d'isolation existants font partie de la suite jouée.

---

## Préoccupations transversales

| Préoccupation | Concernée ? |
|---|---|
| Auth / Principal | Non |
| Contexte tenant | Non |
| Plans / limites | Non |
| Navigation / routing | Non |

---

## Dépendances

Aucune subfeature bloquante. Aucune question ouverte impactée.

---

## Notes et décisions

- **Filtre par chemins dans un job, pas dans `on.paths`** : un workflow filtré par `on.paths` ne
  produit **aucun** check sur une PR documentaire, et un check exigé qui n'arrive jamais bloque la PR
  pour toujours. D'où le job `Changements` + l'agrégateur `CI ok`.
- **Runner touché ⇒ backend joué** : les tests de contrat (backend ↔ runner) vivent dans le job backend.
- **Pas de `-q` sur la CI** : un échec doit se lire dans le journal.
