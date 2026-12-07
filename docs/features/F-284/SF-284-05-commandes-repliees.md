# Mini-spec — F-284 / SF-284-05 Commandes du poste : repliées, sous les projets

## Identifiant
`F-284 / SF-284-05`

## Feature parente
`F-284` — Exécuter une commande sur un poste sans tour d'agent : la file de commandes

## Statut
`in-review`

## Date de création
2026-12-07

## Branche Git
`feat/SF-284-05-commandes-repliees`

---

## Objectif
Le bloc **Commandes du poste** de la carte du poste ne prend plus de place : replié par défaut, placé sous
le bloc des projets.

## Comportement attendu

### Cas nominal
- Le bloc reste invisible tant que le poste n'a reçu aucune commande (inchangé).
- **Replié par défaut** : seul l'en-tête est visible — icône `terminal`, titre « Commandes du poste »,
  nombre de commandes, badge « N à approuver » s'il y en a — avec le bouton *Actualiser*.
- L'en-tête est un **bouton** (`aria-expanded`, `aria-controls` vers la liste, chevron) : clic, Entrée ou
  Espace déplie ; un second geste replie.
- **Commandes à approuver** : le badge reste visible replié, pour qu'une approbation ne passe pas
  inaperçue. **Choix PO : le bloc ne se déplie PAS automatiquement** dans ce cas — replié par défaut, toujours.
- Replié, la liste n'est pas rendue : aucune lecture de sortie possible ; la sortie reste lue à la demande
  (`GET …/commands/{id}`) une fois déplié. Lectures d'API : identiques à aujourd'hui (une liste à
  l'ouverture de la carte, après chaque geste et sur *Actualiser*) — le compte et le badge en ont besoin.
- **Placement** : `<app-host-commands>` quitte l'en-tête de la carte et passe **après les panneaux
  d'onglets** (dont la grille des projets). Il reste visible quel que soit l'onglet actif — sinon une
  commande à approuver serait cachée hors de l'onglet « Projets » — et, sur l'onglet « Projets », il
  s'affiche juste sous la grille. `<app-host-teams-uia>` reste à sa place (hors périmètre).
- Seul usage de `app-host-commands` dans le code : `postes.component.html` (vérifié par `git grep`).

### Cas d'erreur
| Situation | Comportement attendu |
|-----------|---------------------|
| Liste illisible | Le bloc ne s'affiche pas, la carte reste intacte (inchangé) |
| Toutes les commandes approuvées/refusées pendant que le bloc est déplié | Le badge disparaît, l'état déplié est conservé |
| Clic sur *Actualiser* | Relit la liste sans changer l'état replié/déplié (le bouton n'est pas dans le bouton de repli) |

## Critères d'acceptation
- [ ] Au rendu, la liste `.host-commands__list` est absente et `aria-expanded="false"`.
- [ ] Un clic sur l'en-tête déplie (`aria-expanded="true"`, liste rendue, `id` = `aria-controls`), un second replie.
- [ ] Replié, le badge « N à approuver » est visible et aucun dépliage automatique n'a lieu.
- [ ] Le nombre de commandes figure dans l'en-tête.
- [ ] Dans la carte, sur l'onglet « Projets », la grille précède `app-host-commands` dans le DOM.
- [ ] Specs `host-commands` et `postes` vertes ; design system respecté (jetons `--cg-*`, deux habillages, focus visible, AA).

## Contraintes de validation
Aucune saisie : sans objet.

## Plan de test minimal
- **Unitaires (host-commands.component.spec)** : replié au rendu ; déplier puis replier ; badge visible replié
  sans dépliage ; tests existants adaptés (déplier avant d'agir sur une commande).
- **Composant (postes.component.spec)** : ordre dans la carte — projets avant commandes.
- **Intégration / isolation utilisateur** : sans objet — aucun endpoint ni donnée nouvelle ; l'isolation
  `user_id` des routes `/api/runner-hosts/{hostId}/commands` est déjà couverte par SF-284-02.

## Impacts
- **Tables** : aucune. **Endpoints** : aucun.
- **Composants** : `shared/host-commands/host-commands.component.ts`, `postes/postes.component.html`.

## Préoccupations transversales
- Auth / Principal : non. Contexte tenant : non. Plans / limites : non. Navigation / routing : non.

## Hors périmètre
- Mémoriser l'état replié entre deux visites.
- Déplacer `app-host-teams-uia`.
- Toute modification d'API (par ex. un compte seul sans la liste).

## Estimation
0,25 j.
