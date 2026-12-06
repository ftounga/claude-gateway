# CADRAGE F-285 — Voir et valider ce qui part de Teams

> Demande PO du 2026-12-06, après la livraison de F-283 (lecture de la conversation Teams ouverte).
> Arbitrage délégué par le PO : « fais au mieux, choisis ».

## Problème

F-283 lit la conversation Teams ouverte et l'envoie au sujet, mais **à l'aveugle** :
- le bouton « Teams » du sujet insère un **bloc de texte brut** dans la zone de saisie ;
- le raccourci Ctrl+Alt+T **envoie directement** au sujet choisi, sans rien montrer ;
- les messages sont comptés comme « déjà envoyés » **dès la lecture**, donc annuler ou effacer le bloc les fait disparaître des envois suivants.

Le PO veut voir **joliment** ce qui va partir, pour vérifier que c'est la bonne conversation et le bon sujet.
Il pourra ainsi arrêter un mauvais envoi, ou le valider. Scénario type : il clique « Teams » dans le sujet A
alors que Teams est ouvert sur une conversation qui concerne le sujet B, et les messages partent au mauvais endroit.

## Décisions (arbitrées)

| # | Décision | Pourquoi |
|---|---|---|
| D1 | Le bouton « Teams » ouvre un **aperçu Teams** au-dessus de la zone de saisie : en-tête avec l'avatar à initiales, le titre de la conversation et « → sujet *X* » ; puis les bulles des messages, celles des autres à gauche et les miennes (« Moi ») à droite, chacune avec l'auteur, l'heure, le texte, les liens et la vignette de la capture si le message contient une image ; un badge « N nouveaux ». Actions : **Ajouter** (Entrée), **Annuler** (Échap), **Tout inclure**. Pendant les ~3 s de lecture, un état « Lecture de Teams sur *poste*… » avec des bulles fantômes. | Voir avant d'envoyer, sans ralentir : une seule touche de plus. |
| D2 | Les messages ne sont comptés comme **envoyés qu'à l'envoi du message** du sujet, pas à la lecture. Annuler l'aperçu ou retirer la carte = rien n'est consommé. | Corrige le choix par défaut de SF-283-03, incompatible avec une validation. |
| D3 | **Garde-fou du mauvais sujet** : le serveur sait dans quel sujet chaque conversation Teams a été envoyée en dernier. Si c'est un autre sujet, l'aperçu affiche un avertissement orange : « Cette conversation part d'habitude dans « *Y* » » et un lien « Ouvrir *Y* ». | Cible exactement le scénario du PO, gratuitement : aucun appel IA. |
| D4 | Dans le fil, le message de l'utilisateur affiche une **carte Teams** (bulles, les 3 derniers messages, « voir les N » pour déplier) au lieu du texte brut. L'agent reçoit **le même texte qu'aujourd'hui** (`TeamsUiaBlockFormatter`), la carte n'est qu'un rendu. | Joli et relisable après coup, sans coût de jetons ni changement du préfixe de cache. |
| D5 | **Raccourci** : il ne transmet plus directement à l'agent. Il dépose une **carte « en attente de validation »** dans le sujet choisi, avec l'aperçu D1 et le garde-fou D3. Une notification push (F-185) part sur le téléphone : « 3 messages de *Naïma* → *sujet* : Valider ». Sur le poste, une bulle Windows affiche « Teams → *sujet* : 3 messages, à valider ». Un clic ou Entrée valide. Réglage par poste « Envoyer sans confirmation », éteint par défaut, pour qui préfère la vitesse. | Pas d'écran de l'application devant soi au moment du raccourci, donc la validation se fait là où on est. La vitesse reste possible sur demande. |
| D6 | Quand l'**agent lit Teams lui-même** (outil `teams_conversation_ouverte`), l'activité du tour affiche la **même carte**, en lecture seule. | Le PO voit ce que l'agent a lu. |
| D7 | Charte : bulles et surfaces du design system (peau du terminal Forge et peau Teams « Prune »), contrastes AA dans les deux peaux, accessible au clavier, responsive (mobile compris). | DESIGN_SYSTEM.md |

Écartés : une confirmation donnée par l'IA (lente et payante) et un compte à rebours d'envoi automatique (il ne protège pas d'un mauvais sujet si on ne regarde pas).

## Découpage

| SF | Contenu | Est. |
|---|---|---|
| SF-285-01 | Backend : la collecte rend un **aperçu structuré** (messages, titre, capture déposée, sujet habituel de la conversation) **sans rien consommer** ; l'envoi du message du sujet porte la référence Teams (conversation et ids) et c'est lui qui consomme ; le message garde la référence structurée pour le rendu ; garde-fou D3 (dernier sujet de la conversation). Isolation `user_id`. | 1 j |
| SF-285-02 | Front : composant **aperçu Teams** (D1, D3) dans le composer, et **carte Teams** dans le fil (D4) ; même composant en lecture seule pour l'outil de l'agent (D6). | 1,5 j |
| SF-285-03 | Raccourci en attente de validation (D5) : carte en attente dans le sujet, push, bulle Windows sur le poste via le runner, réglage « Envoyer sans confirmation ». | 1,5 j |

## Hors périmètre

Répondre dans Teams, lecture continue, changer la conversation ouverte dans Teams à distance.

## Risques

- La carte en attente du raccourci ne doit **jamais** déclencher de tour d'agent tant qu'elle n'est pas validée.
- Rendu : texte d'un message Teams = contenu tiers, toujours échappé (pas de HTML interprété).
