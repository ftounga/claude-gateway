# SF-279-04 — Les tests de la page Admin connaissent les jauges Anthropic/Bedrock

**Feature parente** : F-279 · **Type** : correctif de test · **Estimation** : < 1 h

## Objectif
Rendre verts les 3 tests de `AdminComponent` cassés par SF-279-02 (`this.cost.providers is not a function`).

## Comportement
- Nominal : le double `AdminCostService` du spec Admin expose `providers()` ; il répond 403, la carte « Les deux pots » reste masquée (même convention que `admin-cost.component.spec`).
- Erreur : aucun changement de code de production.

## Critères d'acceptation
- [x] `src/app/admin/**/*.spec.ts` : 112/112 verts.
- [x] Aucun fichier hors `admin.component.spec.ts` modifié (hors cette mini-spec).

## Plan de test
Unitaires : suite `src/app/admin/**`. Intégration / isolation utilisateur : non applicable (test seul).

## Impact
Composants : `admin.component.spec.ts`. Tables / endpoints : aucun. Préoccupations transversales : aucune.

## Hors périmètre
Déconnexion du navigateur headless pendant les specs `jarvis/` (sujet distinct).
