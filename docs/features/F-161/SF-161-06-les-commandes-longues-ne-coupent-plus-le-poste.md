# Mini-spec — F-161 / SF-161-06 — Les commandes longues ne coupent plus le poste

## Identifiant
`F-161 / SF-161-06` — feature parente `F-161` (rouverte par le PO le 2026-12-24 : « corrige »)

## Objectif
Qu'une commande longue et silencieuse, relayée d'un serveur à l'autre, aille à son terme sans être
abandonnée ni fermer la liaison du poste.

## Constat mesuré (production, 35 jours)
- `runner_disconnects` : **17 liaisons fermées par la gateway elle-même**
  (`The current thread was interrupted while waiting for a blocking send to complete`), 34 appels
  perdus, tous terminaux du poste confondus.
- Cas reproduit le 2026-12-24 sur EDENRED : `sleep 240` abandonné à 135 s (`runner_protocol_error`),
  puis liaison fermée à 240 s (`runner_unavailable`) et tour arrêté à tort.

## Cause
1. Le relais entre pods a un délai de **lecture** de 135 s, calé quand `bash` était borné à 120 s.
   `bash` va désormais jusqu'à 600 s : une commande muette au-delà de 135 s est abandonnée.
2. Le pod qui tient la socket garde l'appel en vol : le réessai (même identifiant) est refusé
   (« déjà utilisé »).
3. Quand la commande parle enfin, l'écriture échoue (client parti), le conteneur **interrompt** le
   thread de l'appel ; celui-ci émet son `tool_cancel` **avec le drapeau d'interruption levé**, et
   Tomcat ferme alors la socket : tout le poste tombe.

## Comportement nominal
- Tant que l'appel relayé dure, le pod propriétaire écrit une ligne `{"type":"ping"}` toutes les
  `app.runner.relay.keep-alive-ms` (30 s). Le lecteur l'ignore (types inconnus déjà ignorés :
  compatible pendant un déploiement progressif). Un pair **mort** reste détecté en 135 s.
- L'appel d'outil s'exécute sur un thread que le conteneur n'interrompt jamais.
- Une émission vers le poste ne part jamais avec le drapeau d'interruption levé ; il est rétabli après.

## Cas d'erreur
| Cas | Résultat |
|---|---|
| Demandeur parti en cours d'appel | la commande va à son terme, son résultat est jeté, **la liaison reste ouverte** |
| Pair mort (plus aucun ping) | abandon à 135 s, inchangé |
| Exception du dispatcher | ligne `result` `runner_protocol_error`, inchangé |
| Tour interrompu par l'utilisateur | `tool_cancel` envoyé, liaison ouverte |

## Critères d'acceptation
1. Une commande muette plus longue que le délai de lecture rend son résultat normal.
2. Un demandeur qui part n'interrompt pas l'appel et rien n'est écrit sur une réponse close.
3. Un thread interrompu peut envoyer son annulation sans fermer la socket, et reste interrompu après.
4. Les tests existants du relais restent verts.

## Plan de test
- Intégration (vrai connecteur interne) : critères 1 et 2.
- Unitaire : critère 3 (`WebSocketRunnerOutbound`).
- Isolation utilisateur : aucun accès aux données modifié ; les tests d'isolation du dispatcher restent verts.

## Impact
- Composants : `RunnerRelayController`, `RelayNdjson`, `RunnerRelayProperties`, `WebSocketRunnerOutbound`.
- Tables, endpoints publics, écrans, runner : aucun (rien à mettre à jour sur les postes).
- Préoccupations transversales (auth, tenant, plans, navigation) : aucune.

## Hors périmètre
Coupures réseau du poste (`no heartbeat received in time`, `1006`), repli long-polling, message d'arrêt net.
