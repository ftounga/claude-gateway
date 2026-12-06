# Mini-spec — [F-288 / SF-288-01] Réacteur Maven + module d'assemblage

## Identifiant / parente / statut
`F-288 / SF-288-01` — F-288 « Le backend en modules » — `in-review` — 2026-12-07 — branche `feat/SF-288-01-reacteur-maven`

## Objectif
Poser le réacteur Maven (pom racine) et le module d'assemblage `backend-app` qui produit LE jar déployé, sans
rien changer à ce qui est déployé : même contenu de jar, même ordre du chemin de classes, mêmes migrations.

## Comportement attendu

### Cas nominal
- `pom.xml` racine (agrégateur, `packaging pom`) : modules `backend` (noyau, en place) et `backend-app`.
  `mvnw` + `.mvn/` à la racine (copie du wrapper du backend).
- `backend/` : `spring-boot:repackage` produit son jar exécutable **à côté** (`classifier exec`) ; le jar principal
  redevient une bibliothèque (compilable par les futurs modules et par les tests de contrat).
- `backend-app/` : décompresse `claude-gateway-backend-…-exec.jar` tel quel puis le réempaquette avec SON manifeste,
  jars imbriqués stockés (`recompressAddedZips=false`), sans descripteur Maven. Les modules extraits (SF-288-05)
  y seront ajoutés sous `BOOT-INF/classes/`.
- `backend/Dockerfile` : construit le réacteur, copie `backend-app/target/claude-gateway-backend-app-*.jar` en `app.jar`.
  `deploy2.sh` et `backend.yml` inchangés (ils appellent ce Dockerfile depuis la racine).
- CI : `./mvnw -B -ntp verify` depuis la racine (noyau puis assemblage) ; zone backend étendue à `backend-app/`,
  `pom.xml`, `mvnw`, `.mvn/`.
- Banc Jarvis (`frontend/scripts/banc-jarvis-voix/lancer.sh`) et CLAUDE.md : jar assemblé.

### Pourquoi pas « décompresser le jar de bibliothèque + repackage dans backend-app »
Essayé d'abord : contenu identique, mais **l'ordre du chemin de classes change** (`classpath.idx`) et avec lui
10 « gagnants » de doublons entre bibliothèques (`commons-logging` ↔ `spring-jcl` pour 5 classes `LogFactory`,
`mailcap.default`/`mimetypes.default` `javax.activation` ↔ `jakarta.activation`…). Rejeté : comportement
potentiellement différent en prod. Le montage retenu réutilise le `classpath.idx` du noyau, inchangé.

### Cas d'erreur
| Situation | Comportement |
|---|---|
| `./mvnw -pl backend-app package` sans le noyau dans le réacteur ni installé | Échec Maven explicite (artefact `exec` introuvable) — construire depuis la racine |
| Un futur module apporte une bibliothèque tierce | Elle manquerait à `BOOT-INF/lib/` : interdit (écrit dans `backend-app/pom.xml`), vérifié à SF-288-05 |
| `go-offline` sur tout le réacteur dans Docker | Échouerait (noyau pas encore construit) : limité à `-pl backend` |

## Critères d'acceptation
- [x] Jar assemblé vs jar d'avant (`origin/main`) : **4 530 entrées, CRC identiques** sauf `META-INF/maven/…/pom.xml`
  (le pom a changé) ; `MANIFEST.MF`, `classpath.idx`, `layers.idx`, toutes les classes, ressources et bibliothèques
  identiques octet pour octet ; jars imbriqués `Stored`.
- [x] Le jar assemblé démarre en profil `dev` (H2) : `Started … in 39 s`, 294 changesets Liquibase (= avant),
  santé identique à celle du jar d'avant (db/ping/ssl/liveness/readiness UP ; `mail` DOWN dans les deux, sans SMTP local).
- [x] `docker build --target build -f backend/Dockerfile .` : construit, jar de 4 530 entrées.
- [ ] Suite complète verte sur la CI de la PR (réacteur depuis la racine) + tests de contrat.

## Plan de test
- Comparaison des jars (CRC par entrée, `classpath.idx`, gagnants des classes en double).
- Démarrage réel des deux jars, même environnement, `/api/actuator/health`.
- Étape `build` de l'image Docker.
- CI de la PR : suite complète + contrats. Isolation utilisateur : aucun code applicatif touché.

## Impact
Aucune table, aucun endpoint, aucun code Java. **Artefact déployé : construit autrement, contenu identique**
(preuve ci-dessus). Préoccupations transversales : aucune.

## Hors périmètre
Extraction de jarvis (SF-288-05), inversions (02/03), CI sélective par module (06).
