# Mini-spec — [F-288 / SF-288-05] Jarvis dans son module Maven `backend-jarvis`

## Identifiant / parente / statut
`F-288 / SF-288-05` — F-288 « Le backend en modules » — `in-review` — 2026-12-07 — branche `feat/SF-288-05-module-jarvis`

## Objectif
Jarvis (347 classes, 174 classes de test) quitte le noyau pour `backend-jarvis/`. Le noyau compile et se teste sans
lui, et le jar déployé garde le même contenu.

## Comportement attendu
- **Déplacement pur** (`git mv`, 538 renommages, aucun contenu modifié) :
  - `jarvis/` main et test ;
  - les 3 tests d'`AtelierChatService` qui branchent Jarvis (`…VoiceTurnTest`, `…JarvisThreadPromptTest`,
    `…BudgetTest`) ;
  - les 2 tests qui appellent `/api/jarvis/pieces` (`DiagramRender*IntegrationTest`) ;
  - les références du test de payload (`golden/sf-288-03`).
- **Les ressources ne bougent pas** : `jarvis/*.json`, migrations Liquibase, `application*.yml` restent dans le noyau.
  Mêmes chemins dans le jar, et aucun checksum Liquibase ne change.
- **`backend-jarvis/pom.xml`** :
  - dépend du noyau, sans bibliothèque tierce propre ;
  - tests : test-jar du noyau (`StubAiAgentProvider`, `application-test.yml`…) et les mêmes bibliothèques de test ;
  - mêmes réglages surefire (`0.5C`, `-Xmx1536m`, cache de contextes à 8).
- **Noyau** : publie son test-jar (rien de déployé).
- **`backend-app`** : décompresse aussi `backend-jarvis` dans `BOOT-INF/classes/` (sans `META-INF/**`).
- **Autour du code** :
  - Dockerfile : copie `backend-jarvis/` ;
  - CI : zone backend élargie, rapports et « Tests instables » des deux modules ;
  - `.gitignore`, `CLAUDE.md` : commandes de démarrage, puisque `cd backend && spring-boot:run` démarre désormais le
    noyau sans Jarvis ;
  - outils `jarvis-stt-bench`.
- **Garde** : le noyau ne doit plus avoir de dossier `jarvis/`. Elle arrête une branche parallèle qui ajouterait un
  fichier sous l'ancien chemin.

### Cas d'erreur
| Situation | Comportement |
|---|---|
| Une branche ouverte avant le déplacement modifie un fichier Jarvis | git suit le renommage ; la modification atterrit dans `backend-jarvis/` |
| Une branche ouverte avant le déplacement AJOUTE un fichier sous l'ancien chemin | `NoyauNeCitePasJarvisTest.leNoyauNaPlusDeDossierJarvis` échoue, avec le chemin cible dans le message |
| Le noyau cite Jarvis | Erreur de compilation (le noyau ne voit plus Jarvis) |

## Critères d'acceptation
- [x] **Jar identique** : 4 540 entrées, mêmes noms, mêmes CRC, même compression (MANIFEST, `classpath.idx`, 803
  classes Jarvis comprises). Seule différence : le descripteur Maven embarqué du noyau
  (`META-INF/maven/…/claude-gateway-backend/pom.xml`), qui change parce que le pom du noyau gagne le test-jar ; le
  code ne le lit pas. Comparaison faite sur le jar construit en local et sur celui construit par le `Dockerfile`.
- [x] Jar démarré en `dev` : santé identique (tout UP sauf `mail`, comme avant). Mêmes 159 dépôts JPA, mêmes 370
  lignes de journal Jarvis au démarrage ; `/api/jarvis/pieces` répond (401, donc la route existe).
- [x] Tests ciblés verts dans les deux modules :
  - noyau : contexte complet **sans** Jarvis, `AccountServiceTest`, garde ;
  - Jarvis : test de payload SF-288-03 (12 scénarios), `JarvisCostApiIntegrationTest`, `DiagramRenderApiIntegrationTest`,
    `RenderCountsTest`, `AtelierChatServiceVoiceTurnTest`.
- [ ] Suite complète verte sur la CI de la PR, puis CI de `main` (V10).

## Plan de test
Suite complète des deux modules en CI ; comparaison du jar (critère ci-dessus) ; démarrage `dev`. Aucun test modifié,
sauf la garde, qui gagne une règle. Isolation `user_id` : code inchangé.

## Impact
- **Artefact déployé** : construit autrement (un module de plus), **contenu identique** (preuve ci-dessus).
- Même image, même Liquibase, même K8s.
- `deploy2.sh` inchangé : il construit toujours depuis la racine avec `-f backend/Dockerfile`.
- Aucune table, aucun endpoint.

## Hors périmètre
CI par module et mesure du gain (SF-288-06).
