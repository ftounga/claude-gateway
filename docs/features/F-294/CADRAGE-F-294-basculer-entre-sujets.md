# Cadrage — F-294 Basculer d'un sujet à l'autre sans quitter le terminal

## Besoin (PO, 09/12)
« Hier j'ai beaucoup travaillé chez Edenred et j'ai galéré : c'est pénible de devoir changer de terminal à chaque
fois. Pouvoir passer à l'autre sujet sans revenir sur la Forge, redéfiler, rechoisir le sujet. Une liste des sujets
récents, peut-être les 3 derniers, pour basculer rapidement. Je te laisse choisir. Ça doit être joli. »

## Usage mesuré en prod (lecture seule, 14 jours, compte le plus actif)
- 08/12 : **10 sujets**, 119 messages, **46 bascules** ; 01/12 : 9 sujets, 32 bascules ; 07/12 : 10 sujets, 26 bascules.
- 269 bascules sur 14 jours. Rang du sujet visé dans la liste « du plus récemment utilisé » (0 = sujet courant) :
  rang 1 (le sujet précédent) **48 %**, rangs 1 à 3 **74 %**, rangs 1 à 5 **86 %**, sujet jamais ouvert 7 %.
  ⇒ Les 3 à 5 derniers sujets couvrent l'essentiel ; le « précédent » seul couvre la moitié.

## Existant (vérifié dans le code)
- `/atelier/A` → `/atelier/B` **réutilise l'écran** (F-179 / SF-179-02 `followRouteWorkspace`) : pas de rechargement.
- **Quitter un sujet ne coupe pas son tour** (F-84, F-198) : l'état d'écran est remis à zéro, le tour continue côté
  serveur, on s'y rebranche au retour (`reattachTurn`). La bascule est donc sans risque.
- Le **fil des tâches** (F-191) montre déjà les tours en cours du MÊME poste et ouvre leur sujet ; il ne connaît ni
  les sujets au repos, ni les autres postes, ni l'ordre d'usage.
- La Forge (F-98) trie les projets par « Récents » d'après l'activité serveur — pas par usage, et hors du terminal.
- Ctrl/⌘+K n'existe que dans le cockpit Jarvis (autre écran) : aucun conflit.
- **Défaut constaté** : le brouillon de saisie est UN signal de l'écran — basculer de A vers B laisse le brouillon
  de A dans la saisie de B (risque d'envoi au mauvais sujet), et le brouillon de A est perdu.

## Solution retenue
1. **Brouillon par sujet** et **mémoire des récents** (ordre d'usage, instant du dernier passage), par compte, sur
   l'appareil — SF-294-01.
2. **Le sélecteur de sujets** : un bouton à côté du fil d'Ariane de l'en-tête et le raccourci **Ctrl/⌘+K** ouvrent
   un panneau de bascule : recherche floue, puis « Récents » (le précédent présélectionné : Ctrl+K puis Entrée = retour
   au sujet d'avant), « Ce poste », « Autres postes ». Chaque ligne dit **Tourne**, **À vous** (autorisation ou
   question), **Nouveau** (activité depuis votre dernier passage) et l'heure de la dernière activité.
   **Alt+1…3** ouvrent directement les 3 sujets récents. Sur téléphone : le même panneau, plein écran, au doigt —
   SF-294-02.

Écarté : une rangée de puces « récents » permanente dans l'en-tête — l'en-tête est déjà au palier `tight` (icônes
seules) sous 1680 px (F-200) ; des puces de plus casseraient les paliers mesurés. Le bouton + panneau ne coûte qu'une
icône. Écarté : des onglets façon navigateur (mêmes raisons, et 10 sujets/jour).

Indicateurs sans nouvelle route serveur : tours du poste via `GET /api/workspaces/{id}/fil` (F-191, déjà interrogé
toutes les 5 s par la bande — lecture partagée), autres postes et dernière activité via
`GET /api/runner-hosts/overview` (F-98) lu à l'ouverture du panneau. Les deux sont déjà filtrés par `user_id`.

## Préoccupation transversale — Navigation / routing
Aucune route ni garde ajoutée ou modifiée. La bascule appelle `router.navigate(['/atelier', id])`, chemin existant
sous `authGuard` (parent du shell) et sous la garde du mode privé F-289 (filtre servlet + `auth_request` nginx,
indépendants des routes Angular). Composants impactés : `AtelierComponent` (`selectWorkspace`,
`followRouteWorkspace`), en-tête du terminal, `ShellComponent` (`isWorkspaceScreen`, inchangé), `TerminalFilComponent`
(même chemin de navigation).

## Découpage
| SF | Objet | Estimation |
|----|-------|-----------|
| SF-294-01 | Brouillon par sujet + mémoire des récents (par compte) | 0,5 j |
| SF-294-02 | Le sélecteur de sujets : bouton d'en-tête, Ctrl/⌘+K, Alt+1…3, indicateurs, tactile | 1,5 j |

## Interactions
- F-292 (renommer / supprimer / fusionner un sujet) : les récents sont toujours filtrés par la liste des sujets
  servie par le serveur ; un sujet supprimé ou fusionné disparaît des récents dès la relecture de la liste.
- F-293 (bandeau des process) : le sélecteur vit dans l'en-tête (une icône), pas dans la zone des bandeaux.
