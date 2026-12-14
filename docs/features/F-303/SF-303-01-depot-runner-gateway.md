# Mini-spec : F-303 / SF-303-01 Déposer un brouillon dans Teams (runner + gateway)

## Identifiant
`F-303 / SF-303-01`

## Feature parente
`F-303` : bouton « Déposer dans Teams » (brouillon, jamais envoyé)

## Statut
`in-review`

## Date de création
2026-12-14

## Branche Git
`feat/SF-303-01-depot-teams`

---

## Objectif
Avec un seul appel, ouvrir la conversation Teams du destinataire d'un bloc ```` ```message ```` et y déposer le texte comme
brouillon, avec ses mentions, sans jamais l'envoyer.

## Comportement attendu

### Cas nominal
1. `POST /api/workspaces/{id}/teams-uia/deposit` reçoit `{messageId, blockIndex, aid?, label?}`.
2. La gateway lit le bloc dans la réponse persistée (`ASSISTANT`, sous `(workspace_id, user_id)`). Le bloc doit être de type `MESSAGE` et porter une ligne « À : ».
3. Les noms de « À : » sont découpés sur `,`, `;` et « et ». Le premier nom est le destinataire. Au plus 3 noms sont mentionnés.
4. Le corps est converti en texte brut : `**`, `__`, `*`, `~~` et `` ` `` sont ôtés, `[t](u)` devient « t (u) », les puces `*` deviennent `-`.
5. La gateway appelle l'outil runner `uia_teams_deposit`, avec un délai de 90 s, et ajoute une ligne au journal « Teams (sujet, dépôt d'un brouillon) ».
6. Côté runner, sans `aid` :
   - Le runner liste les conversations (lecture seule) et retient celles dont le libellé contient tous les mots du nom, mots entiers, accents et casse ignorés.
   - S'il trouve un seul tête-à-tête (ou une seule conversation), il l'ouvre.
   - Sinon, il répond `CHOOSE` avec au plus 10 conversations à choisir, sans rien ouvrir.
7. L'ouverture est vérifiée par le titre de la fenêtre. Ensuite, `teams-uia-deposit.ps1` :
   - vérifie que la zone de saisie est vide ;
   - vérifie le premier plan et le focus avant chaque touche ;
   - insère chaque mention avec « @prénom », puis l'option unique de la liste des suggestions ;
   - colle le texte (Ctrl+V) et vérifie qu'il apparaît ;
   - restaure le presse-papiers dans un `finally`.
8. Réponse `DEPOSITED`, avec le message « Déposé dans la conversation « X » : relisez et appuyez sur Entrée dans Teams. ». Chaque mention non résolue ajoute « @Nom non résolue, à ajouter à la main. ».
9. `GET /teams-uia` renvoie aussi `deposit: true` quand le poste est prêt et que son runner annonce la capacité `teams-uia-deposit`.
10. La consigne des blocs message demande désormais « À : Prénom Nom » pour un message Teams.

### Cas d'erreur
| Situation | Comportement |
|-----------|-------------|
| Sujet ou message d'un autre compte, ou d'un autre sujet | 404 |
| Bloc `mail`, ou bloc sans « À : » | 409, message lisible, rien ne part au poste |
| Poste hors ligne ou runner sans la capacité | 409 : « Le poste est hors ligne », ou « Mettez à jour le runner… » |
| Mauvaise conversation à l'écran | `title_mismatch`, rien n'est déposé |
| Brouillon déjà présent | `draft_present`, le brouillon n'est pas touché |
| Focus perdu | `focus_lost`, rien n'est collé |
| Mention non retirable | `mention_cleanup` (« vérifiez la zone de saisie ») |

## Critères d'acceptation
- [ ] Aucune touche Entrée, et aucun bouton n'est actionné hormis une option de la liste des suggestions. Un test garde-fou lit le script, et la frappe C# refuse 0x0D.
- [ ] Un destinataire ambigu ou introuvable renvoie `CHOOSE`, sans aucune sélection ni dépôt.
- [ ] Le choix de l'utilisateur (`aid`, `label`) ouvre exactement cette conversation.
- [ ] Le texte, le destinataire et les mentions viennent de la réponse persistée, jamais de l'écran.
- [ ] Le presse-papiers est restauré dans tous les cas.
- [ ] Isolation : un autre compte reçoit 404.
- [ ] La capacité `teams-uia-deposit` est annoncée, et `deposit` est vrai seulement si le poste est prêt.

## Plan de test minimal
- Unitaires runner (`TeamsUiaDepositTest`) :
  - cas nominal ;
  - ambigu et introuvable ;
  - mots entiers (Paul ≠ Paula) ;
  - choix utilisateur ;
  - titre faux ;
  - texte vide ;
  - garde-fou du script ;
  - outil et capacité.
- Runner : `TeamsUiaToolsTest` et `ToolRouterTest` (capacités).
- Unitaires gateway (`TeamsUiaDepositServiceTest`) :
  - lecture du bloc, texte brut, mentions ;
  - mention non résolue ;
  - `CHOOSE` puis choix ;
  - refus (sans « À : », mail, index, message d'autrui) ;
  - noms.
- Intégration (`TeamsUiaCollectApiIntegrationTest`) : `deposit=false` hors ligne, 409 lisible, 404 pour un autre compte et pour un autre sujet.
- Consigne : `AtelierChatServiceSystemPromptTest` (stabilité au octet près).

## Impacts
- Endpoints : `POST /api/workspaces/{id}/teams-uia/deposit` (nouveau), `GET /teams-uia` (+`deposit`).
- Tables : aucune.
- Runner :
  - outil `uia_teams_deposit` ;
  - capacité `teams-uia-deposit` ;
  - script `teams-uia-deposit.ps1`.

  **Il faut mettre à jour les runners des postes.**
- Consigne système : `MESSAGE_BLOCK_DOCTRINE` (texte stable, sans élément volatil).

## Préoccupations transversales
- Auth / Principal : non (même garde `atelierAccess` que les autres routes Teams).
- Contexte tenant : non (`requireOwned`, puis lecture sous `user_id`).
- Plans / limites : non.
- Navigation : non.

## Hors périmètre
- Envoyer : jamais.
- Le bouton à l'écran : SF-303-02.
- Les blocs `mail` (F-280).
- La création d'une nouvelle conversation.
