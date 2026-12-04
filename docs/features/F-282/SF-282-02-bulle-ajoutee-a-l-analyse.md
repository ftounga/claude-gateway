# Mini-spec — F-282 / SF-282-02 — La bulle dit « ajoutée à l'analyse en cours » et montre la capture

## Identifiant
`F-282 / SF-282-02`

## Feature parente
`F-282` — Une capture envoyée pendant l'analyse s'ajoute à la même réponse

## Statut
`in-progress`

## Date de création
2026-12-04

## Branche Git
`feat/SF-282-02-bulle-ajoutee-a-l-analyse`

---

## Objectif
Pendant un tour, un envoi — texte, mail ou message collé, capture, fichier (générique, précision PO du 04/12) — apparaît dans le fil comme **ajouté à l'analyse en cours**, avec sa capture
visible dans la bulle, au lieu d'une « précision en attente » sans image.

## Comportement attendu
### Cas nominal
1. Pendant un tour (moteur local), Entrée sur une saisie contenant une ou plusieurs puces (`[Image #1]`, `[Fichier #1]`, `[Vidéo #1]`) ou du texte seul : la bulle de précision porte les
   pièces jointes des puces (chemin, taille, identifiant de dépôt) — rendu F-169 existant (vignette / nom + taille).
2. Libellé de la précision :
   - en attente : « ajouté à l'analyse en cours — lu dès la fin de l'outil en cours » ;
   - lue : « ajouté à l'analyse en cours · lu à l'étape N » (ou « ajouté à l'analyse en cours » sans étape) ;
   - tour de suite / abandon : inchangés (« ouvre un tour de suite », « non prise en compte — tour arrêté »).
3. Rien ne change hors tour : un envoi ouvre un tour comme avant.

### Cas d'erreur
| Situation | Comportement attendu |
|---|---|
| Précision refusée (erreur HTTP) | bulle « non prise en compte — tour arrêté », notification d'erreur (inchangé) ; la pièce reste dans la bulle |
| Tour déjà fini (`409 no_live_turn`) | la précision part comme message (inchangé) ; la pièce, non consommée, est lue par ce tour (fenêtre F-115) |
| Puce en échec / annulée | non jointe (filtre `pendingAttachments` existant) |

## Critères d'acceptation
- [ ] Une précision avec puce image affiche la pièce dans sa bulle (`files` non vide).
- [ ] Le libellé de la précision en attente contient « ajouté à l'analyse en cours ».
- [ ] Une précision sans pièce n'a pas de `files`.
- [ ] Couleurs/polices : aucune nouvelle (classes existantes `terminal-steer-state`, puces F-169) — design system respecté.

## Plan de test minimal
- **Unitaires Angular** : `atelier-terminal` — libellés `steerStateLabel` ; `atelier.component` — précision envoyée
  pendant un tour porte `files` des puces et purge les puces.
- **Intégration** : couverte par SF-282-01 (rattachement côté passerelle).
- **Isolation** : aucune donnée nouvelle ; les identifiants de dépôt viennent des puces de l'utilisateur.

## Technique
- Endpoints : aucun changement. Tables : aucune. Migration : non applicable.
- Composants : `AtelierComponent` (`dispatchMessage`, `steer`), `AtelierTerminalComponent` (`steerStateLabel`).

## Préoccupations transversales
Aucune.

## Hors périmètre
Bouton « suite du fil » ; fenêtre d'attente après Entrée (écartée au cadrage).
