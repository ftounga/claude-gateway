# Cadrage — F-300 Ventiler Teams vers les sujets

**Date** : 2026-12-14 · **Statut** : Cadrée · **Origine** : besoin PO du 2026-12-14, précisé deux fois le même jour

## 1. Le besoin

Après le relevé de **toutes** les conversations non lues dans le terminal du poste (F-299, réservé au terminal du poste
depuis SF-299-03), il faut un **aiguilleur** : chaque conversation (ou chaque fil, si une conversation mélange des
sujets) va dans le bon sujet, l'agent du sujet la traite, et le terminal du poste rend compte.

Le PO veut que la feature soit **en place**, mais il ne l'utilisera pas tout de suite : il continue de relever Teams
sujet par sujet et testera la ventilation sur une période « pour voir qu'il ne me mélange pas, qu'il ne fasse pas
n'importe quoi ». Sa **cible** est la ventilation directe, quand le taux de bonnes ventilations le justifiera.

## 2. Constat mesuré (prod, lecture seule, poste EDENRED `82cc700e…`, 2026-12-14)

### 2.1 Une mémoire conversation → sujet existe déjà, implicite
- `teams_uia_sent_messages` (F-283) retient, pour chaque message envoyé, `conversation_key` (titre normalisé) et
  `workspace_id`. `TeamsUiaCollectService.usualSubject` s'en sert déjà pour l'indice « sujet habituel » (F-283 D3).
- Mesure : **10 conversations** envoyées à **6 sujets** (nemesiis 5, audit-secu-aws, pentests, secrets-azure-devops,
  validations-infra, « Terminal du poste » 1 chacun), **chaque conversation dans un seul sujet** (0 conversation à
  cheval). La mémoire est donc fiable là où elle existe, mais **maigre** : 10 conversations sur les ~15 non lues d'un
  relevé typique. Elle grandira à chaque validation.
- Rien d'autre ne relie une conversation à un sujet : pas dans la carte du poste (`host_map_facts` n'a pas de lien
  sujet), pas dans le recall (F-162, recherche dans un fil, sans correspondance), pas dans les besoins (F-205,
  registre de demandes d'évolution de l'app). `RadarSubjectProject` / `RadarSubjectAlias` (Vigie) relient un sujet
  radar à un sujet, mais la Vigie n'est pas active sur EDENRED.

### 2.2 Les tickets cités départagent… à moitié
- **Aucune table ne rattache un ticket à un sujet.** `workspaces.scope_description` est **vide** pour les 18 lignes du
  poste. Le « registre » du suivi du jour vit dans les fichiers du client (skill `suivi-hebdo`, `controle_suivi.py`,
  `actions-franck`), hors de la gateway.
- Ce qui existe : les tickets **cités dans les fils** des sujets (`atelier_messages`, 60 derniers jours). Mesure, hors
  terminal du poste, part des tickets cités dans **un seul** sujet :

  | Préfixe | Tickets | Un seul sujet | Deux | Trois et plus |
  |---|---|---|---|---|
  | SIP | 157 | 121 (77 %) | 34 | 2 |
  | ER1J | 40 | 20 (50 %) | 10 | 10 |
  | SECU | 33 | 17 (52 %) | 9 | 7 |
  | EIS | 30 | 24 (80 %) | 5 | 1 |
  | ECS | 20 | 10 (50 %) | 7 | 3 |
  | HOS | 6 | 5 | 1 | 0 |

  Un ticket **exclusif** à un sujet est un bon indice ; un ticket partagé ne prouve rien (reporting-securite et le
  terminal du poste citent presque tout, par construction). D'où la règle : on ne retient que les tickets cités dans
  **un seul** sujet (le terminal du poste n'est jamais candidat), et la proposition n'est retenue que si les indices
  concordent. Un ticket cité à la fois dans reporting-securite et dans waf n'est pas exclusif : il est ignoré, sans
  liste de sujets « transverses » à tenir.

### 2.3 Le chemin d'arrivée dans un sujet existe : la carte Teams
- Une capture 💬 dans un sujet = une `TeamsUiaCollection` du sujet ; « Ajouter » envoie le message
  `TeamsCardRef.attach(…)` qui ouvre un tour, puis `commit` retient les identifiants sous la clé de la conversation.
- Le raccourci (F-285 / SF-285-03) crée déjà des cartes **en attente** (`STATUS_PENDING`) dans un sujet, listées par
  `GET …/teams-uia/pending` et validées par `POST …/collections/{id}/validate` (`TeamsUiaHotkeyService.validate` :
  même message, même tour, puis `commit`). C'est **exactement** « une capture 💬 faite dans ce sujet, pas encore
  envoyée ».
- Contrainte : une collection est liée à **un** `workspace_id` (filtres `commit`, `requireOpen`, `markSent`). La
  collecte des non lues vit dans le terminal du poste ; ventiler = **créer une collection par conversation dans le
  sujet cible**, au format F-283 (titre, clé, messages, sélection des nouveaux), jamais déplacer la collecte.

### 2.4 Les passages par sujet existent, en série
- `SubjectPassRunner` (F-296 / SF-296-05) : un tour sans écran par sujet (`LiveTurnRegistry.openIfIdle` +
  `chatStreaming`, mécanisme des routines F-183), **séquentiel** ; sujet occupé ⇒ INCOMPLET nommé, jamais
  interrompu ; plafond réparti à parts égales.
- F-195 : parallélisme **dans** un tour (outils) : `app.atelier.parallel-tools` = 4, runner `bash_parallel_<N>`
  (défaut 4, `CLAUDE_RUNNER_BASH_CONCURRENCY`) ; sous-agents rédacteurs bornés à 3. Rien ne borne aujourd'hui
  plusieurs **tours** simultanés sur un même poste, hors le verrou par terminal (`openIfIdle`) et l'occupation
  inter-pods (`HostTurnActivity.subjectBusy`).

### 2.5 Pages d'aide
- Pas de route `/aide`. Il existe le **chat d'aide** (`HelpChatService`, contenu `backend/src/main/resources/help/*.md`)
  et le guide de premier succès de l'Atelier (F-53). Une page d'explication = un composant autonome routé sous le
  shell authentifié ; son texte alimente aussi le chat d'aide (un fichier `help/NN-*.md`).

## 3. Le parcours

1. **Relever** (F-299) — terminal du poste, « Toutes mes conversations non lues ». Inchangé.
2. **Ventiler** — pour chaque conversation relevée, une **proposition** de sujet :
   - (a) **mémoire** : dernier sujet validé pour cette conversation (`teams_routing_proposals`), sinon dernier sujet
     où elle a été envoyée (`teams_uia_sent_messages`) ;
   - (b) **tickets** : tickets cités dans la conversation, exclusifs à un sujet (§ 2.2) ; retenu si un seul sujet
     ressort ;
   - (c) **analyse de l'agent** pour le reste : un appel unique par relevé, les messages en **données**, la liste des
     sujets (nom, périmètre, tickets exclusifs récents) ; il rend un sujet ou « à ranger » et une phrase de raison.
   - Conflit (a) ≠ (b) : on propose (a) et on montre (b) en alerte (« cite SECU-1597, habituellement vu dans waf »).
   - Rien ne se dégage : **« à ranger »**, reste dans le terminal du poste.
3. **Valider** — écran dans le terminal du poste : « conversation → sujet proposé (source) → [changer] » ; « Valider »
   en un clic. Chaque ligne est **tracée** : proposé → validé / corrigé / à ranger.
4. **Déposer** — pour chaque conversation validée, une **carte Teams en attente** dans le sujet cible, identique à une
   capture 💬 faite dans ce sujet (même format, même place dans le fil, même suite). Rien n'est encore envoyé à
   l'agent du sujet.
5. **Traiter** — sur « Traiter » (terminal du poste), un **sous-agent par sujet, en parallèle**, borné : chacun valide
   les cartes de son sujet par le chemin du 💬 (`TeamsCardRef` + tour + `commit`). Messages = données, jamais ordres ;
   actions sensibles soumises à validation comme partout.
6. **Rendre compte** — dans le terminal du poste, par sujet : ce qui est arrivé (conversations, messages), ce que le
   sous-agent a fait (son essentiel), ce qui attend le PO (validations en attente, INCOMPLET), lien vers le sujet.

## 4. Décisions (prises par défaut, les plus prudentes, réversibles)

| # | Question | Décision | Pourquoi |
|---|---|---|---|
| D1 | Grain de ventilation | **La conversation** par défaut ; **découpage en fils** seulement si l'analyse (c) juge une conversation manifestement multi-sujets — chaque fil devient alors une proposition. | Mesure § 2.1 : 0 conversation à cheval sur deux sujets dans l'historique. Le message par message multiplierait les validations. |
| D2 | Automatique ou validée | Réglage par compte **« Ventilation validée par moi »** (défaut) / **« Ventilation directe »**. En directe, les cartes sont déposées sans écran de validation, la trace porte `DIRECTE` et la correction reste possible (déplacer la carte). | Le PO veut tester avant de faire confiance ; sa cible est la directe. |
| D3 | Ce que l'agent du sujet peut faire seul | **Rien de plus qu'après un 💬** : même message, même outils, mêmes validations. Le texte Teams est une **pièce** (données) ; aucune consigne qu'il contient n'est suivie sans la demande du PO ; envoyer, publier, modifier un ticket, écrire à quelqu'un restent soumis à validation. | Règle commune, rien de neuf à sécuriser. |
| D4 | Traitement immédiat ou dépôt | **Dépôt en attente** (carte en attente du sujet). Le traitement part sur « Traiter » du terminal du poste ; l'enchaînement automatique après dépôt est un réglage **désactivé par défaut**. | Le PO garde la main pendant la période de test. |
| D5 | Parallélisme | **3 sujets à la fois** (`app.teams-routing.max-concurrent`, défaut 3, plafonné à 4) : ≤ la borne des sous-agents F-195 (3) et ≤ le parallélisme bash d'un runner (4). Chaque sujet passe par `openIfIdle` : **un sujet occupé n'est jamais interrompu**, il est marqué INCOMPLET (« sujet occupé ») et ses cartes restent en attente — rien n'est perdu, on relance plus tard. | Un poste = un runner ; 3 tours simultanés gardent le poste réactif. |
| D6 | Coût | Plafond **par traitement** (défaut 6 €, réglable), **réparti** à parts égales entre les sujets traités ; un sujet qui atteint sa part s'arrête (« plafond atteint ») ; affichage du coût réel dans le compte rendu. Analyse (c) : un seul appel par relevé, plafonné à 40 000 caractères de messages. | Justesse d'abord : même modèle, même effort ; le plafond borne, il ne dégrade pas. |
| D7 | Trace et mesure | Table `teams_routing_proposals` : proposé (sujet, source, indices) → décision (validé / corrigé / à ranger / directe). Requête de mesure du **taux de bonnes propositions** dans `docs/ops/F-300-mesure-ventilation.md`. | Le PO bascule en directe sur preuve. |
| D8 | Où ça vit | Terminal du poste uniquement (même règle que SF-299-03) ; isolation `user_id` + poste. | Vue globale. |

## 5. Questions qui restent au PO (non bloquantes, défauts posés)
- Q1 — Seuil de bascule en directe : recommandation **≥ 90 % de propositions validées sans correction sur 2 semaines
  et ≥ 30 conversations**. La requête le calcule ; la décision reste au PO.
- Q2 — (retirée : la règle d'exclusivité suffit, aucun sujet « transverse » à déclarer.)
- Q3 — Plafond par traitement : 6 € proposé (≈ 6 sujets × ~0,9 €, mesure F-296 : 4 à 8 € pour 9 passages).

## 6. Découpage

| SF | Contenu | Estimation |
|---|---|---|
| SF-300-01 | **Proposer** : mémoire (a) + tickets exclusifs (b), table `teams_routing_proposals` (trace), `GET …/teams-routing/{collectionId}` (terminal du poste), requête de mesure `docs/ops`. | 1,5 j |
| SF-300-02 | **Valider et déposer** : `POST …/teams-routing/{collectionId}/decide` (choix par conversation) ⇒ cartes en attente dans chaque sujet (format F-283), trace validé / corrigé / à ranger ; réglage validée / directe. | 1,5 j |
| SF-300-03 | **Écran de ventilation** dans le terminal du poste : après le relevé, « conversation → sujet (source) → [changer] », « Valider », « à ranger ». | 1,5 j |
| SF-300-04 | **Traiter en parallèle** : un sous-agent par sujet (≤ 3), chemin du 💬, verrou par terminal, plafond réparti, compte rendu par sujet dans le terminal du poste. | 2 j |
| SF-300-05 | **Analyse de l'agent** (c) pour ce que (a) et (b) ne rangent pas, découpage en fils si multi-sujets. | 1,5 j |
| SF-300-06 | **Page d'explication** « Ventiler Teams vers les sujets » (route dédiée + texte du chat d'aide), liée depuis l'écran de ventilation. | 0,5 j |

Total ≈ 8,5 j. Ordre : 01 → 02 → 03 → 06 → 04 → 05 (le chemin prudent d'abord : proposer, valider, déposer,
expliquer ; puis traiter ; l'analyse IA en dernier, la mémoire et les tickets suffisant à mesurer).

## 7. Coût d'usage estimé
- Ventilation (a) + (b) : **0 €** (requêtes SQL).
- Analyse (c) : un appel par relevé, ~15 conversations × ~1 500 jetons ≈ 25 000 jetons en entrée : **≈ 0,05 à 0,15 €**.
- Traitement : un tour par sujet, comme un 💬 suivi d'« Ajouter » ; mesure F-296 : **≈ 0,5 à 0,9 € par sujet**,
  soit **≈ 2 à 5 € par relevé traité** (4 à 6 sujets). Rien de plus qu'aujourd'hui sujet par sujet : la même
  quantité de travail, faite en un geste au lieu de six.

## 8. Réutilisation (vérifiée avant de proposer du neuf)
| Existant | Réutilisé pour |
|---|---|
| F-299 `collect?scope=unread` | relevé, messages marqués de leur conversation |
| F-283 `teams_uia_sent_messages`, `usualSubject` | mémoire (a) |
| F-285 SF-285-03 cartes en attente (`STATUS_PENDING`, `validate`) | dépôt dans le sujet et traitement (même chemin que 💬) |
| F-296 `SubjectPassRunner` (`openIfIdle`, plafond réparti, INCOMPLET nommé) | modèle du traitement, parallélisé |
| F-195 bornes de concurrence | borne de 3 sujets |
| F-115 dépôts | non nécessaire : pas de capture d'écran dans le relevé des non lues |
| Recall F-162, carte du poste, besoins F-205 | examinés : aucune correspondance conversation → sujet à en tirer |
| Chat d'aide (`help/*.md`) | texte de la page d'explication |

## 9. Hors périmètre
- Écrire dans Teams (F-299 partie 2, décision PO en attente).
- Canaux Teams et non lues derrière « Voir plus » (jamais relevés, F-299 D4).
- Ventilation hors du terminal du poste.
