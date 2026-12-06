# Mini-spec — F-286 / SF-286-02 `main` protégée par la CI, et les règles de travail qui vont avec

## Identifiant

`F-286 / SF-286-02`

## Feature parente

`F-286` — La suite complète tourne sur GitHub, pas sur le poste

## Statut

`in-progress`

## Date de création

2026-12-06

## Branche Git

`feat/SF-286-02-protection-et-regles`

---

## Objectif

Rendre la CI de SF-286-01 **obligatoire** pour merger sur `main`, et réécrire les règles de travail pour
qu'aucun agent ne rejoue plus la suite complète sur le poste.

---

## Comportement attendu

### Cas nominal

1. **Protection de `main`** (`gh api -X PUT repos/ftounga/claude-gateway/branches/main/protection`) :
   - check exigé : **`CI ok`** (agrégateur de `ci.yml`, vert aussi quand un job est sauté par le filtre) ;
   - `strict: false` (la branche n'a pas à être à jour pour merger : avec 2-3 agents en parallèle,
     l'exiger forcerait une CI complète de plus à chaque merge ; le `push` sur `main` rejoue la CI
     derrière chaque merge, filet de sécurité) ;
   - `enforce_admins: false` : un admin (le PO) peut toujours pousser directement sur `main` ;
   - aucune revue exigée, pas de restriction de pousseurs, pas de push forcé ni suppression de `main`.
2. **Dépôt** : `allow_auto_merge: true` (pour `gh pr merge --squash --auto`), `delete_branch_on_merge: true`.
   Squash conservé (aucun mode de merge retiré).
3. **Règles de travail** :
   - `project-governance/playbooks/testing-strategy.md` : nouvelle section F-286 qui **remplace V1, V2, V3**
     — en local compilation + tests ciblés (code touché + voisins directs) ; suite complète = la CI de la PR ;
     merge seulement sur checks verts (`gh pr merge --squash --auto`, `gh pr checks --watch`) ;
     `build-slot.sh` gardé pour les commandes lourdes locales restantes. Les deux sections antérieures
     sont marquées comme remplacées sur ces points.
   - `project-governance/checklists/review-checklist.md` : « Tous les tests passent » = tests ciblés verts
     en local ; la suite complète est jugée par la CI.
   - `project-governance/checklists/release-checklist.md` : « La suite complète est verte » = check
     `CI ok` vert sur la PR (plus de rejeu local).
   - `ai-skills/autonomous-delivery-wave.md`, `.claude/workflows/autonomous-delivery-wave.js`,
     `ai-agents/backend|frontend|qa/*.md`, `CLAUDE.md` (Étape 3) : même règle, mêmes mots.
   - `scripts/build-slot.sh` : en-tête mis à jour (la suite complète n'y passe plus ; outil gardé).

### Cas d'erreur

| Situation | Comportement attendu |
|-----------|---------------------|
| PR avec `CI ok` rouge | Merge refusé par GitHub (y compris `gh pr merge --squash` sans `--admin`) |
| PR documentaire | Jobs lourds sautés, `CI ok` vert en ~1 min, merge possible |
| Étape 6 (commit docs direct sur `main` par l'admin) | Accepté (`enforce_admins: false`) ; la pratique reste la PR |
| `gh pr merge --auto` avant la fin de la CI | La PR part seule au vert ; reste ouverte si rouge |

---

## Critères d'acceptation

- [ ] CA1 — `gh api repos/ftounga/claude-gateway/branches/main/protection` renvoie `required_status_checks.contexts` = `["CI ok"]`, `enforce_admins.enabled = false`.
- [ ] CA2 — La PR de cette SF affiche « CI ok » comme **Required** et ne merge qu'au vert.
- [ ] CA3 — `allow_auto_merge = true` ; `gh pr merge --squash --auto` accepté.
- [ ] CA4 — Aucun texte de gouvernance n'ordonne plus la suite complète en local (grep « suite complète » vérifié) ; V1/V2/V3 remplacées et référencées par les agents, la skill de vague, son script et CLAUDE.md.
- [ ] CA5 — `build-slot.sh` et son test inchangés fonctionnellement.

---

## Périmètre

### Hors scope (explicite)

- Contenu de la CI (SF-286-01) ; contextes Spring et mémoire (F-287).
- Brider le parallélisme des agents (refusé par le PO).
- Revue obligatoire, CODEOWNERS.

---

## Contraintes de validation

Sans objet (configuration de dépôt + documents).

---

## Technique

Aucun endpoint, aucune table, aucune migration. API GitHub (protection, réglages du dépôt) + documents de
gouvernance + en-tête de `scripts/build-slot.sh`.

---

## Plan de test

- CA1/CA3 : lecture de la protection et des réglages par `gh api` après application.
- CA2 : la PR de cette SF elle-même (Required, merge au vert).
- CA4 : `grep -rn "suite complète"` sur la gouvernance, chaque occurrence relue.
- CA5 : `scripts/build-slot.test.sh` (léger, local).
- Isolation utilisateur : sans objet.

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

SF-286-01 mergée (le check `CI ok` doit exister sur `main`). Aucune question ouverte impactée.

---

## Notes et décisions

- **Un seul check exigé, l'agrégateur** : les jobs filtrés par zone n'ont pas toujours lieu ; exiger
  « Backend » bloquerait une PR purement frontend.
- **`strict: false`** : choix pour garder le parallélisme ; le rebase/mise à jour avant merge reste la
  règle de travail, sans push forcé (`gh pr update-branch`).
