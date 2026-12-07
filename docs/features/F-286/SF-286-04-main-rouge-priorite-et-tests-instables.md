# Mini-spec — [F-286 / SF-286-04] `main` rouge = priorité absolue ; tests instables signalés

## Identifiant
`F-286 / SF-286-04` — complément de F-286 (décision PO du 2026-12-06 : « les pipelines GitHub doivent être TOUJOURS verts »).

## Statut
`in-review` — branche `feat/SF-286-04-main-rouge-priorite` — 2026-12-07

## Objectif
Qu'aucun rouge ne reste sur `main` (règle de travail opposable) et qu'un test instable soit vu au lieu de passer inaperçu ou de faire tomber `main` par hasard.

## Comportement attendu

### Cas nominal
1. **Règle V10** (`testing-strategy.md`, reprise dans `ai-skills/autonomous-delivery-wave.md`, les agents backend/frontend/qa/orchestrateur/review, la review et la release checklist) : après chaque merge, l'auteur attend la CI du push sur `main` (`gh run list --branch main --workflow CI --limit 1` + `gh run watch <id> --exit-status`) ; rouge → PR de correctif immédiate avant toute autre tâche ; jamais de nouvelle subfeature sur un `main` rouge.
2. **Règle V11 + garde-fou** : la CI rejoue une fois un test en échec (`-Dsurefire.rerunFailingTestsCount=1`, backend et runner, **CI seulement** — le local reste strict). Un test qui échoue puis passe est marqué `flaky` par surefire ; `scripts/tests-instables.sh` l'écrit dans le résumé du run et pose une annotation `Test instable` (visible dans `gh run view <id>` et sur la PR). Le build reste vert (pas de mail pour un hasard), le test reste à corriger dans la foulée.
3. **`concurrency` de `main` : un groupe par commit.** Le groupe unique par branche faisait annuler un run de `main` en attente (2 `cancelled` le 2026-12-06) : un commit restait sans verdict. Les PR gardent l'annulation du run précédent.

### Cas d'erreur
| Situation | Comportement |
|---|---|
| Test qui échoue deux fois | Build rouge, comme avant (la relance ne masque pas un vrai rouge) |
| Rapports surefire absents (build cassé avant les tests) | Le script n'écrit « aucun » et rend 0 ; le verdict reste celui de Maven |
| XML illisible | Ignoré (rend 0) |

## Critères d'acceptation
- [x] `scripts/tests-instables.sh` : un `<flakyFailure>` → annotation + ligne au résumé ; aucun → « aucun » (essayé localement sur un XML fabriqué).
- [x] `ci.yml` valide (YAML) ; backend et runner jouent `-Dsurefire.rerunFailingTestsCount=1` et l'étape « Tests instables » en `if: always()`.
- [x] Règle V10/V11 présente dans testing-strategy, skill de vague, 5 agents, review + release checklist.
- [ ] CI de la PR verte (ci.yml modifié ⇒ tout est joué) ; résumé du run montre « Tests instables (backend) : … ».

## Plan de test
- Script : XML fabriqué (1 flaky, 1 vert) + dossier absent.
- Intégration : la CI de cette PR elle-même (ci.yml touché ⇒ toutes les zones jouées).

## Impact
Aucun code applicatif ; aucun artefact déployé modifié. Préoccupations transversales : aucune.

## Hors périmètre
- Relance des tests frontend (Karma n'a pas d'équivalent simple) — un rouge frontend reste un rouge.
- Notification mail : réglage GitHub du PO, inchangé.
