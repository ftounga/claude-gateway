# Mini-spec — F-298 / SF-298-01 Remonter l'historique Teams par l'accessibilité (runner + gateway)

## Identifiant
`F-298 / SF-298-01`

## Feature parente
`F-298` — Remonter l'historique de la conversation Teams (accessibilité Windows)

## Statut
`in-progress`

## Date de création
2026-12-14

## Branche Git
`feat/SF-298-01-historique-teams-uia`

---

## Objectif
Le bouton 💬 du sujet remonte la conversation Teams ouverte par UI Automation (défilement de la liste, relevé à
chaque pas, fusion sans doublon) jusqu'au dernier message déjà envoyé à ce sujet ou un plafond, puis remet la vue en
bas — sans Chrome, sans clic, sans écriture.

## Comportement attendu

### Cas nominal
1. `POST /api/workspaces/{id}/teams-uia/collect?scope=last_read|screen|today|last50` (défaut `last_read` ;
   `all=true` reste accepté, F-285).
2. Si le runner du poste annonce `teams-uia-history` et que la portée n'est pas `screen`, la gateway appelle
   `uia_teams_read` avec `{"history":{"scope":…, "knownIds":[…]}}` — `knownIds` = les ≤ 500 identifiants les plus
   récents déjà envoyés à ce sujet (`user_id` + `workspace_id`). Délai d'appel 120 s (au lieu de 35 s).
3. Le runner lance `teams-uia-history.ps1` (paramètres posés en tête du script) :
   - trouve `chat-pane-list` (marche brute, comme F-283) puis le premier ancêtre portant `ScrollPattern` ;
   - relève la fenêtre de départ : pour chaque enfant de la liste qui contient un `message-body-<id>`, son sous-arbre
     (classes réduites aux jetons utiles `fui-*` / `*__reactions`) ;
   - **pas** : `SetScrollPercent(NoScroll, position − 3 × hauteur de vue)` (≈ 15 messages par pas mesurés, chaque
     pas recouvre le précédent) ; le saut direct à 0 % a été écarté après mesure (trou quand Teams a l'historique en
     cache) ; repli sans `ScrollPattern` : `ScrollItemPattern.ScrollIntoView()` sur le plus ancien message chargé ;
   - attend la stabilisation (mêmes identifiants deux relevés légers de suite, 300 ms d'écart, ≤ 3 s) puis relève le
     sous-arbre complet des seuls messages nouveaux ;
   - s'arrête sur la première limite : identifiant connu atteint (`known`), plus ancien chargé ≤ plancher (`floor`),
     plafond de messages (`max`), 30 pas (`steps`), 60 s (`time`), deux pas sans rien de neuf (`top`), aucun
     recouvrement avec le pas précédent (`gap`) ;
   - **`finally`** : `SetScrollPercent(NoScroll, 100)` deux fois (800 ms d'écart) ; rend `restored` = position finale
     ≥ 99 %.
4. Le Java du runner range les fragments par identifiant croissant, reconstruit un arbre synthétique et le passe au
   parseur F-283 (`TeamsUiaTree.structure`, inchangé) ; puis il borne selon la portée : `today` = identifiants ≥
   minuit local du poste ; `last50` = les 50 plus récents ; `last_read` = tout (≤ 100 + le recouvrement).
   Il ajoute `history:{scope, steps, stop, scrolled, restored, durationMs}` à la réponse.
5. La gateway enregistre la collecte comme F-285 : `last_read` sélectionne les nouveaux ; `today` / `last50`
   sélectionnent tout ce qui est ramené. La réponse porte `history` (portée, pas, raison d'arrêt en clair, vue
   remise en bas, premier et dernier horodatage) et le journal du poste « Teams (sujet, historique) ».

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Runner sans `teams-uia-history` | lecture de l'écran (F-283) ; `history.notice` = « Mettez à jour le runner de ce poste pour remonter l'historique » | 200 |
| Liste introuvable (aucune conversation) | `no_conversation`, message F-283 | 409 |
| Ni `ScrollPattern` ni `ScrollItemPattern` | pas de défilement ; écran seul ; `stop = no_scroll` | 200 |
| Exception pendant le défilement | vue remise en bas (`finally`), ce qui a été relevé est rendu, `stop = error` | 200 |
| PowerShell dépasse 100 s | `timeout` « Teams n'a pas répondu à temps » (la vue peut rester remontée : dit dans le message) | 409 |
| `scope` inconnu | 400 « Portée inconnue » | 400 |
| Sujet d'autrui | 404 (inchangé) | 404 |

## Critères d'acceptation
- [ ] Sur le poste EDENRED, `last50` ramène ≥ 50 messages d'une conversation qui en a plus, ordonnés, sans doublon,
      et la vue Teams est revenue en bas (dernier message identique avant/après).
- [ ] `last_read` s'arrête au premier identifiant connu ; sans identifiant connu, au plafond (100) ou au plancher 7 j.
- [ ] `screen` et un ancien runner rendent exactement la lecture F-283 (aucun défilement).
- [ ] Le script ne clique, ne tape, n'écrit rien, ne met pas Teams au premier plan (aucun `SetFocus`, `Invoke`,
      `SendKeys`, `SetForegroundWindow` — vérifié par un test sur la ressource).
- [ ] La vue est remise en bas dans un `finally`, y compris sur exception (test sur la ressource).
- [ ] La trace dit que Teams a défilé, de combien de pas, et pourquoi la lecture s'est arrêtée.
- [ ] Isolation : `knownIds` lus sous `user_id` + `workspace_id`.

## Périmètre

### Hors scope (explicite)
- Écran (menu ▾, progression, aperçu replié) : SF-298-02.
- Raccourci clavier et outil de l'agent : lecture de l'écran inchangée (D7 du cadrage).
- Pièces jointes / images des messages remontés hors écran : la capture reste celle de la fenêtre (image du bas) ;
  `hasImage` est rendu, la capture n'est prise que si un message sélectionné visible a une image (comportement F-285).
- Chrome / CDP : interdit.

## Contraintes de validation
| Champ | Obligatoire | Valeurs | Normalisation |
|---|---|---|---|
| `scope` | Non (défaut `last_read`) | `last_read`, `screen`, `today`, `last50` | minuscules |
| `knownIds` (runner) | Non | ≤ 500, chiffres seulement, ≤ 20 caractères | filtrés côté gateway et runner |
| plafonds | — | `last_read` 100, `today` 200, `last50` 50 ; 30 pas ; 60 s | constantes |

## Technique

### Endpoint(s)
| Méthode | URL | Auth | Rôle minimum |
|---|---|---|---|
| POST | `/api/workspaces/{id}/teams-uia/collect?scope=…` | Oui | accès Atelier |

### Tables impactées
| Table | Opération | Notes |
|---|---|---|
| `teams_uia_sent_messages` | SELECT | ≤ 500 identifiants récents du sujet, filtre `user_id` + `workspace_id` |
| `teams_uia_collections` | INSERT | inchangée (trace `history` rendue, non stockée) |

### Migration Liquibase
- [x] Non applicable

### Runner
- `teams-uia-history.ps1` (nouveau), `TeamsUiaTools` (entrée `history`, capacité `teams-uia-history`, délai 100 s),
  `TeamsUiaHistory` (fusion des fragments, bornes de portée).

## Plan de test

### Tests unitaires
- [ ] `TeamsUiaHistoryTest` — fragments dans le désordre et en double ⇒ messages ordonnés, uniques ; auteur hérité
      dans une suite ; borne `today` / `last50` ; `history` recopié.
- [ ] `TeamsUiaToolsTest` — sans `history` : ancien script, 25 s ; avec : script d'historique, paramètres en tête,
      100 s ; capacité annoncée.
- [ ] `TeamsUiaToolsTest` — ressource : `finally` + `SetScrollPercent(…, 100)` présents ; aucun `SetFocus`, `Invoke`,
      `SendKeys`, `SetForegroundWindow`.
- [ ] `TeamsUiaServiceTest` — entrée d'historique passée seulement si capacité ; délai 120 s ; repli écran + notice.
- [ ] `TeamsUiaCollectServiceTest` — `today`/`last50` sélectionnent tout ; `last_read` les nouveaux ; `knownIds` du
      sujet seulement.

### Tests d'intégration
- [ ] `POST …/collect?scope=last50` → 200, `history` rendu ; `scope=xyz` → 400 ; sujet d'autrui → 404.

### Isolation workspace
- [x] Applicable — `knownIds` d'un autre sujet / compte jamais transmis (test de service).

## Dépendances
- F-283, F-285 : done.

## Notes et décisions
- Mesure réelle avant code : voir le cadrage (21 exposés / 3 visibles ; ScrollPattern présent ; retour en bas prouvé).
- Script final mesuré sur le vrai Teams : 21 → 110 messages en 6 pas, 28 s, sans trou, vue remise en bas, premier plan
  inchangé.
- Transport : le script (≈ 13 Ko) part compressé (gzip + base64) derrière un amorçage `Invoke-Expression`, la ligne
  `-EncodedCommand` étant bornée à 32 767 caractères ; mesuré : 15,7 k caractères avec 1 identifiant connu, < 32 k
  avec 200 (test).
- `knownIds` limité à 200 (au lieu de 500 envisagés) pour la même raison.
- Le défilement est le seul effet visible ; Teams n'est jamais mis au premier plan (UIA n'en a pas besoin : mesuré).
