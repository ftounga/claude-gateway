# Mini-spec — [F-295 / SF-295-05] Mesure J+7 des chantiers à la demande

## Identifiant
`F-295 / SF-295-05`

## Feature parente
`F-295` — Les chantiers à la demande (cadrage, D10)

## Statut
`in-review`

## Date de création
2026-12-09

## Branche Git
`feat/SF-295-05-mesure-j7`

---

## Objectif
Mesurer, avant et après F-295, l'allègement (propositions, chantiers ouverts, hors plan, rattachement) **et** la
justesse (erreurs d'outil, tours non aboutis, corrections), sur l'endpoint admin existant.

## Comportement attendu

### Cas nominal
`GET /api/admin/journeys/measure` (existant) renvoie en plus :
- `window.chantiers` : `proposalsByMotif` (LONG / RISQUE / sans motif), `userMessages`, `attachedMessages`
  (+ `attachedPercent`), `turns`, `unfinishedTurns` (stop_cause ≠ « réponse rendue »), `corrections`
  (lexique figé sur les messages de l'utilisateur) ;
- `openChantiersNow` : les chantiers ouverts à l'instant ;
- deux notes : allègement (propositions, hors plan, fermés/rouverts, % rattaché) et justesse (non aboutis,
  corrections, avant/après).

Les requêtes SQL équivalentes sont dans `docs/ops/F-295-mesure-chantiers.md`.

### Cas d'erreur
Inchangés : 403 hors admin, 400 si la date pivot est illisible.

## Critères d'acceptation
- [ ] CA1 — propositions comptées par motif ; celles d'avant F-295 sont comptées « sans motif ».
- [ ] CA2 — messages rattachés, tours non aboutis et corrections comptés sur la fenêtre, sous `user_id`.
- [ ] CA3 — `openChantiersNow` est présent dans le JSON.
- [ ] CA4 — un autre compte n'entre dans aucun compte.

## Périmètre — hors scope
Aucun écran, puisque l'endpoint admin existe déjà. Aucun seuil d'alerte automatique.

## Technique
- Endpoint : inchangé (`/api/admin/journeys/measure`).
- Tables lues : `subject_journey_events`, `atelier_messages`, `atelier_turn_measures`, `subject_journey_chantiers`,
  `runner_audit`.
- Migration : non applicable.
- Préoccupations transversales : aucune.

## Plan de test
- Intégration `JourneyMeasureIntegrationTest.measuresChantiersOnDemand` (H2 + Liquibase) couvre CA1, CA2 et CA4 ;
  `adminOnly` couvre CA3.
- Isolation : des données d'un second compte sont insérées et ne doivent pas être comptées.

## Dépendances
SF-295-01 (motif dans le détail des propositions), SF-295-02 (événements de fermeture et de réouverture).
