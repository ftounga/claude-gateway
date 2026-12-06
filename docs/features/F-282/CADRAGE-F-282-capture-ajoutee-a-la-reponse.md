# Cadrage — F-282 — Une capture envoyée pendant l'analyse s'ajoute à la même réponse

## Source
Besoin prod `b61290b9-b5af-48fb-81fd-aff125971983` (PO, 04/12/2026, sujet `secrets-azure-devops`, poste EDENRED).
Le PO colle des captures Teams dans le terminal de l'Atelier. Pendant que l'agent raisonne, de nouveaux messages
arrivent ; il refait une capture et obtient une deuxième analyse complète du même fil (captures de 11:40, 11:45, 11:58,
12:10, 12:16, 12:19 le 04/12).

## Ce qui existe déjà (vérifié dans le code et en prod — ne pas reconstruire)
- **F-84 / SF-84-06, F-121 / SF-121-11, F-195 / SF-195-01** : un envoi pendant un tour est une **précision** (steer) ;
  le modèle la reçoit étiquetée « [Interjection de l'utilisateur — HH:mm] », entre deux appels d'outils, et la doctrine
  `MULTI_SUBJECT_DOCTRINE` dit qu'elle **s'ajoute** au travail en cours. Une précision arrivée pendant la réponse finale
  ouvre un **tour de suite** dans le même tour vivant.
- **F-201** : une capture collée pose `[Image #1]` dans la saisie ; à l'envoi, le marqueur devient
  `[Image #1 = .atelier/entrees/capture-….png]`. Une capture collée **pendant** un tour part donc déjà dans la précision,
  sous forme de chemin, et l'agent la lit (`read_file`) : vérifié en prod le 04/12 à 11:40:53 (trace du tour de 11:42 :
  lecture de `capture-20261204-114042.png`).

## Ce qui manque réellement (constaté en prod le 04/12)
1. **La capture d'une précision n'est jamais rattachée à la précision.** Le chemin « précision » ne transporte que du
   texte : le dépôt (`atelier_deposited_files`) reste **non consommé** et **sans `message_id`**.
   - Le tour **suivant** le consomme par la fenêtre temporelle F-115 et le ressert à l'agent comme « fichier déposé
     depuis le dernier tour » : `capture-20261204-114042.png` (déposée à 11:40:42, lue dans le tour de 11:42) a été
     consommée à 11:45:29 par la question suivante, sans rapport (« Le message pour david c'est david qui ? »).
   - La bulle de la précision ne montre pas l'image (ni à l'envoi, ni au rechargement du fil).
2. **L'écran ne dit pas que l'envoi s'ajoute à l'analyse en cours** : la précision affiche « en attente — lue dès la fin de
   l'outil en cours », sans la capture ni le mot « ajouté ». Le PO ne sait pas que sa capture rejoint la réponse en cours.
3. **Aucune doctrine « suite du même fil »** : rien ne dit à l'agent qu'une capture qui prolonge un fil déjà lu ne doit
   être analysée que sur ses messages nouveaux. Cas 12:16 → 12:19 : la seconde capture (2 min après la réponse, « entre
   temps il a envoyé d'autre message ») a été analysée de bout en bout.
4. **Juste après une réponse**, l'agent ne sait pas qu'une nouvelle capture arrive quelques instants après une réponse
   qui portait déjà sur une capture.

## Décisions (prises par défaut, réversibles)
- **D1 — Rattacher par le marqueur, pas par un nouveau champ.** La précision porte déjà `[Image #N = chemin]` ; le tour
  qui la lit consomme et rattache les dépôts **désignés par ces chemins** (filtre `user_id` + `workspace_id`, non
  consommés). Aucun changement de protocole entre pods (le tour peut tourner sur un pair, F-84) ni de schéma.
- **D0 — Générique (précision du PO, 04/12)** : le complément n'est pas forcément une capture Teams — nouveau message de
  la même personne, mail arrivé entre-temps, texte collé, fichier : tout ce qui « aurait dû être dans la première
  demande ». Rien de ce qui suit n'est propre à Teams ni aux images.
- **D2 — Doctrine stable** ajoutée à `MULTI_SUBJECT_DOCTRINE` (préfixe système, littéral fixe, cache F-134 préservé) :
  un **complément** de ce qui est déjà lu (capture, message, mail, texte collé, fichier), en interjection ou juste après
  la réponse, est une **suite** — n'analyser que ce qui est nouveau, ouvrir par « Suite du fil : ».
- **D3 — Note « juste après »** : tout message envoyé moins de **5 minutes** après une réponse de l'agent (même fil de
  chantier) reçoit une note courte **dans le message** (jamais à la consigne système, jamais persistée), conditionnelle :
  « Message envoyé N s après ta réponse précédente. S'il la complète (…), c'est une suite ; sinon, demande nouvelle. »
  L'agent juge. Jamais sur le fil Jarvis (conversation vocale, prompts sous banc). Fenêtre réglable
  `app.atelier.complement-followup-window-s` (300 ; `0` = désactivé).
- **D4 — Écran** : la précision montre ses pièces jointes dans sa bulle et dit « ajoutée à l'analyse en cours ».
- **Écarté** : fenêtre d'attente systématique après Entrée (retarderait chaque message) ; un bouton « suite » (geste de
  plus, la doctrine + le marqueur suffisent).

## Découpage
| SF | Contenu | Estimation |
|---|---|---|
| SF-282-01 | Backend : la capture d'une précision est consommée et rattachée à la précision ; doctrine « suite du même fil » ; marqueur « juste après une réponse » | 1 j |
| SF-282-02 | Frontend : la bulle de la précision montre sa capture et dit « ajoutée à l'analyse en cours » | 0,5 j |
| SF-282-04 | **Amendement PO du 06/12** : le bouton « ↪ Suite » est finalement retenu — c'est l'utilisateur qui dit la suite ; la note « message N s après ta réponse » (fenêtre 300 s) est supprimée | 1 j |

## Préoccupations transversales
Aucune (ni auth, ni tenant, ni plans/limites, ni routage).

## Hors périmètre
Comparaison d'images côté passerelle (Provider-First : c'est le modèle qui lit les captures) ; changement du statut des
besoins ; déploiement.
