# Cadrage — F-284 Exécuter une commande sur un poste, sans tour d'agent : la file de commandes

Date : 2026-12-04, demande du PO du même jour, **recentrée le même jour** : le cœur est une **file de
commandes persistée** ; l'outil MCP n'est qu'une couche fine dessus.

## Besoin
Depuis son PC (Claude Code, un script, ou l'application), le PO veut faire exécuter **une commande précise**
(ex. un script PowerShell de diagnostic, en lecture seule) sur le poste d'un client, par le runner, et
récupérer **la sortie exacte** et le **code de sortie**, sans passer par un LLM (pas de coût de tour).

## Existant vérifié
- F-112 : `terminal_ecrire` lance un **tour d'agent** (LLM, coût, sortie reformulée) ; `autorisations_en_attente`
  liste sans jamais accorder.
- Exécution runner : `RunnerToolGateway.bash` → `RunnerCallRouter` (multi-pods, WebSocket ou repli
  long-polling) → outil `bash` du runner. C'est la **connexion existante** du runner : il ne touche jamais la base.
- Le runner exécute sous **un seul** interpréteur élu au démarrage (`ShellElection` : bash POSIX, puis
  PowerShell, puis cmd). Un poste Windows avec Git exécute sous Git Bash : un script PowerShell n'y passe pas.
- Autorisation des commandes de l'Atelier : par **projet**, règle persistée allow/ask/deny
  (`AtelierPermissionService`, F-121), sinon le réglage `agent_ask_before_bash`. La porte de l'Atelier
  (`RunnerConfirmationGate`) est bloquante et attachée à un tour vivant : elle ne sert pas une file.
- Journal du poste : `runner_audit` ; filtre de secrets `McpSecretFilter` ; scripts d'exploitation qui
  appellent l'API avec `CG` + `CG_TOKEN` (`docs/ops/besoins-en-attente.md`).

## Décisions (prises par défaut, réversibles)
- **D1. Une file persistée** `host_commands` : id, user_id, host_id, projet (ou terminal du poste), shell, commande,
  délai, statut, sortie bornée, code de sortie, durée, dates, **origine** (`REST`, `MCP`, `ECRAN`). Filtre
  `user_id` partout.
- **D2. Statuts** : `EN_ATTENTE` → [`EN_ATTENTE_APPROBATION`] → `EN_COURS` → `FAITE` | `ECHEC` ; et
  `EXPIREE` (personne n'a tranché, ou le poste n'a pas pris la commande à temps), `ANNULEE`, `REFUSEE`.
  En réalité l'approbation passe **avant** la mise en file : une commande qui doit être approuvée naît en
  `EN_ATTENTE_APPROBATION`, puis passe `EN_ATTENTE` une fois approuvée.
- **D3. Livraison par la connexion existante.** Un répartiteur de la gateway prend les commandes
  `EN_ATTENTE` d'un poste **connecté dont le runner annonce `shell_choice`** et les lui envoie comme un appel
  `bash` ordinaire (WebSocket ou long-polling, multi-pods). La prise est atomique (`EN_ATTENTE` → `EN_COURS`
  conditionnel) : jamais deux exécutions. Poste éteint : la commande attend. **Runner ancien** (sans
  `shell_choice`) : la commande reste `EN_ATTENTE` avec le message « Mettez à jour le runner de ce poste ».
  Sans prise dans le délai d'attente (défaut 1 h), elle expire.
- **D4. Même autorisation que l'Atelier.** La commande vise un **projet** du poste (facultatif) ; sans projet,
  le **terminal du poste** (`openHostTerminal`, racine du poste, porte réglable par l'utilisateur — non armée par défaut depuis la migration 077, comme tout projet). Sa règle `bash`
  la plus spécifique, sinon son `agent_ask_before_bash` : c'est ce qui dit si « le poste exige une
  approbation ». Approuver, refuser ou annuler se fait **dans l'application** ; aucun outil MCP ne tranche
  (une IA n'approuve jamais).
- **D5. Choix du shell** (`posix` | `powershell` | `cmd`) par commande : le runner à jour annonce
  `shell_choice` + `shell_<genre>` et exécute sous celui demandé ; shell absent du poste ⇒ refus clair.
- **D6. Sortie** bornée à 30 000 caractères, coupée proprement (20 000 du début + 10 000 de la fin, marque
  des caractères omis), passée au filtre de secrets. stdout et stderr arrivent **mêlés dans l'ordre** (c'est
  ce que la gateway agrège aujourd'hui) : une seule colonne `output`.
- **D7. Journal** : `runner_audit` (outil `host_command`, cible = `[origine] commande`, code, durée) + journal
  MCP existant pour l'origine MCP.
- **D8. Portes d'entrée.** API REST authentifiée (JWT de l'application) + script `tools/poste-exec.sh`
  (`poste-exec.sh <poste> powershell -f script.ps1` : dépose, attend, affiche la sortie, rend le code) ;
  outils MCP `poste_executer` / `poste_execution_suivre` (périmètre `postes:executer`) ; écran minimal dans
  la carte du poste.

## Découpage
| SF | Contenu | Estimation |
|----|---------|-----------|
| SF-284-01 | Runner : choix du shell par appel, capacités annoncées | 0,5 j |
| SF-284-02 | Backend : file `host_commands`, autorisation, répartiteur, API REST, script `poste-exec.sh` | 1,5 j |
| SF-284-03 | MCP : `poste_executer` / `poste_execution_suivre`, périmètre `postes:executer`, guide | 0,5 j |
| SF-284-04 | Front : commandes du poste dans sa carte (statut, approuver, refuser, annuler) | 0,5 j |

## Hors périmètre
- Exécution en arrière-plan ou avec entrée standard interactive ; séparation stdout/stderr.
- « Toujours autoriser » depuis l'approbation (la règle se pose dans le projet, comme aujourd'hui).
- Encodage de la sortie PowerShell native (comportement actuel du runner conservé).
