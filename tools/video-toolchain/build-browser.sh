#!/usr/bin/env bash
# F-307 / SF-307-02 — Fabrique le paquet « navigateur Linux du rendu » (linux-x64) servi par le portail.
#
# Usage : tools/video-toolchain/build-browser.sh
#
# À lancer sur une machine Linux x64 qui a internet (GNU tar, gzip, unzip, dpkg-deb, sha256sum, file, curl, node,
# ldd, objdump). Rien n'est envoyé nulle part : tools/video-toolchain/out/<BROWSER_VERSION>/ ; la publication est le
# travail de upload-bundles.sh --browser.
#
# Contenu : chrome-headless-shell (lanceur), browser/ (Chrome for Testing), lib/ (toutes ses bibliothèques hors glibc,
# Ubuntu 20.04), fonts/ + fonts.conf, licenses/, bundle.json. Aucun lien : le runner les refuse.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=versions.env
source "$HERE/versions.env"
CACHE="${VIDEO_TOOLCHAIN_CACHE:-$HERE/.cache}"
WORK="${VIDEO_TOOLCHAIN_WORK:-$HERE/work}"
OUT="${VIDEO_TOOLCHAIN_OUT:-$HERE/out}/$BROWSER_VERSION"
STAGE="$WORK/browser-linux-x64"
DEBS="$WORK/browser-debs"
UBUNTU="${UBUNTU_MIRROR:-http://archive.ubuntu.com/ubuntu}"

for tool in curl tar gzip unzip dpkg-deb sha256sum file node ldd objdump; do
  command -v "$tool" >/dev/null || { echo "ERREUR : « $tool » est requis." >&2; exit 2; }
done

# Télécharge une fois dans le cache ; l'empreinte est vérifiée à chaque fabrication.
fetch() {
  local url="$1" name="$2" expected="$3" actual
  [ -n "$expected" ] || { echo "ERREUR : pas d'empreinte épinglée pour $name." >&2; exit 3; }
  if [ ! -f "$CACHE/$name" ]; then
    curl -fsSL --retry 3 -o "$CACHE/$name.tmp" "$url"
    mv "$CACHE/$name.tmp" "$CACHE/$name"
  fi
  actual="$(sha256sum "$CACHE/$name" | awk '{ print $1 }')"
  if [ "$actual" != "$expected" ]; then
    rm -f "$CACHE/$name"
    echo "ERREUR : empreinte inattendue pour $name ($actual ≠ $expected)." >&2
    exit 3
  fi
}

rm -rf "$STAGE" "$DEBS"
mkdir -p "$CACHE" "$OUT" "$STAGE/lib" "$STAGE/fonts" "$STAGE/licenses" "$DEBS"

# 1. chrome-headless-shell, la version épinglée par hyperframes.
zip="chrome-headless-shell-$CHROME_VERSION-linux64.zip"
fetch "https://storage.googleapis.com/chrome-for-testing-public/$CHROME_VERSION/linux64/chrome-headless-shell-linux64.zip" \
  "$zip" "$(awk -v n="$zip" '$2 == n { print $1 }' "$HERE/upstream.sha256")"
unzip -q "$CACHE/$zip" -d "$WORK/browser-unzip.$$"
mv "$WORK/browser-unzip.$$/chrome-headless-shell-linux64" "$STAGE/browser"
rm -rf "$WORK/browser-unzip.$$"
chmod -R u+rwX,go+rX "$STAGE/browser"
cp "$STAGE/browser/LICENSE.headless_shell" "$STAGE/licenses/chrome-headless-shell"

# 2. Paquets Ubuntu : bibliothèques, polices, copyrights.
while read -r sha path; do
  case "$sha" in ''|'#'*) continue ;; esac
  name="$(basename "$path")"
  fetch "$UBUNTU/$path" "$name" "$sha"
  dpkg-deb -x "$CACHE/$name" "$DEBS"
done < "$HERE/browser/libs.sha256"
for doc in "$DEBS"/usr/share/doc/*/copyright; do
  cp -L "$doc" "$STAGE/licenses/$(basename "$(dirname "$doc")")"
done
find "$DEBS" -type f -name '*.ttf' -exec cp {} "$STAGE/fonts/" \;

# 3. Les bibliothèques nécessaires, et elles seules, chacune sous le nom que le chargeur demande (aucun lien). Les
#    modules NSS sont ouverts par nom à l'exécution : ldd ne les voit pas, ils sont ajoutés d'office.
GLIBC='^(ld-linux-x86-64|libc|libm|libdl|libpthread|librt|libresolv|libutil)\.so\.'
find_lib() { find "$DEBS" -name "$1" | head -1; }
pending=(libsoftokn3.so libfreebl3.so libfreeblpriv3.so libnssckbi.so)
needed_by() { objdump -p "$1" | awk '/NEEDED/ { print $2 }'; }
while IFS= read -r so; do pending+=("$so"); done < <(
  for f in "$STAGE"/browser/chrome-headless-shell "$STAGE"/browser/*.so "$STAGE"/browser/*.so.*; do needed_by "$f"; done)
while [ ${#pending[@]} -gt 0 ]; do
  so="${pending[0]}"
  pending=("${pending[@]:1}")
  if [[ "$so" =~ $GLIBC ]] || [ -e "$STAGE/lib/$so" ] || [ -e "$STAGE/browser/$so" ]; then continue; fi
  src="$(find_lib "$so")"
  [ -n "$src" ] || { echo "ERREUR : $so n'est dans aucun paquet de browser/libs.sha256." >&2; exit 4; }
  cp -L "$src" "$STAGE/lib/$so"
  chmod 644 "$STAGE/lib/$so"
  while IFS= read -r dep; do pending+=("$dep"); done < <(needed_by "$STAGE/lib/$so")
done
cp -L "$(find_lib libfreeblpriv3.chk)" "$(find_lib libsoftokn3.chk)" "$STAGE/lib/" 2>/dev/null || true

# 4. Lanceur, polices, identité.
cp "$HERE/browser/launcher.sh" "$STAGE/chrome-headless-shell"
chmod 755 "$STAGE/chrome-headless-shell" "$STAGE/browser/chrome-headless-shell"
cp "$HERE/browser/fonts.conf" "$STAGE/fonts.conf"
cat > "$STAGE/bundle.json" <<JSON
{
  "kind": "video-browser",
  "version": "$BROWSER_VERSION",
  "platform": "linux-x64",
  "chrome": "$CHROME_VERSION"
}
JSON

# 5. Contrôles : aucun lien, architecture, et rien d'autre que la glibc n'est demandé hors du paquet.
[ -z "$(find "$STAGE" -type l | head -1)" ] || { echo "ERREUR : liens dans le paquet." >&2; exit 5; }
while IFS= read -r -d '' f; do
  kind="$(file -b "$f")"
  case "$kind" in
    ELF*) echo "$kind" | grep -q "ELF 64-bit LSB .*x86-64" || { echo "ERREUR : $f : $kind" >&2; exit 6; } ;;
  esac
done < <(find "$STAGE" -type f -print0)
outside="$(LD_LIBRARY_PATH="$STAGE/lib" ldd "$STAGE/browser/chrome-headless-shell" "$STAGE"/lib/*.so* |
  awk '/=>/ && ($0 ~ /not found/ || index($3, "'"$STAGE"'") != 1) { print $1 }' | sort -u | grep -Ev "$GLIBC" || true)"
[ -z "$outside" ] || { echo "ERREUR : bibliothèques prises hors du paquet : $outside" >&2; exit 6; }
glibc="$(for f in "$STAGE/browser/chrome-headless-shell" "$STAGE"/browser/*.so* "$STAGE"/lib/*.so*; do objdump -T "$f"; done |
  grep -o 'GLIBC_[0-9.]*' | sort -uV | tail -1)"
echo "  $(ls "$STAGE/lib" | wc -l) bibliothèques embarquées ; demande au plus $glibc"

# 6. Archive reproductible, puis manifeste.
tar --sort=name --owner=0 --group=0 --numeric-owner --mtime='2026-01-01 00:00:00Z' --format=pax \
  --pax-option=exthdr.name=%d/PaxHeaders/%f,delete=atime,delete=ctime \
  -C "$STAGE" -cf - bundle.json chrome-headless-shell fonts.conf browser lib fonts licenses |
  gzip -n -9 > "$OUT/linux-x64.tar.gz.tmp"
mv "$OUT/linux-x64.tar.gz.tmp" "$OUT/linux-x64.tar.gz"
node - "$OUT" "$BROWSER_VERSION" "$CHROME_VERSION" <<'NODE'
const fs = require('fs'), path = require('path'), crypto = require('crypto');
const [out, version, chrome] = process.argv.slice(2);
const bytes = fs.readFileSync(path.join(out, 'linux-x64.tar.gz'));
const sha256 = crypto.createHash('sha256').update(bytes).digest('hex');
const manifest = { kind: 'video-browser', version, chrome, builtAt: new Date().toISOString(),
  bundles: { 'linux-x64': { file: 'linux-x64.tar.gz', sha256, size: bytes.length } } };
fs.writeFileSync(path.join(out, 'manifest.json'), JSON.stringify(manifest, null, 2) + '\n');
// Un manifeste réécrit invalide toute signature précédente.
fs.rmSync(path.join(out, 'manifest.json.sig'), { force: true });
console.log(`Manifeste : ${path.join(out, 'manifest.json')}\n  linux-x64  ${sha256}  ${(bytes.length / 1048576).toFixed(1)} Mo`);
NODE
