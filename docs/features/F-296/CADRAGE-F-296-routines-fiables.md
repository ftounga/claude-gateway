# Cadrage F-296 — Une routine lancée d'un clic rend un état exhaustif et contrôlé

Besoin `7de62257` (BUG, 10/12/2026), doublon `c155e18c`. Audit :
`docs/audits/AUDIT-routines-actions-manquees-2026-12-10.md`. Statut : **Cadrée**, en attente de la décision du PO.

## 1. Attendu (reformulé du besoin)

Une routine (« suivi du jour », « point hebdo », « après comité »…) lancée d'un clic :
- fait toutes les actions à la portée de l'outil ;
- liste toutes les actions qui restent à l'utilisateur, chacune avec son message prêt à envoyer, une retenue datée ou
  une preuve ;
- met chaque sujet à jour ;
- remet visiblement les livrables configurés (page, images).

**Critère vérifiable** : après une routine, la question « reste-t-il quelque chose de mon côté ? » posée dans un sujet
ne fait apparaître aucune action nouvelle.

## 2. Causes traitées (mesurées dans l'audit)

| Cause | Poids | Traitée par |
|---|---|---|
| C1 — réponse réécrite librement, sans contrôle de la sortie | 5/10 | SF-296-06 |
| C2 — sous-boucle `explore` en 403 sur Bedrock depuis le 27/11, lecture par sujet retombée dans le contexte saturé | 4/10 | SF-296-03 (et action d'exploitation immédiate) |
| C3 — le clic n'envoie que la phrase, le skill n'est pas chargé (7 passages sur 12) | 3/10 | SF-296-02 |
| C4 — contexte de départ à ~155 k tokens, écartement des sorties d'outils (garde 3) | amplificateur | SF-296-04, SF-296-05 |
| C5 — liste canonique absente, accès en échec non signalés | 2/10 | SF-296-06 (accès), skill (attentes), SF-296-07 réserve (Teams) |

## 3. Principes

- **Justesse avant coût** (règle absolue du PO). Le coût est chiffré en § 6 et subordonné.
- **Gateway-First, pas de moteur d'IA maison** : la gateway orchestre (chargement, découpage en passages, contrôle).
  Elle ne juge pas le fond. **Le contrôle de complétude est mécanique** : code de sortie, présence de clés, fichiers.
  Aucune seconde IA ne relit la première pour deviner ce qui manque.
- **Préfixe de cache stable** : rien de volatil dans la consigne système. Le skill chargé, les résultats par sujet et
  la liste des KO vont dans le **message** du tour. La liste des outils ne change pas.
- **Générique, pas EDENRED** : le contrat se déclare dans l'en-tête du skill (`sujets:`, `sortie:`), donc tout client
  qui a un skill de routine en profite. Sans en-tête, le comportement reste celui d'aujourd'hui.
- **Isolation** : chaque passage par sujet s'exécute dans un terminal possédé (`requireOwned`, `user_id`).

## 4. Existant réutilisé (vérifié sur `origin/main`)

| Brique | Où | Usage dans F-296 |
|---|---|---|
| `/nom` charge le skill dans la consigne du tour | `AtelierChatService.withInvokedSkill` (F-177-03) | SF-296-02 |
| Déclencheurs lus dans l'en-tête des skills | `SkillTriggers`, `QuickActionService.skillDrafts` (F-275) | SF-296-02, en-têtes `sujets:` et `sortie:` |
| Tour sans écran dans un terminal | `RoutineTurnRunner`, `LiveTurn.openIfIdle` (F-183, F-84) | SF-296-04, SF-296-05 |
| Sous-boucle de lecture `explore` | F-39-14, F-149-03 | SF-296-03 |
| Porte de complétude et relance unique | F-121-05 | SF-296-06 (même mécanique, autre critère) |
| Plafond $ par exécution, INCOMPLET | `AtelierSpendCap` (F-183-03) | SF-296-05 |
| Attentes par sujet | `terminal_actions` (F-175, F-180) | lu par le skill, et compté par SF-296-06 |

## 5. Découpage (chaque SF fait 2 jours au plus)

| SF | Titre | Contenu | Estimation |
|---|---|---|---|
| **SF-296-01** | Le banc du 10/12 | Le critère avant les correctifs. Une **copie figée** des dossiers de sujets du poste (`~/dev`, archive prise par le runner) et un **mode à blanc** du tour : variable d'environnement `ROUTINE_A_BLANC=1` transmise aux commandes, que les scripts du poste respectent déjà (`relances.py` et `clotures.py` sans `--poster` ni `--ecrire`). Les écritures Jira et portail sont refusées par le runner pendant le banc. Une **liste attendue** (les 10 manqués du 10/12, par clé ou par mot repère) et un **score mécanique** : présence de chaque clé dans la section « Ce qui reste à toi » de la réponse. Endpoint admin `POST /api/admin/routines/bench` et un rapport. | 1,5 j |
| **SF-296-02** | Le clic charge le skill | Une action rapide issue d'un skill, et une routine F-183 dont la consigne nomme un skill, partent avec le skill chargé, comme `/nom`. Un message utilisateur **égal** à un déclencheur déclaré par un skill du catalogue le charge aussi (correspondance exacte après normalisation, sans devinette). La trace du tour affiche « skill `suivi-hebdo` chargé, version du JJ/MM HH:MM (empreinte), N caractères ». Un skill tronqué à 20 000 caractères est signalé à l'écran. | 1 j |
| **SF-296-03** | La lecture par sujet ne tombe plus en silence | Sur un refus d'accès au modèle de la sous-boucle (`permission_error`, `not_found`), une relance unique sur le modèle principal, avec un journal WARN. Le témoin `explore_failures` est ajouté à `atelier_turn_measures`. Au démarrage, une vérification que le modèle d'exploration est servi par le canal actif (Anthropic ou Bedrock), avec un log ERROR sinon. Un échec persistant est **dit dans la réponse** (« lecture des sujets dégradée »), au lieu de « poursuis toi-même ». | 1 j |
| **SF-296-04** | Le tour de routine part d'un contexte neuf | Un tour lancé par une action rapide de skill, une routine F-183 ou un sous-passage (SF-296-05) ne rejoue **ni** l'historique **ni** le résumé du fil. Il garde la consigne système (préfixe inchangé), les sources injectées du sujet (`STATE.md`, `PLAN-ACTION.md`) et le skill chargé. Le message et la réponse s'ajoutent au fil comme aujourd'hui. Mesure du contexte de départ (cible : moins de 60 k tokens au lieu de ~155 k). Coupe-circuit `APP_ROUTINE_FRESH_CONTEXT`. | 1,5 j |
| **SF-296-05** | Un sujet, un passage | L'en-tête du skill déclare `sujets:` (liste de sujets du poste). La gateway lance **un tour par sujet**, dans le terminal du sujet, en contexte neuf (SF-296-04), l'un après l'autre. Chaque passage rend un résultat structuré écrit par l'agent via un outil existant (ligne du `STATE.md` du sujet au format du skill) : **fait**, **attend l'utilisateur** (avec message), **attend un tiers**, **sources lues**, **non concluant**. Puis un **tour d'agrégation** dans le terminal de lancement reçoit ces résultats **tels quels** dans son message. Plafond de la routine réparti entre les passages ; un passage coupé est INCOMPLET et nommé. | 2 j |
| **SF-296-06** | Le contrat de sortie, vérifié par la gateway | L'en-tête du skill déclare `sortie:` : une commande de contrôle (code 0 exigé), un fichier d'actions (une ligne par action, catégorie en tête), les pages à publier. En fin de tour, la gateway vérifie **mécaniquement** :<br>(a) le code de sortie du contrôle, lancé par le runner ;<br>(b) chaque ligne `message` du fichier a un bloc ```message``` dans la réponse, et chaque autre ligne y figure par sa clé ;<br>(c) chaque page déclarée a été publiée dans le tour, et son lien ou sa galerie est dans la réponse ;<br>(d) chaque sortie d'outil du tour en 401 ou 403 (code HTTP rendu par le runner) est citée « non concluant » ;<br>(e) aucune attente ouverte du sujet (`terminal_actions`, `qui = MOI`) n'est absente de la réponse.<br>En cas de KO : une relance unique avec la liste des KO (mécanique F-121-05). Si le KO persiste : bandeau **INCOMPLET** avec les KO, et le prochain passage commence par eux. Aucune IA ne juge. | 2 j |
| SF-296-07 *(réserve)* | Les messages envoyés alimentent le journal des contacts | Lecture des messages Teams envoyés (F-283, UIA) pour tenir `contacts-journal.tsv` sans déclaration. **Conditionnelle** : F-283 validée sur le poste EDENRED. | 1,5 j |

**Total hors réserve** : 9 jours. Ordre conseillé : 01 → 03 → 02 → 06 → 04 → 05. Le banc d'abord, puis les deux
correctifs à fort poids et faible coût, puis le contrat, puis le découpage. On remesure au banc après chaque SF.

**Action d'exploitation immédiate, sans livraison** : rétablir l'accès Bedrock au modèle d'exploration (souscription
Marketplace), ou poser `APP_ATELIER_EXPLORE_MODEL` vide (la sous-boucle suit le modèle principal), après vérification
en prod.

## 6. Critères de succès mesurables

1. **Banc du 10/12** (SF-296-01) : un clic sur « suivi du jour », puis un sur « point hebdo », sur la copie figée,
   retrouvent **100 % des 10 manqués** de l'audit (§ 1 du rapport), avec le contrôle de sortie à 0. Mesure de départ
   sur la version actuelle, puis après chaque SF.
2. **En prod, sur les 10 routines suivantes** :
   - skill chargé dans **100 %** des cas (trace) ;
   - `explore_failures` = 0 ;
   - contexte de départ du tour de routine inférieur à 60 k tokens ;
   - **0 action nouvelle** quand on pose « reste-t-il quelque chose de mon côté ? » dans 3 sujets tirés au hasard
     après la routine (mesure manuelle documentée, puis automatique par le banc).
3. **Non-régression** : les tours au clavier (hors routine) gardent leur contexte, leur préfixe de cache et leur coût.
   Mesure : `prefix_divergence_index` et `first_pass_cache_write` inchangés sur 7 jours.

## 7. Coût

- **Aujourd'hui** (10/12, mesuré) :
  - « suivi du jour » 5,41 € ; « point hebdo » 1,78 € ; 2ᵉ passage 4,47 € ;
  - puis environ 18 € de questions et de rattrapage pour retrouver ce qui manquait ;
  - soit environ 30 € pour la journée dans ce fil.
- **Après F-296** (estimation, à confirmer au banc) :
  - 9 passages en contexte neuf : ~40 à 60 k tokens de départ, 6 à 10 itérations chacun, soit ~0,3 à 0,6 M tokens par
    sujet ;
  - plus un tour d'agrégation : ~0,5 à 1 M tokens ;
  - soit **3,5 à 6 M tokens par suivi**, contre 7,4 M aujourd'hui ;
  - mais 10 préfixes de cache écrits au lieu d'un : **4 à 8 € par suivi**, contre 5,4 € plus les reprises.
  - La sous-boucle rétablie sur Sonnet coûte moins cher que sa lecture actuelle sur Opus dans le tour principal.
- **Contrôle mécanique** (SF-296-06) : une commande runner et des lectures de fichiers. Coût modèle nul, sauf la
  relance unique en cas de KO (un tour court).
- **Le coût est subordonné** : si le banc montre qu'un passage par sujet coûte plus, mais seul atteint 100 %, on le
  garde.

## 8. Hors périmètre

- Une seconde IA qui relit et juge la complétude (écartée : elle devine au lieu de prouver).
- Le multi-LLM, la refonte de la compaction (F-117) et le changement du rejeu des tours au clavier.
- Le contenu du skill `suivi-hebdo` : les retouches proposées sont dans l'audit (§ 6) et passent par
  `gouvernance_proposer`.
- Le versionnage complet des skills de poste (historique, fusion) : la mesure du 10/12 ne montre aucune écriture
  perdue. SF-296-02 rend la version chargée visible, et les 5 propositions `PENDING` périmées sont à refuser.

## 9. Préoccupations transversales

- **Contexte tenant** : passages par sujet lancés dans des terminaux du même poste, chacun `requireOwned`.
  Composants : `QuickActionService`, `RoutineTurnRunner`, `LiveTurn`, `AtelierChatService` (rejeu).
- **Plans / limites** : `AtelierSpendCap` réparti entre les passages. Composants : `RoutineTurnRunner`, `/cout`.
- **Auth / Principal**, **navigation** : non touchées.
