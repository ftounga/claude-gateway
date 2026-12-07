# Contexte de build : la RACINE du dépôt (il faut `backend/` ET `runner/`).
#   docker build -f backend/Dockerfile .
#
# Le binaire du runner (F-38) est empaqueté dans l'image : sans lui, `GET /runner/download`
# répond 404 et l'écran d'appairage propose un téléchargement qui échoue — personne ne peut
# installer de runner sans construire le jar à la main.

# ---- Build du runner (F-38) ----
FROM eclipse-temurin:21-jdk-alpine AS runner-build
WORKDIR /runner

COPY runner/.mvn/ .mvn/
COPY runner/mvnw runner/pom.xml ./
RUN ./mvnw dependency:go-offline -q

COPY runner/src/ src/
# Version réelle du runner (F-111 / SF-111-01) : numéro du pom + date de construction + COMMIT.
# Le commit ne se devine pas depuis l'image (le dépôt git n'y entre pas) : il est passé par
#   docker build --build-arg RUNNER_COMMIT=$(git rev-parse --short HEAD) …
# Sans lui, la version reste exacte et ordonnée (numéro + date), le commit vaut `inconnu`.
ARG RUNNER_COMMIT=inconnu
RUN ./mvnw clean package -DskipTests -q -Drunner.commit=${RUNNER_COMMIT}

# Signature du runner (F-111 / SF-111-03). Les runners installés ne démarrent une nouvelle version
# que si sa signature Ed25519 est valide pour la clé publique qu'ils embarquent
# (runner/src/main/resources/update-signing-public-key.pem). La clé PRIVÉE n'entre jamais dans le
# dépôt ni dans une couche de l'image : elle est montée le temps de cette seule instruction, par un
# secret de construction.
#
#   docker build --secret id=runner_signing_key,src=<fichier PEM de la clé privée> -f backend/Dockerfile .
#
# Sans clé, la construction ÉCHOUE par défaut : une image qui servirait un runner non signé ne
# pourrait mettre aucun poste à jour, et on ne s'en apercevrait qu'au premier clic. Pour une
# construction locale explicite : --build-arg REQUIRE_RUNNER_SIGNATURE=false (manifeste `signed:
# false`, aucune signature, aucune version installable servie).
COPY runner/build-tools/ build-tools/
COPY runner/release-notes.txt ./
ARG REQUIRE_RUNNER_SIGNATURE=true
RUN --mount=type=secret,id=runner_signing_key \
    if [ -s /run/secrets/runner_signing_key ]; then \
        java build-tools/SignRunnerUpdate.java sign /run/secrets/runner_signing_key \
            target/claude-runner.jar src/main/resources/update-signing-public-key.pem \
            release-notes.txt target/update; \
    elif [ "$REQUIRE_RUNNER_SIGNATURE" = "false" ]; then \
        echo "AVERTISSEMENT : runner NON signé (REQUIRE_RUNNER_SIGNATURE=false) — aucune mise à jour d'un clic ne sera servie par cette image." >&2; \
        java build-tools/SignRunnerUpdate.java unsigned target/claude-runner.jar release-notes.txt target/update; \
    else \
        echo "ERREUR : clé de signature du runner absente. Fournissez-la par" >&2; \
        echo "  docker build --secret id=runner_signing_key,src=<fichier PEM> -f backend/Dockerfile ." >&2; \
        echo "(clé : AWS Secrets Manager, claude-gateway/runner-update-signing-key), ou construisez" >&2; \
        echo "explicitement sans signature : --build-arg REQUIRE_RUNNER_SIGNATURE=false." >&2; \
        exit 1; \
    fi

# Paquet autonome Windows (F-44 / SF-44-01) : le runner AVEC sa propre JVM, pour les postes où
# aucun Java 21 n'est installable — le cas rencontré chez un client le 2026-09-07 (poste
# d'entreprise en Java 8, pas de droits administrateur).
#
# Construit ICI, sur Linux : `jlink` sait cibler Windows si on lui donne les `jmods` du JDK
# Windows. Aucune machine Windows, aucune matrice d'intégration continue.
COPY runner/package-windows.sh ./
RUN apk add --no-cache curl zip unzip tar \
    && ./package-windows.sh target/claude-runner.jar target

# Paquets autonomes macOS (F-44 / SF-44-03), une archive par architecture. Même technique croisée
# depuis Linux : aucune machine Apple. Deux archives et non une, parce qu'un poste Mac d'entreprise
# verrouillé peut être Intel — et que c'est précisément le poste qu'on ne renouvelle pas.
#
# .tar.gz et non .zip : le zip perdrait le bit exécutable de runtime/bin/java et du lanceur.
COPY runner/package-macos.sh ./
RUN ./package-macos.sh target/claude-runner.jar target aarch64 \
    && ./package-macos.sh target/claude-runner.jar target x64

# Relais local `px` (F-59 / SF-59-01) : la gateway sert elle-même le remède au proxy à
# authentification. L'assistant (F-55) le faisait télécharger depuis GitHub, souvent bloqué PAR
# CATÉGORIE sur un poste d'entreprise — l'utilisateur avait alors besoin du relais pour sortir, et
# d'une sortie pour l'obtenir. Le domaine de la gateway, lui, est forcément autorisé.
#
# Version amont FIGÉE, somme SHA-256 vérifiée, et notice MIT vérifiée : le script échoue plutôt que
# de laisser construire une image qui redistribuerait `px` sans sa licence. `cntlm` (GPL) n'est PAS
# empaqueté — l'assistant continue d'y renvoyer par lien.
COPY runner/package-relay.sh ./
RUN ./package-relay.sh windows target \
    && ./package-relay.sh macos-aarch64 target \
    && ./package-relay.sh linux-x64 target

# ---- Compagnon Android de Jarvis (F-232 / SF-232-04) ----
# L'APK est construit ICI et signé v1 + v2 par la clé de release, montée le temps d'UNE instruction par
# deux secrets de construction (jamais dans une couche, jamais dans le dépôt) :
#
#   docker build --secret id=jarvis_keystore,src=<keystore PKCS12> \
#                --secret id=jarvis_signing_env,src=<fichier JARVIS_SIGNING_*=…> -f backend/Dockerfile .
#
# (clé : AWS Secrets Manager, claude-gateway/jarvis-companion-signing — cf. android/jarvis-companion/README.md).
# Sans ces secrets, l'image se construit SANS compagnon (avertissement) : la gateway ne sert alors rien et
# l'écran Jarvis n'affiche aucun lien. À l'inverse du runner, rien d'autre n'en dépend.
# Debian (glibc) et non alpine : aapt2 du SDK Android exige la glibc.
FROM eclipse-temurin:17-jdk-jammy AS jarvis-build
ENV ANDROID_HOME=/opt/android-sdk
RUN apt-get update -q && apt-get install -y -q --no-install-recommends unzip curl && rm -rf /var/lib/apt/lists/* \
    && curl -fsSLo /tmp/clt.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip \
    && echo "2d2d50857e4eb553af5a6dc3ad507a17adf43d115264b1afc116f95c92e5e258  /tmp/clt.zip" | sha256sum -c - \
    && mkdir -p "$ANDROID_HOME/cmdline-tools" && unzip -q /tmp/clt.zip -d "$ANDROID_HOME/cmdline-tools" \
    && mv "$ANDROID_HOME/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest" && rm /tmp/clt.zip \
    && yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses >/dev/null \
    && "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platforms;android-34" "build-tools;34.0.0" >/dev/null
WORKDIR /jarvis
# Wrapper et scripts Gradle d'abord : la distribution Gradle (somme SHA-256 épinglée) et le plugin Android
# restent en cache tant qu'ils ne changent pas.
COPY android/jarvis-companion/gradlew android/jarvis-companion/settings.gradle \
     android/jarvis-companion/build.gradle android/jarvis-companion/gradle.properties ./
COPY android/jarvis-companion/gradle/ gradle/
COPY android/jarvis-companion/app/build.gradle app/
RUN ./gradlew --no-daemon -q help
COPY android/jarvis-companion/app/src/ app/src/
COPY android/jarvis-companion/build-release.sh ./
# JARVIS_SIGNING=on (posé par deploy2.sh avec les secrets) : la clé est EXIGÉE, son absence fait échouer la
# construction. L'ARG entre dans la clé de cache — le contenu d'un secret, lui, n'y entre pas : sans lui, une
# étape construite sans clé serait réutilisée telle quelle par une construction qui en fournit une.
ARG JARVIS_SIGNING=off
RUN --mount=type=secret,id=jarvis_keystore --mount=type=secret,id=jarvis_signing_env \
    mkdir -p /out \
    && if [ -s /run/secrets/jarvis_keystore ] && [ -s /run/secrets/jarvis_signing_env ]; then \
        ./build-release.sh /run/secrets/jarvis_keystore /run/secrets/jarvis_signing_env /out; \
    elif [ "$JARVIS_SIGNING" = "on" ]; then \
        echo "ERREUR : JARVIS_SIGNING=on mais secrets jarvis_keystore / jarvis_signing_env absents." >&2; \
        exit 1; \
    else \
        echo "AVERTISSEMENT : clé du compagnon Jarvis absente — image construite SANS compagnon Android." >&2; \
        echo "  --secret id=jarvis_keystore,src=… --secret id=jarvis_signing_env,src=… (README du compagnon)" >&2; \
        echo "absent" > /out/AUCUN-COMPAGNON; \
    fi

# ---- Build du backend ----
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /app

# F-288 — le backend est un réacteur Maven (pom.xml racine) : `backend/` (le noyau) + `backend-app/`
# (l'assemblage : LE jar Spring Boot, même contenu et même structure qu'avant le découpage).
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
COPY backend/pom.xml backend/
COPY backend-jarvis/pom.xml backend-jarvis/
COPY backend-app/pom.xml backend-app/
# Les dépendances tierces sont celles du noyau ; l'assemblage n'en a pas d'autres (go-offline sur le réacteur
# échouerait : le noyau n'est pas encore construit quand l'assemblage le réclame).
RUN ./mvnw -pl backend dependency:go-offline -q

COPY backend/src/ backend/src/
# F-288 / SF-288-05 — Jarvis, module à part ; ses classes rejoignent BOOT-INF/classes/ dans backend-app.
COPY backend-jarvis/src/ backend-jarvis/src/
RUN ./mvnw clean package -DskipTests -q

# ---- Run stage ----
FROM eclipse-temurin:21-jre-alpine AS run
WORKDIR /app

RUN addgroup -S appgroup && adduser -S appuser -G appgroup
USER appuser

COPY --from=build /app/backend-app/target/claude-gateway-backend-app-*.jar app.jar
# Servi par GET /runner/download quand APP_RUNNER_JAR_PATH pointe ce chemin.
COPY --from=runner-build /runner/target/claude-runner.jar claude-runner.jar
# Mise à jour du runner (F-111 / SF-111-03) : jar, empreinte, signature et manifeste, servis par
# GET /runner/update/** depuis <dossier du jar>/runner-update (app.runner.update-dir).
COPY --from=runner-build /runner/target/update/ runner-update/
# Paquet autonome Windows (F-44), servi à côté du jar — il ne le remplace pas.
COPY --from=runner-build /runner/target/claude-runner-windows-x64.zip claude-runner-windows-x64.zip
# Paquets autonomes macOS (F-44 / SF-44-03), servis à côté des deux autres.
COPY --from=runner-build /runner/target/claude-runner-macos-aarch64.tar.gz claude-runner-macos-aarch64.tar.gz
COPY --from=runner-build /runner/target/claude-runner-macos-x64.tar.gz claude-runner-macos-x64.tar.gz
# Relais local `px` (F-59), servi par GET /runner/relay/*. La notice MIT voyage AVEC les archives :
# c'est la condition de leur redistribution, et le service refuse de les servir sans elle.
COPY --from=runner-build /runner/target/px-v0.11.0-windows-amd64.zip px-v0.11.0-windows-amd64.zip
COPY --from=runner-build /runner/target/px-v0.11.0-mac-arm64.tar.gz px-v0.11.0-mac-arm64.tar.gz
COPY --from=runner-build /runner/target/px-v0.11.0-linux-glibc-x86_64.tar.gz px-v0.11.0-linux-glibc-x86_64.tar.gz
COPY --from=runner-build /runner/target/px-LICENSE.txt px-LICENSE.txt
# Compagnon Android de Jarvis (F-232 / SF-232-04) : APK signé + version.properties, servis par
# GET /runner/download/android — seulement si l'empreinte du certificat est configurée
# (APP_JARVIS_COMPANION_SIGNING_CERT_SHA256, ConfigMap). Dossier vide de tout APK sans clé à la construction.
COPY --from=jarvis-build /out/ jarvis/
ENV APP_JARVIS_COMPANION_APK_PATH=/app/jarvis/jarvis-compagnon.apk

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "app.jar"]
