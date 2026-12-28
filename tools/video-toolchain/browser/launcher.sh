#!/bin/sh
# F-307 / SF-307-02 — Lance le chrome-headless-shell du paquet avec SES bibliothèques et SES polices.
# Les deux variables ne valent que pour ce processus : Node et ffmpeg ne les voient jamais.
here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd) || exit 127
LD_LIBRARY_PATH="$here/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
FONTCONFIG_FILE="$here/fonts.conf"
export LD_LIBRARY_PATH FONTCONFIG_FILE
exec "$here/browser/chrome-headless-shell" "$@"
