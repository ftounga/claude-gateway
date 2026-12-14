# Mini-spec — F-300 / SF-300-04 Traiter les sujets en parallèle et rendre compte dans le terminal du poste

## Identifiant
`F-300 / SF-300-04`

## Feature parente
`F-300` — Ventiler Teams vers les sujets

## Statut
`in-progress`

## Date de création
2026-12-14

## Branche Git
`feat/SF-300-04-traiter-en-parallele`

---

## Objectif
Sur « Traiter », un sous-agent par sujet (l'agent du sujet, tour sans écran) traite les cartes Teams déposées par la
ventilation, plusieurs sujets en parallèle et bornés, puis le terminal du poste reçoit un compte rendu par sujet.

## Comportement attendu

### Cas nominal
1. `POST /api/workspaces/{id}/teams-routing/{collectionId}/process` (terminal du poste) ⇒ **202** ; le traitement
   est **asynchrone**.
2. Lots : les propositions du relevé décidées vers un sujet dont la carte est encore **en attente**, regroupées par
   sujet (ordre du relevé).
3. **Parallélisme** : au plus `app.teams-routing.max-concurrent` sujets à la fois (défaut 3, borné à 1..4). Dans un
   sujet, les cartes passent **l'une après l'autre**.
4. Pour chaque carte : `LiveTurnRegistry.openIfIdle` (verrou par terminal) puis un tour **sans écran** (mécanisme des
   passages F-296 / routines F-183 : même modèle, mêmes outils, mêmes validations) avec **exactement** le message
   du 💬 : `TeamsCardRef.attach(messageOf(carte), id)` ; puis `commit` (mémoire « déjà envoyé »). C'est la même chose
   que valider la carte dans le sujet.
5. **Sujet occupé** ⇒ jamais interrompu : INCOMPLET « sujet occupé, un tour y tourne déjà » ; ses cartes restent en
   attente (rien n'est perdu ; on relance plus tard).
6. **Plafond** : `app.teams-routing.process-cap-eur` (défaut 6 €) converti en dollars (`ProviderPricingProperties`),
   réparti à parts égales entre les sujets, puis entre les cartes du sujet (`capSpend` / `releaseSpendCap`) ;
   atteint ⇒ INCOMPLET « plafond atteint ».
7. **Compte rendu** posé dans le fil du terminal du poste (message de l'assistant, sans appel au modèle) :
   « Ventilation Teams — compte rendu (k sujets, X,XX €) », puis par sujet : lien vers le sujet, ce qui est arrivé
   (conversations, messages), ce que l'agent a fait (son bloc `<<essentiel>>`, sinon le début de sa réponse, 300
   caractères), ce qui attend le PO (cartes encore en attente, question de l'agent si sa réponse finit sur une
   question, INCOMPLET et motif) ; enfin les conversations « à ranger ».
8. `GET …/teams-routing/{collectionId}/process` : état `{running, subjects:[{name, workspaceId, status, reason}],
   costEur, report}` (mémoire du pod, 24 h) pour l'écran.
9. **Traitement enchaîné** : si `autoProcess` est vrai pour le poste, `decide` et `direct` lancent le traitement dès
   qu'une carte a été déposée (défaut faux).

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Hors terminal du poste | `unread_central_only` | 409 |
| Rien à traiter (aucune carte en attente dans un sujet) | `nothing_to_process` « Aucune carte en attente à traiter. » | 409 |
| Un traitement déjà en cours pour ce terminal | `busy` « Un traitement est déjà en cours. » | 409 |
| Exception dans un tour | INCOMPLET « échec du tour (Type) », la carte reste en attente, les autres continuent | — |
| Poste perdu, interruption | INCOMPLET nommé | — |

## Critères d'acceptation
- [ ] Jamais plus de `max-concurrent` sujets simultanés (test avec tours bloquants).
- [ ] Message de chaque tour = message du 💬 (`TeamsCardRef` + bloc) ; `commit` après le tour.
- [ ] Sujet occupé jamais interrompu, cartes en attente conservées.
- [ ] Plafond réparti ; « plafond atteint » nommé.
- [ ] Compte rendu dans le fil du terminal du poste, par sujet, avec lien, coût en €.
- [ ] `autoProcess` faux par défaut : rien ne se lance seul.
- [ ] Isolation : cartes et sujets du compte (`user_id`) sur le poste du terminal.

## Périmètre

### Hors scope (explicite)
- Écran (bouton « Traiter », progression) : intégré à SF-300-03 (lecture de l'état).
- Reprise après redéploiement : un rollout tue les tours en cours comme tout tour ; les cartes non traitées restent
  en attente.

## Contraintes de validation
| Champ | Obligatoire | Valeurs | Normalisation |
|---|---|---|---|
| `app.teams-routing.max-concurrent` | Non | 1..4, défaut 3 | borné |
| `app.teams-routing.process-cap-eur` | Non | > 0, défaut 6 | — |

## Technique

### Endpoint(s)
| Méthode | URL | Auth | Rôle minimum |
|---|---|---|---|
| POST | `/api/workspaces/{id}/teams-routing/{collectionId}/process` | Oui | accès Atelier + terminal du poste |
| GET | `/api/workspaces/{id}/teams-routing/{collectionId}/process` | Oui | idem |

### Tables impactées
| Table | Opération | Notes |
|---|---|---|
| `teams_routing_proposals` | SELECT | lots |
| `teams_uia_collections` | SELECT / UPDATE | cartes ; `commit` ⇒ SENT |
| `teams_uia_sent_messages` | INSERT | via `commit` |
| `atelier_messages` | INSERT | tours des sujets ; compte rendu du terminal du poste |

### Migration Liquibase
- [x] Non applicable

### Composants
- `TeamsRoutingProcessor` (nouveau) : lots, exécuteur borné, tours, compte rendu, état.
- `TeamsUiaHotkeyService.messageOf` (réutilisé), `TeamsUiaCollectService.requirePending` / `commit`.
- Contrôleur : `process` (POST / GET) ; `decide` / `direct` appellent `afterDeposit`.

## Plan de test

### Tests unitaires
- [ ] `TeamsRoutingProcessorTest` — lots par sujet ; borne de concurrence (latch) ; message du 💬 ; commit après le
      tour ; sujet occupé ⇒ INCOMPLET, aucune carte consommée ; exception ⇒ INCOMPLET, les autres continuent ;
      plafond réparti ; compte rendu (lien, arrivé, fait, attend, à ranger, €) ; rien à traiter ⇒ 409 ; en cours ⇒
      409 ; `afterDeposit` ne lance rien si `autoProcess` faux.

### Tests d'intégration
- [ ] `TeamsRoutingApiIntegrationTest` — `POST …/process` sans carte ⇒ 409 `nothing_to_process` ; sujet ⇒ 409
      `unread_central_only` ; autre compte ⇒ 404.

### Isolation workspace
- [x] Applicable — lots lus sous `user_id` ; sujets résolus parmi les candidats du poste.

## Dépendances
- SF-300-01, SF-300-02.

## Préoccupations transversales
- **Plans / limites : oui.** Composants impactés : `AtelierChatService.capSpend` / `releaseSpendCap` (plafond F-183
  posé par sujet, comme SF-296-05), plafond de jetons par tour inchangé ; quota hébergé inchangé (chaque tour passe
  par `chatStreaming`, donc par les mêmes portes de quota). Vérification : test du plafond réparti.
- Auth, tenant, navigation : non.
