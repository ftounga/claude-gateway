# CADRAGE F-283 — Envoyer la conversation Teams ouverte au sujet actif (accessibilité Windows)

> Demande PO du 2026-12-04. Étude « fluidifier l'envoi des échanges Teams sans la Vigie ».
> Ordre validé par le PO : **(1) essai UI Automation**, puis **(2) raccourci de capture du runner** (repli et complément).
> La Vigie (F-87/88/89/122, Chrome en débogage) reste le **dernier recours**.

## Problème

Le PO transmet les échanges Teams par captures d'écran (Win+Shift+S, basculer, coller, Entrée) plusieurs fois
par heure. Le texte est lu dans une image (liens tronqués, ex. ER1J-588480/588483), et chaque complément
relance une analyse (traité par F-282). La Vigie, qui écoute ce que Teams échange avec ses serveurs, n'a jamais marché en conditions réelles
(lancement, politique du client, format qui change).

## Hypothèse à vérifier (SF-283-01 — essai, ½ jour)

Teams (nouveau client, WebView2) expose aux lecteurs d'écran, via **UI Automation**, le texte affiché :
auteurs, heures, contenu des messages, liens complets. Le runner (déjà sur le poste) pourrait le lire
**à la demande**, sans Chrome en débogage, sans réseau, sans droits Microsoft 365.

### Protocole

1. Poste EDENRED, Teams ouvert sur une conversation connue (messages visibles à l'écran).
2. Lancer `docs/features/F-283/spike/teams-uia-dump.ps1 -Needle "<mot d'un message visible>"` (lecture seule).
3. Relever : nombre de nœuds, durée, `Needle TROUVÉ/ABSENT`, et dans `teams-uia.txt` la forme d'un message
   (type de contrôle, `name`, présence de l'auteur, de l'heure et d'un lien complet).
4. Refaire une fois Teams **minimisé** (lecture sans le mettre au premier plan ?).

### Critères de décision (fixés avant l'essai)

| Verdict | Condition |
|---|---|
| **GO** | Le texte des messages visibles est lisible ; auteur et heure récupérables ; un lien est lisible en entier ; durée < 3 s |
| **GO partiel** | Texte lisible mais auteur/heure absents ou fusionnés → on construit quand même, découpage plus fragile |
| **NO GO** | Needle ABSENT après 2 passages, ou arbre vide/opaque (politique, WebView2 sans accessibilité) → on passe directement à SF-283-03 |

## Découpage prévu (si GO)

- **SF-283-02 — Lecture par le runner** : outil runner `teams_read_open_conversation` (UI Automation, Windows
  uniquement, lecture seule) → liste structurée {auteur, heure, texte, liens}. Annoncé comme capacité du runner
  (`teams-uia`), comme `video` en F-190.
- **SF-283-03 — Raccourci « envoyer au sujet actif »** : raccourci clavier global du runner. Envoie au sujet
  épinglé **uniquement les messages nouveaux** depuis le dernier envoi (dédoublonnage auteur+heure+texte).
  Pendant un tour, l'envoi s'ajoute au tour en cours, via le mécanisme F-282.
  **Repli si NO GO** : le même raccourci envoie une **capture de la fenêtre Teams** (option 2 de l'étude).
- **SF-283-04 — Écran** : réglage du raccourci et choix du sujet cible dans la carte du poste ; témoin
  « Teams lisible : oui/non ».

## Hors périmètre

Surveillance continue (c'est la Vigie), écriture dans Teams, Microsoft Graph (droits de l'administrateur
de l'entreprise), Teams web dans le navigateur, macOS/Linux.

## Risques

- Arbre WebView2 lent ou partiel tant que la zone n'a pas défilé (seuls les messages affichés sont lisibles).
- Antivirus ou politique du poste bloquant PowerShell ou UI Automation (à vérifier dans l'essai).
- Les données lues restent sur le poste jusqu'à l'envoi explicite par le PO (pas de collecte en arrière-plan).

## Résultat de l'essai SF-283-01 — 2026-12-06, poste EDENRED (via F-284, runner WSL → powershell.exe)

**Verdict : GO** (deux points restent à vérifier, voir plus bas).

| Critère | Mesure |
|---|---|
| Arbre lisible | 1 016 nœuds lus en **1,9 s** (nouveau Teams 26304, fenêtre `TeamsWebView`) |
| Texte des messages | Oui : un groupe `message-body-<id>` par message, porteur du texte complet et de la date ; chaque paragraphe est aussi un nœud `Text` |
| Auteur | Oui : groupe `author-<id>` ; messages reçus (`fui-ChatMessage`) et envoyés (`fui-ChatMyMessage`) distingués |
| Heure | Oui : `timestamp-<id>` porte la date complète (« mercredi 2 décembre 2026 10:39. ») |
| Identifiant stable | Oui : le même `<id>` numérique pour le corps, l'auteur et l'heure, donc le dédoublonnage « nouveaux messages seulement » se fait sur cet identifiant |
| Listes à puces, réactions, séparateurs « Dernière lecture » / « Hier » | Lisibles |
| Liste des conversations (non lus, réunions, groupes) | Lisible (`TreeItem`, « Message non lu … ») |
| Images dans un message | **Non** : seulement « image » ; il faut une capture (piste 2) pour le contenu |
| Liens complets | **Pas vérifié** : aucun lien dans la conversation testée (les références ER1J-xxxxxx sont lues en clair dans le texte) |
| Teams réduit | **Pas vérifié** (fenêtre non touchée pour ne pas perturber le PO) |

Nettoyage : le fichier de relevé a été supprimé du poste (`C:\Users\Public\f283-*`) après lecture.

**Suite** : SF-283-02 (lecture par le runner, structurée par identifiant de message) + SF-283-03 (raccourci « envoyer les messages nouveaux au sujet actif »). Les images d'un message sont jointes par une capture de la fenêtre, ce qui fusionne la piste 2 dans la piste 1.

## Découpage validé par le PO (2026-12-06, remplace « Découpage prévu »)

| SF | Contenu | Estimation |
|---|---|---|
| SF-283-02 | Runner : lecture UI Automation de la conversation Teams ouverte (Windows ; runner WSL → `powershell.exe`), structurée par identifiant de message {id, auteur, moi/autre, horodatage, texte, liens, a_image} ; capacité annoncée `teams-uia` ; voyant **« Teams lisible : oui/non »** + bouton « Tester » dans la carte du poste | 1,5 j |
| SF-283-03 | Bouton **« Teams »** près de la zone de saisie du sujet : déclenche la lecture sur le poste, insère un bloc « Conversation X — N messages » ; **seuls les messages nouveaux** (mémoire par sujet × conversation, sur l'identifiant de message) ; capture de la fenêtre Teams jointe quand un message contient une image ; pendant un tour → complément (F-282) ; marche depuis le téléphone (poste allumé) | 1,5 j |
| SF-283-04 | Raccourci clavier global sur le poste (ex. Ctrl+Alt+T) qui fait la même chose vers le sujet choisi (petit processus Windows lancé par le runner, cas WSL) ; réglage dans la carte du poste | 1,5 j |
| SF-283-05 | Outil donné à l'agent (« regarde ce que David vient de m'écrire ») : même lecture, lecture seule | 0,5 j |

Lecture seule, à la demande, rien en arrière-plan. Hors périmètre inchangé.
