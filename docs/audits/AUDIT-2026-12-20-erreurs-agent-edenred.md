# Audit des erreurs de l'agent sur le client Edenred (20/12/2026)

> Commande du PO du 18/12/2026 (`app_requests` `a90e1dc9`) : « tu t'es encore trompé, ça devient beaucoup. Pourquoi
> ça arrive ? » Audit en lecture seule : base de prod (`q-prod-ro.sh`), journaux CloudWatch, code `origin/main`.
> Aucune écriture, aucun code modifié. Les collègues du client sont désignés par leur rôle. Poste EDENRED,
> 19 sujets, du 06/10 au 19/12/2026.

## 0. Résumé pour le PO (5 lignes)

1. **Oui, il y a plus d'erreurs.** Sur décembre, on en compte environ 5 pour 100 réponses, contre 2 à 3 en octobre et à la mi-novembre. Le volume de travail a aussi triplé : 326 réponses la semaine du 07/12, contre 100 à 170 avant.
2. **Le type d'erreur est toujours le même.** 4 erreurs sur 10 sont une **affirmation que l'agent n'a pas vérifiée** : une heure prise dans une note, « rotation faite », « jeton expiré », « port 80 ouvert ». 2 sur 10 viennent de ce qu'il **ne sait pas ce que vous avez déjà envoyé ou dit**.
3. **Les consignes ne suffisent plus.** La règle « vérifier avant de conclure » est dans la consigne depuis le 30/09 (F-168). L'audit de septembre (F-119) trouvait déjà 39 % d'affirmations non vérifiées. Aujourd'hui, c'est 40 %. Ajouter des phrases ne change plus rien.
4. **Le canal Bedrock a aggravé les choses, sans les créer.** Du 26/11 au 17/12, le taux d'erreur a presque doublé (5,1 contre 2,7 pour 100). Pendant cette période, aucun raisonnement des tours précédents n'était rejoué. **Le problème continue après le correctif** : les 18 et 19/12, les 40 tours mesurés ont tous perdu une partie de ce raisonnement.
5. **Ce qui coûte le plus, ce sont les erreurs qui sortent du poste.** Environ 10 des 60 erreurs sont parties chez un collègue, dont 7 en décembre : heure de bascule, « pas de date », « port 80 ouvert », chiffre de tickets. Le premier remède est donc un **contrôle automatique avant chaque message à envoyer**, et non une consigne de plus.

## 1. Méthode, et ses limites

- **Repérer les erreurs.** Le plus fiable a été de partir des réponses où l'agent **reconnaît** une erreur : « tu as raison », « je me suis trompé », « c'était faux », « erreur de ma part », etc. Sur les 1 597 réponses depuis le 06/10, 125 contiennent ces mots. Je les ai relues une par une. **60 sont de vraies erreurs de l'agent.** Les autres sont des accords sur une préférence (« plus court ») ou des mentions « non vérifié » honnêtes.
- **Contrôle croisé côté PO.** J'ai aussi cherché les messages où vous contestez : « pourquoi tu », « tu es sûr », « je t'ai dit », « déjà envoyé », « faux », « rebelote »… J'en trouve environ 4 % des messages, sans tendance nette (4,0 % avant le 26/11, 3,4 % sur la période Bedrock, 4,2 % après). Cette recherche par mots-clés fait beaucoup de bruit (longs collages Teams, commandes « vérifie »). Elle sert seulement de garde-fou.
- **Limite principale.** Le chiffre de 60 est un **plancher**. Il ne compte que les erreurs que vous avez relevées **et** que l'agent a reconnues. Une erreur passée inaperçue n'apparaît pas.
- **Rattachement au modèle.** Pour chaque erreur, j'ai repris la réponse fautive (la réponse précédente du même fil) et sa mesure de tour (`atelier_turn_measures`) : fournisseur, modèle, contexte, raisonnement écarté. C'est une approximation : quelques erreurs datent de plus loin (« ce matin… »).

## 2. Chiffres

### 2.1 Tendance (mesuré)

| Semaine (lundi) | Réponses de l'agent | Erreurs reconnues | Pour 100 réponses |
|---|---:|---:|---:|
| 05/10 | 107 | 4 | 3,7 |
| 12/10 | 62 | 2 | 3,2 |
| 19/10 | 124 | 3 | 2,4 |
| 26/10 | 62 | 0 | 0 |
| 02/11 | 173 | 11 | 6,4 (début de secrets-azure-devops) |
| 09/11 | 121 | 2 | 1,7 |
| 16/11 | 131 | 1 | 0,8 |
| 23/11 | 180 | 4 | 2,2 |
| 30/11 | 118 | 7 | 5,9 |
| 07/12 | 326 | 16 | 4,9 (crise NemesIIS, journée du 10/12) |
| 14/12 | 193 | 10 | 5,2 |

**« Ça devient beaucoup » est vrai**, pour deux raisons qui s'additionnent :
- **plus de travail** : en décembre, le volume a doublé ou triplé (crise NemesIIS, routines quotidiennes, 14 sujets actifs) ;
- **un taux qui monte** : environ 5 erreurs pour 100 réponses depuis le 30/11, contre 2 à 3 avant (hors pic du 02/11).

### 2.2 Par période et par canal (mesuré)

| Période | Canal et modèle | Réponses | Erreurs | Pour 100 | Raisonnement passé rejoué |
|---|---|---:|---:|---:|---|
| 06/10 → 25/11 | Anthropic, Opus 5.5 | 881 | 24 | 2,7 | Mesuré seulement les 24 et 25/11 : environ la moitié des blocs écartés (`prefix_binding_mismatch`) |
| 26/11 → 17/12 11 h | Bedrock, Opus 5.5 | 668 | 34 | 5,1 (4,4 sans la journée du 10/12) | **Presque rien** : 0 bloc rejoué la plupart des jours |
| 17/12 11 h → 19/12 | Bedrock, Opus 5.5 | 48 | 2 | (trop peu) | **40 tours sur 40 ont perdu une partie du raisonnement** les 18 et 19/12 (708 blocs écartés pour 1 013 envoyés le 18/12, cause `prefix_binding_mismatch` dans 100 % des lignes du journal) |

- **Modèle** : toutes les réponses fautives viennent d'**Opus 5.5**. Aucun repli sur Opus 5 n'apparaît dans `usage_turns` pour EDENRED. Le modèle n'est donc pas en cause.
- **Contexte** : la médiane du contexte maximal par tour est de 167 k tokens avant le 26/11, 169 k pendant Bedrock et 197 k après. Les tours démarrent presque pleins.
- **Refus du filtre cyber** : 24 avant, 12 pendant Bedrock, 1 après, sur environ 1 500 tours. C'est marginal, et aucune des 60 erreurs n'en vient.
- **Nombre de vérifications** : 50 % des réponses fautives ont fait 0 à 2 appels d'outils, contre 42 % de l'ensemble des réponses. L'écart est faible. Le problème n'est donc pas que l'agent travaille peu. **Il ne vérifie pas le fait précis qu'il affirme.**

### 2.3 Par sujet (mesuré)

| Sujet | Erreurs | Pour 100 réponses |
|---|---:|---:|
| reporting-securite (routines, comité) | 15 | 8,0 |
| secrets-azure-devops | 17 | 6,3 |
| nemesiis (crise, décembre) | 7 | 4,1 |
| Terminal du poste | 6 | 3,0 |
| waf | 6 | 1,8 |
| alarm4tech | 4 | 1,6 |
| revue-zelda, validations-infra, chaine-marchand | 5 | — |

Les deux sujets les plus touchés ont deux points communs : **beaucoup d'acteurs** et **beaucoup d'échanges hors de l'application** (Teams, mails, tickets d'autres équipes).

## 3. Les causes, classées (60 erreurs)

| Cause | Nombre | Part | Ce que ça veut dire |
|---|---:|---:|---|
| **Affirmation non vérifiée** | 24 | 40 % | L'agent présente comme un fait une déduction, une note ou un test unique |
| **Ce qui a été envoyé ou dit n'est pas suivi** | 11 | 18 % | Message déjà parti traité comme un brouillon, doublons proposés, sujets ou fils confondus, ce que vous aviez dit ignoré |
| **Source mal lue** | 8 | 13 % | Mauvaise colonne, mauvaise question, consigne mal comprise |
| **Routine et outillage qui laissent passer** | 8 | 13 % | Suivi du jour qui conclut « rien » à tort, script de contacts qui prend un libellé pour un destinataire, règle écrite que rien n'applique (déjà analysé le 10/12) |
| **Note périmée** (STATE.md, note de préparation, fichier local) | 4 | 7 % | La note dit 10:00, le ticket dit 14:00 |
| **Arrêt trop tôt** (délégué à l'humain sans avoir cherché) | 3 | 5 % | « crée les tickets toi-même », alors que le jeton Jira était sur le poste |
| **Initiative non demandée** | 2 | 3 % | Titre du modèle renommé |
| **Raisonnement écarté (Bedrock)** | — | — | Ce n'est pas une cause rattachable à un cas précis. C'est un **amplificateur mesuré** (§ 2.2) : même répartition des causes, mais deux fois plus d'erreurs |
| **Donnée réellement absente** | — | — | Elle est mêlée à la ligne « envoyé ou dit » : la moitié de ces 11 cas portent sur un échange Teams que l'application ne voyait pas |

**Ce qui est mesuré** : les 60 cas, leur classement (fait à la main, à partir de la réponse fautive et de l'aveu de l'agent), les taux, les canaux et le raisonnement écarté.
**Ce qui est supposé** :
- Le lien de cause à effet entre le raisonnement écarté et la hausse des erreurs. La période Bedrock coïncide aussi avec la crise NemesIIS et les routines lourdes.
- L'effacement des résultats d'outils en cours de tour (`clear_tool_uses`, déclenché à partir d'environ 120 k tokens d'après la note d'exploitation, non revérifié). L'agent l'invoque lui-même le 18/12 (« je résume de mémoire »). L'audit du 10/12 l'a mesuré sur les routines. Mais ce n'est pas enregistré tour par tour : le journal n'en garde qu'une trace de débogage.

## 4. Cas typiques (courts)

| Date, sujet | L'erreur | Ce qui a été vérifié, ou pas | Cause |
|---|---|---|---|
| 10/12, nemesiis | Relance envoyée à l'ingénieur réseau pour un « retard » de bascule | L'heure (10:00) venait d'une note de préparation. Le ticket, jamais relu, disait 14:00. Un seul constat (« encore en monitoring ») a « confirmé » l'hypothèse | Note périmée et pas de contre-test. **Sorti du poste** |
| 10/12, nemesiis | Au manager : « l'ingénieur n'a pas donné de date » | Le statut du ticket a été relu, pas ses commentaires. Un commentaire posté 3 min plus tôt disait « installation en cours ». Le manager a appelé le PO | Affirmation non vérifiée. **Sorti du poste** |
| 18/12, nemesiis / reporting | « le port 80 accepte encore les connexions » | Un seul test d'ouverture de port. Sur ce réseau, n'importe quelle adresse répond « ouverte », même une adresse fictive | Test unique sans témoin. **Sorti du poste** |
| 18/12, reporting | Le message du PO, déjà parti, traité comme un brouillon | L'état « Marquer envoyé » de 23:44 était dans le contexte. L'agent a préféré son interprétation de « je peux encore le modifier » | Ce qui a été envoyé n'est pas suivi |
| 15/12, alarm4tech | « 58 tickets sur 66 en Backlog », au lieu de 68 sur 76 | L'agent n'a pas retrouvé d'où venait le chiffre. Le relevé Jira du jour donnait 68 sur 76 | Affirmation non vérifiée. **Sorti du poste** |
| 10/12, secrets-azure-devops | Deux actions à faire par le PO, qui étaient déjà faites | Il a lu Jira, mais pas le dashboard du matin ni le STATE.md, où la relance était notée | Note ou source non relue |
| 10/12 puis 01/12, validations-infra / reporting | « jeton expiré », deux fois | Le seul fait mesuré était un refus 401. En réalité, il manquait des droits | Affirmation non vérifiée, répétée |
| 02/12, secrets-azure-devops | « rotation faite » | Aucune vérification. Deux des trois gestes manquaient | Affirmation non vérifiée |
| 30/11, secrets-azure-devops | « le pipeline fonctionne », écrit dans un ticket | Une étape avait été testée, pas le run complet. Le pipeline a cassé | Affirmation non vérifiée. **Sorti du poste** |
| 02/12, reporting | 4 messages proposés en doublon pour un même chef d'équipe | Les messages Teams déjà envoyés n'étaient pas visibles | Envoyé non suivi, donnée absente |
| 10/11, revue-zelda | « Merci pour votre retour », alors qu'aucun retour n'existait | Tiré d'une phrase du PO, puis recopié dans STATE.md et PLAN-ACTION.md | Affirmation non vérifiée, propagée dans les notes |
| 02/11, secrets-azure-devops | Procédure Monday fondée sur 11 sous-éléments, alors qu'il n'en restait que 6 | Fondée sur `notes/monday-item.md` du 25/10, sans regarder le Monday réel | Note périmée |
| 04/11, alarm4tech | Plan de la vague 2 sur « RH et CSE », au lieu de « RH pour moi, CSE pour un collègue » | Le message du PO avait été mal lu | Source mal lue |
| 04/11, secrets-azure-devops | « crée les deux tickets toi-même » | Le jeton Jira du poste n'avait pas été regardé | Arrêt trop tôt |
| 20/10, chaine-marchand | « j'ai relu la transcription » | C'était faux : relue en entier seulement au tour suivant | Fausse déclaration de vérification |
| 08/12, reporting | « le titre est vide » | Mauvaise colonne comparée | Source mal lue |

## 5. Pourquoi les remèdes passés n'ont pas suffi

- **F-119 (septembre)** : effort de raisonnement, discipline d'investigation, la preuve survit à l'affirmation.
- **F-168 (30/09)** : la consigne « Vérifier avant de conclure » interdit **mot pour mot** les erreurs ci-dessus : « jamais par une note (STATE.md) », « contre-teste ta 1ʳᵉ hypothèse », « distingue mesuré et supposé ».
- **Malgré cela**, 40 % des erreurs restent des affirmations non vérifiées, comme en septembre (39 %). Les consignes sont **lues**, mais rien ne **contrôle** qu'elles sont appliquées. Après chaque erreur, l'agent ajoute lui-même une règle dans une note du poste (`acces.md`, `PLAN-ACTION.md`). C'est le même schéma que les 25 correctifs-phrases relevés par l'audit du 10/12.
- **Ce qui manque est mécanique** :
  1. rien ne relie un fait écrit dans un message à une lecture faite pendant le tour ;
  2. l'agent ne voit pas de façon fiable ce qui est déjà parti ;
  3. il perd une partie de son raisonnement d'un tour à l'autre ;
  4. il travaille avec un contexte presque plein dès le départ.

## 6. Remèdes, classés par effet attendu

Règle « justesse avant coût » : aucun remède ne réduit ce que l'agent lit ou raisonne. Plusieurs ajoutent quelques lectures.

### À créer

1. **Contrôle automatique avant un message à envoyer** (effet attendu : le plus fort sur les erreurs qui sortent du poste, environ 10 sur 60, et sur une bonne part des 40 % non vérifiés).
   - **Ce qu'il fait** : quand la réponse contient un bloc `message` ou `mail`, la passerelle y repère les faits risqués : une heure, un nombre, un état (« fait », « en cours », « pas de date », « expiré »), une clé de ticket. Elle cherche ensuite dans les appels d'outils **du tour** une lecture de la source correspondante : le ticket relu par l'API, le fichier lu.
   - **S'il manque la lecture** : la passerelle relance l'agent, une seule fois, avec la consigne « relis X avant d'écrire ce message ». Si ce n'est toujours pas fait, le bloc s'affiche avec un bandeau « non vérifié : X ».
   - **Pourquoi c'est mécanique** : la passerelle s'appuie sur `tool_trace`. Ce n'est pas une phrase de plus dans la consigne.
2. **Rouvrir la perte de raisonnement entre deux tours** (effet attendu : remettre le taux d'erreur au niveau d'avant le 26/11, au moins).
   - **Ce qui est mesuré** : les 18 et 19/12, après F-276 et SF-277-04, **100 % des tours EDENRED** perdent encore une partie du raisonnement passé (`prefix_binding_mismatch`). Le bilan « le fournisseur n'écarte plus le raisonnement » ne tient donc pas pour ce poste.
   - **Ce qu'il faut faire** : trouver ce qui modifie l'historique déjà envoyé, puis vérifier sur une semaine que `thinking_dropped` revient près de 0.
3. **Une vérification « témoin » pour les tests réseau et d'accès** (effet attendu : plus modeste, mais ces erreurs sont graves).
   - **Ce qu'il fait** : quand l'agent conclut « ouvert », « accessible » ou « expiré » à partir d'un seul test, l'outil de preuve (F-212) lance aussi un test **témoin** sur une cible fictive. Le piège du réseau du poste devient alors visible tout de suite.
4. **Enregistrer, tour par tour, quand des résultats d'outils sont effacés.** Aujourd'hui, ce n'est noté qu'en débogage. C'est de la mesure, pas un changement de comportement. Elle sert à trancher la question laissée ouverte par F-188 (`clear_tool_uses`), preuve à l'appui.

### Existe déjà : activer et vérifier, ne pas refaire

5. **Savoir ce qui est déjà parti** (vise les 18 % « envoyé ou dit non suivi ») :
   - F-211 « Marquer envoyé » : en prod ;
   - F-302 « Envoyé détecté » par la capture Teams : livrée le 14/12 ;
   - F-298 et F-299 : remonter l'historique Teams et relever les conversations non lues. Livrées le 14/12, elles demandent un **runner à jour**.
   - **À faire** : vérifier que le runner du poste EDENRED annonce bien ces capacités. Puis mesurer pendant 2 semaines le nombre de doublons proposés.
   - **À créer en complément** : le 18/12, l'information « envoyé » était dans le contexte et l'agent l'a mal lue. Il faut qu'elle arrive comme un **fait non ambigu** en tête de la note (« Message X : ENVOYÉ le 18/12 à 23:44 »), et non comme un détail.
6. **Routines « suivi du jour »** : les causes et les remèdes sont dans l'audit du 10/12 (besoin `7de62257`, livré) et dans F-301. Rien à ajouter ici. Il reste à mesurer si les manqués ont baissé depuis le 10/12.
7. **Ne plus ajouter de règles écrites** (consigne système ou notes du poste) en réponse à une erreur. Les règles F-119 et F-168 sont déjà là. Le gain viendra des contrôles 1 à 4.

## 7. Les 3 remèdes prioritaires

1. **Contrôle automatique avant chaque message à envoyer** : un fait daté, chiffré ou un état dans un message doit avoir été relu pendant le tour, sinon relance de l'agent ou bandeau « non vérifié ».
2. **Rouvrir la perte de raisonnement entre deux tours** : encore mesurée sur 100 % des tours les 18 et 19/12, malgré les correctifs du 24/11 et du 17/12.
3. **Rendre « déjà envoyé » indiscutable** : activer F-298/F-299/F-302 sur le poste EDENRED (runner à jour), et poser l'état « ENVOYÉ » comme un fait en tête de la note de l'agent.
