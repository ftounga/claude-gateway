# Mini-spec — [F-295 / SF-295-03] Rattachement actif : le tour qui fait avancer un chantier lui revient

## Identifiant

`F-295 / SF-295-03`

## Feature parente

`F-295` — Les chantiers à la demande (cadrage `docs/features/F-295/CADRAGE-F-295-chantiers-a-la-demande.md`, D8 b)

## Statut

`in-review`

## Date de création

2026-12-09

## Branche Git

`feat/SF-295-03-rattachement-actif`

---

## Objectif

Un tour écrit dans le fil du sujet qui fait avancer le plan d'UN chantier est rattaché à ce chantier en fin de tour ;
un tour qui n'en fait avancer aucun (ou plusieurs) reste dans le fil du sujet.

---

## Comportement attendu

### Cas nominal

1. Pendant un tour du **fil du sujet** (`turnChantier` nul), chaque outil du parcours **qui fait avancer un
   chantier** et réussit note le chantier visé (paramètre `chantier`, sinon le focus lu après l'appel) :
   `set_subject_plan`, `submit_diagnosis`, `confirmer_diagnostic`, `valider_plan`, `update_plan_step`,
   `update_sub_steps`, `reopen_investigation`, `lancer_chantier_autonome`, `cloturer_chantier`, `rouvrir_chantier`.
   Ne comptent pas : `propose_guided_mode` (une proposition n'est pas du travail), `geste_hors_chantier` (par
   définition hors plan), `lire_plan_chantier` (lecture).
2. En fin de tour, s'il y a **exactement un** chantier noté : la réponse est enregistrée avec `chantier_number = N`,
   et le message de l'utilisateur et ses précisions du tour, encore sans chantier, passent à N (mise à jour sous
   `user_id` + `workspace_id`, seulement les lignes à `chantier_number` nul).
3. Zéro ou plusieurs chantiers notés : rien ne change (le tour reste dans le fil du sujet).
4. Un tour écrit dans le fil d'un chantier garde ce chantier (inchangé).

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Outil du parcours en erreur | rien noté | — |
| Tour interrompu / coupé | la règle s'applique à ce qui a été fait (la réponse partielle est enregistrée comme aujourd'hui) | — |
| Échec de la mise à jour des messages | journalisé en `debug`, le tour n'échoue pas (best-effort) | — |
| Chantier visé inexistant | l'outil est en erreur : rien noté | — |

---

## Critères d'acceptation

- [ ] CA1 — tour du fil du sujet qui pose un plan sur le chantier focus 3 → message, précisions et réponse à 3.
- [ ] CA2 — tour du fil du sujet sans outil du parcours → messages sans chantier.
- [ ] CA3 — tour qui avance les chantiers 3 et 5 → messages sans chantier.
- [ ] CA4 — `propose_guided_mode`, `geste_hors_chantier`, `lire_plan_chantier` seuls → messages sans chantier.
- [ ] CA5 — tour écrit dans le fil du chantier 5 → reste à 5, même s'il agit sur 3.
- [ ] CA6 — isolation : la mise à jour ne touche que les messages du compte et du sujet du tour.

---

## Périmètre

### Hors scope (explicite)

- Réécrire les messages passés ; l'écran (SF-295-04) ; la mesure (SF-295-05).

---

## Valeurs initiales

Non applicable.

---

## Contraintes de validation

Non applicable (aucune entrée utilisateur).

---

## Technique

### Endpoint(s)

Aucun.

### Tables impactées

| Table | Opération | Notes |
|-------|-----------|-------|
| `atelier_messages` | INSERT / UPDATE | `chantier_number` de la réponse ; UPDATE des messages utilisateur du tour encore nuls |

### Migration Liquibase

- [x] Non applicable

### Composants Angular (si applicable)

Aucun.

### Préoccupations transversales

Aucune cochée.

---

## Plan de test

### Tests unitaires

- [ ] `WorkspaceTurnChantierTest` — `turnAttributedChantier()` : fil du chantier prioritaire, un seul noté, zéro,
  plusieurs.
- [ ] `JourneyToolCatalog.ADVANCING` — contient les outils d'avancement, pas propose/hors plan/lecture.

### Tests d'intégration

- [ ] `AtelierChatServiceJourneyTest` — tour du fil du sujet avec `set_subject_plan` → messages rattachés au focus ;
  tour sans outil du parcours → messages sans chantier ; tour avec `propose_guided_mode` seul → sans chantier.
- [ ] `AtelierMessageRepository.attachToChantier` (H2) — ne touche ni un autre compte ni un message déjà rattaché.

### Isolation workspace

- [x] Applicable — la mise à jour filtre `user_id` et `workspace_id` (test dédié).

---

## Dépendances

### Subfeatures bloquantes

- SF-295-02 (doctrine et outil `rouvrir_chantier`).

### Questions ouvertes impactées

Aucune.

---

## Notes et décisions

- Rattacher en fin de tour plutôt que pendant : le fil du tour (`turnChantier`) gouverne les clefs du tour vivant, le
  rejeu et le split ; il ne change pas en cours de tour.
- Le fil du sujet relit tous les messages (inchangé) ; le fil du chantier N relit désormais aussi les tours qui l'ont
  fait avancer depuis le fil du sujet.
