# Mini-spec — [F-312 / SF-312-04] L'encart dit ce qui manque, sans promettre la vérité

**Feature parente** : F-312 · **Statut** : done · **Date** : 2026-12-25 · **Branche** : `feat/SF-312-04-encart`

## Objectif

L'encart d'un message montre une relance non vérifiée ou un constat unique, et ne présente plus une valeur « relue »
comme une garantie.

## Comportement attendu

Dans le bandeau d'alerte existant (F-304), une ligne au plus par motif :
- `followUp.state = REPONDU` ⇒ « **A déjà répondu** le 15/12 13:10 (terminal « xyz ») » ;
- `followUp.state = NON_LU` ⇒ « **Relance** : réponse éventuelle non vérifiée » ;
- `singleFinding` ⇒ « **Constat à confirmer** : « … » », infobulle « Il manque une seconde voie ou un témoin » ;
- `alreadySent.terminal` ⇒ ajouté à « Déjà envoyé ».

« N faits relus » devient « N valeurs retrouvées dans les sources » ; l'infobulle commence par « Présence contrôlée, pas
l'exactitude. » puis liste les sources comme avant.

| Cas d'erreur | Comportement |
|---|---|
| Champs absents (réponses d'avant F-312) ou mal formés | Rien de nouveau affiché |
| État inconnu | Ignoré |

## Critères d'acceptation

- [x] Chacun des quatre motifs s'affiche ; aucun sans le champ correspondant.
- [x] Le mot « relu » n'apparaît plus sur l'encart.
- [x] « Copier » et « Marquer envoyé » restent actifs.
- [x] Jetons de couleur existants seulement (`docs/DESIGN_SYSTEM.md`).

## Hors périmètre

Compteur « À envoyer » du tableau du sujet ; terminal Teams.

## Contraintes de validation

Sans objet (affichage).

## Technique

Endpoint, table, migration : aucun. Composants : `message-fact-check.ts`, `CopyBlockComponent`. Transversal : aucun.

## Plan de test

- Unitaires : `message-fact-check.spec.ts`, `copy-block.component.spec.ts`.
- Intégration et isolation : sans objet (aucun appel nouveau).
