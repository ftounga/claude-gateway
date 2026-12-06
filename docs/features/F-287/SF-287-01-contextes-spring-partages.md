# Mini-spec — F-287 / SF-287-01 Mesurer la suite, puis partager les configurations de test identiques

## Identifiant

`F-287 / SF-287-01`

## Feature parente

`F-287` — Moins de contextes Spring dans les tests

## Statut

`in-progress`

## Date de création

2026-12-06

## Branche Git

`feat/SF-287-01-contextes-spring-partages`

---

## Objectif

Mesurer à chaque CI ce que coûte la suite backend (contextes Spring, démarrage, mémoire par JVM), et faire
partager un même contexte aux classes de test dont la configuration ne diffère que par la forme, sans
affaiblir aucun test.

---

## Mesure AVANT (CI GitHub, `ubuntu-latest` 4 vCPU / 16 Go, surefire `forkCount=0.5C` = 2 forks)

| Indicateur | Valeur |
|---|---|
| Contextes Spring démarrés (lignes « Started … in ») | **100** (JVM 1 : 51, JVM 2 : 49) — run 47688830846 |
| Temps cumulé de démarrage des contextes | **662 s** (≈ 55 % du temps des deux forks) |
| Durée `mvnw verify` backend | 7 min 10 à 10 min 14 selon le run |
| Mémoire max d'une JVM de test (RSS) | voir « Mesure » ci-dessous (premier run instrumenté) |

Analyse statique des 337 classes `@SpringBootTest` : la grande majorité partage le contexte de base ; le
reste se répartit en ~70 clés de cache distinctes. Causes repérées :

1. **9 classes de l'Atelier** (`AccountGovernance`, `AtelierRecall`, `AtelierThreadContext`, `AtelierThreadCost`,
   `AtelierThreadHandoff`, `GovernanceProposal`, `NamedAgentCatalog`, `QuickAction`, `SkillCatalog`
   `…ApiIntegrationTest`) : mêmes annotations, et chacune une classe imbriquée `StubConfig` **identique**
   (`@Primary StubAiAgentProvider`) qu'aucune ne pilote. Classe imbriquée différente = contexte différent :
   **9 contextes pour une seule configuration.**
2. **~45 classes sans `@AutoConfigureMockMvc`** à côté de ~177 classes avec, toutes deux sur la configuration
   de base : l'annotation ajoute un personnaliseur de contexte → **2 contextes de base** au lieu d'un.
3. Combinaisons de `@MockitoBean` propres à une ou deux classes (≈ 40) : chacune justifiée par ce que la
   classe vérifie ; les réunir changerait le comportement d'autres classes (un bean réel devient un mock).
   **Non touchées** ici : le gain ne vaut pas le risque d'affaiblir un test (règle PO « justesse avant tout »).
4. Classes imbriquées `StubAIProvider` homonymes mais **différentes** d'une classe à l'autre : non fusionnées.

---

## Comportement attendu

### Cas nominal

1. `scripts/mesure-tests.sh` : `start` lance un échantillonneur (RSS des forks surefire toutes les 2 s) ;
   `report` écrit le bilan (contextes, secondes de démarrage, par JVM, durée Maven, pic mémoire par JVM)
   dans le résumé du run GitHub.
2. `ci.yml` (job Backend) : mesure à chaque exécution ; sortie Maven conservée par `tee` **avec pipefail**.
3. Configuration partagée `fr.claudegateway.agent.StubAiAgentProviderTestConfig` importée par les 9 classes
   (classes imbriquées supprimées) → un seul contexte.
4. `@AutoConfigureMockMvc` ajouté aux classes `@SpringBootTest` de la configuration de base qui ne l'ont pas
   (aucun effet sur ce qu'elles testent : il ne fait qu'ajouter le bean `MockMvc`) → un seul contexte de base.

### Cas d'erreur

| Situation | Comportement attendu |
|---|---|
| Un test change de résultat après regroupement | Regroupement annulé pour cette classe (elle garde sa configuration) |
| Échantillonneur sans échantillon | Le bilan le dit ; la CI ne casse pas pour une mesure |
| Maven échoue | Le job échoue (pipefail), le bilan est quand même écrit (`if: always()`) |

---

## Critères d'acceptation

- [ ] CA1 — Le résumé de chaque run CI backend affiche contextes, secondes de démarrage, durée, pic mémoire par JVM.
- [ ] CA2 — Les 9 classes Atelier importent `StubAiAgentProviderTestConfig` ; plus aucune `StubConfig` imbriquée identique.
- [ ] CA3 — Toutes les classes de la configuration de base portent `@AutoConfigureMockMvc`.
- [ ] CA4 — Aucun test supprimé, désactivé ou assoupli ; nombre de tests exécutés inchangé (8 190 backend).
- [ ] CA5 — Mesure APRÈS chiffrée (mêmes indicateurs), contextes en baisse, CI verte.

---

## Périmètre

### Hors scope (explicite)

- Plafond mémoire (`-Xmx`) et `spring.test.context.cache.maxSize` : SF-287-02, décidés sur la mesure.
- Fusion de combinaisons de mocks différentes (risque d'affaiblir un test).
- Toute modification du code de production.

---

## Contraintes de validation

Sans objet.

---

## Technique

Aucun endpoint, table ou migration. Fichiers : `scripts/mesure-tests.sh` (nouveau), `.github/workflows/ci.yml`,
`backend/src/test/java/fr/claudegateway/agent/StubAiAgentProviderTestConfig.java` (nouveau), les 9 classes
Atelier, les classes de base sans `@AutoConfigureMockMvc`.

---

## Plan de test

- Unitaire : `scripts/mesure-tests.sh` joué sur le journal d'un run réel (100 contextes, 662 s retrouvés).
- Intégration : en local, les 9 classes Atelier ensemble (tests ciblés) ; suite complète = CI de la PR (CA4, CA5).
- Isolation utilisateur : inchangée — les tests d'isolation existants sont rejoués tels quels.

---

## Préoccupations transversales

Aucune (Auth / tenant / plans / navigation : non).

---

## Dépendances

F-286 (CI sur PR) — Terminée.

---

## Notes et décisions

- **Contexte partagé = état partagé** : seules des classes qui ne pilotent pas le stub sont regroupées.
- **Mesure APRÈS** : renseignée dans la PR et l'étape 6.
