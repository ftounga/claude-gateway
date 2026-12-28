# Mini-spec — [F-311 / SF-311-04] La ligne sous la réponse

- **Feature parente** : `F-311` · **Statut** : `done` · **Créée le** : 2026-12-25
- **Branche** : `feat/SF-311-04-ligne-sous-la-reponse`

## Objectif

Dire, d'une ligne discrète sous la réponse, ce qui a été noté et dans quelle fiche.

## Comportement attendu

### Cas nominal

- « Noté dans waf » suivi du texte ; plusieurs notes : « 3 notes rangées : waf, alarm4tech », dépliable.
- En attente : « À noter dans waf » et sa raison (« poste hors ligne », « mettre à jour le runner »).
- Déjà notée par l'agent : rien n'est affiché, sauf un livrable contredit.
- Livrables contredits : « À vérifier : page.html, page.pdf portent encore l'ancienne valeur ».
- Lecture à l'ouverture du terminal, puis après chaque fin de tour (15 s, 45 s, 2 min, 5 min), et toutes les 5 min
  tant qu'une note attend et que l'onglet est visible.

### Cas d'erreur

| Situation | Comportement attendu |
|---|---|
| Lecture impossible | Aucune ligne, aucun message d'erreur |
| Changement de terminal pendant la lecture | Réponse ignorée |
| Note refusée (permissions, fiche absente ou trop volumineuse) | « Non noté dans waf » et sa raison |
| Sujet supprimé depuis | « un sujet retiré » à la place du nom |
| Terminal refermé | Lignes effacées, relecture arrêtée |

## Critères d'acceptation

- [x] La ligne apparaît sans recharger, sous la bonne réponse, et survit au rechargement.
- [x] Aucune question, aucun bouton d'action.
- [x] Couleurs, polices et espacements du design system ; lisible au clavier et au lecteur d'écran.

## Hors scope

Modifier ou supprimer une note depuis l'écran.

## Contraintes de validation

Aucune saisie.

## Technique

Composant `terminal-decision-notes`, service `DecisionNotesService`, endpoint de SF-311-01. Navigation inchangée.

## Plan de test

- Composant : une note, plusieurs, en attente, déjà notée, livrables. Service : URL. Terminal : changement de sujet.
- Terminal refermé, sujet retiré, note refusée.
- Isolation : portée par l'endpoint (SF-311-01).
