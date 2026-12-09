# Cadrage F-290 — Gérer les sujets depuis le terminal

Besoin du registre `04aa24ae-3a6b-48d5-8bfd-36bc36fa072c` (EVOLUTION, PO, 04/12 complété le 08/12).

## 1. Le besoin

Depuis le terminal du poste, en langage naturel : **supprimer** un sujet (après confirmation), le **renommer**,
**redéfinir son périmètre**, **déplacer un chantier** vers un autre sujet, **fusionner** plusieurs sujets en un
(cas réel : `pentest-opera` + `pentest-aemi` → `pentests/opera/`, `pentests/aemi/`). La fusion et le déplacement
reprennent les fichiers, les chantiers, les attentes et l'accès à l'historique des conversations, et signalent les
références aux anciens noms ailleurs sur le poste.

## 2. L'existant vérifié (09/12)

| Élément | Où | Constat |
|---|---|---|
| Sujet | ligne `workspaces` (`host_id`, `project_path`, ni terminal du poste, ni Teams, ni relevé) | un sujet = un dossier sous la racine du poste |
| Créer | outil `create_subject` → `WorkspaceService.openOnHost` → `WorkspaceCreatedEvent` → dépôt de gouvernance `CREATE_ONLY` | **défaut** : aucun dossier n'est créé ; le dépôt lit le dossier du projet, le runner répond `not_found` (`ProjectScopes.resolveFolder`) et le dépôt est abandonné en silence (journal `debug`). Prod : `pentest-opera` a reçu ses 4 fichiers le 11/10 (dossier déjà là), `pentest-aemi` et `pentests` aucun. |
| Supprimer | `DELETE /api/workspaces/{id}` (F-69), écran « Supprimer le projet » | **définitif** côté gateway (conversation, journal, attentes, fichiers gateway) ; le dossier du poste n'est jamais touché. Aucun outil d'agent. |
| Renommer | `PATCH` nom (`renameWorkspace`) | l'étiquette seule ; aucun outil d'agent |
| « Clos » | statut écrit dans `STATE.md` (`StateMarkdown`) | un sujet clos reste un sujet listé : c'est le contournement manuel du PO |
| Chantiers | `subject_journeys` (chantier courant) + `subject_journey_chantiers` (unique `workspace_id, number`) + `PLAN-ACTION.md` du dossier | numérotés par sujet |
| Attentes | `terminal_actions` (`workspace_id`, `chantier_number`) | |
| Conversation | `atelier_messages` (`workspace_id`, `chantier_number`) ; rejeu, repli, rappel lisent par `workspace_id` | |
| Opérations de fichiers | runner : `read/write_file`, `grep`, `bash` (shell élu posix / powershell / cmd) | aucun outil « déplacer » ni « créer un dossier » |
| Confirmation | porte « Autoriser / Refuser » (`RunnerConfirmationGate`, `askPermission`) | réutilisable pour un outil de la gateway |

Prod (lecture seule) : `pentest-opera` c1e124b0 (40 messages, 2 attentes ouvertes, 1 page), `pentest-aemi`
fbd247a9 (4 messages, 1 attente), `pentests` 40fd45c6. Les fichiers sont déjà dans `pentests/opera|aemi/` ; les
anciens dossiers ne gardent qu'un `STATE.md` « clos » et un renvoi.

## 3. Décisions

- **D1 — Suppression = corbeille 30 jours, restaurable.** Un geste demandé en langage naturel à un agent doit
  être réversible : une homonymie ou une phrase mal comprise ne doit pas effacer une conversation que rien ne
  permet de reconstituer (elle n'est pas sur le poste). Le sujet mis à la corbeille disparaît de toutes les
  listes ; sa conversation, ses attentes et ses chantiers restent en base, intacts, jusqu'à la purge
  automatique à J+30, qui réutilise **tel quel** le chemin définitif de F-69. **Le dossier du poste n'est jamais
  supprimé** (règle F-69 conservée) : l'agent le dit, et le PO le supprime lui-même s'il le veut. La suppression
  depuis l'écran (F-69, définitive, déjà confirmée par une boîte de dialogue) n'est pas changée.
- **D2 — Masquage aux listes, pas à l'entité.** Une colonne `archived_at` (+ `merged_into_id`) : les lectures de
  liste de `WorkspaceRepository` excluent les sujets archivés ; la lecture par identifiant les voit toujours.
  Ainsi tout ce qui référence un sujet archivé (journal, pages, consommation) continue de se résoudre, sans 404
  surprise dans un traitement planifié.
- **D3 — Fusion = rattacher, sans perdre l'historique.** Les attentes et les chantiers (renumérotés à la suite de
  la cible) passent au sujet cible. La **conversation reste sur la ligne source**, devenue une « pierre tombale »
  (`merged_into_id` = cible, jamais purgée tant que la cible vit) : la déplacer mélangerait deux fils dans le rejeu
  du modèle (coût, confusion, F-134). Elle est lisible depuis la cible (« Historiques repris »). Pas d'identifiant
  orphelin : chaque source pointe vers sa cible, les chaînes sont aplaties.
- **D4 — Fichiers par le runner, sans écraser ni effacer.** La gateway émet au poste une commande écrite par elle
  (selon le shell élu : posix, PowerShell, cmd), sur des chemins validés par liste blanche. Une destination
  existante n'est jamais écrasée ; un dossier source absent est signalé (« déjà déplacé »). **Aucune mise à jour
  du runner.**
- **D5 — Confirmation explicite** de l'utilisateur pour supprimer et fusionner, par la porte « Autoriser /
  Refuser » existante, sans case « toujours autoriser ». Renommer, redéfinir le périmètre, déplacer un chantier,
  restaurer : réversibles, sans porte.
- **D6 — Références signalées, jamais réécrites** : `grep` du runner à la racine (fichiers seulement), liste
  bornée rendue à l'agent.
- **D7 — Liens profonds** vers un sujet fusionné → redirection vers la cible ; vers un sujet à la corbeille →
  accueil avec un message.

## 4. Découpage

| SF | Objet | Couche | Estimation |
|---|---|---|---|
| SF-290-01 | Le dossier du sujet créé à la création, gouvernance héritée | backend | 0,5 j |
| SF-290-02 | Corbeille, restauration, renommer (étiquette + dossier), périmètre — outils de l'agent | backend | 2 j |
| SF-290-03 | Fusionner et déplacer un chantier, références aux anciens noms | backend | 2 j |
| SF-290-04 | Écran : corbeille du poste, redirection des liens profonds, historiques repris | frontend | 1,5 j |
| SF-290-05 | Compléter un besoin dont la carte n'a pas été enregistrée (constat du 04/12) | backend | 0,5 j |

## 5. Constat du 04/12 (tour 179)

La carte a bien été rangée (`573dfa98`, 02/12 12:39, statut `PROPOSE`) mais jamais enregistrée : elle était la
troisième section d'une réponse à plusieurs suites, et le PO n'a pas cliqué « Enregistrer ». Le 08/12, le
complément a échoué : `resolveOrigin` refuse un besoin `PROPOSE`, et la liste des candidats qu'il rend exclut les
`PROPOSE` — l'agent a vu « aucun besoin ne correspond » et a reposé une carte neuve. Défaut distinct de l'outil
des besoins (un besoin proposé et oublié devient une impasse) → SF-290-05.

## 6. Hors périmètre

Fusion de sujets de postes différents ; déplacement d'un fil de conversation ; réécriture automatique des
références ; suppression du dossier sur le poste ; sujets sans poste (hébergés).
