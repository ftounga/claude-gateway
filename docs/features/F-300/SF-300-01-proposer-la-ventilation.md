# Mini-spec — F-300 / SF-300-01 Proposer la ventilation (mémoire + tickets) et la tracer

## Identifiant
`F-300 / SF-300-01`

## Feature parente
`F-300` — Ventiler Teams vers les sujets

## Statut
`in-progress`

## Date de création
2026-12-14

## Branche Git
`feat/SF-300-01-proposer-ventilation`

---

## Objectif
Pour une collecte « Conversations non lues » du terminal du poste, proposer à chaque conversation un sujet de
destination à partir de la mémoire des correspondances et des tickets exclusifs, et tracer chaque proposition.

## Comportement attendu

### Cas nominal
1. `GET /api/workspaces/{id}/teams-routing/{collectionId}` (terminal du poste seulement).
2. La collecte doit être une collecte des non lues (`conversation_key` = clé F-299) du terminal du poste du compte.
3. Les messages sont regroupés par conversation (champ `conversation` de F-299), dans l'ordre de la collecte.
4. **Candidats** : les sujets du compte sur le même poste, ni terminal du poste, ni terminal Teams, ni archivés, ni
   fusionnés, ni fil Jarvis.
5. Par conversation (clé = `conversationKey(titre)` de F-283) :
   - **(a) mémoire** : dernière décision VALIDE / CORRIGE / DIRECTE de `teams_routing_proposals` pour cette clé sur
     ce poste vers un candidat ; sinon dernier envoi (`teams_uia_sent_messages`) de cette clé vers un candidat.
     Source `MEMOIRE`, indice « envoyée à X le JJ/MM ».
   - **(b) tickets** : clés de tickets citées dans les messages (`[A-Z][A-Z0-9]{1,9}-[0-9]{2,7}`, 20 au plus) ; pour
     chacune, les candidats qui la citent dans leur fil depuis 60 jours ; ne comptent que les tickets **exclusifs**
     (un seul candidat). Si tous les tickets exclusifs désignent le même sujet : source `TICKETS`, indice « cite
     SECU-1597, ECS-12 ».
   - (a) et (b) d'accord, ou (a) seule : (a). (a) et (b) en désaccord : (a), et l'indice signale le désaccord
     (« cite SECU-1597, vu dans waf »). Ni l'une ni l'autre, ou tickets exclusifs vers plusieurs sujets : **à ranger**
     (source `AUCUNE`, sujet nul).
6. Les propositions sont **enregistrées** (une ligne par conversation) au premier appel ; les appels suivants
   rendent les mêmes lignes (idempotent, pas de recalcul).
7. Réponse : `{collectionId, proposals:[{id, conversation, messageCount, proposed:{id,name}|null, source, evidence,
   decision, finalSubject}], subjects:[{id,name}]}` (la liste des candidats sert à « changer », SF-300-03).
8. `docs/ops/F-300-mesure-ventilation.md` : requête du taux de bonnes propositions (validées sans correction /
   décidées), par source et par semaine.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Hors terminal du poste | `unread_central_only` (règle SF-299-03) | 409 |
| Collecte inconnue, d'un autre sujet ou d'un autre compte | `not_found` | 404 |
| Collecte qui n'est pas un relevé des non lues | `not_unread` « Seul un relevé de toutes les conversations non lues se ventile. » | 409 |
| Sujet d'autrui | 404 | 404 |
| Aucun candidat (poste sans sujet) | toutes les conversations « à ranger » | 200 |

## Critères d'acceptation
- [ ] Mémoire : une conversation déjà envoyée à waf est proposée vers waf, source MEMOIRE ; une décision validée plus
      récente l'emporte sur l'envoi.
- [ ] Tickets : un ticket cité seulement dans waf ⇒ waf, source TICKETS ; un ticket cité dans deux sujets ne compte pas.
- [ ] Désaccord (a)/(b) ⇒ (a) avec l'indice du désaccord ; rien ⇒ à ranger.
- [ ] Le terminal du poste, le terminal Teams, un sujet archivé ou fusionné ne sont jamais proposés.
- [ ] Idempotent : deux appels rendent les mêmes identifiants de propositions.
- [ ] Isolation : candidats, mémoire et tickets ne lisent que le compte (`user_id`) et le poste du terminal.

## Périmètre

### Hors scope (explicite)
- Décider, déposer, réglage validée / directe : SF-300-02. Écran : SF-300-03. Traitement : SF-300-04.
- Analyse de l'agent pour « à ranger » et découpage en fils : SF-300-05.

## Contraintes de validation
| Champ | Obligatoire | Valeurs | Normalisation |
|---|---|---|---|
| tickets | — | 20 par conversation au plus, fenêtre 60 j | majuscules telles que citées |
| `evidence` | — | 1000 caractères au plus | tronqué |

## Technique

### Endpoint(s)
| Méthode | URL | Auth | Rôle minimum |
|---|---|---|---|
| GET | `/api/workspaces/{id}/teams-routing/{collectionId}` | Oui | accès Atelier + terminal du poste |

### Tables impactées
| Table | Opération | Notes |
|---|---|---|
| `teams_routing_proposals` | CREATE / INSERT / SELECT | nouvelle (migration 300-01) |
| `teams_uia_collections` | SELECT | collecte des non lues |
| `teams_uia_sent_messages` | SELECT | mémoire (a) |
| `atelier_messages` | SELECT | tickets cités (b), filtre `user_id` + sujets candidats + 60 j |
| `workspaces` | SELECT | candidats (`user_id`, `host_id`) |

### Migration Liquibase
- [x] `300-01-teams-routing-proposals.xml` : table + index `(user_id, collection_id)` et
      `(user_id, host_id, conversation_key, decided_at)`. Rollback : `dropTable`.

### Composants
- `TeamsRoutingProposal` (entité), `TeamsRoutingProposalRepository`, `TeamsRoutingService` (propositions),
  `WorkspaceTeamsRoutingController`. `TeamsUiaSentMessageRepository` (+1 requête), `AtelierMessageRepository` (+1).

## Plan de test

### Tests unitaires
- [ ] `TeamsRoutingServiceTest` — mémoire (envoi, décision plus récente), tickets exclusifs / partagés, désaccord,
      à ranger, candidats exclus, idempotence, collecte non « non lues » ⇒ refus, hors terminal du poste ⇒ refus.

### Tests d'intégration
- [ ] `TeamsRoutingApiIntegrationTest` — base de test : relevé enregistré, `GET` ⇒ propositions (mémoire réelle
      via `teams_uia_sent_messages`, tickets via `atelier_messages`) ; sujet ⇒ 409 ; autre compte ⇒ 404.

### Isolation workspace
- [x] Applicable — un envoi et un ticket d'un autre compte sur un sujet homonyme ne sont jamais lus (test d'intégration).

## Dépendances
- F-299 (SF-299-01/03) : done / en cours de merge.

## Préoccupations transversales
- Contexte tenant : non (aucun nouveau moyen de résoudre le tenant ; `requireOwned` puis `user_id` + `host_id`).
- Auth, plans / limites, navigation : non.

## Notes et décisions
- Décisions D1-D8 : `CADRAGE-F-300-ventiler-teams-vers-les-sujets.md`.
