# Cadrage F-312 — Plus de relance à quelqu'un qui a déjà répondu, plus de conclusion sur un seul test

> Demande PO du 2026-12-25, urgente : des informations fausses sont parties chez des collègues.
> Suite de F-304 (`docs/features/F-304/`), F-302 et F-298/F-299. Aucun contenu client dans ce document.

## 1. Ce que dit la mesure (146 messages prêts à envoyer, 20 → 25/12, un poste)

- 14 des 47 messages marqués envoyés contenaient une erreur. F-304 en signale le fait faux dans 1 seul : il vérifie
  qu'une valeur a été **lue**, pas qu'elle est vraie, complète ou récente.
- Deux relances sont parties à des personnes qui avaient déjà répondu. Le message d'origine, marqué envoyé dans un
  **autre terminal** du même poste, n'était pas comparé ; la conversation n'avait pas été relue.
- Deux envois concluaient (« fermé », « joignable ») sur un test qui ne prouvait rien.
- F-304 relance 23 % des réponses et signale 12 % des messages sains : ne pas empirer ce bruit.

## 2. L'existant

| Existant | Manque |
|---|---|
| `MessageFactGate.alreadySent` (SF-304-02) : envois du **terminal** courant | Les autres terminaux du poste ; les messages « Moi » vus dans Teams |
| Captures Teams (F-283/F-298/F-299), gardées dans le fil du sujet qui les a reçues | Jamais relues avant une relance, encore moins depuis un autre terminal |
| Outil `teams_conversation_ouverte` (SF-283-05) : lit la conversation **ouverte** à l'écran | L'agent ne l'appelle pas avant de relancer |
| Encart (SF-304-03) : « 3 faits relus » | Se lit comme une garantie de vérité |

## 3. Ce qui sera fait

1. **SF-312-01** — doublons cherchés dans tous les terminaux du poste (envois marqués ou détectés, et messages
   « Moi » des captures Teams), destinataire compatible.
2. **SF-312-02** — une relance (« je reviens vers toi sur… ») est rapprochée des captures Teams du poste : réponse
   déjà reçue ⇒ dit avec sa date ; conversation non lue depuis une heure ⇒ l'agent est invité une fois à la lire si le
   poste le permet, sinon l'écran dit que la réponse éventuelle n'a pas été vérifiée.
3. **SF-312-03** — un constat d'exposition ou de protection (« fermé », « joignable », « sans WAF »…) exige deux voies
   de lecture et un témoin ; sinon réserve en clair.
4. **SF-312-04** — l'encart : les nouvelles mentions, et « relu » remplacé par « retrouvé dans les sources ».

## 4. Règles

- **Mécanisme, pas de consigne** : porte déterministe de fin de tour (F-304), une seule relance par tour au total,
  consigne système inchangée. Aucune IA ne juge.
- **Isolation** : toute lecture filtre `user_id` ; la liste des terminaux vient du couple (`user_id`, `host_id`).
  Deux postes ne se voient jamais.
- **Le PO garde la main** : « Copier » et « Marquer envoyé » restent actifs.
- **Coupe-circuits** : `app.atelier.message-check.host-wide`, `.follow-up`, `.second-finding` (vrais par défaut), en plus
  de `.enabled`.
- Aucune table, aucun endpoint, aucune capacité de runner nouvelle.

## 5. Hors périmètre

- Ouvrir une conversation Teams précise pour la lire (le runner ne lit que celle à l'écran ou les non lues) : demande une
  mesure sur un vrai poste, donc une feature à part.
- Juger la vérité d'un fait : F-313 (relecteur indépendant). Chiffres : F-314.
- Teams là où il n'est pas lisible : aucune relance de l'agent, une mention seulement.
