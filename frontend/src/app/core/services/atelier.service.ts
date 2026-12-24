import { HttpClient, HttpErrorResponse, HttpEvent, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, tap } from 'rxjs';

import { AuthService } from './auth.service';
import { HostPresenceService } from './host-presence.service';
import { JourneyService } from './journey.service';
import { depositFileName } from './deposit-file-name';
import { normalizeTurnQuestions } from './turn-questions';
import {
  AtelierAgentStreamAction,
  AtelierFileDiff,
  AtelierAgentStreamHandlers,
  AtelierChatRequest,
  AtelierTurnMode,
  AtelierConfirmDecision,
  AtelierConfirmationState,
  AtelierChatResponse,
  AtelierQuestion,
  AtelierAnswerRequest,
  AtelierCompactResult,
  AtelierEngineStatus,
  AtelierMessage,
  AtelierResume,
  AtelierStreamAction,
  AtelierStreamHandlers,
  AtelierSteerAccepted,
  AtelierTurnFollower,
  AtelierTurnState,
  CreateGitWorkspaceRequest,
  DepositResponse,
  ExecutionTargetRequest,
  FileContent,
  GitBranches,
  GitCommitResult,
  GitPullRequestRequest,
  GitPullRequestResult,
  GitPushRequest,
  GitPushResult,
  AttachHostRequest,
  HostFoldersResponse,
  HostMissionRequest,
  HostMissionStatus,
  RunnerAuditEntry,
  RunnerHost,
  RunnerHostOverview,
  RunnerHostRequest,
  ClientSpace,
  RunnerKillResult,
  ProxyRelayFormats,
  RunnerDownloadFormats,
  RunnerPairingCode,
  RunnerStatus,
  WorkspaceDetail,
  WorkspaceExecutionTarget,
  WorkspaceSummary,
  WriteFileRequest,
  AtelierPlanStep,
  AtelierTeamsCard,
  AtelierTerminalEmail,
  AtelierTerminalPage,
  AtelierTerminalAttente,
  AtelierSubjectHandoff,
  AtelierGovernanceProposal,
  AtelierAppRequest,
  AtelierProofBlock,
  AtelierGalleryBlock,
  AtelierTerminalAudio,
  AtelierTerminalVideo,
  TeamsAccess,
  AtelierNextStep,
  AtelierNextStepsChantier,
} from '../models/atelier.models';

/**
 * Plateformes pour lesquelles la gateway sert le relais `px` (F-59 / SF-59-01).
 *
 * macOS Intel n'y figure pas : le projet amont ne publie pas ce binaire, et en fabriquer un
 * reviendrait à maintenir une version autre que celle publiée — hors périmètre. Le chemin `pip3` y
 * reste proposé.
 */
export type ProxyRelayPlatform = 'windows' | 'macos-aarch64' | 'linux-x64';

/** Ce que sert cette gateway, lu avant d'afficher le moindre lien (jamais un lien mort). */
export const PROXY_RELAY_FORMATS_PATH = '/api/runner/relay/formats';

/**
 * Notice **MIT** de `px`, affichable telle quelle. C'est la condition de sa redistribution, et
 * l'écran doit pouvoir la montrer **avant** de faire télécharger 21 Mo.
 */
export const PROXY_RELAY_LICENSE_PATH = '/api/runner/relay/license';

/** Chemin de téléchargement du relais pour une plateforme — une route par plateforme (D1, F-44). */
export function proxyRelayDownloadPath(platform: ProxyRelayPlatform): string {
  return `/api/runner/relay/${platform}`;
}

/**
 * Délai de la **sonde de flux retenu** (F-84 / SF-84-04), en millisecondes.
 *
 * <p>La prise en main (`started`, ou l'aparté `attached` d'un rebranchement) part en quelques
 * millisecondes sur un réseau direct. Ne rien en avoir reçu au bout de 4 s veut dire qu'un proxy
 * retient le flux jusqu'à sa fin — constaté en production derrière Netskope, où un tour de huit
 * minutes n'a rien affiché. La vue suit alors le tour par fenêtres. Partagé par l'écran émetteur
 * (`AtelierComponent`) et par la place lectrice de la mosaïque (`LiveTurnView`, F-84 / SF-84-07).</p>
 */
export const TURN_STREAM_PROBE_MS = 4_000;

/** Échéance d'une fenêtre de suivi (F-84 / SF-84-04), sous les délais d'inactivité des proxys. */
export const TURN_WINDOW_WAIT_MS = 20_000;

/** Attente avant de réessayer une fenêtre qui n'a trouvé aucun tour (fini, ou pas encore ouvert). */
export const TURN_WINDOW_IDLE_RETRY_MS = 2_000;

/** Fenêtres `idle` consécutives au-delà desquelles on s'en remet au flux d'origine. */
export const TURN_WINDOW_MAX_IDLE = 3;

/** Réglages du suivi par fenêtres — les valeurs par défaut valent en production. */
export interface TurnWindowOptions {
  waitMs?: number;
  idleRetryMs?: number;
  maxIdle?: number;
  /** Le fil suivi (F-221 / SF-221-03) : un chantier, ou absent pour le fil commun. */
  chantier?: number | null;
}

/** Un fil actif d'un sujet (F-221 / SF-221-02) : `chantier` absent (`null`) = fil commun. */
export interface AtelierLane {
  chantier: number | null;
  live: boolean;
  autonomy: boolean;
  startedAt: number;
}

/** Le paramètre `chantier` d'une requête de fil (F-221) : rien pour le fil commun. */
export function laneQuery(chantier: number | null | undefined, first = true): string {
  return chantier ? `${first ? '?' : '&'}chantier=${encodeURIComponent(String(chantier))}` : '';
}

/**
 * Accès à l'API de l'Atelier (F-28 « Claude Code Lite »). Le frontend ne communique qu'avec la
 * Gateway (`/api/...`), jamais directement avec un fournisseur IA. L'isolation des données est
 * garantie côté backend via le `user_id` porté par le JWT (ajouté par l'`authInterceptor`).
 */
@Injectable({ providedIn: 'root' })
export class AtelierService {
  private readonly http = inject(HttpClient);
  private readonly auth = inject(AuthService);
  /** État des postes partagé par tout l'écran (F-97 / SF-97-02) : tout refus y est écrit. */
  private readonly presence = inject(HostPresenceService);
  private readonly journeys = inject(JourneyService);

  /** Crée un workspace à partir d'une archive `.zip` (multipart, champ `file`, `name` optionnel). */
  createWorkspace(file: File, name?: string): Observable<WorkspaceDetail> {
    const form = new FormData();
    form.append('file', file);
    if (name) {
      form.append('name', name);
    }
    return this.http.post<WorkspaceDetail>('/api/workspaces', form);
  }

  /**
   * Ouvre un projet qui vit **déjà sur la machine** de l'utilisateur (F-38 / SF-38-15).
   *
   * <p>Le corps ne porte qu'un **nom** : aucun chemin n'est transmis, et aucun ne le sera. Un
   * navigateur ne peut pas donner un chemin du disque, et la gateway n'a aucune raison de connaître
   * l'arborescence de la machine — le dossier se désigne au lancement du runner.</p>
   */
  createLocalWorkspace(name: string): Observable<WorkspaceDetail> {
    return this.http.post<WorkspaceDetail>('/api/workspaces/local', { name });
  }

  /**
   * Ouvre un projet sur un dépôt GitHub (F-31 / SF-31-02). Aucun secret ne transite : le jeton
   * d'accès a été enregistré séparément (réglages) et n'est manipulé que côté backend.
   */
  createGitWorkspace(request: CreateGitWorkspaceRequest): Observable<WorkspaceDetail> {
    return this.http.post<WorkspaceDetail>('/api/workspaces/git', request);
  }

  /**
   * Publie le travail de la session sur une branche dédiée (F-31 / SF-31-04) et renvoie le lien
   * d'ouverture de pull request. Réponse `200` même si rien n'a été poussé : `pushed` dit ce qui
   * s'est réellement passé, et `reply` en donne la cause.
   */
  pushBranch(id: string, request: GitPushRequest): Observable<GitPushResult> {
    return this.http.post<GitPushResult>(`/api/workspaces/${id}/git/push`, request);
  }

  /**
   * Ouvre la pull request de la branche publiée (F-31 / SF-31-05). Réponse `200` même si rien n'a
   * été ouvert : `created` dit ce qui s'est réellement passé — constaté auprès de GitHub, pas déduit
   * de ce que l'agent répond — et `reply` en donne la cause.
   */
  createPullRequest(id: string, request: GitPullRequestRequest): Observable<GitPullRequestResult> {
    return this.http.post<GitPullRequestResult>(`/api/workspaces/${id}/git/pull-request`, request);
  }

  /**
   * Workspaces de l'utilisateur. Avec `'VIGIE'` (F-107 / SF-107-07) : ses seuls **terminaux Teams**, sous
   * le droit Vigie — la liste d'un terminal ouvert depuis la Vigie par un compte qui n'a pas la Forge.
   */
  listWorkspaces(space?: 'VIGIE'): Observable<WorkspaceSummary[]> {
    if (space === undefined) {
      return this.http.get<WorkspaceSummary[]>('/api/workspaces');
    }
    return this.http.get<WorkspaceSummary[]>('/api/workspaces', { params: { space } });
  }

  /** Détail d'un workspace : métadonnées + arborescence des fichiers. */
  getWorkspace(id: string): Observable<WorkspaceDetail> {
    return this.http.get<WorkspaceDetail>(`/api/workspaces/${id}`);
  }

  /** Contenu texte d'un fichier du workspace. */
  getFile(id: string, path: string): Observable<FileContent> {
    return this.http.get<FileContent>(`/api/workspaces/${id}/file`, { params: { path } });
  }

  /** Écrit (remplace) le contenu texte d'un fichier du workspace. */
  /** Branches du dépôt, avec celle du projet et celle par défaut (F-31 / SF-31-10). */
  gitBranches(id: string): Observable<GitBranches> {
    return this.http.get<GitBranches>(`/api/workspaces/${id}/git/branches`);
  }

  /** Place le projet sur une branche existante (F-31 / SF-31-10). */
  switchGitBranch(id: string, branch: string): Observable<WorkspaceDetail> {
    return this.http.put<WorkspaceDetail>(`/api/workspaces/${id}/git/branch`, { branch });
  }

  /** Crée une branche depuis celle du projet et s'y place (F-31 / SF-31-10). */
  createGitBranch(id: string, branch: string): Observable<WorkspaceDetail> {
    return this.http.post<WorkspaceDetail>(`/api/workspaces/${id}/git/branches`, { branch });
  }

  /**
   * Publie les modifications faites par l'utilisateur en un commit sur une branche dédiée
   * (F-31 / SF-31-09, endpoint de SF-31-08). Un seul appel porte tous les fichiers : le commit est
   * atomique côté serveur.
   */
  commitGitFiles(id: string, branch: string, message: string): Observable<GitCommitResult> {
    // Le serveur publie tout le travail non publié du projet : l'écran n'envoie pas de contenus.
    return this.http.post<GitCommitResult>(`/api/workspaces/${id}/git/commit`, { branch, message });
  }

  writeFile(id: string, path: string, content: string): Observable<void> {
    const body: WriteFileRequest = { content };
    return this.http.put<void>(`/api/workspaces/${id}/file`, body, { params: { path } });
  }

  /**
   * Dépose un ou plusieurs fichiers dans un terminal (F-115 / SF-115-01, `POST .../deposit`,
   * multipart, champ `files`). Rend le flux d'événements HTTP (avec `reportProgress`) : le conteneur
   * y lit la progression, et **annule** en se désabonnant. Aucun filtre de type côté client — le
   * dépôt sur une machine ou un workspace n'est pas l'upload documentaire (F-85).
   */
  deposit(id: string, files: File[]): Observable<HttpEvent<DepositResponse>> {
    const form = new FormData();
    // F-201 / SF-201-02 : une capture collée s'appelle toujours « image.png » ; on l'envoie sous un
    // nom horodaté (le serveur reste la source de vérité de l'unicité, SF-201-01).
    const now = new Date();
    for (const file of files) {
      form.append('files', file, depositFileName(file.name, now));
    }
    return this.http.post<DepositResponse>(`/api/workspaces/${id}/deposit`, form, {
      observe: 'events',
      reportProgress: true,
    });
  }

  /** Supprime un fichier du workspace (RGPD/gestion, SF-28-14). Renvoie 204 (pas de corps). */
  deleteFile(id: string, path: string): Observable<void> {
    return this.http.delete<void>(`/api/workspaces/${id}/file`, { params: { path } });
  }

  /**
   * Renomme (ou déplace) un fichier du workspace (SF-28-14) : `from` → `to`. Le backend valide les
   * chemins (`invalid_file_path`) sous double filtre `user_id` et renvoie l'arborescence à jour.
   */
  renameFile(id: string, from: string, to: string): Observable<WorkspaceDetail> {
    return this.http.post<WorkspaceDetail>(`/api/workspaces/${id}/file/rename`, { from, to });
  }

  /** Exporte tout le workspace en archive `.zip` (SF-28-14) : réponse binaire (`application/zip`). */
  exportZip(id: string): Observable<Blob> {
    return this.http.get(`/api/workspaces/${id}/export`, { responseType: 'blob' });
  }

  /**
   * Importe le texte de documents de la bibliothèque personnelle (F-08) dans le workspace
   * (SF-28-13). Chaque document est écrit sous `bibliotheque/<nom>.md` côté backend, qui relit les
   * documents sous double filtre `user_id` (isolation) et renvoie l'arborescence à jour.
   */
  importLibrary(id: string, documentIds: string[]): Observable<WorkspaceDetail> {
    return this.http.post<WorkspaceDetail>(`/api/workspaces/${id}/import-library`, { documentIds });
  }

  /**
   * Envoie un message ; Claude lit/édite les fichiers via une boucle tool-use côté backend.
   * `mode` (F-120 / SF-120-02) porte le mode du tour ; défaut `ACT` (comportement historique).
   */
  chat(id: string, message: string, mode: AtelierTurnMode = 'ACT'): Observable<AtelierChatResponse> {
    const body: AtelierChatRequest = { message, mode };
    return this.http.post<AtelierChatResponse>(`/api/workspaces/${id}/chat`, body);
  }

  /**
   * Envoie un message en **streaming** (SF-28-05) : consomme le flux SSE de
   * `POST /api/workspaces/{id}/chat/stream` via `fetch` + `ReadableStream` (EventSource ne supporte
   * pas POST). Relaie chaque étape (`onAction`), le commentaire de tour (`onText`), puis `onDone`
   * (réponse finale + actions) ; toute erreur (HTTP ou `event:error`) appelle `onError`. Ne lève
   * jamais : les échecs passent par `onError`.
   */
  async streamChat(id: string, message: string, handlers: AtelierStreamHandlers,
      mode: AtelierTurnMode = 'ACT', force = false, attachedDepositIds: string[] = [],
      chantier: number | null = null, split = false, via: 'JARVIS' | null = null,
      heardBeforeCut: string | null = null, presentation = false, continuation = false,
      teamsCollectionId: string | null = null, subjects: string[] | null = null): Promise<void> {
    // F-131 / SF-131-01 : on retient si le tour s'est réellement CONCLU dans ce flux — un `done`
    // non-suite ou une erreur. Sinon, la fermeture du flux est un DÉTACHEMENT (le serveur a peut-être
    // fini, mais l'écran n'a rien reçu) : c'est ce cas qui laissait le spinner tourner sans fin.
    let settled = false;
    const watched: AtelierStreamHandlers = {
      ...handlers,
      onDone: (done) => {
        // Le `done` d'un tour de suite n'est pas la fin du tour : le flux reste vivant.
        if (done.followUp !== true) {
          settled = true;
        }
        handlers.onDone(done);
      },
      onError: (code, reason) => {
        settled = true;
        handlers.onError(code, reason);
      },
    };
    try {
      const token = this.auth.token();
      const response = await fetch(`/api/workspaces/${id}/chat/stream`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Accept: 'text/event-stream',
          ...(token ? { Authorization: `Bearer ${token}` } : {}),
        },
        // F-120 / SF-120-02 : le mode du tour voyage avec chaque requête ; défaut ACT.
        // F-161 / SF-161-01 : `force` est « demander quand même ». Il ne voyage QUE lorsque
        // l'utilisateur a explicitement passé outre la porte du runner — la requête ordinaire ne
        // porte rien de plus qu'avant.
        // F-169 / SF-169-02 : `attachedDepositIds` ne voyage QUE lorsqu'un message joint des pièces —
        // absent ⇒ le backend consomme les dépôts par fenêtre temporelle (rétrocompat stricte).
        body: JSON.stringify({
          message,
          mode,
          ...(force ? { force: true } : {}),
          ...(attachedDepositIds.length > 0 ? { attachedDepositIds } : {}),
          // F-221 / SF-221-03 : le fil de l'envoi — absent pour le fil commun.
          ...(chantier ? { chantier } : {}),
          // F-221 / SF-221-05 : ce fil est montré dans un volet du split — ses suites s'y limitent.
          ...(chantier && split ? { split: true } : {}),
          // F-231 / SF-231-06 : né à la voix, dans l'écran Jarvis — absent pour un message tapé.
          ...(via ? { via } : {}),
          // F-233 / SF-233-09 (D10) : la part entendue de la réponse orale que le PO a coupée (voix seulement).
          ...(via && heardBeforeCut ? { heardBeforeCut } : {}),
          // F-241 / SF-241-03 (D17) : l'écran Jarvis est en présentation — ni portrait, ni élément personnel.
          ...(via && presentation ? { presentation: true } : {}),
          // F-282 / SF-282-04 : l'utilisateur a marqué cet envoi « suite » — absent pour une demande indépendante.
          ...(continuation ? { continuation: true } : {}),
          // F-285 / SF-285-02 : la collecte Teams validée qui part avec ce message — absente sinon.
          ...(teamsCollectionId ? { teamsCollectionId } : {}),
          // F-301 / SF-301-03 : les sujets cochés au lancement d'une routine — absents = tous les sujets.
          ...(subjects && subjects.length > 0 ? { subjects } : {}),
        }),
      });
      if (!response.ok || !response.body) {
        handlers.onError('request_failed');
        return;
      }
      const reader = response.body.getReader();
      const decoder = new TextDecoder();
      let buffer = '';
      for (;;) {
        const { value, done } = await reader.read();
        if (done) {
          break;
        }
        buffer += decoder.decode(value, { stream: true });
        let sep: number;
        while ((sep = buffer.indexOf('\n\n')) >= 0) {
          this.dispatchSseEvent(buffer.slice(0, sep), watched);
          buffer = buffer.slice(sep + 2);
        }
      }
      // Le flux s'est refermé sans que le tour se conclue ici (F-131 / SF-131-01) : le filet côté
      // écran prend le relais — rattrapage puis, à défaut, « réponse non reçue — Rejouer ? ».
      if (!settled) {
        handlers.onClosed?.();
      }
    } catch {
      // Une erreur de lecture APRÈS une conclusion déjà émise ne doit pas rejouer un échec.
      if (!settled) {
        handlers.onError('request_failed');
      }
    }
  }

  /**
   * **Se rebrancher** sur le tour en cours d'un projet (F-84 / SF-84-02).
   *
   * Rouvrir le terminal ne relance rien : l'écran rejoue ce qu'il a manqué depuis `cursor`, puis
   * reprend le direct. `cursor = 0` — le cas d'un écran neuf — veut dire « je n'ai rien vu ».
   *
   * Rend un `AbortController` : quitter l'écran **détache le spectateur**, et c'est tout. Depuis
   * F-84, abandonner ce flux n'arrête plus le tour — c'était précisément le défaut.
   */
  attachTurn(id: string, cursor: number, handlers: AtelierStreamHandlers,
      chantier: number | null = null): AbortController {
    const abort = new AbortController();
    void this.readTurnStream(id, cursor, handlers, abort, undefined, chantier);
    return abort;
  }

  /**
   * **Suivre un tour par fenêtres** (F-84 / SF-84-04).
   *
   * Derrière un proxy d'entreprise qui inspecte le TLS (constaté : Netskope, le 2026-09-13), le
   * corps d'une réponse `text/event-stream` est **retenu jusqu'à sa fin** : un tour de huit minutes
   * n'affichait rien avant la dernière seconde. Une réponse **close**, elle, est relâchée. On se
   * rebranche donc en boucle sur `chat/attach?cursor=…&waitMs=…` : la gateway livre ce qui est neuf
   * depuis le curseur puis clôt, et l'on repart du nouveau curseur. Même endpoint, mêmes événements,
   * même numérotage — aucun nouveau transport.
   *
   * - `cursor` est lu à chaque fenêtre : c'est l'appelant qui sait ce qu'il a déjà vu, quelle que
   *   soit la source qui le lui a livré ;
   * - l'aparté `attached` n'est transmis qu'**une fois** — le rejouer à chaque fenêtre remettrait
   *   l'écran à zéro ;
   * - `done` ou `error` arrêtent le suivi ; `idle` (rien ne tourne, ou réseau coupé) est réessayé
   *   quelques fois, puis transmis : le flux d'origine, lui, porte la fin du tour.
   */
  followTurnInWindows(
    id: string,
    cursor: () => number,
    handlers: AtelierStreamHandlers,
    options: TurnWindowOptions = {},
  ): AtelierTurnFollower {
    const waitMs = options.waitMs ?? TURN_WINDOW_WAIT_MS;
    const idleRetryMs = options.idleRetryMs ?? TURN_WINDOW_IDLE_RETRY_MS;
    const maxIdle = options.maxIdle ?? TURN_WINDOW_MAX_IDLE;
    let stopped = false;
    let current: AbortController | null = null;
    let attachedForwarded = false;

    const loop = async (): Promise<void> => {
      let idleStreak = 0;
      while (!stopped) {
        let idle = false;
        let ended = false;
        current = new AbortController();
        await this.readTurnStream(id, cursor(), {
          ...handlers,
          onAttached: (state) => {
            if (!attachedForwarded) {
              attachedForwarded = true;
              handlers.onAttached?.(state);
            }
          },
          onIdle: () => {
            idle = true;
          },
          onDone: (done) => {
            // Le `done` d'un tour de suite n'est pas la fin du tour vivant (F-84 / SF-84-06) : les
            // fenêtres continuent de le suivre.
            ended = done.followUp !== true;
            handlers.onDone(done);
          },
          onError: (code, reason) => {
            ended = true;
            handlers.onError(code, reason);
          },
        }, current, waitMs, options.chantier ?? null);
        if (stopped || ended) {
          return;
        }
        if (!idle) {
          idleStreak = 0;
          continue;
        }
        idleStreak += 1;
        if (idleStreak >= maxIdle) {
          handlers.onIdle?.();
          return;
        }
        await new Promise((resolve) => setTimeout(resolve, idleRetryMs));
      }
    };
    void loop();
    return {
      stop: () => {
        stopped = true;
        current?.abort();
      },
    };
  }

  /** L'état du tour d'un projet : est-ce que ça tourne, et à quel curseur (F-84 / SF-84-02). */
  getTurnState(id: string, chantier: number | null = null): Observable<AtelierTurnState> {
    return this.http.get<AtelierTurnState>(`/api/workspaces/${id}/chat/turn${laneQuery(chantier)}`);
  }

  /** Les fils actifs du sujet (F-221 / SF-221-02) : tour vivant ou course autonome, par chantier. */
  getLanes(id: string): Observable<{ lanes: AtelierLane[] }> {
    return this.http.get<{ lanes: AtelierLane[] }>(`/api/workspaces/${id}/chat/lanes`);
  }

  /**
   * Lit le flux de rebranchement ; un abandon (écran quitté) n'est jamais une erreur à signaler.
   * Avec `waitMs`, la gateway clôt la réponse dès qu'elle a livré du neuf (SF-84-04).
   */
  private async readTurnStream(
    id: string,
    cursor: number,
    handlers: AtelierStreamHandlers,
    abort: AbortController,
    waitMs?: number,
    chantier: number | null = null,
  ): Promise<void> {
    try {
      const token = this.auth.token();
      const windowParam = waitMs === undefined ? '' : `&waitMs=${encodeURIComponent(String(waitMs))}`;
      const response = await fetch(
        `/api/workspaces/${id}/chat/attach?cursor=${encodeURIComponent(String(cursor))}${windowParam}`
          + laneQuery(chantier, false),
        {
          method: 'GET',
          headers: {
            Accept: 'text/event-stream',
            ...(token ? { Authorization: `Bearer ${token}` } : {}),
          },
          signal: abort.signal,
        },
      );
      if (!response.ok || !response.body) {
        // Se rebrancher est un CONFORT : échouer ici ne doit pas afficher une panne sur un écran
        // qui, par ailleurs, fonctionne. On reste simplement sans direct.
        handlers.onIdle?.();
        return;
      }
      const reader = response.body.getReader();
      const decoder = new TextDecoder();
      let buffer = '';
      for (;;) {
        const { value, done } = await reader.read();
        if (done) {
          break;
        }
        buffer += decoder.decode(value, { stream: true });
        let sep: number;
        while ((sep = buffer.indexOf('\n\n')) >= 0) {
          this.dispatchSseEvent(buffer.slice(0, sep), handlers);
          buffer = buffer.slice(sep + 2);
        }
      }
    } catch {
      // Abandon volontaire (écran quitté) ou réseau coupé : dans les deux cas, plus de direct.
      handlers.onIdle?.();
    }
  }

  /** Parse un événement SSE (`event:` + `data:`) et route vers le bon callback. */
  private dispatchSseEvent(raw: string, handlers: AtelierStreamHandlers): void {
    let event = 'message';
    let data = '';
    let id = '';
    for (const line of raw.split('\n')) {
      if (line.startsWith('event:')) {
        event = line.slice('event:'.length).trim();
      } else if (line.startsWith('data:')) {
        data += line.slice('data:'.length).trim();
      } else if (line.startsWith('id:')) {
        // Le numéro d'ordre de l'événement (F-84 / SF-84-02) : c'est le curseur à renvoyer pour se
        // rebrancher. Les apartés de branchement portent 0 et ne le font jamais avancer.
        id = line.slice('id:'.length).trim();
      }
    }
    if (!data) {
      return;
    }
    const seq = Number(id);
    if (Number.isFinite(seq) && seq > 0) {
      // Déjà vu par une autre source (F-84 / SF-84-04) : un événement ne s'applique qu'une fois.
      if (handlers.acceptSeq && !handlers.acceptSeq(seq)) {
        return;
      }
      handlers.onSeq?.(seq);
    }
    let payload: Partial<AtelierStreamAction> & { text?: string; error?: string; reason?: string } & {
      reply?: string;
      actions?: AtelierChatResponse['actions'];
      messageId?: string;
      output?: string;
      toolUseId?: string;
      tool?: string;
      detail?: string;
      decision?: string;
      /** Délai d'expiration d'une demande d'autorisation, en ms (F-47 / SF-47-02). */
      timeoutMs?: number;
      /** La gateway propose « toujours autoriser cette commande » (F-121 / SF-121-02-FE). */
      allowAlwaysOffered?: boolean;
      /** Corrélation d'une question structurée (F-164 / SF-164-02) : `question_request`/`_state`/`_resolved`. */
      callId?: string;
      /** Le lot de questions posé par l'agent (F-164 / SF-164-02). */
      questions?: AtelierQuestion[];
      /** Statut de résolution d'une question (F-164 / SF-164-02) : `answered`, `timeout`, … */
      status?: string;
      /** Choix retenus par défaut au timeout d'une question (F-164 / SF-164-06), additif. */
      defaults?: unknown;
      tokens?: number;
      inputTokens?: number;
      outputTokens?: number;
      activeSeconds?: number;
      budgetReached?: boolean;
      /** Plan de travail relayé au fil de l'eau (F-39 / SF-39-13). */
      steps?: AtelierPlanStep[];
      /** Bloc riche posé dans le fil d'un terminal Teams (F-89 / SF-89-02). */
      card?: AtelierTeamsCard;
      /** Reçu d'un courriel mis en file (F-110 / SF-110-02). */
      email?: AtelierTerminalEmail;
      /** Page publiée par l'agent (F-109 / SF-109-03). */
      page?: AtelierTerminalPage;
      /** Carte d'une attente (F-175 / SF-175-05). */
      attente?: AtelierTerminalAttente;
      /** Bloc de passation vers un sujet (F-179 / SF-179-01). */
      handoff?: AtelierSubjectHandoff;
      /** Carte de proposition de gouvernance (F-177 / SF-177-02). */
      proposal?: AtelierGovernanceProposal;
      /** Carte « Enregistrer ce besoin ? » (F-205 / SF-205-02). */
      besoin?: AtelierAppRequest;
      proof?: AtelierProofBlock;
      /** Galerie d'images (F-278 / SF-278-01). */
      gallery?: AtelierGalleryBlock;
      /** Vidéo et sons publiés (F-213 / SF-213-01). */
      video?: AtelierTerminalVideo;
      audio?: AtelierTerminalAudio;
      /** La question à laquelle une étape est rattachée (F-210 / SF-210-01). */
      question?: unknown;
      /** Rebranchement sur un tour en cours (F-84 / SF-84-02). */
      turnId?: string | null;
      cursor?: number;
      startedAt?: number;
      droppedThrough?: number;
      /** Poste qui vient de refuser un appel, et l'instant serveur du refus (F-97 / SF-97-02). */
      hostId?: string;
      at?: number;
      /** Précisions déposées pendant le tour (F-84 / SF-84-06). */
      steerId?: string;
      steerIds?: string[];
      step?: number;
      followUp?: boolean;
      /** Montant du tour, déjà formaté en euros (F-133 / SF-133-02). Absent hors administration. */
      costEur?: string;
      /** Le modèle a soumis un plan à approbation ce tour (F-121 / SF-121-10). */
      planSubmitted?: boolean;
      // F-192 / SF-192-02 : les suites proposées par l'agent (événement done).
      nextSteps?: AtelierNextStep[];
      // F-196 / SF-196-02 : l'avancement du chantier guidé ouvert (événement done).
      nextStepsChantier?: AtelierNextStepsChantier | null;
      // F-304 / SF-304-03 : le contrôle des faits des messages prêts à partir (événement done).
      factCheck?: unknown;
      /** Compaction du fil (F-162 / SF-162-03) : en cours, et nombre de tours résumés à la fin. */
      running?: boolean;
      summarizedTurns?: number;
      /** Repère du/des tour(s) retrouvé(s) par recall (F-162 / SF-162-03). */
      repere?: string;
    };
    try {
      payload = JSON.parse(data);
    } catch {
      return;
    }
    if (event === 'started') {
      // La demande est prise en main (F-84 / SF-84-04) : premier événement du tour.
      handlers.onStarted?.({
        turnId: payload.turnId ?? null,
        startedAt: typeof payload.startedAt === 'number' ? payload.startedAt : 0,
      });
    } else if (event === 'action') {
      // F-210 / SF-210-01 : `question` (additif) rattache l'étape à une question du tour découpé.
      handlers.onAction({
        type: payload.type ?? 'read',
        path: payload.path,
        ...(typeof payload.question === 'number' ? { question: payload.question } : {}),
      });
    } else if (event === 'questions') {
      // F-210 / SF-210-01 : les questions du tour. Un instantané illisible est ignoré — pas de piste creuse.
      const questions = normalizeTurnQuestions(payload);
      if (questions) {
        handlers.onQuestions?.(questions);
      }
    } else if (event === 'output') {
      // Sortie d'une commande exécutée sur la machine connectée (F-38 / SF-38-07). Additif : un
      // backend antérieur ne l'émet pas, et un appelant qui ne s'y abonne pas l'ignore.
      handlers.onOutput?.(payload.output ?? '');
    } else if (event === 'text') {
      handlers.onText(payload.text ?? '');
    } else if (event === 'confirm_request') {
      // L'agent attend une autorisation avant d'exécuter sur la machine (F-38 / SF-38-08) : le
      // tour est en pause tant que rien n'est décidé.
      handlers.onConfirmRequest?.({
        toolUseId: payload.toolUseId ?? '',
        tool: payload.tool ?? '',
        detail: payload.detail ?? '',
        // Délai relayé par la gateway (F-47 / SF-47-02). La clé n'est posée que si elle vaut
        // quelque chose : tout ce qui n'est pas un nombre strictement positif est traité comme
        // absent — mieux vaut aucun compte à rebours qu'un compte à rebours faux.
        ...(typeof payload.timeoutMs === 'number' && payload.timeoutMs > 0
          ? { timeoutMs: payload.timeoutMs }
          : {}),
        // « Toujours autoriser cette commande » (F-121 / SF-121-02-FE) : proposé UNIQUEMENT quand
        // la gateway l'annonce — elle seule sait si une politique de permission est branchée. Tout
        // ce qui n'est pas `true` vaut faux : mieux vaut ne pas proposer le geste que promettre une
        // règle qui ne serait jamais écrite.
        allowAlwaysOffered: payload.allowAlwaysOffered === true,
      });
    } else if (event === 'confirm_state') {
      // Ce que le tour attend À L'INSTANT (F-84 / SF-84-03). Il arrive après le rejeu, et son
      // `timeoutMs` est le TEMPS RESTANT calculé par la gateway : c'est lui qui corrige le compte à
      // rebours, là où le `confirm_request` rejoué annoncerait encore le délai d'origine (SF-47-02).
      // Routé vers la même invite : pour l'écran, une attente est une attente.
      //
      // L'aparté ne porte PAS `allowAlwaysOffered` (l'état du tour, `PendingApproval`, ne le
      // connaît pas) : la clé est donc laissée ABSENTE plutôt que mise à faux, pour que l'invite
      // conserve ce qu'elle sait déjà de la même demande (F-121 / SF-121-02-FE, arbitrage A2).
      handlers.onConfirmRequest?.({
        toolUseId: payload.toolUseId ?? '',
        tool: payload.tool ?? '',
        detail: payload.detail ?? '',
        ...(typeof payload.timeoutMs === 'number' && payload.timeoutMs > 0
          ? { timeoutMs: payload.timeoutMs }
          : {}),
      });
    } else if (event === 'confirm_resolved') {
      handlers.onConfirmResolved?.({
        toolUseId: payload.toolUseId ?? '',
        decision: payload.decision === 'deny' || payload.decision === 'timeout'
          ? payload.decision
          : 'allow',
      });
    } else if (event === 'question_request') {
      // L'agent pose une question structurée (F-164 / SF-164-02) : le tour est en pause tant que rien
      // n'est répondu. Sans lot de questions, rien — mieux vaut aucune carte qu'un cadre creux.
      if (Array.isArray(payload.questions) && payload.questions.length > 0) {
        handlers.onQuestionRequest?.({
          callId: payload.callId ?? '',
          questions: payload.questions,
          // Même discipline que `confirm_request` (F-47 / SF-47-02) : la clé n'est posée que pour un
          // nombre strictement positif ; tout le reste vaut « aucun compte à rebours ».
          ...(typeof payload.timeoutMs === 'number' && payload.timeoutMs > 0
            ? { timeoutMs: payload.timeoutMs }
            : {}),
        });
      }
    } else if (event === 'question_state') {
      // Ce que le tour attend À L'INSTANT (F-84 / SF-84-03, comme `confirm_state`) : il arrive au
      // rejeu, et son `timeoutMs` est le TEMPS RESTANT calculé par la gateway. Routé vers la même
      // invite : pour l'écran, une attente est une attente.
      if (Array.isArray(payload.questions) && payload.questions.length > 0) {
        handlers.onQuestionRequest?.({
          callId: payload.callId ?? '',
          questions: payload.questions,
          ...(typeof payload.timeoutMs === 'number' && payload.timeoutMs > 0
            ? { timeoutMs: payload.timeoutMs }
            : {}),
        });
      }
    } else if (event === 'question_resolved') {
      // F-164 / SF-164-06 : `defaults` (additif) n'est retenu que s'il est une liste de chaînes non vide.
      const defaults = Array.isArray(payload.defaults)
        ? payload.defaults.filter((line): line is string => typeof line === 'string' && line.trim() !== '')
        : [];
      handlers.onQuestionResolved?.({
        callId: payload.callId ?? '',
        status: typeof payload.status === 'string' ? payload.status : 'answered',
        ...(defaults.length > 0 ? { defaults } : {}),
      });
    } else if (event === 'progress') {
      // Consommation cumulée du tour (F-39 / SF-39-15). Additif : un backend antérieur ne l'émet
      // pas, et un appelant qui ne s'y abonne pas l'ignore.
      handlers.onProgress?.(payload.tokens ?? 0);
    } else if (event === 'compaction') {
      // F-162 / SF-162-03 : la compaction devient visible. `running` vrai = barre ; faux = finie, avec
      // le nombre de tours résumés pour le marqueur « Conversation compactée · N tours résumés ».
      handlers.onCompaction?.({
        running: payload.running === true,
        summarizedTurns:
          typeof payload.summarizedTurns === 'number' ? payload.summarizedTurns : 0,
      });
    } else if (event === 'recall') {
      // F-162 / SF-162-03 : recall a retrouvé un détail — le repère du tour part à l'écran.
      handlers.onRecalled?.({ repere: typeof payload.repere === 'string' ? payload.repere : '' });
    } else if (event === 'plan') {
      // Plan de travail du tour (F-39 / SF-39-13) : la liste complète, qui remplace la précédente.
      handlers.onPlan?.(payload.steps ?? []);
    } else if (event === 'card') {
      // Un BLOC RICHE posé dans le fil (F-89 / SF-89-02). Il arrive déjà validé : chaque ligne
      // porte sa source, la certitude est un mot, la fenêtre lue est dite. L'écran ne filtre rien.
      // Un bloc sans carte est ignoré plutôt que rendu vide — mieux vaut rien qu'un cadre creux.
      if (payload.card) {
        handlers.onCard?.({ toolUseId: payload.toolUseId ?? '', card: payload.card });
      }
    } else if (event === 'page') {
      // Une PAGE publiée (F-109 / SF-109-03) : le bloc « Page publiée ». Sans page, rien — pas de bloc creux.
      if (payload.page?.pageId) {
        handlers.onPage?.({ toolUseId: payload.toolUseId ?? '', page: payload.page });
      }
    } else if (event === 'proof') {
      // LES CAPTURES DE PREUVE (F-212 / SF-212-03). Sans image, rien — pas de bloc creux.
      if (Array.isArray(payload.proof?.captures) && payload.proof.captures.length > 0) {
        handlers.onProof?.({ toolUseId: payload.toolUseId ?? '', proof: payload.proof });
      }
    } else if (event === 'gallery') {
      // UNE GALERIE D'IMAGES (F-278 / SF-278-01). Sans image, rien — pas de bloc creux.
      if (Array.isArray(payload.gallery?.items) && payload.gallery.items.length > 0) {
        handlers.onGallery?.({ toolUseId: payload.toolUseId ?? '', gallery: payload.gallery });
      }
    } else if (event === 'video') {
      // UNE VIDÉO PUBLIÉE (F-213 / SF-213-01). Sans identifiant, rien — pas de bloc creux.
      if (payload.video?.videoId) {
        handlers.onVideo?.({ toolUseId: payload.toolUseId ?? '', video: payload.video });
      }
    } else if (event === 'audio') {
      // DES SONS PUBLIÉS (F-213 / SF-213-01). Sans piste, rien — pas de bloc creux.
      if (Array.isArray(payload.audio?.tracks) && payload.audio.tracks.length > 0) {
        handlers.onAudio?.({ toolUseId: payload.toolUseId ?? '', audio: payload.audio });
      }
    } else if (event === 'proposal') {
      // LA PROPOSITION DE GOUVERNANCE (F-177 / SF-177-02). Sans identifiant, rien — pas de carte creuse.
      if (payload.proposal?.proposalId) {
        handlers.onProposal?.({ toolUseId: payload.toolUseId ?? '', proposal: payload.proposal });
      }
    } else if (event === 'besoin') {
      // LA CARTE « ENREGISTRER CE BESOIN ? » (F-205 / SF-205-02). Sans identifiant, rien — pas de carte creuse.
      if (payload.besoin?.requestId) {
        handlers.onAppRequest?.({ toolUseId: payload.toolUseId ?? '', besoin: payload.besoin });
      }
    } else if (event === 'handoff') {
      // Le BLOC DE PASSATION (F-179 / SF-179-02). Sans sujet, rien — pas de carte creuse.
      if (payload.handoff?.workspaceId) {
        handlers.onHandoff?.({ toolUseId: payload.toolUseId ?? '', handoff: payload.handoff });
      }
    } else if (event === 'attente') {
      // Une CARTE D'ATTENTE (F-175 / SF-175-05). Sans attente, rien — pas de carte creuse.
      if (payload.attente?.actionId) {
        handlers.onAttente?.({ toolUseId: payload.toolUseId ?? '', attente: payload.attente });
      }
    } else if (event === 'email') {
      // Un COURRIEL mis en file (F-110 / SF-110-02) : le bloc « Courriel envoyé ». Sans reçu, rien.
      if (payload.email?.emailId) {
        handlers.onEmail?.({ toolUseId: payload.toolUseId ?? '', email: payload.email });
      }
    } else if (event === 'done') {
      handlers.onDone({
        reply: payload.reply ?? '',
        actions: payload.actions ?? [],
        messageId: payload.messageId ?? '',
        // Champs additifs (F-39 / SF-39-15) : laissés `undefined` par un backend antérieur, pour
        // que l'écran n'affiche aucun coût plutôt qu'un « 0 token » qui passerait pour une mesure.
        inputTokens: payload.inputTokens,
        outputTokens: payload.outputTokens,
        activeSeconds: payload.activeSeconds,
        budgetReached: payload.budgetReached === true,
        // F-84 / SF-84-06 : un tour de suite part dans le même flux — ce `done` n'est pas la fin.
        followUp: payload.followUp === true,
        // F-133 / SF-133-10 : le montant du tour. Ce relais recopie l'événement CHAMP PAR CHAMP —
        // tout champ oublié ici est jeté en silence, si près du but que la passerelle l'aura
        // calculé, formaté et envoyé pour rien.
        costEur: payload.costEur,
        // F-121 / SF-121-10 : le modèle a soumis un plan à approbation ce tour.
        planSubmitted: payload.planSubmitted === true,
        // F-192 / SF-192-02 : les suites proposées par l'agent — recopiées, sinon jetées en silence.
        ...(Array.isArray(payload.nextSteps) ? { nextSteps: payload.nextSteps } : {}),
        // F-196 / SF-196-02 : l'avancement du chantier — recopié lui aussi, sinon jeté en silence.
        ...(payload.nextStepsChantier ? { nextStepsChantier: payload.nextStepsChantier } : {}),
        // F-304 / SF-304-03 : le contrôle des faits — recopié lui aussi, sinon jeté en silence.
        ...(payload.factCheck ? { factCheck: payload.factCheck } : {}),
      });
    } else if (event === 'steered') {
      // F-84 / SF-84-06 : l'envoi est devenu une précision du tour qui tournait déjà.
      handlers.onSteered?.({
        steerId: payload.steerId ?? '',
        turnId: payload.turnId ?? null,
        startedAt: typeof payload.startedAt === 'number' ? payload.startedAt : 0,
      });
    } else if (event === 'steer_queued') {
      if (payload.steerId) {
        handlers.onSteerQueued?.({ steerId: payload.steerId, text: payload.text ?? '' });
      }
    } else if (event === 'steer_applied') {
      if (payload.steerId) {
        handlers.onSteerApplied?.({
          steerId: payload.steerId,
          step: typeof payload.step === 'number' ? payload.step : 0,
        });
      }
    } else if (event === 'steer_followup') {
      if (payload.steerId) {
        handlers.onSteerFollowUp?.({ steerId: payload.steerId });
      }
    } else if (event === 'steers_dropped') {
      handlers.onSteersDropped?.({
        steerIds: Array.isArray(payload.steerIds) ? payload.steerIds : [],
      });
    } else if (event === 'attached') {
      // L'écran s'est rebranché sur un tour en cours (F-84 / SF-84-02) : ce qui suit est le rejeu.
      handlers.onAttached?.({
        turnId: payload.turnId ?? null,
        cursor: typeof payload.cursor === 'number' ? payload.cursor : 0,
        startedAt: typeof payload.startedAt === 'number' ? payload.startedAt : 0,
      });
    } else if (event === 'idle') {
      // Rien ne tourne : l'état d'avant F-84, dit explicitement plutôt que deviné.
      handlers.onIdle?.();
    } else if (event === 'truncated') {
      handlers.onTruncated?.(
        typeof payload.droppedThrough === 'number' ? payload.droppedThrough : 0,
      );
    } else if (event === 'journey') {
      // F-208 / SF-208-02 : un outil du parcours vient d'être appliqué — le terminal qui tourne relit son
      // parcours (tableau des chantiers, bande, barre) sans attendre la fin du tour.
      this.journeys.markChanged();
    } else if (event === 'runner_offline') {
      // F-97 / SF-97-02 : le poste du projet vient de refuser un appel. Écrit dans l'état PARTAGÉ,
      // pas seulement dans ce flux : la Forge, l'en-tête du projet et une tuile suivent sans
      // attendre leur sondage. L'instant est celui de la gateway, comparé à un battement lui aussi
      // en heure serveur — un refus rejoué ne rend pas hors ligne un poste revenu.
      if (typeof payload.hostId === 'string' && payload.hostId) {
        this.presence.markOffline(payload.hostId,
          typeof payload.at === 'number' ? payload.at : Date.now());
      }
    } else if (event === 'error') {
      handlers.onError(payload.error ?? 'provider_error',
        typeof payload.reason === 'string' ? payload.reason : undefined);
    }
  }

  /**
   * Envoie un message en mode **Exécution** (Phase 2, SF-28-11) : consomme le flux SSE de
   * `POST /api/workspaces/{id}/agent/stream` via `fetch` + `ReadableStream`, sur le même modèle que
   * {@link streamChat}. L'agent Managed d'Anthropic exécute la tâche (bash, tests, build) dans un
   * sandbox hébergé ; on relaie le commentaire (`onAgent`), chaque étape d'outil (`onAction`), la
   * **sortie** de chaque commande (`onActionResult`, F-30), les changements d'état (`onStatus`), puis `onDone` (réponse finale + fichiers modifiés). Toute erreur
   * (HTTP ou `event:error`) appelle `onError`. Ne lève jamais : les échecs passent par `onError`.
   */
  async streamAgent(id: string, message: string, handlers: AtelierAgentStreamHandlers): Promise<void> {
    try {
      const token = this.auth.token();
      const response = await fetch(`/api/workspaces/${id}/agent/stream`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Accept: 'text/event-stream',
          ...(token ? { Authorization: `Bearer ${token}` } : {}),
        },
        body: JSON.stringify({ message }),
      });
      if (!response.ok || !response.body) {
        handlers.onError('request_failed');
        return;
      }
      const reader = response.body.getReader();
      const decoder = new TextDecoder();
      let buffer = '';
      for (;;) {
        const { value, done } = await reader.read();
        if (done) {
          break;
        }
        buffer += decoder.decode(value, { stream: true });
        let sep: number;
        while ((sep = buffer.indexOf('\n\n')) >= 0) {
          this.dispatchAgentSseEvent(buffer.slice(0, sep), handlers);
          buffer = buffer.slice(sep + 2);
        }
      }
    } catch {
      handlers.onError('request_failed');
    }
  }

  /** Parse un événement SSE du mode Exécution (`event:` + `data:`) et route vers le bon callback. */
  private dispatchAgentSseEvent(raw: string, handlers: AtelierAgentStreamHandlers): void {
    let event = 'message';
    let data = '';
    for (const line of raw.split('\n')) {
      if (line.startsWith('event:')) {
        event = line.slice('event:'.length).trim();
      } else if (line.startsWith('data:')) {
        data += line.slice('data:'.length).trim();
      }
    }
    if (!data) {
      return;
    }
    let payload: Partial<AtelierAgentStreamAction> & {
      text?: string;
      state?: string;
      reply?: string;
      changedFiles?: string[];
      error?: string | boolean;
      toolUseId?: string | null;
      threadId?: string | null;
      output?: string;
      inputTokens?: number;
      outputTokens?: number;
      activeSeconds?: number;
      interrupted?: boolean;
      budgetReached?: boolean;
      diffs?: AtelierFileDiff[];
      decision?: string;
      /** Délai d'expiration d'une demande d'autorisation, en ms (F-47 / SF-47-02). */
      timeoutMs?: number;
      tokens?: number;
    };
    try {
      payload = JSON.parse(data);
    } catch {
      return;
    }
    if (event === 'agent') {
      handlers.onAgent(payload.text ?? '');
    } else if (event === 'action') {
      handlers.onAction({
        tool: payload.tool ?? '',
        detail: payload.detail,
        toolUseId: payload.toolUseId ?? null,
        // Champ additif (F-35 SF-35-02) : absent d'un backend antérieur ⇒ run séquentiel.
        threadId: payload.threadId ?? null,
      });
    } else if (event === 'action_result') {
      // Sortie de la commande (F-30) : c'est elle qui fait le rendu terminal.
      handlers.onActionResult({
        tool: payload.tool ?? '',
        toolUseId: payload.toolUseId ?? null,
        output: payload.output ?? '',
        error: payload.error === true,
        threadId: payload.threadId ?? null,
      });
    } else if (event === 'progress') {
      // Consommation du tour en cours (F-30 / SF-30-13). Additif : un backend antérieur ne l'émet
      // pas, et un appelant qui ne s'y abonne pas ne voit aucune différence.
      handlers.onProgress?.(payload.tokens ?? 0);
    } else if (event === 'status') {
      handlers.onStatus(payload.state ?? '');
    } else if (event === 'done') {
      handlers.onDone({
        reply: payload.reply ?? '',
        changedFiles: payload.changedFiles ?? [],
        inputTokens: payload.inputTokens ?? 0,
        outputTokens: payload.outputTokens ?? 0,
        activeSeconds: payload.activeSeconds ?? 0,
        // Champ additif (F-32 SF-32-01) : absent d'un backend antérieur ⇒ tour non interrompu.
        interrupted: payload.interrupted === true,
        // Idem pour le plafond de dépense du run (F-36 SF-36-01) : sans ce relais, la mention
        // n'apparaissait qu'après rechargement de la page, relue du tour persisté.
        budgetReached: payload.budgetReached === true,
        // Modifications du tour (F-37 SF-37-01) : liste vide quand le backend ne les envoie pas.
        diffs: payload.diffs ?? [],
      });
    } else if (event === 'confirm_request') {
      // L'agent attend une autorisation (F-33) : la session est en pause tant que rien n'est décidé.
      handlers.onConfirmRequest?.({
        toolUseId: payload.toolUseId ?? '',
        tool: payload.tool ?? '',
        detail: payload.detail ?? '',
        // Délai relayé par la gateway (F-47 / SF-47-02). La clé n'est posée que si elle vaut
        // quelque chose : tout ce qui n'est pas un nombre strictement positif est traité comme
        // absent — mieux vaut aucun compte à rebours qu'un compte à rebours faux.
        ...(typeof payload.timeoutMs === 'number' && payload.timeoutMs > 0
          ? { timeoutMs: payload.timeoutMs }
          : {}),
      });
    } else if (event === 'confirm_resolved') {
      handlers.onConfirmResolved?.({
        toolUseId: payload.toolUseId ?? '',
        decision: payload.decision === 'deny' || payload.decision === 'timeout'
          ? payload.decision
          : 'allow',
      });
    } else if (event === 'error') {
      handlers.onError(typeof payload.error === 'string' ? payload.error : 'provider_error');
    }
  }

  /**
   * Termine la session sandbox du workspace (F-30 SF-30-06) : le message suivant repartira d'un
   * environnement neuf. Les fichiers du projet ne sont pas touchés.
   */
  resetAgentSession(id: string): Observable<void> {
    return this.http.delete<void>(`/api/workspaces/${id}/agent/session`);
  }

  /**
   * Demande l'**interruption** du run en cours (F-32 SF-32-02). L'arrêt est asynchrone : la session
   * s'arrête à une frontière sûre côté fournisseur, et c'est le flux SSE en cours qui se clôt par son
   * `done` — cet appel dit seulement que la demande est partie.
   */
  interruptAgentSession(id: string): Observable<void> {
    return this.http.post<void>(`/api/workspaces/${id}/agent/interrupt`, null);
  }

  /**
   * Dépose une **précision** pour le tour en cours (F-39 / SF-39-19).
   *
   * <p>Ce n'est pas une interruption : rien ne s'arrête. L'agent la lira au début de son itération
   * suivante et en tiendra compte pour la suite.</p>
   *
   * <p>F-84 / SF-84-06 : rend l'identifiant de la précision, celui que portent les événements du
   * tour. `409 no_live_turn` : le tour vient de finir — l'écran l'envoie alors comme un message.</p>
   */
  steerChat(id: string, message: string, chantier: number | null = null,
      continuation = false, teamsCollectionId: string | null = null): Observable<AtelierSteerAccepted> {
    // F-282 / SF-282-04 : `continuation` ne voyage que si l'utilisateur a marqué la précision « suite ».
    // F-285 / SF-285-02 : `teamsCollectionId` ne voyage que si la précision porte une collecte Teams validée.
    return this.http.post<AtelierSteerAccepted>(`/api/workspaces/${id}/chat/steer${laneQuery(chantier)}`, {
      message,
      ...(continuation ? { continuation: true } : {}),
      ...(teamsCollectionId ? { teamsCollectionId } : {}),
    });
  }

  /**
   * Répond à une demande d'autorisation du mode **Assistant** (F-38 / SF-38-08) : autorise la
   * commande sur la machine connectée, ou la refuse avec un motif que le modèle recevra. Sans
   * réponse dans le délai imparti, le backend refuse — le silence ne vaut pas autorisation.
   */
  confirmChatToolUse(id: string, decision: AtelierConfirmDecision,
      chantier: number | null = null): Observable<void> {
    return this.http.post<void>(`/api/workspaces/${id}/chat/confirm${laneQuery(chantier)}`, decision);
  }

  /**
   * Répond à une **question structurée** posée par le tour en cours (F-164 / SF-164-02) : poste le
   * lot de réponses (choix cochés et/ou texte libre) sur l'endpoint **isolé** existant (SF-164-01),
   * qui reprend le tour. Chemin isolé (`requireTerminalAccess` + `requireOwned` côté backend) : on ne
   * le contourne jamais. Le silence ne vaut pas réponse — sans envoi, la question finit par expirer.
   */
  answerQuestion(id: string, body: AtelierAnswerRequest): Observable<void> {
    return this.http.post<void>(`/api/workspaces/${id}/chat/answer`, body);
  }

  /**
   * **Coupe-circuit** d'un **poste** (F-38 / SF-38-08, porté à la machine par F-48 / SF-48-01) :
   * révoque tous ses jetons runner, coupe la liaison en cours, et ramène **tous les projets** de
   * cette machine à la cible `SANDBOX`.
   *
   * <p>On ne coupe pas un dossier, on coupe une machine : ne ramener qu'un projet au bac à sable
   * laisserait les autres pointer vers un runner mort. Idempotent — couper une liaison déjà coupée
   * n'est pas une erreur.</p>
   */
  killHost(hostId: string): Observable<RunnerKillResult> {
    return this.http.post<RunnerKillResult>(`/api/runner-hosts/${hostId}/kill`, null);
  }

  /** Journal d'activité du runner (F-38 / SF-38-08), du plus récent au plus ancien. */
  getRunnerAudit(id: string, limit?: number): Observable<RunnerAuditEntry[]> {
    return this.http.get<RunnerAuditEntry[]>(`/api/workspaces/${id}/runner/audit`,
      limit ? { params: { limit } } : {});
  }

  /**
   * Interrompt le tour du mode **Assistant** en cours (F-38 / SF-38-07). En cible `RUNNER`, la
   * commande lancée sur la machine de l'utilisateur est tuée et la boucle s'arrête à la frontière
   * sûre suivante. Idempotent : interrompre alors que rien ne tourne renvoie 204.
   */
  interruptChat(id: string, chantier: number | null = null): Observable<void> {
    return this.http.post<void>(`/api/workspaces/${id}/chat/interrupt${laneQuery(chantier)}`, null);
  }

  /**
   * Active ou désactive la **demande d'autorisation avant exécution** pour ce projet (F-33 / SF-33-01).
   * La politique est fixée à l'ouverture de la sandbox : `appliesToCurrentSession` dit si le réglage
   * vaut déjà pour celle en cours, ou seulement pour la prochaine.
   */
  setAskBeforeBash(id: string, enabled: boolean): Observable<AtelierConfirmationState> {
    return this.http.put<AtelierConfirmationState>(
      `/api/workspaces/${id}/agent/confirmation`, { enabled });
  }

  /**
   * Répond à une demande d'autorisation (F-33 / SF-33-02) : autorise la commande, ou la refuse avec
   * un motif que l'agent recevra. Sans réponse dans le délai imparti, le backend refuse — le silence
   * ne vaut pas autorisation.
   */
  confirmToolUse(id: string, decision: AtelierConfirmDecision): Observable<void> {
    return this.http.post<void>(`/api/workspaces/${id}/agent/confirm`, decision);
  }

  /**
   * Renomme le projet (F-28 SF-28-16). Le nom est une étiquette : ni les fichiers, ni la session
   * sandbox, ni l'historique ne bougent.
   */
  renameWorkspace(id: string, name: string): Observable<WorkspaceDetail> {
    return this.http.post<WorkspaceDetail>(`/api/workspaces/${id}/rename`, { name });
  }

  /**
   * **Supprime le projet** (F-28, exposé à l'écran par F-69 / SF-69-02).
   *
   * <p><b>Côté gateway, et uniquement là</b> : la conversation, son historique, les réglages, le
   * journal d'exécution et les fichiers importés dans la gateway. <b>Le dossier sur la machine de
   * l'utilisateur n'est jamais touché</b> — la gateway n'émet aucune commande vers le runner sur ce
   * chemin. C'est une limite de périmètre tranchée par le PO, et le dialogue de confirmation
   * l'écrit avant de demander quoi que ce soit.</p>
   */
  deleteWorkspace(id: string): Observable<void> {
    return this.http.delete<void>(`/api/workspaces/${id}`);
  }

  /** Historique de conversation du workspace. */
  getHistory(id: string, chantier: number | null = null): Observable<AtelierMessage[]> {
    return this.http.get<AtelierMessage[]>(`/api/workspaces/${id}/chat${laneQuery(chantier)}`);
  }

  /**
   * État de reprise du fil (F-39 / SF-39-04). Appelé à l'ouverture d'un projet : il ne sert qu'à
   * savoir s'il faut, exceptionnellement, proposer un choix — la reprise, elle, est silencieuse.
   */
  getResume(id: string): Observable<AtelierResume> {
    return this.http.get<AtelierResume>(`/api/workspaces/${id}/chat/resume`);
  }

  /**
   * Nouveau départ (F-39 / SF-39-04) : les tours passés cessent d'être rejoués. **Rien n'est
   * supprimé** — la conversation reste affichée, seule la mémoire de l'agent repart de zéro.
   */
  restartThread(id: string): Observable<AtelierResume> {
    return this.http.post<AtelierResume>(`/api/workspaces/${id}/chat/restart`, null);
  }

  /**
   * **Compacter maintenant** (F-162 / SF-162-04) : la compaction **douce** à la demande. Elle résume
   * les vieux tours pour alléger le contexte vif **en gardant le résumé** — à la différence du
   * « Nouveau départ » ({@link restartThread}), qui efface le résumé et replie tout l'historique.
   * Renvoie le nombre de tours résumés (`0` quand il n'y avait rien à compacter).
   */
  compactThread(id: string): Observable<AtelierCompactResult> {
    return this.http.post<AtelierCompactResult>(`/api/workspaces/${id}/chat/compact`, null);
  }

  /**
   * Bascule la **cible d'exécution** du projet (F-38 / SF-38-05) : `SANDBOX` (sandbox hébergé) ou
   * `RUNNER` (la machine de l'utilisateur, via le runner local). Renvoie le détail à jour — c'est
   * lui qui fait foi, jamais la valeur demandée : la cible pilote où s'écrivent réellement les
   * fichiers, l'afficher de façon optimiste serait dangereux.
   */
  setExecutionTarget(id: string, target: WorkspaceExecutionTarget): Observable<WorkspaceDetail> {
    const body: ExecutionTargetRequest = { executionTarget: target };
    return this.http.put<WorkspaceDetail>(`/api/workspaces/${id}/execution-target`, body);
  }

  /**
   * Moteur qui anime le terminal de ce projet (F-39 / SF-39-07). L'écran le **lit** : depuis le
   * lot 4, plus aucune règle de moteur ne vit côté Angular — elle avait déjà été inversée une fois
   * entre F-31 et F-38 sans qu'aucun test ne puisse le dire.
   */
  getEngine(id: string): Observable<AtelierEngineStatus> {
    return this.http.get<AtelierEngineStatus>(`/api/workspaces/${id}/engine`);
  }

  /**
   * État runner du projet (F-38 / SF-38-02). Volontairement **relevé à la demande** : aucun canal
   * poussé n'est ouvert pour cette information, et le backend lui-même la calcule avec une tolérance
   * de 90 s sur le dernier heartbeat — un temps réel affiché serait un mensonge.
   */
  getRunnerStatus(id: string): Observable<RunnerStatus> {
    return this.http.get<RunnerStatus>(`/api/workspaces/${id}/runner/status`);
  }

  /**
   * État runner d'un **poste** (F-48 / SF-48-01), relevé par le parcours de mise en service quand
   * il part de la **machine** et non d'un projet (F-72 / SF-72-02).
   *
   * <p>C'est le même relevé, à la même tolérance de 90 s, mais posé sur la bonne ressource : quand
   * on vient de connecter un poste, <b>aucun projet n'existe encore</b> — et c'est normal. Demander
   * l'état d'un projet qui n'existe pas n'aurait pas de réponse.</p>
   */
  getHostRunnerStatus(hostId: string): Observable<RunnerStatus> {
    return this.http.get<RunnerStatus>(`/api/runner-hosts/${hostId}/status`);
  }

  /**
   * Génère le **code d'appairage à usage unique** d'un **poste** (F-38 / SF-38-01, porté à la
   * machine par F-48 / SF-48-01).
   *
   * <p><b>Un seul par machine</b> : c'est tout l'objet de F-48. Ouvrir un projet de plus sous la
   * racine du poste ne demande ni code, ni runner, ni connexion supplémentaires. Le code n'apparaît
   * que dans cette réponse : il n'est ni stocké ni ré-obtenable, et une régénération en produit un
   * nouveau.</p>
   */
  createHostPairingCode(hostId: string): Observable<RunnerPairingCode> {
    return this.http.post<RunnerPairingCode>(`/api/runner-hosts/${hostId}/pairing-code`, null);
  }

  /** Postes de l'utilisateur (F-48 / SF-48-01), avec leur état de connexion. */
  listRunnerHosts(): Observable<RunnerHost[]> {
    return this.http.get<RunnerHost[]>('/api/runner-hosts');
  }

  /**
   * **Vue d'ensemble** des postes (F-49 / SF-49-01) : en un seul appel, chaque machine, son état,
   * les projets rangés dessous et ce qui tourne sur chacun.
   *
   * <p>C'est une **lecture**, rejouée à intervalle par l'écran des postes — jamais un canal. Des
   * flux vivants simultanés multiplieraient les tours facturés pour un bénéfice que l'état couvre
   * déjà (arbitrage n° 3 du cadrage du 2026-09-10).</p>
   *
   * <p>L'appel ne porte **aucun identifiant** : la gateway part du JWT, et l'écran ne peut donc pas
   * demander la machine d'un autre compte.</p>
   */
  runnerHostsOverview(space?: ClientSpace): Observable<RunnerHostOverview[]> {
    // F-106 / SF-106-01 : sans espace, la Forge (défaut de la gateway) — la Forge n'envoie rien.
    if (space === undefined || space === 'FORGE') {
      return this.http.get<RunnerHostOverview[]>('/api/runner-hosts/overview');
    }
    return this.http.get<RunnerHostOverview[]>('/api/runner-hosts/overview', { params: { space } });
  }

  /**
   * Déclare l'**état de mission** d'un poste (F-60 / SF-60-01) : en cours, en attente, clôturé.
   *
   * <p>Rend le poste **à jour** — c'est lui qui fait foi, jamais la valeur demandée. L'écran ne
   * change donc pas d'état de façon optimiste : clôturer *range* une carte hors de la vue
   * principale, et la faire disparaître avant de savoir si l'ordre a abouti la ferait réapparaître
   * à la relecture suivante.</p>
   *
   * <p><b>Ce geste ne coupe rien</b> côté gateway : ni jeton, ni liaison, ni rattachement de
   * projet, ni journal. Couper une machine reste le coupe-circuit, et il est ailleurs.</p>
   */
  setHostMissionStatus(hostId: string, status: HostMissionStatus): Observable<RunnerHost> {
    return this.http.put<RunnerHost>(`/api/runner-hosts/${hostId}/mission`,
      { missionStatus: status } satisfies HostMissionRequest);
  }

  /** Crée un poste au nom libre (F-48 / SF-48-01). */
  createRunnerHost(name: string, space?: ClientSpace): Observable<RunnerHost> {
    // F-106 / SF-106-01 : « connecter un client depuis la Vigie » le fait naître dans la Vigie seule.
    const body: RunnerHostRequest = space === undefined ? { name } : { name, space };
    return this.http.post<RunnerHost>('/api/runner-hosts', body);
  }

  /**
   * **Supprime un poste** (F-69 / SF-69-02) : son appairage, ses jetons et sa ligne.
   *
   * <p><b>Refusé par la gateway (409) tant qu'il porte des projets</b> — pas de cascade, décision du
   * PO. L'écran dit le même refus avant le clic pour ne pas faire cliquer sur un bouton qui va
   * refuser, mais c'est le serveur qui fait foi : un projet créé dans un autre onglet et l'écran a
   * tort.</p>
   *
   * <p>La <b>machine</b>, elle, n'est pas touchée : ni ses fichiers, ni le runner installé dessus.
   * Elle cesse simplement d'être connue de la gateway.</p>
   */
  deleteRunnerHost(hostId: string): Observable<void> {
    return this.http.delete<void>(`/api/runner-hosts/${hostId}`);
  }

  /**
   * **Sous-dossiers d'un poste** (F-71 / SF-71-02) : ce qu'on **clique** pour désigner le dossier
   * d'un projet, au lieu de le taper.
   *
   * <p>La lecture se fait **sur la machine**, par le runner. Elle échoue donc en **409** quand
   * aucun runner n'est connecté — un état, pas une panne, et l'écran doit le **dire** plutôt que
   * d'afficher une liste vide qui ferait croire à une racine sans sous-dossier.</p>
   *
   * @param path chemin relatif sous la racine ; absent = la racine elle-même
   */
  runnerHostFolders(hostId: string, path?: string): Observable<HostFoldersResponse> {
    const params = path ? new HttpParams().set('path', path) : undefined;
    return this.http.get<HostFoldersResponse>(`/api/runner-hosts/${hostId}/folders`, { params })
      .pipe(tap({
        // F-97 / SF-97-02 : ce refus-là porte son poste — il met le poste à jour dans tout l'écran.
        error: (err: unknown) => {
          if (isRunnerBrowseUnavailable(err)) {
            this.presence.markOffline(hostId);
          }
        },
      }));
  }

  /**
   * **Ouvre un projet sur un dossier du poste** (F-72 / SF-72-01) — le second des deux gestes.
   *
   * <p>Un seul appel crée le projet <b>et</b> le rattache, et <b>aucun nom n'est demandé</b> : le
   * projet prend celui de son dossier, celui du poste pour la racine. Le nom a déjà été donné une
   * fois, à la connexion du poste.</p>
   *
   * <p>Le doublon est <b>refusé</b> par la gateway (409 `host_project_exists`) : ouvrir deux fois
   * le même dossier a déjà produit deux entités du même nom.</p>
   *
   * @param path chemin relatif sous la racine ; chaîne vide = la racine du poste
   */
  openHostProject(hostId: string, path: string): Observable<WorkspaceDetail> {
    return this.http.post<WorkspaceDetail>(`/api/runner-hosts/${hostId}/projects`, { path });
  }

  /**
   * **Le terminal du poste** (F-74 / SF-74-01) : celui qui existe, ou celui qu'on crée.
   *
   * <p>Ce qu'il débloque : le premier jour d'une mission, la racine est **vide** — pas de projet,
   * donc pas de terminal, donc aucun moyen de cloner un dépôt depuis le produit. Et au-delà, `git`,
   * un VPN, `terraform`, l'installation d'un outil n'appartiennent à aucun projet.</p>
   *
   * <p>**Idempotent** : la gateway répond `200` dans les deux cas et l'écran n'a pas à distinguer
   * « créé » de « retrouvé » — il demande le terminal de ce poste, il le reçoit, il l'ouvre.</p>
   */
  openHostTerminal(hostId: string): Observable<WorkspaceDetail> {
    return this.http.post<WorkspaceDetail>(`/api/runner-hosts/${hostId}/terminal`, null);
  }

  /**
   * **Le terminal Teams d'un poste** (F-89 / SF-89-01) : celui qui existe, ou celui qu'on crée.
   *
   * <p>C'est le point d'entrée du volet Teams, et il n'y en a pas d'autre : Teams n'est pas un
   * écran à boutons, c'est un terminal où l'on parle. **Idempotent**, comme celui du poste.</p>
   *
   * <p>Répond `403` sans l'option Teams — mais l'écran ne devrait jamais provoquer ce refus : il lit
   * le droit d'abord ({@link #teamsAccess}) et n'affiche le geste que s'il existe.</p>
   */
  openTeamsTerminal(hostId: string): Observable<WorkspaceDetail> {
    return this.http.post<WorkspaceDetail>(`/api/runner-hosts/${hostId}/teams-terminal`, null);
  }

  /**
   * **Le droit Teams du compte** (F-89 / SF-89-01). Répond `200` dans tous les cas : ne pas avoir
   * l'option est un **état**, pas une erreur.
   *
   * <p>C'est ce qui permet de décider si la carte d'un poste porte le geste « Terminal Teams ». Un
   * bouton qui mène à un 403 ne serait pas une porte, ce serait un piège.</p>
   */
  teamsAccess(): Observable<TeamsAccess> {
    return this.http.get<TeamsAccess>('/api/teams/access');
  }

  /**
   * **L'adresse d'une image de moment** (F-89 / SF-89-02) — jamais construite ailleurs, pour qu'un
   * changement de route ne laisse pas un gabarit en arrière.
   */
  momentImageUrl(workspaceId: string, imageId: string): string {
    return `/api/workspaces/${workspaceId}/teams/moments/${encodeURIComponent(imageId)}`;
  }

  /**
   * **Rattache** un projet à un poste (F-48 / SF-48-01) : la machine qui l'exécute, et son chemin
   * relatif sous la racine de cette machine. `hostId` à `null` détache le projet.
   *
   * <p>C'est le geste qui remplace l'appairage par dossier — un poste appairé une fois accueille
   * autant de projets qu'il porte de sous-dossiers.</p>
   */
  attachWorkspaceToHost(id: string, hostId: string | null,
    projectPath?: string): Observable<WorkspaceDetail> {
    return this.http.put<WorkspaceDetail>(`/api/workspaces/${id}/host`,
      { hostId, projectPath } satisfies AttachHostRequest);
  }

  /**
   * Télécharge le binaire du runner (F-38 / SF-38-03). Endpoint **public** : le jar est un client,
   * il ne porte aucun secret. Un **404** n'est pas une panne mais un état de déploiement normal —
   * `app.runner.jar-path` est vide par défaut, le jar n'étant pas empaqueté dans l'image ; l'appelant
   * doit alors proposer la commande de construction plutôt qu'une erreur technique.
   */
  downloadRunnerJar(): Observable<Blob> {
    return this.http.get('/api/runner/download', { responseType: 'blob' });
  }

  /**
   * Télécharge le **paquet autonome Windows** (F-44 / SF-44-02) : le runner accompagné de sa propre
   * JVM, pour les postes où aucun Java 21 n'est installable. Endpoint public comme le jar.
   */
  downloadRunnerWindowsPackage(): Observable<Blob> {
    return this.http.get('/api/runner/download/windows', { responseType: 'blob' });
  }

  /**
   * Télécharge le **paquet autonome macOS** (F-44 / SF-44-03), pour l'architecture demandée. Même
   * nature que le paquet Windows : le runner et sa propre JVM, pour un poste Mac d'entreprise sans
   * droits administrateur ni JDK.
   *
   * <p>Côté API, ce sont bien **deux routes** distinctes (D1) ; l'argument n'est que la plomberie
   * qui choisit laquelle appeler.</p>
   */
  downloadRunnerMacosPackage(arch: 'aarch64' | 'x64'): Observable<Blob> {
    return this.http.get(`/api/runner/download/macos-${arch}`, { responseType: 'blob' });
  }

  /**
   * Formats de runner réellement disponibles sur cette gateway (F-44 / SF-44-02, étendu par
   * SF-44-03). L'écran les lit pour **masquer** un format absent plutôt que d'offrir un lien qui
   * répondrait 404 — une gateway déployée avant F-44 n'empaquette aucun paquet, une gateway
   * déployée entre SF-44-02 et SF-44-03 n'a que celui de Windows.
   */
  runnerDownloadFormats(): Observable<RunnerDownloadFormats> {
    return this.http.get<RunnerDownloadFormats>('/api/runner/download/formats');
  }

  /**
   * Relais `px` servis par **cette** gateway (F-59 / SF-59-01), et version amont servie.
   *
   * <p>Lu par l'assistant proxy pour proposer **notre domaine d'abord** — le seul dont on soit sûr
   * qu'il est autorisé chez le client — et masquer le lien quand la gateway ne sert rien, plutôt
   * que d'en offrir un mort (même règle qu'en F-44).</p>
   */
  proxyRelayFormats(): Observable<ProxyRelayFormats> {
    return this.http.get<ProxyRelayFormats>(PROXY_RELAY_FORMATS_PATH);
  }

  /**
   * Télécharge le relais `px` pour une plateforme donnée. Endpoint **public** : c'est un binaire
   * tiers, sans jeton ni secret — et celui qui en a besoin est justement celui dont le poste ne sort
   * pas.
   */
  downloadProxyRelay(platform: ProxyRelayPlatform): Observable<Blob> {
    return this.http.get(proxyRelayDownloadPath(platform), { responseType: 'blob' });
  }
}

/**
 * Le 409 « le runner de ce poste n'est pas joignable » de la navigation dans les dossiers
 * (F-38 / SF-38-17), reconnu à son code — jamais à son message.
 */
function isRunnerBrowseUnavailable(err: unknown): boolean {
  if (!(err instanceof HttpErrorResponse) || err.status !== 409) {
    return false;
  }
  const body = err.error as { error?: unknown } | null;
  return body?.error === 'runner_browse_unavailable';
}
