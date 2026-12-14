# Cadrage — F-298 Remonter l'historique de la conversation Teams (accessibilité Windows)

## Besoin (PO, 2026-12-14)
Le bouton 💬 du terminal (F-283 / F-285) lit la conversation Teams ouverte par l'accessibilité Windows. Il ne lit que
les messages que Teams a chargés autour de l'écran : si 30 messages sont arrivés, il en manque. Le PO veut que l'outil
**remonte l'historique, toujours par l'accessibilité (UI Automation)**.

**Interdit** : Chrome, `--remote-debugging-port`, CDP. Le `BrowserLink` de `runner/.../teams/` ne sert que d'exemple de
logique de défilement (plafond de gestes, attente de stabilisation, arrêt quand plus rien de neuf).

Complément PO (même jour) : menu ▾ accolé au bouton (4 portées), progression visible, aperçu replié avant envoi.

## Mesure réelle (poste EDENRED, Teams 2.x, conversation de groupe « SECOPS-63184 », 14/12)
Scripts PowerShell de lecture lancés par la file de commandes du poste (F-284), sans cliquer ni écrire.

| Mesure | Valeur |
|---|---|
| Liste des messages | `chat-pane-list` (Group), 21 niveaux sous la fenêtre ; seul `ScrollItemPattern` |
| Conteneur défilant | 2ᵉ ancêtre de la liste (`fui-Primitive`) : **`ScrollPattern` disponible**, `VerticallyScrollable=True` |
| Avant défilement | **21 messages exposés** dans l'arbre, dont **3 à l'écran** (`IsOffscreen=False`) ; position 92,5 % |
| `Scroll(NoAmount, LargeDecrement)` | +2 à +8 messages par pas (≈ 4 en moyenne), ≈ 2,5 s par pas (6 pas : 21 → 46) |
| `SetScrollPercent(NoScroll, 0)` (saut en haut) | **+9 à +44 messages par pas** (≈ 20), ≈ 3,5 s par pas (4 pas : 29 → 119) |
| Fenêtre chargée | Teams virtualise : 40 à 50 messages chargés à la fois, les plus récents sont déchargés en remontant ; chaque pas recouvre le précédent (pas de trou observé) |
| Retour en bas | `SetScrollPercent(NoScroll, 100)` : position 100 %, **dernier message identique à l'avant** ; prouvé 2 fois |
| Identifiant | `message-body-<id>` : `<id>` = horodatage d'envoi en ms (epoch) — stable, unique, ordonnable |
| Relire la liste seule | ≈ 0,2 s (350 nœuds), contre ≈ 2 s pour toute la fenêtre |
| Saut en haut quand Teams a déjà chargé l'historique | **trou** : Teams saute au plus ancien en cache et laisse le milieu déchargé (détecté par l'absence de recouvrement) |
| **Script final** : 3 hauteurs de vue par pas (groupe « CALUGARU Adrian… +4 ») | **21 → 110 messages en 6 pas, 28 s**, du 09/12 16:03 au 14/12 11:39, sans trou, arrêt au plafond ; vue remise en bas ; **fenêtre au premier plan inchangée** |
| Portée « 50 derniers » (même groupe) | 91 messages relevés en 1 pas (21 s avant optimisation du relevé), retour en bas |
| Portée « dernière lecture », identifiant connu à l'écran | arrêt immédiat, **aucun défilement** (0,7 s) |
| Conversation courte (tête-à-tête, 4 messages) | pas de `ScrollPattern` (tout tient à l'écran) : arrêt `top` en 1 pas de repli |

Conclusions : (1) **ScrollPattern suffit**, le repli `ScrollItemPattern.ScrollIntoView` (sur le plus ancien message
chargé) reste codé pour un Teams qui ne l'exposerait plus ; (2) le saut en haut rapporte beaucoup mais **laisse un trou**
quand Teams a l'historique en cache : retenu = **remonter de 3 hauteurs de vue par pas** (`SetScrollPercent` relatif),
Teams gardant ≈ 7 écrans chargés autour de la vue, chaque pas recouvre le précédent ; (3) il faut **relever chaque
pas** (Teams décharge le bas) et fusionner par identifiant ; (4) 100 messages ≈ 6 pas ≈ 30 s ; (5) le défilement UIA
ne vole pas le premier plan.

## Décisions
- **D1 — Lecture dans le runner, en un seul appel.** Un script PowerShell dédié (`teams-uia-history.ps1`) trouve la
  liste, défile, relève à chaque pas les messages nouveaux (sous-arbre de la liste seulement), puis **remet la vue en
  bas dans un `finally`**. Le Java du runner fusionne, structure (parseur F-283 inchangé), borne et date.
- **D2 — Arrêt sur la première limite** : un identifiant déjà envoyé à ce sujet (« dernière lecture »), un plancher
  horaire (aujourd'hui), un plafond de messages, 30 pas, 60 s de défilement, le début de la conversation (plus rien de
  neuf deux fois), ou un trou (aucun recouvrement, on s'arrête plutôt que de rendre une suite lacunaire).
- **D3 — « Dernière lecture » = messages déjà envoyés à ce sujet** (mémoire F-283 `teams_uia_sent_messages`). La
  gateway passe les ≤ 500 identifiants les plus récents du sujet ; l'identifiant Teams étant un horodatage unique, la
  correspondance exacte suffit, sans connaître d'avance la conversation ouverte.
- **D4 — Quatre portées** : `last_read` (défaut, plafond 100 messages, plancher 7 jours si rien n'a jamais été
  envoyé), `screen` (sans défilement : la lecture F-283 d'aujourd'hui), `today` (depuis minuit à l'heure du poste,
  plafond 200), `last50` (les 50 derniers). Les deux portées explicites (`today`, `last50`) sélectionnent tout ce
  qu'elles ramènent ; `last_read` ne sélectionne que les nouveaux (règle F-283).
- **D5 — Ancien runner** : sans la capacité `teams-uia-history`, la gateway lit l'écran comme avant et le dit
  (« Mettez à jour le runner pour remonter l'historique »). Rien ne casse.
- **D6 — Effet visible dit** : la collecte rend une trace (« Teams a défilé de N pas puis est revenu en bas ») et le
  journal du poste porte « Teams (sujet, historique) ».
- **D7 — Hors périmètre** : le raccourci clavier et l'outil de l'agent gardent la lecture de l'écran (pas de défilement
  pendant que l'utilisateur tape dans Teams ; à rouvrir sur usage).

## Découpage
| SF | Contenu | Estimation |
|---|---|---|
| SF-298-01 | Runner : historique par UI Automation (script + fusion + capacité) ; gateway : portée, identifiants connus, trace | 1,5 j |
| SF-298-02 | Écran : menu ▾ (4 portées), progression, résumé « N messages, du … au … », aperçu replié | 1,5 j |

## Note — mesure « parcourir les conversations » (14/12, mesure seule, aucun code)
Demandée par le PO pour une éventuelle feature future « relever plusieurs groupes en un geste ». Poste EDENRED.
- **Lire la liste (PASS)** : panneau gauche = `Tree` « Teams » (`fui-Tree`, Selection + Scroll) ; chaque conversation =
  `TreeItem` (SelectionItem, ExpandCollapse, ScrollItem ; pas d'Invoke). Le nom porte tout : type (« Conversation
  instantanée » = personne, « Conversation de groupe », « Conversation de la réunion », « Teams et canaux … Canal »),
  titre, présence, et le non-lu (« Message non lu » en tête, « Non lu(e)s » pour les canaux, « Mention arobase »).
  21 conversations exposées + « Voir plus » (13 à l'écran, le reste exposé hors écran), 30 canaux d'équipe ; 1,3 s.
- **Sélectionner par UIA (PASS avec effet de bord)** : `SelectionItemPattern.Select()` sur une conversation sans
  non-lu : la conversation affichée change (titre de fenêtre vérifié) en **0,5 s**. `IsSelected` reste faux : on vérifie
  par le titre, pas par le motif.
- **Revenir (PASS)** : `Select()` sur la conversation d'origine, retour vérifié par le titre en **0,9 s**.
- **Effets de bord** : **Teams passe au premier plan** (fenêtre au premier plan avant : autre application ; après :
  Teams) — le focus est volé ; aucun passage en « lu » observé sur la conversation visitée (elle n'en avait pas) ;
  ouvrir une conversation **non lue** la marquerait lue (non essayé, volontairement).
- **Faisabilité « relever plusieurs groupes en un geste »** : techniquement faisable (liste lisible, bascule ≈ 0,5 s,
  lecture + historique F-298 par conversation, retour vérifiable). Deux réserves de produit : le premier plan volé
  pendant le geste, et le marquage « lu » des conversations non lues visitées. À cadrer comme une feature distincte.
