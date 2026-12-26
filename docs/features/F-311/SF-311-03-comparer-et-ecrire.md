# Mini-spec — [F-311 / SF-311-03] Comparer à la fiche et écrire

- **Feature parente** : `F-311` · **Statut** : `ready` · **Créée le** : 2026-12-25
- **Branche** : `feat/SF-311-03-comparer-et-ecrire`

## Objectif

Écrire chaque note en attente dans la fiche vivante de son sujet, une seule fois, sans rien écraser, et nommer les
livrables qu'elle contredit.

## Comportement attendu

### Cas nominal

1. Toutes les 30 s, les notes `A_ECRIRE` sont groupées par sujet ; un seul pod prend un groupe (bail de 5 min).
2. Poste connecté, runner à jour, aucun tour sur le poste depuis 60 s (au-delà de 2 h d'attente, on n'attend plus que
   le sujet concerné) : lecture directe de `STATE.md` et `PLAN-ACTION.md`.
3. Un appel au modèle compare. « Déjà » n'est accepté que si la ligne désignée existe. Une seule écriture dans
   `STATE.md` : les lignes nouvelles en tête de la section « Décisions notées automatiquement », et la marque
   « (corrigé le JJ/MM/AAAA, voir « Décisions notées automatiquement ») » en fin des lignes contredites (3 par note au plus).
4. Section absente ⇒ créée avant la deuxième section du fichier : le statut reste en tête, et la section reste dans la
   partie que l'agent reçoit à chaque tour.
5. Livrables contredits : pages publiées des 30 derniers jours et 12 fichiers HTML les plus récents, du sujet et du terminal, où l'ancienne valeur est
   écrite à côté d'au moins deux mots distinctifs de la note ; les PDF et images de même nom sont ajoutés.

Format : `- 22/12/2026 21:12 : <note> — remplace : « <ancienne valeur> » (dit par l'utilisateur, terminal « x ») [sujet à confirmer]`.

### Cas d'erreur

| Situation | Comportement attendu |
|---|---|
| Poste éteint, runner ancien, mode plan, tour en cours | La note attend, avec sa raison |
| Conflit d'empreinte | Relecture au passage suivant |
| Réponse perdue après une écriture réussie | Ligne reconnue au passage suivant ⇒ écrite, sans doublon |
| Fiche absente, UTF-16, trop grosse ; règle « refuser » ou « demander » | `NON_ECRITE`, avec sa raison |
| Modèle indisponible | Nouvel essai ; après 5 échecs, écriture sans comparaison sémantique, seul le doublon exact est écarté |

## Critères d'acceptation

- [ ] Une note du terminal A sur le sujet B s'écrit dans la fiche de B.
- [ ] Déjà écrite par l'agent ⇒ `DEJA_NOTEE`, fichier inchangé.
- [ ] Une correction marque l'ancienne ligne et n'en supprime rien.
- [ ] Poste éteint puis reconnecté ⇒ écrite une fois.
- [ ] CRLF, BOM et Windows-1252 conservés.
- [ ] Fichier modifié entre lecture et écriture ⇒ rien d'écrasé.
- [ ] Permissions et mode plan respectés.
- [ ] Les livrables ne sont jamais modifiés.
- [ ] Les notes d'un compte n'atteignent jamais un poste ou une page d'un autre.

## Hors scope

Modifier un livrable ; lire le contenu d'un PDF ou d'une image ; créer une fiche.

## Valeurs initiales

`app.atelier.decision-notes.reconcile-model` = `claude-sonnet-5-5` ; attente maximale de tout le poste : 2 h.

## Contraintes de validation

15 notes par passage et par sujet ; extrait de fiche ≤ 24 000 caractères ; 8 livrables nommés au plus.

## Technique

Colonnes de `decision_notes` déjà posées par SF-311-01. Journal du poste : `RunnerAuditService`, outil `decision_note`.
Préoccupations transversales : aucune (les permissions sont lues, pas modifiées).

## Plan de test

- Unitaires : édition de fiche (section, marque, tableau, bloc de code, encodages), lecture du verdict, livrables.
- Intégration : runner simulé en mémoire pour chaque critère ; isolation entre deux comptes.
