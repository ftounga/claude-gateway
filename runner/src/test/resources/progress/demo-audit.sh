#!/usr/bin/env bash
# Démonstration de la convention CG_PROGRESS (F-293) en bash : un « audit » de N comptes qui publie son avancement.
# Usage : demo-audit.sh [N] [pause_s]
set -u
N="${1:-5}"
PAUSE="${2:-0.2}"

P="${CG_PROGRESS_DIR:-$HOME/.claude-gateway/progress}/demo-audit.jsonl"
mkdir -p "$(dirname "$P")"
# Git Bash : $$ est un pid MSYS ; le vrai pid Windows est dans /proc/$$/winpid.
PID=$(cat /proc/$$/winpid 2>/dev/null || echo $$)
progress() { printf '%s\n' "$1" >> "$P"; }

progress "{\"name\":\"Audit de démonstration\",\"total\":$N,\"unit\":\"comptes\",\"pid\":$PID}"
for i in $(seq 1 "$N"); do
  progress "{\"done\":$((i - 1)),\"step\":\"Compte $i\"}"
  echo "audit du compte $i"
  sleep "$PAUSE"
done
progress "{\"done\":$N,\"state\":\"done\",\"exit\":0,\"msg\":\"$N comptes audités\"}"
