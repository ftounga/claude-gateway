# Mini-spec — [F-286 / SF-286-03] Tests instables : causes réelles trouvées et corrigées

## Identifiant
`F-286 / SF-286-03` — complément de F-286 (décision PO du 2026-12-06 : « les pipelines GitHub doivent être TOUJOURS verts »).

## Feature parente
`F-286` — La suite complète tourne sur GitHub, pas sur le poste

## Statut
`in-review`

## Date de création
2026-12-07

## Branche Git
`feat/SF-286-03-tests-instables`

---

## Objectif
Chaque échec non reproductible vu sur les 40 derniers runs GitHub a sa cause réelle prouvée et corrigée de façon déterministe, sans affaiblir aucun test.

## Revue des 40 derniers runs (2026-12-06)

| Run | Branche | Échec | Cause | État |
|---|---|---|---|---|
| 47702031004 (**push main**, SF-285-03) | main | `JarvisFastBrainServiceTest.anUngroundedNumber…:639` | UUID tiré au hasard : l'identifiant du sujet entre dans ce que le cerveau rapide « sait », la garde d'ancrage y cherche les nombres ; un UUID contenant « 42 » ancrait « 42 tickets » | Corrigé par SF-287-01 (UUID sans chiffre) — **reproduit ici** : avec `…42aa` le test échoue à la même assertion (`expected: DELEGATE`), sans, il passe |
| 47699006996, 47697431410 | PR / main | `JarvisFastBrainApiIntegrationTest.aTurnWarm…:187` | L'appel de pré-chauffage cherché en position fixe | Corrigé par SF-287-01 |
| 47699006996 | PR | `AsyncJobQueueIntegrationTest.workerRuns` délai | Place rendue après DONE | Corrigé par SF-287-01 |
| 47697775157, 47693280443, 47688830846 | PR | `ClientMailDeposit.duplicates / msgAccepted`, `ClientMailIgnore` | **Tous les contextes Spring d'une JVM de test partagent la même base H2** ; le `AsyncJobWorker` réel (`app.jobs.enabled` vrai par défaut, scrutation 2 s) de chaque contexte en cache prenait les travaux déposés par un autre | Contourné par SF-286-01/287-01 (prendre toute la file) — **cause corrigée ici** |
| 47705560295, 47688830846 | PR | runner `MomentsWorkerTest.letat_survit…:182` (NoSuchElement), `TeamsRecordingToolsTest` | `Files.move(…, REPLACE_EXISTING)` **sans** `ATOMIC_MOVE` : la JVM efface la cible puis renomme ; une relecture concurrente trouve l'état absent | **Corrigé ici** (MomentsJobStore, CaptureStore, RenderJob) |
| 47701769918 | PR (matrice de mesure SF-287-02) | OutOfMemoryError | Variante `-Xmx1536m` SANS cache réduit — essai volontaire, rejeté par la mesure | Sans objet |
| 47690546878, 47688830846 (frontend F-176) , 47688714355 | PR SF-286-01 | contrat `SubmitRequest`, specs F-176, sortie `$GITHUB_OUTPUT` | Défauts réels révélés par la 1ʳᵉ CI | Corrigés dans SF-286-01 |
| 47713751907, 47713934970 (les 2 PR de cette série, à 23:07-23:14 UTC) | PR | `JarvisCostApiIntegrationTest.theAccountSeesItsOwnCostsInEurosOnly:51`, `JarvisAccessCardsIntegrationTest.accessesRead:153`, `JarvisConversationIntegrationTest.bySpeaker:105` — rouges **deux fois de suite, même relancés** | **Fenêtre de nuit** : entre minuit à Paris et minuit UTC (23 h-minuit UTC l'hiver), « aujourd'hui » à Paris ≠ jour UTC. (1) `JarvisCostService` lisait le jour à Paris des lignes datées par l'horloge UTC de `JarvisUsageService` → 0 € « aujourd'hui » chaque nuit (**défaut produit**) ; (2) `JarvisAccessCards` : `exp.toLocalDate()` gardait le décalage UTC d'un jeton alors qu'« aujourd'hui » est à Paris → « expire dans 2 j » au lieu de 3 (**défaut produit**) ; (3) le test conversation calculait « hier » en UTC | **Corrigé ici** : lecture au jour de l'écriture (`LocalDate.now(clock)`), jour d'échéance à Paris (`parisDay`), « hier » du test à Paris. Tests unitaires à horloge figée à 23:30 UTC ajoutés ; classes rejouées vertes en local à 23:28 UTC (dans la fenêtre) |
| 47702108089, 47697549380 | main | `cancelled` | `concurrency` : un run de main en attente est remplacé par le suivant | Traité en SF-286-04 |

## Comportement attendu

### Cas nominal
- Runner : l'état d'un travail (moments, capture, rendu vidéo) est réécrit par renommage **atomique** ; un lecteur concurrent voit l'ancien ou le nouvel état, jamais « rien ».
- Tests backend : `app.jobs.enabled: false` dans `application-test.yml` (comme les 15 autres travailleurs déjà éteints en test) ; les tests pilotent la file eux-mêmes (`queue.claim`, `worker.drain`). Les 4 `@MockitoBean AsyncJobWorker` et les 2 `properties = "app.jobs.enabled=false"` devenus inutiles sont retirés → moins de combinaisons de contexte.

### Cas d'erreur
| Situation | Comportement attendu |
|---|---|
| Système de fichiers sans renommage atomique | `AtomicMoveNotSupportedException` (IOException) → déjà absorbée : l'état en mémoire reste juste, seule la reprise après redémarrage est perdue (comportement inchangé, et `VideoJob` faisait déjà ainsi) |
| Un test a besoin du travailleur réel | Il le construit lui-même (`new AsyncJobWorker(queue, handlers, true)`, cf. `AsyncJobQueueIntegrationTest`) |

## Critères d'acceptation
- [x] `MomentsJobStoreTest` (nouveau) : 0 lecture « absente » pendant 2 000 réécritures ; **rouge sans le correctif** (5 898 absences mesurées), vert avec.
- [x] Reproduction de la cause JarvisFastBrain documentée (UUID `…42…` → rouge ; UUID sans chiffre → vert).
- [x] Tests clientmail / jarvis.state.sync / shared.jobs / ClientEmail verts en local sans mock du travailleur.
- [ ] Suite complète verte sur la CI de la PR ; nombre de contextes Spring ≤ avant (91).

## Plan de test
- Unitaire runner : `MomentsJobStoreTest` (concurrence écriture/lecture).
- Intégration backend ciblée : `ClientMail*IntegrationTest`, `ClientMeetingsIntegrationTest`, `JarvisStateSync*IntegrationTest`, `AsyncJobQueueIntegrationTest`, `CaptureReadJobIntegrationTest`, `ClientEmailApiIntegrationTest`, `JarvisFastBrainServiceTest`.
- Suite complète : CI de la PR (backend + runner + contrats).
- Isolation utilisateur : inchangée (aucun code de production backend touché).

## Impact
- Tables / endpoints / composants : aucun changement fonctionnel. Runner : 3 écritures d'état. Backend : configuration de **test** seulement.
- Artefact déployé backend : **inchangé**. Runner : comportement identique, renommage atomique.

## Préoccupations transversales
Aucune (ni auth, ni tenant, ni quotas, ni routing).

## Hors périmètre
- Garde-fou « test instable » dans la CI et règle « main rouge » → SF-286-04.
- Base H2 distincte par contexte : inutile une fois les travailleurs éteints (le partage de base reste, mais plus aucun processus de fond n'y écrit à la place d'un test).
