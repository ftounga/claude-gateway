# Design System (charte répliquée de legalcase : navy #1A3A5C / or #C9973A / fond #F5F6FA) — claude-gateway

Source de vérité pour l'identité visuelle et les règles d'interface du projet.

Tout écran produit dans ce projet doit respecter ce document.
Toute divergence doit être explicitement signalée et validée.

---

## 1 — Identité de marque

**Nom produit** : claude-gateway

**Positionnement visuel** : professionnel, moderne et technique, mais rassurant. Une identité
« SaaS IA » nette et crédible, qui inspire sécurité et maîtrise — adaptée à un proxy LLM destiné
à des consultants exigeants. Sobriété > effets ; lisibilité > densité.

**Logo** :
- Logo « NG Portal » (`frontend/public/ng-portal-logo.png`) : bouclier hexagonal navy, tête + étincelle orange, bulle de chat, orbite.
- Police du logotype : Space Grotesk

> **Refonte F-27 (2026-07-10)** : l'application adopte l'identité de marque **navy / orange / crème** (issue du logo, auparavant réservée à la landing). L'ancienne charte « Indigo Tech » (`--cg-primary` indigo `#4338CA`, accent cyan `#06B6D4`) est **abandonnée**.

---

## 2 — Palette de couleurs

| Rôle | Nom | Hex | Jeton | Usage |
|------|-----|-----|-------|-------|
| **Primary (structure)** | Navy | `#0B1020` | `--cg-primary` / `--cg-navy` | Header/toolbar, bulle message utilisateur, snackbar info, surfaces structurelles |
| Navy clair | Navy 2 | `#141D33` | `--cg-navy-2` | Dégradés (hero, onboarding) |
| **Accent / Action** | Orange | `#E07B39` | `--cg-accent` / `--cg-orange` | Boutons d'action (`color="primary"`), états actifs, liens, highlights, barres de progression |
| Orange clair | Orange 2 | `#F0954F` | `--cg-orange-2` | Survols, dégradés |
| **Background** |  Gris très clair (thème Blanc & Orange, header clair) | `#F5F6FA` | `--cg-bg` | Fond de page (rév. 2026-07-11 : fini le crème, identité claire/pro façon legalcase) |
| **Surface** | Blanc | `#FFFFFF` | `--cg-surface` | Cartes/surfaces, détachées par l'ombre |
| **Surface** | Blanc | `#FFFFFF` | `--cg-surface` | Cartes, modales, formulaires |
| **Error** | Rouge | `#DC2626` | `--cg-error` | Erreurs, alertes destructives |
| **Success** | Vert | `#16A34A` | `--cg-success` | Validations, statuts positifs |
| **Text principal** | Slate 900 | `#0F172A` | `--cg-text-primary` | Corps de texte, titres |
| **Text secondaire** | Slate 500 | `#64748B` | `--cg-text-secondary` | Labels, sous-titres, placeholders |
| **Divider** | Gris clair | `#E2E8F0` | `--cg-divider` | Séparateurs, bordures |

> Thème Angular Material : palette `primary = orange` (boutons d'action de marque), `tertiary = azure`. Le navy structurel est piloté par les jetons CSS `--cg-*` (custom), pas par la palette Material.

> **Surface du terminal Teams** (F-89 / SF-89-07, refaite par **SF-89-09**, 2026-09-14 : peau claire « Papier ») : jetons `--cg-terminal-teams-*`, **bornés au terminal Teams et à ses tuiles de mosaïque** — voir §15.

---

## 3 — Typographie

| Usage | Police | Poids | Taille de base |
|-------|--------|-------|----------------|
| Titres h1, h2 | Space Grotesk | 700 | 32px / 24px |
| Titres h3, h4 | Space Grotesk | 600 | 20px / 18px |
| Corps de texte | Inter | 400 | 16px |
| Labels, boutons | Inter | 500 | 14px |
| Données, code | JetBrains Mono | 400 | 14px |
| Texte secondaire | Inter | 400 | 12px |

**Import Google Fonts** :
```html
<link rel="preconnect" href="https://fonts.googleapis.com">
<link rel="preconnect" href="https://fonts.gstatic.com" crossorigin>
<link href="https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700&family=JetBrains+Mono:wght@400;500&family=Space+Grotesk:wght@500;600;700&display=swap" rel="stylesheet">
```

---

## 4 — Layout général

```
┌─────────────────────────────────────────────┐
│  HEADER  64px fixe                          │
│  [Logo]  [Nav principale]  [Avatar user]    │
├──────────┬──────────────────────────────────┤
│          │                                  │
│  SIDE    │   CONTENU PRINCIPAL              │
│  NAV     │   padding: 24px                  │
│  240px   │                                  │
│          │                                  │
├──────────┴──────────────────────────────────┤
│  FOOTER  48px  [version]  [mentions légales]│
└─────────────────────────────────────────────┘
```

> Note : l'écran central du produit est une **interface de chat** (liste de conversations à gauche,
> fil de messages au centre, panneau Documents/contexte à droite). Le layout header + sidenav
> ci-dessus s'applique aux écrans de gestion (Documents, Settings, Billing).

### Header
- Hauteur : 64px, fixe (position sticky)
- Fond : `#0B1020` (navy, `--cg-primary`)
- Logo à gauche, navigation principale, avatar utilisateur à droite
- Ombre portée : `box-shadow: 0 2px 8px rgba(0,0,0,0.12)`

### Side navigation
- Largeur : 240px déployée / 64px rétractée
- Fond : `#FFFFFF`
- Bordure droite : `1px solid #E2E8F0`
- Item actif : fond clair, texte accent, barre gauche `4px solid #E07B39` (orange, `--cg-accent`)

### Contenu principal
- Padding : 24px
- Fond : `#F5F6FA` (gris très clair, `--cg-bg`) ; cartes `#FFFFFF` (`--cg-surface`)
- Largeur max : 1280px, centré

### Footer
- Hauteur : 48px
- Fond : `#FFFFFF`
- Bordure haute : `1px solid #E2E8F0`

---

## 5 — Composants Angular Material

### Boutons

| Type | Composant | Usage |
|------|-----------|-------|
| Action principale | `mat-flat-button color="primary"` | Créer, Sauvegarder, Confirmer, Envoyer |
| Action secondaire | `mat-stroked-button` | Annuler, Retour |
| Action destructive | `mat-flat-button color="warn"` | Supprimer, Archiver |
| Action tertiaire | `mat-button` | Liens, actions mineures |
| Icône seule | `mat-icon-button` | Actions dans les tables, toolbars |

### Cartes
- Composant : `mat-card`
- Border-radius : `8px`
- Ombre : `box-shadow: 0 2px 8px rgba(0,0,0,0.08)`
- Padding interne : `24px`
- Fond toujours `#FFFFFF`

### Formulaires
- Apparence : `outline` sur tous les `mat-form-field`
- Messages d'erreur via `mat-error` uniquement

### Tables
- Composant : `mat-table` avec `matSort` et `mat-paginator` systématiques
- Ligne hover : fond `#F5F6FA`

### Notifications

| Situation | Composant | Couleur |
|-----------|-----------|---------|
| Succès | `MatSnackBar` | Fond `#16A34A`, texte blanc |
| Erreur | `MatSnackBar` | Fond `#DC2626`, texte blanc |
| Info | `MatSnackBar` | Fond `#0B1020` (navy), texte blanc |
| Confirmation destructive | `MatDialog` | — |

Durée par défaut : 4 secondes. Jamais `window.alert()` ou `window.confirm()`.

### Badges et statuts

| Statut | Couleur fond | Couleur texte |
|--------|-------------|---------------|
| Actif / Indexé | `#E8F5E9` | `#16A34A` |
| En attente / Processing | `#FFF8E1` | `#F9A825` |
| Erreur / Failed | `#FFEBEE` | `#DC2626` |
| Archivé / Inactif | `#F5F5F5` | `#64748B` |

---

## 6 — Règles d'espacement

- Unité de base : `8px`
- Espacements autorisés : `4px`, `8px`, `16px`, `24px`, `32px`, `48px`, `64px`
- Pas de valeurs arbitraires

---

## 7 — Icônes

- Bibliothèque : Material Icons (outlined en priorité, filled pour états actifs)
- Taille standard : `24px`

---

## 8 — Ce qui est interdit

- Couleurs hors palette sans validation explicite
- Polices autres que Space Grotesk, Inter, JetBrains Mono
- `window.alert()`, `window.confirm()`, `window.prompt()`
- Espacements non multiples de 4px
- Tables sans pagination
- Formulaires sans `mat-error` pour les erreurs de validation
- Fond coloré sur les cartes

---

## 9 — Palette d'identité des postes (ajout F-49 / SF-49-03, 2026-09-10)

> **Validation explicite** au sens du §8 : ces couleurs sont hors de la table §2, et c'est
> délibéré. Elles ne décrivent aucun rôle applicatif — elles **identifient une machine**.

Un poste (F-48) reçoit une **identité visuelle dérivée de son nom** : une couleur et des initiales,
calculées par fonction pure (`frontend/src/app/shared/host-identity.ts`), **jamais stockées**. La
même machine porte donc la même couleur d'une session à l'autre, d'un écran à l'autre et d'un poste
de consultation à l'autre. Renommer un poste **change** sa couleur : c'est la contrepartie assumée
d'une couleur qui n'est rangée nulle part.

### Les dix tons

Le hachage du nom choisit un **index** dans cette palette fermée — il ne calcule pas une teinte. Un
ensemble fini est la seule façon de **prouver** le contraste sur toutes les valeurs possibles.

| # | Aplat (`solid`) | Encre (`ink`) | Teinte (`tint`) |
|---|-----------------|---------------|-----------------|
| 0 | `#4370A3` | `#386599` | `#E7EFF9` |
| 1 | `#7051B8` | `#5C3DA4` | `#ECE7F9` |
| 2 | `#A348B1` | `#933BA0` | `#F6E7F9` |
| 3 | `#B1487D` | `#A43D70` | `#F9E7F0` |
| 4 | `#B14F48` | `#A4433D` | `#F9E8E7` |
| 5 | `#94633D` | `#865632` | `#F9EFE7` |
| 6 | `#7F6D34` | `#705F29` | `#F9F4E7` |
| 7 | `#597731` | `#4E6C28` | `#F1F9E7` |
| 8 | `#327B57` | `#286C4A` | `#E7F9F0` |
| 9 | `#34777F` | `#2B6C73` | `#E7F7F9` |

### Règles d'emploi — non négociables

- **La couleur ne porte jamais seule l'information.** Le nom du poste reste **écrit** partout où sa
  couleur apparaît. Quand un écran ne l'écrit pas lui-même, la pastille porte `role="img"` et un
  `aria-label` qui le nomme.
- **Contraste AA (4.5:1) garanti sur chacun des dix tons**, dans les trois emplois autorisés :
  blanc sur `solid`, `ink` sur blanc, `ink` sur `tint`. Le test
  `frontend/src/app/shared/host-identity.spec.ts` **recalcule** les ratios : aucun ton ne peut
  entrer dans la palette sans les tenir. Toute autre combinaison est interdite.
- **Sur une surface dont on ne connaît pas la couleur** (barre navy du terminal) : employer la
  **puce** — `ink` sur `tint` — qui apporte sa propre surface.
- **Filet, jamais fond** : la couleur entre par un bord (`border-left`) ou une pastille. Le §8
  interdit le fond coloré sur les cartes, et un aplat teinté derrière du texte remettrait le
  contraste en jeu à chaque ton.
- **Un seul usage** : identifier un poste. Ces couleurs ne qualifient ni un état, ni une action, ni
  un niveau de gravité — l'or de marque (`--cg-accent`) reste réservé aux gestes, et les pastilles
  de statut restent celles du §5.
- **Composant unique** : `app-host-badge` (`shared/host-badge/`). Aucun écran ne recompose la
  pastille à la main.

---

## 10 — État de mission d'un poste (ajout F-60 / SF-60-02, 2026-09-10)

> **Aucune couleur nouvelle ici** : cette section n'ajoute rien à la palette. Elle dit **quelle
> palette existante** l'état de mission emploie, et surtout **laquelle il n'emploie pas**.

Un poste porte, en plus de son identité (§9), un **état de mission** déclaré par son propriétaire :
`En cours`, `En attente`, `Clôturé`. Deux systèmes de couleur se croisent donc sur le même objet, et
ils répondent à deux questions différentes :

| Question | Registre | Palette | Support |
|---|---|---|---|
| *Chez quel client suis-je ?* | **Identité** | §9 — dix tons dérivés du nom | Filet gauche + pastille d'initiales (`app-host-badge`) |
| *Où en est-on ?* | **État** | §5 — pastilles de statut | Pastille de statut (`app-mission-badge`) |

### Correspondance des états

| État | Classe | Couleur | Libellé écrit |
|---|---|---|---|
| En cours | `.badge--success` | `#E8F5E9` / `#16A34A` | « En cours » |
| En attente | `.badge--warning` | `#FFF8E1` / `#F9A825` | « En attente » |
| Clôturé | `.badge--neutral` | `#F5F5F5` / `#64748B` | « Clôturé » |

### Règles d'emploi — non négociables

- **Deux registres, jamais mélangés.** Aucun ton de §9 ne qualifie un état ; aucune couleur de
  statut n'identifie une machine. Deux systèmes qui se disputent la même surface deviennent
  illisibles tous les deux — c'est le piège inscrit au cadrage de F-60.
- **Une pastille à côté du nom, jamais un second aplat.** L'état n'ajoute ni fond de carte, ni
  deuxième filet : le filet gauche reste celui de l'identité, et il reste seul.
- **La couleur ne porte jamais seule l'information.** La pastille écrit **toujours** son libellé.
  L'icône qui l'accompagne est décorative (`aria-hidden`) et ne remplace jamais le texte.
- **Composant unique** : `app-mission-badge` (`shared/mission-badge/`), qui n'expose **aucune**
  entrée permettant de masquer le libellé. Aucun écran ne recompose la pastille à la main, et aucun
  ne pose de couleur d'état en ligne.
- **Où l'état s'écrit** : sur `/postes`, **toujours**, pour les trois valeurs — c'est l'écran de
  référence, celui où l'on compare des missions. Ailleurs (liste des projets de la Forge, en-tête
  du terminal), **seulement** quand l'état n'est pas « En cours » : la norme y reste silencieuse,
  et l'absence n'est pas ambiguë puisque l'écran de référence, lui, écrit tout.

---

## 11 — Signe de vie d'un terminal (ajout F-70 / SF-70-02, 2026-09-12)

> **Aucune couleur ici non plus**, et cette fois c'est la décision elle-même : ce registre répond
> **sans couleur**. Trois systèmes de couleur cohabitent déjà (§5 statut, §9 identité du poste,
> §10 état de mission) ; un quatrième les rendrait tous illisibles.

Un terminal **vit** quand son onglet est ouvert et que sa place est tenue au registre
(F-70 / SF-70-01). Le PO a tranché le signe : **une pastille et le mot « connecté »**, le **même**
dans la barre du terminal et sur la carte du poste.

| Question | Registre | Palette | Support |
|---|---|---|---|
| *Chez quel client suis-je ?* | **Identité** | §9 — dix tons dérivés du nom | Filet gauche + `app-host-badge` |
| *Où en est-on ?* | **État de mission** | §5 — pastilles de statut | `app-mission-badge` |
| *Est-ce que ça vit maintenant ?* | **Vie** | **aucune** — encre de la surface | `app-live-badge` |

### Règles d'emploi — non négociables

- **Aucune couleur propre.** Le point est peint en `currentColor` : il hérite de l'encre de la
  surface qui le porte, et reste lisible sur la barre navy du terminal comme sur une carte blanche.
  Il ne dispute sa place à aucun des trois autres registres.
- **Le mouvement dit la vie, le mot la nomme.** La pastille pulse (2 s) *et* le libellé est
  **toujours** écrit — aucune entrée du composant ne permet de n'afficher que le point. Sous
  `prefers-reduced-motion`, la pulsation disparaît ; le point et le mot restent.
- **Le mot change selon l'endroit, la pastille jamais.** Dans la barre du terminal : « connecté ».
  Sur la carte d'un poste : « Terminal connecté », ou « N terminaux connectés » — parce que le mot
  « connecté » y est déjà pris par l'état du **runner**, et que deux « connecté » côte à côte pour
  deux choses différentes ne renseignent personne.
- **Ni fond, ni filet.** Le §8 interdit les aplats colorés sur les cartes, et le filet gauche
  appartient à l'identité du poste (§9). Le signe de vie n'entre que par son point.
- **Ce que ça engage se lit à côté.** Quatre flux vivants sont **quatre consommations simultanées** :
  l'écran d'accueil de la Forge écrit « Terminaux vivants : n / 4 » et la phrase qui l'explique. Un
  garde-fou de dépense qu'on ne découvre qu'en le heurtant n'en est pas un.
- **Composant unique** : `app-live-badge` (`shared/live-badge/`). Aucun écran ne recompose la
  pastille à la main, aucun ne pose de couleur en ligne dessus.

---

## 12 — Ce qui attend une décision (ajout F-76 / SF-76-02, 2026-09-12)

> **Aucune couleur nouvelle, et surtout pas un quatrième registre.** Cette section ne fait que dire
> quelle palette **existante** sert à signaler qu'un terminal attend une autorisation — et pourquoi
> ce signal doit être plus franc que les autres.

Un terminal vivant (§11) porte désormais un **aperçu** : ce qu'il fait, et ses dernières lignes.
Quatre états seulement — *inactif*, *réfléchit*, *exécute*, **attend votre autorisation**. Le
dernier n'est pas un état comme les autres : c'est le seul qui **réclame un geste**, et c'est celui
qui, le 2026-09-08, est resté douze heures invisible (F-47).

| Question | Registre | Palette | Support |
|---|---|---|---|
| *Chez quel client suis-je ?* | **Identité** | §9 — dix tons dérivés du nom | Filet gauche + `app-host-badge` |
| *Où en est la mission ?* | **État de mission** | §5 — pastilles de statut | `app-mission-badge` |
| *Est-ce que ça vit maintenant ?* | **Vie** | **aucune** — encre de la surface | `app-live-badge` |
| *Est-ce que ça attend quelque chose de moi ?* | **Décision attendue** | §5 — **« En attente »** (`#FFF8E1` / `#F9A825`) | `app-terminal-preview` |

### Règles d'emploi — non négociables

- **Aucune couleur nouvelle.** L'attente d'autorisation emprunte la pastille **§5 « En attente »**,
  celle qui sert déjà partout dans l'application à dire qu'on attend quelque chose. Les quatre tons
  de §5 restent les quatre tons de §5 ; §9 n'est pas touché.
- **Le libellé est toujours écrit** — « **Attend votre autorisation** » — et aucune entrée du
  composant ne permet de n'afficher que la couleur. Un point ambre n'a pas suffi le 8 septembre et
  ne suffira pas davantage demain.
- **Franchement, mais sans aplat.** Le §8 interdit le fond coloré sur les cartes, et le filet gauche
  appartient à l'identité du poste (§9). Le signal entre par **la pastille écrite** et par le
  **liseré de l'aperçu** qui passe à l'ambre — jamais par un fond, jamais par le filet d'identité.
- **Ce qui attend passe devant.** Là où plusieurs terminaux s'affichent côte à côte, celui qui
  attend une décision est **placé en tête** et **compté en en-tête**. Un signal qu'il faut chercher
  n'est pas un signal.
- **Les dernières lignes sont en JetBrains Mono** (§3), une ligne par ligne, sans repli : un aperçu
  qui change de hauteur à chaque rafraîchissement fait bouger la page qu'on survole du coin de l'œil.
- **Composant unique** : `app-terminal-preview` (`shared/terminal-preview/`), à deux densités —
  `card` (3 lignes, accueil de la Forge) et `tile` (6 lignes, vue de supervision). Aucun écran ne
  recompose l'aperçu à la main, aucun ne pose de couleur en ligne dessus.
- **On regarde, on n'écrit pas.** L'aperçu ne porte ni champ de saisie, ni bouton d'envoi : écrire
  dans une tuile est hors périmètre (F-76), et le terminal qui reçoit ce qu'on tape est à un clic.

---

## 13 — Un terminal en lecture seule (ajout F-83 / SF-83-01 et SF-83-02, 2026-09-12)

> **Aucune couleur nouvelle.** Cette section ne fait que dire **quelle surface existante** porte un
> terminal qu'on regarde sans y écrire, et **quel budget de chrome** l'entoure.

F-76 avait montré des **aperçus** — quelques lignes, dans une carte. F-83 montre **le terminal**,
avec le contenu réel de son flux. La règle est donc celle d'un terminal, pas celle d'une carte.

| Question | Registre | Palette | Support |
|---|---|---|---|
| *Est-ce bien un terminal ?* | **Surface de terminal** | §2 — `--cg-navy-2` (`#141D33`) | `app-atelier-terminal` `[readOnly]` |
| *Chez quel client suis-je ?* | **Identité** | §9 — dix tons dérivés du nom | Filet gauche + `app-host-badge` |
| *Est-ce que ça attend quelque chose de moi ?* | **Décision attendue** | §5 — « En attente » (`#FFF8E1` / `#F9A825`) | Mention écrite dans le flux + anneau de la tuile |

### Règles d'emploi — non négociables

- **Le fond d'un terminal en lecture seule est `--cg-navy-2`** (`#141D33`), et il est **vérifié par
  test**. *(Seule exception : la tuile du terminal Teams porte la surface Teams, §15 — SF-89-07.)* On doit *reconnaître* un terminal, pas découvrir un composant. Le jeton existe dans la
  table §2 : rien n'est ajouté à la palette.
- **§8 n'est pas contourné.** L'interdiction du « fond coloré » vise les **cartes** ; un terminal
  n'en est pas une, et il peint son fond depuis F-30. Une tuile de mosaïque **est** un terminal.
- **Un seul composant**, et c'est le terminal lui-même (`AtelierTerminalComponent` en `[readOnly]`).
  Aucun écran ne recompose une transcription à la main : deux rendus divergeraient à la première
  retouche.
- **Le chrome est un budget, pas une conséquence.** Là où plusieurs terminaux s'affichent ensemble,
  tout ce qui n'est pas du flux se réduit à **une ligne d'en-tête de page (24 px)** et **une ligne
  par tuile (20 px)**. Mesuré : **au moins 85 % de la hauteur utile revient aux flux** (90 % relevé
  à quatre tuiles sur 800 px), et c'est un **test** qui le tient.
- **On regarde, on n'écrit pas.** Un terminal en lecture seule ne porte ni champ de saisie, ni
  bouton d'envoi, ni bouton de décision. Ce qui attend une autorisation garde son **libellé écrit**
  (§12) et perd ses boutons : décider est un geste du terminal entier, à un clic.
- **Les composants Material portent l'encre CLAIRE de la charte sur le fond sombre** (ajout F-30 /
  SF-30-15). Sans jeton propre, un bouton Material prend les inks des écrans clairs et devient
  illisible sur le navy (libellé ~2,6:1, sélecteur `mat-button-toggle` ~1,0:1). Les jetons Material
  (`--mdc-*-button-*`, `--mat-standard-button-toggle-*`) sont donc redéfinis sous
  `.terminal-view:not(.terminal-view--teams)` sur des jetons **déjà définis** (§2) : encre `--cg-divider`
  ou `--cg-surface`, geste d'arrêt en `--cg-orange-2` — **aucune couleur nouvelle**. Le terminal Teams
  garde sa propre peau (§15). Un **îlot blanc** posé dans le terminal (page publiée §18, panneau de
  page) **réinitialise** ces jetons sur son encre foncée. Vérifié par test de contraste AA
  (`boutons-terminaux-lisibles.spec.ts`).

---

## 14 — La liaison Teams (ajout F-87 / SF-87-03, 2026-09-12)

> **Aucune couleur nouvelle, et aucun quatrième registre.** Cette section dit seulement quelles
> palettes **existantes** l'indicateur de liaison emploie — et pourquoi l'état « relié » n'en emploie
> aucune.

La barre du terminal porte un **indicateur de liaison Teams**. Il répond à une cinquième question —
*est-ce que le produit sait lire Teams en ce moment ?* — et il y répond **sans rien ajouter à la
palette**.

| Question | Registre | Palette | Support |
|---|---|---|---|
| *Chez quel client suis-je ?* | **Identité** | §9 — dix tons dérivés du nom | `app-host-badge` |
| *Où en est la mission ?* | **État de mission** | §5 — pastilles de statut | `app-mission-badge` |
| *Est-ce que ça vit maintenant ?* | **Vie** | **aucune** — encre de la surface | `app-live-badge` |
| *Est-ce que ça attend quelque chose de moi ?* | **Décision attendue** | §5 — « En attente » | `app-terminal-preview` |
| *Le produit sait-il lire Teams ?* | **Liaison** | **aucune**, ou §5 | `app-teams-link-badge` |

### Les trois états, et la palette de chacun

| État | Palette | Libellé écrit |
|---|---|---|
| relié | **aucune** — `currentColor`, comme §11 | « Teams relié » |
| navigateur non détecté | §5 `.badge--neutral` (`#F5F5F5` / `#64748B`) | « Teams : navigateur non détecté » |
| Teams a changé | §5 « En attente » (`#FFF8E1` / `#F9A825`), la palette de §12 | « Teams a changé » |

### Règles d'emploi — non négociables

- **Rien n'est ajouté à la palette.** L'état normal — relié — ne porte **aucune** couleur : il prend
  l'encre de la barre, exactement comme le signe de vie (§11). Les deux autres empruntent les
  pastilles de statut **déjà existantes** de §5. Un cinquième registre rendrait les quatre autres
  illisibles.
- **« Teams a changé » emprunte l'ambre de §12**, et c'est délibéré : c'est le seul état où quelque
  chose est réellement à faire côté produit, et où **plus aucun compte rendu ne sera produit** tant
  que ce ne sera pas fait. Un état qui bloque la production se lit comme tel.
- **Le libellé est toujours écrit.** Aucune entrée du composant ne permet de n'afficher que la
  pastille — même règle qu'en §10, §11 et §12.
- **L'indicateur ne porte AUCUNE action** : ni bouton, ni lien. C'est une fenêtre sur un état. La
  seule réparation possible — lancer le navigateur avec son port de débogage — appartient à
  l'utilisateur ; **la commande exacte est écrite dans l'infobulle**, jamais exécutée par un bouton
  qui ne pourrait pas tenir sa promesse.
- **Rien n'est affiché quand il n'y a rien à dire.** Sur un projet sans machine, ou sans runner
  connecté, l'indicateur **n'apparaît pas** : une pastille « navigateur non détecté » permanente
  serait du bruit sur un écran qui n'a jamais parlé de Teams.
- **Composant unique** : `app-teams-link-badge` (`shared/teams-link-badge/`). Aucun écran ne
  recompose l'indicateur à la main, aucun ne pose de couleur en ligne dessus.

---

## 15 — Le compte rendu dans le fil (ajout F-89 / SF-89-03, 2026-09-12 ; peau refaite SF-89-07 puis **SF-89-09**, 2026-09-14)

> **Aucun cinquième registre.** Cette section dit comment un **compte rendu** se lit dans un
> terminal — et pourquoi le basculement vers Teams est **chromatique, et rien d'autre**.
>
> **Le terminal Teams est un DOCUMENT CLAIR, opposé au terminal SOMBRE de la Forge.** SF-89-03 avait
> réduit le basculement à une police ; SF-89-07 avait ajouté une surface sombre, « Prune », qui
> restait confondue de loin avec la Forge. **SF-89-09 (2026-09-14) la remplace par « Papier »**, une
> surface **claire** (fond `#FAF8F3`) : les deux terminaux sont désormais opposés par la **seule
> couleur** — clair contre sombre. (Maquette `docs/features/F-89/maquette-peau-terminal-teams.html`.)
>
> **Correction du PO (2026-09-14)** : « quand j'ai demandé une différence entre les deux terminaux,
> je parle juste de la couleur. La police, la taille me vont. » **Police, taille et disposition sont
> donc IDENTIQUES à la Forge** — le passage en prose (police body) de SF-89-03 est **retiré** ; un
> test vérifie l'égalité des `font-family`/`font-size`/`line-height` des deux terminaux.

Le terminal Teams est un terminal comme les autres : même mécanique, même barre, mêmes gestes, **même
police et même taille que la Forge**. Ce qui change est **sa couleur de surface** et **ce qu'il
affiche** — des blocs riches (carte de réunion, moments, liste), qui gardent leur propre typographie.

### Le basculement est chromatique — et seulement chromatique

| | Terminal de projet / de poste (la Forge) | Terminal Teams (« Papier ») |
|---|---|---|
| Surface du flux | `--cg-primary` **sombre** (tuile : `--cg-navy-2`) | `--cg-terminal-teams-bg` `#FAF8F3` — **claire**, en tuile aussi |
| Bandeau, en-tête de tuile, code | fond de la surface / `--cg-navy-2` | `--cg-terminal-teams-bar` `#EFEAF9` (lavande), encre `--cg-terminal-teams-bar-ink` `#2B2250`, filet `--cg-terminal-teams-bar-rule` `#DCD3F0` |
| Filets (carte, sections, blocs) | `--cg-navy-2` | `--cg-terminal-teams-rule` `#E6E0D2` |
| Texte du flux | `--cg-divider` | `--cg-terminal-teams-text` `#2A2F3A` |
| Titres | `--cg-surface` | `--cg-terminal-teams-title` `#1F2430` |
| Texte secondaire | `--cg-text-secondary` | `--cg-terminal-teams-muted` `#5E6472` |
| Accent CHAUD : la demande, les gestes attendus | or/orange de charte | `--cg-terminal-teams-message` `#9A4A12` |
| Accent FROID : commandes, étapes, liens, diffs | or/orange de charte | `--cg-terminal-teams-step` `#4B3F8F` |
| Cartes et blocs | — | `--cg-terminal-teams-card` `#FFFFFF`, filet `#E6E0D2` |
| Échec (diff retiré, publication échouée) | `--cg-error` | `--cg-terminal-teams-error` `#C62828` |
| Ajout (diff ajouté) | `--cg-success` | `--cg-terminal-teams-add` `#166F38` |
| Barre : libellé à côté du client | nom du projet | **« Conversations Teams »** |
| Police et taille du flux | `--cg-font-mono`, 13 px / 1,6 | **identiques** (SF-89-09) |
| Blocs | texte uniquement | texte **+** carte, moments, liste |

**Pourquoi une surface, et pas un registre.** La charte porte quatre registres — identité (§9),
mission (§10), vie (§11), décision attendue (§12) — et §14 a posé la règle : *un cinquième rendrait
les quatre autres illisibles*. La surface « Papier » **n'en est pas un** : elle ne signale aucun
état, elle dit **dans quel outil on est**, comme le fond navy dit « terminal ». Les registres s'y
posent **avec leurs palettes inchangées** : la couleur d'identité du client, les pastilles de
mission, le signe de vie, l'ambre de l'attente, l'indicateur de liaison.

**Pourquoi clair.** Un violet sombre restait un terminal sombre, de même silhouette que la Forge à
distance ; c'est le constat du PO en production. Le **clair** oppose les deux terminaux au premier
regard, par la **luminance** — et « Papier » (crème chaud + lavande) le fait **sans rappeler la
marque Microsoft**.

**Pourquoi les accents changent.** Sur la Forge, l'or et l'orange de charte signent la demande, les
gestes et la structure des diffs ; sur le fond clair ils tombent sous l'AA (~2,2:1). Ils sont donc
repris par les **deux accents « Papier »** — chaud `--cg-terminal-teams-message` et froid
`--cg-terminal-teams-step` —, et le rouge/vert d'état par les couleurs de charte **approfondies**
pour le clair. **Les registres, eux, ne changent pas : seule la surface, et ce qui s'y pose, change.**

### Règles d'emploi de la surface — non négociables

- **Bornée.** Les jetons `--cg-terminal-teams-*` ne s'emploient **que** sous `.terminal-view--teams`,
  dans la carte de réunion (qui n'existe que là) et sur une tuile Teams de la mosaïque
  (`.mosaique__tile--teams`). **Aucun autre terminal ne change**, et des tests le vérifient.
- **Même police que la Forge.** Le flux et la barre gardent les `font-family`, `font-size` et
  `line-height` de la Forge (correction du PO du 2026-09-14) ; seuls les blocs riches ont leur propre
  typographie, sans équivalent dans la Forge. Un test compare les deux terminaux.
- **L'AA sur tout ce que le terminal écrit.** Chaque texte que le terminal pose sur la surface (fond,
  bandeau, carte) tient **≥ 4,5:1** (3:1 pour un grand titre ou une icône). **Automatisé** :
  `terminal-teams-peau.spec.ts` balaie le DOM d'un terminal Teams chargé et calcule chaque contraste
  sur les couleurs calculées. Une **pastille de statut/identité de charte** (§5, §9, §12) garde sa
  palette : sur un fond clair elle ne s'en détache pas plus que sur n'importe quel écran blanc du
  produit, et sa lisibilité interne est une affaire de charte, à l'échelle du produit (l'écart §5
  « En attente » reste signalé). La règle du fond clair n'est **pas** celle du fond sombre « Prune »,
  où un badge pâle ressortait tout seul.
- **Les boutons Material sans encre propre** reçoivent leurs jetons de la surface
  (`--mdc-text-button-label-text-color`, `--mdc-outlined-button-*`, `--mat-standard-button-toggle-*`).
- **Une tuile Teams est le terminal Teams** : le même composant reçoit `[teamsTerminal]`, et la
  mosaïque le sait par `teamsTerminal` du registre (`GET /api/terminals/live`).

### Le bloc lui-même

| Élément | Registre | Palette |
|---|---|---|
| Le bloc | **carte de la surface Teams** | `--cg-terminal-teams-card` `#FFFFFF`, filet `--cg-terminal-teams-rule` `#E6E0D2` |
| Titre du bloc | Space Grotesk 600, 18 px | encre `--cg-terminal-teams-title` |
| Titre de section | Inter 600, 14 px, filet sous le titre | encre `--cg-terminal-teams-title`, filet `--cg-terminal-teams-rule` |
| Ligne | Inter 400, 14 px | encre `--cg-terminal-teams-text` |
| Source d'une ligne (auteur, heure, certitude, lien) | 12 px | `--cg-terminal-teams-muted`, lien `--cg-terminal-teams-step` |
| Heures et identifiants | `--cg-font-mono` | — |

### Règles d'emploi — non négociables

- **Un terminal de projet reste textuel pour toujours.** Une sortie de commande est exactement ce que
  la machine a répondu, jamais une carte. *(Amendé par F-109, §18 : le bloc « Page publiée », document
  rendu par l'agent et non sortie de commande, est admis dans tous les terminaux.)* Les blocs riches n'existent que dans le terminal Teams —
  et un bloc qui y arriverait malgré tout est rendu **en texte**, jamais masqué : masquer ferait
  disparaître une information sans le dire. Trois verrous le tiennent (deux côté gateway, un ici),
  chacun sous test.
- **Chaque ligne porte son auteur, son heure, et un lien vers son message.** Une affirmation qu'on ne
  peut pas ouvrir d'un clic n'a pas sa place dans un compte rendu. Les liens s'ouvrent dans un
  nouvel onglet, `rel="noopener noreferrer"`.
- **Ce qui est incertain se lit comme incertain — par la TYPOGRAPHIE.** Italique, et la mention
  « à confirmer » **écrite en toutes lettres**. **Aucun pictogramme d'avertissement, aucune couleur
  d'alerte** : un triangle jaune dirait « danger » là où la ligne dit seulement « je l'ai déduit ».
  Un test vérifie qu'aucune icône n'apparaît dans une carte.
- **Jamais un score, jamais un pourcentage.** Deux mots, et rien d'autre — « explicite » ou
  « à confirmer ». Un chiffre donnerait une apparence de mesure à une interprétation. Le champ
  n'existe pas dans le modèle, et un test parcourt les schémas d'outils pour qu'il ne réapparaisse
  jamais.
- **La densité d'un compte rendu, pas d'un tableau de bord.** Pas de cadres imbriqués, pas de
  pastilles, pas de colonnes de chiffres. Une hiérarchie de trois niveaux — titre, section, ligne —
  et **ce qu'on attend du lecteur en premier** : « qu'est-ce qu'on attend de moi » doit sauter aux
  yeux en trois secondes, **sans faire défiler**.
- **Ce qui a été lu et ce qui ne l'a pas été sont TOUJOURS visibles, jamais repliés.** En pied de
  bloc, en texte secondaire — mais présents sans un geste : *un trou qu'il faut déplier est un trou
  qu'on ne voit pas*. Une liste de manques vide se lit « aucun manque signalé », **jamais** « tout a
  été lu ».
- **L'image d'un moment est posée À CÔTÉ de la phrase**, jamais en galerie de bas de page : c'est
  l'alignement qui fait la valeur. Un moment **sans image reste un moment** — la phrase et l'heure
  suffisent ; une image qui ne charge pas **le dit**, à sa place.
- **Une image s'agrandit d'un clic — et c'est le geste de §13**, celui de la mosaïque
  (F-83 / SF-83-03), qu'on n'invente pas deux fois : un clic agrandit, un second rend l'image à sa
  place, **Échap** ferme. C'est un **état d'écran**, jamais une adresse. Le libellé du bouton dit
  **l'état** (« Agrandir l'image de 14:32 »), jamais une icône seule.
- **Le point d'entrée est un bouton de carte, comme les autres.** « Terminal Teams » vit à côté de
  « Terminal du poste », avec la même apparence et la même pastille de vie (§11). **Sans le droit, il
  n'y a pas de bouton** — ni grisé, ni menant à un refus : un bouton qui mène à un 403 n'est pas une
  porte, c'est un piège.

### Quand Teams échoue, ça se voit, et le repli est un choix (ajout F-89 / SF-89-11, 2026-09-15)

> **La couleur porte l'information, pas seulement le texte.** Quand une lecture Teams ne rend rien
> d'exploitable **après réseau ET écran** (SF-89-06), un **bloc d'échec coloré** est posé dans le fil,
> et le repli sur le projet devient un **choix explicite** de l'utilisateur — jamais un réflexe
> silencieux de l'agent.

- **Le bloc « Teams n'a pas pu être lu » (`.teams-read-failed`).** Un bloc de la surface (fond
  `--cg-terminal-teams-card`, filet gauche épais), display-only. Sa **couleur** dit la gravité, et
  c'est délibérément la seule chose qui la dise :
  - **Attention (ambre §12)** — jeton **`--cg-terminal-teams-warn` `#8A5200`** (l'ambre de charte
    `#F9A825` **approfondi** pour tenir l'AA sur le papier, où il tombe à ~1,8:1) : *rien servi*,
    *contenu non reconnu*, *écran changé* — la lecture peut repartir d'un geste.
  - **Liaison rompue (rouge §5)** — jeton existant **`--cg-terminal-teams-error` `#C62828`**, via le
    modificateur `.teams-read-failed--broken` : *session Microsoft expirée*, *liaison non établie*.
  - Le **motif exact** est écrit, avec le geste qui débloque, et **deux actions** seulement :
    **Réessayer** (relance la lecture Teams) et **Chercher dans le projet à la place** (autorise le
    repli). Tant que l'utilisateur n'a pas choisi, l'agent ne répond pas depuis le projet (tenu côté
    gateway).
- **Le bandeau « réponse basée sur le projet, pas sur Teams » (`.teams-fallback-banner`).** Posé en
  tête d'un tour de repli autorisé, dans l'**ambre** de l'attention : une réponse de Teams et une
  réponse de repli ne se ressemblent jamais, **à la couleur** autant qu'au texte.
- **Aucune couleur hors charte, et l'AA automatisé.** Le seul ajout est `--cg-terminal-teams-warn`,
  l'ambre §12 approfondi ; le balayage de contraste de `terminal-teams-peau.spec.ts` couvre le jeton
  **et** les blocs rendus (ambre et rouge). Aucun pictogramme d'alerte : la couleur suffit.

---

## 16 — La Forge : colonne et détail (ajout F-98, 2026-09-13)

> **Aucune couleur nouvelle.** La Forge refondue range ce qui existait ; tout vient de §2, §5, §9,
> §10, §11 et §12. Maquette validée : `docs/features/F-98/maquette-forge-refondue.html`. Les
> dimensions de la maquette sont **arrondies à la grille de 4 px** (§6) : 290 → 288, 34 → 32, 9 → 8.

La Forge était une pile de cartes : chaque poste empilait onze blocs, et la page grandissait en
*postes × (blocs + projets)*. Elle devient un **maître–détail** : une colonne des postes, un seul
poste ouvert.

### Le bandeau de la flotte

- **Une ligne**, surface `#FFFFFF`, filet bas `--cg-divider`. Titre « Forge » en Space Grotesk 600.
- Trois faits, en texte secondaire avec le **chiffre en encre principale** : postes en ligne (point
  `--cg-success`), **autorisations qui attendent** (point et chiffre ambre §12 `#F9A825`, affiché
  seulement s'il y en a), terminaux vivants « *n* / 4 » **et** la phrase de ce qu'ils engagent (§11).
- À droite : les portes de la Forge (`mat-stroked-button`), « Rafraîchir » en `mat-icon-button`, et
  « Connecter un poste » en action principale (`mat-flat-button color="primary"`).

### La colonne des postes (`app-forge-rail`)

| Élément | Règle |
|---|---|
| Colonne | **288 px**, surface `#FFFFFF`, filet droit `--cg-divider` ; pleine largeur sous 820 px |
| Filtre | champ de recherche natif, fond `--cg-bg`, filet `--cg-divider`, rayon 8 px, filet `--cg-accent` au focus |
| Titre de groupe | JetBrains Mono 11 px, capitales espacées, `--cg-text-secondary` |
| Ligne de poste | grille *pastille 32 px · nom et statut · compte*, rayon 8 px, survol `--cg-bg` |
| Pastille | `app-host-badge` (§9), jamais recomposée ; « Hébergé » : icône `cloud` sur le gris §5 `#F5F5F5` |
| Statut | point 8 px (`--cg-success` en ligne, `--cg-divider` sinon) **et** le libellé daté écrit (F-97) |
| Ligne ouverte | fond `--cg-bg` et **filet gauche de 4 px de la couleur du poste** (`solid` §9) — un filet, jamais un fond ; gris `--cg-text-secondary` pour « Hébergé » |
| Attente | pastille §5 « En attente » (`badge--warning`) écrite « *k* attend » à la place du compte |
| Compte | nombre de projets en JetBrains Mono 12 px ; « *k* projet(s) trouvé(s) » quand le filtre ne retient le poste que par ses projets |

### Le poste ouvert : en-tête et onglets

| Élément | Règle |
|---|---|
| Surface | le détail est posé **sur le fond de page** : ni carte, ni filet d'appartenance — l'identité entre par la pastille et le filet de la ligne ouverte |
| En-tête | `app-host-badge` `lg` (48 px), nom en Space Grotesk 700 20 px ; dessous, en 12 px secondaire : état de mission (§10), pastille de présence écrite (`badge--success` « En ligne » / `badge--neutral` « Hors ligne », « Jamais connecté »), racine et interpréteur en JetBrains Mono encre principale, « vu il y a … » |
| Actions | à droite, `mat-stroked-button` : Terminal du poste, « Ouvrir dans la Vigie » (si droit Teams et client activé dans la Vigie — F-106, le terminal Teams y a déménagé), menu « ··· » (« Activer dans la Vigie », gestes destructifs, jamais en accès direct) |
| Onglets | texte 14 px 500 `--cg-text-secondary`, actif en encre principale avec **filet bas de 2 px `--cg-orange`** ; filet de la barre `--cg-divider` |
| Résumé d'onglet | fait chiffré en JetBrains Mono 11 px sur `--cg-bg` (« 4 », « 12 faits », « hors ligne ») ; **état** en pastille §5 : « à appliquer » `badge--warning`, « à corriger » `badge--error` |

### Les projets en grille (`app-forge-project-tile`)

| Élément | Règle |
|---|---|
| Grille | `repeat(auto-fill, minmax(232px, 1fr))`, écart 12 px ; tri segmenté *Actifs d'abord · A → Z · Récents* (filet `--cg-divider`, option active sur `--cg-bg`) |
| Tuile | surface `#FFFFFF`, bordure 1 px `--cg-divider`, **rayon 8 px** (9 dans la maquette), ~150 px de haut ; **aucune couleur d'identité** : la tuile vit sous l'en-tête de son poste |
| Contenu central | **un seul** : l'attente (§12) › l'aperçu des dernières lignes › « Au repos · dernier tour … » en 12 px secondaire. L'attente et l'aperçu passent par `app-terminal-preview`, **jamais recomposés** — la maquette dessinait un aperçu sombre ; c'est le composant unique du §12 qui fait foi |
| Attente | **filet ambre** `#F9A825` et anneau de 4 px `#FFF8E1` (§5 « En attente ») — un filet, jamais un fond |
| Pied | « Actif » (`badge--success`), dernier outil daté, « Ouvrir → » en `mat-button` compact |
| Tuile fantôme | pointillés 1 px `--cg-divider`, rayon 8 px, texte secondaire, compte en encre principale, « Parcourir » en `mat-stroked-button` |

### Voir travailler (`/forge/voir`)

- **Une porte** dans le bandeau de la Forge, « Voir travailler » (`mat-stroked-button`, icône
  `grid_view`) ; plus de bouton « Mosaïque ».
- **Une barre d'une ligne** au-dessus de la densité : surface `#FFFFFF`, filet bas `--cg-divider`,
  « ← Forge » en 13 px secondaire, titre Space Grotesk 600 18 px, sélecteur segmenté **Aperçus · Flux
  entiers** (filet `--cg-divider`, rayon 8 px, **option active en `--cg-orange` sur texte blanc** — le
  geste de marque, §2). La densité en dessous garde **son** chrome : la mosaïque reste un mur navy qui
  prend toute la hauteur (§13).

### Règles d'emploi — non négociables

- **L'ordre dit l'urgence.** *À regarder* (une autorisation attend) › *En ligne* › *Hors ligne* ›
  *Sans machine* › *Missions clôturées* (repli fermé au départ, §10 « se ranger sans disparaître »).
  Un groupe vide n'est pas rendu.
- **Un seul poste ouvert**, désigné par l'URL `/forge/:hostRef`. La couleur d'identité entre par la
  pastille et le filet de la ligne ouverte ; elle ne qualifie jamais un état.
- **Le statut date, il n'affirme pas** : « En ligne · vu il y a 12 s », « Hors ligne · vu il y a
  18 min », « Jamais connecté » — jamais « Connecté » seul.
- **Les textes disent ce qu'on voit et ce qu'on peut faire**, jamais la mécanique : « Poste hors
  ligne : la carte sera lue à la prochaine connexion. », pas « la carte n'a pas été lue : lancez le
  runner, puis Rafraîchir ».
- **Téléphone (< 820 px)** : `/forge` montre la colonne plein écran, `/forge/<id>` le détail plein
  écran avec un lien « ← Postes » (13 px secondaire) ; la même URL sert les deux tailles.

### La Vigie emploie la même forme (ajout F-106 / SF-106-02, 2026-09-13)

- **Aucune forme ni couleur nouvelle.** Le bandeau, la colonne (`app-forge-rail`, avec les mots
  « Clients », « Filtrer les clients », « Ajouter un client ») et l'en-tête à onglets viennent de
  `postes/_forge-layout.scss`, **employé** par les deux écrans, jamais recopié.
- Bandeau « Vigie » : clients en ligne, **relances dues** (point et chiffre ambre §12, seulement s'il y
  en a), sujets bloqués, synchro en mots. La pastille d'attente de la colonne dit « *k* relance(s) ».
- Onglets **Radar · Conversations · Réunions · Personnes** ; un onglet sans contenu encore porte un
  **état vide explicite** (surface blanche, filet pointillé `--cg-divider`, icône `--cg-accent`).
- **En-tête du client** : la liaison Teams (`app-teams-link-badge`, §14) quand le client a un terminal
  Teams et une machine en ligne ; onglets Conversations et Réunions : la porte « Ouvrir la
  conversation » (F-106 / SF-106-03).
- **Un espace non souscrit** (F-106 / SF-106-05) ouvre `app-space-pitch` : carte blanche centrée
  (760 px max, filet `--cg-divider`, rayon 12 px), icône d'espace `--cg-orange`, titre Space Grotesk
  700 24 px, trois points sur `--cg-bg`, et l'essai en pied — « J'ai un code d'essai »
  (`mat-flat-button color="primary"`) et « Voir les formules » (`mat-stroked-button`). **Aucun
  montant** ; jamais un message d'erreur.
- **Une personne de l'annuaire n'a pas de ton d'identité** : les dix tons du §9 restent réservés aux
  machines ; elle porte l'icône `person` en texte secondaire.

---

## 17 — Le Radar (ajout F-102, 2026-09-13)

> **Aucune couleur nouvelle.** L'onglet Radar d'un client de la Vigie range des états et des engagements
> avec les palettes de §2, §5 et §12 — et **une seule exception bornée** : le bleu du §9 index 0 pour ce qui
> est neuf ou à confirmer, décidée au cadrage validé (`docs/features/F-99/CADRAGE-le-radar.md` §8). Maquette :
> `docs/features/F-99/maquette-radar.html` ; ses couleurs hors charte (`#B85E22`, `#B7791F`, `#B42318`,
> `#EAF1F8`) sont **remplacées** par les jetons ci-dessous.

| Question | Registre | Palette | Support |
|---|---|---|---|
| *Où en est ce sujet ?* | **État de sujet** | §5, et §9 index 0 pour « nouveau / clos ? / se réveille » | pastille `.radar-state--*` (`RadarColumnsComponent`) |
| *Qu'est-ce qui presse ?* | **Dû** | §2 `--cg-orange` en **filet** | filet gauche 4 px de l'élément, filet de la tuile de compteur |
| *Qu'a-t-il lu ?* | **Couverture** | §2 `--cg-success` (✓), §12 ambre `#F9A825` (!) | lignes par source, manques, avertissement en tête |
| *D'où vient ce fait ?* | **Source d'une preuve** | **aucune** — icône en texte secondaire | icône Material + « dans « *sujet* » » + moment |

### Les états de sujet

| État | Libellé écrit | Palette |
|---|---|---|
| `ADVANCING` | « avance » | §5 succès `#E8F5E9` / `--cg-success` |
| `WAITING` | « en attente » | §5 attente `#FFF8E1` / `#F9A825` (§12) |
| ouvert, muet depuis 7 jours ou plus | « silencieux *n* j » | §5 attente |
| `BLOCKED` | « bloqué » (jamais « silencieux ») | §5 erreur `#FFEBEE` / `--cg-error` |
| `DORMANT` | « en sommeil » | §5 neutre `#F5F5F5` / `--cg-text-secondary` |
| `CLOSED` | « clos » | §5 neutre |
| `NEW` | « nouveau » | **§9 index 0** : encre `#386599` sur teinte `#E7EFF9` |
| `CLOSE_PROPOSED` | « clos ? » | **§9 index 0** |
| clos qui se réveille | « se réveille » | **§9 index 0** |

### Les sources

| Source | Icône Material |
|---|---|
| message Teams (`TEAMS_MESSAGE`), conversation | `forum` |
| canal d'équipe | `tag` |
| réunion Teams (`TEAMS_MEETING`) | `videocam` |
| enregistrement déposé (`LOCAL_RECORDING`) | `mic` |
| nouvelle de l'utilisateur (`USER_NOTE`) | `edit_note` |
| courriel collé (`PASTED_MAIL`) | `mail` |

### Règles d'emploi — non négociables

- **Le bleu du §9 index 0 est une pastille d'état, jamais un filet ni une surface.** Il dit « neuf ou à
  confirmer » et rien d'autre ; l'identité d'un poste garde sa pastille d'initiales (`app-host-badge`) et le
  filet de sa ligne ouverte. Le couple encre sur teinte est celui dont `host-identity.spec.ts` prouve déjà
  le contraste AA.
- **Ce qui est dû entre par un filet orange de 4 px**, jamais par un fond ni par une encre orange sur du
  texte (contraste) : l'élément d'une colonne, la tuile « à faire par moi » ou « relances dues » non nulle.
  Le chiffre reste en encre principale.
- **Il dit ce qu'il n'a pas lu, en tête** : une couverture partielle, échouée, rattrapée, ancienne ou absente
  s'écrit **avant** les phrases du résumé, avec la pastille §5 « Couverture incomplète » et un filet ambre ;
  les manques (fil, statut, détail, geste) sont **toujours visibles, jamais repliés** (même règle qu'au
  §15).
- **La certitude en toutes lettres** : un `probable` porte la pastille neutre « probable » et se lit comme une
  **question** (« Rédiger la note DSI ? », *C'est moi* / *Pas moi*). **Jamais un score, jamais un
  pourcentage.**
- **Une preuve se rend en une ligne** : icône de source, « dans « *sujet* » » (lien vers le sujet), le moment
  (« hier 14:32 », « 12 sept. »), et *Ouvrir la source* quand elle a un lien profond (nouvel onglet,
  `rel="noopener noreferrer"`).
- **Une personne est écrite, jamais colorée** : pas de pastille d'initiales pour un collègue du client
  (écart assumé avec la maquette ; §16, ajout F-106).
- **Les seuls boutons portent sur l'état** : *Fait* / *Reçu*, *Reporter*, *Pas moi*, *C'est moi*, *Clore*,
  *Rouvrir*, *Laisser clos*, en `mat-stroked-button` / `mat-button` compacts ; chaque geste propose
  **Annuler** dans sa snackbar. Aucun bouton n'écrit dans Teams.
- **« *k* à traiter »** (ce qui réclame un geste) : pastille §12 `badge--warning` sur l'onglet Radar et fait
  du bandeau de la Vigie ; la colonne des clients garde « *k* relance(s) ».
- **Téléphone** : sous 860 px, résumé puis couverture empilés ; sous 1020 px, deux colonnes, *Sujets en cours*
  en premier sur toute la largeur ; sous 640 px, une colonne, *À faire par moi* d'abord ; les gestes passent
  à la ligne, jamais de défilement horizontal.

---

## 18 — La page publiée (ajout F-109 / SF-109-03, 2026-09-13)

> **Amendement à §15, tranché le 2026-09-13** (le PO a délégué le choix) : *les sorties de commande
> restent textuelles pour toujours* ; une **page publiée** n'est pas une sortie de commande, c'est un
> **document rendu par l'agent** — son bloc est **admis dans tous les terminaux** (projet, poste, Teams,
> tuile). Les cartes, moments et listes de §15 restent, eux, propres au terminal Teams.

**Aucune couleur nouvelle.**

| Élément | Registre | Palette |
|---|---|---|
| Le bloc « Page publiée — titre » | surface de carte, comme §15 | `--cg-surface`, encre `--cg-text-primary` |
| Titre du bloc | Space Grotesk 600, 18 px | — |
| Version, « privée » | 12 px | `--cg-text-secondary` |
| Vignette | la page réduite au quart (320 × 200), filet | `--cg-divider`, fond `--cg-bg` |
| *Ouvrir* | `mat-flat-button color="primary"` | — |
| *Plein écran* | `mat-stroked-button` | — |
| Panneau à droite | surface, filet gauche, ombre du header | `--cg-surface`, `--cg-divider` |

### Règles d'emploi — non négociables

- **Une page ne s'affiche que dans le bac à sable** : `iframe sandbox="allow-scripts allow-popups"`, jamais
  `allow-same-origin`, `allow-forms` ni `allow-top-navigation`. **Un seul composant** la produit
  (`app-page-frame`) ; aucune autre `iframe` de page n'est admise.
- **La vignette est inerte** : ni focus, ni clic, ni lecteur d'écran — le geste est sur les boutons.
- **Ouvrir est un état d'écran** (panneau à droite, Échap ferme), **Plein écran un nouvel onglet** : le tour
  vit dans le flux du terminal, le quitter le tuerait.
- **En lecture seule, la vignette sans boutons** (§13) : on n'agit pas depuis une tuile.
- **Une page illisible le dit** (« Aperçu indisponible ») : le bloc ne disparaît pas.
- **Partager commence par l'avertissement** (F-109 / SF-109-05) : « Cette page contient peut-être des données de
  votre client ; vérifiez qu'il autorise leur diffusion. » — sur fond `--cg-bg`, sans couleur d'alerte ; *Créer le
  lien* reste inactif tant que « J'ai vérifié » n'est pas cochée. Le lien s'affiche **une fois**, avec *Copier*.
  L'écran public `/p/:token` n'a qu'un bandeau blanc sobre (logo, « Page partagée ») au-dessus du bac à sable.
- **Ce qui est dans la page n'est pas la charte de l'application** : la page suit la charte du client ou du
  projet (guide de conception de l'agent) ; ce qui l'entoure suit celle-ci.

---

## 19 — La Vitrine des clients (ajout F-124 / SF-124-05, 2026-09-17)

> **Deux ajouts charte CONTRÔLÉS et BORNÉS**, décidés au cadrage de la maquette A « Vitrine » validée
> par le PO (`docs/features/F-124/design/maquette-A-vitrine.html`) : une **police display** pour les
> gros chiffres monétaires, et un **or-encre** qui tient l'AA sur blanc. Rien d'autre n'est ajouté ;
> tout le reste vient de §2. Écran : `/forge/clients` (`MesClientsComponent`).

L'écran **met en valeur** le revenu par client déjà produit par F-124 (SF-124-02) — un **bandeau
« fierté »** (total tous clients, sur navy) et de **grandes cartes clients**. Il ne calcule rien de
neuf : les jours travaillés sont l'**inverse d'affichage** de `cumul = jours × TJM`, jamais recomptés.

### Les deux ajouts, et leur borne

| Ajout | Jeton | Emploi **exclusif** | Pourquoi |
|---|---|---|---|
| Police display | `--cg-font-display: 'Fraunces', Georgia, serif` | **Uniquement** les gros chiffres monétaires de la Vitrine (total du bandeau, revenu par carte). | Le §8 borne les polices à trois ; l'identité « premium » de la maquette repose sur une serif de titraille. Fallback serif : rien ne casse sans Fraunces. Chargée avec les autres Google Fonts (`index.html`). |
| Or-encre | `--cg-gold-ink: #8A5200` | **Doré COMME TEXTE sur surface claire** (ex. symbole monétaire des cartes). | L'or de marque `--cg-accent` (`#C9973A`) tombe à ~2,6:1 sur blanc et **échoue l'AA**. `#8A5200` est ce même or **approfondi** (≥ 4,5:1 sur blanc), à la manière de `--cg-terminal-teams-warn`. L'or clair (`--cg-accent` / `--cg-accent-2`) reste pour le **doré sur navy** et les emplois **décoratifs** (liseré, dégradés). |

### Règles d'emploi — non négociables

- **Aucune couleur nouvelle en dehors de l'or-encre.** Navy `--cg-primary`, or `--cg-accent`/`--cg-accent-2`,
  fond `--cg-bg`, surface `--cg-surface`, filet `--cg-divider`, succès `--cg-success`, encres `--cg-text-*` :
  tout est de §2. Le bandeau est un **dégradé navy** (`--cg-primary` → `--cg-navy-2`), pas un aplat neuf.
- **L'AA est tenu et prouvé.** Or (`--cg-accent-2`) sur navy en **grand texte** (total display) ≥ 3:1 ; or-encre
  (`--cg-gold-ink`) sur blanc ≥ 4,5:1. Vérifié par `frontend/src/app/forge-clients/client-showcase.spec.ts`.
- **La pastille d'identité passe par `app-host-badge` (§9)**, jamais recomposée — l'avatar à dégradé navy de
  la maquette est **remplacé** par la pastille de charte, dont le contraste est déjà prouvé pour chaque ton.
- **Le statut DATE, il n'affirme pas (§16, F-97)** : « En ligne · vu il y a … » / « Hors ligne · vu il y a … » /
  « Jamais connecté » — jamais « Connecté » nu, contrairement à la maquette.
- **Le liseré or à gauche des cartes est DÉCORATIF** : la couleur ne porte aucune information (le §8 interdit le
  fond coloré sur les cartes ; ce filet n'est pas un fond, et n'est pas non plus le filet d'identité §9).
- **Le badge Déclaré / Partiellement estimé emprunte §5** : succès (`badge--success`) et attente (`badge--warning`),
  libellé toujours écrit. Aucun registre de plus.
- **Bornée à cet écran** : `--cg-font-display` et `--cg-gold-ink` n'ont **aucun autre emploi** dans le produit.

---

## 20 — La carte vivante (ajout F-173, 2026-10-04)

> **Aucune couleur nouvelle** (cadrage F-173, D3). Tout vient de §2 ; cytoscape.js dessine sur un
> canevas et relit les jetons `--cg-*` de la page (repli : les hex de §2).

| Élément | Règle |
|---|---|
| Bascule *Plan · Liste · Fichiers* | segmenté, filet `--cg-divider`, rayon 8 px, option active sur `--cg-bg` en encre principale (comme le tri des tuiles §16) |
| Ressource | fond `--cg-surface`, filet 2 px `--cg-navy`, nom en Inter 12 px `--cg-text-primary` — **toujours écrit** |
| Ressource qui en contient d'autres | aplat `--cg-navy`, texte `--cg-surface` (on peut y entrer) |
| Groupe par type | filet double `--cg-divider`, libellé « Comptes AWS · 42 » |
| Piège | filet 3 px `--cg-error` **et** « ⚠ n pièges » écrit sous le nom |
| Fait périmé (> âge de confiance F-139) | opacité 0,55, filet pointillé `--cg-text-secondary`, « périmé » écrit en vue Liste |
| Sélection | filet 4 px `--cg-accent` — c'est un geste (§2) |
| Cadre (niveau 2) | fond `--cg-bg`, filet `--cg-divider`, titre JetBrains Mono 11 px `--cg-text-secondary` |
| Lien | trait 1,5 px `--cg-text-secondary`, nature écrite sur le lien (Inter 10 px) |

### Règles d'emploi — non négociables

- **La forme dit le type, le nom reste écrit** : plateformes en rectangle arrondi, accès / proxy /
  hôtes / jetons en losange, équipes en ellipse, identifiants en étiquette. La couleur ne porte
  jamais seule l'information.
- Les **tons d'identité §9** ne qualifient pas une ressource de la carte : ils restent réservés au
  poste (pastille de l'en-tête).
- **Téléphone (< 768 px)** : pas de canevas, la vue Liste (mêmes niveaux, même fil d'Ariane).
- La vue Liste est l'équivalent accessible du plan : chaque nœud y figure.

---

## 21 — Les encres du terminal sombre (ajout F-223 / SF-223-02, 2026-10-31)

Le terminal de projet a un fond `--cg-primary` `#1A3A5C`. Les encres des écrans clairs y tombent sous
l'AA (4,5:1) : texte secondaire `--cg-text-secondary` 2,66:1, succès `--cg-success` 4,05:1, erreur
`--cg-error` 2,34:1, titre hérité `--cg-text-primary` 1,24:1. Sur ce fond, et seulement sur lui :

| Rôle | Jeton | Valeur | Contraste sur `--cg-primary` |
|---|---|---|---|
| Texte principal | `--cg-divider` | `#E0E4EA` | 9,12:1 |
| Texte secondaire (phases, cadenas, Vérifier / Retour arrière / Preuve, statut, risque) | `--cg-terminal-ink-2` | `#B8C2CF` | 6,46:1 |
| « fait », phases passées, « validé » | `--cg-terminal-success` | `#4CC38A` | 5,26:1 |
| Risque externe, échec d'étape | `--cg-orange-2` | `#F0954F` | 5,05:1 |
| Bouton grisé | libellé `--cg-terminal-ink-2`, fond `--cg-divider` à 12 % | — | lisible |

**Îlot clair** : un panneau blanc posé sur le terminal (tableau des chantiers, attentes, bilan) porte la
classe globale `.cg-light-island`, qui remet les encres Material des écrans clairs ; sinon il hérite des
libellés clairs du terminal (« blanc sur blanc », ≈ 1,0:1).

**Boutons pleins sur le terminal sombre (SF-223-03, 2026-11-01)** : fond or `--cg-accent` inchangé, libellé
**navy `--cg-navy` `#0B1020`** (7,19:1 ; le blanc faisait 2,63:1 et `--cg-primary` ne fait que 4,42:1). Posé sur
`.mat-mdc-unelevated-button` / `.mat-mdc-raised-button` sous `.terminal-view` (hors peau Teams), dans `styles.scss`.
Sur ce fond, une couleur en dur (`#9FB0C4`, `#F9A825`, `#5FD08F`) n'est plus admise : `--cg-terminal-ink-2`,
`--cg-orange-2`, `--cg-terminal-success`.

**Hors périmètre, signalé** : le blanc sur or des boutons pleins HORS terminal (2,63:1) reste un point de
charte, non tranché ici.

---

## 22 — Jarvis : constellation et scènes (ajout F-234 / SF-234-03, 2026-11-01)

L'écran `/jarvis` (F-231) est **navy** (dégradé `--cg-navy-2` → `--cg-navy`). La constellation et les scènes n'y
ajoutent **aucune couleur** :

| Élément | Rendu | Jeton | Contraste (texte) |
|---|---|---|---|
| Nœud au repos (sujet) | point | `--cg-cream` à 35 % | — (forme) |
| Sujet courant | point plus franc + nom | `--cg-cream` à 80 % | ≥ 12:1 |
| Client | rond liseré, nom | `--cg-navy-2` + liseré `--cg-cream` ; courant : liseré plein, nom gras | crème/`--cg-navy-2` 14,6:1 |
| Client déconnecté | même forme, atténuée | opacité 0,55 | — |
| Nœud cité | forme pleine | `--cg-accent` | — (forme) |
| Nom en surbrillance, fil d'Ariane (dernier maillon) | texte gras | `--cg-orange-2` | 7,3:1 sur `--cg-navy-2`, 8,2:1 sur `--cg-navy` |
| Fil lumineux nœud → orbe | trait 0,6 | `--cg-orange-2` à 80 % | — |
| Anneau qui pulse (un appel d'outil) | cercle | `--cg-accent` | — |
| Scène (carte) | fond `--cg-navy-2` à 70 %, liseré crème 18 % ; autorisation : liseré `--cg-accent` | — | titre crème |
| « Montrer » (SF-234-13) : poste connecté | halo (anneau) autour du client montré, et note écrite « connecté » | `--cg-terminal-success` (§21) | — (forme + note) |
| « Montrer » : poste déconnecté | halo pointillé éteint, note « déconnecté » | `--cg-cream` à 30 % | — |
| « Montrer » : le reste | estompé | opacité 0,22 | — |
| Essentiel de la réponse (F-240 / SF-240-03, étage 2) | bloc sous la phrase dite, texte **Inter** 15 px ; le détail (étage 3) reste replié sous « Voir le détail » | texte `--cg-cream` sur `--cg-navy-2` à 70 % | crème/`--cg-navy-2` 14,6:1 |
| Volet « Mon portrait » (F-241 / SF-241-01) | panneau fixe des réglages : sept sections (zones `mat-form-field` outline), souvenirs, compteur de jetons en **JetBrains Mono**, « Tout effacer » `mat-stroked-button` warn derrière `MatDialog` ; mentions « sensible » liserées crème 35 % ; **« à revoir »** et compteur dépassé en `--cg-orange-2` ; masqué en présentation | fond `--cg-navy-2` à 70 %, liseré crème 18 %, texte `--cg-cream` | crème/`--cg-navy-2` 14,6:1 ; orange-2 7,3:1 |
| Volet « Ce que coûte Jarvis » (F-244 / SF-244-04) | ouvert par le compteur : tableau des six postes (aujourd’hui / ce mois) et total, montants en **JetBrains Mono** ; **jauge** du mois face au plafond (piste crème 18 %, remplissage crème 60 %, **`--cg-orange-2` à partir de 80 %**) ; réglage du plafond (`mat-form-field` outline) ; masqué en présentation ; téléphone : pleine largeur moins 2 × 8 px | fond `--cg-navy-2` à 70 %, liseré crème 18 %, texte `--cg-cream` | crème/`--cg-navy-2` 14,6:1 ; orange-2 7,3:1 |
| Volet « Fil du jour » (F-245 / SF-245-04) | ouvert depuis les réglages : liste du jour, qui parle en **Inter** gras (« Vous », « Jarvis », « Opus »), heure en **JetBrains Mono** ; **ligne-lien** « ↗ … » soulignée au survol, cible ≥ 44 px, état « en cours » en crème 60 % ; masqué en présentation ; téléphone : pleine largeur moins 2 × 8 px | fond `--cg-navy-2` à 70 %, liseré crème 18 %, texte `--cg-cream` | crème/`--cg-navy-2` 14,6:1 |

- **Portrait (F-241)** : **aucune couleur nouvelle**. Téléphone (360 × 740) : le volet occupe la largeur moins
  2 × 8 px, défilement interne (hauteur bornée à `100dvh − 120px`), aucun débordement horizontal
  (`overflow-wrap: anywhere`).
- **Réponse en trois étages (F-240)** : la phrase dite (Space Grotesk, existante), puis l'**essentiel seul** (3 à 5
  lignes), puis le **détail replié** (sans l'essentiel). **Aucune couleur nouvelle.** Téléphone (360 × 740) :
  l'essentiel reste visible sans défilement de la page (hauteur bornée à 32 dvh, défilement interne), aucun
  débordement horizontal (`overflow-wrap: anywhere`).

- **Polices** : noms en **Inter** ; titres de scène en **Space Grotesk** (`--cg-font-heading`) ; commandes, chemins et
  clés en **JetBrains Mono**.
- **La forme dit le type, le nom est écrit** (jamais la couleur seule) : client = rond liseré, sujet = point,
  chantier = losange, personne = carré arrondi.
- **Tons d'identité §9** : réservés à la pastille du poste ; la constellation ne les utilise pas (aucun nœud ne
  devient « la couleur d'un client »).
- **Téléphone (< 768 px)** : seul le client courant déploie ses sujets ; les autres clients sont des points nommés en
  lisière. Cible tactile d'un sujet ≥ 44 px (zone invisible).
- **Mouvement réduit** (`prefers-reduced-motion`) : aucun tracé, aucune pulsation, aucune respiration ; le nœud
  s'allume d'un coup. L'orbe garde son comportement F-231.
- **Accessibilité** : le fil d'Ariane texte est l'équivalent de la constellation ; une région `aria-live` annonce au
  plus une fois toutes les 4 s, jamais pendant que Jarvis parle ; les sujets sont des boutons au clavier
  (« Passer sur X »).

## 23 — Palette holographique de Jarvis (ajout F-236 / SF-236-01, 2026-11-02)

**Décision antérieure amendée (signalée)** : §22 (F-234 D8) n'ajoutait **aucune couleur** à `/jarvis`. Le rendu **3D**
de `/jarvis` (F-236) a besoin de couleurs lumineuses sous bloom : la palette ci-dessous est **bornée au rendu 3D de
`/jarvis`** (scène, HUD et panneaux de cet écran), comme §15 et §21 pour leurs surfaces. Le **repli 2D garde §22**.
**Goût du PO (2026-11-02, cadrage F-236 §17)** : V1 = **orange de la marque** en teinte dominante (le cyan devient la
couleur de l'attente) ; V2 = **Space Grotesk** ; V3 = décor **riche**.

**Une seule source** : `frontend/src/app/jarvis/stage3d/jarvis-motion.ts` (`HOLO_COLORS`, `HOLO_ALPHA`,
`MOTION_CURVES`, `MOTION_DURATIONS`), posée en propriétés CSS sur l'hôte de l'écran par `holoCssVars()`. Aucune
valeur en dur ailleurs.

| Rôle (grammaire) | Jeton CSS | Valeur | Contraste sur `--cg-navy` | Charte ? |
|---|---|---|---|---|
| Fond, brouillard | `--cg-navy` | `#0B1020` | — | oui (§2) |
| Lueur centrale du fond (dégradé radial vers le navy) | `--cg-holo-abyss` | `#26170E` | — | nouveau |
| **Normal** — cerveau rapide, liens, nœuds (émissif) | `--cg-holo` | `#E07B39` | 6,37:1 | **oui** (`--cg-orange`) |
| Normal atténué (orbites, trame, liserés) | `--cg-holo-dim` | `#E07B39` à 35 % | — | dérivé |
| Texte des étiquettes et panneaux | `--cg-holo-text` | `#F0954F` | 8,22:1 | **oui** (`--cg-orange-2`) |
| Cœur incandescent (centre des cœurs) | `--cg-holo-core` | `#FFF3E4` | 17,3:1 | nouveau |
| **Cerveau principal au travail** (Opus) | `--cg-holo-deep` → centre `--cg-holo-deep-core` | `#9B7BFF` → `#F3EDFF` | 6,01:1 | nouveau |
| **Exécute sur le poste** (F-270 / F-271 : un travail agit sur le poste) | `--cg-holo-exec` | `#E8B44A` | 9,97:1 | nouveau (or, défaut validé 2026-11-18) |
| **Connecté / réussi** | `--cg-holo-green` | `#4CF2A0` | 13,1:1 | nouveau |
| **Attend le PO** (« oui », question, à envoyer, attente) | `--cg-holo-wait` | `#5FD4FF` | 11,1:1 | nouveau |
| **Alerte** | `--cg-holo-red` | `#FF5A6E` | 6,26:1 | nouveau (`--cg-error` trop sombre sous bloom) |
| Éteint / déconnecté | `--cg-holo-off` | `#2A4256` | — (forme) | nouveau |

- **Grammaire des couleurs d'état** : **orange** = normal · **violet** = le cerveau principal travaille · **or** = un travail exécute sur le poste · **vert** =
  connecté / réussi · **cyan** = attend le PO · **rouge** = alerte · **gris bleuté** = éteint. Aucune autre
  signification, nulle part (3D, HUD, panneaux, chronologies).
- **La couleur ne porte jamais seule l'information** (§22 reconduit) : la **forme** dit le type, le **nom** est écrit,
  l'état a un **mot**. Tout texte ≥ 5,8:1 sur navy (test `jarvis-motion.spec.ts`).
- **Transparences** : cinq paliers seulement — 0,04 (latent) · 0,18 (contexte) · 0,45 (actif) · 0,75 (panneau) · 1
  (allumé).
- **Courbes** (`--jv-ease-*`) : `sortie` `cubic-bezier(.16,1,.3,1)` · `entree` `(.7,0,.84,0)` · `glisse`
  `(.65,0,.35,1)` · `souffle` `(.37,0,.63,1)` · `rebond` `(.34,1.3,.64,1)` ; caméra = ressort amorti critique
  (ω = 5,5 rad/s). **Durées** (`--jv-dur-*`) : fondu 2D ↔ 3D 400 ms (`glisse`), changement de qualité 600 ms.
- **Polices** : **aucune nouvelle** — titres HUD et étiquettes en **Space Grotesk** 600 capitales espacées (`.08em` à
  `.3em`), clés/commandes/compteurs en **JetBrains Mono**, sous-titres et corps en **Inter**.
- **Décor riche** (PC) : lueur d'abysse, nébuleuse lente, étoiles sur trois profondeurs, poussière, sol polaire ; il
  s'allège avec la qualité (une profondeur d'étoiles, pas de poussière ni de nébuleuse au niveau Bas) sans jamais
  disparaître d'un coup.
- **Jamais de noir** : la 3D apparaît et disparaît en fondu au-dessus du fond navy de §22 ; le 2D est toujours dessous.
- **Cockpit PC (SF-236-15)** — dès 1280 px en 3D : panneaux latéraux en **verre holographique** (navy 72 %, liseré
  `--cg-holo` à 55 %, coins chanfreinés 12 px, flou d'arrière-plan 10 px), gauche 300 px / droite 320 px, repliables
  (T-P4, 320 ms `glisse`, poignée visible) ; titres de section Space Grotesk 600 capitales `.18em`, lignes Inter 13 px,
  nombres JetBrains Mono. Une ligne qui désigne un nœud tend au survol un **filament** `--cg-holo` pointillé jusqu'à
  lui. Calques du PC : profondeur de champ des particules du fond, SMAA, finition (vignette, grain, aberration
  légère sur les bords) ; **jamais au téléphone**.
- **Journée et météo (SF-236-16)** — chiffres du jour en JetBrains Mono 18 px dans des tuiles touchables (≥ 44 px),
  enfoncées (liseré plein + halo) quand leur « Montrer » est posé ; zéro ⇒ éteint. Météo des chantiers : soleil
  `--cg-holo-green`, nuage `--cg-holo-wait`, orage `--cg-holo-red`, brume crème 60 % ; icônes SVG 16 px (liste) et
  20 px (ciel au-dessus du losange en 3D) ; le mot est toujours écrit.
- **Téléphone allégé (SF-236-20, cadrage §12.2)** — aucun panneau latéral ni tableau flottant dans la scène : un
  bouton « ☰ Vues » (Space Grotesk capitales, ≥ 44 px) ouvre un volet plein écran navy 94 %, sans flou, à onglets
  (une vue à la fois). Décor : une profondeur d'étoiles, grille simple, ni nébuleuse ni poussière ; liaisons du
  focus seulement ; un panneau ancré (deux pour les tickets) ; entrée 1,2 s.
- **Visionneuse de courriel (F-242 / SF-242-04)** — le verre des volets de `/jarvis` (navy-2 70 %, liseré crème 18 %,
  flou 10 px, rayon 8 px), à gauche, `min(560px, 100vw − 2 × space-4)` ; en-têtes en grille (libellés crème 70 %),
  corps en **texte seul** (`pre-wrap`, jamais de HTML rendu, donc aucune image distante), étiquette « Contenu externe »
  liserée `--cg-orange-2` ; brouillon : liseré `--cg-orange-2`. Aucune couleur nouvelle ; **jamais en présentation**.
- **Vue d'agenda (F-243 / SF-243-02)** — même verre, à gauche, `min(560px, 100vw − 2 × space-4)` ; une **frise** par
  journée (7 h → 21 h, élargie aux heures pleines), trame `--cg-orange` 4 %, liserés `--cg-orange` 35 %, rendez-vous en
  pavés `--cg-orange` 45 %, le **prochain ou celui en cours** plein avec halo, son mot écrit (« prochain », « en
  cours ») ; « maintenant » en trait crème ; heures en JetBrains Mono, jours en Space Grotesk capitales. Aucune
  couleur nouvelle ; **jamais en présentation**.

- **Le visage de Jarvis (F-250, exception documentée — décision PO du 2026-11-07)** — le visage holographique qui
  remplace le cœur quand Jarvis dialogue est **cyan** (style B « cyan holographique » de la maquette) : points
  `#5FD4FF`, zones incandescentes `#E8FBFF`, traits lumineux et ondes `#BDF3FF`, fil de fer, cadran et socle `#5FD4FF`
  (≈ 24 % d'opacité, cadran et socle ≈ 22 %), éclairs synaptiques de réflexion `--cg-holo-deep` ; quand le
  visage est là, la lueur d'abysse du fond passe au bleu nuit `#0E2340` et la nébuleuse prend le cyan, le sol orange
  s'efface à 30 %. **Ici le cyan est la teinte du visage, pas un
  état** : le sens « attend votre réponse » reste porté par la **pastille d'état** et les **pancartes** (mot écrit,
  cyan `--cg-holo-wait`) ; le visage exprime l'attente par sa **posture** (yeux grands ouverts, sourcils levés, ondes
  lentes) et ne change **jamais** de teinte pour dire un état. **Pourquoi** : c'est le « look film » demandé par le PO
  (« le plus joli ») ; donner au visage une teinte d'état aurait fait clignoter la couleur à chaque tour et rendu
  ambiguë la seule figure qui occupe l'écran. Le reste de la grammaire (§23) est inchangé, y compris sur le cœur F-236,
  qui revient en veille. Source unique : `FACE_COLORS` (`jarvis-motion.ts`). Aucune police nouvelle ; le visage est
  décoratif (`aria-hidden`), l'état reste écrit.

- **Scène d'architecture (F-238 / SF-238-09)** — un schéma AWS posé en plateaux de **verre orange** (`--cg-holo`,
  fond 0,04–0,18, bords qui s'illuminent, trame discrète), **toutes les zones dans la même teinte** (Q1, PO
  2026-11-15) : leur nature se lit par le **trait** (pointillé pour Région, AZ, groupe d'auto-scaling ; continu
  sinon), le **libellé** (Space Grotesk 600 capitales) et l'**altitude** (une terrasse par niveau d'imbrication).
  Services : icône officielle **non recolorée** (boîte neutre tant que l'atlas n'est pas servi) sur un **socle**
  lumineux avec halo et ombre ; libellé en Inter 500 12 px crème `--cg-holo-core`. Liaisons : **filaments** à noyau
  crème `--cg-holo-text` et halo orange, coudes droits, colonnes verticales entre plateaux ; **particules** orange à
  cœur blanc dans le sens du flux. Héros (ce dont Jarvis parle) : blanc chaud `--cg-holo-core`. Aucune couleur ni
  police nouvelle ; source unique `jarvis-motion.ts`. Vue de dessus = le schéma 2D cadré au pixel près.

## 24 — Conventions AWS des schémas d'architecture (ajout F-238 / SF-238-06, 2026-11-02)

Les schémas d'architecture **livrés** (moteur `cloud` et `drawio` du service de rendu, schéma cadré) suivent les
**conventions officielles AWS**, pas la charte de l'application (décision F-142 §8, précisée par F-238 D5). La charte
Jarvis ne s'applique qu'à la scène 3D (§23). Source unique : `ZONE_STYLES` de `diagram-renderer/cadre.js`, vérifiée
par la garde G6.

| Zone (`kind`) | Bordure | Trait | Fond | Icône de groupe |
|---|---|---|---|---|
| AWS Cloud | `#232F3E` | continu | — | logo AWS |
| Compte | `#E7157B` | continu | — | compte |
| Région | `#00A4A6` | pointillé | — | drapeau |
| VPC | `#8C4FFF` | continu | — | VPC |
| Availability Zone | `#00A4A6` | pointillé | — | aucune |
| Sous-réseau public | `#7AA116` | continu | `#F2F6E8` | cadenas |
| Sous-réseau privé | `#00A4A6` | continu | `#E6F6F7` | cadenas |
| Auto Scaling group | `#ED7100` | pointillé | — | Auto Scaling |
| Security group | `#DD344C` | continu | — | aucune |
| Centre de données | `#7D8998` | continu | — | immeuble |
| Générique | `#7D8998` | pointillé | — | aucune |

- **Liaisons** horizontales ou verticales seulement (coudes droits), 1,5 px `#545B64`, pointe pleine ; étiquettes
  12 px sur fond blanc, posées sur leur liaison, sans rien chevaucher.
- **Libellés** Arial/Helvetica (convention AWS), zones 13 px de la couleur de bordure, en haut à gauche.
- **Grille** de 8 px ; Availability Zones sœurs côte à côte, de même taille ; sous-réseau public avant privé.
- **Icônes** officielles, jamais recolorées ni approchantes ; un type sans icône = boîte rouge pointillée « ? ».
- Tout rendu passe les gardes **G1–G6** (`diagram-renderer/gardes.js`).

## 25 — Les pancartes de Jarvis (ajout F-248 / SF-248-03, 2026-11-05)

**Aucune couleur ni police nouvelle** : la pancarte reprend la palette holographique §23 (3D) et §22 (repli 2D).
Source unique des gabarits : `frontend/src/app/jarvis/cards/jarvis-card-templates.ts` (`CARD_TEMPLATES`,
`TONE_TOKENS`) ; côté passerelle, la liste blanche des champs : `JarvisCardTemplates`.

- **Un seul composant** (`JarvisCardComponent`) pour tous les faits ; le type ne change que des données : une
  **forme** (glyphe) et un **mot** (Space Grotesk 600 capitales `.12em`, 11 px).
- **Statut** : le mot est **toujours écrit** (pastille Inter 600 12 px, texte navy sur le ton) ; ton → couleur §23 :
  `normal` orange `--cg-holo`, `ok` vert `--cg-holo-green`, `attend` cyan `--cg-holo-wait`, `alerte` rouge
  `--cg-holo-red` (**réservé aux alertes**), `eteint` gris bleuté `--cg-holo-off` (mot en crème).
- **Corps** : titre Space Grotesk 600 15/20 px crème `--cg-holo-core` (deux lignes au plus) ; 3 à 5 champs en grille
  libellé (Inter 12 px, 75 %) / valeur (crème ; clés, commandes, versions en JetBrains Mono) ; lien « Ouvrir le lien ↗ »
  (externe, nouvel onglet, `noopener`) ou « Voir le chantier › » (route de l'application).
- **Fraîcheur** : badge JetBrains Mono 11 px — « à l'instant », « relevé 18 h 40 », « relevé hier 18 h 40 »,
  « relevé lun. 18 h 40 » ; au-delà de 24 h, mot **« ancien »** liseré et pancarte au palier **0,45**.
- **Peau verre (3D)** : navy 72 %, liseré du ton à 55 %, halo 12 px à 18 %, flou d'arrière-plan 10 px, coins chanfreinés
  12 px (comme le cockpit §23) ; citée à l'instant ⇒ halo 24 px à 45 % (`sortie`, 320 ms).
- **Peau plate (repli 2D, téléphone, dégradation)** : `--cg-navy-2`, texte `--cg-cream`, rayon 8 px, **sans flou ni
  perspective** (§23 « téléphone allégé »).
- **Accessibilité** : chaque pancarte est un bouton « Ouvrir *titre* » (≥ 44 px) ; la couleur ne porte jamais seule
  l'information (forme + mot du type + mot du statut).

## 26 — Les travaux de fond (ajout F-293 / SF-293-04, 2026-12-09)

Un audit, une collecte, un build qui tournent sur un poste sans bloquer le terminal se voient **d'un coup d'œil**,
sans rien ouvrir. Composant unique `app-background-processes`, deux usages :

- **Terminal** (`variant="terminal"`) : bande au-dessus du fil, **hors défilement**, bornée à 38 vh. Travaux du
  poste en cours, réussis depuis 2 min, ou mal finis (échec, arrêt, perdu de vue) depuis 30 min ; 3 lignes puis
  « + N autres ». Une ligne finie porte une **croix** (44 px, encre secondaire, à droite, hors du bouton de
  dépliage) qui la retire tout de suite, sur cet appareil (SF-293-05) ; jamais sur un travail en cours. **Absente** quand il n'y a rien.
- **Voir travailler** (`variant="panel"`, `skin="light"`) : entre la barre et l'écran, tous les postes et tous les
  sujets des dernières 24 h (même retirés du terminal, sans croix), poste et sujet affichés ; message d'attente quand c'est vide.

**Une ligne** : icône d'état · **nom** · **état en mot** · pourcentage (chiffres tabulaires) ; barre fine (6 px) ;
méta en encre secondaire — compte (`12/48 comptes`), débit (`1,0 comptes/min`), fin estimée (`fin dans ~36 min`),
durée (`depuis 12 min` / `a duré 3 min`), sujet seulement s'il diffère du terminal ; puis l'étape (ou le message de
fin). Toute la ligne est un bouton (≥ 44 px, `aria-expanded`) qui déplie les dernières lignes du journal (mono, 12 px).

| État | Mot | Couleur (sombre §21) | Couleur (papier §15) |
|---|---|---|---|
| En cours | En cours (icône qui tourne lentement) | `--cg-terminal-success` | `--cg-terminal-teams-add` |
| Silencieux (> 5 min sans signe) | Silencieux depuis N min | `--cg-orange-2` | `--cg-terminal-teams-warn` |
| Terminé | Terminé | `--cg-terminal-success` | `--cg-terminal-teams-add` |
| Échec / perdu de vue | Échec (code N) / Perdu de vue | `--cg-orange-2` (pas de rouge lisible sur le navy) | `--cg-terminal-teams-error` |
| Arrêté | Arrêté | `--cg-terminal-ink-2` | `--cg-terminal-teams-muted` |

Règles : **aucune couleur nouvelle** ; l'état est toujours dit en mot (la couleur le double) ; sans total, barre
**indéterminée** (glissement lent) ; `prefers-reduced-motion` coupe rotation, glissement et transition. Les durées
sont calculées **à l'écran** sur l'horloge partagée (`HostPresenceService.now`, corrigée de l'écart avec la gateway) ;
relevé 10 s tant qu'un travail tourne, 60 s sinon, rien onglet caché.

## Avertissement du relecteur avant l'envoi (F-313 / SF-313-02, ajout 2026-12-28)

`MatDialog` clair de 560 px, « À vérifier avant d'envoyer », ouvert **avant** Copier, Marquer envoyé ou Déposer sur un
message signalé. Par constat : titre en `--cg-gold-ink` avec l'icône `warning`, explication, puis « Le message » / « La
preuve » (libellés `--cg-text-secondary`), séparés par un filet `--cg-divider`. Action principale, qui a le focus :
« Revenir au message » ; « … quand même » en `mat-button`. Constat arrivé après le geste : `MatSnackBar` avec « Voir »,
puis le même dialogue avec « Fermer » seul. Aucune couleur nouvelle, aucun blocage.

## Logo & marque (ajout 2026-07-03)

- **Logo de l'application** : `frontend/public/ng-portal-logo.png` (« NG Portal » — bouclier hexagonal, tête + étincelle, bulle de chat, orbite). Utilisé comme **favicon** (`index.html`) et sur la **landing** (nav, hero, footer). Nom de marque affiché : **« NG Portal »** (renommé en F-29 SF-29-01 : le terme « Proxy » faisait classer le domaine en catégorie « anonymizer » par les filtres d'entreprise).
- **Palette de marque** (dérivée du logo) : navy profond `#0B1020`, orange `#E07B39`, crème `#F5EFE3`. **Depuis F-27 (2026-07-10), cette palette est la charte de toute l'application** (jetons `--cg-*`), et plus seulement de la landing. L'ancien indigo `#4338CA` / cyan `#06B6D4` est abandonné. La landing conserve ses variables SCSS locales (`$brand-navy`/`$brand-orange`/`$brand-cream`), désormais alignées avec la charte globale.
