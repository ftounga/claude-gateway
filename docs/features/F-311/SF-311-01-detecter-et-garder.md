# Mini-spec — [F-311 / SF-311-01] Détecter les décisions d'un échange et les garder

- **Feature parente** : `F-311` · **Statut** : `in-progress` · **Créée le** : 2026-12-25
- **Branche** : `feat/SF-311-01-detecter-les-decisions`

## Objectif

Après chaque tour humain, relire l'échange hors du temps de réponse et ranger en base les décisions, corrections,
responsables et échéances, chacun rattaché à son sujet.

## Comportement attendu

### Cas nominal

1. Fin de tour ⇒ `DecisionNotes.afterTurn(...)` : une soumission en mémoire ; un fil de remise inscrit `DECISION_DETECT`.
2. Le travail relit, sous `user_id`, la réponse, les messages de l'utilisateur depuis la réponse précédente du même fil,
   et cette réponse précédente ; il liste les sujets du poste (non archivés, ni terminal du poste, ni terminal Teams)
   avec une description tirée de la copie en base de leur `STATE.md`.
3. Un appel à `AIProvider`. Gardes : JSON lisible ; type connu ; sujet de la liste ; citation présente dans l'échange
   (comparaison sur lettres et chiffres, horodatages de dictée retirés) ; texte sur une ligne, coupé à 400 caractères ;
   aucun secret ; 6 notes au plus.
4. Les notes sont rangées `A_ECRIRE`. Rejouer le travail n'ajoute rien (`message_id` + `position` uniques).

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Fournisseur indisponible, réponse illisible ou coupée | Nouvel essai par la file (8 essais, recul croissant) | — |
| Coupe-circuit fermé | Rien n'est mis en file ; les travaux en attente ne sont pas pris | — |
| Tour automatique, terminal hébergé, réponse vide | Travail abandonné, sans appel | — |
| Terminal d'autrui à la lecture | Refus | 404 |

## Critères d'acceptation

- [ ] Un échange qui porte une décision sur un autre sujet du poste range la note sur ce sujet.
- [ ] Une note dont la citation n'est pas dans l'échange n'est pas rangée.
- [ ] Sujet hors liste ou incertain ⇒ sujet du terminal, `douteux` vrai.
- [ ] Une note qui contient un secret n'est pas rangée.
- [ ] Rejouer le travail ne crée aucun doublon et n'appelle pas le modèle.
- [ ] La fin du tour n'attend rien et ne casse jamais.
- [ ] Un compte ne lit ni n'écrit jamais les notes d'un autre ; la suppression du compte les efface.

## Hors scope

Écrire dans la fiche (SF-311-03), l'écran (SF-311-04).

## Valeurs initiales

| Champ | Valeur | Règle |
|---|---|---|
| `status` | `A_ECRIRE` | toujours à la création |
| `app.atelier.decision-notes.enabled` | `true` | `APP_ATELIER_DECISION_NOTES_ENABLED` |
| `app.atelier.decision-notes.detect-model` | `claude-opus-5-5` | `APP_ATELIER_DECISION_NOTES_DETECT_MODEL` |

## Contraintes de validation

| Champ | Obligatoire | Longueur max | Valeurs |
|---|---|---|---|
| `kind` | oui | 16 | `DECISION`, `CORRECTION`, `RESPONSABLE`, `ECHEANCE` |
| `body` | oui | 400 | une ligne |
| `old_value` | non | 200 | une ligne |
| `quote` | oui | 400 | — |

## Technique

- `GET /api/workspaces/{id}/messages/decision-notes` : les notes nées dans ce terminal (200 dernières), garde du terminal.
- Table `decision_notes`, migration `311-01-decision-notes.xml` (rollback : la table se retire).
- `AtelierChatService` : un setter facultatif et un appel après la réponse.

### Préoccupations transversales

Aucune : ni auth, ni quota modifié (la consommation est décomptée par l'existant), ni navigation. Purge du compte par
`AccountDataPurger`.

## Plan de test

- Unitaires : gardes (citation, horodatages, secret, sujet, bornes), message au modèle, tour automatique.
- Intégration : travail complet avec un faux fournisseur, rejeu, endpoint, terminal d'autrui (404).
- Isolation : notes et messages d'un autre compte invisibles.
