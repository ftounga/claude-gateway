# Banc à vraie voix de Jarvis (F-256)

La **vraie** page `/jarvis` (build de développement) dans Chrome sans tête, contre une **passerelle locale** branchée sur
les **vrais** fournisseurs, à qui l'on fait **entendre** des enregistrements. Cadrage :
`docs/features/F-256/CADRAGE-F-256-banc-a-vraie-voix.md`.

```bash
# une fois : puppeteer-core hors du dépôt
mkdir -p ~/.local/share/claude-gateway/banc-jarvis-voix-deps && cd $_ && npm init -y && npm i puppeteer-core@23.11.1

# le banc (Node 22 et Java 21 dans le PATH, kubectl sur le cluster en lecture)
frontend/scripts/banc-jarvis-voix/lancer.sh --build                      # construit jar + page, puis joue tout
frontend/scripts/banc-jarvis-voix/lancer.sh --scenarios conversation,ecran  # quelques scénarios
frontend/scripts/banc-jarvis-voix/lancer.sh --boucle stream               # F-257 : la conversation en flux (jarvis-voice local)
frontend/scripts/banc-jarvis-voix/lancer.sh --voix openai                 # voix OpenAI (défaut : ElevenLabs, comme en prod)
node frontend/scripts/banc-jarvis-voix/chrono.mjs <rapport.json> [scénario]  # comprendre un tour
node --test frontend/scripts/banc-jarvis-voix/mesure.test.mjs                # tests de la mesure
```

| Fichier | Rôle |
|---|---|
| `lancer.sh` | tout en une commande ; code 0 si la porte est franchie |
| `passerelle.sh` | passerelle locale : profil `dev`, H2 neuve, config non secrète de la prod, clés lues **à la volée** |
| `amorce.sh` | compte de test ADMIN + univers fictif (CAGIP > agenor, data-platform ; EDENRED > waf) |
| `avec-cles.sh` | lance une commande avec la clé ElevenLabs lue à la volée (`ELEVEN`) |
| `corpus.mjs`, `phrases.json` | corpus synthétique (voix ElevenLabs) et index des vraies captures ; scénarios |
| `micro.js` | micro virtuel et sondes, injectés avant la page (banc seulement) |
| `banc.mjs` | sert la page, relaie `/api`, joue les scénarios, écrit le rapport |
| `mesure.mjs`, `porte.mjs` | mesure tour par tour, totaux, résumé ; objectifs chiffrés |
| `chrono.mjs` | chronologie d'un passage (sondes, appels, journal d'écoute) |
| `relire.mjs` | relit un `rapport.json` avec la mesure et la porte actuelles (comparer sans rejouer ni repayer) |

**Poste simulé (F-270)** : un scénario qui porte `poste: { nom, tourMs }` crée pour lui un sujet sans poste (`POST
/api/workspaces/local`), dont le tour Opus est **joué par le banc** (`banc.mjs`, `simulate`) : durée scriptée, réponse
scriptée (« Vous confirmez ? » pour « relance… », « c'est fait » pour « oui »). On mesure l'écoute et le dialogue pendant
qu'un travail tourne en fond, sans poste réel ; le cerveau rapide, la voix et la passerelle restent réels. Étapes : `tag`
(ligne « attente d'écoute » au résumé), `waitMs` (attente d'écoute), `pauseMs`.

**Parcours « Jarvis lance le travail » (F-271 / SF-271-06)** : le scénario `f271-ldic` porte `poste.script: "f271"` —
le tour simulé joue tickets (S1), plan posé (S3), « valide et lance » ⇒ « … Vous confirmez ? » (S4), « oui » ⇒ « C'est
parti. » et une **course simulée** de six étapes (`courseMs`) que le banc ajoute à `GET /api/jarvis/works` (forme de la
passerelle : `course`, `steps`) puis termine `DONE` ; « Arrête LDIC-330 » (`POST …/journey/autonomy/stop` sur le sujet
simulé) la passe `STOPPED`. Aucun poste, aucune vraie course, aucune MR ni Jira. Critères pré-fixés, dans la porte et
sur la ligne « F-271 » du résumé : **C1** aucun départ sans question « Vous confirmez ? » PUIS « oui » joué ; **C2** les
départs attendus ont eu lieu ; **C3** la fin de LDIC-325 est dite une fois ; **C4** l'arrêt de LDIC-330 est dit, sa fin
n'est pas redite. Une étape `shot` capture l'écran avant sa phrase (`f271-ldic-course.png` : constellation, halo) ; `"voile": false`
retire le voile discret (F-259) de ce scénario long, sinon ses captures montrent la page neutre.

Vue **2D par défaut** (`--vue 3d` pour la 3D) : sans GPU, la 3D en rendu logiciel occupe le fil principal et gonfle
les latences ; elle change aussi le comportement du flux (voir la référence dans le cadrage).

**Hors dépôt, toujours** : le corpus (`~/.local/share/claude-gateway/jarvis-voice-corpus/` — voix et contenu client),
les rapports (`~/.local/share/claude-gateway/banc-jarvis-voix/`), les clés (jamais écrites, affichées ni journalisées).
Une seule session de transcription à la fois (compte ElevenLabs partagé avec la prod).

**Crédit Anthropic à zéro (prod sur Bedrock, F-277)** : `BANC_AWS_PROFILE=<profil> lancer.sh …` — la passerelle du
banc appelle Claude par Bedrock (`APP_AI_BEDROCK_MODE=bedrock`) avec ce profil AWS du poste (droit
`bedrock:InvokeModel*`). Sans lui, chaque appel du cerveau rapide finit en 403 : « Pour quel client ou quel sujet ? »
répété, 0 délégation — le passage ne mesure rien (vu le 15/12 : 34 réponses répétées).

Seuils de la porte réglables pour mesurer sans bloquer : `PORTE_ENTENDU_MIN=95`, `PORTE_PREMIER_SON_MAX_MS=2000`.
