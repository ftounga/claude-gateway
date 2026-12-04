# Mini-spec — F-284 / SF-284-02 La file de commandes du poste (backend, API REST, script)

## Identifiant
`F-284 / SF-284-02`

## Feature parente
`F-284` — Exécuter une commande sur un poste sans tour d'agent : la file de commandes

## Statut
`in-review`

## Date de création
2026-12-04

## Branche Git
`feat/SF-284-02-file-de-commandes`

---

## Objectif
Déposer une commande pour un poste dans une file persistée, la faire exécuter par le runner via sa connexion
existante sous la même autorisation que l'Atelier, et en relire le statut, la sortie et le code de sortie par
une API REST et un script local.

## Comportement attendu

### Cas nominal
1. `POST /api/runner-hosts/{hostId}/commands` `{command, shell?, projectId?, timeoutSeconds?, queueTimeoutSeconds?}`
   (JWT de l'application) : poste possédé, projet possédé et rattaché à ce poste (sinon le terminal du poste,
   ouvert s'il n'existe pas). Politique `bash` du projet (règle la plus spécifique, sinon
   `agent_ask_before_bash`) :
   - `ALLOW` ⇒ `EN_ATTENTE` ; `ASK` ⇒ `EN_ATTENTE_APPROBATION` (+ notification « Une autorisation est
     demandée », lien `/postes`) ; `DENY` ⇒ `REFUSEE`. Réponse `201` avec la commande.
2. Répartiteur (toutes les 3 s, et tout de suite après un dépôt ou une approbation) : pour chaque commande
   `EN_ATTENTE`, si le poste est connecté et que son runner annonce `shell_choice` (+ `shell_<genre>` demandé),
   prise atomique `EN_ATTENTE` → `EN_COURS`, puis appel `bash` (champ `shell`) par `RunnerCallRouter`
   (WebSocket ou long-polling, multi-pods). Issue : `FAITE` (le runner a exécuté ; `exitCode` dit le résultat)
   ou `ECHEC` (poste perdu, délai, refus du runner).
3. `GET /api/runner-hosts/{hostId}/commands/{id}?wait=0..50` : statut, `exitCode`, `durationMs`, `output` (≤ 30 000 caractères : début +
   fin, marque des omis ; filtre de secrets), `outputTruncated`, `notice` (pourquoi elle attend), dates.
4. `GET /api/runner-hosts/{hostId}/commands` : les 20 dernières du poste.
5. `POST /api/runner-hosts/{hostId}/commands/{id}/approve` | `/deny` | `/cancel` : gestes humains depuis l'application.
   `cancel` vaut pour `EN_ATTENTE` ou `EN_ATTENTE_APPROBATION`.
6. Journal du poste (`runner_audit`) : outil `host_command`, cible `[origine] commande`, issue, code, durée ;
   un refus ou une expiration y est aussi tracé.
7. Script `tools/poste-exec.sh <poste> <shell> <commande…>` (ou `-f fichier`) : `CG` + `CG_TOKEN`, résout le
   poste par nom ou UUID, dépose, attend, affiche la sortie, rend le code de sortie de la commande.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Commande vide, > 8 192 caractères, ou caractère nul | Message explicite | 400 |
| Shell inconnu (`zsh`) | « Shell inconnu… » | 400 |
| Shell absent d'un runner qui annonce `shell_choice` | « Le shell X n'est pas disponible sur ce poste (disponibles : …) » | 400 |
| Poste ou projet d'un autre compte / inexistant | Introuvable | 404 |
| Projet rattaché à un autre poste | Message explicite | 400 |
| Runner ancien (sans `shell_choice`) | Reste `EN_ATTENTE`, `notice` « Mettez à jour le runner de ce poste… » | 201 |
| Poste hors ligne | Reste `EN_ATTENTE`, `notice` « Poste hors ligne… » ; `EXPIREE` au-delà du délai d'attente | 201 |
| Runner lancé avec `--no-bash` | `ECHEC` « exécution non activée » | — |
| Approuver / refuser / annuler une commande déjà tranchée | Conflit | 409 |
| Jeton MCP sur ces routes | Refus (authentification de l'application exigée) | 401/403 |
| Exécution sans nouvelles au-delà de délai + 2 min (pod redémarré) | Lue `ECHEC` « interrompue » | — |

## Contraintes de validation
- `timeoutSeconds` : 1 à 600 (défaut 120). `queueTimeoutSeconds` : 60 à 86 400 (défaut 3 600).
- Approbation : expire au bout de 10 min (`app.host-commands.approval-ttl-ms`), statut `EXPIREE`.
- Sortie : 30 000 caractères au plus. Purge des lignes de plus de 30 jours.

## Critères d'acceptation
- [ ] Un dépôt sur un projet `agent_ask_before_bash=false` naît `EN_ATTENTE` ; avec `true`, `EN_ATTENTE_APPROBATION` ; avec une règle `DENY`, `REFUSEE`.
- [ ] Sans projet, la politique est celle du terminal du poste (porte armée ⇒ approbation ; non armée par défaut, migration 077 ⇒ même politique que l'Atelier).
- [ ] Une commande `EN_ATTENTE` part au runner qui annonce `shell_choice` et revient `FAITE` avec sortie, code et durée.
- [ ] Runner sans `shell_choice` : la commande reste `EN_ATTENTE` avec le message de mise à jour.
- [ ] La prise est atomique : deux répartitions simultanées n'exécutent qu'une fois.
- [ ] Sortie > 30 000 caractères : début + fin + marque, `outputTruncated=true` ; un secret dans la sortie est masqué.
- [ ] Un autre compte n'accède ni au dépôt, ni à la lecture, ni à l'approbation (404).
- [ ] Une IA (jeton MCP) ne peut pas appeler ces routes.
- [ ] Le journal du poste trace chaque exécution, refus et expiration.

## Plan de test
- Unitaires `HostCommandServiceTest` (Mockito) : politique (ALLOW/ASK/DENY, terminal du poste), validation
  (commande, shell), répartition (runner ancien, hors ligne, shell absent, prise perdue, `FAITE`, `ECHEC`),
  bornage de la sortie et masquage, expiration, perte d'une exécution.
- Intégration `HostCommandApiIntegrationTest` (MockMvc, base H2) : dépôt + lecture + liste, approbation /
  refus / annulation et 409, **isolation** (autre compte ⇒ 404 sur tout), jeton MCP refusé, migration.
- Script : `bash -n tools/poste-exec.sh` et essai d'usage sans arguments.

## Impact
- Table **`host_commands`** (migration `284-02-host-commands.xml`), entité + dépôt + service + contrôleur
  (`fr.claudegateway.runner.command`). `RunnerToolGateway.bashInShell`. Script `tools/poste-exec.sh`.
- Endpoints : `POST/GET /api/runner-hosts/{hostId}/commands`, `GET /api/runner-hosts/{hostId}/commands/{id}`,
  `POST /api/runner-hosts/{hostId}/commands/{id}/approve|deny|cancel` (droit Forge).
- Préoccupations transversales : **Contexte tenant** — composants qui résolvent l'appartenance :
  `RunnerHostService.requireOwned` (poste), `WorkspaceRepository.findByIdAndUserId` / `openHostTerminal`
  (projet), `HostCommandRepository.findByIdAndUserId` (commande). Pas d'auth nouvelle, pas de plan/limite,
  pas de routage front (SF-284-04).
- `docs/ARCHITECTURE_CANONIQUE.md` : table ajoutée.

## Hors scope
- Outils MCP (SF-284-03) ; écran (SF-284-04).
- Séparation stdout / stderr ; entrée standard ; arrière-plan ; « toujours autoriser » depuis l'approbation.
