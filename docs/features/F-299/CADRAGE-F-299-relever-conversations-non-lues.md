# Cadrage — F-299 Relever mes conversations Teams non lues en un geste (accessibilité Windows)

## Besoin (PO, 2026-12-14)
F-283 / F-298 lisent la conversation Teams **ouverte** et remontent son historique ; le PO trouve que ça marche très
bien. Il veut, **en un geste depuis le terminal**, relever **toutes ses conversations non lues** : le runner les ouvre
l'une après l'autre par l'accessibilité, relève chacune « depuis la dernière lecture », puis revient sur la
conversation d'origine. Il demande aussi si l'outil pourrait **écrire** une réponse (partie 2 : mesure seulement).

**Interdit** : Chrome en débogage, CDP. Tout passe par UI Automation (UIA). Aucun clic souris, aucune frappe.

Point de départ : la note « mesure parcours des conversations » du cadrage F-298 (liste = `Tree` « Teams », chaque
conversation un `TreeItem` dont le nom porte le type et le non-lu ; `SelectionItemPattern.Select()` bascule en 0,5 s,
vérifiable par le titre de la fenêtre ; Teams passe au premier plan ; ouvrir une non lue la marque lue).

## Mesures réelles (poste EDENRED, Teams 2.x, 14/12)

### Liste (lecture seule, aucune sélection)
| Mesure | Valeur |
|---|---|
| Panneau | `Tree` « Teams » (`fui-Tree`), trouvé en 0,19 s ; 69 `TreeItem` relevés en 0,43 s (2,2 s avec le démarrage de PowerShell) |
| Sections (profondeur 0) | « Vues rapides » (Mentions, Discussions suivies…, **pas** des conversations), « Favoris », « Conversations », « Teams et canaux » |
| Conversation | profondeur 2, `AutomationId` `menur4m…` ; nom = `[Message non lu ]Conversation instantanée|de groupe|de la réunion <titre> [présence] [Mention arobase du personnel|Tout le monde à la mention|A épinglé des messages]` |
| Non lues ce jour-là | **5 conversations** (2 de groupe, 3 de réunion) + **13 canaux** « Non lu(e)s » + « Voir plus 1 Conversation avec badge » (une non lue masquée derrière « Voir plus ») |
| Canal | profondeur 4 : `Teams et canaux <équipe> [Non lu(e)s] [Privé] Canal <nom>` ; l'équipe elle-même (profondeur 2) porte aussi « Non lu(e)s » |
| Hors écran | 13 conversations à l'écran, les autres exposées avec `IsOffscreen=True` |

### Parcours (calibrage sur 2 conversations **déjà lues**, pour ne rien marquer lu chez le PO)
Un processus PowerShell par étape, comme le runner : liste → sélection → historique (plafond 20, plancher 7 j) → … → retour.
| Étape | Valeur |
|---|---|
| Sélection d'une conversation **à l'écran** (groupe « CALUGARU Adrian, +6 ») | titre changé **et** liste des messages changée en 2,5 s (4,1 s avec PowerShell) ; titre de fenêtre « CALUGARU Adrian, ERRAJI othmane, IONESCU Doru +4 » : vérifié par le début du titre avant la virgule |
| Sélection d'une conversation **hors écran** (IORDACHE Cosmin, `IsOffscreen=True`) | **fonctionne** : 2,2 s (3,6 s), titre vérifié |
| Historique par conversation (script F-298 inchangé, plafond 20) | 22 messages sans défilement (3,7 s) ; 9 messages en 2 pas, début atteint (5,5 s) |
| Retour à l'origine (sélection par `AutomationId`) | 4,1 s, **titre identique à l'avant** |
| **Total 2 conversations** | **23,5 s** ⇒ ≈ 6 s fixes + ≈ 9 s par conversation ; 15 conversations ≈ 140 s |

### Écriture (partie 2 — mesure seule, **rien envoyé**) — conversation avec soi-même (« (Vous) »)
| # | Point | Résultat | Verdict |
|---|---|---|---|
| 1 | Ouvrir la note à soi par `Select()` | titre « Conversation \| TOUNGA Franck (Consulting For Edenred) (Vous) » en 0,5-0,6 s | **PASS** |
| 2 | Repérer la zone de saisie | `Edit` « Taper un message », `AutomationId` `new-message-<uuid>`, classe `fui-Primitive`, motifs **Value** (`IsReadOnly=False`), **Text**, ScrollItem ; vide, la valeur rendue est le texte indicatif « Taper un message » | **PASS** |
| 3 | Déposer « test brouillon - ne pas envoyer » par `ValuePattern.SetValue` | aucune exception, **mais rien n'apparaît** : valeur et texte restent « Taper un message » (l'éditeur riche de Teams ignore la valeur posée par l'accessibilité). Effet : **le focus clavier passe dans la zone de saisie** ; premier plan déjà à Teams (la sélection l'y avait mis) | **FAIL** |
| 4 | Effacer et vérifier | rien à effacer ; zone vide ; **13 messages avant et après, dernier identifiant inchangé (1796924625129) : rien n'est parti** | **PASS** |
| 5 | Repérer le bouton Envoyer sans l'actionner | `Button` « Envoyer », motifs **Invoke**, ScrollItem ; `IsEnabled=True` même zone vide (l'état du bouton ne prouve pas qu'un texte est pris en compte) ; **non actionné** | **PASS** |
| 6 | Revenir à l'origine | titre identique à l'avant, 0,41 s | **PASS** |

**Verdict écriture : on ne sait pas, aujourd'hui, déposer un texte dans Teams par UIA.** Le seul motif d'écriture
(`ValuePattern.SetValue`) est accepté sans effet. Le bouton Envoyer, lui, serait actionnable (`Invoke`). Les seules
voies restantes ne sont plus de l'accessibilité pure : **coller** (presse-papiers + Ctrl+V par `SendInput`) ou
**taper** (`SendInput` caractère par caractère) dans la zone, qui a le focus après `SetValue` — gestes clavier simulés,
Teams au premier plan, risque de taper ailleurs si l'utilisateur bouge. À mesurer avant toute promesse.

### Deux modèles pour une future feature (décision PO, rien n'est codé)
- **(a) Brouillon déposé, Franck relit et appuie lui-même sur Envoyer.** L'outil ouvre la conversation, dépose le texte
  dans la zone de saisie (par collage simulé, puisque `SetValue` échoue), et s'arrête. Rien ne part sans le geste de
  Franck dans Teams. Risques : collage dans la mauvaise zone si le focus bouge pendant le geste (à verrouiller : vérifier
  le titre de la fenêtre et l'élément focalisé juste avant de coller), presse-papiers de l'utilisateur écrasé (à
  sauvegarder et restaurer). Le plus sûr : l'erreur la pire est un brouillon au mauvais endroit, jamais un envoi.
- **(b) Envoi après confirmation explicite dans l'application.** Même dépôt, puis l'application montre « Envoyer à
  *X* : *texte* ? » ; sur confirmation, le runner vérifie que la zone contient exactement le texte et que la fenêtre est
  sur la bonne conversation, puis actionne Envoyer (`Invoke`). Plus fluide (Jarvis, mobile), mais un message part au
  nom de Franck depuis l'outil : exige une trace (journal du poste), une vérification du texte relu dans la zone avant
  `Invoke`, et une porte par conversation. Erreur la pire : un message envoyé à la mauvaise personne.
- Recommandation : commencer par (a), mesurer le collage simulé sur la note à soi, puis ouvrir (b) si l'usage le demande.

## Décisions
- **D1 — Le PO lance le geste : le premier plan volé est acceptable, et annoncé avant.** La liste des non lues est lue
  d'abord (lecture seule, rien ne bouge) ; l'écran montre les conversations trouvées et « Teams va passer au premier plan
  pendant ~N s puis reviendra sur « X » ». Le relevé ne part que sur le bouton « Relever ». N = 6 + 9 × nombre (mesuré).
- **D2 — Le passage en « lu » est accepté** : le PO lit ces messages via l'outil ; l'écran le dit avant (« elles seront
  marquées lues dans Teams »).
- **D3 — Les conversations sans non-lu ne sont jamais ouvertes.** Non lue = nom commençant par « Message non lu » ou
  portant une mention (« Mention arobase », « à la mention »). Section « Vues rapides » ignorée.
- **D4 — Canaux hors périmètre, comptés.** La lecture F-283/F-298 vise la liste `chat-pane-list` des conversations ; les
  canaux (publications et réponses) n'ont pas été mesurés : ils sont comptés et nommés (« 13 canaux non lus non
  relevés »), jamais ouverts. Idem pour les non lues masquées derrière « Voir plus » (déplier serait un geste de plus).
- **D5 — Plafonds** : 15 conversations (les plus récentes, ordre de la liste) ; par conversation, portée « depuis la
  dernière lecture » de F-298 avec plafond **20 messages**, plancher **7 jours appliqué toujours** (les identifiants
  connus du sujet peuvent ne pas exister dans cette conversation) et 20 s de défilement ; **budget total 170 s** (aucune
  conversation n'est commencée s'il reste moins de 12 s ; les suivantes sont nommées « non relevées, budget atteint »).
- **D6 — Vérifier chaque bascule** par le titre de la fenêtre (le titre court de F-283 contenu dans le nom de l'élément,
  ou son début avant la virgule pour les groupes sans nom) **et** par la liste des messages, qui doit avoir changé ;
  sinon la conversation est nommée en échec et on passe à la suivante.
- **D7 — Retour garanti** : l'origine est identifiée **avant** toute sélection (élément dont le nom contient le titre de
  la fenêtre) — introuvable ⇒ refus net, rien ne bouge ; le retour (par `AutomationId`, à défaut par libellé) est fait
  dans un `finally` côté runner et vérifié par le titre exact ; un échec du retour est dit en avertissement.
- **D8 — Une seule exécution à la fois** : verrou du runner (sans attente) et garde de la gateway par poste.
- **D9 — Résultat** : une seule collecte (aperçu F-285) regroupée par conversation (titre, type, nombre, période),
  messages marqués de leur conversation ; à l'envoi, la mémoire « déjà envoyé » est tenue **par conversation**. Pas de
  capture d'écran (elle montrerait la conversation d'origine).
- **D10 — Ancien runner** : sans la capacité `teams-uia-unread`, l'entrée du menu répond « Mettez à jour le runner de ce
  poste pour relever les conversations non lues ». Rien d'autre ne change.

## Découpage
| SF | Contenu | Estimation |
|---|---|---|
| SF-299-01 | Runner : liste + sélection (2 scripts), orchestration (plafonds, budget, vérifications, retour), capacité ; gateway : liste, relevé regroupé, mémoire par conversation | 2 j |
| SF-299-02 | Écran : entrée « Toutes mes conversations non lues » du menu ▾, annonce avant, progression, résultat regroupé + aperçu replié | 1 j |
