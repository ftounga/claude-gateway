# Cadrage F-307 — Rendu vidéo fiable sur poste WSL

**Besoin PO du 2026-12-21** (registre des besoins F-205, id `7c38f5b6-d402-4b67-a6f9-ea063edc5af1`, BUG + 1 complément `87cea9ec`).

> « Pourquoi il y a besoin d'autant de manœuvres pour créer des vidéos ? On a déjà eu à le faire plusieurs fois. C'est pas normal. Moi je devrais être capable de pouvoir le faire directement. »

## Le constat (parole du PO + contexte observé)

Sur un poste **Windows + WSL**, la chaîne vidéo F-215 (`video_render_check` / `video_render`, HyperFrames) ne marche pas sans manipulations :

1. elle ne trouve pas le Chrome Windows ;
2. avec `CLAUDE_TEAMS_CHROME_PATH` vers le `chrome.exe` Windows, la capture échoue (« Snapshot failed: Protocol error (Target.setDiscoverTargets): Target closed »), car **le Chrome Windows ne se pilote pas depuis WSL** (le CDP ouvre un port côté Windows que le process WSL ne joint pas) ; sonde GPU WSL aussi en échec (`/dev/dri/renderD128`) ;
3. le seul remède resté est d'installer un Chrome Linux avec `sudo`.

Preuve (21/12, `video_render_check` sur `video/waf-france/ep01-chemin`) : essai 1 « Aucun Chrome ni Edge trouvé » ; essai 3 `CLAUDE_TEAMS_CHROME_PATH=/mnt/c/Program Files/Google/Chrome/Application/chrome.exe` présent, lint OK, puis `Target closed`. **2 voix off déjà payées** (ep01 113 s, ep06 101 s) pour une réunion, aucune vidéo produite.

## Ce que l'existant fait déjà (vérifié dans le code)

- `RenderToolchain.browser()` (SF-215-02, revue SF-215-06) résout le navigateur via `ChromePaths.executable(os, env, exists)`. Une **surcharge** `CLAUDE_TEAMS_CHROME_PATH` est honorée **telle quelle**, même vers un `.exe` Windows ; `browser()` vérifie seulement `Files.isRegularFile` — vrai pour un `chrome.exe` monté sous `/mnt/c`. **Aucune conscience de WSL.**
- `OperatingSystem.current()` déduit l'OS de `os.name` ; sous WSL, `os.name` = Linux → `LINUX`. Pas de sous-détection WSL.
- Le portail sert déjà, signés, **Node/hyperframes/ffmpeg** (`VideoToolchainBundle`, endpoint `/runner/toolchain/video/…`, `tools/video-toolchain/upload-bundles.sh`) — **mais pas de navigateur Linux**.
- Les références « WSL » du runner (`ShellElection`, `ToolStack`) visent le **lanceur** `bash.exe` côté Windows ; il n'existe **aucun** détecteur « je tourne *dans* WSL » réutilisable.

## Principe directeur

Le PO doit pouvoir rendre une vidéo **sans geste**, ou au pire recevoir un **diagnostic complet dès le premier essai** (donc **avant** d'engager la voix off payante), jamais une suite d'essais-erreurs. Aucune installation `sudo` imposée : le navigateur manquant se rapatrie depuis le portail, comme Node et ffmpeg (F-215/SF-215-06, règle « rien sur internet »).

## Décisions proposées

1. **Préflight WSL explicite (SF-307-01)** — avant tout rendu, et donc dès `video_render_check`, si le poste tourne **dans** WSL et que le navigateur résolu est un **exécutable Windows** (`.exe`, ou sous un point de montage `/mnt/…`), lever un diagnostic clair **avant** la voix off : WSL détecté, pourquoi le Chrome Windows est inutilisable (CDP « Target closed »), et le remède **unique** du moment. Aucun essai de pilotage voué à « Target closed ». Fait aussi partie du diagnostic l'état GPU (`/dev/dri/renderD128`) à titre informatif (le rendu HyperFrames n'exige pas le GPU).
2. **Navigateur Linux rapatrié du portail (SF-307-02)** — étendre `VideoToolchainBundle` et le service du portail à un paquet **`chrome-headless-shell` Linux** signé (comme Node/ffmpeg), câblé dans `RenderToolchain.browser()` en dernier repli quand aucun navigateur Linux pilotable n'est présent ; publication par `tools/video-toolchain/upload-bundles.sh`. Résultat : rendu **sans geste** ni `sudo` sur un poste WSL. Le remède affiché par SF-307-01 bascule alors sur « je récupère le navigateur du portail » au lieu de « installez un Chrome Linux ».

## Découpage

| SF | Objet | Risque |
|---|---|---|
| SF-307-01 | Préflight WSL : diagnostic complet dès `video_render_check` quand le navigateur résolu est un `.exe` Windows sous WSL, avant la voix off payante ; tests unitaires | 🟢 |
| SF-307-02 | `chrome-headless-shell` Linux servi signé par le portail + repli dans `RenderToolchain.browser()` + `upload-bundles.sh` ; tests contrat | 🟠 |

**Dépendances** : F-215 (chaîne vidéo) livrée ; SF-307-02 dépend de SF-307-01 (le préflight connaît alors le repli portail). Ordre : SF-307-01 → SF-307-02.

## Préoccupations transversales

- **Auth / tenant / navigation / plans** : aucune. Pas d'endpoint, pas d'écran, pas de table, pas de nouvel usage payant (au contraire, on **évite** des voix off inutiles). Le préflight est purement local au runner.
- **Anti-régression** : un poste Linux natif (hors WSL), Windows natif et macOS doivent garder le comportement actuel — le préflight ne se déclenche que sous WSL **et** navigateur Windows résolu.

## Hors périmètre

- Rendu côté gateway (serveur) — piste évoquée, non retenue en V1 (le rendu reste sur le poste, F-215).
- Pilotage d'un Chrome Windows depuis WSL via un pont réseau CDP — fragile, écarté au profit du navigateur Linux du portail.
- Support GPU WSL (`/dev/dri`) — hors périmètre : HyperFrames rend sans GPU.
