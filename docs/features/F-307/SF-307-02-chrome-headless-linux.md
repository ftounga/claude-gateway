# Mini-spec — F-307 / SF-307-02 — Navigateur Linux du rendu servi par le portail

## Identifiant
`F-307 / SF-307-02`

## Feature parente
`F-307` — Rendu vidéo fiable sur poste WSL

## Statut
`done`

## Date de création
2026-12-24

## Branche Git
`feat/SF-307-02-chrome-headless-linux`

---

## Objectif

> Sur un poste Linux/WSL sans navigateur Linux utilisable, `video_render_check` et `video_render` rapatrient tout seuls un `chrome-headless-shell` Linux signé, servi par le portail, et rendent la vidéo sans aucun geste de l'utilisateur.

---

## Comportement attendu

### Cas nominal

1. `RenderToolchain.prepare()` cherche le navigateur du poste (`ChromePaths`, surcharge `CLAUDE_TEAMS_CHROME_PATH` comprise).
2. **Un navigateur installé et utilisable reste prioritaire.** Sous Linux x64, « utilisable » = le fichier existe, ce n'est pas un `.exe` Windows vu depuis WSL, et `--version` ne sort pas en erreur (le `chromium-browser` d'Ubuntu sans snap, ou un Chrome sans ses bibliothèques, sort en erreur).
3. Sinon, sous **Linux x64**, le runner prend le **paquet navigateur** du portail (`GET /runner/toolchain/video/chrome-headless-152.0.7977.30-r1/{manifest,signature,linux-x64}`), avec les garde-fous de F-215 : manifeste signé Ed25519 (clé F-111), taille et sha256, extraction sans lien, dossier temporaire puis déplacement, reprise par `Range`.
4. Le navigateur du paquet est **essayé** (page vide) avant d'être retenu, donc avant toute voix off payante.
5. La phrase de rapport dit quel navigateur sert, et pourquoi celui du poste a été écarté.

### Contenu du paquet (`linux-x64`)

| Chemin | Contenu |
|---|---|
| `chrome-headless-shell` | lanceur `sh` : pose `LD_LIBRARY_PATH` et `FONTCONFIG_FILE` **pour ce seul processus**, puis `exec` |
| `browser/` | `chrome-headless-shell` 152.0.7977.30 (Chrome for Testing), la version épinglée par hyperframes 0.8.193 |
| `lib/` | toutes les bibliothèques système dont il dépend **hors glibc**, prises dans Ubuntu 20.04 (glibc 2.31 : convient à Ubuntu ≥ 20.04 et Debian ≥ 11) |
| `fonts/`, `fonts.conf` | Liberation, DejaVu, Noto Color Emoji ; les polices du poste restent utilisées si elles existent |
| `licenses/` | copyrights des paquets embarqués |

### Un paquet séparé, pas un `0.8.193-r2`

- Les postes qui ont déjà la chaîne `0.8.193-r1` la **gardent** et ne reçoivent en plus que le navigateur, et seulement s'il leur manque.
- Windows, macOS et les Linux qui ont un Chrome ne téléchargent rien de plus.
- Un ancien runner continue de demander `0.8.193-r1`, inchangée.
- La gateway n'a rien à changer : même route, même liste de plateformes, version valide (33 caractères sur 40).

### Cas d'erreur

| Situation | Comportement attendu |
|---|---|
| WSL + Chrome Windows, Linux x64 | plus de refus : navigateur du portail |
| Portail injoignable, paquet non publié, signature ou empreinte invalide | `RenderFailure` : pourquoi le navigateur du poste ne va pas, puis la cause précise et son remède ; rien n'est installé à moitié |
| Le navigateur du portail ne démarre pas (dossier `noexec`, politique) | `RenderFailure` qui cite la sortie du processus, avant la voix off |
| Linux arm64 (pas de paquet) | diagnostics de SF-307-01 inchangés (remède : navigateur Linux à installer) |
| Windows / macOS | aucun changement |

---

## Critères d'acceptation

- [x] Linux x64 sans navigateur : `prepare()` retient le navigateur du paquet, sans geste.
- [x] WSL + `chrome.exe` : idem, sans refus du préflight.
- [x] Un navigateur Linux qui répond à `--version` est retenu, et rien n'est téléchargé.
- [x] Un navigateur Linux présent mais inutilisable est écarté au profit du paquet.
- [x] `LD_LIBRARY_PATH` n'est jamais posé dans l'environnement de Node ou de ffmpeg.
- [x] Windows et macOS : jamais de paquet navigateur, messages inchangés.
- [x] La chaîne `0.8.193-r1` n'est ni modifiée ni retéléchargée.
- [x] Rendu réel d'un MP4 dans un conteneur Ubuntu **nu**, sans bibliothèque ni police installée.

---

## Périmètre

### Hors scope (explicite)
- Linux arm64 ; support GPU ; pilotage du Chrome Windows depuis WSL.
- Les autres usages du navigateur (Teams, captures) : le paquet ne sert qu'au rendu vidéo.
- Déploiement de l'application.

---

## Contraintes de validation

| Champ | Règle |
|---|---|
| version du paquet | `[0-9A-Za-z.-]`, ≤ 40 caractères (`VideoToolchainStore.validVersion`) |
| manifeste | `kind = video-browser`, `version` et `chrome` égaux à ceux épinglés par le runner |

---

## Technique

### Endpoint(s)
Aucun nouveau : routes `/runner/toolchain/video/{version}/…` existantes (jeton runner).

### Tables impactées / Migration Liquibase
- [x] Non applicable

### Composants impactés

| Fichier | Opération |
|---|---|
| `runner/.../video/render/PortalPackage.java` | création : récupération signée, extraite de `VideoToolchainBundle` |
| `runner/.../video/render/VideoToolchainBundle.java` | s'appuie dessus, comportement inchangé |
| `runner/.../video/render/ChromeHeadlessBundle.java` | création : le paquet navigateur |
| `runner/.../video/render/RenderToolchain.java` | choix du navigateur et repli |
| `runner/.../video/render/WslRenderPreflight.java` | remède sans « à venir » |
| `runner/.../ToolStack.java` | câblage |
| `tools/video-toolchain/` | fabrication, publication et preuve du paquet navigateur |

Préoccupations transversales : aucune (auth, tenant, plans et navigation intacts).

---

## Plan de test

### Tests unitaires
- [x] `ChromeHeadlessBundleTest` — nominal, signature invalide, version de Chrome inattendue, plateformes.
- [x] `RenderToolchainBrowserTest` — les cas du tableau ci-dessus (priorité, WSL, inutilisable, échec du portail, Windows/macOS/arm64).
- [x] `VideoToolchainBundleTest`, `RenderToolsTest`, `WslRenderPreflightTest` — non-régression.

### Tests d'intégration
- [x] `VideoToolchainContractTest` — version du paquet navigateur servable par la gateway et égale à `versions.env`.
- [x] `prove-bare-linux.sh` — vrai montage du runner dans un conteneur Ubuntu nu, sans internet : `video_render_check` puis `video_render`, MP4 h264.

### Isolation utilisateur
- [x] Non applicable — artefact commun à tous les postes, aucune donnée de compte.

---

## Dépendances
- SF-307-01 : livrée. F-215 / SF-215-06 : livrée. Questions ouvertes : aucune.

## Notes et décisions
- Le navigateur retenu dans le paquet passe par un lanceur : seul moyen de limiter `LD_LIBRARY_PATH` à Chrome.
