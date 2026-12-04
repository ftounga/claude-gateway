# Mini-spec — F-284 / SF-284-01 Runner : choisir le shell d'une commande

## Identifiant
`F-284 / SF-284-01`

## Feature parente
`F-284` — Exécuter une commande sur le poste depuis une IA connectée (MCP), sans tour d'agent

## Statut
`in-review`

## Date de création
2026-12-04

## Branche Git
`feat/SF-284-01-runner-choix-du-shell`

---

## Objectif
Permettre à un appel `bash` de demander l'interpréteur (`posix`, `powershell`, `cmd`) sous lequel la commande
s'exécute, et annoncer à la gateway les interpréteurs disponibles sur le poste.

## Comportement attendu

### Cas nominal
- Au démarrage, en plus de l'élection actuelle (inchangée), le runner relève les interpréteurs disponibles
  par genre (même sondage que l'élection : Git Bash / `/bin/sh` ; `pwsh` / `powershell.exe` ; `cmd.exe`
  sous Windows seulement).
- Trame `ready` : si `bash` est autorisé, capacités en plus : `shell_choice` et `shell_<genre>` pour
  chaque genre disponible (ex. `shell_posix`, `shell_powershell`, `shell_cmd`).
- Outil `bash`, champ facultatif `shell` : absent ⇒ interpréteur élu (comportement actuel, identique).
  Présent ⇒ la commande s'exécute sous cet interpréteur (PowerShell reçoit la commande encodée, code de
  sortie propagé, comme aujourd'hui). Alias acceptés : `bash`/`sh` ⇒ `posix`, `pwsh` ⇒ `powershell`.
- Le choix vaut pour le premier plan, l'arrière-plan et la basse priorité (une seule fonction de ligne de
  commande).

### Cas d'erreur
| Situation | Comportement attendu | Code runner |
|-----------|---------------------|-------------|
| `shell` inconnu (ex. `zsh`) | Refus, rien n'est exécuté : « Shell inconnu : zsh (posix, powershell ou cmd). » | `invalid_input` |
| `shell` connu mais absent du poste | Refus, rien n'est exécuté : « Le shell powershell n'est pas disponible sur ce poste. » | `invalid_input` |
| `--no-bash` | Inchangé : `unsupported_tool`, aucune capacité `shell_*` annoncée | `unsupported_tool` |

## Critères d'acceptation
- [ ] Sans champ `shell`, la ligne de commande est strictement celle d'avant (élu).
- [ ] Avec `shell: powershell` sur un poste qui l'a, la ligne est `<powershell> -NoProfile -NonInteractive -EncodedCommand <b64>`.
- [ ] Avec `shell: cmd` sur un poste POSIX, refus `invalid_input`, aucun processus lancé.
- [ ] Avec `shell: zsh`, refus `invalid_input`.
- [ ] Les capacités `shell_choice` + `shell_<genre>` sont annoncées si et seulement si `bash` est autorisé.
- [ ] L'élection Windows/POSIX existante est inchangée (tests `ShellElectionTest` verts).

## Plan de test
- Unitaires `ShellElectionTest` : disponibles sous Windows (Git + PowerShell + cmd ; sans Git), sous POSIX
  (avec / sans `pwsh`), alias et genre inconnu.
- Unitaires `BashToolTest` : ligne de commande avec / sans `shell`, refus shell absent, refus shell inconnu
  (aucun processus démarré), exécution réelle `shell: posix` sur la CI Linux.
- `ToolRouterTest` : capacités annoncées avec / sans `--no-bash`.
- Intégration / isolation utilisateur : sans objet côté runner (la gateway porte l'isolation, SF-284-02) ;
  le contrat existant (`contract-tests`) reste vert, le champ est facultatif.

## Impact
- Runner : `ShellElection`, `BashTool`, `ToolRouter` (+ tests). Aucune table, aucun endpoint.
- Rétrocompatibilité : gateway actuelle n'envoie jamais `shell` ⇒ rien ne change. Runner ancien ignorera
  le champ : c'est la gateway (SF-284-02) qui ne l'envoie qu'à un runner annonçant `shell_choice`.
- Préoccupations transversales : aucune (ni auth, ni tenant, ni limites, ni routage).

## Hors scope
- L'outil MCP et la gateway (SF-284-02), l'écran (SF-284-03).
- L'encodage de la sortie PowerShell native.
