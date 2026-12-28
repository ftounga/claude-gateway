#!/usr/bin/env bash
# F-307 / SF-307-02 — Preuve réelle du cas WSL : le VRAI montage du runner, dans un conteneur Ubuntu NU (aucun paquet
# installé, ni bibliothèque ni police), SANS réseau, WSL simulé et CLAUDE_TEAMS_CHROME_PATH pointant un chrome.exe.
#
# Usage : tools/video-toolchain/prove-bare-linux.sh [image]        (défaut ubuntu:24.04)
#
# Prérequis : docker, java ≥ 21, openssl, build-bundles.sh linux-x64 et build-browser.sh déjà lancés, dépendances
# Maven du runner en cache. Le portail local tourne dans un second conteneur, dont l'Ubuntu partage la boucle locale :
# ni l'un ni l'autre n'a d'autre interface. Manifestes signés par une clé d'ESSAI. MP4 et images : $PROVE_OUT.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
# shellcheck source=versions.env
source "$HERE/versions.env"
IMAGE="${1:-ubuntu:24.04}"
OUT="${VIDEO_TOOLCHAIN_OUT:-$HERE/out}"
WORK="${PROVE_OUT:-$(mktemp -d)}"
JDK="$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"

mkdir -p "$WORK/portal" "$WORK/root"
openssl genpkey -algorithm ed25519 -out "$WORK/test-key.pem" 2>/dev/null
openssl pkey -in "$WORK/test-key.pem" -pubout -out "$WORK/test-pub.pem"
for version in "$TOOLCHAIN_VERSION" "$BROWSER_VERSION"; do
  [ -f "$OUT/$version/linux-x64.tar.gz" ] || { echo "ERREUR : $OUT/$version/linux-x64.tar.gz absent." >&2; exit 2; }
  mkdir -p "$WORK/portal/$version"
  ln -f "$OUT/$version/linux-x64.tar.gz" "$WORK/portal/$version/" 2>/dev/null ||
    cp "$OUT/$version/linux-x64.tar.gz" "$WORK/portal/$version/"
  cp "$OUT/$version/manifest.json" "$WORK/portal/$version/"
  java "$HERE/SignToolchainManifest.java" "$WORK/test-key.pem" "$WORK/test-pub.pem" "$WORK/portal/$version/manifest.json"
done
: > "$WORK/chrome.exe"

"$REPO/runner/mvnw" -q -f "$REPO/runner/pom.xml" test-compile
PORTAL="$(docker run -d --rm --network none -v "$WORK/portal:/portal:ro" -v "$HERE/serve-local.py:/serve.py:ro" \
  python:3.12-alpine python3 /serve.py /portal 18765 jeton-essai)"
trap 'docker rm -f "$PORTAL" >/dev/null 2>&1 || true' EXIT

echo "== $IMAGE nu, sans réseau, utilisateur ordinaire"
set +e
docker run --rm --network "container:$PORTAL" --user "$(id -u):$(id -g)" \
  -v "$REPO:$REPO" -v "$HOME/.m2:$HOME/.m2" -v "$JDK:$JDK:ro" \
  -v "$WORK:$WORK" -v "$WORK/chrome.exe:/mnt/c/Chrome/chrome.exe:ro" \
  -e HOME="$WORK" -e JAVA_HOME="$JDK" -e PATH="$JDK/bin:/usr/bin:/bin" -e MAVEN_USER_HOME="$HOME/.m2" \
  -e WSL_DISTRO_NAME=Ubuntu -e CLAUDE_TEAMS_CHROME_PATH=/mnt/c/Chrome/chrome.exe \
  -e VIDEO_TOOLCHAIN_LIVE_PORTAL=http://127.0.0.1:18765/api -e VIDEO_TOOLCHAIN_LIVE_ROOT="$WORK/root" \
  -e VIDEO_TOOLCHAIN_LIVE_PUBKEY="$WORK/test-pub.pem" -e VIDEO_TOOLCHAIN_LIVE_TOKEN=jeton-essai \
  "$IMAGE" sh -c '
    echo "   bibliothèques et polices du système : $(find /lib /usr/lib -name "libnss3*" -o -name "libgbm*" -o -name "libatk*" | wc -l) / $(find /usr/share/fonts -type f 2>/dev/null | wc -l)"
    exec "$0" -o -B -f "$1" -Dmaven.repo.local="$2" -Duser.home="$HOME" test -Dtest=VideoToolchainLiveTest \
      -Dsurefire.failIfNoSpecifiedTests=false -DtrimStackTrace=false' \
  "$REPO/runner/mvnw" "$REPO/runner/pom.xml" "$HOME/.m2/repository"
RC=$?
set -e
echo "== Requêtes reçues par le portail local :"
docker logs "$PORTAL"
ls -la "$WORK/root/demo/renders/" 2>&1 || true
echo "== Dossier de travail : $WORK"
exit $RC
