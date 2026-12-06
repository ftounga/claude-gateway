#!/usr/bin/env bash
#
# tests-instables.sh — F-286 / SF-286-04 : rendre VISIBLE tout test instable joué par la CI.
#
# La CI rejoue une fois un test en échec (`-Dsurefire.rerunFailingTestsCount=1`). Un test qui échoue puis
# passe sans changement est INSTABLE : surefire le marque <flakyFailure>/<flakyError> dans ses rapports XML.
# Le build reste vert (le mail « pipeline failed » ne part pas pour un hasard), MAIS ce script :
#   - écrit chaque test instable dans le résumé du run ($GITHUB_STEP_SUMMARY) ;
#   - pose une annotation ::warning title=Test instable:: visible dans `gh run view <id>` et sur la PR.
# Un test instable reste un défaut à corriger IMMÉDIATEMENT (testing-strategy.md, règle V11) : la relance ne
# le masque pas, elle évite seulement qu'un hasard bloque `main`.
#
# Usage : scripts/tests-instables.sh <zone> <dossier surefire-reports> [<dossier>…]
# Sortie : toujours 0 (le verdict est porté par le build Maven, pas par ce rapport).

set -uo pipefail

zone="${1:?zone attendue (backend, runner…)}"
shift
summary="${GITHUB_STEP_SUMMARY:-/dev/stdout}"
found=0
lines=""

for dir in "$@"; do
    [[ -d "$dir" ]] || continue
    while IFS= read -r file; do
        # Chaque <testcase …> qui contient un <flakyFailure> ou <flakyError>.
        while IFS= read -r name; do
            [[ -n "$name" ]] || continue
            found=$((found + 1))
            lines+="| \`${name}\` |"$'\n'
            echo "::warning title=Test instable (${zone})::${name} a échoué puis réussi à la relance — à corriger (règle V11)."
        done < <(python3 - "$file" <<'PY'
import sys, xml.etree.ElementTree as ET
try:
    root = ET.parse(sys.argv[1]).getroot()
except Exception:
    sys.exit(0)
for case in root.iter("testcase"):
    if case.find("flakyFailure") is not None or case.find("flakyError") is not None:
        print(f'{case.get("classname", "?")}.{case.get("name", "?")}')
PY
)
    done < <(find "$dir" -maxdepth 1 -name 'TEST-*.xml' 2>/dev/null)
done

{
    if [[ "$found" -eq 0 ]]; then
        echo "### Tests instables (${zone}) : aucun"
    else
        echo "### ATTENTION — tests instables (${zone}) : ${found}"
        echo
        echo "Échoués puis réussis à la relance. Le build est vert, mais chacun est à corriger **immédiatement** (testing-strategy.md, V11)."
        echo
        echo "| Test |"
        echo "|---|"
        printf '%s' "$lines"
    fi
} >> "$summary"
exit 0
