#!/usr/bin/env bash
#
# F-287 / SF-287-01 — Mesure ce que coûte la suite de tests backend : contextes Spring démarrés, temps passé
# à les démarrer, mémoire maximale de chaque JVM de test (fork surefire).
#
# Pourquoi : chaque combinaison distincte de configuration de test (mocks, propriétés, classes de
# configuration imbriquées) démarre un contexte Spring COMPLET, gardé en cache dans la JVM (jusqu'à 32).
# Ce sont ces contextes qui font monter une JVM de test à 3-5 Go et qui, rejoués en local à plusieurs, ont
# provoqué les arrêts mémoire du poste (F-286). Sans chiffre, on ne sait ni si une modification en ajoute,
# ni si un plafond mémoire est sans perte.
#
# Usage :
#   scripts/mesure-tests.sh start  <dossier>          démarre l'échantillonneur mémoire (toutes les 2 s)
#   scripts/mesure-tests.sh report <dossier> <journal> arrête l'échantillonneur et écrit le bilan
#                                                      (sortie standard + $GITHUB_STEP_SUMMARY s'il existe)
# <journal> = la sortie complète de `mvnw verify` (les lignes « Started … in N seconds »).

set -uo pipefail

action="${1:-}"
dir="${2:-}"
[[ -n "$action" && -n "$dir" ]] || { echo "Usage : $0 start|report <dossier> [journal]" >&2; exit 2; }

case "$action" in
  start)
    mkdir -p "$dir"
    : > "$dir/rss.txt"
    # Les forks surefire se reconnaissent à leur jar d'amorce (surefirebooter*.jar). RSS en Kio.
    nohup bash -c "while :; do ps -C java -o pid=,rss=,args= | awk '/surefirebooter/ {print \$1, \$2}' >> '$dir/rss.txt'; sleep 2; done" \
      >/dev/null 2>&1 &
    echo $! > "$dir/sampler.pid"
    echo "Échantillonneur mémoire démarré (pid $(cat "$dir/sampler.pid"))."
    ;;
  report)
    journal="${3:-}"
    [[ -f "$dir/sampler.pid" ]] && kill "$(cat "$dir/sampler.pid")" 2>/dev/null
    {
      echo "### Mesure de la suite backend (F-287)"
      echo
      if [[ -n "$journal" && -f "$journal" ]]; then
        started="$(grep -a 'Started .* in [0-9.]* seconds' "$journal" || true)"
        n="$(printf '%s' "$started" | grep -c . || true)"
        secs="$(printf '%s\n' "$started" | grep -aoE 'in [0-9.]+ seconds' | awk '{s+=$2} END {printf "%.0f", s}')"
        echo "- Contextes Spring démarrés : **${n}** (${secs:-0} s cumulées de démarrage)"
        printf '%s\n' "$started" | sed -nE 's/.* INFO ([0-9]+) .*/\1/p' | sort | uniq -c \
          | awk '{printf "  - JVM %s : %s contextes\n", $2, $1}'
        total="$(grep -aE 'Total time:' "$journal" | head -1 | sed -E 's/.*Total time: *//')"
        echo "- Durée Maven (\`verify\` backend) : **${total:-?}**"
      fi
      if [[ -s "$dir/rss.txt" ]]; then
        echo "- Mémoire maximale (RSS) par JVM de test :"
        sort -k1,1 -k2,2n "$dir/rss.txt" | awk '{m[$1] = ($2 > m[$1] ? $2 : m[$1])} END {for (p in m) printf "  - JVM %s : %.0f Mo\n", p, m[p] / 1024}'
        awk '{if ($2 > m) m = $2} END {printf "- **Pic d'"'"'une JVM de test : %.0f Mo**\n", m / 1024}' "$dir/rss.txt"
      else
        echo "- Mémoire : aucun échantillon (aucun fork surefire vu)."
      fi
    } | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
    ;;
  *)
    echo "Action inconnue : $action" >&2; exit 2 ;;
esac
