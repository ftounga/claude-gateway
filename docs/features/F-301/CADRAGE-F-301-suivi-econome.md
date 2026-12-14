# Cadrage F-301 : un suivi du jour économe, sans perte de justesse

**Demande du PO du 14/12** : « c'est trop cher ». Il veut lancer le suivi presque tous les jours.

**Réorientation du même jour** : aucun risque sur la qualité, qu'il a beaucoup appréciée.

Règle absolue : la justesse passe avant le coût. Ne changent pas : le modèle, l'effort, ce que l'agent lit, ce qu'il fait dans un passage. Pas de compaction.

## 1. Mesures (prod, poste EDENRED, 14/12 de 10:31 à 11:21 UTC)

Requête : `docs/ops/F-301-cout-par-suivi.md` § 1.

| | Tours | Coût |
|---|---|---|
| Passages par sujet (F-296) | 9, de 12 à 29 itérations | 11,93 $ (1,33 $ en moyenne) |
| Agrégation | 1, 34 itérations | 2,96 $ |
| **Total** | | **14,89 $ ≈ 13,7 €** |

Avant F-296, le suivi se faisait en un seul tour, pour 1,5 à 8,9 $ entre le 23/11 et le 10/12 (5,9 $ le 10/12). F-296 a été jugée excellente : on garde sa qualité.

Tous ces tours sont servis par Bedrock (`provider=BEDROCK`), qui ne rend pas le diagnostic de cache : `first_cache_miss_reason = none`. La cause ci-dessous a donc été trouvée en lisant le code.

## 2. Diagnostic : pourquoi chaque passage réécrit environ 47 000 tokens

À son premier appel, un passage part d'un contexte d'environ 95 à 100 000 tokens. Environ 50 000 sont relus du cache, et 44 600 à 49 500 sont réécrits, au tarif de 8 $/M.

La requête porte **trois repères de cache** : la fin des outils, la fin de la consigne système et le dernier message. Un quatrième, intermédiaire, s'ajoute pour un long fil.

1. **Les outils** sont identiques d'un sujet à l'autre du poste. Ils sont relus, et c'est l'essentiel des ~50 000 tokens relus.
2. **La consigne système est d'un seul bloc**, sous un seul repère. Or son **2e paragraphe** est le bloc « Environnement » (F-121 / SF-121-21) : date, **répertoire de travail du sujet**, système, shell, **état git du sujet**. Dès les premiers centaines de caractères, la consigne diffère donc d'un sujet à l'autre. Toute la consigne est réécrite, y compris les doctrines, les guides d'outils et les règles du poste, qui sont pourtant communs.
3. **Le message du passage** (demande, skill joint, état STATE/PLAN borné, catalogue) est propre au sujet. Il est écrit, et c'est normal.

Les sources propres au sujet (STATE.md, PLAN-ACTION.md, skills) ont déjà quitté la consigne système pour le message (F-171). La consigne ne porte plus que des parties stables pour un terminal donné. Mais une seule de ces parties, l'environnement, est propre au terminal et placée en tête. Elle suffit à empêcher tout partage entre terminaux.

## 3. Leviers instruits

| Levier | Décision | Motif |
|---|---|---|
| **A.** Ne pas repasser un sujet inchangé | **Abandonné** (PO, 14/12) | Change ce que l'agent fait |
| **B.** Préfixe de cache partagé entre passages | **Retenu**, SF-301-01 | Même contenu au caractère près ; seul l'ordre d'un paragraphe change |
| **C.** Collecte préalable déterministe | **Abandonné** (PO, 14/12) | Change ce que l'agent fait |
| **D.** Outils et blocs inutiles dans un passage | **Non retenu** | Aucune preuve de non-usage : on ne retire rien |
| **E.** Le PO choisit les sujets au lancement | **Retenu**, levier principal, SF-301-02 et SF-301-03 | C'est le PO qui décide de ce qui est suivi : chaque passage lancé reste identique |

## 4. SF-301-01 : préfixe de consigne partagé (B)

Le bloc « Environnement » quitte la 2e place de la consigne. Il se place après les parties communes (rôle, doctrines, choix et guides des outils, sommaire de la carte du poste) et avant les sources du client : `CLAUDE.md`, règles de gouvernance. Claude Code le place lui aussi en fin de consigne.

La consigne est ensuite envoyée en **deux blocs** de texte, qui portent chacun un repère de cache :
- la partie commune ;
- la partie propre au terminal.

Le texte concaténé reste **identique au caractère près**, à ce paragraphe déplacé près.

Pour rester à 4 repères au plus, la limite du fournisseur, le repère des outils est retiré quand la consigne est coupée en deux. Le repère de la partie commune couvre déjà les outils, qui la précèdent. Coupe-circuit : `APP_ATELIER_SHARED_SYSTEM_PREFIX=false`.

**Gain** : à partir du 2e passage, la partie commune est relue au lieu d'être réécrite. Elle fait ~30 000 tokens, mesurés par test (§ SF-301-01), soit (8 − 0,20) $/M × 30 k ≈ 0,23 $ par passage. Sur 8 passages et l'agrégation, cela fait **≈ 2 $ ≈ 1,9 € par suivi de 9 sujets**. Tout terminal en profite aussi à son premier tour de l'heure, une fois qu'un autre terminal du poste a écrit la partie commune.

## 5. SF-301-02 et SF-301-03 : le PO choisit les sujets (E)

Un clic sur une action rapide dont le déclencheur déclare `sujets:` ouvre d'abord un **sélecteur** :
- une case par sujet déclaré ;
- deux raccourcis : « Tous » et « Comme la dernière fois » ;
- par défaut, les cases cochées la dernière fois, ou toutes la toute première fois ;
- le **coût estimé**, calculé sur les derniers passages réels.

Seuls les passages cochés sont lancés. L'agrégation sait lesquels ont été choisis et le dit (« suivi sur 4 sujets sur 9 : … ; non suivis aujourd'hui : … »). Le contrat de sortie gagne une variable `{sujets}`, la liste des sujets suivis, pour que `controle_suivi.py` ne réclame que ceux-là. Sans sélection (routine planifiée, phrase tapée), tous les sujets sont suivis, comme aujourd'hui.

- **SF-301-02 (backend)** :
  - la sélection voyage avec le message ;
  - filtre des passages ;
  - note d'agrégation ;
  - variable `{sujets}` ;
  - endpoint des sujets et du coût estimé.
- **SF-301-03 (frontend)** : le sélecteur, branché sur le clic de l'action rapide.

**Gain** : un passage coûte ≈ 1,2 € et l'agrégation ≈ 2,7 €.

| Sujets suivis | Coût estimé |
|---|---|
| 9 / 9 | ≈ 13,7 €, puis ≈ 11,8 € avec B |
| 5 / 9 | ≈ 8,7 €, puis ≈ 7,7 € avec B |
| 3 / 9 | ≈ 6,3 €, puis ≈ 5,8 € avec B |

L'objectif indicatif du PO (≤ 6 €) est atteint vers 3 à 4 sujets par jour. Il revient au PO : c'est lui qui choisit.

## 6. Protocole de preuve (non-perte)

- **B** : un test compare la consigne avant et après sur un terminal de sujet. La longueur est identique et le texte aussi, une fois le paragraphe « Environnement » remis à sa place d'avant. La concaténation des deux blocs envoyés est égale à la consigne. Le message est inchangé. Deux sujets du même poste ont une partie commune identique à l'octet.
- **E** : un passage coché reçoit exactement la même demande qu'avant (test). Un sujet non coché n'est pas suivi : c'est le choix du PO, et la réponse le dit.
- **En prod, après déploiement** : le banc F-296-01 se lance sur la réponse du prochain suivi, avec `POST /api/admin/routines/bench` et des cas fournis. Le contrat de sortie doit être sans écart, et `controle_suivi.py --sujets=…` à 0. Le coût se mesure avec `docs/ops/F-301-cout-par-suivi.md`.

## 7. À poser sur le poste (par le PO)

- Dans le skill `suivi-hebdo`, la ligne `controle:` du déclencheur prend `--sujets={sujets}`.
- `controle_suivi.py` accepte `--sujets=a,b,c` et ne vérifie que ces sujets ; sans l'option, il vérifie tous les sujets, comme aujourd'hui.
