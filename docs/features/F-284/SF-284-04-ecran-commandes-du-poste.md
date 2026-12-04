# Mini-spec — F-284 / SF-284-04 Les commandes du poste, à l'écran

## Identifiant
`F-284 / SF-284-04`

## Feature parente
`F-284` — Exécuter une commande sur un poste sans tour d'agent : la file de commandes

## Statut
`in-review`

## Date de création
2026-12-04

## Branche Git
`feat/SF-284-04-ecran-commandes-du-poste`

---

## Objectif
Montrer, dans la carte du poste (`/postes`), les commandes déposées par l'API, `poste-exec.sh` ou une IA
connectée, et y donner les gestes humains : approuver, refuser, annuler, lire la sortie.

## Comportement attendu

### Cas nominal
- Sous l'en-tête de la carte d'un poste (pas « Hébergé »), un bloc **Commandes du poste** :
  - rien tant que le poste n'a reçu aucune commande (aucune régression visuelle) ;
  - les commandes **à approuver** d'abord, avec leur compte (« N à approuver »), puis les 20 dernières ;
  - par commande : statut en clair, commande (police mono), origine, client, shell, date, code de sortie,
    durée, l'avis éventuel (« mettez à jour le runner »…) et l'erreur ;
  - **Approuver** (confirmé par `MatDialog` qui rappelle qui demande et quoi), **Refuser**, **Annuler** (en file),
    **Voir la sortie** (lue à la demande, `GET …/{id}`) ;
  - retour par `MatSnackBar` ; bouton **Actualiser**. Pas de minuterie (lue à l'ouverture et après chaque geste).
- Écran « IA connectées » : le périmètre `postes:executer` est proposé à la création d'un jeton.

### Cas d'erreur
| Situation | Comportement attendu |
|-----------|---------------------|
| Liste illisible | Le bloc ne s'affiche pas, la carte reste intacte |
| Geste refusé (409 déjà tranchée) | Message de l'API en snackbar, liste relue |
| Confirmation d'approbation annulée | Aucun appel |
| Sortie illisible | « La sortie n'a pas pu être lue. » |

## Critères d'acceptation
- [ ] Aucun bloc sans commande ; les commandes à approuver en tête avec leur compte.
- [ ] Approuver passe par la confirmation ; Refuser / Annuler appellent leur route et relisent la liste.
- [ ] La sortie s'affiche à la demande.
- [ ] `postes:executer` figure dans `MCP_SCOPES`.
- [ ] Charte : variables `--cg-*`, JetBrains Mono pour la commande, espacements multiples de 4 px, MatDialog/MatSnackBar.

## Plan de test
- `host-commands.component.spec.ts` : vide ⇒ rien ; ordre et compte ; approuver (confirmé / annulé) ; refuser ;
  annuler ; sortie à la demande ; actualiser.
- Non-régression : specs `postes/*` et `mcp-connections`.

## Impact
- `HostCommandsService`, `HostCommandsComponent` (nouveaux) ; `postes.component.html/.ts` (bloc ajouté) ;
  `mcp-connections.models.ts` (`MCP_SCOPES`).
- Préoccupation transversale **Navigation / routing** : aucune route ajoutée ni garde modifiée (lien `/postes`
  existant, rendu par l'outil MCP). Composants touchés : `PostesComponent` seulement.
- Aucune table ni endpoint (ceux de SF-284-02).

## Hors scope
- Déposer une commande depuis l'écran (origine `ECRAN` prévue, non exposée ici).
