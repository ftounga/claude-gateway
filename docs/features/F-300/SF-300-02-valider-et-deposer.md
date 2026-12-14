# Mini-spec — F-300 / SF-300-02 Valider la ventilation et déposer une carte Teams dans chaque sujet

## Identifiant
`F-300 / SF-300-02`

## Feature parente
`F-300` — Ventiler Teams vers les sujets

## Statut
`in-progress`

## Date de création
2026-12-14

## Branche Git
`feat/SF-300-02-valider-et-deposer`

---

## Objectif
Enregistrer la décision du PO pour chaque conversation (validée, corrigée, à ranger, ou directe) et déposer dans le
sujet retenu une carte Teams **en attente**, identique à une capture 💬 faite dans ce sujet ; régler le mode
« validée par moi » (défaut) ou « directe » par poste.

## Comportement attendu

### Cas nominal
1. `POST /api/workspaces/{id}/teams-routing/{collectionId}/decide` (terminal du poste), corps
   `{"choices":[{"proposalId":"…","workspaceId":"…"|null}]}` :
   - `workspaceId` nul ⇒ `A_RANGER` : la conversation reste dans le terminal du poste, déposée **en carte en attente** dans le terminal du poste lui-même (le relevé l’a marquée lue dans Teams : elle ne doit pas se perdre) ;
   - égal au sujet proposé ⇒ `VALIDE` ; différent ⇒ `CORRIGE` ;
   - la conversation est **déposée** dans le sujet : une `teams_uia_collections` du **sujet**, statut `PENDING`,
     origine `SUJET`, titre = conversation, clé = `conversationKey(titre)`, messages de la conversation, « nouveau »
     recalculé contre la mémoire **de ce sujet** (`teams_uia_sent_messages`), bloc au format F-283 — exactement ce
     qu'une capture 💬 de ce sujet produirait ; la carte en attente précédente de la même conversation dans ce sujet
     est remplacée (règle F-285) ; images : notice « Images non jointes : le relevé de plusieurs conversations ne
     capture pas l'écran. » (jamais de capture : elle montrerait une autre conversation) ;
   - la proposition retient `decision`, `final_workspace_id`, `deposited_collection_id`, `decided_at`.
   - Rien de nouveau pour ce sujet (tout déjà envoyé) ⇒ décision enregistrée, aucune carte, `deposited=false`.
2. **Correction** : une proposition déjà décidée peut être redécidée tant que sa carte est encore **en attente** : la
   carte est annulée, la nouvelle est déposée, décision `CORRIGE`.
3. Réponse : la vue SF-300-01 à jour + par proposition `deposited` (vrai / faux).
4. **Mode** : `GET|PUT /api/workspaces/{id}/teams-routing/settings` `{direct, autoProcess}` (par poste, défaut
   `false` / `false`). `POST …/teams-routing/{collectionId}/direct` (mode direct seulement) : chaque proposition non
   décidée avec un sujet est déposée, décision `DIRECTE` ; les autres restent « à ranger » sans décision.
   `autoProcess` est seulement enregistré ici (lu par SF-300-04).

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Hors terminal du poste | `unread_central_only` | 409 |
| Relevé inconnu / d'un autre compte | `not_found` | 404 |
| Proposition qui n'appartient pas à ce relevé | `not_found` | 404 |
| Sujet choisi hors des candidats du poste (autre compte, terminal du poste, archivé) | `invalid_subject` « Ce sujet n'est pas un sujet de ce poste. » | 400 |
| Redécider une proposition dont la carte a déjà été envoyée ou annulée | `already_sent` « Cette conversation a déjà été traitée dans son sujet. » | 409 |
| `…/direct` alors que le mode direct est éteint | `not_direct` « La ventilation directe n'est pas activée pour ce poste. » | 409 |

## Critères d'acceptation
- [ ] Décider dépose une carte `PENDING` dans le sujet, au format d'une capture 💬 du sujet (titre, clé, bloc
      F-283, « nouveau » contre la mémoire du sujet), visible par `GET …/teams-uia/pending` du sujet.
- [ ] VALIDE / CORRIGE / A_RANGER selon le choix ; `decided_at`, `final_workspace_id`, carte tracés.
- [ ] Corriger annule la carte en attente et en dépose une dans l'autre sujet ; carte envoyée ⇒ 409.
- [ ] Jamais de capture d'écran ; notice si une image est sélectionnée.
- [ ] Mode par poste, défaut « validée par moi » ; `direct` refusé si éteint ; en direct, décision `DIRECTE`.
- [ ] Isolation : sujet cible du compte et du poste ; relevé et propositions du compte.

## Périmètre

### Hors scope (explicite)
- Écran : SF-300-03. Traitement des cartes par les sous-agents : SF-300-04 (une carte déposée se valide aujourd'hui
  dans le sujet, comme une carte du raccourci F-285).
- Notification push du dépôt : non (le PO est devant le terminal du poste).

## Contraintes de validation
| Champ | Obligatoire | Valeurs | Normalisation |
|---|---|---|---|
| `choices` | Oui | 1 à 50 | — |
| `workspaceId` | Non | candidat du poste ou nul | — |

## Technique

### Endpoint(s)
| Méthode | URL | Auth | Rôle minimum |
|---|---|---|---|
| POST | `/api/workspaces/{id}/teams-routing/{collectionId}/decide` | Oui | accès Atelier + terminal du poste |
| POST | `/api/workspaces/{id}/teams-routing/{collectionId}/direct` | Oui | idem |
| GET / PUT | `/api/workspaces/{id}/teams-routing/settings` | Oui | idem |

### Tables impactées
| Table | Opération | Notes |
|---|---|---|
| `teams_routing_proposals` | UPDATE | décision |
| `teams_uia_collections` | INSERT / UPDATE | carte `PENDING` du sujet ; annulation à la correction |
| `teams_routing_settings` | CREATE / SELECT / UPSERT | nouvelle (migration 300-02) : `host_id` clé, `user_id`, `direct`, `auto_process`, `updated_at` |

### Migration Liquibase
- [x] `300-02-teams-routing-settings.xml`, rollback `dropTable`.

### Composants
- `TeamsRoutingService.decide / direct / settings`, `TeamsUiaCollectService.depositRouted`,
  `TeamsRoutingSettings` (+ dépôt), contrôleur `WorkspaceTeamsRoutingController`.

## Plan de test

### Tests unitaires
- [ ] `TeamsRoutingServiceTest` — VALIDE / CORRIGE / A_RANGER ; sujet hors candidats ⇒ 400 ; correction (annule +
      redépose) ; carte envoyée ⇒ 409 ; direct éteint ⇒ 409 ; direct ⇒ DIRECTE.
- [ ] `TeamsUiaCollectServiceTest` — `depositRouted` : `PENDING`, origine SUJET, clé, « nouveau » contre la mémoire du
      sujet, aucune capture, notice image, carte précédente remplacée, rien de nouveau ⇒ pas de carte.

### Tests d'intégration
- [ ] `TeamsRoutingApiIntegrationTest` — décider ⇒ carte visible dans `GET …/teams-uia/pending` du sujet ; réglages
      GET / PUT ; autre compte ⇒ 404 ; sujet d'un autre compte ⇒ 400.

### Isolation workspace
- [x] Applicable — cible parmi les sujets du compte sur le poste ; jamais de dépôt chez un autre compte.

## Dépendances
- SF-300-01.

## Préoccupations transversales
- Contexte tenant : non (aucun nouveau moyen de résoudre le tenant). Auth, plans / limites, navigation : non.
