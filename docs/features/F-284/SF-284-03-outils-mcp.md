# Mini-spec — F-284 / SF-284-03 Outils MCP sur la file de commandes

## Identifiant
`F-284 / SF-284-03`

## Feature parente
`F-284` — Exécuter une commande sur un poste sans tour d'agent : la file de commandes

## Statut
`in-review`

## Date de création
2026-12-04

## Branche Git
`feat/SF-284-03-outils-mcp`

---

## Objectif
Donner à une IA connectée (MCP) deux outils minces sur la file de commandes de SF-284-02 : déposer une
commande pour un poste et en relire l'issue, sans jamais pouvoir l'approuver.

## Comportement attendu

### Cas nominal
- Périmètre dédié **`postes:executer`** (« Exécuter une commande sur un poste, selon vos règles d'autorisation »).
- `poste_executer` `{host_id, command, shell?, project_id?, timeout_s?, attendre_s?}` : droit Forge, accès
  poste par poste du jeton, puis `HostCommandService.submit` (origine `MCP`, client = libellé du client MCP).
  Attend au plus `attendre_s` (0 à 50, défaut 30) que la commande finisse, puis rend l'état.
- `poste_execution_suivre` `{execution_id, attendre_s?}` : relit la commande (même compte, poste accessible).
- Résultat : `execution_id`, `status`, `notice`, `exit_code`, `duration_ms`, `output` (contenu tiers marqué
  non fiable), `output_truncated`, `error`, et si l'approbation est requise : `app_link` (`/postes`) et
  `grantable_here: false`. Le texte rendu contient la sortie (c'est ce que lit l'IA). Tout passe au filtre
  de secrets ; le journal MCP trace l'appel (clés des paramètres seulement).
- Ressource `cg://guide` : décrit les deux outils et rappelle qu'une IA n'approuve jamais.

### Cas d'erreur
| Situation | Comportement attendu |
|-----------|---------------------|
| Périmètre `postes:executer` absent | Refus nommé, rien n'est déposé |
| Poste hors de l'accès du jeton / d'un autre compte | Refus « poste non accessible » |
| Pas de droit Forge | Refus |
| Commande vide, shell inconnu ou absent, projet d'un autre poste | Erreur d'outil avec le message du service |
| `execution_id` inconnu ou d'autrui | « Commande introuvable » |

## Critères d'acceptation
- [ ] Les deux outils apparaissent à `tools/list` ; aucun outil ne contient « approuver / autoriser / accorder ».
- [ ] Sans `postes:executer`, refus ; avec, la commande est déposée (origine `MCP`).
- [ ] Un poste d'un autre compte est refusé ; `poste_execution_suivre` sur la commande d'autrui ⇒ introuvable.
- [ ] Une commande soumise à approbation rend `EN_ATTENTE_APPROBATION`, `grantable_here=false` et le lien.
- [ ] Le guide décrit les outils.

## Plan de test
- Intégration `PosteExecuterToolsIntegrationTest` (client MCP officiel contre le serveur embarqué) : liste des
  outils, périmètre, isolation (poste et commande d'autrui), approbation requise, suivi.
- Unitaires : sans objet (les outils relaient le service, testé en SF-284-02).

## Impact
- `McpScopes` (+ `postes:executer`), `PosteExecuterTool`, `PosteExecutionSuivreTool`, `GuideResource`.
- Préoccupation transversale **Auth / Principal** : un périmètre OAuth ajouté. Composants qui lisent les
  périmètres : `AuthorizationServerConfig` (`McpScopes.all()`), `ProtectedResourceMetadataController`
  (`scopes_supported`), `McpPersonalTokenService` (validation des périmètres d'un jeton), écran de
  consentement (`McpScopes.label`), formulaire « IA connectées » (`MCP_SCOPES`, SF-284-04). Les jetons
  existants gardent leurs périmètres : rien ne leur est retiré, rien ne leur est ajouté.
- Aucune table, aucun endpoint REST.

## Hors scope
- L'écran (SF-284-04). Toute approbation par un outil MCP.
