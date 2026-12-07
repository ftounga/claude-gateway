# Mini-spec — [F-288 / SF-288-06] CI et tests locaux par module, et mesure du gain

## Identifiant / parente / statut
`F-288 / SF-288-06` — F-288 « Le backend en modules » — `done` — 2026-12-07 — branche `feat/SF-288-06-ci-par-module`

## Objectif
Une PR qui ne touche que Jarvis (`backend-jarvis/`) ou l'assemblage (`backend-app/`) ne rejoue plus la suite du
noyau en CI. Le gain est mesuré sur au moins 3 runs de chaque sorte.

## Comportement attendu
- **`ci.yml`, job « Changements »** : nouvelle sortie `noyau`.
  - Elle vaut vrai si un de ces chemins est touché : `backend/`, `pom.xml` racine, `mvnw`, `.mvn/`, `runner/`,
    `contract-tests/`, `scripts/contract-tests.sh`.
  - En cas de doute (déclenchement manuel, appel par un déploiement, `ci.yml` modifié, diff illisible), tout est
    joué, `noyau` compris.
- **Job backend** :
  - **`noyau` vrai** : réacteur complet, comme avant (`./mvnw verify` : noyau, puis Jarvis, puis assemblage).
  - **`noyau` faux** : le noyau est compilé et installé **sans ses tests** (`install -DskipTests -pl backend`), puis
    `verify -pl backend-jarvis,backend-app` joue les tests de Jarvis et vérifie l'assemblage du jar.
  - Tests de contrat runner ↔ gateway : seulement si `noyau` est vrai. Les contrats vivent dans le noyau, et Jarvis
    ne les touche pas.
  - Reste inchangé : rejeu des tests instables (V11), mesure F-287, rapports.
- **`testing-strategy.md`, V1** : la commande locale désigne le module, soit
  `./mvnw -q test -pl backend-jarvis -am -Dtest=… -Dsurefire.failIfNoSpecifiedTests=false` pour Jarvis, soit
  `-pl backend` pour le noyau.

### Cas d'erreur
| Situation | Comportement |
|---|---|
| PR noyau + Jarvis | `noyau` vrai : réacteur complet |
| PR Jarvis seul qui casse un test du noyau | Impossible : le noyau ne voit pas Jarvis (SF-288-04/05, garde) |
| Push sur `main` d'un commit Jarvis seul | Même règle que la PR, sur le diff du push |
| Déploiement (`workflow_call`) | Tout est joué, comme avant |

## Critères d'acceptation
- [x] Une PR Jarvis seule : job backend sans les tests du noyau ni les contrats, et assemblage vérifié.
- [x] Une PR noyau : réacteur complet, comme avant.
- [x] Mesure (durée du job backend) : ≥ 3 runs « Jarvis seul » contre ≥ 3 runs complets, médiane et étendue
  publiées dans la PR. Pas de conclusion sur un seul échantillon. L'écart 510 s / 732 s des runs complets précédents
  est revérifié.

## Mesure (job « Backend », secondes, runners GitHub)
| Série | Runs | Médiane | Étendue |
|---|---|---|---|
| Avant F-288 (un module, suite complète) | 510, 514, 519, 557, 565, 583, 585, 591, 641, 650, 662, 714, 719, 726, 732, 758 | 616 | 510–758 |
| Après SF-288-05, réacteur complet (PR noyau, `ci.yml`) | 818, 801, 605, 670 | ≈ 735 | 605–818 |
| Après SF-288-06, **Jarvis seul** (PR jetable #1879, 3 tentatives) | 315, 321, 272 | **315** | 272–321 |

- PR Jarvis seule : **−57 %** contre le réacteur complet actuel, −49 % contre l'avant-F-288.
- L'écart 510 s / 732 s relevé précédemment est dans la dispersion normale (±20 %) : du bruit, pas une régression.
- Contrepartie à surveiller : une PR du noyau semble plus lente qu'avant (+19 % de médiane, 4 runs seulement).
  Jarvis démarre ses propres contextes Spring dans un fork séparé. À reconfirmer sur plus de runs avant d'agir.

## Plan de test
- Validation locale du chemin « Jarvis seul » : `install -DskipTests -pl backend` puis `verify -pl backend-app`.
  Le jar produit doit être identique (empreinte).
- En CI :
  - la PR elle-même modifie `ci.yml`, donc tout est joué ;
  - une PR jetable qui ne touche que `backend-jarvis/` exerce le nouveau chemin, et est relancée 3 fois pour la
    mesure.
- Aucun code applicatif touché ; isolation `user_id` sans objet.

## Impact
`ci.yml`, `testing-strategy.md`. Aucun artefact déployé, aucune table, aucun endpoint.

## Hors périmètre
Découper le noyau davantage (cadrage F-288 §6 : à rouvrir seulement si la mesure le justifie).
