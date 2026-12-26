# Mini-spec — [F-312 / SF-312-02] Une relance n'est pas prête tant que la réponse n'a pas été cherchée

**Feature parente** : F-312 · **Statut** : done · **Date** : 2026-12-25 · **Branche** : `feat/SF-312-02-relance-non-lue`

## Objectif

Une relance dont la conversation n'a pas été lue dans l'heure, ou dont la réponse est déjà arrivée, n'est jamais
présentée comme prête.

## Comportement attendu

1. **Relance** = bloc avec destinataire et une tournure explicite à la première personne (« je reviens vers toi
   sur/pour », « je te relance », « petite relance », « petit rappel », « sans réponse de ta part », « any news on »,
   « quick reminder »…). « Relancer l'éditeur » n'en est pas une ; une promesse (« je reviens vers toi vendredi »)
   non plus.
2. Conversation **directe** avec ce destinataire (tous les noms du titre, et eux seuls) cherchée dans les captures
   Teams de tous les terminaux du poste (14 jours) et dans les lectures du tour :
   - une réponse du destinataire **postérieure au message d'origine** et absente des lectures de l'heure dans ce
     terminal ⇒ `REPONDU` (date, terminal, extrait donné à l'agent) ;
   - conversation lue dans l'heure ⇒ rien à signaler ;
   - un mail lu dans l'heure dont l'expéditeur est cette personne, ou l'utilisateur qui dit qu'elle n'a pas
     répondu ⇒ rien à signaler ;
   - sinon ⇒ `NON_LU`.
3. `REPONDU` ⇒ relance de l'agent (la même, unique, que F-304). `NON_LU` ⇒ relance de l'agent **seulement si Teams est
   lisible maintenant** sur ce poste (`TeamsUiaService.availability` = prêt) ; sinon aucune relance.
4. Dans tous les cas restants, le verdict porte `followUp` pour l'encart. Le message d'origine d'une relance n'est
   plus signalé comme « déjà envoyé » (la même relance envoyée deux fois, si).

| Cas d'erreur | Comportement |
|---|---|
| Teams non lisible (macOS, runner ancien, hors ligne) | Mention à l'écran, jamais de relance de l'agent |
| Panne de base | Pas de recherche de réponse ; mention « non vérifiée » |
| Coupe-circuit `follow-up=false` | Aucun contrôle de relance |

## Critères d'acceptation

- [x] Relance sans lecture de l'heure, Teams lisible ⇒ une relance de l'agent, qui nomme l'outil de lecture.
- [x] Idem, Teams non lisible ⇒ aucun passage de plus, `followUp.state = NON_LU`.
- [x] Réponse reçue dans un autre terminal du poste ⇒ `REPONDU` avec sa date.
- [x] Conversation lue dans le tour sans réponse ⇒ aucune mention.
- [x] Un message qui n'est pas une relance n'est jamais concerné.
- [x] Autre poste / autre utilisateur jamais lus.

## Hors périmètre

Ouvrir une conversation précise dans Teams ; bloquer « Copier » ; relances sans destinataire.

## Contraintes de validation

Fenêtre de lecture = `window-minutes` de F-304 (60 min). Extrait de réponse ≤ 200 caractères.

## Technique

Endpoints : aucun. Migration : non applicable. Tables : celles de SF-312-01 (SELECT).
Composants : `FollowUps` (nouveau, pur), `HostExchanges`, `MessageFacts`, `MessageFactGate`, `TeamsUiaService` (lu).
**Transversal — contexte tenant** : même liste que SF-312-01, aucun composant de plus.

## Plan de test

- Unitaires : `FollowUpsTest` (tournures, promesses, réponse avant/après l'origine, groupe, mail, parole de
  l'utilisateur) ; `MessageFactGateTest` (Teams lisible ou non, une relance au plus).
- Intégration : `AtelierChatServiceFactCheckTest` (nombre d'appels au modèle) ; `HostExchangesIntegrationTest`
  (**isolation**).
