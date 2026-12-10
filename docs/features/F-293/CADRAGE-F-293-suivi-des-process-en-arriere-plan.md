# Cadrage — F-293 Suivre les process qui tournent en arrière-plan

Besoin exprimé par le PO le 2026-12-09.

## 1. Le besoin

> « Que l'application soit capable de tracer les processus qui s'exécutent en arrière-plan. Par exemple l'audit AWS
> chez Edenred, lancé hier : ce sont de longs processus, on le lance, ça tourne derrière, et on ne sait pas comment ça
> avance. Il y en a sûrement plusieurs comme ça. »

Trois attentes :

1. **Voir** : en arrivant sur le terminal, les process en cours et leur avancement d'un coup d'œil (joli), et un
   endroit où les voir tous, tous sujets confondus.
2. **Les process tracent eux-mêmes** : quand l'agent écrit un script long, il le fait publier sa progression.
3. **Répondre** « où en est l'audit ? » sans fouiller les journaux à la main.

## 2. Ce qui existe (vérifié le 2026-12-09, code et prod en lecture seule)

| Mécanisme | Où | Ce qu'il fait | Ce qui manque |
|---|---|---|---|
| `bash run_in_background` + `bash_output` / `kill_shell` (F-121 / SF-121-07) | runner `BackgroundShell(s)`, capacité `bash_background` | Lance détaché, garde la sortie en tampon (1 Mo), état en cours / fini + code / arrêté | Rien ne remonte à la gateway ni à l'écran ; aucune notion d'avancement ; **quasi inutilisé** (voir mesure) |
| File de commandes du poste (F-284) | `HostCommandService`, `poste-exec.sh` | Commandes déposées par un autre agent, exécutées **synchrones** | Pas de longue durée, pas d'avancement |
| Routines (F-180 / F-183) | `RoutineService` | Tours d'agent récurrents, compte rendu en fin | Ce sont des tours, pas des process |
| Cap / chantiers (F-196) | parcours du sujet | Avancement **du travail de l'agent** (étapes du plan) | Pas des process système |
| Progression de la synchro Radar (F-100) | `/runner/radar/syncs/*/progress` | Battement d'**un** travail interne du runner | Spécifique, non généralisable |
| Suivi d'un tour | SSE par tour (`LiveTurn`) | Flux vivant **pendant un tour** | Meurt avec le tour ; un process de fond lui survit |

**Mesure prod (30 jours, `runner_audit`)** : 5 930 `bash`, **10** `bash_output`, **4** `kill_shell`. Les longs
process réels sont lancés en `nohup … &` **dans un bash synchrone**, sortie jetée ou dans un journal :

```
cd security-assessment && nohup sa-collect --yes > /dev/null 2>&1 & sleep 20; ls -t …/logs/collect_* | head -1 | xargs tail -25
cd ~/dev/audit-secu-aws/security-assessment; nohup sa-seal --no-pull > /dev/null 2>&1 & sleep 5; ls -t logs/seal_* | head -1
```

Conséquence de conception : **suivre seulement `run_in_background` raterait le cas réel**. Le protocole doit marcher
pour un process **détaché, hors du contrôle du runner**, dont la sortie standard n'est lue par personne. D'où un
**fichier**, pas seulement des lignes de sortie.

## 3. Les standards regardés

| Standard | Ce qu'il fait | Retenu ? |
|---|---|---|
| `tqdm`, barres `pv`, `rsync --info=progress2` | Barre redessinée par `\r` sur stderr | Non : lisible par un humain, pas par une machine ; aucune forme commune |
| **OSC 9;4** (ConEmu, Windows Terminal, Ghostty, systemd 257) | Séquence `ESC ] 9 ; 4 ; état ; pourcent BEL` : le standard *de fait* des terminaux pour une barre de progression | **Oui, lu en bonus** sur la sortie des commandes de fond (pourcentage seul) |
| `sd_notify STATUS=` (systemd) | Une ligne d'état sur une socket | Non : Linux seulement, socket |
| JSON Lines (`docker build --progress=rawjson`, `buildkit`, `terraform -json`) | Un objet JSON par ligne, ajouté au fil de l'eau | **Oui : c'est la forme retenue** |
| Fichier d'état réécrit atomiquement (`.pid`, `status.json`) | Remplacé à chaque étape | Non : renommage atomique pénible en bash/PowerShell, lecture concurrente fragile sous Windows |

## 4. Décisions

- **D1 — La convention `CG_PROGRESS` : des lignes JSON ajoutées à un fichier.** Un process publie en **ajoutant**
  une ligne JSON (une ligne courte ajoutée en `O_APPEND` est atomique en pratique) à
  `$CG_PROGRESS_DIR/<nom>.jsonl`. Sans dépendance : `echo >>` en bash, `open(…, "a")` en Python, `Add-Content` en
  PowerShell. Tous les champs sont **facultatifs** ; chaque ligne **complète** les précédentes (les champs absents
  gardent leur valeur) — on déclare `name`, `pid`, `total`, `log` une fois au début, puis seulement `done`/`step`.

  | Champ | Type | Sens |
  |---|---|---|
  | `name` | texte ≤ 80 | Nom affiché (défaut : le nom du fichier) |
  | `step` | texte ≤ 120 | Étape en cours (« Collecte IAM ») |
  | `done`, `total` | nombres ≥ 0 | Avancement ; pourcentage si `total` > 0 |
  | `unit` | texte ≤ 16 | Unité (« comptes ») |
  | `msg` | texte ≤ 200 | Dernier message |
  | `state` | `running` / `done` / `failed` | État déclaré (défaut `running`) |
  | `exit` | entier | Code de fin |
  | `pid` | entier | Process à surveiller (vivant ou mort) |
  | `log` | chemin ≤ 500 | Journal dont on montre les dernières lignes |

  Lignes invalides ignorées une à une ; une **dernière ligne sans saut de ligne** est une écriture en cours :
  ignorée jusqu'à ce qu'elle soit complète. Le runner ne lit que les **64 derniers Ko** d'un fichier.

- **D2 — Où écrire : `CG_PROGRESS_DIR`, posé par le runner.** Le runner pose `CG_PROGRESS_DIR =
  ~/.claude-gateway/progress/<appel>` dans l'environnement de **chaque** commande `bash` (synchrone ou de fond) ; un
  `nohup` l'hérite. Le sous-dossier porte l'identifiant de l'appel d'outil : la gateway retrouve **le sujet** par
  `runner_audit` (`call_id` → `workspace_id`, même compte, même poste), sans rien demander au script. Lancé à la
  main hors de l'agent, le script retombe sur `~/.claude-gateway/progress/` : il est suivi, rangé sous le **poste**
  sans sujet.

- **D3 — Le minimum sans convention.** Une commande `run_in_background` est **toujours** suivie, même muette : en
  cours / fini / échec / arrêté, durée, 8 dernières lignes, code de fin. Sur sa sortie, le runner lit aussi les
  lignes préfixées `CG_PROGRESS {…}` et les séquences OSC 9;4. Un fichier qui ne dit rien depuis longtemps est
  « silencieux depuis N min » (calculé à l'affichage) ; s'il a déclaré un `pid` mort sans `state` final depuis plus
  de 2 min, il est **perdu** (« arrêté sans le dire »). Un `nohup` sans convention ni fond reste invisible : la
  doctrine dit à l'agent de ne plus lancer ainsi un long process (D6).

- **D4 — Remontée runner → gateway : un instantané par HTTP.** Toutes les 5 s, le runner calcule l'instantané des
  process suivis (fond + fichiers actifs ou finis depuis moins de 24 h, 30 au plus) ; il le pousse
  (`POST /runner/processes`, jeton `X-Runner-Token` vérifié par le contrôleur, comme la Vigie) **seulement s'il a
  changé**, ou toutes les 60 s comme battement. Indépendant du transport (WebSocket ou repli). Rien à suivre ⇒ un seul
  instantané vide, puis le silence. Capacité annoncée : **`process_progress`**. Un runner ancien ne l'annonce pas :
  rien ne change pour lui (ni outil, ni doctrine).

- **D5 — Stockage gateway : table `background_processes`.** Une ligne par (poste, clé du process), compte du jeton,
  sujet déduit par D2. Un process en cours absent d'un instantané devient **perdu** (runner redémarré, fichier
  supprimé). Rétention 7 jours après la fin. Migration additive (nouvelle table) : compatible avec un rollout à deux
  versions. Plusieurs pods : l'état est en base, pas en mémoire.

- **D6 — L'agent instrumente ce qu'il écrit (doctrine stable).** Quand le poste annonce `process_progress`, la
  **description de l'outil `bash`** (littéral stable, préfixe caché intact — rien de volatil) gagne la convention :
  lancer un long process avec `run_in_background` ou le faire publier sa progression ; tout script long écrit par
  l'agent (audit, collecte, migration) publie `name`/`total`/`done`/`step` et un `state` final. Exemples bash,
  Python, PowerShell dans la description, courts.

- **D7 — L'agent lit l'avancement : outil `process_status` (gateway).** Lecture seule de la table, bornée au compte
  et au poste du terminal, sans aller-retour runner. Rend nom, état, étape, %, débit et fin estimée, durée, dernières
  lignes. Déclaré sur un sujet sur poste quand le poste annonce `process_progress` (propriété stable : préfixe intact).

- **D8 — L'écran : un bandeau « En arrière-plan » collé sous l'en-tête du terminal.** Hors du fil (sinon il défile
  et on ne le voit pas en arrivant). Absent quand rien ne tourne ni n'a fini depuis 30 min (0 px : F-207 a gagné la
  hauteur, on ne la reprend pas). Une ligne par process (au plus 3, puis « + N ») : pastille d'état, nom, barre fine
  ou étapes, %, « 12/43 comptes », débit et fin estimée si calculables, dernière étape, durée, poste et sujet si ce
  n'est pas celui du terminal. Un clic déplie les dernières lignes. Encres §21 sur le terminal sombre, îlot clair sur
  la peau Teams et sur les écrans clairs ; la couleur ne porte jamais seule l'état (mot écrit).
  **Tous les process, tous sujets : « Voir travailler » (`/forge/voir`)** — c'est l'écran qui regarde tout ce qui
  travaille, tous postes et sujets ; un panneau « En arrière-plan » au-dessus des terminaux. Choisi plutôt que la
  carte du poste parce qu'on y vient justement pour « est-ce que ça avance », et qu'un process est un travail.

- **D9 — Mise à jour sans minuterie gourmande.** Aucun canal utilisateur poussé n'existe hors d'un tour (le SSE meurt
  avec le tour). Plutôt qu'un nouveau canal SSE par utilisateur (reconnexions, affinité de pod), **un seul relevé
  partagé** (`BackgroundProcessService`) que les écrans « regardent » : toutes les 10 s tant qu'un process est en
  cours, 60 s sinon, **suspendu** quand l'onglet est caché, arrêté quand plus aucun écran ne regarde. L'horloge des
  durées avance sans appel (comme `HostPresenceService`).

- **D10 — Notification de fin (F-185).** Passage d'un process d'au moins **2 min** à fini → `PROCESS_DONE`
  (« Un travail de fond est terminé ») ; à échec ou perdu → `PROCESS_FAILED`. Titres neutres (D4 de F-153 : aucun
  nom ne quitte l'application). Règle D7 de F-185 conservée : pas de push si le terminal est regardé.

- **D11 — Isolation.** Ingestion : compte et poste **du jeton**, jamais du corps. Lecture : filtre `user_id`
  toujours ; `hostId`/`workspaceId` demandés vérifiés comme appartenant au compte (sinon liste vide). Sujet déduit
  seulement d'une ligne `runner_audit` du **même compte et du même poste**.

- **D12 — Mode privé (F-289).** `POST /runner/processes` est sous `/runner/**`, déjà exempté (runners). La lecture
  `GET /api/processes` est sous `/api/**` : la garde s'applique sans rien ajouter (aucune exemption créée).

## 5. Découpage

| SF | Contenu | Estimation |
|---|---|---|
| **SF-293-01** | Gateway : table, `POST /runner/processes` (ingestion, sujet, perdu, rétention), `GET /api/processes`, notifications fin/échec | 1,5 j |
| **SF-293-02** | Runner : parseur de la convention, `CG_PROGRESS_DIR`, suivi des fichiers et des commandes de fond, instantané + envoi, capacité `process_progress` ; scripts de démonstration bash et Python vérifiés en vrai | 1,5 j |
| **SF-293-03** | Agent : outil `process_status`, convention dans la description de `bash` (stable), scène Jarvis | 0,5 j |
| **SF-293-04** | Écran : `BackgroundProcessService`, bandeau du terminal, panneau de « Voir travailler », deux surfaces, AA | 1,5 j |

## 6. Préoccupations transversales

| Préoccupation | Cochée | Composants impactés |
|---|---|---|
| Auth / Principal | Oui (nouvelle route runner) | `RunnerSecurityConfig` (déclaration explicite `POST /runner/processes`), `RunnerTokenAuthenticator` (réemployé, inchangé) |
| Contexte tenant | Oui (sujet déduit) | `BackgroundProcessService` (gateway) lit `runner_audit` filtré par `user_id` + `host_id` ; `GET /api/processes` filtre `user_id` |
| Plans / limites | Non | — |
| Navigation / routing | Non (aucune route Angular ajoutée) | Le bandeau et le panneau s'insèrent dans des écrans existants |

## 7. Risques

- **Runner à mettre à jour** sur les postes pour tout ce qui vient du poste (sans lui : rien ne change, ni régression).
- Un script qui écrit **hors** de `CG_PROGRESS_DIR` n'est pas vu : la doctrine donne la ligne exacte.
- Git Bash sous Windows : `$$` est un pid MSYS. La doctrine donne `$(cat /proc/$$/winpid 2>/dev/null || echo $$)` ;
  sans `pid`, un process n'est jamais déclaré perdu, seulement « silencieux ».
- Rétention et volume : 30 process par instantané au plus, texte borné (8 lignes, 2 000 caractères).
