# Mini-spec — [F-286 / SF-286-05] Course sur les en-têtes du relais ; distribution Maven en cache

## Identifiant / parente / statut
`F-286 / SF-286-05` — F-286 « CI GitHub » — `in-review` — 2026-12-07 — branche `feat/SF-286-05-relais-course-entetes`

## Objectif
Supprimer deux causes réelles de rouge observées après SF-286-03/04 : une course en production sur le relais entre pods,
et un raté réseau qui met main au rouge sans rapport avec le code.

## Causes (prouvées)

| Échec | Cause réelle | Preuve |
|---|---|---|
| `RunnerRelayStreamIntegrationTest:121` « Le pair est injoignable » (PR #1867, run du 06/12 23:48) | Côté pod qui sert le relais : `HeaderWriterFilter` (Spring Security) écrit ses en-têtes **après** la chaîne, sur le fil du conteneur, « si la réponse n'est pas encore validée ». Le `StreamingResponseBody` écrit et valide la réponse **en même temps** sur un fil asynchrone → course sur les en-têtes Tomcat, `NullPointerException: MimeHeaderField.getName()`, flux perdu. **Bug produit** (relais entre pods en prod), pas seulement un test. | Bytecode de `HeaderWriterFilter` 6.5.0 (écriture dans le `finally`) ; journal du run (NPE à 1 ms de l'entrée du relais) ; banc jetable 16 fils × 6 000 appels : **1 appel perdu, 9 NPE** avant ; **0 NPE sur 12 000 appels** après |
| main rouge sur `ca29972c` (run 47719834001) | `wget` de `apache-maven-3.9.16-bin.zip` en échec : la distribution du wrapper (`~/.m2/wrapper`) n'est pas couverte par `cache: maven`, retéléchargée à chaque run | Journal du run (aucun test lancé) ; relance du job |

## Correctifs
- `RelaySecurityConfig` (chaîne `/internal/**` seulement) : `HeaderWriterFilter.setShouldWriteHeadersEagerly(true)` —
  les en-têtes sont posés avant la chaîne, plus aucune écriture concurrente. `cacheControl` désactivé sur cette chaîne :
  écrit tôt, celui de Spring Security se serait ajouté au `no-store` du contrôleur ; écrit tard, il s'effaçait devant
  lui. **En-têtes servis inchangés** (le test `t4` qui vérifie `Cache-Control: no-store` l'a montré).
- `ci.yml` : `actions/cache` sur `~/.m2/wrapper` (jobs backend et runner).

## Critères d'acceptation
- [x] Tests du relais verts (`Runner*Relay*`, `AtelierRelay*`, `Relay*` : 55 tests), `t4` compris (en-têtes inchangés).
- [x] Banc de course : 0 NPE après correctif (12 000 appels concurrents) contre 9 NPE / 1 appel perdu avant (6 000).
- [ ] CI de la PR verte, puis CI de main verte (V10).

## Plan de test
Tests existants inchangés, aucun affaibli. Le banc de course est jetable (16 fils, coûteux, non déterministe) : il n'est
pas versionné ; le test d'intégration existant reste la garde, `rerunFailingTestsCount` signale toute réapparition.

## Impact
**Artefact déployé modifié** : la chaîne de sécurité du port interne de relais (8081, jamais exposé publiquement). Aucune
table, aucun endpoint, aucune configuration. Préoccupation transversale **Auth / Principal** : non — la chaîne reste
`permitAll` derrière `RunnerRelayAuthFilter` (secret partagé), inchangé ; composants vérifiés : `RunnerRelayController`
(`/internal/runner/*`), `AtelierRelayController` (`/internal/atelier/*`).

## Hors périmètre
La chaîne principale (SSE des tours) : même famille de risque possible, non observée ; à traiter seulement sur preuve.
