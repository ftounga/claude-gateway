# Mini-spec — [F-313 / SF-313-02] L'avertissement avant l'envoi (mode actif)

- **Feature parente** : F-313 — Un relecteur indépendant contrôle chaque message sur les preuves
- **Statut** : done — **Créée le** 2026-12-25 — **Branche** : `feat/SF-313-02-avertissement-avant-envoi`

## Objectif

Quand `APP_MESSAGE_REVIEW_MODE=ACTIF`, un message signalé par le relecteur demande une confirmation, preuve à
l'appui, avant « Copier », « Marquer envoyé » et « Déposer dans Teams ». En observation, rien ne change à l'écran.

## Comportement nominal

1. `GET /workspaces/{id}/messages/reviews` rend `{active, reviews}`. En observation : `{false, []}`, sans lecture de
   la table. En mode actif : les blocs signalés et ceux en cours de relecture, nés en mode actif, 14 derniers jours.
2. L'écran lit cet état à l'ouverture du terminal et à chaque nouvelle réponse qui porte un message, puis toutes les
   5 s tant qu'une relecture est en cours (2 min au plus).
3. Au geste, si le bloc est signalé, un dialogue montre chaque constat : ce que dit le message, ce que dit la preuve,
   une phrase d'explication. « Revenir au message » abandonne ; « Copier quand même » (ou le geste demandé) continue.
4. Une fois passé outre, le même message ne redemande plus rien jusqu'au rechargement de la page.
5. Si le verdict arrive **après** le geste, une notification le dit, avec « Voir » — même si le geste a précédé la
   première lecture qui connaît la relecture.

Les trois gestes sont couverts partout où ils existent : encart du message, point de situation, retour de Jarvis.
« Marquer envoyé » sur un message **vu dans Teams** (F-302) n'est pas couvert : il est déjà parti.

## Cas d'erreur

| Situation | Effet | Code |
|---|---|---|
| Lecture de l'état en échec | gestes inchangés, sans avertissement | — |
| Relecture en cours ou non relue | geste immédiat | — |
| Terminal d'autrui | introuvable | 404 |
| Non authentifié | refusé | 401 |

## Critères d'acceptation

- [x] En observation, l'API ne révèle aucun verdict et l'écran est identique.
- [x] En mode actif, un verdict né en observation n'est jamais montré.
- [x] Chacun des trois gestes sur un bloc signalé ouvre le dialogue et n'agit pas avant la confirmation.
- [x] « Quand même » exécute le geste ; il n'est redemandé pour aucun autre geste du même message.
- [x] Un bloc non signalé garde un geste immédiat, sans dialogue.
- [x] Bob reçoit 404 sur le terminal d'Alice.

## Technique

- Back : `MessageReviewController`, `MessageReviewReader` (`requireOwned` d'abord). Aucune migration.
- Front : `MessageReviewGate` (service partagé), `MessageReviewDialogComponent`, entrée `guard` de `CopyBlockComponent`.
- Préoccupations transversales : aucune ; la route nouvelle suit la garde des envois (F-211).

## Plan de test

- Unitaires : garde (sans signal, signal, passer outre, verdict tardif, arrêt des relectures) ; dialogue ; encart.
- Intégration : route en observation, en actif, verdict né en observation, 401, 404 pour Bob.

## Hors périmètre

Blocage dur, correction du message, relance de l'agent, affichage de « non relu ».
