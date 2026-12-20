# Cadrage F-306 : le mode réunion

**Besoin du PO du 20/12/2026.** Consultant chez EDENRED et CAGIP, il évite les réunions. Hier, en réunion, les
comptes rendus produits par l'application lui ont servi. Il veut **répondre vite en réunion**, de façon discrète.

Validé le 20/12 : feu vert pour cadrer, découper, développer et merger.

## 1. Ce que le PO verra

| Moment | Ce qu'il voit | Où |
|---|---|---|
| **Avant** | Chaque matin de semaine, une **fiche d'une page par sujet** choisi : état daté, chiffres clés, décisions, questions probables avec leur réponse. Chaque fait porte sa date et sa source. | Écran `/reunion` (téléphone ou PC), notification « routine terminée » |
| **Pendant** | Il tape (ou dicte au clavier du téléphone) une question. Une **réponse écrite, courte**, arrive en quelques secondes, tirée des fiches, avec la date de chaque fait. Si l'information manque ou date, la réponse le dit. | Écran `/reunion` sur le téléphone (PWA F-152) |
| **Après** | Ses notes de réunion et les questions posées partent en brouillon dans le terminal du sujet, qui rédige le compte rendu comme aujourd'hui. | Terminal du sujet |

**Écarté** : l'enregistrement de la réunion (chez un client sécurité, il faudrait l'accord de tous les participants).
Aucune voix lue à haute voix.

## 2. Ce qui existe déjà, et ce qu'on en fait

Vérifié dans `PRODUCT_SPEC.md` et dans le code avant de cadrer.

| Existant | Ce qu'il fait | Usage dans F-306 |
|---|---|---|
| **Routines du sujet** (F-183, F-296) | Tour sans écran dans le terminal d'un sujet, à heure fixe (jours ouvrés), plafond par exécution, budget du mois, notification de fin, « Lancer maintenant », coût dans `/cout` | **Produit la fiche.** Une routine « Fiche réunion » par sujet choisi, avec une consigne fixe. Rien n'est reconstruit. |
| **Tour du terminal** (`AtelierChatService.chatStreaming`) | Même modèle, même effort, mêmes outils qu'au clavier ; lit `STATE.md`, le fil, les sources du sujet | **La justesse de la fiche** : elle est écrite par l'agent du sujet, avec tout ce qu'il sait lire. |
| **Blocs de réponse** (```message, F-211/F-302) | La gateway lit les blocs d'une réponse après le tour | **Capture de la fiche** : un bloc ```fiche-reunion est rangé, même mécanisme. |
| **Sources du sujet en base** (F-148, `prompt_source_files`) | `STATE.md` et `PLAN-ACTION.md` du sujet, relus après chaque tour, avec l'heure de lecture | **Repli** pendant la réunion pour un sujet sans fiche, présenté comme tel avec sa date de lecture. |
| **Cerveau rapide de Jarvis** (F-235, F-240, F-262) | Modèle rapide (Sonnet/Haiku 5.5) par `AiAgentProvider`, forme d'appel compacte, journal d'usage annexe | **Même forme d'appel** pour la réponse en réunion. Le chemin vocal de Jarvis **n'est pas touché** (il exigerait le banc à vraie voix). |
| **PWA + Web Push** (F-152, F-153) | Icône sur l'écran d'accueil, notifications | L'écran `/reunion` s'ouvre plein écran sur le téléphone ; la fin de routine notifie déjà. |
| **Brouillon vers le terminal** (`RADAR_DRAFT_STATE`, F-103) | Ouvre `/atelier/:id` avec un texte déposé dans la saisie, **non envoyé** | **Après** : notes + questions posées déposées dans le terminal du sujet. |
| **Comptes rendus** (F-128, F-147, F-90) | Exploitent un enregistrement | Non réutilisés : ils partent d'un enregistrement, écarté ici. Le compte rendu se fait dans le terminal, comme celui qui a servi hier. |

**F-304 (fraîcheur, en cours par un autre agent)** : faits datés, relecture des faits vivants, contrôle des messages
sortants. F-306 ne touche ni à la consigne système de l'Atelier ni aux messages sortants. La fiche date chaque fait
dans le même esprit, et la réponse en réunion dit l'âge de ses faits.

## 3. Décisions

| # | Décision | Motif |
|---|---|---|
| D1 | La fiche est écrite par le **tour Opus du terminal du sujet**, déclenché par une routine « Fiche réunion » (F-183). Pas de génération côté serveur. | Justesse avant coût : seul le terminal lit le poste (fichiers, Jira, fil). Tout le reste (heure, plafond, budget, notification, coût) existe déjà. |
| D2 | Programmation par défaut : **jours ouvrés à 07:30**, fuseau du poste ; plafond **3 $ par fiche** (≈ 2,8 €, coupe nette) ; heure réglable. Le PO coche les sujets. | Un passage de suivi coûte ≈ 1,2 € mesuré (F-301) : le plafond n'est qu'un garde-fou. C'est le PO qui choisit combien de sujets. |
| D3 | La fiche est un bloc ```fiche-reunion de la réponse. La gateway range **chaque fiche produite** (`meeting_briefs`), la plus récente fait foi. Bloc absent ⇒ rien n'est rangé. | Même mécanisme que les blocs ```message. Une fiche demandée à la main dans le terminal est captée de la même façon. |
| D4 | Format imposé : titre et heure de production, `## État`, `## Chiffres clés`, `## Décisions`, `## Questions probables` (Q puis R), `## Ce que la fiche ne sait pas`. **Chaque fait finit par `(JJ/MM, source)`**. 6 000 caractères au plus (une page). | Le PO lit vite ; la réponse en réunion cite la date. |
| D5 | Réponse en réunion : **Claude Sonnet 5.5** par `AiAgentProvider`, **réflexion adaptative, effort bas**, sans outil, 400 jetons de sortie au plus, délai 20 s. Réglable (`APP_REUNION_MODEL`, `APP_REUNION_EFFORT`). | Rapide (premier jeton mesuré à 0,7-1,8 s pour le cerveau rapide, F-257) et juste sur une recherche dans quelques pages. Haiku est plus rapide mais moins sûr ; Opus serait plus lent sans gain sur une lecture de fiche. |
| D6 | Consigne système **fixe** (préfixe stable). Les fiches et la question voyagent dans le message, chacune avec son heure de production. | Cache de prompt. |
| D7 | La réponse dit **« Pas dans la fiche »** si l'information n'y est pas, et cite la date de chaque fait (« fait du 18/12 »). Une fiche d'avant aujourd'hui est signalée par l'écran. Jamais d'invention. | Justesse : mieux vaut « je ne sais pas » qu'un chiffre faux en réunion. |
| D8 | Sujet sans fiche : son `STATE.md` (dernière lecture par la gateway) sert de repli, annoncé comme tel avec sa date. | Mieux qu'aucune réponse, sans faire passer un état ancien pour une fiche du jour. |
| D9 | Coût de chaque réponse inscrit au journal d'usage (appel annexe, origine Gateway), affiché **en euros**. | Règle « coûts en euros ». |
| D10 | Écran `/reunion` **hors coquille**, plein écran, conçu pour **390 px** de large ; lien dans le menu. | Usage au téléphone, discret. |
| D11 | Les **notes** de réunion restent **sur l'appareil** (stockage local) jusqu'au compte rendu ; « Préparer le compte rendu » les dépose, avec les questions posées et leurs réponses, dans le terminal du sujet, **sans envoyer**. | Rien de nouveau côté serveur ; le PO relit avant d'envoyer. |
| D12 | Dictée : celle du clavier du téléphone. Pas de micro dans l'écran. | Le clavier dicte déjà ; un micro maison ajouterait du coût et un chemin vocal. |

## 4. Découpage

| SF | Contenu | Estimation |
|---|---|---|
| **SF-306-01** La fiche du matin (backend) | Consigne fixe de la fiche ; capture du bloc ```fiche-reunion après chaque tour (table `meeting_briefs`, migration `306-01`) ; `GET /api/reunion/subjects` (sujets possibles, routine, dernière fiche) ; `PUT /api/reunion/schedule` (programmer / retirer la routine « Fiche réunion » des sujets cochés, heure) ; `POST /api/reunion/briefs/prepare` (lancer maintenant) | 2 j |
| **SF-306-02** La réponse en réunion (backend) | `POST /api/reunion/ask` : fiches du jour (ou repli `STATE.md`) dans le message, Sonnet 5.5 par `AiAgentProvider`, consigne fixe, réponse courte datée, « Pas dans la fiche », coût en euros, journal d'usage | 1,5 j |
| **SF-306-03** L'écran `/reunion` (frontend) | Sujets à cocher, fiches lisibles, programmation, question → réponse, notes locales, « Préparer le compte rendu » ; lien du menu ; vérifié à 390 px | 2 j |

Total ≈ 5,5 j. SF-306-03 dépend de SF-306-01 et SF-306-02.

## 5. À activer après la mise en ligne (par le PO)

1. Ouvrir `/reunion`, cocher les sujets de la semaine, « Programmer chaque matin » (07:30 par défaut).
2. « Préparer maintenant » pour avoir les fiches tout de suite.
3. Sur le téléphone, ouvrir l'application installée (F-152) puis `/reunion` (menu).

## 6. Hors périmètre

- Enregistrement, transcription ou écoute de la réunion.
- Réponse lue à voix haute ; modification de Jarvis.
- Compte rendu généré côté serveur (il se fait dans le terminal, comme aujourd'hui).
- Fiche d'un sujet hors poste (bac à sable hébergé, terminal du poste) : les routines n'y tournent pas.
