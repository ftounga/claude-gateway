# Cadrage F-288 — Le backend en modules

**Décision PO du 2026-12-06** : découper le backend en modules Maven pour qu'un changement dans un domaine ne
recompile et ne reteste que ce domaine et ce qui en dépend, en local ET en CI. **Un seul déploiement,
inchangé** : même image, même jar Spring Boot, mêmes migrations Liquibase, même configuration K8s. **Pas de
microservices.**

## 1. Mesure de départ (2026-12-07, `origin/main` fe542356)

### Tailles (production, `backend/src/main/java/fr/claudegateway/`)

| Paquet | Lignes | Fichiers | Part du temps de test CI* | Tests |
|---|---:|---:|---:|---:|
| atelier | 74 011 | 517 | 14,0 % | 2 899 |
| **jarvis** | **47 441** | **347** | **23,9 %** | 948 |
| radar | 16 068 | 152 | 4,7 % | 339 |
| runner | 15 641 | 159 | 6,7 % | 641 |
| governance | 15 523 | 145 | 1,5 % | 570 |
| quota | 7 033 | 78 | 5,8 % | 325 |
| teams | 6 615 | 62 | 17,5 % | 288 |
| mcp, billing, videos, pages, agent, mail, ai… | < 6 500 chacun | | | |
| **Total** | **≈ 245 000** | **2 160** | 1 168 s cumulés | 8 229 |

\* somme des « Time elapsed » par classe de test du run `main` 47707976845 (job backend : 11 min 03 de `verify`,
démarrages de contextes Spring compris). Script : analyse des imports et noms qualifiés (`fr.claudegateway.<paquet>`),
reproductible.

### Graphe des dépendances entre paquets (nombre de FICHIERS qui citent l'autre paquet)

- **Noyau de fait** (cité par presque tout) : `auth` (← 37 paquets), `shared`, `user`, `quota`, `billing`, `ai`,
  `agent`, `byok`, `admin`, `runner` (← 21 paquets), `atelier` (← 26 paquets).
- **Cycles** : il y en a beaucoup — `atelier ↔ runner` (24/22), `atelier ↔ governance` (6/28), `atelier ↔ jarvis`
  (2/69), `atelier ↔ teams`, `radar ↔ teams` (15/16), `quota ↔ billing`, `quota ↔ runner`, `shared → 24 paquets`.
  `atelier`, `runner`, `governance`, `quota`, `billing`, `teams`, `radar` forment un seul composant fortement connexe :
  **les séparer demanderait des dizaines d'inversions pour un gain faible** (radar + teams = 22 % du temps de test,
  mais `teams` est cité par `atelier`, `jarvis`, `stt`, `runner`, `dictation`, `speech`).
- **Jarvis est presque une feuille** : il dépend de 22 paquets (`atelier` 69 fichiers, `auth` 41, `runner` 33,
  `shared` 29…) mais **n'est cité que par 6 fichiers** hors de lui :

| Fichier hors jarvis | Ce qu'il cite de jarvis |
|---|---|
| `atelier/AtelierChatService` (≈ 10 000 lignes) | 21 classes : délégations, portrait, préférences, notes d'état, liens de fil, outils mail/agenda, budget, usage, notices (≈ 50 références, presque toutes en injection optionnelle par setter) |
| `account/AccountService` | 8 dépôts/services pour l'effacement d'un compte |
| `atelier/AtelierChatController` | `JarvisBudgetException` |
| `dictation/DictationController` | `JarvisUsageService` |
| `stt/stream/ElevenLabsStreaming…`, `stt/utterance/ElevenLabsUtterance…` | `JarvisSttStreamProperties`, `JarvisUtteranceProperties` |

Fermeture : ces 29 classes entraînent **188 des 347 classes jarvis** — les « descendre » dans le noyau n'a pas de
sens ; il faut **inverser** ces 6 dépendances (interfaces dans le noyau, implémentations dans jarvis).

- Tests : les 173 classes de test jarvis n'utilisent **aucun utilitaire de test** du reste du backend (aucune
  classe de `src/test` hors jarvis citée) ; elles ont besoin du profil `application-test.yml`. 5 tests hors jarvis
  citent jarvis (atelier ×3, stt ×2) — ils suivront l'inversion.
- Pas d'ArchUnit dans le projet.

## 2. Découpage décidé

```
pom.xml (racine, agrégateur — NOUVEAU, + mvnw)
├── backend/          claude-gateway-backend        le NOYAU : tout sauf jarvis — reste EN PLACE (aucun fichier déplacé)
├── backend-jarvis/   claude-gateway-backend-jarvis  Jarvis (dépend du noyau)
└── backend-app/      claude-gateway-backend-app     ASSEMBLAGE : le jar Spring Boot unique (dépend des deux)
```

Pourquoi ce découpage et pas plus fin :
- **Jarvis d'abord, et Jarvis seul pour commencer** : plus gros gain (24 % du temps de test, 47 k lignes, 173 classes
  de test) pour le plus petit coût (6 fichiers à inverser). Le reste du backend est un seul bloc cyclique ;
  le découper serait un chantier d'architecture, pas un découpage de build (cf. §6).
- **Le noyau reste dans `backend/`** : déplacer 2 000 fichiers vers `backend/core/` créerait un conflit de
  renommage sur chaque branche en cours (plusieurs agents livrent en parallèle) sans rien rapporter. Seuls les
  fichiers jarvis bougent, une fois.
- **La classe `ClaudeGatewayBackendApplication` reste dans le noyau** : les `@SpringBootTest` de chaque module la
  trouvent ; le module jarvis teste avec noyau + jarvis (= la prod), le noyau teste sans jarvis (ses beans
  n'en dépendent plus après inversion).

### Même artefact déployé — comment

`backend-app` ne contient pas de code : il **décompresse** les jars du noyau et de jarvis dans ses
`target/classes` (`maven-dependency-plugin:unpack-dependencies`, `fr.claudegateway` seulement) puis
`spring-boot:repackage` les **exclut** de `BOOT-INF/lib`. Le jar produit a donc **la même structure
qu'aujourd'hui** : `BOOT-INF/classes/` = toutes les classes et ressources (`application.yml`,
`db/changelog/**`, `governance/`, `pages/`, `jarvis/`…), `BOOT-INF/lib/` = les mêmes bibliothèques tierces, même
`Start-Class`. Preuve à chaque SF : liste triée des entrées du jar avant/après = identique (hors horodatage).
- **Liquibase** : le changelog maître et TOUTES les migrations restent dans `backend/src/main/resources` (le noyau),
  jarvis compris. Aucune migration ne bouge, aucun checksum ne change.
- **Dockerfile** : l'étape `build` copie `pom.xml` racine + `mvnw` + les trois modules, construit le réacteur et
  copie `backend-app/target/*.jar` en `app.jar`. `deploy2.sh` (hors dépôt) **ne change pas** : il appelle
  `docker build -f backend/Dockerfile .` depuis la racine.
- **K8s** : rien.

### Tests de contrat runner ↔ gateway

`scripts/contract-tests.sh` installe le noyau en jar de bibliothèque et scanne les DTO d'échange. Au moment
du déplacement de jarvis, le script installe aussi `backend-jarvis` et `contract-tests/pom.xml` en dépend (les
DTO d'échange jarvis restent scannés).

### CI (`.github/workflows/ci.yml`)

Le job « Changements » sort une zone par module :
- `backend/**` (noyau) touché → `./mvnw -B verify` sur tout le réacteur (noyau, jarvis, app) — tout dépend du noyau ;
- seulement `backend-jarvis/**` → `./mvnw -B install -DskipTests -pl backend-jarvis -am` (compilation du noyau, sans
  ses tests) puis `./mvnw -B verify -pl backend-jarvis,backend-app` ;
- toujours : tests de contrat si runner/backend touchés (inchangé).
Local : `./mvnw -q -pl backend-jarvis -am test-compile` puis tests ciblés `-pl backend-jarvis -Dtest=…`.

## 3. Sous-features (≤ 2 j chacune, ordre imposé)

| SF | Contenu | Artefact déployé |
|---|---|---|
| **SF-288-01** Réacteur Maven + module d'assemblage | `pom.xml` + `mvnw` racine (agrégateur), `backend-app` (unpack + repackage), `backend` ne fait plus le repackage ; Dockerfile, CI, `contract-tests.sh`, banc Jarvis, CLAUDE.md (commandes) | **Même contenu** (preuve : listing du jar identique) ; construit autrement |
| **SF-288-02** Inversions simples | `AccountService` → liste d'`AccountDataEraser` (interface noyau, une impl. par composant jarvis, ordre conservé) ; propriétés STT → paquet `stt` du noyau ; `DictationController` / `AtelierChatController` → interfaces noyau (`VoiceUsageRecorder`, exception de budget du noyau dont celle de jarvis hérite) | Inchangé (aucun changement fonctionnel) |
| **SF-288-03** Inversion `AtelierChatService` → port `JarvisAtelierPort` | Interface noyau couvrant les ≈ 20 usages (setters optionnels déjà en place → une seule injection optionnelle) ; helpers statiques purs appelés via le port ; tests atelier sur un faux port | Inchangé |
| **SF-288-04** Garde « le noyau ne cite pas jarvis » | Test du noyau qui échoue si un fichier hors `jarvis/` cite `fr.claudegateway.jarvis` (empêche toute régression entre 03 et 05) | Inchangé |
| **SF-288-05** Déplacement de jarvis dans `backend-jarvis` | `git mv` des sources, ressources propres, 173 classes de test ; test-jar du noyau (profil `application-test.yml`) ; contrat | **Même contenu** (listing identique) |
| **SF-288-06** CI et local par module + mesure | Zones par module dans `ci.yml`, règles V1/V2 mises à jour (`-pl`), mesure : durée CI d'une PR jarvis seule vs avant | Inchangé |

Chaque SF : cycle complet, CI verte au merge et sur `main` (V10), jar démarré en profil `dev` (H2) et
`/actuator/health` UP, listing du jar comparé.

## 4. Risques et parades

| Risque | Parade |
|---|---|
| Jar différent → comportement différent en prod | Unpack + exclusion : même structure ; listing comparé à chaque SF ; démarrage `dev` vérifié |
| Code du noyau qui découvre des beans jarvis par nom ou par classe (réflexion) | Recherche de `Class.forName`/noms de beans au moment de l'inversion ; la suite complète en CI (contexte complet dans `backend-app` et `backend-jarvis`) |
| Contextes Spring : un module de plus = des contextes en double | Mesure F-287 (`mesure-tests.sh`) relue à chaque SF ; même plafond `argLine` hérité |
| Agents en parallèle sur jarvis pendant SF-288-05 | Déplacement en une seule PR courte, rebasée juste avant merge ; renommage pur (git suit les renommages) |
| `cd backend && ./mvnw spring-boot:run` démarrerait SANS jarvis après SF-288-05 | Commandes CLAUDE.md mises à jour dès SF-288-01 (`./mvnw -pl backend-app -am spring-boot:run`) |

## 5. Gain attendu (à mesurer en SF-288-06)

PR qui ne touche que jarvis : la CI ne joue plus les ≈ 76 % de temps de test hors jarvis (noyau compilé sans
ses tests) → job backend estimé de ≈ 11 min à ≈ 4-5 min. En local : compilation et tests du seul module.
PR du noyau : inchangée (tout dépend du noyau).

## 6. Hors périmètre

- Découper le bloc cyclique `atelier / runner / governance / quota / billing / teams / radar` : chantier
  d'architecture (dizaines d'inversions), à rouvrir seulement si la mesure de SF-288-06 le justifie — candidat
  suivant mesuré : `radar + teams` (22 % du temps de test).
- Microservices, déploiement séparé, base séparée : exclus par la décision PO.
