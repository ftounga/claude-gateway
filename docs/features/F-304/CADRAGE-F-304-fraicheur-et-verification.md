# Cadrage F-304 — Fraîcheur et vérification des informations

> Besoin PO du 20/12/2026, validé le jour même. Source : `docs/audits/AUDIT-2026-12-20-erreurs-agent-edenred.md`
> (60 erreurs avérées sur EDENRED du 06/10 au 19/12, environ 5 pour 100 réponses depuis le 30/11).

## 1. Le besoin, dans les mots du PO

« Je dois à chaque fois demander : est-ce que tu es sûr, est-ce qu'il a bien vérifié. » Compromis voulu :
**une information « vivante » de plus d'une heure est revérifiée ; sinon on peut utiliser les fichiers de
statut.** Le PO ne veut plus avoir à demander « tu es sûr ? ».

## 2. Ce que dit la mesure (audit du 20/12)

- 40 % des erreurs sont des **affirmations non vérifiées** (heure prise dans une note, « rotation faite »,
  « port 80 ouvert ») ; 7 % une **note périmée** ; 18 % **ce qui a été envoyé n'est pas suivi**.
- Environ 10 erreurs sur 60 sont **sorties du poste**, dans un message envoyé à un collègue. Ce sont les plus
  chères.
- La doctrine « Vérifier avant de conclure » (F-168) est dans la consigne depuis le 30/09 **sans effet
  mesurable** (39 % → 40 %). **Ajouter des phrases ne suffit plus : il faut un mécanisme.**

## 3. L'existant (vérifié dans le code le 20/12, `origin/main` de527a3a)

| Existant | Ce qu'il fait | Ce qui manque |
|---|---|---|
| `VERIFY_BEFORE_CONCLUDE_DOCTRINE` (F-168, `AtelierChatService`) | Consigne stable : « jamais par une note », « distingue mesuré et supposé » | Rien ne contrôle qu'elle est appliquée |
| Blocs ```` ```message ```` / ```` ```mail ```` (`MessageBlocks`, F-211) | Découpe des messages prêts à partir, même règle que l'écran | Aucune lecture du **contenu** des faits |
| Porte du contrat de sortie (F-296, `OutputContractGate`) | À la fin normale du tour : contrôle mécanique, **une relance**, puis bandeau « INCOMPLET » | Ne regarde que les contrats des skills |
| Trajectoire d'outils (`AtelierToolTrace`, `tool_trace` des messages) | Chaque appel d'outil du tour et son résultat ; persistée sur la réponse | Pas utilisée pour relier un fait à une lecture |
| « Marquer envoyé » (F-211) et « Envoyé détecté » (F-302) | La note du tour dit « Messages marqués envoyés… » / « Envoyés détectés… » | Note en prose, montrée **une seule fois** ; rien n'empêche de reproposer un message déjà parti |
| Fichiers de statut (`STATE.md`, `PLAN-ACTION.md`) dans la consigne du tour (F-171) | Contexte du sujet | `prompt_source_files.observed_at` est la date de **lecture**, pas de **modification** : l'âge réel d'un fait de note n'est pas connu |

**Décision** : réutiliser la mécanique de la porte F-296 (relance unique puis bandeau), la trajectoire d'outils
déjà persistée et les envois F-211/F-302. Aucune table nouvelle. Aucune phrase de plus dans la consigne système.

## 4. Ce qui sera fait

### 4.1 Contrôle des faits avant un message à partir (le remède le plus fort)

À la **fin normale** d'un tour (le modèle rend la main de lui-même), si la réponse contient un bloc
```` ```message ```` ou ```` ```mail ````, la passerelle repère dans chaque bloc les **faits vivants** :

| Nature | Exemples | Reconnu par |
|---|---|---|
| Heure | 14:00, 14h, 14h30 | motif |
| Date | 18/12, 2026-12-18 | motif |
| Nombre | 68 sur 76, 58 tickets, 12 % | motif (≥ 2 chiffres, « N sur M », pourcentage ; hors années, heures, dates, clés) |
| Clé de ticket | NEM-123 | motif `ABC-123` |
| État | terminé, en cours, ouvert, fermé, expiré, pas de date, déployé, résolu… | lexique fermé (FR + équivalents EN) |

Un fait est **relu** si sa valeur apparaît, dans la **fenêtre d'une heure** (le compromis du PO) :
- dans un **résultat d'outil** (non en erreur) du tour, ou d'un tour de ce terminal terminé depuis moins d'une
  heure (`tool_trace` des réponses) ;
- ou dans la **parole de l'utilisateur** pendant cette heure (message du tour, précisions, messages précédents) :
  c'est alors « dit par vous ».

Une heure est aussi reconnue sous sa forme UTC (les API de tickets répondent en UTC).

**Sinon** : la passerelle **relance l'agent une seule fois** : « relis X avant d'écrire ce message, ou retire le
fait ». Si un fait reste sans lecture au second passage, la réponse porte un bandeau **« Non vérifié »** qui le
nomme, et l'encart du message affiche un badge **« Non vérifié : … »**. Un fait relu garde sa **source** et son
**heure de lecture** (point 1 du PO : « chaque fait porte sa date et sa source »), visibles sur l'encart.

**Limites assumées** : la reconnaissance est **littérale**, pas sémantique (un « 68 » présent par hasard dans une
sortie passe pour relu) ; le contrôle ne vise que les messages prêts à partir, pas toute la réponse. Il ne
remplace pas la doctrine F-168 : il la rend vérifiable là où l'erreur coûte le plus.

### 4.2 « ENVOYÉ » comme fait non ambigu, et le doublon signalé

- La note du tour sur les envois (F-211 et F-302) commence par une ligne par message,
  **« ENVOYÉ le 18/12 à 23:44 — « objet » (message, à X) »**, avec la règle : *c'est parti, pas un brouillon ;
  une correction = un nouveau message.* Pas de duplication de la note F-302 : les deux sources gardent leur
  propre section, seule la forme change.
- Le contrôle de 4.1 signale aussi un bloc **presque identique** (même mesure de similarité que F-302, seuil 0,75)
  à un message **déjà ENVOYÉ** dans le terminal depuis 14 jours : « déjà ENVOYÉ le … » dans la relance, puis
  dans le bandeau et sur l'encart.

### 4.3 Fraîcheur des fichiers de statut (point 2 du PO) — couvert par 4.1, le reste en réserve

Pour les messages qui partent, la règle « vivant de plus d'une heure = relu » est appliquée mécaniquement par la
fenêtre d'une heure de 4.1. Pour le reste de la réponse, connaître l'âge réel d'une note demande la date de
modification du fichier sur le poste (un appel au runner) : **réserve SF-304-04**, à lancer seulement si la mesure
après mise en ligne montre des erreurs « note périmée » hors des messages.

## 5. Découpage (chaque SF ≤ 2 j)

| SF | Titre | Charge | Contenu |
|---|---|---|---|
| **SF-304-01** | Contrôle des faits avant un message à partir | 2 j | Détecteur pur, porte en fin de tour (relance unique, bandeau), verdict rangé dans le relevé du tour, coupe-circuit, journal |
| **SF-304-02** | « ENVOYÉ » comme fait, doublon d'un message parti | 1 j | Note du tour reformulée ; doublon détecté par la porte |
| **SF-304-03** | Badge « Non vérifié » et sources sur l'encart | 1 j | Écran : badge, liste des faits et de leurs sources |
| SF-304-04 | (réserve) Âge réel des fichiers de statut | — | Non lancée : voir 4.3 |

## 6. Règles respectées

- **Justesse avant coût** : rien n'est retiré de ce que l'agent lit ou raisonne ; la relance ajoute au plus un
  passage par tour, seulement quand un message contient un fait non relu.
- **Préfixe stable** : la consigne système ne change pas. La note d'envoi et la relance vont dans les messages du
  tour.
- **Gateway-First / Provider Independence** : contrôle déterministe côté passerelle, aucune IA ne juge ; aucun
  appel direct au fournisseur (la relance passe par la boucle existante).
- **Isolation** : toute lecture filtre `user_id` + `workspace_id` (terminal déjà possédé).
- **Coupe-circuit** : `APP_ATELIER_MESSAGE_CHECK_ENABLED=false` rend la porte muette (comportement d'avant).
- Hors du terminal Teams et des tours vocaux (Jarvis), qui n'affichent pas d'encart.

## 7. Mesure après mise en ligne

- Nombre de bandeaux « Non vérifié » et de relances (journal « Contrôle des faits », CloudWatch) par semaine.
- Erreurs reconnues pour 100 réponses sur EDENRED (méthode de l'audit du 20/12), à J+14 : objectif < 3.
- Doublons proposés d'un message déjà parti : objectif 0.
