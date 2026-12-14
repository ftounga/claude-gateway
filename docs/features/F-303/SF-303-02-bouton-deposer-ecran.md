# Mini-spec — F-303 / SF-303-02 Bouton « Déposer dans Teams » (écran)

## Identifiant
`F-303 / SF-303-02`

## Feature parente
`F-303` — « Déposer dans Teams » (brouillon, jamais envoyé)

## Statut
`in-review`

## Date de création
2026-12-14

## Branche Git
`feat/SF-303-02-bouton-deposer`

---

## Objectif
Sur un encart ```` ```message ```` d'une réponse persistée, un bouton « Déposer dans Teams » à côté de « Copier », visible
seulement si le poste du sujet sait déposer, qui montre le résultat sous l'encart.

## Comportement attendu

### Cas nominal
1. À l'ouverture d'un sujet, `GET /teams-uia` renvoie `deposit`, que l'Atelier passe au terminal (`teamsDeposit`).
2. Le copy-block affiche « Déposer dans Teams » à gauche de « Copier ». Il faut à la fois :
   - `depositable` ;
   - un bloc de type `message` (jamais `mail`) ;
   - hors lecture seule.
3. Au clic, le terminal appelle `POST /teams-uia/deposit` avec `{messageId, blockIndex}`. Pendant l'appel, le bouton passe à « Dépôt… » et devient inactif.
4. Réponse `DEPOSITED` : un encart sous le bloc affiche la phrase du serveur, « Déposé dans la conversation « X » : relisez et appuyez sur Entrée dans Teams. », suivie de « @X non résolue, à ajouter à la main. » pour chaque mention non résolue.
5. Réponse `CHOOSE` : le même encart affiche la phrase et un bouton par conversation candidate. Un clic redépose avec `{aid, label}`.

### Cas d'erreur
| Situation | Comportement |
|-----------|-------------|
| 409 (hors ligne, runner à mettre à jour, Teams fermé, brouillon déjà présent…) | Snackbar avec le message du serveur |
| Aucune candidate | La phrase « Aucune conversation Teams ne correspond… », sans bouton |

## Critères d'acceptation
- [ ] Aucun bouton sans la capacité du poste, sur un mail, ni en lecture seule.
- [ ] La phrase « relisez et appuyez sur Entrée dans Teams » est affichée après un dépôt.
- [ ] La mention non résolue est signalée.
- [ ] Le choix dans la liste redépose dans la conversation choisie (`aid`, `label`).
- [ ] Seuls les jetons de charte existants sont utilisés.

## Plan de test minimal
- `copy-block.component.spec` : visibilité (capacité, mail, lecture seule), émission, état occupé.
- `terminal-teams-deposit.spec` : bouton sur le bloc message seul, corps de la requête, phrase et mention, liste puis choix.
- Non-régression : `terminal-message-sent.spec`, `ng build`.

## Impacts
- Composants : `CopyBlockComponent`, `AtelierTerminalComponent`, `AtelierComponent`, `TeamsUiaService`.
- Endpoints utilisés : `GET /teams-uia` et `POST /teams-uia/deposit` (SF-303-01).

## Préoccupations transversales
Aucune : ni auth, ni tenant, ni limites, ni routing.

## Hors périmètre
- L'envoi, qui reste toujours fait par l'utilisateur dans Teams.
- Le marquage « envoyé », qui relève de F-211 ou de la détection F-302 à la capture suivante.
