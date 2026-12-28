# Mini-spec — F-305 / SF-305-02 Consigne figée par conversation

## Identifiant
`F-305 / SF-305-02`

## Feature parente
`F-305` — Garder le raisonnement après une pause

## Statut
`done`

## Date de création
2026-12-28 (code commencé le 20/12, repris)

## Branche Git
`feat/SF-305-02-consigne-figee`

---

## Objectif
La consigne système du premier tour d'une conversation est renvoyée à l'identique, et ce qui a changé depuis est dit dans
le message du tour : le fournisseur garde le raisonnement des tours passés.

## Comportement attendu

### Cas nominal
1. Au premier tour d'une conversation, la consigne bâtie est envoyée et rangée, par utilisateur, terminal et mode
   (« Agir », « Réponse/Plan »).
2. Aux tours suivants, la consigne est toujours rebâtie à neuf. Si elle diffère de la consigne figée, c'est la figée qui
   part, et l'écart ligne à ligne est joint **en tête du message du tour** : `-` retirée, plus en vigueur ; `+` en
   vigueur ; `~` retirée ici mais encore en vigueur ailleurs. La section concernée est nommée.
3. L'annonce est **cumulée** depuis la consigne figée. Elle n'est pas répétée tant que la dernière annonce présente dans
   les messages envoyés est exactement celle du tour.
4. La présence est vérifiée **dans les messages**, au montage puis avant chaque appel. Si le message qui la portait a été
   résumé, est sorti de la fenêtre ou a perdu son ruban, elle est refaite.
5. Une annonce passée devenue fausse est annulée nommément.

### On refige (consigne à neuf, raisonnement passé perdu comme avant)
| Situation | Pourquoi |
|---|---|
| Fil résumé ou remis à zéro (frontière) | Le début de la conversation a changé de toute façon |
| **Directive de la passerelle** changée : rôle, doctrines, mode, droits, guides d'outils | Une permission ou une règle de sécurité ne doit jamais dépendre d'un texte périmé |
| Section entière disparue (`CLAUDE.md`, `GOUVERNANCE.md`, paquet) | Peut n'être qu'une lecture manquée : ne pas la déclarer retirée |
| Annonce de plus de 20 000 caractères, ou écart trop grand à calculer | L'annonce serait plus lourde qu'utile |

Si une annonce fausse reste dans les messages gardés, une ligne dit que la consigne s'applique telle quelle.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Base illisible ou écriture refusée | La consigne du tour part telle quelle ; journal `warn` ; le tour n'est jamais perdu | — |
| `APP_ATELIER_FREEZE_SYSTEM=false` | Consigne du tour, comme avant ; les annonces passées devenues fausses sont annulées | — |
| Tour de routine à contexte neuf | Consigne du tour, rien de figé | — |

## Écarts avec le cadrage
- **Doctrines non annoncées : on refige.** Le cadrage (§ 4) les annonçait. Une directive de la passerelle reste ainsi
  toujours dans la consigne système, à jour. Coût : une perte de raisonnement par conversation après un déploiement qui
  modifie une doctrine.
- Seule exception : la courte note « l'outil prime sur une recette du poste », placée après les fichiers du client, est
  annoncée comme eux. Ce n'est pas une permission.
- **Une consigne figée par mode.** Changer de mode change aussi les outils : le raisonnement est écarté de toute façon.
- **Pas d'état « ce que le fil sait »** en base : il se lit dans les messages envoyés.

## Critères d'acceptation
- [x] Un changement de date garde la consigne identique à l'octet près et dit la nouvelle date dans le message.
- [x] `CLAUDE.md`, `GOUVERNANCE.md`, paquet de gouvernance et sommaire de la carte modifiés parviennent au modèle.
- [x] Une ligne retirée est désignée comme n'étant plus en vigueur ; une ligne encore présente ailleurs ne l'est jamais.
- [x] L'annonce est refaite quand le message qui la portait n'est plus envoyé, y compris pendant le tour.
- [x] Changements successifs, règle rétablie, retour à l'état initial : l'état final est dit sans contradiction.
- [x] Seuil de 20 000 caractères : 20 000 annonce, 20 001 refige.
- [x] La directive « Réponse/Plan » est présente si et seulement si le tour est dans ce mode, jamais dans un message.
- [x] Le renvoi de SF-315-02 et l'annonce cohabitent, et reviennent tous deux après une reconstruction.
- [x] Lecture et purge filtrées par `user_id` ; purge avec le terminal et avec le compte.
- [ ] Essai avec un vrai modèle : dix scénarios sur treize joués, sans échec ; trois à jouer avant la mise en service
  (`docs/ops/F-305-essai-consigne-figee.md`).
- [ ] En prod (J+7) : `SYSTEM_CHANGED` et `tout_perdu` après une pause proches de 0 (`docs/ops/mesure-par-tour.md`).

## Périmètre
### Hors scope (explicite)
- Outils figés, ruban des tours sortis de la fenêtre (SF-305-03, conditionnelle à la mesure).
- Le raisonnement déjà perdu.
- Les outils ne sont jamais figés : leur liste, donc les permissions appliquées par le code, est celle du tour.

## Valeurs initiales
| Champ | Valeur |
|---|---|
| `app.atelier.freeze-system` | `true` |

## Contraintes de validation
Aucun champ saisi. Annonce : 20 000 caractères au plus. Écart : 4 millions de cases (≈ 2 000 × 2 000 lignes).

## Technique
### Endpoint(s)
Aucun.
### Tables impactées
`atelier_thread_systems` (nouvelle) — clé `user_id, workspace_id, turn_mode`.
### Migration Liquibase
- [x] `305-02-thread-systems.xml` (rollback : retrait de la table).
### Classes
`FrozenSystem` (décision, écart, annonce ; pure), `FrozenSystemStore`, `JdbcFrozenSystemStore`, `AtelierChatService`
(montage et garde avant chaque appel), `WorkspaceService` et `AccountService` (purges).
### Interactions vérifiées
- **F-301** : le découpage du cache suit la consigne envoyée (longueur rangée avec elle).
- **SF-315-01** : la durée du cache ne dépend pas du contenu ; rien n'est modifié.
- **Anthropic ↔ Bedrock** : tout se calcule sur les types neutres, avant le choix du canal. Changer de canal ne change ni
  la consigne ni l'annonce.
- **Sous-agents** : ils ont leur propre consigne et n'utilisent jamais la consigne figée.

## Plan de test
### Tests unitaires
- [x] `FrozenSystemTest` — décision, écart, annonces successives, annulation, seuil, citation par l'utilisateur ou un outil.
- [x] `AtelierChatServiceFrozenSystemTest` — la boucle réelle : nuit, chaque source, résumé, reconstruction, mode,
  coupe-circuit, panne, blocs d'état.
### Tests d'intégration
- [x] `JdbcFrozenSystemStoreTest`, `TurnMeasureWriterIntegrationTest` (empreinte de consigne stable après une nuit).
### Isolation
- [x] `JdbcFrozenSystemStoreTest` et `AccountDeletionPurgeApiIntegrationTest`.

## Dépendances
SF-305-01, F-276 (livrées).

## Préoccupations transversales
| Préoccupation | Cochée | Composants impactés |
|---|---|---|
| Auth / Principal | Non | — |
| Contexte tenant | Non | — |
| Plans / limites | Non | — |
| Navigation / routing | Non | — |
