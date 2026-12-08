#!/usr/bin/env bash
#
# F-289 / SF-289-04 — GARDE CI du mode « appareils approuvés » sur le RENDU SERVI par le nginx du frontend.
#
# La leçon de F-110 : vérifier ce que nginx SERT, pas le composant. Ce script lance le nginx RÉEL de l'image
# (même `nginx.conf`, même commande que le Dockerfile) devant un faux backend qui joue la garde :
#   - cookie `__Host-cg_d=ok`  → 204 (appareil approuvé, ou mode désactivé) ;
#   - sinon                    → 404 (mode actif, sans badge).
# La racine statique contient le VRAI `src/index.html` (titre, description, og:*) et le vrai `robots.txt`.
#
# Il ÉCHOUE si une réponse sans badge :
#   - n'est pas, octet pour octet, la 404 intégrée de nginx `server_tokens off` (la même que NeutralNotFound) ;
#   - contient le nom ou la description de l'application, une balise og:, un script, un manifest, un favicon ;
#   - ou si robots.txt n'interdit pas tout.
# Et il vérifie l'inverse : avec le badge, la vraie page est servie (sinon le test ne prouverait rien).
#
# Usage : frontend/scripts/garde-mode-prive.sh   (exige docker)
set -euo pipefail

FRONT="$(cd "$(dirname "$0")/.." && pwd)"
RUN="cg-garde-$$"
NET="$RUN-net"
PORT="${CG_GARDE_PORT:-18089}"
WORK="$(mktemp -d)"
FAILS=0

cleanup() {
    docker rm -f "$RUN-nginx" "$RUN-backend" >/dev/null 2>&1 || true
    docker network rm "$NET" >/dev/null 2>&1 || true
    rm -rf "$WORK"
}
trap cleanup EXIT

fail() { echo "ÉCHEC : $*" >&2; FAILS=$((FAILS + 1)); }

# --- La racine statique : les vraies métadonnées, et des fichiers qui nomment l'application. -------------------
mkdir -p "$WORK/html/vad" "$WORK/backend"
cp "$FRONT/src/index.html" "$WORK/html/index.html"
cp "$FRONT/src/index.html" "$WORK/html/partage.html"
cp "$FRONT/public/robots.txt" "$FRONT/public/sitemap.xml" "$FRONT/public/manifest.webmanifest" \
   "$FRONT/public/favicon.ico" "$WORK/html/"
echo 'console.log("NG Portal — passerelle professionnelle vers Claude");' > "$WORK/html/main.js"
echo 'console.log("NG Portal");' > "$WORK/html/chunk-ABC123.js"
echo '{"configVersion":1,"appData":{"name":"NG Portal"}}' > "$WORK/html/ngsw.json"
echo 'export const x = "NG Portal";' > "$WORK/html/vad/vad.mjs"
grep -q 'NG Portal' "$WORK/html/index.html" || { echo "index.html ne contient plus « NG Portal » : adapter la garde" >&2; exit 2; }

# --- Le faux backend : il ne connaît que /api/hello (la cible de la sous-requête de nginx). ---------------------------------------------
cat > "$WORK/backend/stub.py" <<'PY'
from http.server import BaseHTTPRequestHandler, HTTPServer

class Gate(BaseHTTPRequestHandler):
    def do_GET(self):
        ok = self.path == "/api/hello" and "__Host-cg_d=ok" in (self.headers.get("Cookie") or "")
        ok = ok and bool(self.headers.get("X-Forwarded-For"))
        self.send_response(204 if ok else 404)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def log_message(self, *args):
        pass

HTTPServer(("0.0.0.0", 8080), Gate).serve_forever()
PY

docker network create "$NET" >/dev/null
docker run -d --name "$RUN-backend" --network "$NET" -v "$WORK/backend:/app:ro" python:3.12-alpine \
    python /app/stub.py >/dev/null
docker run -d --name "$RUN-nginx" --network "$NET" -p "127.0.0.1:$PORT:80" \
    -e BACKEND_URL="http://$RUN-backend:8080" \
    -v "${CG_GARDE_NGINX_CONF:-$FRONT/nginx.conf}:/etc/nginx/templates/default.conf.template:ro" \
    -v "$WORK/html:/usr/share/nginx/html:ro" \
    nginx:alpine /bin/sh -c "envsubst '\${BACKEND_URL}' < /etc/nginx/templates/default.conf.template > /etc/nginx/conf.d/default.conf && nginx -g 'daemon off;'" \
    >/dev/null

for _ in $(seq 1 50); do
    curl -s -o /dev/null "http://127.0.0.1:$PORT/robots.txt" && break
    sleep 0.2
done

# La 404 intégrée de nginx, server_tokens off (CRLF) — identique à NeutralNotFound.BODY côté backend.
NEUTRAL="$WORK/neutral.html"
printf '<html>\r\n<head><title>404 Not Found</title></head>\r\n<body>\r\n<center><h1>404 Not Found</h1></center>\r\n<hr><center>nginx</center>\r\n</body>\r\n</html>\r\n' > "$NEUTRAL"

FORBIDDEN='NG Portal|Claude|claude|passerelle|og:|<script|manifest|favicon|description'

expect_neutral() {
    local path="$1"
    local body="$WORK/body" headers="$WORK/headers"
    local code
    code="$(curl -s -D "$headers" -o "$body" -w '%{http_code}' "http://127.0.0.1:$PORT$path")"
    [[ "$code" == "404" ]] || fail "$path sans badge : statut $code (404 attendu)"
    cmp -s "$body" "$NEUTRAL" || fail "$path sans badge : le corps n'est pas la 404 neutre de nginx"
    if grep -Eq "$FORBIDDEN" "$body"; then fail "$path sans badge : le corps nomme l'application"; fi
    if grep -Eiq '^(set-cookie|x-frame-options|cache-control):' "$headers"; then
        fail "$path sans badge : en-tête applicatif présent"
    fi
    if grep -Eiq '^server: nginx/' "$headers"; then fail "$path sans badge : version de nginx exposée"; fi
}

for path in / /index.html /main.js /chunk-ABC123.js /ngsw.json /manifest.webmanifest /favicon.ico \
            /sitemap.xml /vad/vad.mjs /p/abc123 /chat /settings/appareils /oauth2/authorization/google \
            /login/oauth2/code/google /inexistant; do
    expect_neutral "$path"
done

robots="$(curl -s "http://127.0.0.1:$PORT/robots.txt")"
[[ "$robots" == $'User-agent: *\nDisallow: /' ]] || fail "robots.txt sans badge : « Disallow: / » attendu, reçu : $robots"

# Avec le badge : la vraie page (sinon la garde ne prouverait rien).
with_badge="$(curl -s -H 'Cookie: __Host-cg_d=ok' "http://127.0.0.1:$PORT/")"
grep -q 'NG Portal' <<<"$with_badge" || fail "avec badge : index.html non servi"
code="$(curl -s -o /dev/null -w '%{http_code}' -H 'Cookie: __Host-cg_d=ok' "http://127.0.0.1:$PORT/robots.txt")"
[[ "$code" == "200" ]] || fail "avec badge : robots.txt statut $code"
grep -q 'Allow' <(curl -s -H 'Cookie: __Host-cg_d=ok' "http://127.0.0.1:$PORT/robots.txt") \
    || fail "avec badge : robots.txt d'origine non servi"

# Backend injoignable : fermé par défaut.
docker stop "$RUN-backend" >/dev/null
expect_neutral /
code="$(curl -s -o /dev/null -w '%{http_code}' -H 'Cookie: __Host-cg_d=ok' "http://127.0.0.1:$PORT/")"
[[ "$code" == "404" ]] || fail "backend injoignable : statut $code (404 attendu)"

if (( FAILS > 0 )); then
    echo "Garde du mode privé : $FAILS échec(s)." >&2
    exit 1
fi
echo "Garde du mode privé : OK (statique sans badge = 404 neutre de nginx ; robots fermé ; badge = page servie)."
