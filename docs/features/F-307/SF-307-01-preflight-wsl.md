# Mini-spec — F-307 / SF-307-01 — Préflight WSL du rendu vidéo

## Identifiant
`F-307 / SF-307-01`

## Feature parente
`F-307` — Rendu vidéo fiable sur poste WSL

## Statut
`ready`

## Date de création
2026-12-23

## Branche Git
`feat/SF-307-01-preflight-wsl-video`

---

## Objectif

> Quand le runner tourne **dans** WSL et que le seul navigateur résolu pour le rendu est un exécutable **Windows**, échouer tout de suite avec un diagnostic complet et actionnable — dès `video_render_check`, donc **avant** toute voix off payante — au lieu de laisser HyperFrames mourir sur « Target closed ».

---

## Comportement attendu

### Cas nominal (le bug à corriger)

Poste Windows + WSL, `CLAUDE_TEAMS_CHROME_PATH` vers `/mnt/c/.../chrome.exe` (ou un `chrome.exe`/`msedge.exe` résolu sous `/mnt/`).
`RenderToolchain.prepare()` (appelée par `video_render_check` comme par `video_render`) appelle `browser()`. Avant de rendre ce chemin, un **préflight** détecte : (1) on tourne sous WSL ; (2) le navigateur résolu est un exécutable Windows. Il lève alors une `RenderFailure` dont le message dit :
- WSL détecté (la distribution, si connue) ;
- le Chrome/Edge résolu est un exécutable **Windows** (`<chemin>`) qui **ne se pilote pas depuis WSL** (le DevTools/CDP ouvre un port côté Windows que le process Linux ne joint pas → « Target closed ») ;
- le **remède unique** du moment : installer un Chrome/Chromium **Linux** dans la distribution WSL (`sudo apt install chromium` ou le paquet `google-chrome`), **ou** retirer `CLAUDE_TEAMS_CHROME_PATH` s'il force le `.exe` et installer un navigateur Linux ; (note : SF-307-02 rendra ce navigateur disponible depuis le portail, sans `sudo`) ;
- pour information : état de `/dev/dri/renderD128` (présent / absent) — non bloquant, HyperFrames rend sans GPU.

Ce message sort **au premier appel**, avant `voix_off`, parce que `video_render_check` prépare la chaîne avant la composition.

### Cas d'erreur / variantes

| Situation | Comportement attendu |
|-----------|---------------------|
| WSL + navigateur résolu = **Windows** (`.exe` ou sous `/mnt/`) | `RenderFailure` préflight (le diagnostic ci-dessus), **avant** le pilotage |
| WSL + navigateur résolu = **Linux** pilotable (`/usr/bin/chromium`…) | Aucun changement : rendu normal |
| WSL + **aucun** navigateur résolu | Message existant « Aucun Chrome ni Edge trouvé » **enrichi** d'une ligne WSL (on est sous WSL, installer un navigateur **Linux**, pas Windows) |
| Linux **natif** (hors WSL) | Aucun changement, quel que soit le navigateur |
| Windows natif / macOS | Aucun changement |
| `/proc/version` illisible mais `WSL_DISTRO_NAME`/`WSL_INTEROP` présents | Considéré sous WSL (détection par repli sur l'environnement) |

### Détection WSL (règle)

Sous `OperatingSystem.LINUX` uniquement, est « sous WSL » si l'un au moins est vrai :
- `/proc/sys/kernel/osrelease` ou `/proc/version` contient `microsoft` ou `wsl` (insensible à la casse) ;
- la variable d'environnement `WSL_DISTRO_NAME` ou `WSL_INTEROP` est non vide.

Un navigateur est « Windows » si son chemin se termine par `.exe` (casse ignorée) **ou** commence par `/mnt/` suivi d'une lettre de lecteur (`/mnt/c/…`).

---

## Critères d'acceptation

- [ ] Sous WSL avec un navigateur `.exe` Windows résolu, `prepare()` lève une `RenderFailure` dont le message nomme WSL, cite le chemin du `.exe`, explique « Target closed » et donne le remède Linux — **sans** tentative de pilotage.
- [ ] Le diagnostic est produit par `video_render_check` (il appelle `prepare()`), donc **avant** tout appel à `voix_off`.
- [ ] Sous WSL avec un navigateur Linux pilotable résolu, le comportement est inchangé (aucun préflight déclenché).
- [ ] Sur Linux natif (osrelease sans `microsoft`, pas de variable WSL), même avec un chemin `.exe` improbable, le préflight ne se déclenche pas.
- [ ] Sur Windows natif et macOS, aucun changement de comportement.
- [ ] Sous WSL sans aucun navigateur, le message « Aucun Chrome ni Edge » porte une ligne WSL (installer un navigateur **Linux**).
- [ ] La détection WSL et la classification du navigateur sont des fonctions pures, injectables (lecture `/proc` et `env` injectées), couvertes par tests unitaires.

---

## Périmètre

### Hors scope (explicite)
- Le rapatriement d'un navigateur Linux depuis le portail (**SF-307-02**).
- Tout pont réseau pour piloter le Chrome Windows depuis WSL.
- Le support GPU WSL.

---

## Technique

### Composants impactés (runner uniquement)

| Fichier | Opération | Notes |
|---|---|---|
| `runner/.../video/render/WslRenderPreflight.java` | **création** | logique pure : `underWsl(...)`, `isWindowsBrowser(Path)`, `diagnostic(...)` → `Optional<RenderFailure>` |
| `runner/.../video/render/RenderToolchain.java` | modif | dans `browser()` : avant de rendre un chemin Windows, consulter le préflight ; enrichir le message « aucun navigateur » sous WSL |
| `runner/.../video/render/WslRenderPreflightTest.java` | **création** | tests unitaires de la logique pure |

Pas d'endpoint, pas de table, pas de migration, pas de composant Angular, pas de nouvel usage payant.

### Migration Liquibase
- [x] Non applicable

---

## Plan de test

### Tests unitaires (`WslRenderPreflightTest`)
- [ ] `underWsl` vrai si `osrelease` contient `microsoft` ; vrai via `WSL_DISTRO_NAME` ; faux sur Linux natif ; faux hors LINUX.
- [ ] `isWindowsBrowser` vrai pour `...chrome.exe`, pour `/mnt/c/.../chrome.exe` ; faux pour `/usr/bin/chromium`.
- [ ] `diagnostic` rend une `RenderFailure` (message WSL + chemin + remède) quand WSL ∧ navigateur Windows ; `Optional.empty()` quand WSL ∧ navigateur Linux ; `empty()` hors WSL.
- [ ] Le message cite le chemin exact et mentionne « Target closed » et « Linux ».

### Tests d'intégration / isolation
- [ ] Non applicable (aucun accès données, aucun endpoint — purement local au runner).

---

## Dépendances
- Subfeatures bloquantes : aucune.
- F-215 (chaîne vidéo) : livrée.
- Questions ouvertes : aucune.

## Notes et décisions
- La détection WSL vit dans le package `video.render` (seul usage aujourd'hui) plutôt que dans `OperatingSystem` (enum sans I/O). Si un second usage apparaît, promouvoir le helper.
- Le remède affiché est volontairement « Linux à la main » tant que SF-307-02 n'a pas livré le navigateur du portail ; la mini-spec de SF-307-02 rebranche le message.
