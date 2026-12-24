import type { TeamsCard } from '../services/teams-uia.service';
/**
 * Contrats DTO de l'Atelier (F-28 « Claude Code Lite »). Figés par le backend
 * (SF-28-01 workspaces, SF-28-02 boucle tool-use). Le frontend ne communique qu'avec la Gateway
 * (`/api/...`), jamais directement avec un fournisseur IA ; l'isolation `user_id` est garantie
 * côté backend via le JWT porté par l'`authInterceptor`.
 */

import { HostMissionStatus } from '../../shared/mission-status';

export type { HostMissionStatus };

/**
 * Provenance des fichiers d'un projet (F-31 / SF-31-02) : archive `.zip` téléversée, ou dépôt Git
 * cloné dans l'espace d'exécution. Les écrans sont communs ; seuls les gestes disponibles diffèrent.
 */
/**
 * Provenance des fichiers d'un projet. `LOCAL` (F-38 / SF-38-15) : le projet vit **déjà sur la
 * machine** de l'utilisateur — ni archive, ni dépôt. C'est le runner qui en déclare la racine à
 * l'appairage ; la gateway n'apprend au plus que le nom du dossier.
 */
export type WorkspaceSource = 'ARCHIVE' | 'GIT' | 'LOCAL';

/**
 * Cible d'exécution des outils d'un projet (F-38 / SF-38-05, décision D1) : le **sandbox hébergé**
 * chez le fournisseur, ou la **machine de l'utilisateur** via le runner local. Dimension
 * indépendante de la {@link WorkspaceSource} : un dépôt Git cloné sur sa propre machine est un
 * couple `GIT` + `RUNNER` parfaitement légitime.
 */
export type WorkspaceExecutionTarget = 'SANDBOX' | 'RUNNER';

/** Vue résumée d'un workspace (liste). Réponse de `GET /api/workspaces`. */
export interface WorkspaceSummary {
  id: string;
  name: string;
  createdAt: string;
  source: WorkspaceSource;

  /** `owner/repo` pour un projet Git, `null` sinon. */
  gitRepo: string | null;
  /**
   * Cible d'exécution (F-38 / SF-38-05). Champ **additif** : absent d'un backend antérieur ⇒
   * `SANDBOX`, le comportement historique.
   */
  executionTarget?: WorkspaceExecutionTarget;
  /**
   * **Nom du poste** sur lequel ce projet vit (F-49 / SF-49-03), ou `null`/absent s'il n'est
   * rattaché à aucune machine. C'est lui qui porte l'appartenance à l'écran — la liste des projets
   * et l'en-tête du terminal en tirent la pastille, les initiales et la couleur du poste.
   *
   * <p>La **couleur n'est jamais transmise** : elle se calcule à l'écran à partir de ce nom
   * (`shared/host-identity.ts`), ce qui la rend identique d'une session à l'autre et d'un poste de
   * consultation à l'autre. Champ **additif** : absent d'un backend antérieur ⇒ rien n'est
   * affiché.</p>
   */
  hostName?: string | null;
  /**
   * **Identifiant du poste** de ce projet (F-199 / SF-199-01), servi seulement pour un poste de
   * l'utilisateur ; `null` pour un projet sans poste (Hébergé). C'est le « client courant » de
   * l'écran dès l'ouverture du terminal, sans attendre le détail. Champ **additif** : absent
   * (`undefined`) d'un backend antérieur ⇒ repli sur le détail et l'état runner.
   */
  hostId?: string | null;
  /**
   * **État de mission** du poste sur lequel ce projet vit (F-60 / SF-60-02), ou `null`/absent quand
   * le projet n'est rattaché à aucune machine.
   *
   * <p>Il voyage avec `hostName`, par la même lecture et sous la même isolation : c'est ce qui
   * permet à la liste des projets et à l'en-tête du terminal de dire **où en est la mission** sans
   * un appel de plus. Champ **additif** : absent d'un backend antérieur ⇒ lu comme `ACTIVE`.</p>
   */
  hostMissionStatus?: HostMissionStatus | null;
  /**
   * Vrai si cette ligne est le **terminal du poste** (F-74 / SF-74-01) et non un projet : le
   * terminal rattaché à la machine, posé à sa racine, pour les gestes qui n'appartiennent à aucun
   * projet — cloner un dépôt le premier jour, monter un VPN, lancer `terraform`.
   *
   * <p>La liste latérale le **montre** — c'est par là qu'on y revient — avec son icône propre et
   * **sans** le geste « supprimer le projet » : il n'en est pas un, et il se supprime avec son
   * poste. Champ **additif** : absent d'un backend antérieur ⇒ `false`, un projet.</p>
   */
  hostTerminal?: boolean;
  /**
   * Vrai si cette ligne est le **terminal Teams** (F-89 / SF-89-01) : le terminal où l'on parle de
   * réunions et de conversations, et **le seul** où le fil sache afficher autre chose que du texte.
   *
   * <p>Comme le terminal du poste, la liste le montre avec son icône propre et **sans** le geste
   * « supprimer le projet ». Champ **additif** : absent d'un backend antérieur ⇒ `false`.</p>
   */
  teamsTerminal?: boolean;
  /**
   * Vrai si cette ligne est le **fil Jarvis** du compte (F-245 / SF-245-01) : le fil commun à ce qui n'appartient à
   * aucun sujet. Le serveur le place **en tête** de la liste ; il n'a pas le geste « supprimer le projet » (le serveur
   * le refuse, 400). Champ **additif** : absent d'un backend antérieur ⇒ `false`.
   */
  jarvisThread?: boolean;
}

/** Corps de `POST /api/workspaces/{id}/git/push` (F-31 / SF-31-04). Les deux champs sont facultatifs. */
export interface GitPushRequest {
  branch?: string;
  message?: string;
}

/**
 * Résultat d'une publication sur branche (F-31 / SF-31-04).
 *
 * `pushed` est **constaté auprès de GitHub** par le backend, pas déduit de ce que l'agent répond :
 * un agent peut annoncer « poussé » sans l'avoir fait. Quand il vaut `false`, `compareUrl` est nul et
 * `reply` porte la cause.
 */
export interface GitPushResult {
  branch: string;
  pushed: boolean;
  compareUrl: string | null;
  reply: string;
}

/**
 * Corps de `POST /api/workspaces/{id}/git/pull-request` (F-31 / SF-31-05).
 *
 * La branche est **obligatoire** : c'est celle que l'utilisateur vient de publier. La deviner
 * ouvrirait la mauvaise pull request le jour où il en a publié deux.
 */
export interface GitPullRequestRequest {
  branch: string;
  title?: string;
  body?: string;
}

/**
 * Résultat d'une ouverture de pull request (F-31 / SF-31-05).
 *
 * `created` est **constaté auprès de GitHub** par le backend, jamais déduit de ce que l'agent
 * répond : il peut annoncer une création qui n'a pas eu lieu. Quand il vaut `false`, `url` et
 * `number` sont nuls et `reply` porte la cause.
 */
export interface GitPullRequestResult {
  branch: string;
  created: boolean;
  url: string | null;
  number: number | null;
  reply: string;
}

/** Corps de `POST /api/workspaces/git` (F-31 / SF-31-02). Aucun secret : le jeton est déjà enregistré. */
export interface CreateGitWorkspaceRequest {
  repoUrl: string;
  branch?: string;
  name?: string;
}

/**
 * Vue détaillée d'un workspace : métadonnées + arborescence (chemins relatifs).
 * Réponse de `GET /api/workspaces/{id}` et de `POST /api/workspaces`.
 */
export interface WorkspaceDetail {
  id: string;
  name: string;
  fileCount: number;
  files: string[];
  createdAt: string;
  source: WorkspaceSource;

  /**
   * **Poste** sur lequel ce projet vit (F-48 / SF-48-01), ou `null`/absent s'il n'est rattaché à
   * aucune machine — l'état d'un projet qu'on vient de créer.
   *
   * <p>C'est le déplacement d'unité de F-48 : la racine, le runner et l'appairage appartiennent à la
   * machine, et le projet n'est qu'un dossier dessous. Ce que le runner déclare de la machine — sa
   * racine, son système, ses droits, son interpréteur — se lit donc sur le poste, plus sur le
   * projet.</p>
   */
  hostId?: string | null;

  /**
   * Chemin du projet **relatif à la racine du poste**, séparateur `/`. La chaîne vide désigne la
   * racine elle-même ; `null`/absent, un projet non rattaché.
   */
  projectPath?: string | null;

  /**
   * Vrai si ce workspace est le **terminal du poste** (F-74 / SF-74-01) et non un projet. Champ
   * **additif** : absent d'un backend antérieur ⇒ `false`.
   */
  hostTerminal?: boolean;
  /**
   * Vrai si ce workspace est le **terminal Teams** (F-89 / SF-89-01). C'est **le** champ qui décide
   * de la peau du terminal et du droit d'y afficher des blocs riches : un terminal de projet reste
   * textuel pour toujours. Champ **additif** : absent ⇒ `false`.
   */
  teamsTerminal?: boolean;
  /** URL publique du dépôt (jamais le jeton), `null` pour un projet d'archive. */
  gitRepoUrl: string | null;
  /** `owner/repo`, `null` pour un projet d'archive. */
  gitRepo: string | null;
  /** Branche montée dans l'espace d'exécution, `null` pour un projet d'archive. */
  gitBranch: string | null;
  /**
   * Vrai si l'arborescence est **partielle** (dépôt volumineux). Le dire évite de faire conclure
   * qu'un fichier absent de la liste n'existe pas.
   */
  truncated: boolean;
  /**
   * Chemin du fichier d'instructions du projet (F-34 / SF-34-01) — `CLAUDE.md`, ou son repli
   * `.atelier/instructions.md` — ajouté au prompt de l'agent à la **prochaine ouverture de
   * session**. `null` (ou absent) si le projet n'en porte pas : l'écran n'affiche alors rien.
   */
  instructionsPath?: string | null;
  /**
   * Vrai si le projet demande l'autorisation avant d'exécuter une commande (F-33 / SF-33-01).
   * Champ **additif** : absent d'un backend antérieur ⇒ `false`, le comportement historique.
   */
  askBeforeBash?: boolean;
  /**
   * Cible d'exécution des outils (F-38 / SF-38-05) : `SANDBOX` (sandbox hébergé) ou `RUNNER` (la
   * machine de l'utilisateur). Champ **additif** : absent d'un backend antérieur ⇒ `SANDBOX`.
   */
  executionTarget?: WorkspaceExecutionTarget;
}

/** Corps de `PUT /api/workspaces/{id}/execution-target` (F-38 / SF-38-05). */
export interface ExecutionTargetRequest {
  executionTarget: WorkspaceExecutionTarget;
}

/**
 * État runner d'un projet (F-38 / SF-38-02), réponse de `GET /api/workspaces/{id}/runner/status`.
 *
 * <p>`connected` n'est **pas** du temps réel : depuis F-97 / SF-97-01, le backend le calcule à partir
 * de la **seule** fraîcheur du dernier battement (`app.runner.heartbeat.stale-after`, 90 s par
 * défaut). Un runner coupé en silence reste donc annoncé connecté jusqu'à ce délai — c'est pourquoi
 * l'écran **date** l'état (« en ligne · vu il y a 12 s ») et le lit dans `HostPresenceService`, que
 * tout refus « poste hors ligne » met à jour sur-le-champ (F-97 / SF-97-02).</p>
 */
export interface RunnerStatus {
  connected: boolean;
  /**
   * Le poste porte **un jeton encore utilisable** — ni révoqué, ni expiré (F-82 / SF-82-04).
   *
   * Il se lit **avec** `connected`, jamais à sa place. « Non connecté mais appairé » est le cas
   * d'une machine qu'on rallume : il ne lui faut **aucun code d'appairage**, seulement qu'on
   * relance le runner, qui retrouve passerelle et racine à côté de son jeton (F-46 / SF-46-01).
   * Après un coupe-circuit (SF-38-08) il repasse à `false`, et l'écran redemande un code — le seul
   * geste qui puisse alors aboutir.
   *
   * Champ **additif** : une gateway antérieure ne l'envoie pas, et son absence se lit comme
   * `false` — le parcours complet, c'est-à-dire le comportement d'avant.
   */
  paired?: boolean;
  /** Dernier signe de vie observé, ou `null` si aucun runner ne s'est jamais signalé. */
  lastSeenAt: string | null;
  /**
   * Genre d'interpréteur **élu** par le runner et déclaré à la gateway (F-38 / SF-38-27), relevé
   * avec l'état depuis F-45 / SF-45-05 : `posix`, `powershell` ou `cmd`.
   *
   * Champ **additif** et facultatif : une gateway antérieure ne l'envoie pas, un runner antérieur
   * n'en a jamais déclaré. L'écran **omet la ligne** dans ce cas — jamais « inconnu », qui se
   * lirait comme un défaut.
   */
  shell?: string | null;
  /**
   * **Poste** dont cet état est celui (F-48 / SF-48-01), ou `null` quand le projet n'est rattaché à
   * aucune machine. C'est lui que visent le coupe-circuit et la génération d'un code d'appairage.
   */
  hostId?: string | null;
  /** Nom du poste, ou `null` quand le projet n'est rattaché à aucune machine. */
  hostName?: string | null;
  /**
   * Dernier segment de la racine que le runner a déclarée (ex. `dev`), jamais le chemin absolu.
   * `null` tant qu'aucun runner ne s'est appairé sur ce poste.
   */
  rootName?: string | null;
  /**
   * Vrai si le runner de ce poste tourne avec les droits de l'**administrateur** (F-38 / SF-38-18).
   * Lu là où l'on autorise une commande : c'est le seul endroit où l'information change une
   * décision.
   */
  elevated?: boolean;
}

/**
 * Un **poste** (F-48 / SF-48-01) : une machine connectée, avec une racine et un runner, appairée
 * **une seule fois**. Réponse de `GET /api/runner-hosts`.
 *
 * <p>Tout ce que la gateway sait de la machine est **déclaré par le runner**, jamais deviné :
 * `rootName` n'est que le dernier segment de la racine, jamais le chemin absolu.</p>
 */
export interface RunnerHost {
  id: string;
  /** Nom libre, choisi par l'utilisateur — rien n'empêche d'y mettre le nom d'un client. */
  name: string;
  /** Dernier segment de la racine déclarée (ex. `dev`), ou `null` tant qu'aucun runner ne s'est appairé. */
  rootName?: string | null;
  os?: string | null;
  /** `posix`, `powershell` ou `cmd`, ou `null` si aucun runner ne l'a déclaré. */
  shell?: string | null;
  /** Vrai si le runner tourne avec les droits de l'administrateur (F-38 / SF-38-18). */
  elevated?: boolean | null;
  /** Un runner de ce poste est joignable maintenant, tous replicas confondus. */
  connected: boolean;
  /**
   * **État de mission** déclaré par le propriétaire (F-60 / SF-60-01) : `ACTIVE`, `PENDING` ou
   * `CLOSED`. Indépendant de `connected`, qui est l'état **technique** : un poste éteint peut
   * porter une mission active en pause, un poste connecté une mission close qu'on n'a pas rangée.
   */
  missionStatus?: HostMissionStatus | null;
  lastSeenAt?: string | null;
  createdAt: string;
}

/** Corps de création et de renommage d'un poste (F-48 / SF-48-01). */
export interface RunnerHostRequest {
  name: string;
  /** Espace où le poste naît (F-106 / SF-106-01) ; absent = la Forge. */
  space?: ClientSpace;
}

/**
 * Les deux **espaces** d'un client (F-106 / SF-106-01) : la Forge (faire) et la Vigie (piloter). Un
 * poste reste une seule entité ; les espaces sont deux regards sur lui.
 */
export type ClientSpace = 'FORGE' | 'VIGIE';

/**
 * Corps de `PUT /api/runner-hosts/{id}/mission` (F-60 / SF-60-01) : l'état de mission **déclaré**.
 *
 * <p>Chemin distinct du renommage à dessein : un corps de renommage qui n'enverrait pas l'état
 * remettrait la mission « en cours » sans que personne l'ait demandé.</p>
 */
export interface HostMissionRequest {
  missionStatus: HostMissionStatus;
}

/**
 * Corps de `PUT /api/workspaces/{id}/host` (F-48 / SF-48-01) : **rattacher** un projet à un poste.
 *
 * <p>C'est le geste qui remplace un appairage. Le poste est appairé une fois ; ouvrir un projet de
 * plus sous sa racine ne coûte plus que cette requête.</p>
 */
export interface AttachHostRequest {
  /** Poste visé, ou `null` pour détacher le projet. */
  hostId: string | null;
  /** Chemin relatif sous la racine du poste ; vide = la racine elle-même. */
  projectPath?: string;
}

/**
 * Code d'appairage runner (F-38 / SF-38-01), réponse de
 * `POST /api/workspaces/{id}/runner/pairing-code`. **À usage unique**, TTL court
 * (`app.runner.pairing-code-ttl`, 5 min par défaut) : il n'apparaît qu'ici, n'est jamais réexposé
 * par l'API, et ne doit donc être ni stocké ni ré-affiché après consommation.
 */
/**
 * Formats de runner disponibles sur la gateway (F-44 / SF-44-02, étendu par SF-44-03).
 *
 * Les champs autres que `jar` portent les **paquets autonomes** — le runner et sa propre JVM —
 * pour les postes où aucun Java 21 n'est installable : Windows, puis macOS Apple Silicon et Intel.
 * Une gateway déployée avant F-44 les renvoie tous à `false`, une gateway déployée entre SF-44-02
 * et SF-44-03 n'a que celui de Windows : l'écran masque alors les formats absents au lieu d'offrir
 * un lien mort.
 */
export interface RunnerDownloadFormats {
  jar: boolean;
  windowsPackage: boolean;
  macosAarch64Package: boolean;
  macosX64Package: boolean;
}

/**
 * Relais `px` servis par **cette** gateway (F-59 / SF-59-01).
 *
 * L'assistant proxy le faisait télécharger depuis GitHub — souvent bloqué **par catégorie** sur un
 * poste d'entreprise, ce qui enferme l'utilisateur : il lui faut le relais pour sortir, et une
 * sortie pour l'obtenir. Le domaine de la gateway, lui, est forcément autorisé.
 *
 * `license` porte la notice **MIT** de `px` : sans elle, la gateway ne sert **aucune** archive — la
 * redistribution en dépend. Une gateway déployée avant F-59 renvoie tout à `false`, et l'écran
 * retombe alors sur le lien GitHub au lieu d'offrir un lien mort.
 */
export interface ProxyRelayFormats {
  windows: boolean;
  macosAarch64: boolean;
  linuxX64: boolean;
  license: boolean;
  /** Version amont servie, citée à l'écran (ex. `v0.11.0`). */
  version: string;
}

export interface RunnerPairingCode {
  code: string;
  expiresAt: string;
}

/**
 * Ligne du journal d'activité du runner (F-38 / SF-38-08, décision D11), réponse de
 * `GET /api/workspaces/{id}/runner/audit`. Elle dit **ce qui a été fait** sur la machine — jamais
 * le contenu lu ni la sortie produite.
 */
export interface RunnerAuditEntry {
  id: string;
  callId: string;
  /**
   * `list_files` | `read_file` | `write_file` | `edit_file` | `search_files` | `bash` |
   * `bootstrap` | `kill_switch`.
   */
  tool: string;
  /** Chemin, terme recherché ou commande. `null` pour un listage. */
  target: string | null;
  /** `OK` | `ERROR` | `DENIED` | `TIMEOUT` | `CANCELLED`. */
  outcome: string;
  errorCode: string | null;
  exitCode: number | null;
  durationMs: number | null;
  bytes: number | null;
  createdAt: string;
}

/**
 * Résultat du coupe-circuit (F-38 / SF-38-08), réponse de
 * `POST /api/workspaces/{id}/runner/kill`. Le projet repasse en cible `SANDBOX` : la boucle ne
 * route plus rien vers la machine, et le runner ne peut plus se reconnecter (jetons révoqués).
 */
export interface RunnerKillResult {
  revokedTokens: number;
  disconnected: boolean;
  /**
   * Nombre de projets du poste ramenés à la cible `SANDBOX` (F-48 / SF-48-01). On ne coupe pas un
   * dossier mais une machine : ne ramener qu'un projet laisserait les autres pointer vers un runner
   * mort.
   */
  workspacesReturned: number;
}

/** Contenu texte d'un fichier du workspace. Réponse de `GET /api/workspaces/{id}/file?path=`. */
export interface FileContent {
  path: string;
  content: string;
}

/** Corps de `PUT /api/workspaces/{id}/file?path=`. */
export interface WriteFileRequest {
  content: string;
}

/** Rôle d'un message Atelier tel que persisté par le backend. */
export type AtelierRole = 'USER' | 'ASSISTANT' | 'LINK';

/**
 * F-245 / SF-245-03 — la cible d'une **ligne-lien** du fil Jarvis : le sujet, le chantier (ou `null`), la réponse
 * d'Opus une fois le tour fini, et l'état.
 */
export interface AtelierMessageLink {
  workspaceId: string;
  chantier: number | null;
  messageId: string | null;
  status: 'EN_COURS' | 'FAIT' | 'ECHEC';
}

/**
 * Modification d'un fichier constatée par le backend à la resynchronisation d'un tour (F-37 /
 * SF-37-01) : **ce qui a changé**, et pas seulement le chemin touché.
 *
 * Le diff est déjà calculé et **borné** côté serveur — l'écran ne le recalcule jamais, il le lit.
 */
export interface AtelierFileDiff {
  /** Chemin relatif au workspace. */
  path: string;
  /** Le fichier n'existait pas avant ce tour : le diff est un ajout intégral. */
  added: boolean;
  /** Diff unifié (lignes `@@`, ` `, `-`, `+`), séparateur `\n`. Vide si `unreadable`. */
  diff: string;
  addedLines: number;
  removedLines: number;
  /** Lignes de diff écartées par la borne par fichier ; `0` si le diff est complet. */
  omittedLines: number;
  /** Contenu non textuel : aucune comparaison n'était possible. */
  unreadable: boolean;
}

/**
 * Les **blocs riches** qu'un bloc de transcription peut porter (F-89, F-109, F-110, F-175, F-177, F-179,
 * F-205, F-212, F-213). Le compte rendu persisté les porte (`AtelierTurnReport.Block`) : la relecture
 * (`toThreadItem`) doit les rendre tels quels (F-212 / SF-212-06).
 */
export const ATELIER_RICH_BLOCK_FIELDS = [
  'card', 'email', 'page', 'attente', 'handoff', 'proposal', 'besoin', 'proof', 'video', 'audio', 'gallery',
] as const;

export type AtelierRichBlockField = (typeof ATELIER_RICH_BLOCK_FIELDS)[number];

/**
 * Transcription d'un tour Terminal telle que stockée (F-30 SF-30-09) : commandes appariées à leurs
 * sorties côté backend, coût du tour, et nombre de blocs omis par la borne de persistance.
 */
export interface AtelierPersistedTranscript {
  blocks: ({
    tool: string;
    command: string | null;
    toolUseId: string | null;
    output: string;
    hasOutput: boolean;
    error: boolean;
    /**
     * Fil d'exécution dont vient la commande (F-35 / SF-35-02). Absent ou `null` pour un run
     * séquentiel — et pour tous les tours écrits avant F-35, qui restent lisibles sans marquage.
     */
    threadId?: string | null;
  } & Partial<Pick<AtelierTerminalBlock, AtelierRichBlockField>>)[];
  omittedBlocks: number;
  inputTokens: number;
  outputTokens: number;
  activeSeconds: number;
  /**
   * Le tour s'est arrêté sur une demande d'interruption (F-32 SF-32-01). Absent des tours écrits
   * avant cette version : traité comme `false`.
   */
  interrupted?: boolean;
  /**
   * Le tour s'est arrêté sur le **plafond de dépense du run** (F-36 SF-36-01). Absent des tours
   * écrits avant cette version : traité comme `false`.
   */
  budgetReached?: boolean;
  /**
   * Modifications de fichiers du tour (F-37 / SF-37-01). **Absent** des tours écrits avant cette
   * version, et des tours qui n'ont rien modifié : traité comme une liste vide.
   */
  diffs?: AtelierFileDiff[];
  /**
   * Ce que le tour a coûté, formaté en euros (F-133 / SF-133-02). La passerelle ne le met dans le
   * relevé relu que pour l'**administrateur** ; il est absent des relevés d'avant F-133.
   */
  costEur?: string;
  /** Les suites proposées par l'agent (F-192 / SF-192-01), relues au rechargement. */
  nextSteps?: AtelierNextStep[];
  /** L'avancement du chantier guidé ouvert au moment des suites (F-196 / SF-196-01), sinon absent. */
  nextStepsChantier?: AtelierNextStepsChantier | null;
  /** Le contrôle des faits des messages prêts à partir (F-304), lu par `normalizeFactChecks`. */
  factCheck?: unknown;
  /** Les questions d'un tour découpé (F-210 / SF-210-01), lues par `normalizeTurnQuestions`. */
  questions?: unknown;
  /** Les réponses par question (F-210 / SF-210-02). */
  answers?: unknown;
}

/**
 * Une pièce jointe attachée à un message (F-169 / SF-169-02) : le chemin où l'agent l'a lue et sa
 * taille en octets. Le binaire ne repasse jamais par le message (Provider-First : `read_file`).
 */
export interface DepositedFileRef {
  path: string;
  size: number;
  /** L'identifiant du dépôt (F-228) : la puce ouvre son aperçu. Absent d'une passerelle antérieure. */
  id?: string | null;
}

/** Message de l'historique. Réponse de `GET /api/workspaces/{id}/chat`. */
export interface AtelierMessage {
  id: string;
  role: AtelierRole;
  content: string;
  createdAt: string;
  /** Transcription du tour Terminal (F-30 SF-30-09) ; absente pour les tours du mode Assistant. */
  terminal?: AtelierPersistedTranscript | null;
  /**
   * Pièces jointes envoyées avec ce message (F-169 / SF-169-02) : chemin + taille, pour le rendu dans
   * la bulle au rechargement. Vide / absent pour un message sans pièce jointe (et d'avant SF-169-02).
   */
  files?: DepositedFileRef[];
  /**
   * L'origine du message (F-231 / SF-231-06) : `JARVIS` pour une demande dite à la voix et sa réponse ; absent ou
   * `null` pour un message tapé (et tout message d'avant F-231).
   */
  via?: 'JARVIS' | null;
  /**
   * F-235 / SF-235-06 — le cerveau qui a tenu le message : `FAST` (réponse rapide de Jarvis, jamais rejouée à Opus),
   * `DELEGATED` (demande d'un tour Opus lancé par Jarvis) ; absent sinon.
   */
  brain?: 'FAST' | 'DELEGATED' | null;
  /**
   * Le fil du message (F-221 / SF-221-01, servi par la gateway) : le numéro du chantier, ou `null` pour le fil commun.
   * F-246 / SF-246-02 : le volet d'un chantier replie le passé commun (messages d'autres fils). Absent d'un serveur d'avant.
   */
  chantier?: number | null;
  /** F-245 / SF-245-03 — la cible d'une ligne-lien (`role = LINK`) ; absent ou `null` pour tout autre message. */
  link?: AtelierMessageLink | null;
  /**
   * F-282 / SF-282-04 — `true` si l'utilisateur a marqué ce message « suite de la réponse précédente » (bouton
   * « ↪ Suite ») ; absent sinon (et pour tout message d'avant).
   */
  continuation?: boolean | null;
  /**
   * F-285 / SF-285-01 — la carte Teams de ce message (les messages Teams qu'il a envoyés) ; absente sinon. Pur rendu :
   * `content` reste le texte reçu par l'agent.
   */
  teams?: TeamsCard | null;
}

/** Action de fichier réalisée par l'agent pendant un tour : `type` = `read` ou `write`. */
export interface AtelierAction {
  type: string;
  path: string;
}

/**
 * Mode d'un tour d'agent (F-120 / SF-120-02), à l'image du *plan mode* de Claude Code.
 * - `ANSWER_PLAN` : l'agent répond / propose un plan sans exécuter de mutation.
 * - `ACT` : panoplie complète, comportement historique. **Défaut** du sélecteur.
 */
export type AtelierTurnMode = 'ANSWER_PLAN' | 'ACT';

/** Corps de `POST /api/workspaces/{id}/chat`. `mode` absent ⇒ `ACT` côté serveur. */
export interface AtelierChatRequest {
  message: string;
  mode?: AtelierTurnMode;
  /**
   * Identifiants des dépôts joints à CE message (F-169 / SF-169-02) : le backend les associe
   * exactement à ce message (isolation `user_id`+`workspace_id`). Absent / vide ⇒ fenêtre temporelle
   * historique (F-115), rétrocompat stricte.
   */
  attachedDepositIds?: string[];
  /**
   * F-282 / SF-282-04 — l'utilisateur dit que cet envoi est la SUITE de la réponse précédente. Absent ⇒ demande
   * indépendante, quel que soit le délai depuis la réponse.
   */
  continuation?: boolean;
}

/** Réponse de `POST /api/workspaces/{id}/chat`. */
export interface AtelierChatResponse {
  reply: string;
  actions: AtelierAction[];
  messageId: string;
}

/**
 * Étape d'action relayée au fil de l'eau par le flux SSE de `POST /api/workspaces/{id}/chat/stream`
 * (événement `action`, SF-28-05). `path` est absent pour `list`.
 */
export interface AtelierStreamAction {
  /**
   * Type d'étape. **Chaîne libre volontairement** (contrat de messages runner §3) : le backend peut
   * en ajouter (`bash` arrive en SF-38-07) et l'écran doit tolérer un type qu'il ne connaît pas
   * plutôt que de l'afficher sous une étiquette fausse.
   */
  type: string;
  path?: string;
  /**
   * Sortie de la commande accumulée au fil de l'eau (F-38 / SF-38-07, événement SSE `output`).
   * Absente pour toute étape autre que `bash`.
   */
  output?: string;
  /** La question du tour à laquelle l'étape est rattachée (F-210 / SF-210-01) ; absente hors découpage. */
  question?: number;
}

/** L'état d'une question d'un tour découpé (F-210 / SF-210-01). */
export type AtelierTurnQuestionState = 'EN_COURS' | 'EN_ATTENTE' | 'TERMINEE' | 'NON_ABOUTIE';

/** Une question annoncée par l'agent (`decouper_demande`), telle que la gateway la relaie. */
export interface AtelierTurnQuestion {
  id: number;
  libelle: string;
  dependsOn: number | null;
  state: AtelierTurnQuestionState;
  /** Les appels d'outils rattachés à la question (identifiants de la transcription persistée). */
  toolUseIds: string[];
}

/** La réponse à une question (F-210 / SF-210-02), rendue en carte par SF-210-04. */
export interface AtelierQuestionAnswer {
  id: number;
  libelle: string;
  status: AtelierTurnQuestionState;
  essential: string | null;
  body: string;
  nextSteps: AtelierNextStep[];
  chantier: AtelierNextStepsChantier | null;
}

/** Les questions d'un tour (SSE `questions`, `terminal_json.questions` / `answers`). */
export interface AtelierTurnQuestions {
  questions: AtelierTurnQuestion[];
  /** Une seule réponse attendue : la seconde remplace la première, ou en dépend fortement. */
  fusion: { raison: string } | null;
  /** Les réponses par question (dernier instantané, SF-210-02) ; absentes pendant le tour. */
  answers?: AtelierQuestionAnswer[];
}

/** Métadonnées de fin de flux d'atelier (événement SSE `done`, SF-28-05). */
export interface AtelierStreamDone {
  reply: string;
  actions: AtelierAction[];
  messageId: string;
  /**
   * Consommation du tour, cache compris (F-39 / SF-39-15). **Optionnelle** : un backend antérieur
   * ne l'émet pas, et l'écran n'affiche alors aucun coût — mieux vaut ne rien dire qu'annoncer
   * « 0 token » (même règle qu'un relevé manqué côté agent, F-30 / SF-30-05).
   */
  inputTokens?: number;
  outputTokens?: number;
  /** Durée d'horloge du tour, en secondes (F-39 / SF-39-15). */
  activeSeconds?: number;
  /**
   * Le tour s'est arrêté sur le **plafond de consommation** de ce message (F-39 / SF-39-15) —
   * jamais sur le budget de temps, qui dit déjà sa cause dans `reply`.
   */
  budgetReached?: boolean;
  /**
   * Une précision arrivée pendant la réponse finale ouvre aussitôt un **tour de suite** dans le même
   * flux (F-84 / SF-84-06) : ce `done` n'est pas la fin du flux. Absent ⇒ fin.
   */
  followUp?: boolean;
  /**
   * Ce que le tour a coûté, déjà formaté en euros par la passerelle (F-133 / SF-133-02).
   * **Absent pour qui n'est pas administrateur** : le montant ne quitte pas le serveur.
   */
  costEur?: string;
  /**
   * Le modèle a **soumis un plan à approbation** ce tour (F-121 / SF-121-10, `exit_plan_mode`) :
   * l'écran propose alors « Approuver & exécuter ». Absent/faux ⇒ aucun plan en attente.
   */
  planSubmitted?: boolean;
  /**
   * Les suites proposées par l'agent en fin de réponse (F-192 / SF-192-01) — « Et maintenant ? ».
   * Absent (backend antérieur) ou vide ⇒ aucun panneau.
   */
  nextSteps?: AtelierNextStep[];
  /** L'avancement du chantier guidé ouvert (F-196 / SF-196-01) ; absent/`null` hors chantier ouvert. */
  nextStepsChantier?: AtelierNextStepsChantier | null;
  /** Le contrôle des faits des messages prêts à partir (F-304 / SF-304-03) ; absent sans bloc contrôlé. */
  factCheck?: unknown;
}

/** Nature d'une suite proposée (F-192) : quatre mots, toujours les mêmes, pour lire vite. */
export type AtelierNextStepLabel = 'VERIFIER' | 'CONTINUER' | 'LIVRER' | 'RISQUE';

/**
 * Une suite proposée par l'agent principal à la fin de sa réponse (F-192 / SF-192-01) : un titre, le
 * fait du tour qui la fonde, sa nature, et la demande complète qui ira dans la saisie — sans envoi.
 */
export interface AtelierNextStep {
  title: string;
  why: string;
  label: AtelierNextStepLabel;
  request: string;
  /**
   * Rattachement validé par la gateway (F-196 / SF-196-01), en chantier guidé ouvert seulement :
   * une étape du plan, ou un approfondissement hors plan. Absent en Libre.
   */
  scope?: AtelierNextStepScope;
  /** Numéro (1…) de l'étape du plan réel, pour une suite `CHANTIER`. */
  stepIndex?: number;
  /** Le chantier ouvert de rattachement (F-206 / SF-206-03) : le focus ou un autre. */
  chantier?: number;
  /** Titre court de cette étape, lu dans le plan réel. */
  stepTitle?: string;
  /** La colonne (F-209) quand un chantier est ouvert : « Chantier » ou « Hors chantier ». Absent sinon. */
  column?: 'CHANTIER' | 'HORS';
  /** Ce qui bloque l'étape visée (F-209) : « étape 3 », « attente cert-gino ». */
  blockedBy?: string[];
  /** Les prérequis de l'étape visée, calculés depuis le plan, par niveau (F-209). */
  prerequisites?: AtelierNextStepPrerequisite[];
}

/**
 * Un prérequis d'une suite (F-209) : une étape du plan non faite dont l'étape visée dépend. Même niveau ⇒
 * en parallèle ; niveaux croissants ⇒ dans l'ordre. Deux étapes EXTERNE ne partagent jamais un niveau.
 */
export interface AtelierNextStepPrerequisite {
  step: number;
  title: string;
  risk: string;
  level: number;
}

/** Rattachement d'une suite au chantier (F-196). */
export type AtelierNextStepScope = 'CHANTIER' | 'APPROFONDISSEMENT';

/** L'avancement du chantier guidé ouvert (F-196 / SF-196-01) : étapes faites ou vérifiées / total. */
export interface AtelierNextStepsChantier {
  number: number;
  done: number;
  total: number;
  /** L'avancement des autres chantiers ouverts portant un plan (F-206 / SF-206-03), sinon absent. */
  others?: AtelierNextStepsChantier[] | null;
  /** Le titre du chantier (F-209 : en-tête « Chantier N — titre »), sinon absent. */
  title?: string | null;
}

/** L'envoi est devenu une précision du tour qui tournait déjà (F-84 / SF-84-06). */
export interface AtelierTurnSteered {
  steerId: string;
  turnId: string | null;
  /** Instant d'ouverture du tour rejoint, en ms heure serveur ; 0 quand inconnu. */
  startedAt: number;
}

/** Une précision déposée dans le tour, annoncée à toutes ses vues (F-84 / SF-84-06). */
export interface AtelierSteerQueued {
  steerId: string;
  text: string;
}

/** Une précision lue par le modèle, à l'étape dite (F-84 / SF-84-06). */
export interface AtelierSteerApplied {
  steerId: string;
  step: number;
}

/** Réponse de `POST /chat/steer` (F-84 / SF-84-06). */
export interface AtelierSteerAccepted {
  steerId: string;
  turnId: string;
}

/** Callbacks du streaming de l'atelier (SF-28-05). */

/** Une étape du plan de travail de l'agent (F-39 / SF-39-13). */
export interface AtelierPlanStep {
  title: string;
  /** `pending` | `active` | `done` — une seule étape est active à la fois. */
  status: string;
}

/** Transition de compaction du fil (F-162 / SF-162-03), événement SSE `compaction`. */
export interface AtelierCompactionEvent {
  /** Vrai = elle démarre (barre indéterminée) ; faux = elle est finie. */
  running: boolean;
  /** Nombre de tours résumés, connu à la fin ; `0` quand rien n'a finalement été écrit. */
  summarizedTurns: number;
}

/** Un détail retrouvé par `recall` (F-162 / SF-162-03), événement SSE `recall`. */
export interface AtelierRecallEvent {
  /** Le repère du/des tour(s) retrouvé(s), déjà mis en forme (« tour 34 » / « tours 12, 34 »). */
  repere: string;
}

/**
 * Résultat d'une **compaction manuelle** (F-162 / SF-162-04), réponse de `POST .../chat/compact`.
 * Compaction **douce** : elle conserve le résumé, contrairement au « Nouveau départ ».
 */
export interface AtelierCompactResult {
  /** Vrai si des tours anciens ont été résumés ; faux quand il n'y avait rien à compacter. */
  compacted: boolean;
  /** Nombre de tours résumés — `0` si rien n'a été écrit ; alimente le marqueur « Conversation compactée · N ». */
  summarizedTurns: number;
}

export interface AtelierStreamHandlers {
  onAction: (action: AtelierStreamAction) => void;
  onText: (text: string) => void;
  onDone: (done: AtelierStreamDone) => void;
  /**
   * Le tour a été refusé. `reason` n'accompagne que les refus qui ont une précision à donner —
   * la porte du runner (F-161 / SF-161-01) y nomme le poste et l'ancienneté de son dernier signe.
   */
  onError: (code: string, reason?: string) => void;
  /**
   * Le flux d'émission s'est **refermé sans événement final** (F-131 / SF-131-01) : ni `done`
   * (non-suite), ni `error`. Le transport est tombé (SSE coupé, proxy, réseau) alors que le serveur a
   * peut-être fini — c'est le cas du spinner qui tournait sans fin. **Optionnel** : un appelant qui ne
   * s'y abonne pas se comporte exactement comme avant. Jamais appelé après un `done` non-suite ou un
   * `error` déjà émis.
   */
  onClosed?: () => void;
  /**
   * Fragment de sortie de commande (F-38 / SF-38-07). **Optionnel** : un appelant qui ne s'y abonne
   * pas ne voit aucune différence, et un backend antérieur n'émet jamais cet événement.
   */
  onOutput?: (chunk: string) => void;
  /**
   * L'agent demande l'autorisation d'exécuter une commande sur la machine connectée
   * (F-38 / SF-38-08). Le tour est **suspendu** tant que rien n'est décidé, et le silence vaut
   * refus. **Optionnel** : un appelant qui ne s'y abonne pas verra la commande refusée à
   * l'échéance — jamais exécutée par défaut.
   */
  onConfirmRequest?: (request: AtelierConfirmRequest) => void;
  /** Demande tranchée (ici, ailleurs, ou par expiration) : l'invite n'a plus lieu d'être. */
  onConfirmResolved?: (resolved: AtelierConfirmResolved) => void;

  /**
   * L'agent pose une **question structurée** à l'utilisateur (F-164 / SF-164-02) : le tour est
   * **suspendu** tant que rien n'est répondu. Alimenté par `question_request` (posée maintenant) **et**
   * par l'aparté `question_state` (rejoué à l'attache, avec le temps restant recalculé) — comme
   * `confirm_state` pour la porte : pour l'écran, une attente est une attente. **Optionnel** : un
   * appelant qui ne s'y abonne pas, ou un backend antérieur, ne voit aucune différence.
   */
  onQuestionRequest?: (request: AtelierQuestionRequest) => void;
  /** La question a été tranchée (ici, sur un autre appareil, ou par expiration) : l'invite n'a plus lieu d'être. */
  onQuestionResolved?: (resolved: AtelierQuestionResolved) => void;

  /**
   * Consommation **cumulée** du tour, relayée après chaque itération (F-39 / SF-39-15). C'est ce
   * qui remplit les tokens de la ligne vivante (acquis §4 n°5), muette sur la boucle maison
   * jusqu'ici. **Optionnel** : un appelant qui ne s'y abonne pas ne voit aucune différence.
   */
  onProgress?: (tokens: number) => void;

  /**
   * Plan de travail posé ou mis à jour par l'agent (F-39 / SF-39-13). Porte la liste **complète** à
   * chaque appel : elle remplace la précédente. Additif — un backend antérieur ne l'émet pas.
   */
  onPlan?: (steps: AtelierPlanStep[]) => void;

  /**
   * **La compaction du fil** (F-162 / SF-162-03) : `running` vrai = elle démarre (barre indéterminée) ;
   * faux = elle est finie (`summarizedTurns` porte le nombre de tours résumés, `0` quand rien n'a été
   * écrit). Rend visible ce qui était muet. **Optionnel** : un backend antérieur ne l'émet pas.
   */
  onCompaction?: (event: AtelierCompactionEvent) => void;

  /**
   * **Un détail retrouvé par `recall`** (F-162 / SF-162-03) : `repere` dit OÙ (« tour 34 »). Marqueur
   * « Détail rappelé · tour N ». **Optionnel** : un backend antérieur ne l'émet pas.
   */
  onRecalled?: (event: AtelierRecallEvent) => void;

  /**
   * **Un bloc riche posé dans le fil** (F-89 / SF-89-02) : carte, moments, liste. Relayé au fil de
   * l'eau comme le plan — un compte rendu qui n'apparaîtrait qu'à la fin du tour laisserait l'écran
   * muet pendant qu'un agent lit trente fils.
   *
   * **Optionnel** : un appelant qui ne s'y abonne pas ne voit aucune différence, et un backend
   * antérieur n'émet jamais cet événement.
   */
  onCard?: (event: AtelierCardEvent) => void;

  /**
   * **Un courriel mis en file** (F-110 / SF-110-02) : le bloc « Courriel envoyé ». Optionnel : un backend
   * antérieur n'émet jamais cet événement.
   */
  onEmail?: (event: AtelierEmailEvent) => void;

  /**
   * **Une page publiée** (F-109 / SF-109-03) : le bloc « Page publiée », admis dans tout terminal. Optionnel : un
   * backend antérieur n'émet jamais cet événement.
   */
  onPage?: (event: AtelierPageEvent) => void;

  /**
   * **Une carte d'attente** (F-175 / SF-175-05) : inscrite, déjà là, demandée, ou fermeture proposée.
   * Optionnel : un backend antérieur n'émet jamais cet événement.
   */
  onAttente?: (event: AtelierAttenteEvent) => void;

  /**
   * **Le bloc de passation** (F-179 / SF-179-02) : le terminal du poste désigne le sujet à ouvrir et la
   * phrase à déposer dans sa saisie. Optionnel : un backend antérieur n'émet jamais cet événement.
   */
  onHandoff?: (event: AtelierHandoffEvent) => void;

  /**
   * **Une proposition de gouvernance** (F-177 / SF-177-02) : l'agent propose une règle, un skill ou un
   * gabarit ; la carte diff [Appliquer] [Modifier] [Refuser]. Optionnel : un backend antérieur ne l'émet pas.
   */
  onProposal?: (event: AtelierProposalEvent) => void;

  /**
   * **Un besoin de l'application à enregistrer** (F-205 / SF-205-02) : la carte [Enregistrer] [Non].
   * Optionnel : un backend antérieur ne l'émet pas.
   */
  onAppRequest?: (event: AtelierAppRequestEvent) => void;

  /**
   * **Des captures de preuve** (F-212 / SF-212-03) : le bloc de vignettes. Optionnel : un backend antérieur
   * ne l'émet pas.
   */
  onProof?: (event: AtelierProofEvent) => void;

  /** **Une vidéo publiée** (F-213 / SF-213-01). Optionnel : un backend antérieur ne l'émet pas. */
  onVideo?: (event: AtelierVideoEvent) => void;

  /** **Des sons publiés** (F-213 / SF-213-01). Optionnel : un backend antérieur ne l'émet pas. */
  onAudio?: (event: AtelierAudioEvent) => void;

  /** **Une galerie d'images** (F-278 / SF-278-01). Optionnel : un backend antérieur ne l'émet pas. */
  onGallery?: (event: AtelierGalleryEvent) => void;

  /**
   * **Les questions du tour** (F-210 / SF-210-01) : l'instantané complet, à chaque découpage ou changement
   * d'état, puis à la clôture (avec les réponses, SF-210-02). Optionnel : un backend antérieur ne l'émet pas.
   */
  onQuestions?: (questions: AtelierTurnQuestions) => void;

  /**
   * Numéro d'ordre du dernier événement reçu (F-84 / SF-84-02), lu dans le champ `id:` du
   * protocole SSE. C'est le **curseur** : en se rebranchant, l'écran le renvoie et ne reçoit que
   * ce qu'il a manqué — ni doublon, ni trou.
   *
   * **Optionnel** : un appelant qui ne s'y abonne pas se comporte exactement comme avant.
   */
  onSeq?: (seq: number) => void;

  /**
   * L'écran vient de se **rebrancher** sur un tour en cours (F-84 / SF-84-02). Ce qui suit est le
   * rejeu de ce qui a été manqué, puis le direct.
   */
  onAttached?: (state: AtelierTurnAttached) => void;

  /**
   * **Rien ne tourne** sur ce projet (F-84 / SF-84-02) — ni ici, ni chez un pair joignable. C'est la
   * dégradation vers l'état d'origine : l'écran n'affiche rien de vivant, et n'invente rien.
   */
  onIdle?: () => void;

  /**
   * Le rejeu commence **après un trou** : le tampon du tour, borné, avait déjà relâché les
   * événements antérieurs (F-84 / SF-84-01). Dire le trou vaut mieux que le maquiller.
   */
  onTruncated?: (droppedThrough: number) => void;

  /**
   * Le tour a **pris la demande en main** (F-84 / SF-84-04) : premier événement, avant tout appel
   * au fournisseur. Il sert aussi de sonde — s'il n'arrive pas, un proxy retient le flux.
   */
  onStarted?: (started: AtelierTurnStarted) => void;

  /**
   * Filtre des événements de tour **déjà vus** (F-84 / SF-84-04), consulté avant tout routage avec
   * le numéro `id:` de l'événement. `false` ⇒ l'événement est ignoré. Deux sources peuvent livrer le
   * même tour — le flux d'origine et les fenêtres — et un événement ne s'applique qu'une fois. Les
   * apartés (numéro 0) ne passent jamais par ce filtre.
   */
  acceptSeq?: (seq: number) => boolean;

  /**
   * **L'envoi est devenu une précision** du tour qui tournait déjà (F-84 / SF-84-06) : aucun tour
   * n'a été ouvert, ce qui suit est le rejeu complet du tour rejoint, puis son direct.
   */
  onSteered?: (steered: AtelierTurnSteered) => void;

  /** Une précision vient d'être déposée dans le tour (F-84 / SF-84-06). */
  onSteerQueued?: (queued: AtelierSteerQueued) => void;

  /** Une précision a été lue par le modèle (F-84 / SF-84-06). */
  onSteerApplied?: (applied: AtelierSteerApplied) => void;

  /** Cette précision ouvre le tour de suite (F-84 / SF-84-06). */
  onSteerFollowUp?: (followUp: { steerId: string }) => void;

  /** Le tour s'est arrêté avec ces précisions non lues (F-84 / SF-84-06). */
  onSteersDropped?: (dropped: { steerIds: string[] }) => void;
}

/** La prise en main d'une demande par la gateway (F-84 / SF-84-04). */
export interface AtelierTurnStarted {
  turnId: string | null;
  /** Instant d'ouverture du tour, en millisecondes depuis l'époque, heure serveur. */
  startedAt: number;
}

/** Le suivi d'un tour par fenêtres (F-84 / SF-84-04) : de quoi l'arrêter, et rien d'autre. */
export interface AtelierTurnFollower {
  stop: () => void;
}

/** Ce que dit la gateway quand un écran se rebranche sur un tour en cours (F-84 / SF-84-02). */
export interface AtelierTurnAttached {
  /** Identifiant du tour rejoint, pour distinguer un tour d'un autre sur le même projet. */
  turnId: string | null;
  /** Dernier numéro d'événement publié au moment du branchement. */
  cursor: number;
  /** Instant d'ouverture du tour, en millisecondes depuis l'époque. */
  startedAt: number;
}

/**
 * L'état du tour d'un projet (F-84 / SF-84-02), tel que `GET /api/workspaces/{id}/chat/turn` le
 * rend. Un tour qui tourne sur un autre pod est un tour qui tourne : l'écran n'a pas à le savoir.
 */
export interface AtelierTurnState {
  live: boolean;
  turnId: string | null;
  cursor: number;
  startedAt: number | null;
  /**
   * Ce que le tour attend **à l'instant** (F-84 / SF-84-03), ou `null`. Une demande d'autorisation
   * est un ÉTAT du tour, pas un événement qu'on rate si l'on n'était pas branché au bon moment.
   */
  pending: AtelierTurnPendingApproval | null;
  /**
   * La question structurée que le tour attend **à l'instant** (F-226 / SF-226-04), ou absente : un volet
   * rouvert la réaffiche dès cette lecture JSON, sans attendre le flux (qu'un proxy peut retenir). Additif.
   */
  pendingQuestion?: AtelierTurnPendingQuestion | null;
}

/** Une question en attente, avec son temps restant **venu de la gateway** (F-226 / SF-226-04). */
export interface AtelierTurnPendingQuestion {
  callId: string;
  questions: AtelierQuestion[];
  remainingMs: number;
}

/** Une demande d'autorisation en attente, avec son temps restant **venu de la gateway**. */
export interface AtelierTurnPendingApproval {
  toolUseId: string;
  tool: string;
  detail: string;
  /** Temps restant avant expiration, en millisecondes — jamais deviné à l'écran (SF-47-02). */
  remainingMs: number;
}

/**
 * Étape d'exécution relayée au fil de l'eau par le flux SSE du mode « Exécution » (Phase 2,
 * `POST /api/workspaces/{id}/agent/stream`, événement `action`). `tool` = outil invoqué dans le
 * sandbox Anthropic (ex. `bash`), `detail` = commande/argument (ex. `npm test`).
 */
export interface AtelierAgentStreamAction {
  tool: string;
  detail?: string;
  /** Identifiant de l'appel d'outil, qui apparie la commande à sa sortie (F-30). `null` si absent. */
  toolUseId?: string | null;
  /**
   * Fil d'exécution dont vient la commande (F-35 / SF-35-02) : chaîne **opaque**, jamais affichée
   * telle quelle. `null` pour un run séquentiel.
   */
  threadId?: string | null;
}

/**
 * Métadonnées de fin du flux d'exécution (événement SSE `done`, Phase 2). `changedFiles` = chemins
 * relatifs des fichiers réellement modifiés par l'agent pendant la session.
 */
export interface AtelierAgentStreamDone {
  reply: string;
  changedFiles: string[];
  /**
   * Consommation du **tour** (F-30 SF-30-05) : exactement ce qui est décompté du quota, jamais le
   * cumul de la session. `0` signifie **inconnu** (relevé best-effort manqué côté backend) — dans ce
   * cas rien n'est affiché, un « 0 token » après une exécution réelle serait faux.
   */
  inputTokens: number;
  outputTokens: number;
  activeSeconds: number;
  /**
   * Le tour s'est arrêté sur une demande d'interruption (F-32 SF-32-01). Champ **additif** : absent,
   * il vaut `false` et le tour s'affiche comme un tour mené à son terme.
   */
  interrupted: boolean;
  /**
   * Ce que le tour a coûté, formaté en euros (F-133 / SF-133-02). **Absent sur ce chemin** : seule
   * la boucle maison remonte le coût aujourd'hui — les sessions gérées le connaissent
   * (le fournisseur le rapporte) mais ne le font pas encore traverser jusqu'ici. Absent aussi,
   * partout, pour qui n'est pas administrateur.
   */
  costEur?: string;
  /**
   * Le tour s'est arrêté sur le **plafond de dépense de ce run** (F-36 SF-36-01) — distinct du quota
   * mensuel épuisé : le travail est conservé, et relancer repart d'un plafond neuf dans la même
   * sandbox. Champ **additif** : absent, il vaut `false`.
   */
  budgetReached?: boolean;
  /**
   * Modifications de fichiers du tour (F-37 / SF-37-01) : le contenu de ce qui a changé, calculé et
   * borné par le backend. Champ **additif** — absent d'un backend antérieur, il vaut liste vide, et
   * l'écran se comporte alors exactement comme avant F-37.
   */
  diffs?: AtelierFileDiff[];
}

/**
 * Sortie d'une commande relayée par le flux d'exécution (événement SSE `action_result`, F-30 SF-30-01).
 * `toolUseId` apparie la sortie à la commande correspondante ; il peut être absent, auquel cas le
 * rattachement se fait à la dernière commande sans sortie. `output` est déjà tronqué côté backend.
 */
export interface AtelierAgentStreamActionResult {
  tool: string;
  toolUseId: string | null;
  output: string;
  error: boolean;
  /** Fil d'exécution dont vient la sortie (F-35 / SF-35-02) ; `null` pour un run séquentiel. */
  threadId?: string | null;
}

/**
 * Demande d'autorisation posée par l'agent (F-33 / SF-33-02) : la session est **en pause** tant
 * qu'aucune décision n'est envoyée. `toolUseId` est l'identifiant à renvoyer pour trancher.
 */
export interface AtelierConfirmRequest {
  toolUseId: string;
  tool: string;
  detail: string;
  /**
   * Délai au bout duquel la demande expire, en millisecondes (F-47 / SF-47-02). **Additif** : le
   * flux du bac à sable (F-33) ne le porte pas — le délai y appartient au fournisseur, et inventer
   * une valeur serait pire que de n'en donner aucune. Absent ⇒ aucun compte à rebours affiché.
   */
  timeoutMs?: number;
  /**
   * L'écran peut proposer « **toujours autoriser cette commande** » (F-121 / SF-121-02-FE) : la
   * gateway a une politique de permission branchée, et la case écrirait donc une vraie règle
   * persistante. **Additif** : absent d'un backend antérieur, du bac à sable et d'une écriture
   * Teams — le bouton n'est alors pas proposé, plutôt que de promettre un effet qui n'aurait pas
   * lieu.
   */
  allowAlwaysOffered?: boolean;
}

/**
 * Décision prise sur une demande d'autorisation (F-33 / SF-33-02). `timeout` signale le refus
 * automatique de fin de délai : personne n'a répondu, la commande n'a pas été exécutée.
 */
export interface AtelierConfirmResolved {
  toolUseId: string;
  decision: 'allow' | 'deny' | 'timeout';
}

/** Corps de `POST /api/workspaces/{id}/agent/confirm` (F-33 / SF-33-02). */
export interface AtelierConfirmDecision {
  toolUseId: string;
  decision: 'allow' | 'deny';
  reason?: string;

  /**
   * Autorise **toutes** les commandes de ce message (F-38 / SF-38-20).
   *
   * <p>La portée est le **tour**, jamais le projet : le message suivant redemandera. C'est ce qui
   * distingue un raccourci d'un renoncement — on autorise ce qu'on a commencé à voir. Champ
   * additif : un backend antérieur l'ignore.</p>
   */
  allowAll?: boolean;

  /**
   * Écrit une règle de permission **persistante** pour ce projet (F-121 / SF-121-02-FE).
   *
   * <p>Un autre ordre de grandeur que {@link #allowAll} : la portée n'est plus le tour mais le
   * **projet**, sans limite de durée. Pour `bash`, la gateway pose la règle sur le **premier mot**
   * de la commande (« toujours autoriser `git` »), pas sur la commande entière — c'est ce que
   * l'écran doit dire avant le clic. N'a d'effet qu'avec `decision: 'allow'` ; champ additif, un
   * backend antérieur l'ignore.</p>
   */
  alwaysAllowCommand?: boolean;
}

/**
 * Une **option** proposée pour une question structurée (F-164 / SF-164-02), telle que relayée par
 * l'événement `question_request` / l'aparté `question_state`. `recommended` sert de défaut à
 * SF-164-03 ; ici il n'est **que rendu** (repère « Recommandé »).
 */
export interface AtelierQuestionOption {
  label: string;
  description: string;
  recommended: boolean;
}

/** Une **question** du lot posé par l'agent (F-164 / SF-164-02). */
export interface AtelierQuestion {
  /** Court intitulé (onglet) ; jamais vide côté backend (dérivé du texte si absent). */
  header: string;
  /** Le texte de la question posée à l'utilisateur. */
  question: string;
  /** Vrai si plusieurs options peuvent être cochées (choix multiple) ; sinon choix simple (radio). */
  multiSelect: boolean;
  /** Les options proposées (1 à 8 côté backend). L'option libre « autre » est implicite, jamais listée. */
  options: AtelierQuestionOption[];
}

/**
 * Question(s) structurée(s) en attente de réponse (F-164 / SF-164-02). `callId` corrèle la réponse ;
 * `timeoutMs` est le délai — à l'attache, c'est le **temps restant** recalculé par la gateway
 * (SF-47-02), comme pour `confirm_state`. **Additif** : un backend antérieur ne l'émet pas.
 */
export interface AtelierQuestionRequest {
  callId: string;
  questions: AtelierQuestion[];
  timeoutMs?: number;
}

/**
 * La question a été tranchée (F-164 / SF-164-02). `status` : `answered` (une réponse est arrivée,
 * ici ou ailleurs), `timeout` (le délai a expiré), ou toute autre valeur de résolution du backend.
 */
export interface AtelierQuestionResolved {
  callId: string;
  status: string;
  /**
   * Au `timeout` seulement (F-164 / SF-164-06, additif) : les choix retenus par défaut, en lignes
   * lisibles (« intitulé : option » / « intitulé : sans réponse »). Absent d'un backend antérieur.
   */
  defaults?: string[];
}

/** Une entrée de réponse à une question du lot (F-164 / SF-164-02). */
export interface AtelierQuestionAnswerEntry {
  /** Rappel d'intitulé pour le compte rendu lisible rendu au modèle (facultatif). */
  header?: string;
  /** Libellés des options choisies (vide si réponse libre seule). */
  selected: string[];
  /** Réponse libre saisie (« autre ») ; vide si des options suffisent. */
  other?: string;
}

/** Corps de `POST /api/workspaces/{id}/chat/answer` (F-164 / SF-164-01 : contrat backend). */
export interface AtelierAnswerRequest {
  callId: string;
  answers: AtelierQuestionAnswerEntry[];
}

/** Réponse de `PUT /api/workspaces/{id}/agent/confirmation` (F-33 / SF-33-01). */
export interface AtelierConfirmationState {
  enabled: boolean;
  /** Faux si une sandbox est déjà ouverte : elle garde la politique posée à son ouverture. */
  appliesToCurrentSession: boolean;
}

/** Callbacks du streaming du mode « Exécution » (Phase 2, SF-28-11 ; `onActionResult` F-30 SF-30-02). */
export interface AtelierAgentStreamHandlers {
  onAgent: (text: string) => void;
  onAction: (action: AtelierAgentStreamAction) => void;
  onActionResult: (result: AtelierAgentStreamActionResult) => void;
  onStatus: (state: string) => void;
  onDone: (done: AtelierAgentStreamDone) => void;
  onError: (code: string) => void;
  /**
   * Consommation du tour en cours, en tokens (F-30 / SF-30-13). **Facultatif** : l'événement est
   * additif, et un backend antérieur ne l'émet jamais — l'appelant qui ne le fournit pas se comporte
   * exactement comme avant.
   */
  onProgress?: (tokens: number) => void;

  /**
   * Plan de travail posé ou mis à jour par l'agent (F-39 / SF-39-13). Porte la liste **complète** à
   * chaque appel : elle remplace la précédente. Additif — un backend antérieur ne l'émet pas.
   */
  onPlan?: (steps: AtelierPlanStep[]) => void;
  /**
   * Demande d'autorisation à afficher (F-33 / SF-33-02). **Facultatif** : ces événements sont
   * additifs, un appelant qui ne les fournit pas se comporte comme avant F-33.
   */
  onConfirmRequest?: (request: AtelierConfirmRequest) => void;
  /** Demande tranchée (ici, ailleurs, ou par expiration) : l'invite n'a plus lieu d'être. */
  onConfirmResolved?: (resolved: AtelierConfirmResolved) => void;
}

/**
 * Bloc de transcription du rendu terminal (F-30 SF-30-02) : une commande et la sortie qu'elle a
 * produite. `command` est absent pour un bloc « orphelin » — une sortie qu'aucune commande connue
 * ne réclame : mieux vaut l'afficher sans en-tête que la perdre.
 */
export interface AtelierTerminalBlock {
  tool: string;
  command?: string;
  toolUseId: string | null;
  /** La question du tour à laquelle le bloc vivant est rattaché (F-210 / SF-210-03). */
  question?: number;
  /**
   * Fil d'exécution dont vient le bloc (F-35 / SF-35-03) : sert à distinguer une sous-tâche du
   * travail principal. Chaîne **opaque** — jamais affichée telle quelle, elle n'a aucun sens pour
   * l'utilisateur. `null` pour un run séquentiel.
   */
  threadId: string | null;
  output: string;
  /** Vrai dès qu'une sortie a été reçue : distingue « pas encore de sortie » de « sortie vide ». */
  hasOutput: boolean;
  error: boolean;
  /** Repli de l'affichage des sorties longues (piloté par l'utilisateur). */
  expanded: boolean;
  /**
   * **Bloc riche** (F-89 / SF-89-02) : carte de réunion, moments, liste. Absent partout ailleurs —
   * et c'est la règle non négociable du volet Teams : *un terminal de projet reste textuel pour
   * toujours*. Une sortie de commande est exactement ce que la machine a répondu, jamais une carte.
   *
   * <p>Le bloc arrive **déjà validé** : chaque ligne porte sa source, sa certitude est un mot, et le
   * bloc porte la fenêtre réellement lue. L'écran n'a rien à filtrer — un écran qui écarterait les
   * lignes sans source afficherait un compte rendu amputé sans le dire.</p>
   */
  card?: AtelierTeamsCard | null;
  /** **Le bloc « Courriel envoyé »** (F-110 / SF-110-02), dans tout terminal. Absent partout ailleurs. */
  email?: AtelierTerminalEmail | null;
  /**
   * **Le bloc « Page publiée »** (F-109 / SF-109-03), dans tout terminal : ce n'est pas une sortie de commande,
   * c'est un document rendu par l'agent. Jamais le contenu — la page se relit par `GET /api/pages/{id}`.
   */
  page?: AtelierTerminalPage | null;

  /**
   * **La carte d'une attente** (F-175 / SF-175-05), dans tout terminal : « Ajouté à tes attentes »,
   * « Déjà demandé », « Marqué demandé », ou « Je pense que c'est réglé » avec [Confirmer] [Pas encore].
   */
  attente?: AtelierTerminalAttente | null;

  /**
   * **Le bloc de passation** (F-179 / SF-179-01/02), au terminal du poste : le sujet à ouvrir et sa
   * phrase de démarrage — la carte [Ouvrir le sujet].
   */
  handoff?: AtelierSubjectHandoff | null;

  /** **La carte de proposition de gouvernance** (F-177 / SF-177-02) : [Appliquer] [Modifier] [Refuser]. */
  proposal?: AtelierGovernanceProposal | null;

  /** **La carte « Enregistrer ce besoin ? »** (F-205 / SF-205-02) : [Enregistrer] [Non]. */
  besoin?: AtelierAppRequest | null;

  /**
   * **Les captures de preuve** (F-212 / SF-212-03/04) : vignettes des fenêtres de terminal rendues depuis
   * la sortie réelle du poste, avec les relevés des commandes (affichés sous les vignettes).
   */
  proof?: AtelierProofBlock | null;

  /** **Une vidéo publiée par l'agent** (F-213 / SF-213-01/02) : lecteur, chapitres cliquables. */
  video?: AtelierTerminalVideo | null;

  /** **Des sons publiés par l'agent** (F-213 / SF-213-01/02) : lecteurs compacts empilés. */
  audio?: AtelierTerminalAudio | null;

  /** **Une galerie d'images du poste** (F-278 / SF-278-02) : carrousel, vignettes, nom, date, légende. */
  gallery?: AtelierGalleryBlock | null;

  /**
   * **Un marqueur de flux** (F-162 / SF-162-03) : « Conversation compactée · N tours résumés » ou
   * « Détail rappelé · tour N ». Ce n'est ni une sortie de commande ni une carte — c'est une trace
   * discrète, persistante dans le fil, de ce que la passerelle a fait pour tenir le contexte. Absent
   * partout ailleurs. Rangé comme une carte (`withCards`) pour survivre au recalcul des blocs vivants.
   */
  marker?: AtelierFluxMarker | null;
}

/** Nature d'un marqueur de flux (F-162 / SF-162-03) : compaction accomplie, ou détail rappelé. */
export interface AtelierFluxMarker {
  kind: 'compaction' | 'recall';
  /** Le libellé déjà mis en forme, ex. « Conversation compactée · 12 tours résumés » / « Détail rappelé · tour 34 ». */
  label: string;
}

/**
 * **Le niveau de certitude d'une ligne** (F-89 / SF-89-02), tel que le backend le rend.
 *
 * <p>Deux valeurs, et **jamais un score** : un chiffre donnerait une apparence de mesure à une
 * interprétation. « 82 % » se lit comme une mesure ; « à confirmer » se lit comme ce que c'est.</p>
 */
export type AtelierTeamsCertainty = 'EXPLICITE' | 'A_CONFIRMER';

/**
 * Les genres de bloc riche. Liste close. Les trois premiers sont des **comptes rendus** (F-89 /
 * SF-89-02) ; les deux derniers (F-89 / SF-89-11) sont **display-only** et disent l'**état** d'une
 * lecture Teams, pas son contenu : l'échec de lecture, et le repli sur le projet.
 */
export type AtelierTeamsCardKind =
  | 'MEETING_CARD'
  | 'LIST'
  | 'MOMENTS'
  | 'READ_FAILED'
  | 'PROJECT_FALLBACK';

/**
 * **Une ligne vérifiable** d'un bloc riche (F-89 / SF-89-02) : ce qui est dit, par qui, quand, et
 * **où le vérifier**. `messageId` ou `webUrl` — au moins l'un des deux — est garanti par le backend.
 */
export interface AtelierTeamsLine {
  text: string;
  author: string;
  /** Horodatage ISO-8601 rendu par l'adaptateur Teams, ou chaîne vide. */
  at: string;
  messageId: string;
  /** Lien qui ouvre le fil à la bonne position, ou chaîne vide. */
  webUrl: string;
  certainty: AtelierTeamsCertainty;
}

/** Une section d'un bloc : un titre, et les lignes qui en relèvent. */
export interface AtelierTeamsSection {
  title: string;
  lines: AtelierTeamsLine[];
}

/**
 * **Un moment** : l'image de ce qui était à l'écran, à côté de la phrase prononcée pendant qu'elle
 * l'était. C'est l'horodatage qui les rapproche. `imageId` peut être vide : un moment sans image
 * reste un moment.
 */
export interface AtelierTeamsMoment {
  at: string;
  quote: string;
  speaker: string;
  imageId: string;
  /** Lien qui ouvre la transcription à la seconde, ou chaîne vide. */
  webUrl: string;
}

/**
 * **Un bloc riche du fil d'un terminal Teams** (F-89 / SF-89-02).
 *
 * <p>`window` porte la fenêtre **réellement lue** et `gaps` **ce qui n'a pas pu l'être** : les deux
 * s'affichent toujours, jamais repliés — un trou qu'il faut déplier est un trou qu'on ne voit pas.</p>
 */
export interface AtelierTeamsCard {
  kind: AtelierTeamsCardKind;
  title: string;
  subtitle: string;
  window: string;
  sections: AtelierTeamsSection[];
  moments: AtelierTeamsMoment[];
  gaps: string[];
  /**
   * **La mention d'un enregistrement local** (F-91 / SF-91-03), ou chaîne vide.
   *
   * <p>Quand elle est là, ce compte rendu ne vient pas de ce que Teams avait déjà : il vient d'une
   * capture faite sur le poste, dont **les participants n'ont pas été avertis par Teams**. Elle se
   * lit **avant le titre**, parce que c'est une information sur la nature de ce qu'on va lire, pas
   * une note de bas de page.</p>
   */
  recordingNotice?: string;
  /**
   * **Le motif machine d'un bloc d'échec de lecture Teams** (F-89 / SF-89-11), ou vide pour tout
   * autre genre. C'est lui qui porte la **couleur** : `NOT_LINKED` / `SESSION_EXPIRED` sont ROUGES
   * (liaison rompue, §5), les autres AMBRES (attention, §12). La couleur ne se lit jamais du texte
   * seul.
   */
  reason?: string;
}

/** Charge utile de l'événement SSE `card` (F-89 / SF-89-02). */
export interface AtelierCardEvent {
  toolUseId: string;
  card: AtelierTeamsCard;
}

/**
 * **Le reçu d'un courriel mis en file** (F-110 / SF-110-02), tel que le porte un bloc du terminal. Jamais le
 * corps ; le destinataire est celui que la gateway a résolu.
 */
export interface AtelierTerminalEmail {
  emailId: string;
  recipient: string;
  /** Faux quand c'est le repli sur l'adresse du compte. */
  recipientVerified: boolean;
  clientName: string;
  subject: string;
  attachmentCount: number;
  status: 'PENDING' | 'SENDING' | 'SENT' | 'FAILED' | string;
}

/** **Une page publiée** telle que la porte un bloc du terminal (F-109 / SF-109-03). */
export interface AtelierTerminalPage {
  pageId: string;
  title: string;
  description: string | null;
  version: number;
  /**
   * F-184 / SF-184-04 : vrai pour le bloc « PDF prêt » (outil `page_pdf`) — le bloc porte alors le bouton
   * « Télécharger le PDF ». Absent ou faux pour une publication (rétrocompatible).
   */
  pdf?: boolean;
}

/** **Une carte d'attente** telle que la porte un bloc du terminal (F-175 / SF-175-05) — un instantané. */
export interface AtelierTerminalAttente {
  actionId: string;
  workspaceId: string;
  kind: 'ADDED' | 'ALREADY' | 'REQUESTED' | 'PROPOSED' | 'CLOSED' | string;
  /** Comment une attente déjà là a été reconnue : KEY, KEY_ON_HOST, MEANING ; NONE sinon. */
  match: string;
  description: string;
  status: 'A_FAIRE' | 'DEMANDE' | 'FAIT' | 'ANNULE' | string;
  requestedTo: string | null;
  requestedAt: string | null;
  channel: string | null;
  proposedStatus: 'FAIT' | 'ANNULE' | string | null;
  proposedReason: string | null;
  createdAt: string | null;
  /** La nature et qui doit agir (F-180 / SF-180-02) ; absents sur les cartes d'avant. */
  categorie?: string | null;
  qui?: string | null;
}

/** Charge utile de l'événement SSE `attente` (F-175 / SF-175-05). */
/** **Le bloc de passation** vers un sujet du poste (F-179 / SF-179-01). */
export interface AtelierSubjectHandoff {
  /** Le sujet (projet du même poste) à ouvrir. */
  workspaceId: string;
  /** Son nom affiché. */
  name: string;
  /** La phrase de démarrage, déposée dans la saisie — jamais envoyée. */
  phrase: string;
}

/** Une ligne du diff d'une proposition de gouvernance (F-177 / SF-177-02). */
export interface AtelierProposalDiffLine {
  kind: 'ADD' | 'DEL' | 'CTX';
  text: string;
}

/** **La carte de proposition de gouvernance** (F-177 / SF-177-02) — rien n'est écrit avant [Appliquer]. */
export interface AtelierGovernanceProposal {
  proposalId: string;
  type: 'REGLE' | 'SKILL' | 'GABARIT' | 'AGENT';
  /** F-266 : `COMPTE` = tous les postes du compte (règle rangée côté passerelle). */
  scope: 'POSTE' | 'SUJET' | 'COMPTE';
  name: string;
  path: string;
  reason?: string | null;
  creates: boolean;
  diff: AtelierProposalDiffLine[];
  omittedLines: number;
}

/** Le statut relu d'une proposition (F-177 / SF-177-02). */
export interface AtelierGovernanceProposalView {
  id: string;
  status: 'PENDING' | 'APPLIED' | 'REFUSED';
  type: string;
  scope: string;
  name: string;
  path: string;
  createdAt?: string | null;
  decidedAt?: string | null;
}

/** Une pièce d'un besoin telle que la carte la montre (F-205 / SF-205-01). */
export interface AtelierAppRequestPiece {
  position: number;
  name: string;
  contentType: string;
  size: number;
}

/**
 * Type d'un besoin (F-205) ; `COMMANDE` (F-269) = une instruction de l'administrateur que Claude Code
 * exécute telle quelle à son prochain démarrage.
 */
export type AppRequestKind = 'BUG' | 'EVOLUTION' | 'COMMANDE';

/** **La carte « Enregistrer ce besoin ? »** (F-205 / SF-205-01) — rien n'entre au registre avant le clic. */
export interface AtelierAppRequest {
  requestId: string;
  kind: AppRequestKind;
  title: string;
  description: string;
  reformulation?: string | null;
  observedContext?: string | null;
  attachments: AtelierAppRequestPiece[];
  /** F-205 / SF-205-04 : la carte propose un **complément** de ce besoin (`title` est alors le sien). */
  amendsRequestId?: string | null;
}

/** Statut d'un besoin (F-205 / SF-205-01) ; `JOINT` = complément ajouté à son besoin (SF-205-04). */
export type AppRequestStatus = 'PROPOSE' | 'EN_ATTENTE' | 'CADRE' | 'REJETE' | 'LIVRE' | 'JOINT';

/** Une pièce d'un besoin et l'état de sa copie (F-205 / SF-205-01). */
export interface AppRequestAttachmentView {
  position: number;
  name: string;
  contentType: string;
  size: number;
  copyStatus: 'PENDING' | 'COPIED' | 'FAILED' | null;
  copyError?: string | null;
}

/** Un besoin relu (carte du fil, section Besoins) — F-205 / SF-205-01. */
export interface AppRequestView {
  id: string;
  /** `null` pour une commande saisie dans l'administration (F-269). */
  workspaceId: string | null;
  messageId?: string | null;
  kind: AppRequestKind;
  title: string;
  description: string;
  reformulation?: string | null;
  observedContext?: string | null;
  status: AppRequestStatus;
  featureRef?: string | null;
  createdAt: string;
  updatedAt: string;
  recordedAt?: string | null;
  attachments: AppRequestAttachmentView[];
  /** F-205 / SF-205-04 : le besoin d'origine quand celui-ci est un complément. */
  amendsRequestId?: string | null;
  /** F-205 / SF-205-04 : les compléments joints, du plus ancien au plus récent. */
  complements?: AppRequestComplementView[];
}

/** Un complément joint à un besoin (F-205 / SF-205-04) ; ses pièces se lisent par son `id`. */
export interface AppRequestComplementView {
  id: string;
  workspaceId: string;
  description: string;
  reformulation?: string | null;
  observedContext?: string | null;
  createdAt: string;
  recordedAt?: string | null;
  attachments: AppRequestAttachmentView[];
}

/** Charge utile de l'événement SSE `besoin` (F-205 / SF-205-01). */
/** Une image de capture de preuve (F-212) : servie par `GET /api/workspaces/{id}/proofs/{id}`. */
export interface AtelierProofCapture {
  id: string;
  width: number | null;
  height: number | null;
}

/** Une commande d'une session de preuve (F-212) : relevés du poste. */
export interface AtelierProofCommand {
  command: string;
  /** `done`, `interrupted` (le shell s'est arrêté) ou `not_run`. */
  status: string;
  exitCode: number | null;
  durationMs: number | null;
  startedAt: string | null;
  truncated: boolean;
}

/** Un extrait de fichier photographié au rendu éditeur (F-268) : relevés pour l'interface. */
export interface AtelierProofFile {
  /** L'image qui le montre. */
  captureId: string;
  path: string;
  firstLine: number;
  lastLine: number;
  totalLines: number;
  highlights: number[];
}

/** Une image d'une galerie (F-278) : aperçu servi par `GET /api/workspaces/{id}/gallery/{id}`. */
export interface AtelierGalleryItem {
  id: string;
  name: string;
  path: string;
  /** Date ISO (dépôt, nom du fichier) ou texte de l'agent ; `null` si inconnue. */
  date: string | null;
  caption: string | null;
  width: number | null;
  height: number | null;
}

/** **Le bloc « Galerie »** (F-278 / SF-278-01) : les images affichées et les écartées. */
export interface AtelierGalleryBlock {
  title: string;
  items: AtelierGalleryItem[];
  skipped?: { path: string; reason: string }[] | null;
}

/** Une galerie relayée au fil de l'eau (F-278 / SF-278-01). */
export interface AtelierGalleryEvent {
  toolUseId: string;
  gallery: AtelierGalleryBlock;
}

/** **Le bloc « Captures de preuve »** (F-212 / SF-212-03 ; fichiers F-268). */
export interface AtelierProofBlock {
  title: string;
  step: string | null;
  host: string | null;
  os: string | null;
  shell: string | null;
  captures: AtelierProofCapture[];
  commands: AtelierProofCommand[];
  /** F-268 : extraits de fichiers ; absent (ou `null`) sur un bloc antérieur. */
  files?: AtelierProofFile[] | null;
}

/** Un chapitre d'une vidéo (F-213) : `t` en secondes. */
export interface AtelierVideoChapter {
  t: number;
  titre: string;
}

/** **Le bloc « vidéo »** (F-213 / SF-213-01) — jamais les octets ni une adresse : l'écran relit `GET /videos/{id}`. */
export interface AtelierTerminalVideo {
  videoId: string;
  title: string;
  description: string | null;
  version: number;
  durationS: number | null;
  chapters: AtelierVideoChapter[];
  seriesId: string | null;
  seriesTitle: string | null;
  episode: number | null;
  poster: boolean;
}

/** Une piste du bloc « audio » (F-213). */
export interface AtelierTerminalAudioTrack {
  audioId: string;
  label: string;
  version: number;
  mime: string;
}

/** **Le bloc « audio »** (F-213 / SF-213-01) : lecteurs compacts empilés, un libellé par piste. */
export interface AtelierTerminalAudio {
  title: string | null;
  tracks: AtelierTerminalAudioTrack[];
}

/** Vidéo publiée relayée au fil de l'eau (F-213 / SF-213-01). */
export interface AtelierVideoEvent {
  toolUseId: string;
  video: AtelierTerminalVideo;
}

/** Sons publiés relayés au fil de l'eau (F-213 / SF-213-01). */
export interface AtelierAudioEvent {
  toolUseId: string;
  audio: AtelierTerminalAudio;
}

/** Captures de preuve relayées au fil de l'eau (F-212 / SF-212-03). */
export interface AtelierProofEvent {
  toolUseId: string;
  proof: AtelierProofBlock;
}

export interface AtelierAppRequestEvent {
  toolUseId: string;
  besoin: AtelierAppRequest;
}

/** Charge utile de l'événement SSE `proposal` (F-177 / SF-177-02). */
export interface AtelierProposalEvent {
  toolUseId: string;
  proposal: AtelierGovernanceProposal;
}

/** Charge utile de l'événement SSE `handoff` (F-179 / SF-179-01). */
export interface AtelierHandoffEvent {
  toolUseId: string;
  handoff: AtelierSubjectHandoff;
}

export interface AtelierAttenteEvent {
  toolUseId: string;
  attente: AtelierTerminalAttente;
}

/** Charge utile de l'événement SSE `page` (F-109 / SF-109-03). */
export interface AtelierPageEvent {
  toolUseId: string;
  page: AtelierTerminalPage;
}

/** Charge utile de l'événement SSE `email` (F-110 / SF-110-02). */
export interface AtelierEmailEvent {
  toolUseId: string;
  email: AtelierTerminalEmail;
}

/** Le droit Teams du compte (F-89 / SF-89-01), réponse de `GET /api/teams/access`. */
export interface TeamsAccess {
  entitled: boolean;
}

/**
 * Résultat d'une publication de modifications faites depuis l'écran (F-31 / SF-31-08).
 *
 * `pullRequestUrl` n'est renseigné que si une pull request est **déjà** ouverte sur cette branche :
 * publier un commit n'en ouvre pas.
 */
export interface GitCommitResult {
  branch: string;
  commitSha: string;
  branchCreated: boolean;
  compareUrl: string;
  pullRequestUrl?: string | null;
}

/**
 * Branches d'un projet Git (F-31 / SF-31-10) : celles du dépôt, celle que suit le projet, et celle
 * par défaut — la seule sur laquelle publier reste interdit.
 */
export interface GitBranches {
  branches: string[];
  current: string;
  defaultBranch: string;
}

/**
 * État de reprise du fil d'Atelier (F-39 / SF-39-04, décision D5), réponse de
 * `GET /api/workspaces/{id}/chat/resume`. Par défaut le fil reprend en silence : `prompt` ne vaut
 * `IDLE` que lorsque la reprise ne va pas de soi et qu'il faut poser la question.
 */
/**
 * Moteur qui anime le terminal d'un projet (F-39 / SF-39-07, décisions D1 et D-L4-2). L'utilisateur
 * ne le choisit **jamais** : la gateway le résout, l'écran le lit. Les noms disent **où le code
 * s'exécute** — la seule chose que l'utilisateur ait à comprendre.
 */
export type AtelierEngine = 'LOCAL_MACHINE' | 'HOSTED_SANDBOX';

/**
 * Limite du bac à sable qui justifie de proposer le runner (F-39 / SF-39-07, décision D6). Il n'y a
 * pas de motif « générique » : la proposition ne tombe que sur une limite réellement rencontrée.
 */
export type AtelierRunnerRecommendation = 'GIT' | 'FILE_LIMIT';

/**
 * Moteur d'un projet, réponse de `GET /api/workspaces/{id}/engine` (F-39 / SF-39-07).
 *
 * `runnerConnected` est **indépendant** de `engine` : une cible « ma machine » dont le runner est
 * éteint reste en `LOCAL_MACHINE`, et l'écran dit « runner hors ligne » plutôt que de basculer en
 * silence vers un bac à sable vide (décision D-L4-1).
 */
export interface AtelierEngineStatus {
  engine: AtelierEngine;
  runnerConnected: boolean;
  runnerLastSeenAt: string | null;
  recommendRunner: boolean;
  recommendReason: AtelierRunnerRecommendation | null;
}

/**
 * Une suggestion du bilan, telle que l'écran la rend (F-155 / SF-155-07). **La mesure voyage avec
 * le conseil** : sans elle, ce ne serait qu'un avis, et un avis ne se vérifie pas.
 */
export interface AtelierBilanSuggestion {
  /** Le genre du détecteur — stable, contrairement au texte du conseil. */
  kind: string;
  /** `COUT`, `TEMPS` ou `RAISONNEMENT`. */
  axis: string;
  advice: string;
  measure: string;
  gainPct: number;
  gainEur: number | null;
}

/**
 * Le bilan de la session qui vient de se fermer (F-155 / SF-155-07). Absent quand il n'y a rien à
 * montrer, et pour qui n'est pas administrateur — auquel cas rien n'est même calculé.
 */
export interface AtelierBilanReport {
  /** Gardé (`AUTOMATIQUE`) ou seulement proposé ? Un bilan proposé ne se comparera à rien. */
  kept: boolean;
  workspaceName: string | null;
  turns: number;
  elapsedMinutes: number;
  costEur: number;
  cacheShare: number;
  toolCalls: number;
  failedTools: number;
  filesWritten: number;
  model: string | null;
  /** Suggestions écartées faute d'impact — leur nombre est dit, jamais tu. */
  discarded: number;
  suggestions: AtelierBilanSuggestion[];
}

export interface AtelierResume {
  /** Messages que le prochain tour rejouera au fournisseur. */
  turns: number;
  lastMessageAt: string | null;
  /** Frontière posée par un « nouveau départ », ou `null` si aucun. */
  threadStartedAt: string | null;
  /** `NONE` — ne rien demander ; `IDLE` — projet inactif, proposer le choix. */
  prompt: 'NONE' | 'IDLE';
  /**
   * Messages à replier à l'écran derrière « Voir l'historique » (F-117 / SF-117-06) : ceux d'avant
   * le dernier **nouveau départ manuel**. `0`/absent ⇒ rien n'est replié — la compaction automatique
   * (SF-117-01), elle, ne replie rien.
   */
  foldedTurns?: number;
  /**
   * Mode persisté du fil (F-121 / SF-121-10) : `ANSWER_PLAN` ou `ACT`. Absent/`null` ⇒ `ACT` (défaut).
   * Restaure le sélecteur de mode à l'ouverture du projet.
   */
  mode?: AtelierTurnMode | null;
  /**
   * Ce que la fermeture a décidé du bilan (F-155 / SF-155-03) : `AUTOMATIQUE`, `PROPOSE` ou
   * `AUCUN`. Vaut `AUCUN` hors nouveau départ, et pour qui n'est pas administrateur.
   */
  bilan?: string | null;
  /** Le bilan lui-même (F-155 / SF-155-07), absent quand il n'y a rien à montrer. */
  bilanReport?: AtelierBilanReport | null;
  /**
   * Dernier plan encore actif du fil (F-121 / SF-121-10), ou liste vide/absente si aucun. Réaffiché à
   * l'ouverture du projet.
   */
  plan?: AtelierPlanStep[];
}

/**
 * Un projet vu **depuis son poste** (F-49 / SF-49-01). Fragment de la réponse de
 * `GET /api/runner-hosts/overview`.
 *
 * <p>`lastTool` est le **nom** du dernier outil employé (`bash`, `read`…), jamais sa cible : savoir
 * qu'un `bash` a tourné suffit à une vue d'état, et la commande elle-même reste derrière l'écran du
 * journal du projet.</p>
 */
export interface HostProjectSummary {
  id: string;
  name: string;
  /** Chemin du projet **sous la racine du poste**, ou `null` pour la racine elle-même. */
  projectPath?: string | null;
  executionTarget?: WorkspaceExecutionTarget | null;
  lastActivityAt?: string | null;
  lastTool?: string | null;
  /** Appels journalisés sur la fenêtre observée par la gateway. */
  calls: number;
  /** Vrai si ce projet a travaillé à l'instant — « ce qui tourne ». */
  active: boolean;
  /**
   * Vrai si un **terminal est ouvert** sur ce projet maintenant (F-70 / SF-70-01). À ne pas
   * confondre avec `active` : celui-ci dit qu'une commande a **tourné** récemment, celui-là qu'un
   * onglet **vit**. Un terminal peut vivre sans rien exécuter, et une commande peut avoir tourné
   * dans un onglet depuis refermé.
   */
  liveTerminal?: boolean;
  /**
   * **Ce que ce terminal fait** (F-76 / SF-76-01), ou absent quand aucun n'y vit — ou qu'il n'a
   * encore rien à dire. C'est la **première densité** : on voit qu'un agent attend quelque chose
   * sans rien ouvrir.
   */
  terminalPreview?: TerminalPreview | null;
}

/**
 * **Vue d'ensemble d'un poste** (F-49 / SF-49-01) : tout ce que l'écran des postes doit savoir d'une
 * machine, en une seule ligne de réponse.
 *
 * <p>Elle réunit ce qui vivait à trois endroits — l'état du runner, la liste des projets et le
 * journal de chacun. La gateway rend des **instants** (`lastSeenAt`, `lastActivityAt`) et l'écran en
 * fait des durées : une durée calculée au serveur vieillit dans le navigateur.</p>
 */
export interface RunnerHostOverview {
  /**
   * `null` pour le poste **virtuel** « Hébergé » (F-71 / SF-71-01) : il n'existe **aucune ligne en
   * base** pour lui, et donc aucun identifiant à envoyer nulle part. Nul par choix, pas par
   * omission — un identifiant constant finirait envoyé à un endpoint qui répondrait 404.
   */
  id: string | null;
  name: string;
  /**
   * Vrai pour le poste **« Hébergé »** (F-71 / SF-71-01), qui regroupe les projets sans machine —
   * dépôt GitHub, archive importée. **Ce n'est pas un poste** : ni appairage, ni runner, ni
   * suppression, ni état de mission. Il n'apparaît que s'il porte quelque chose.
   */
  virtual?: boolean;
  /** Dernier segment de la racine déclarée (ex. `dev`), jamais le chemin absolu de la machine. */
  rootName?: string | null;
  os?: string | null;
  /** `posix`, `powershell` ou `cmd`, ou `null` si aucun runner ne l'a déclaré. */
  shell?: string | null;
  elevated?: boolean | null;
  /**
   * Version du binaire que le runner de ce poste **déclare** (F-81 / SF-81-03), ou `null` s'il n'a
   * jamais rien déclaré.
   *
   * <p>Rendue pour que « son runner est-il à jour ? » ait une **réponse** au lieu d'être devinée.
   * Et pour rien d'autre : aucun geste de l'écran n'en dépend, aucun runner n'est refusé sur sa
   * valeur — un poste qui travaille ne s'arrête pas parce qu'une version a bougé.</p>
   */
  runnerVersion?: string | null;
  connected: boolean;
  /**
   * **État de mission** déclaré (F-60) — `ACTIVE`, `PENDING`, `CLOSED`. La gateway rend **tous**
   * les postes, clôturés compris : « se ranger sans disparaître » est une affaire d'écran, et
   * c'est `/postes` qui met les missions closes dans un repli plutôt que de les perdre.
   */
  missionStatus?: HostMissionStatus | null;
  lastSeenAt?: string | null;
  /** `null` pour le poste « Hébergé » (F-71) : rien n'a été créé, il n'a pas de date. */
  createdAt: string | null;
  /** Dernière activité observée sur le poste, tous projets confondus. */
  lastActivityAt?: string | null;
  /** Nombre de projets actifs maintenant — « ce qui tourne ». */
  activeProjects: number;
  /**
   * Nombre de **terminaux vivants** sur ce poste (F-70 / SF-70-01), **terminal du poste compris**
   * (F-74) : un onglet ouvert dessus tient une place dans le plafond de quatre comme un autre.
   */
  liveTerminals?: number;
  /**
   * Identifiant du **terminal du poste** (F-74 / SF-74-01), ou `null` s'il n'a jamais été ouvert.
   *
   * <p>L'écran n'en a pas besoin pour **proposer** le geste — l'endpoint retrouve ou crée — mais il
   * lui faut pour savoir de quel terminal on parle, et donc s'il vit.</p>
   */
  hostTerminalId?: string | null;
  /** Vrai si un onglet vit sur le terminal du poste **maintenant** (F-70 / F-74). */
  hostTerminalLive?: boolean;
  /**
   * Ce que fait le **terminal du poste** (F-76 / SF-76-01). Rendu parce qu'on y travaille : une
   * carte muette sur un terminal que la supervision montre en train d'attendre serait le contraire
   * de « même source, deux densités ».
   */
  hostTerminalPreview?: TerminalPreview | null;
  /**
   * Identifiant du **terminal Teams** du poste (F-89 / SF-89-01), ou `null` s'il n'a jamais été
   * ouvert — ou si le compte n'a pas l'option, auquel cas la carte n'a rien à proposer.
   */
  teamsTerminalId?: string | null;
  /** Vrai si un onglet vit sur le terminal Teams **maintenant** (F-70 / F-89). */
  teamsTerminalLive?: boolean;
  projects: HostProjectSummary[];
  /** Les espaces où ce client est activé (F-106 / SF-106-01) ; absent d'une gateway antérieure. */
  spaces?: ClientSpace[];
  /**
   * Où en est le runner de ce poste par rapport à celui que la gateway sert (F-111 / SF-111-01).
   * `null` pour « Hébergé », absent d'une gateway antérieure.
   */
  runnerUpdate?: RunnerUpdateView | null;
}

/** Statut de mise à jour du runner d'un poste (F-111 / SF-111-01). */
export type RunnerUpdateStatus = 'UNKNOWN' | 'UP_TO_DATE' | 'AVAILABLE' | 'MANUAL_LAST_TIME' | 'MANUAL_JAVA';

/**
 * Où en est le runner d'un poste (F-111 / SF-111-01) : à jour, mise à jour disponible d'un clic,
 * manuelle une dernière fois (runner sans lanceur), manuelle faute de Java — et si elle est requise.
 */
export interface RunnerUpdateView {
  status: RunnerUpdateStatus;
  /** Une capacité dont le poste se sert manque au runner (ex. `teams`). */
  required: boolean;
  installedVersion: string | null;
  installedId: string | null;
  servedVersion: string | null;
  servedId: string | null;
  installedJava: number | null;
  requiredJava: number;
  teamsMissing: boolean;
  /** Ce qu'apporte la version servie, en quelques lignes (manifeste signé, F-111 / SF-111-03). */
  notes: string[];
  /** Une version **signée** est servie : la mise à jour d'un clic est possible (F-111 / SF-111-03). */
  updatable?: boolean;
  /** Le bouton « Mettre à jour » a un sens : disponible, signée, runner qui comprend la commande (SF-111-04). */
  oneClick?: boolean;
  /** La dernière mise à jour de ce poste (F-111 / SF-111-04). */
  progress?: RunnerUpdateProgress | null;
}

/** État d'une mise à jour du runner (F-111 / SF-111-04). */
export type RunnerUpdateState =
  | 'REQUESTED' | 'DOWNLOADING' | 'WAITING' | 'RESTARTING' | 'SUCCEEDED' | 'FAILED' | 'ROLLED_BACK';

/** Une mise à jour du runner d'un poste : où elle en est, et comment elle a fini (F-111 / SF-111-04). */
export interface RunnerUpdateProgress {
  id: string;
  state: RunnerUpdateState;
  fromVersion: string | null;
  toVersion: string;
  /** Motif d'échec, ou activités attendues (« commande, capture »). */
  detail: string | null;
  forced: boolean;
  requestedAt: string;
  updatedAt: string;
  finishedAt: string | null;
  /** En cours : état non terminal, nouvelles récentes. */
  active: boolean;
}

/**
 * Un **dossier** proposé au clic sous la racine d'un poste (F-71 / SF-71-02).
 *
 * <p>Taper un chemin à la main créait un projet vide qui n'échouait qu'au **premier usage**, quand
 * plus personne ne fait le lien avec la faute de frappe. Le runner liste, on clique.</p>
 */
export interface HostFolder {
  /** Nom du dossier, tel qu'il est sur la machine. */
  name: string;
  /** Chemin sous la racine du poste — la valeur à envoyer au rattachement. */
  path: string;
  /**
   * Vrai si un projet occupe **déjà** ce dossier. L'écran le marque et ne le propose pas : ouvrir
   * deux fois le même dossier a déjà produit deux entités du même nom.
   */
  used: boolean;
}

/** Réponse de `GET /api/runner-hosts/{id}/folders` (F-71 / SF-71-02). */
export interface HostFoldersResponse {
  /** Chemin parcouru, relatif à la racine ; chaîne vide = la racine elle-même. */
  path: string;
  /** Chemin du dossier parent, ou `null` à la racine — c'est ce qui permet de remonter. */
  parentPath: string | null;
  folders: HostFolder[];
  /**
   * Vrai si des dossiers **manquent** : la machine a tronqué sa liste, ou le plafond de la gateway
   * est atteint. Une liste incomplète se **dit** (SF-38-21).
   */
  truncated: boolean;
}

/**
 * **Ce qu'un terminal fait à l'instant** (F-76 / SF-76-01).
 *
 * <p>Quatre valeurs, et pas un texte libre : l'écran doit pouvoir **trier** (ce qui attend passe
 * devant), **signaler franchement** et **compter**. Aucune de ces trois règles ne tient sur une
 * phrase libre. Le *détail*, lui, est libre : c'est lui qui dit « npm test ».</p>
 */
export type TerminalActivity = 'IDLE' | 'THINKING' | 'RUNNING' | 'AWAITING_APPROVAL';

/**
 * **L'aperçu vivant d'un terminal** (F-76) : ce qu'il fait, et ses dernières lignes.
 *
 * <p>Le PO a écarté le rejeu de quatre flux complets — illisible dans une tuile. Ce qu'on cherche
 * du coin de l'œil, c'est *est-ce que ça avance* et *est-ce que ça attend quelque chose de moi* :
 * quelques lignes y répondent. **Même source, deux densités** — trois lignes sous le nom d'un
 * projet sur l'accueil, six dans une tuile de supervision.</p>
 */
export interface TerminalPreview {
  activity: TerminalActivity;
  /** Ce qui est en cours (« npm test »), ou `null` quand il n'y a rien à nommer. */
  activityDetail?: string | null;
  /** Les dernières lignes, déjà bornées et nettoyées par la gateway. */
  lines: string[];
  /** Instant du relevé, tel que la gateway l'a daté. */
  at?: string | null;
}

/**
 * Un **terminal vivant** (F-70 / SF-70-01) : un onglet ouvert, nommé de façon à ce que l'écran
 * puisse dire **lequel fermer** — et, depuis F-76, **ce qu'il est en train de faire**.
 */
export interface LiveTerminalEntry {
  workspaceId: string;
  workspaceName?: string | null;
  hostId?: string | null;
  hostName?: string | null;
  openedAt: string;
  /** F-76 : ce que ce terminal fait. Absent d'un backend antérieur — l'écran n'affiche rien. */
  activity?: TerminalActivity | null;
  activityDetail?: string | null;
  previewLines?: string[] | null;
  activityAt?: string | null;
  /** F-89 / SF-89-07 : ce terminal est le terminal Teams — sa tuile en porte la peau. Absent d'un backend antérieur. */
  teamsTerminal?: boolean | null;
}

/**
 * **L'état du registre des terminaux vivants** (F-70 / SF-70-01).
 *
 * <p>Le PO a tranché **quatre au maximum**, et l'écran doit dire ce que cela engage : quatre flux
 * vivants, ce sont quatre consommations simultanées — quatre tours facturés en parallèle. `limit`
 * n'est donc pas un détail technique, c'est le garde-fou qu'on affiche.</p>
 */
export interface LiveTerminals {
  limit: number;
  live: number;
  terminals: LiveTerminalEntry[];
}

/**
 * Un fichier déposé dans un terminal (F-115 / SF-115-01) : le chemin où l'agent le lira, sa taille,
 * et la cible atteinte (`HOSTED` workspace S3, `RUNNER` poste). Le binaire ne remonte jamais.
 */
export interface DepositedFile {
  /** Identifiant du dépôt persisté (F-169 / SF-169-02) : renvoyé dans `attachedDepositIds` à l'envoi. */
  id: string;
  path: string;
  size: number;
  target: string;
}

/** Réponse du dépôt (F-115 / SF-115-01) : un chemin par fichier reçu. */
export interface DepositResponse {
  files: DepositedFile[];
}

/**
 * Bloc discret « fichier déposé » (ou son échec) affiché dans le fil du terminal (F-115 / SF-115-02).
 * `path` + `sizeLabel` au succès ; `error` porte le message nommé de l'endpoint ; `cancelled` pour un
 * dépôt annulé par l'utilisateur.
 */
export interface TerminalDepositNotice {
  id: string;
  path?: string;
  sizeLabel?: string;
  error?: string;
  cancelled?: boolean;
  /**
   * Identifiant du dépôt persisté (F-169 / SF-169-02) : joint au message à l'envoi
   * (`attachedDepositIds`). Absent pour une puce d'échec / annulée.
   */
  depositId?: string;
  /** Taille du dépôt en octets (F-169 / SF-169-02), pour rendre la pièce jointe dans la bulle. */
  size?: number;
  /**
   * Marqueur posé dans la saisie à l'endroit du curseur (F-201 / SF-201-02) : `[Image #1]`,
   * `[Vidéo #1]`, `[Fichier #1]`. Absent pour une puce d'échec / annulée.
   */
  marker?: string;
}
