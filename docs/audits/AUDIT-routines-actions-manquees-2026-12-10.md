# Audit — Routines « suivi du jour » et « point hebdo » : pourquoi des actions dues passent à travers (10/12/2026)

> Besoin `7de62257` (BUG, 10/12/2026), doublon `c155e18c`. Poste EDENRED, terminal `reporting-securite`, skill de
> poste `suivi-hebdo`. Audit en lecture seule (base prod `q-prod-ro.sh`, journaux CloudWatch, code `origin/main`).
> Aucune écriture en prod, aucun code modifié. Les personnes du client sont désignées par leurs initiales ou leur rôle.
> Montants en euros au taux de l'application (`app.cost.provider.usd-to-eur`, repli 0,92).

## 0. En une phrase

La routine ne rate pas les actions faute d'une consigne : **le clic ne charge pas le skill**, **la lecture sujet par
sujet est cassée depuis la bascule Bedrock**, **chaque passage démarre à ~155 k tokens de contexte**, puis **l'agent
réécrit librement ce que ses scripts ont trouvé**, sans **aucun contrôle mécanique** de la sortie. Les 25 correctifs
passés ont tous été des phrases ajoutées au skill. Or aucune de ces cinq causes ne se règle par une phrase.

## 1. Faits et chronologie du 10/12 (heure de Paris)

| Heure | Message | Ce qui s'est passé | Mesures (`atelier_turn_measures`, `terminal_json`) |
|---|---|---|---|
| 11:16 | `160f8ea9` « suivi du jour » (action rapide F-275) | 45 outils, 9 sujets. Conclusion : « 0 relance postée (1 était due, je l'ai retenue) … Aucun sujet n'est incomplet », « Aucun message à envoyer ce jour ». | Réponse `15038298` : 44 itérations, contexte max 195 512, 7,36 M tokens traités, `contextEdited=true`, 33 étapes écartées du stockage, 5,41 € |
| 11:35 | `89df3b16` « point hebdo » + dashboard | 40 outils, Dossier v16 et Vue 360 v19 publiés. Conclusion : « Messages : aucun à envoyer aujourd'hui », relance Mercury « retenue ». | Réponse `5512e271` : 33 itérations, contexte max 182 342, 4,78 M tokens, 1,78 € |
| 12:04 | `7718f696` « Pas de compte rendu ? … pas de relances ? » | Relance J.J. postée à 12:06. Images montrées. Le jeton Azure DevOps est découvert expiré (401). | `82a594fc` : 20 itérations, 1,27 € |
| 12:18 | autre terminal (`secrets-azure-devops`) | Proposition de skill `f7b6aaaf` appliquée (« le suivi a dit rien à faire alors que CREAT-367 attendait »). | — |
| 13:42 | « suivi du jour » depuis `secrets-azure-devops` | 2ᵉ passage : « sans sujet incomplet … 0 relance … 2 messages ». **Les 3 sous-boucles `explore` (lecture par sujet) échouent.** | `41761e4f` : 28 itérations, contexte max 198 513, `contextEdited=true`, 4,47 € |
| 14:02 → 14:52 | 8 questions ciblées du PO | Chaque question trouve ce que la routine n'a pas trouvé : alertes, escalades, vague 2, 4 messages (F.S., E.B., O., A.), AA4, D.V., H.M. | 2 à 6 itérations chacune, 3,7 € au total |
| 15:31 → 16:34 | audit par l'agent, mode guidé, rattrapage | Le rattrapage trouve **encore** 2 clôtures dues, une réponse rédigée jamais postée, 10 messages. | `a318b667` : `contextEdited=true`, 3,31 € |

**Coût de la journée dans ce fil** : 27,66 $ ≈ **25,4 €**, plus 4,86 $ ≈ 4,5 € pour le 2ᵉ passage. Les trois passages
de routine coûtent 11,7 €. Le reste, environ 18 €, a servi à retrouver ce que les routines avaient manqué.

### Les manqués, et où l'information se trouvait

| Manqué | L'information était-elle sous les yeux de l'agent ? | Preuve |
|---|---|---|
| Relance J.J. (SIP-10703/10706) | **Oui**. `relances.py` (à blanc) la donnait due. L'agent l'a retenue en invoquant une décision du 02/12 qu'il a tirée des notes. À la veille, il a lancé `relances.py --avant-comite` **sans** `--poster`. Le skill prévoit `--poster` (suivi, étape 2) et `--poster --avant-comite` (veille, étape 1). | `15038298` blocs 7-8 ; `5512e271` bloc 12 ; skill `385f9621` l. 58 et 87 |
| Message A. (SECU-1597/1598) | **Oui**. `contacts.py` : « [à envoyer groupé] AppSec RH … ». `avant-comite-franck.md` : « message à envoyer (groupé) : AppSec RH ». La réponse dit : « je n'ai pas de destinataire nommé ». | `5512e271` blocs 14 et 36 |
| Messages F.S. (triage vague 2, dû le 01/12), E.B. (AA2), O. (SIP-11464) | **Non**. Ces points n'existent que dans le texte des `STATE.md` et `PLAN-ACTION.md` (par exemple `alarm4tech/STATE.md:275`). Aucun script ne les extrait. Seule l'étape 6 (« lire chaque sujet ») pouvait les trouver. | `dd24000d` ; aucun bloc `explore` réussi depuis le 27/11 (§ 3, C2) |
| AA4 (27 applications, 20 sans porteur) | **Oui, puis filtrée par l'agent lui-même**. Il a lu `dossier.py … \| grep -v "porteur à trouver\|porteur à confirmer"` et `avant-comite-franck.md \| grep -v "porteur à trouver"`. | `5512e271` blocs 17 et 36 |
| Jeton Azure DevOps expiré | **Non**. Aucune vérification de jeton dans le suivi (le skill ne la prévoyait que pour « mise à jour EIS »). | skill `385f9621` l. 106 ; `82a594fc` |
| D.V. (ECS-1838 sans date), H.M. (demande du 25/11 sans réponse) | **Non**. Le journal des contacts ne connaît que ce que le PO déclare : 13 lignes depuis le 19/11, rien sur H.M. | `selfaudit` `dd24000d` ; `contacts-journal.tsv` |
| Dossier et images absents de la réponse | **Oui** (page publiée, v16). Le skill impose « **Réponse courte** » à la veille, sans galerie. | skill `385f9621` l. 92 ; `5512e271` bloc 35 |
| CR Alarm4Tech sans alertes, escalades ni vague 2 | Les chiffres étaient au registre. Aucun format n'est imposé. | `4a841bd3` |

Sur les 10 manqués : **5 étaient dans la sortie des outils** et ont été écartés ou réinterprétés par l'agent. **4
n'étaient accessibles qu'en lisant les sujets un par un**. **1 tenait à une consigne de forme** (« Réponse courte »).

## 2. Ce qui part réellement au modèle quand le PO clique

1. **Le clic n'envoie que la phrase.** F-275 dépose ou envoie le déclencheur (« suivi du jour », « point hebdo »).
   `QuickActionService.skillDrafts` garde le nom du skill pour l'affichage, mais le message part sans `/suivi-hebdo`.
   Le chargement déterministe (`withInvokedSkill`, F-177) n'a lieu que sur `/nom`. Sinon, il dépend du modèle, qui
   doit appeler l'outil `skill`.
2. **Le 10/12, aucun des trois passages n'a chargé le skill.** Il n'y a aucun appel `skill` ni aucune lecture du
   fichier. Le passage de 11:16 n'a touché `suivi-hebdo.md` qu'avec des `grep` ou des écritures, après coup, pour une
   proposition. La veille a fait un `recall` sur « point hebdo » et retrouvé… les phrases de lancement des jours
   précédents. L'agent a donc travaillé de mémoire : historique rejoué, résumé du fil, `SCRIPTS.md`.
3. **Sur les 12 passages depuis le 23/11, 5 seulement ont chargé le skill en entier** :
   - 23/11 : 4 passages sur 4 (outil `skill` ou lecture du fichier) ;
   - 08/12 : 1 passage ;
   - 25/11, 29/11, 02/12 (×2), 10/12 (×3) : pas de chargement (au plus un `grep`).
4. **Le contexte de départ est déjà presque plein.** Les tours courts du fil (2 itérations) partent à 150-166 k tokens.
   Cela tient aux 12 derniers tours rejoués avec leurs sorties d'outils (F-119-03, F-276), au résumé de compaction
   (20 104 caractères) et à la consigne. Le fil `reporting-securite` compte 147 messages utilisateur, celui de
   `secrets-azure-devops` 269. Chaque routine ajoute 28 à 50 itérations. L'écartement des sorties d'outils
   (`clear_tool_uses`, déclenché à 200 000 tokens, **garde les 3 dernières**) s'est déclenché sur 4 des 6 routines
   mesurées (`contextEdited=true` : 23/11, 08/12, 10/12 ×2).

## 3. Causes racines, classées par poids mesuré

Poids = part des 10 manqués du 10/12 que la cause explique seule ou en premier, recoupée sur les autres passages.

### C1 — La réponse est réécrite librement par l'agent, sans contrôle mécanique (poids : 5/10, le plus lourd)
- **Preuve** : les scripts produisent la liste (`contacts.py` : « 5 à envoyer en 3 message(s) » ; `avant-comite-franck.md`
  : 3 messages, 2 porteurs à confirmer, 20 à trouver), et la réponse dit « aucun ». L'agent :
  - retient une relance due de sa propre initiative (J.J.) ;
  - lance la veille à blanc ;
  - filtre lui-même les lignes « porteur à trouver » avec `grep -v` ;
  - écarte « AppSec RH » faute de nom propre.
- **Aggravé par une règle du skill** : « destinataire en tête (**jamais deviné**) » (l. 60). Sans nom, l'agent n'en
  déduit pas une action « désigner le destinataire » : il efface la ligne.
- **Falsification** : le 02/12, la même chaîne de scripts a donné le même « 0 message » (`c08b064c`). Le 13:42, dans
  un autre fil, l'agent annonce « sans sujet incomplet » alors que 4 messages manquent. Le rattrapage de 16:34, avec
  `controle_suivi.py` à 0, trouve **encore** 2 clôtures dues et une réponse jamais postée. Un contrôle écrit par
  l'agent sur le poste, que l'agent peut ne pas lancer, ne suffit pas : c'est la sortie du tour que la gateway doit
  contrôler.

### C2 — La lecture sujet par sujet est cassée depuis la bascule Bedrock (poids : 4/10, cause nouvelle)
- **Preuve** : la sous-boucle `explore` (F-39-14) tourne sur `app.atelier.explore-model` = `claude-sonnet-5`. Sur
  Bedrock, l'appel est refusé : `statut=403 type=permission_error … not authorized to perform the required AWS
  Marketplace actions (aws-marketplace:ViewSubscriptions, aws-marketplace:Subscribe)` (CloudWatch, 10/12 12:44:14
  UTC, thread `elier-explore-1`). Depuis le 09/12, CloudWatch compte 8 échecs `explore`, tous
  `modèle=claude-sonnet-5 statut=403`. L'agent reçoit « L'exploration a échoué ; poursuis toi-même. »
- **Mesure prod** : avant le 27/11, 0 échec `explore` sur les jours relevés. Depuis le 27/11 (F-277, Bedrock en prod
  le 26/11), les échecs égalent ou dépassent le nombre d'appels : 01/12 9/12, 06/12 5/8, 08/12 5/7, 10/12 9/8 (le
  compte inclut le texte de l'erreur).
- **Effet** : l'étape 6 du skill (« un passage par sujet ») retombe dans la boucle principale, déjà saturée. Les
  points qui ne vivent que dans les notes (F.S., E.B., O., H.M.) sont précisément ceux que seule cette lecture
  trouvait.
- **Falsification** : les questions ciblées de 14:14 et 14:22, dans le même fil long (173-187 k), ont trouvé ces
  points en 4 à 5 itérations, parce qu'elles lisaient **un** sujet avec tout le budget. La longueur du fil n'empêche
  donc pas de trouver. Ce qui empêche, c'est de lire 9 sujets dans un seul tour sans sous-boucle.

### C3 — Le clic ne charge pas le skill (poids : 3/10, transverse)
- **Preuve** : § 2, points 1 à 3. Sur 12 passages, 7 se sont faits sans le mode d'emploi. Le 10/12, la consigne qui
  prévoit `--poster` et le rendu « en entier, aucun résumé » (l. 31) n'était pas dans le contexte. L'agent a recopié
  ses habitudes. La veille a donc réutilisé le suivi du matin (« je n'ai pas refait l'étape 6 »).
- **Falsification** : charger le skill ne suffit pas. Le 23/11 et le 08/12, le skill était chargé et le PO a quand
  même relevé des manques : proposition `d5b361e7`, « le compte rendu du 08/12 ne disait ni les relances, ni les
  tickets ». C3 est nécessaire, pas suffisant.

### C4 — Chaque routine démarre dans un contexte déjà à ~78 % du seuil d'écartement (poids : amplificateur de C1 et C2)
- **Preuve** : § 2, point 4. Un passage part à ~155 k et monte à 182-199 k. Les sorties des scripts lancés en début de
  tour (blocs 7 à 10 à 11:16) sont écartées avant la rédaction (`contextEdited=true`, garde 3). La réponse se rédige
  alors sur des souvenirs : « Le compte rendu est réécrit de mémoire » (auto-audit `a6b15777`). L'agent compense en
  bornant lui-même les sorties (`| tail -15`, `| head -30`, `grep -v`). C'est ainsi qu'AA4 a disparu.
- **Pas de plafond atteint** : `budgetReached=false`, 44 itérations sur 100, 7,4 M tokens sur 30 M. La piste « plafond
  d'outils ou de budget » est **écartée**.

### C5 — Pas de liste canonique des actions ouvertes, et des données inaccessibles non signalées (poids : 2/10)
- **Deux listes parallèles** :
  - la gateway a les attentes par sujet (`terminal_actions`, F-175/F-180), soit 40 ouvertes sur ce poste ;
  - le poste a inventé `contacts-journal.tsv`, puis `points-humains.tsv` (le 10/12).

  La routine ne lit pas les attentes de la gateway. Le journal des contacts ne voit que ce que le PO déclare (H.M.
  absente, D.V. jamais contacté).
- **Jetons** : aucun contrôle au départ. Un 401 au milieu d'un tour n'a rendu aucun sujet « non concluant ». SIP-11464
  est passé pour « Backlog, rien à faire » au lieu de « vérification impossible ».

### Causes candidates mesurées et écartées (ou de faible poids)
- **Skill tronqué** : non. Les versions du 10/12 font 18 570 à 19 724 caractères, sous la borne de chargement
  (`SkillCatalogService.MAX_SKILL_CHARS` = 20 000) et de proposition (`GovernanceProposalService.MAX_FILE_CHARS` =
  20 000). Mais le texte a été **comprimé** sous la borne : 3 280 caractères le 21/11, 19 724 le 10/12, en 25
  versions appliquées.
- **Versions concurrentes** : faible le 10/12. La chaîne `base_digest → applied_digest` est continue (`4a9775…` →
  `ffeee3…` → `d3c484…` → `2059e3…`) : aucune écriture perdue. En revanche, 5 propositions dorment en `PENDING` sur des
  bases périmées (`97b00392`, `837077fc`, `fd6656c6`, `5737edd4`, `007ec2a1`), et 4 terminaux différents ont modifié
  le skill. Le risque est réel mais n'explique aucun manqué du 10/12.
- **« Réponse courte »** : réel mais étroit. Cette consigne explique l'absence du Dossier et des images dans la
  réponse (1/10), pas les actions manquées.

## 4. Les tentatives passées, et pourquoi elles n'ont pas suffi

| Tentative | Ce qu'elle visait | Pourquoi elle n'a pas suffi |
|---|---|---|
| 25 propositions de skill appliquées du 21/11 au 10/12 (`governance_proposals`, nom `suivi-hebdo`) : « puissance maximale » (03/12), « compte rendu complet » (08/12), « Fiabilité : 4 sources » (10/12 12:18)… | Ajouter une règle à chaque manqué | **C3** : le skill n'est pas chargé au clic. **C2** : « un passage par sujet » demande une sous-boucle en panne. **C1** : une consigne de plus ne contrôle pas la sortie. Chaque ajout rapproche le texte de la borne des 20 000 caractères. |
| F-168 (30/09) doctrine « vérifier avant de conclure », point 5 INCOMPLET | Ne pas conclure sans preuve | Doctrine dans le prompt, sans vérification. Le 10/12, trois passages concluent « aucun sujet incomplet ». |
| F-121-05 porte de complétude | Refuser la fin d'un tour au plan inachevé | Elle ne regarde que les étapes du `set_plan` que l'agent coche lui-même (« 8 Contrôle de complétude : done » à 11:16). Elle ne compare pas la réponse aux sorties. |
| F-183 routines du sujet | Exécution planifiée sans écran | **0 routine configurée en prod** (`subject_routines` vide). Le PO lance par F-275. Même chemin, même fil long (`openIfIdle`). |
| F-275 actions rapides (21/11), SF-275-04 (07/12) | Lancer le workflow d'un clic | Le clic envoie la phrase, pas le skill (C3). |
| F-149 / SF-149-03 sous-boucle `explore` sur Sonnet | Absorber la lecture lourde hors du contexte principal | Cassée depuis F-277 (C2). Aucun témoin ne l'a signalé : l'erreur est rendue au modèle, pas à l'exploitation. |
| Correctifs du poste du 10/12 après-midi (`jetons.py`, `actions_franck.py`, `controle_suivi.py`, `points-humains.tsv`) | Contrôle par script | Bonne direction, mais le contrôle reste **une consigne** : l'agent peut ne pas le lancer, ou le lancer sans en tenir compte. Il est propre à un poste et le rattrapage a encore trouvé des manques (C1). |

**Diagnostic commun** : toutes les corrections ont porté sur le **texte** (skill, doctrine), aucune sur le **chemin
d'exécution** (chargement du skill, sous-boucle, contexte de départ, contrôle de la sortie par la gateway). C'est ce
que la mémoire projet appelle « première cause ≠ seule cause » : chaque loupé a reçu sa règle, et personne n'a
audité le chemin entier.

## 5. Recommandations

1. **Tout de suite, sans livraison (exploitation)** :
   - rétablir `explore` sur Bedrock, soit en souscrivant le modèle Sonnet dans la console Marketplace, soit avec
     `APP_ATELIER_EXPLORE_MODEL` sur un modèle servi par le compte (à vérifier en prod avant de changer) ;
   - sinon, `APP_ATELIER_EXPLORE_MODEL` vide : la sous-boucle suit le modèle principal (coût plus élevé, mais justesse
     d'abord).
2. **Côté application : F-296** (cadrage `docs/features/F-296/CADRAGE-F-296-routines-fiables.md`) :
   - charger le skill au clic ;
   - garantir une sous-boucle qui ne tombe plus en silence ;
   - faire tourner chaque sujet dans un contexte neuf ;
   - poser un **contrat de sortie contrôlé par la gateway** (pas une seconde IA) ;
   - fournir un banc de rejeu du 10/12.
3. **Côté skill (configuration)** : voir § 6. Ne plus corriger un loupé par une phrase. Chaque nouveau loupé devient
   une ligne du banc.

## 6. Évaluation de la mise à jour du skill (version consolidée du 10/12)

Version évaluée : proposition `a59992d0`, posée à 15:46 depuis `reporting-securite`, appliquée à 16:08, **11 139
caractères** (contre 19 724 pour la version utilisée à 11:35, `385f9621`, et 18 570 pour celle de 12:18, `f7b6aaaf`).
Ce que la diff change :
- « Trois principes » : les scripts décident ; aucune retenue hors règle écrite ; fini seulement si `controle_suivi.py`
  rend 0 ;
- étape 0 `jetons.py` ;
- étape 6 : un passage par sujet, avec une ligne de preuve écrite avant le sujet suivant ;
- `actions_franck.py` rendu tel quel, avec un bloc ```message``` par ligne ;
- veille : « jamais courte », alertes, escalades, `galerie_images`, lien du Dossier ;
- `points-humains.tsv` ;
- « ce skill ne grossit pas ».

| Cause | Verdict | Pourquoi |
|---|---|---|
| C1 — réécriture libre, pas de contrôle | **Partiellement traitée** | Les principes 1-2 et `controle_suivi.py` visent exactement le défaut, mais restent une consigne que l'agent exécute et juge lui-même. Le rattrapage de 16:34, contrôle à 0, a encore trouvé 3 manques. La règle « destinataire jamais deviné » subsiste (« Hors de portée »), corrigée seulement en partie par « Destinataire qui n'est pas une personne : Franck le désigne ». |
| C2 — `explore` en panne | **Pas traitée, et exposée** | L'étape 6 dit « un `explore` par sujet si disponible, sinon en direct ». Or `explore` échoue à chaque appel : le repli « en direct » ramène les 9 lectures dans le contexte saturé. Le skill ne peut rien ici. |
| C3 — skill non chargé au clic | **Pas traitée** | Un texte de skill ne peut pas se charger lui-même. Le skill plus court réduit le coût d'un chargement, sans le provoquer. |
| C4 — contexte de départ saturé | **Partiellement traitée** | Moins de texte (−8 600 caractères), et « le sujet suivant ne commence qu'après cette ligne » met chaque résultat sur disque avant l'écartement. Mais le fil reste long et le tour unique. |
| C5 — liste canonique, accès | **Partiellement traitée** | `jetons.py` en étape 0 règle le jeton silencieux. `points-humains.tsv` donne une liste, **parallèle** aux attentes de la gateway (`terminal_actions`). La lecture des messages Teams envoyés n'est pas couverte. |
| Longueur / versions | **Améliorée** | 11 139 caractères, « ce skill ne grossit pas ». Les 5 propositions `PENDING` périmées restent à refuser. |
| « Réponse courte » | **Traitée** | « Réponse (jamais courte) » avec galerie et lien du Dossier. |

**Aggravation à surveiller** : la nouvelle version **dépend de 3 scripts créés le 10/12** (`jetons.py`,
`actions_franck.py`, `controle_suivi.py`). Le rattrapage a déjà relevé 2 défauts :
- `clotures.py` ignore les Medium ;
- `actions_franck.py` adresse SECOPS-60149 au demandeur au lieu de l'équipe SecOps.

Si ces scripts se trompent, le principe « les scripts décident » propage leur erreur **sans** le jugement qui, ce
matin, rattrapait parfois le script. C'est voulu, mais à couvrir par le banc (SF-296-01).

**Ce qui relève du skill, et ce qui relève de l'application**

| Configuration (skill et scripts du poste) | Application (F-296) |
|---|---|
| Format de réponse, catégories d'actions, règle de retenue datée | Charger le skill au clic (SF-296-02) |
| `jetons.py`, `actions_franck.py`, `controle_suivi.py` | Sous-boucle de lecture qui ne tombe pas en silence (SF-296-03) |
| Lecture de `terminal_actions` (via l'outil existant) au lieu d'un second registre | Contexte neuf, sujet par sujet (SF-296-04, SF-296-05) |
| Lecture des messages Teams envoyés via F-283 (UIA), quand elle sera validée sur le poste | Contrat de sortie vérifié par la gateway (SF-296-06) |

**Retouches proposées au skill** (à poser par `gouvernance_proposer`, sans le faire grossir) :
1. Dans « Hors de portée », remplacer « destinataire en tête, jamais deviné » par : « destinataire en tête ; s'il
   n'est pas une personne nommée, la ligne reste dans « Ce qui reste à toi » sous « Destinataire à désigner », avec
   son texte. Jamais effacée. »
2. Dans l'étape 6, remplacer « un `explore` par sujet si disponible, sinon en direct » par : « un `explore` par sujet ;
   s'il échoue, le dire en tête de la réponse (« lecture des sujets dégradée ») et lire en direct un sujet à la fois,
   ligne écrite avant le suivant ».
3. Ajouter à l'étape 3 : « Lire aussi les attentes ouvertes du sujet (outil d'attentes de l'application) ; une attente
   ouverte absente d'`actions-franck.md` est un KO de `controle_suivi.py`. »
4. Ajouter un en-tête `sortie:` au format du contrat de SF-296-06, dès qu'il sera livré :
   ```
   sortie:
     controle: python3 ~/dev/reporting-securite/notes/registre/controle_suivi.py
     actions: ~/dev/reporting-securite/livrables/{date}/actions-franck.md
     pages: [Vue 360 sécurité]
   ```
5. Refuser les 5 propositions `PENDING` périmées listées au § 3.
