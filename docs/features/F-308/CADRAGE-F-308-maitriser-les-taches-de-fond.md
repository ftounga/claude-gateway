# Cadrage F-308 — Maîtriser les tâches de fond

**Besoin PO du 2026-12-23** (registre des besoins F-205, id `6994f2b2-610c-4220-88fb-da669cbd180e`, BUG).

> « Très souvent quand il fait des tâches de fond, je le vois il est buggé, là par exemple je sais qu'il a
> arrêté, que la commande SSO n'a pas marché mais derrière il tourne en boucle, en boucle, en boucle. […]
> lui demander de stopper tout, stopper le processus et tout pour pouvoir repartir sur une base saine. »

## Le constat (contexte observé, 23/12 ~15:40, sujet reporting-securite)

Deux `aws sso login --use-device-code` lancés en arrière-plan (`bash_1`, `bash_2`). Code PWHQ-MFPG non validé
à temps ; l'agent a conclu à l'échec, mais `bash_2` restait « en cours, silencieux depuis 8 min ». `kill_shell bash_2`
a répondu « arrêtée », pourtant `pgrep` montrait encore `aws sso login` (PID 12101), qu'il a fallu tuer à la main.
`process_status` affichait aussi « Relevé WAF AWS, fini, depuis 3 min » pour un relevé du 22/12 21:04.

## Quatre défauts, et leur cause lue dans le code

| # | Défaut | Cause (vérifiée dans le code, `origin/main`) |
|---|---|---|
| 1 | `kill_shell` dit « arrêtée » mais l'enfant survit | `BackgroundShell.kill()` fait `process.destroyForcibly()` **sans les descendants**, alors que le bash synchrone (`BashTool`, chemin low) tue `process.descendants()` **puis** le process. L'arbre n'est pas tué. |
| 2 | Une tâche échouée/expirée reste affichée « en cours », sans fin ; le tour peut finir en la laissant orpheline | Un `aws sso login` dont le code device a expiré ne rend pas la main : rien ne marque la tâche `ÉCHEC`/`EXPIRÉ`, et la fin de tour ne vérifie pas qu'aucune tâche de fond du tour n'est restée orpheline. |
| 3 | L'état des travaux n'est pas à jour (« fini depuis 3 min » le lendemain pour un relevé de la veille) | La fraîcheur du relevé (`process_status` / `ProcessDigest`, F-293) n'est pas recalculée fidèlement : un état ancien est resservi tel quel. |
| 4 | Pas de geste « tout arrêter » | Il n'existe ni commande ni bouton qui tue **toutes** les tâches de fond du sujet (et leurs enfants) d'un coup pour repartir sain. |

L'existant à réutiliser : côté runner `BackgroundShell` / `BackgroundShells` (registre, `kill_shell`, `bash_output`),
`BashTool` (le chemin synchrone tue déjà l'arbre — modèle à suivre) ; côté gateway F-293
(`runner/process/BackgroundProcessService`, `ProcessDigest`, `ProcessToolCatalog`/`ProcessToolExecutor`,
table `background_processes`, migration `293-01`). **Aucune table nouvelle attendue.**

## Principe directeur

Quand l'agent arrête une tâche, elle est **vraiment** arrêtée (arbre compris) ; l'état montré est **vrai** et
**frais** ; et le PO peut dire/cliquer **« tout arrêter »** pour repartir d'une base saine. Jamais d'orphelin laissé
derrière soi.

## Découpage

| SF | Objet | Risque |
|---|---|---|
| **SF-308-01** | `kill_shell` tue **l'arbre** de processus (descendants + process), pas seulement le shell | 🟢 |
| **SF-308-02** | Fin de vie fidèle : une tâche de fond échouée/expirée passe en `ÉCHEC`/`EXPIRÉ` ; la fin de tour ne laisse pas de tâche orpheline (constat dit dans le relevé) | 🟠 |
| **SF-308-03** | Fraîcheur de l'état : `process_status`/`ProcessDigest` recalcule l'âge et l'état réels (fin du « fini depuis 3 min » périmé) | 🟠 |
| **SF-308-04** | Geste **« tout arrêter »** — **commande dite à l'agent** (`kill_all_shells`) qui tue toutes les tâches de fond + enfants et le confirme | 🟠 |
| **SF-308-05** | Geste **« tout arrêter »** — **bouton** d'écran (design system, confirmation `MatDialog`) qui déclenche le même arrêt via un endpoint gateway | 🟠 |

**Carve-out (2026-12-23, validé PO)** : SF-308-04 regroupait commande + bouton. La **commande** a été livrée seule (#1980, vérifiée) et le **bouton** sorti en **SF-308-05**, pour ne pas livrer un écran non testé en un seul coup (discipline F-304).

**Dépendances** : SF-308-04 et SF-308-05 réutilisent le kill-arbre de SF-308-01 ; SF-308-05 dépend de la commande/gateway de SF-308-04. Ordre : SF-308-01 → SF-308-02 → SF-308-03 → SF-308-04 → SF-308-05.

## Préoccupations transversales

- **Isolation** : toute lecture/écriture d'état de tâche filtre `user_id` + `workspace_id` (sujet déjà possédé) ; le kill agit sur les processus **du poste** de l'utilisateur via son runner.
- **Navigation / design system** : seule SF-308-04 ajoute un bouton (jetons et composants `DESIGN_SYSTEM.md`).
- **Plans / auth** : aucune.

## Hors périmètre

- Les tâches de fond **de la gateway** (synchros, workers) — ici on vise les **shells** lancés sur le poste par l'agent.
- Relancer/reprendre une tâche tuée (« tout arrêter » repart d'une base saine, il ne reprend pas).
- Un superviseur de processus généraliste hors du modèle F-293.
