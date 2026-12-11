# Mini-spec — F-296 / SF-296-03 — Une lecture déléguée en échec ne tombe plus en silence

## Identifiant
`F-296 / SF-296-03` — feature parente `F-296`

## Statut
`done`

## Date de création
2026-12-11

## Branche Git
`feat/SF-296-03-lecture-deleguee-visible`

---

## Objectif
Quand la sous-boucle de lecture (`explore`, sous-tâche de lecture) échoue, l'agent **et** l'utilisateur savent
pourquoi (accès au modèle refusé ou autre panne), et l'exploitation peut le compter.

## Contexte et écart assumé avec le cadrage
Cause du 10/12 confirmée dans CloudWatch : refus `403 permission_error` du second canal sur `claude-sonnet-5`
(modèle d'exploration). **Décision de l'orchestrateur (PO en cours de vérification côté AWS)** : ne toucher **ni**
à la configuration du modèle d'exploration **ni** aux modèles par défaut. Donc, par rapport au cadrage :
- **pas de relance sur le modèle principal** (elle changerait de fait le modèle servi) ;
- **pas de vérification au démarrage** (elle appellerait le fournisseur au boot) ;
- on garde : le motif nommé, le message à l'agent, la note à l'utilisateur, le journal et la mesure.

Nommage : la mesure compte toutes les **délégations de lecture** (`explore` et sous-tâches de lecture), d'où
`read_delegation_*` plutôt que `explore_failures`.

---

## Comportement attendu

### Cas nominal (aucune panne)
Rien ne change : réponse, coût, consigne système et liste d'outils identiques. La mesure du tour porte le nombre
de délégations de lecture (`read_delegations`), échecs à 0.

### Accès refusé au modèle (401, 403, 404 ou types `permission_error`, `authentication_error`, `not_found_error`)
1. Le résultat d'outil rendu à l'agent dit : lecture déléguée impossible, modèle et motif (« statut 403,
   permission_error »), le refus se répétera dans ce tour, **le dire en tête de la réponse** (« Lecture des sujets
   dégradée : accès au modèle de lecture refusé »), puis lire soi-même un sujet à la fois en écrivant ce qu'on
   retient de chaque sujet avant le suivant.
2. Journal `WARN LECTURE_DELEGUEE_EN_ECHEC outil=explore modèle=… accèsRefusé=true motif=…` (sans contenu).
3. La gateway joint à la réponse une note factuelle : « **Lecture déléguée en échec** : N délégation(s) de lecture
   sur M ont échoué pendant ce tour, dont K refusée(s) par le fournisseur (accès au modèle `…`, statut 403,
   permission_error). Ces lectures ont été faites dans le fil principal, ou pas du tout : la réponse ci-dessus peut
   être incomplète sur les sujets concernés. » — persistée avec la réponse, donc visible même si l'agent l'omet.
4. Mesure : `read_delegations`, `read_delegation_failures`, `read_delegation_denials` dans `atelier_turn_measures`.

### Autre panne
Résultat d'outil « L'exploration a échoué (statut 500, api_error | cause inconnue) ; dis-le dans ta réponse
(« lecture déléguée en échec ») et poursuis toi-même. » ; même journal (`accèsRefusé=false`), même note sans la
mention du refus.

### Cas d'erreur
| Situation | Comportement |
|---|---|
| Panne sans réponse HTTP (exception locale) | motif « cause inconnue », jamais classé « accès refusé » |
| Écriture de la mesure en échec | journalisée et oubliée (comportement existant) |

---

## Critères d'acceptation
- [x] Un 403 `permission_error` enveloppé dans la chaîne de causes est classé accès refusé ; 404/401 aussi ;
  500 et exception locale non.
- [x] L'agent reçoit le motif et la consigne de le dire en tête ; l'utilisateur lit la note dans la réponse.
- [x] Un tour sans échec n'a aucune note (réponse inchangée).
- [x] Les trois compteurs sont rangés ; `NULL` quand aucune délégation.
- [x] Aucun changement de modèle, de configuration, de consigne système ni de liste d'outils.

## Plan de test
- Unitaires `ReadDelegationFailuresTest` (6) : motifs, message à l'agent, note.
- `AtelierChatServiceParallelExploreTest` (+3) : 403 réel bout en bout (agent + réponse), autre panne, aucun échec.
- `AtelierChatServiceParallelReadTaskTest` : assertion mise à jour (note jointe).
- Intégration `TurnMeasureWriterIntegrationTest` (+1) : colonnes écrites, `NULL` sans délégation.
- Isolation : les compteurs sont indexés par `turnKey(userId, workspace)` (comme `turnRunnerCounters`).

## Impact
- **Tables** : `atelier_turn_measures` + 3 colonnes nullables (migration `296-03-turn-measures-read-delegations`,
  rollback = retrait). Compatible rollout à deux versions.
- **Composants** : `AtelierChatService` (`explore`, `readOnlyTask`, fin de tour), `ReadDelegationFailures`
  (nouveau), `TurnMeasure`, `TurnMeasureWriter`.
- **Endpoints, runner, frontend** : non modifiés (la note est du texte de réponse, rendu par l'écran existant).

## Préoccupations transversales
Aucune cochée : ni auth, ni tenant (compteurs par tour de l'utilisateur), ni plans/limites, ni navigation.

## Hors périmètre
- Rétablir l'accès au modèle d'exploration (exploitation, PO).
- Relance automatique sur un autre modèle ; vérification au démarrage.
- Sous-tâches écrivaines (`task` avec worktree) : inchangées.
