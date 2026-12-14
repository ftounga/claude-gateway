# Cadrage — F-303 « Déposer dans Teams » un message prêt à envoyer (brouillon, jamais envoyé)

## Besoin (PO, 2026-12-14)
Sur chaque bloc ```` ```message ```` d'une réponse d'agent, à côté de « Copier », un bouton **« Déposer dans
Teams »** : le runner ouvre la conversation du destinataire, y dépose le texte, insère une vraie @mention des
personnes à qui l'on s'adresse, restaure le presse-papiers, et **n'envoie jamais** : le PO relit et appuie lui-même
sur Entrée dans Teams. C'est le modèle (a) « brouillon déposé » du cadrage F-299.

**Interdit** : Chrome en débogage, CDP. UI Automation, plus une frappe et un collage simulés (`SendInput`).

## Étape 0 — Mesure réelle (poste EDENRED, Teams 2.x, 14/12, conversation avec soi-même « (Vous) » seulement)
Cinq passages d'un script PowerShell par la file de commandes du poste (F-284), runner sous WSL
(`powershell.exe -STA`). **Rien n'a été envoyé** : aucune touche Entrée, aucun clic sur Envoyer ; 13 messages et
dernier identifiant (1796924625129) identiques avant et après chaque passage.

| # | Point | Mesure | Verdict |
|---|---|---|---|
| 1a | Ouvrir la note à soi (`SelectionItem.Select`) puis `SetFocus` sur la zone `Edit` « Taper un message » (`new-message-<uuid>`, éditeur CKEditor) | 1,1 à 3,9 s ; premier plan = Teams, élément focalisé = la zone (vérifié par `AutomationElement.FocusedElement` et `GetForegroundWindow`) | **PASS** |
| 1b | Presse-papiers texte multi-ligne + **Ctrl+V par `SendInput`** | texte présent en **0,9 s**, **sauts de ligne conservés** (un `Text` UIA par ligne, séparés par des `Text` « ↵ ») | **PASS** |
| 1c | Markdown dans le texte collé | **non interprété** : `**gras**`, `_italique_`, `- point`, `1. premier` restent littéraux | **FAIL** (⇒ la gateway dépose du texte brut, marques de gras ôtées) |
| 1d | Collage HTML (`HTML Format` construit à la main) | **rien n'apparaît** (format probablement rejeté) | **FAIL** (non retenu) |
| 1e | Espace final du texte collé | **supprimé** par Teams : un « @ » tapé juste après se colle au mot et **ne déclenche pas** les suggestions | à savoir (taper « ␣@ ») |
| 2a | Taper « ␣@TOUNG » (`SendInput` Unicode) | la liste `List` « Suggestions » (`autocomplete-picker-list`, motif Selection) apparaît en **1,1 s** ; ses options sont des `ListItem` `autocomplete-picker-itemN` avec **Invoke** et **SelectionItem** | **PASS** |
| 2b | Choisir une personne dans la liste | dans la note à soi, la liste ne propose **que** « Partager les coordonnées d'une personne » (on ne peut pas se mentionner soi-même ; Teams ne propose que les participants de la conversation) : **choix d'une personne non mesurable ici** | **NON MESURÉ** |
| 2c | Focus pendant la liste ouverte | **le focus passe sur l'option** (`ListItem`), plus sur la zone : toute touche doit être précédée d'Échap + `SetFocus` + vérification | à savoir |
| 3a | Vider par Ctrl+A puis Suppr | **sans effet** (2 essais sur 3) | **FAIL** |
| 3b | Vider par Échap, `SetFocus`, Ctrl+Fin puis Retour arrière × (longueur + 5) | zone revenue à « Taper un message » | **PASS** |
| 3c | Nombre de messages avant / après | 13 / 13, dernier identifiant inchangé, à chaque passage | **PASS** |
| 4a | Restaurer le presse-papiers | texte d'origine restauré ; **1er passage : seuls les formats texte restaurés** (le HTML et les formats Chromium d'une copie navigateur perdus) ; ensuite copie de **tous les formats lisibles** du `DataObject` | **PASS** (avec réserve) |
| 4b | Revenir à la conversation d'origine | titre identique à l'avant, 0,5 s | **PASS** |
| 5 | Effets de bord | Teams au premier plan (il l'était déjà), focus clavier dans la zone ; **incident de mesure** : aux passages 3 et 4 le vidage a échoué (Ctrl+A inopérant, puis focus sur la liste de suggestions) : un brouillon de test « … NE PAS ENVOYER@TOUNG » est resté ~3 min dans la note à soi, effacé au passage suivant ; jamais envoyé | — |

**Verdict** : collage **PASS** (texte et sauts de ligne), Markdown FAIL (texte brut), liste de suggestions PASS,
choix d'une personne **non mesuré** (impossible dans la note à soi), vidage PASS par Retour arrière. ⇒ **F-303 est
codée** (condition « collage PASS ») ; la mention est **au mieux** : vérifiée dans l'arbre, et dite « non résolue,
à ajouter à la main » sinon. Premier usage réel = validation de la mention.

## Décisions
- **D1 — Jamais d'envoi** : le script n'a **aucune** touche Entrée (refusée dans l'aide `SendInput`), n'actionne
  jamais le bouton Envoyer ; test de garde sur le script.
- **D2 — Le serveur lit le bloc** : l'écran envoie `(messageId, blockIndex)` ; texte, destinataire et mentions sont
  lus dans la réponse persistée (comme F-211), jamais reçus du client.
- **D3 — Destinataire** : la ligne « À : » du bloc (premier nom = destinataire, les suivants = mentionnés aussi). La
  consigne de rédaction exige désormais « À : Prénom Nom » en tête de tout bloc ```` ```message ```` destiné à Teams.
  Sans « À : » ⇒ refus lisible (« Ce message n'a pas de destinataire « À : » »).
- **D4 — Ouvrir la conversation** : liste des conversations (script F-299, lecture seule), retenue = celles dont le
  libellé contient **tous les mots** du nom (accents et casse ignorés), conversations de personne d'abord. **Une seule**
  personne ⇒ ouverte ; **zéro ou plusieurs** ⇒ l'écran propose la liste (au plus 10) et laisse choisir, **sans jamais
  deviner**. Ouverture par `Select()` vérifiée par le titre (F-299).
- **D5 — Dépôt** : zone vide exigée (un brouillon existant n'est jamais écrasé : refus « un brouillon est déjà en
  cours dans X ») ; focus et premier plan vérifiés avant chaque touche ; mentions d'abord (« ␣@Prénom », choix
  `Invoke` de l'**unique** option qui contient tous les mots du nom, sinon Échap + effacement de ce qui a été tapé),
  puis le texte collé ; vérification que le texte est dans la zone ; presse-papiers (tous formats lisibles) restauré
  dans un `finally`. Teams **reste** sur la conversation du destinataire (c'est là que le PO relit).
- **D6 — Texte brut** : la gateway retire les marques Markdown (`**`, `__`, liens `[t](u)` ⇒ « t (u) ») ; puces et
  numéros restent tels quels (mesure 1c).
- **D7 — Mentions** : au plus 3 ; une mention non résolue n'empêche pas le dépôt ; l'écran le dit (« @Monica non
  résolue, à ajouter à la main »).
- **D8 — Capacité** `teams-uia-deposit` : sans elle, le bouton n'est pas montré (le poste du sujet doit l'annoncer) ;
  verrou du runner sans attente (une seule opération Teams à la fois).
- **D9 — Trace** : journal du poste « Teams (sujet, dépôt d'un brouillon) ».

## Découpage
| SF | Contenu | Estimation |
|---|---|---|
| SF-303-01 | Runner : liste des conversations, script de dépôt (sélection, collage, mentions, presse-papiers), capacité ; gateway : route de dépôt, résolution du destinataire, texte brut, consigne « À : » | 2 j |
| SF-303-02 | Écran : bouton « Déposer dans Teams », choix de la conversation, résultat (« Déposé dans X… », mentions non résolues) | 1 j |

## Hors périmètre
Envoyer (modèle (b) du cadrage F-299) ; canaux d'équipe ; mails ; images jointes (F-212) ; mise en forme riche.
