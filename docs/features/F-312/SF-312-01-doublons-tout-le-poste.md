# Mini-spec — [F-312 / SF-312-01] Doublons cherchés dans tous les terminaux du poste

**Feature parente** : F-312 · **Statut** : done · **Date** : 2026-12-25 · **Branche** : `feat/SF-312-01-doublons-tout-le-poste`

## Objectif

Un message déjà parti, depuis n'importe quel terminal du même poste, est reconnu avant d'être reproposé.

## Comportement attendu

1. La porte F-304 compare chaque bloc aux messages ENVOYÉS (14 jours) de **tous les terminaux du poste** : même
   `user_id`, même `host_id`, sujets archivés ou fusionnés compris. Terminal sans poste ⇒ lui seul.
2. S'y ajoutent les messages « Moi » des **captures Teams** reçues par ces terminaux sur la même période (blocs
   « Conversation Teams « … » » des messages de l'utilisateur), même jamais marqués envoyés.
3. Doublon = similarité F-302 ≥ 0,75 **et** destinataires compatibles : si les deux sont connus et n'ont personne en
   commun, ce n'est pas un doublon (même texte type envoyé à deux collègues).
4. Le libellé nomme l'autre terminal : « déjà ENVOYÉ le 14/12 à 10:50 (à Paul), depuis le terminal « xyz » ».

| Cas d'erreur | Comportement |
|---|---|
| Panne de lecture (base) | Pas de contrôle de doublon ; le tour continue |
| Coupe-circuit `host-wide=false` | Terminal courant seul (F-304) |
| Capture illisible, date illisible | Ligne ignorée |
| Envoi annulé | Ignoré |

## Critères d'acceptation

- [x] Un bloc identique à un message envoyé depuis un autre terminal du poste est signalé, terminal nommé.
- [x] Le terminal d'un autre poste, ou d'un autre utilisateur, n'est jamais lu.
- [x] Un message « Moi » vu dans une capture Teams d'un autre terminal suffit à signaler le doublon.
- [x] Le même texte adressé à deux personnes différentes n'est pas un doublon.
- [x] `host-wide=false` ⇒ comportement F-304.

## Hors périmètre

Réponses reçues et relances (SF-312-02), constats (SF-312-03), écran (SF-312-04).

## Contraintes de validation

Bornes internes : 14 jours, 200 envois, 60 captures. Aucune entrée utilisateur.

## Technique

Endpoints : aucun. Migration : non applicable.
Tables (SELECT, filtre `user_id` + `workspace_id in`) : `workspaces`, `message_block_sends`, `atelier_messages`.
Composants : `HostExchanges` (nouveau, lectures du poste), `TeamsExcerpts` (nouveau, pur), `MessageFacts`,
`MessageFactGate`.

**Préoccupation transversale — contexte tenant** : oui (lecture multi-terminaux). Composants impactés :
`HostExchanges` seul résout la liste des terminaux ; `MessageFactGate` la consomme. Aucun autre composant ne change.

## Plan de test

- Unitaires : `TeamsExcerptsTest` (découpage, année, « Moi », conversation directe) ; `MessageFactsTest` (destinataires
  compatibles) ; `MessageFactGateTest` (autre terminal, coupe-circuit, panne).
- Intégration : `HostExchangesIntegrationTest` (base réelle H2) : autre terminal du poste vu ; autre poste et autre
  utilisateur jamais vus (**isolation**).
