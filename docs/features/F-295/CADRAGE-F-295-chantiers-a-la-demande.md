# Cadrage F-295 — Les chantiers à la demande : le travail direct dans le sujet par défaut

Décision PO du 2026-12-09, après mesure en prod. Orientation validée, livraison autonome.

## 1. Le constat mesuré (prod, lecture seule, 09/12)

| Mesure | 4 semaines d'avant | 14 derniers jours |
|---|---|---|
| `OUT_OF_PLAN` (geste hors chantier) | 3 | 20 → 21 |
| `STEP_UPDATED` | 420 (28 j) | 147 (−35 % à rythme égal) |
| `GATE_BLOCKED` (par quinzaine) | 18 | 7 |
| `GUIDED_PROPOSED` | 18 | 6 |
| Messages utilisateur rattachés à un chantier | 79 % (début nov.) | 56 % (semaine du 07/12) |

- 34 chantiers `OPEN` dans `subject_journey_chantiers`, ouverts depuis 24 jours en moyenne, **sans aucun geste
  d'état depuis 16 jours** en moyenne (`updated_at`). Inactifs depuis plus de 7 j : 27 ; 10 j : 20 ; 14 j : 15.
- **Le rattachement passif est réel** : le chantier 1 d'un sujet, sans geste d'état depuis le 10/11, a reçu 159
  messages utilisateur depuis ; un chantier 14 en a reçu 120 depuis le 24/11. Ils n'avancent pas son plan.
- Reprise réelle après un long silence : sur 1 456 intervalles entre deux gestes de travail d'un même sujet
  (étape, plan, diagnostic, hors plan, clôture), **1 seul** dépasse 14 jours, 6 dépassent 10 jours, 8 dépassent 7
  jours, 28 dépassent 3 jours.

## 2. Ce qui déclenchait les propositions (existant vérifié)

| Déclencheur | Où | Effet |
|---|---|---|
| « QUALIFIER : au premier message d'un sujet en Libre, qualifie la demande — question, petit geste, ou CHANTIER (incident, changement d'infra, plusieurs étapes…) » | `JourneyToolCatalog.GUIDE` (consigne système, stable) | toute demande à plusieurs étapes devient candidate à un chantier |
| « Si une demande relève d'un chantier distinct, propose_guided_mode — même en mode guidé » | `JourneyToolCatalog.GUIDE` | un chantier de plus par demande distincte |
| Description de `propose_guided_mode` : « quand la demande est un CHANTIER : incident, changement d'infra, plusieurs étapes ou inconnues » | définition de l'outil | même critère, très large |
| Note du tour : « premier message de ce sujet : qualifie la demande… Chantier → propose_guided_mode » | `JourneyTurnNote.render(…, firstTurn)` | rappel à chaque nouveau sujet |
| Note du tour : « chantier N clos. Si la demande ouvre un chantier distinct, propose_guided_mode » | `JourneyTurnNote.render` | rappel à **chaque tour** d'un sujet dont le dernier chantier est clos |
| Suites : « Une fois le chantier clos, une option peut proposer d'ouvrir un nouveau chantier » | `AtelierChatService.NEXT_STEPS_DOCTRINE` | relance par les suites |
| « EN SOMMEIL … propose de le clore — jamais de clôture en silence » | `JourneyToolCatalog.GUIDE`, `JourneyTurnNote` | aucun chantier ne se ferme seul ⇒ accumulation |
| Arrivée sur un sujet : le chantier au focus s'installe dans le volet de gauche, son fil reçoit les messages | `atelier.component.ts` `onFocusChantierChange` → `arrivalLayout` ; disposition gardée par appareil | **rattachement passif** : tout message tapé « dans le sujet » part dans le fil du chantier |

La cérémonie (diagnostic → plan → validation) suit l'ouverture : en mode guidé, la porte (`JourneyGate`) refuse
toute modification tant qu'aucun chantier n'est en Exécution sur un plan validé. Des chantiers ouverts et
oubliés gardent donc le sujet guidé et forcent le couloir `geste_hors_chantier` : c'est l'explosion du hors plan.

## 3. Décisions

- **D1 — Le travail direct est le mode par défaut.** L'agent fait la demande dans le sujet, avec la même rigueur
  (lire avant de conclure, vérifier ce qu'il a fait, preuve à l'appui : la doctrine de vérification ne change pas).
  Il ne qualifie plus chaque demande, ne propose plus de chantier pour une demande courante, même à plusieurs
  étapes.
- **D2 — Il ne PROPOSE un chantier que pour deux motifs**, à déclarer dans l'appel (`motif`) :
  `LONG` (un travail qui s'étale sur plusieurs jours ou plusieurs sessions) ou `RISQUE` (prod, suppression,
  envoi externe, geste irréversible). **Garde côté gateway** : une proposition sans motif valide est refusée
  (l'agent continue en direct) ; le motif est journalisé dans `GUIDED_PROPOSED`, ce qui rend la règle mesurable.
  « Une consigne se fait ignorer, une porte non » (F-176).
- **D3 — Le PO garde la main** : une demande explicite d'ouvrir un chantier (`user_words`, F-271) ouvre le chantier
  directement, **quel que soit le motif**. Le bouton du menu reste. Rien n'est supprimé du mode guidé.
- **D4 — N = 14 jours** pour la fermeture automatique. Justification : la reprise réelle après 14 jours de
  silence est un cas sur 1 456 ; 7 jours aurait interrompu 8 reprises réelles, 10 jours 6. 14 jours couvre deux
  semaines de congés ou d'attente d'un tiers. Réglable (`app.journey.auto-close.days`), coupe-circuit
  (`app.journey.auto-close.enabled`).
- **D5 — L'activité d'un chantier = un geste sur SON état** (`subject_journey_chantiers.updated_at` : plan,
  étapes, sous-étapes, diagnostic, validation, acteur, mise au focus), jamais un message de son fil (c'est
  précisément le rattachement passif). Un chantier dont l'utilisateur a **reporté** le rappel (`chantier_snoozes`
  encore valide) n'est pas fermé : c'est une demande explicite d'attendre.
- **D6 — Fermer sans rien perdre, rouvrir d'un geste.** La fermeture automatique garde le plan tel quel (y compris
  un amendement non validé), le diagnostic, les étapes et leurs preuves, et note la phase quittée
  (`auto_closed_from`). Événement `CHANTIER_AUTO_CLOSED` (« chantier N · inactif depuis J j · phase P »). Le
  chantier se rouvre dans sa phase d'avant, au focus, par [Rouvrir] dans la liste des chantiers clos ou par écrit
  (outil `rouvrir_chantier`, citation vérifiée comme `cloturer_chantier`) ; événement `CHANTIER_REOPENED`. Seuls
  les chantiers fermés automatiquement se rouvrent ainsi (une clôture de l'utilisateur reste une décision).
- **D7 — Première exécution par le mécanisme lui-même.** Au démarrage de l'application puis chaque nuit (04:20) :
  aucune écriture manuelle en prod. Plusieurs pods : la fermeture est une **mise à jour conditionnelle**
  (`status = 'OPEN' AND updated_at < seuil`), un seul pod la gagne, un seul événement. À la première exécution, les
  chantiers inactifs depuis plus de 14 jours (15 au 09/12) ferment ; les autres fermeront à leur tour s'ils restent
  inactifs.
- **D8 — Plus de rattachement passif.** Un message est rattaché à un chantier s'il y travaille réellement :
  (a) il est écrit dans le fil d'un chantier que l'utilisateur a mis à l'écran ; (b) le tour, écrit dans le fil du
  sujet, a fait avancer le plan d'UN chantier (plan, diagnostic, étape, validation, clôture, réouverture) — le tour
  (message de l'utilisateur, précisions, réponse) est alors rattaché à ce chantier à la fin du tour. À l'arrivée sur un
  sujet, l'écran montre le **fil du sujet**, sauf si l'utilisateur avait lui-même mis un chantier à l'écran
  (disposition gardée) ou si un tour tourne en ce moment dans le fil d'un chantier. Les dispositions gardées avant
  F-295 (posées en partie par l'arrivée automatique) sont oubliées une fois (clé de stockage versionnée). Les
  messages passés ne sont jamais réécrits.
- **D9 — Les garde-fous ne bougent pas.** La porte du mode guidé, `valider_plan`/F-290, `geste_hors_chantier`, les
  confirmations des actions sensibles restent tels quels. Le préfixe système reste stable : les textes changés sont
  des littéraux (une réécriture du cache, une fois).
- **D10 — Mesure J+7** sur l'endpoint admin existant `GET /api/admin/journeys/measure?pivot=AAAA-MM-JJ`, étendu, et
  requêtes documentées (`docs/ops/F-295-mesure-chantiers.md`).

## 4. Découpage (≤ 2 jours chacune)

| SF | Titre | Contenu | Estim. |
|---|---|---|---|
| SF-295-01 | Le chantier à la demande | doctrine stable (D1–D3), `motif` obligatoire hors demande explicite (garde + journal), notes du tour et suites qui relançaient la proposition retirées | 1 j |
| SF-295-02 | Fermeture automatique à 14 jours, réouverture | colonne `auto_closed_from`, fermeture conditionnelle multi-pods, tâche au démarrage + nuit, `rouvrir_chantier` + `POST …/chantiers/{n}/reopen`, doctrine « en sommeil » | 1,5 j |
| SF-295-03 | Rattachement actif (gateway) | un tour du fil du sujet qui fait avancer UN chantier lui est rattaché en fin de tour (D8 b) | 1 j |
| SF-295-04 | Écran : fil du sujet à l'arrivée, [Rouvrir] | arrivée sans placement passif du focus (D8 a), disposition v2, bouton [Rouvrir] des chantiers fermés automatiquement | 1 j |
| SF-295-05 | Mesure J+7 | endpoint admin étendu (propositions par motif, chantiers ouverts/fermés/auto-fermés/rouverts, hors plan, rattachement, erreurs d'outils, reprises, corrections), requêtes documentées | 1 j |

## 5. Hors périmètre

- Supprimer le mode guidé, la porte, les outils du parcours ou le couloir hors chantier (décision PO : on garde).
- Réécrire le `chantier_number` des messages passés.
- Rouvrir un chantier clos par l'utilisateur (clic [Clore] ou écrit).
- Déployer.

## 6. Risques

- Un chantier fermé à J+14 alors qu'il attendait un tiers : sans perte, rouvert d'un clic ou d'une phrase.
- Le premier passage ferme ~15 chantiers d'un coup : les volets de l'écran qui les montraient retombent sur le fil
  du sujet (comportement existant de `prune`), Jarvis et le Cap les voient clos.
- L'agent pourrait marquer `LONG` une demande courante pour contourner la garde : la mesure J+7 le montre
  (propositions par motif), et la doctrine le décrit précisément.
