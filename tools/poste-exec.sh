#!/usr/bin/env bash
#
# poste-exec.sh — F-284 / SF-284-02 : exécuter une commande sur un poste par la file de commandes,
# sans tour d'agent, et afficher sa sortie exacte.
#
# Usage :
#   poste-exec.sh <poste> <shell> <commande…>
#   poste-exec.sh <poste> <shell> -f <fichier>        # le contenu du fichier est la commande
#   <poste> : nom du poste (exact, insensible à la casse) ou son UUID
#   <shell> : posix | powershell | cmd | defaut (l'interpréteur du poste)
#
# Exemples :
#   poste-exec.sh "PC-CAGIP" powershell -f diag-reseau.ps1
#   poste-exec.sh 3f2c…-uuid posix 'uname -a; df -h'
#
# Environnement :
#   CG        adresse de l'API (défaut https://portal.ng-itconsulting.com/api)
#   CG_TOKEN  jeton de l'application (cg_token du navigateur) — jamais écrit sur disque
#   CG_PROJECT        facultatif : UUID du projet du poste (sinon le terminal du poste, et sa politique)
#   CG_TIMEOUT        facultatif : délai d'exécution en secondes (1 à 600, défaut 120)
#   CG_QUEUE_TIMEOUT  facultatif : délai laissé au poste pour prendre la commande (s, défaut 3600)
#
# Si le poste exige une approbation, la commande attend qu'un humain l'approuve DANS L'APPLICATION
# (carte du poste) : ce script ne l'approuve jamais.
#
# Sortie : la sortie de la commande sur stdout ; l'état sur stderr ; code de retour = celui de la
# commande, 2 en cas d'usage incorrect, 3 si la commande n'a pas abouti (refusée, expirée, échec).

set -uo pipefail

CG="${CG:-https://portal.ng-itconsulting.com/api}"

usage() {
    sed -n '3,27p' "$0" | sed 's/^# \{0,1\}//' >&2
    exit 2
}

[[ $# -ge 3 ]] || usage
command -v jq >/dev/null || { echo "jq est requis." >&2; exit 2; }
[[ -n "${CG_TOKEN:-}" ]] || { echo "CG_TOKEN manquant (jeton de l'application)." >&2; exit 2; }

host_arg="$1"; shell="$2"; shift 2
if [[ "$1" == "-f" ]]; then
    [[ $# -eq 2 && -r "$2" ]] || { echo "Fichier illisible : ${2:-}" >&2; exit 2; }
    cmd="$(cat "$2")"
else
    cmd="$*"
fi
[[ "$shell" == "defaut" ]] && shell=""

api() { curl -sS -H "Authorization: Bearer $CG_TOKEN" -H 'Content-Type: application/json' "$@"; }

# Poste : UUID tel quel, sinon recherche par nom.
if [[ "$host_arg" =~ ^[0-9a-fA-F-]{36}$ ]]; then
    host_id="$host_arg"
else
    host_id="$(api "$CG/runner-hosts" | jq -r --arg n "$host_arg" \
        '[.[] | select((.name // "" | ascii_downcase) == ($n | ascii_downcase))][0].id // empty')"
    [[ -n "$host_id" ]] || { echo "Poste introuvable : $host_arg" >&2; exit 2; }
fi

body="$(jq -n --arg c "$cmd" --arg s "$shell" --arg p "${CG_PROJECT:-}" \
    --arg t "${CG_TIMEOUT:-}" --arg q "${CG_QUEUE_TIMEOUT:-}" '{
      command: $c, clientLabel: "poste-exec.sh",
      shell: (if $s == "" then null else $s end),
      projectId: (if $p == "" then null else $p end),
      timeoutSeconds: (if $t == "" then null else ($t | tonumber) end),
      queueTimeoutSeconds: (if $q == "" then null else ($q | tonumber) end)}')"

created="$(api -X POST -d "$body" "$CG/runner-hosts/$host_id/commands")"
id="$(jq -r '.id // empty' <<<"$created")"
if [[ -z "$id" ]]; then
    echo "Dépôt refusé : $(jq -r '.message // .' <<<"$created" 2>/dev/null || echo "$created")" >&2
    exit 3
fi
echo "Commande $id déposée ($(jq -r .status <<<"$created"))." >&2

last_notice=""
while :; do
    current="$(api "$CG/runner-hosts/$host_id/commands/$id?wait=30")"
    status="$(jq -r '.status // empty' <<<"$current")"
    notice="$(jq -r '.notice // empty' <<<"$current")"
    case "$status" in
        EN_ATTENTE_APPROBATION)
            [[ "$last_notice" == "approbation" ]] || echo "En attente d'approbation dans l'application (carte du poste)…" >&2
            last_notice="approbation"; sleep 5 ;;
        EN_ATTENTE|EN_COURS)
            if [[ -n "$notice" && "$notice" != "$last_notice" ]]; then echo "$notice" >&2; last_notice="$notice"; fi ;;
        FAITE)
            jq -r '.output // ""' <<<"$current"
            [[ "$(jq -r .outputTruncated <<<"$current")" == "true" ]] && echo "(sortie tronquée)" >&2
            code="$(jq -r '.exitCode // 0' <<<"$current")"
            echo "Terminée : code $code en $(jq -r '.durationMs // 0' <<<"$current") ms." >&2
            exit "$code" ;;
        "")
            echo "Lecture impossible : $(jq -r '.message // .' <<<"$current" 2>/dev/null || echo "$current")" >&2
            exit 3 ;;
        *)
            jq -r '.output // empty' <<<"$current"
            echo "$status : $(jq -r '.errorMessage // ""' <<<"$current")" >&2
            exit 3 ;;
    esac
done
