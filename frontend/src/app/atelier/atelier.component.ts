import { HttpErrorResponse, HttpEventType } from '@angular/common/http';
import { Observable, Subscription, catchError, forkJoin, map, of } from 'rxjs';
import {
  ApplicationRef,
  Component,
  HostListener,
  NgZone,
  OnDestroy,
  OnInit,
  ViewChild,
  computed,
  effect,
  inject,
  signal,
  untracked,
} from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { SubjectArchiveService, frenchDay } from '../core/services/subject-archive.service';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog, MatDialogRef } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatListModule } from '@angular/material/list';
import { MatMenuModule } from '@angular/material/menu';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSnackBar } from '@angular/material/snack-bar';
import {
  TeamsCard,
  TeamsUiaCollectResult,
  TeamsUiaScope,
  TeamsUiaService,
  TeamsUnreadList,
} from '../core/services/teams-uia.service';
import { normalizeFactChecks } from '../shared/message-fact-check';
import { cardOf } from '../shared/teams-uia/teams-view';
import { TeamsCaptureRef } from '../shared/teams-uia/teams-preview.component';
import { MatTooltipModule } from '@angular/material/tooltip';

import {
  ForgeBreadcrumbComponent,
  ForgeCrumb,
} from '../shared/forge-breadcrumb/forge-breadcrumb.component';
import {
  FORGE_ACCESS_CODE_FRAGMENT,
  isForgeAccessDenied,
  openForgeAccessSnackBar,
} from '../shared/forge-access';
import { httpErrorMessage, humanFileSize, MAX_UPLOAD_BYTES, oversizeMessage } from '../shared/http-error.util';
import { HostBadgeComponent } from '../shared/host-badge/host-badge.component';
import { MissionBadgeComponent } from '../shared/mission-badge/mission-badge.component';
import { HostMissionStatus, normalizeMissionStatus } from '../shared/mission-status';
import { AtelierFilesComponent } from './files/atelier-files.component';
import {
  ATELIER_GUIDE_FIRST_COMMAND,
  AtelierGuideComponent,
} from './guide/atelier-guide.component';
import { WorkstationNoticeComponent } from './notice/workstation-notice.component';
import { TeamsLink, TeamsLinkService } from './teams/teams-link.service';
import { AtelierTerminalComponent } from './terminal/atelier-terminal.component';
import { TerminalLanePaneComponent } from './terminal/terminal-lane-pane.component';
import { toThreadItem } from './thread-item';

export { toThreadItem } from './thread-item';
import { JourneyService } from '../core/services/journey.service';
import { AtelierLane } from '../core/services/atelier.service';
import { AutonomyService } from '../core/services/autonomy.service';
import { AutonomyMode } from '../core/models/autonomy.models';
import { OpenChantier } from '../core/models/journey.models';
import { laneLabelOf, laneStateOf } from './lane-tabs';
import {
  NO_PANES, PaneLayout, PaneSide, arrivalLayout, closeSide, otherSide, place, placeBeside, prune, readLayout, sideOf,
  writeLayout,
} from './pane-layout';
import { TerminalPaneMapComponent } from './terminal/terminal-pane-map.component';
import { ParallelLaunchRequest } from './terminal/atelier-terminal.component';
import {
  ParallelLaunchDecision,
  ParallelLaunchDialogComponent,
  ParallelLaunchDialogData,
} from './parallel/parallel-launch-dialog.component';
import { parallelChoice } from './parallel/parallel-launch';
import {
  blockLabel as blockLabelOf,
  formatElapsed,
  hiddenLineCount,
  visibleOutput,
} from './terminal/terminal-block';
import { toDiffViews } from './terminal/terminal-diff';
import {
  MentionedFile,
  buildContextBlock,
  mentionedPaths,
} from './terminal/file-mentions';
import {
  ConfirmDialogComponent,
  ConfirmDialogData,
} from '../chat/confirm-dialog/confirm-dialog.component';
import {
  TextPromptDialogComponent,
  TextPromptDialogData,
} from './files/text-prompt-dialog.component';
import {
  DeleteProjectDialogComponent,
  DeleteProjectDialogData,
} from './delete-project-dialog/delete-project-dialog.component';
import {
  LibraryPickerDialogComponent,
  PickedLibraryDocument,
} from '../chat/library-picker/library-picker-dialog.component';
import { ApiKeyService } from '../core/services/api-key.service';
import { AtelierService, TURN_STREAM_PROBE_MS } from '../core/services/atelier.service';
import { RecentSubjectsService } from '../core/services/recent-subjects.service';
import { JarvisThreadService } from '../core/services/jarvis-thread.service';
import { AtelierGuideService } from '../core/services/atelier-guide.service';
import { HostPresenceService } from '../core/services/host-presence.service';
import { LiveTerminalService } from '../core/services/live-terminal.service';
import { TabAlertService } from '../core/services/tab-alert.service';
import { NotificationSoundService } from '../core/services/notification-sound.service';
import { ProviderMode } from '../core/models/api-key.models';
import { GitPushDialogComponent, PickedGitPush } from './git/git-push-dialog.component';
import { GitRepoDialogComponent, PickedGitRepository } from './git/git-repo-dialog.component';
import {
  AtelierAction,
  AtelierAgentStreamAction,
  AtelierAgentStreamActionResult,
  AtelierConfirmRequest,
  AtelierConfirmResolved,
  AtelierQuestionRequest,
  AtelierQuestionResolved,
  AtelierAnswerRequest,
  AtelierEngine,
  AtelierEngineStatus,
  AtelierRunnerRecommendation,
  AtelierTerminalBlock,
  AtelierSubjectHandoff,
  AtelierRole,
  AtelierStreamAction,
  AtelierStreamDone,
  AtelierAgentStreamHandlers,
  AtelierStreamHandlers,
  AtelierSteerQueued,
  AtelierTurnFollower,
  AtelierBilanReport,
  AtelierTurnMode,
  AtelierPlanStep,
  AtelierCompactionEvent,
  AtelierFluxMarker,
  AtelierRecallEvent,
  DepositedFileRef,
  GitPullRequestResult,
  GitPushResult,
  HostProjectSummary,
  RunnerStatus,
  TerminalDepositNotice,
  WorkspaceDetail,
  WorkspaceExecutionTarget,
  WorkspaceSummary,
} from '../core/models/atelier.models';
import { RunnerHostOverview } from '../core/models/atelier.models';
import { TerminalFilService } from '../core/services/terminal-fil.service';
import { SubjectSwitcherDialogComponent, SubjectSwitcherData } from './switcher/subject-switcher-dialog.component';
import { shortcutTargets, subjectSignals } from './switcher/subject-switcher';
import {
  RunnerAuditDialogComponent,
  RunnerAuditDialogData,
} from './runner/runner-audit-dialog.component';
// La confirmation du coupe-circuit est PARTAGÉE avec la carte du poste (F-82 / SF-82-05) : un seul
// composant, une seule formulation — deux copies divergeraient à la première retouche.
import {
  KillHostDialogComponent,
  KillHostDialogData,
} from '../shared/kill-host-dialog/kill-host-dialog.component';
import { killHostSuccessMessage } from '../shared/kill-host-dialog/kill-host-messages';
import { chatStepsToBlocks } from './terminal/chat-steps';
import {
  emptyCounters, insertAtCaret, MediaCounters, mediaKindOf, nextMarker, resolvedMarker,
} from './terminal/media-markers';
import { cardBlock, withCards } from './terminal/teams-block';
import { emailBlock } from './terminal/terminal-email';
import { pageBlock } from './terminal/page-block';
import { attenteBlock } from './terminal/attente-card.component';
import { handoffBlock } from './terminal/handoff-card.component';
import { proposalBlock } from './terminal/proposal-card.component';
import { besoinBlock } from './terminal/besoin-card.component';
import { proofBlock } from './terminal/proof-captures.component';
import { galleryBlock } from './terminal/gallery-block.component';
import { audioBlock, videoBlock } from './terminal/video-block';
import {
  compactionMarkerBlock,
  compactionMarkerLabel,
  recallMarkerBlock,
} from './terminal/flux-markers';
import { derivePreview } from './terminal/terminal-preview';
import { SessionBilanPanelComponent } from './terminal/session-bilan-panel.component';
import { RADAR_DRAFT_STATE, radarDraftFrom } from '../shared/radar-draft';
import { TerminalDraftBridge } from '../shared/videos/terminal-draft-bridge';
import { draftWithMessage } from '../shared/videos/video-review';
import { QuickAction, QuickActionsService } from '../core/services/quick-actions.service';
import { SubjectChoiceDialogComponent } from './subject-choice/subject-choice-dialog.component';
import {
  SubjectChoiceView,
  readLastChoice,
  selectionToSend,
  writeLastChoice,
} from './subject-choice/subject-choice';
import { guardHandlers } from './displayed-subject';
import { currentClientRefOf } from './current-client-ref';
import { CurrentClientService } from '../core/services/current-client.service';

// Les types et constantes du fil vivent dans `atelier.types` (F-30 SF-30-07) : la vue terminal les
// consomme aussi, et les garder ici créerait une dépendance circulaire. Réexportés pour compatibilité.
import {
  AtelierExecStreamingItem,
  AtelierPendingConfirmation,
  AtelierPendingQuestion,
  AtelierSteerState,
  AtelierStreamingItem,
  AtelierThreadItem,
  AtelierTurnCost,
  WORKSPACE_TEXT_ACCEPT,
  WORKSPACE_TEXT_EXTENSIONS,
} from './atelier.types';
export type {
  AtelierThreadItem,
  AtelierStreamingItem,
  AtelierExecStreamingItem,
  AtelierTurnCost,
} from './atelier.types';
export { WORKSPACE_TEXT_EXTENSIONS, WORKSPACE_TEXT_ACCEPT } from './atelier.types';

/**
 * Période de relevé du statut runner (F-38 / SF-38-06), en millisecondes.
 *
 * <p>15 s : le backend tolère déjà 90 s de silence avant de déclarer un runner absent
 * (`app.runner.heartbeat.stale-after`). Sonder plus vite n'apporterait rien de plus juste, et
 * ouvrir un canal poussé pour cette seule information coûterait plus qu'il ne rapporte.</p>
 */
export const RUNNER_STATUS_POLL_MS = 15_000;

/**
 * Période de relevé de la **liaison Teams** (F-87 / SF-87-03), en millisecondes.
 *
 * <p>Quatre fois plus lent que le statut runner, et pour une raison précise : chaque relevé fait
 * jouer la <b>sonde</b> sur la machine, laquelle demande un geste à la fenêtre Teams de
 * l'utilisateur. Le geste remet la vue où elle était, mais il reste un geste : on ne le répète pas
 * toutes les quinze secondes pour une information qui bouge rarement.</p>
 */
export const TEAMS_LINK_POLL_MS = 60_000;

/**
 * F-285 / SF-285-02 — la carte Teams ajoutée au message en préparation : l'aperçu retenu, les marqueurs de ses
 * captures (posés après le bloc, texte F-283) et les puces de ces captures.
 */
/** F-285 / SF-285-02 — l'identifiant de la collecte Teams à joindre à l'envoi, seulement s'il y en a une. */
function teamsArg(teams: TeamsCard | null): [string] | [] {
  return teams?.id ? [teams.id] : [];
}

interface TeamsAttachment {
  workspaceId: string;
  result: TeamsUiaCollectResult;
  markers: string[];
  noticeIds: string[];
}

/**
 * Écran « Atelier » (F-28, Claude Code Lite). L'utilisateur téléverse un projet `.zip` et discute
 * avec Claude qui lit/édite les fichiers du workspace. Flux unique de conversation (façon Claude
 * Code) + panneau « Fichiers » repliable pour prévisualiser/éditer un fichier.
 *
 * <p>Consomme l'API F-28 via {@link AtelierService} ; ne communique jamais directement avec un
 * fournisseur IA. Isolation `user_id` garantie côté backend.</p>
 */
/**
 * F-89 / SF-89-11 — les deux précisions posées par les boutons du bloc d'échec de lecture Teams.
 * Elles doivent correspondre MOT POUR MOT aux constantes de la gateway
 * ({@code TeamsReadFailure.RETRY_PRECISION} / {@code FALLBACK_PRECISION}) : c'est le repli qui est
 * reconnu côté serveur pour lever la garde et marquer la réponse.
 */
const RETRY_TEAMS_READ_PRECISION = 'Réessaie la lecture Teams.';
const SEARCH_PROJECT_INSTEAD_PRECISION = 'Autorisé à répondre via le projet à la place.';

/**
 * Les refus de la **porte du runner** (F-161 / SF-161-01, étendue par SF-161-04). Ils se
 * distinguent d'une panne : rien n'a été dépensé, et l'utilisateur peut passer outre. Ce sont les
 * seuls codes auxquels l'écran propose « Demander quand même ».
 *
 * `runner_unresponsive` est le refus de la **sonde** (SF-161-04) : le poste donne signe de vie et
 * déclare ce qu'il faut, mais n'exécute plus rien. Il se passe outre comme les deux autres —
 * l'utilisateur seul sait si sa question touche vraiment la machine.
 */
const RUNNER_DOOR_CODES = ['runner_offline', 'runner_missing_capability', 'runner_unresponsive'];

/** Un même message renvoyé vers le même sujet dans ce délai est un doublon (F-222 / SF-222-03). */
const DUPLICATE_SEND_WINDOW_MS = 3000;

@Component({
  selector: 'app-atelier',
  imports: [
    MatListModule,
    MatButtonModule,
    MatIconModule,
    MatMenuModule,
    MatProgressSpinnerModule,
    MatTooltipModule,
    RouterLink,
    AtelierTerminalComponent,
    TerminalLanePaneComponent,
    TerminalPaneMapComponent,
    AtelierFilesComponent,
    AtelierGuideComponent,
    WorkstationNoticeComponent,
    ForgeBreadcrumbComponent,
    HostBadgeComponent,
    MissionBadgeComponent,
    SessionBilanPanelComponent,
  ],
  templateUrl: './atelier.component.html',
  styleUrl: './atelier.component.scss',
})
export class AtelierComponent implements OnInit, OnDestroy {

  /**
   * Fil d'Ariane de l'écran des projets (F-68 / SF-68-01) : « Forge › Projets ».
   *
   * <p>Cet écran n'est plus la porte d'entrée de la Forge — c'est la vue des missions qui l'est —
   * mais il reste l'endroit où l'on crée un projet et où l'on ouvre un dépôt. Le fil le situe
   * plutôt que de le laisser flotter sans ancêtre.</p>
   */
  readonly projectsCrumbs: ForgeCrumb[] = [{ label: 'Projets', link: ['/atelier'] }];

  private readonly atelier = inject(AtelierService);
  /** F-245 / SF-245-01 — le fil Jarvis du compte, créé à la première ouverture de l’Atelier. */
  private readonly jarvisThreads = inject(JarvisThreadService);
  /** Relevé de la liaison Teams (F-87 / SF-87-03) — un service à part, pour un volet à part. */
  private readonly teamsLinkService = inject(TeamsLinkService);
  private readonly apiKeyService = inject(ApiKeyService);
  private readonly router = inject(Router);
  private readonly subjectArchive = inject(SubjectArchiveService);
  private readonly route = inject(ActivatedRoute);
  /** Le client courant de toute l'application (F-199 / SF-199-01), que le terminal ouvert impose. */
  private readonly currentClient = inject(CurrentClientService);
  private readonly snackBar = inject(MatSnackBar);
  private readonly teamsUia = inject(TeamsUiaService);
  private readonly quickActionsApi = inject(QuickActionsService);
  /** F-214 / SF-214-02 : la galerie (autre onglet) propose les retours d'une vidéo à la saisie de ce terminal. */
  private readonly draftBridge = inject(TerminalDraftBridge);
  private stopDraftBridge: (() => void) | null = null;
  /** F-294 / SF-294-01 : les sujets récents du compte et le brouillon de chaque sujet. */
  private readonly recentSubjects = inject(RecentSubjectsService);
  /**
   * F-294 / SF-294-01 : le brouillon appartient au sujet affiché — rangé à chaque frappe, il survit à la bascule, au
   * départ de l'écran et au rechargement de l'onglet.
   */
  // ------------------------------------------------------------ F-294 / SF-294-02 : le sélecteur de sujets

  /** La bande « fil des tâches » relit déjà le poste toutes les 5 s : le sélecteur lit sa dernière lecture. */
  private readonly filTurns = inject(TerminalFilService);
  /** La vue d'ensemble des postes, lue à l'ouverture du sélecteur (autres postes, dernière activité). */
  private readonly switchOverview = signal<RunnerHostOverview[] | null>(null);
  /** Tourne / à vous / dernière activité, par sujet. */
  readonly switchSignals = computed(() =>
    subjectSignals(this.switchOverview(), this.filTurns.latest?.()?.turns ?? null));
  /** Sujets du poste (hors sujet affiché) qui attendent une autorisation ou une réponse : le chiffre du bouton. */
  readonly switchWaiting = computed(() => {
    const current = this.activeWorkspaceId();
    return new Set((this.filTurns.latest?.()?.turns ?? [])
      .filter((t) => t.state === 'waiting' && t.workspaceId !== current)
      .map((t) => t.workspaceId)).size;
  });
  private switcherRef: MatDialogRef<SubjectSwitcherDialogComponent, string> | null = null;

  /**
   * Ouvre le sélecteur (bouton de l'en-tête ou Ctrl/⌘+K). Le sujet choisi s'ouvre par l'adresse — même chemin que le
   * fil des tâches et le bouton « précédent » : l'écran est réutilisé (pas de rechargement), le tour du sujet quitté
   * continue côté serveur (F-198), son brouillon l'attend (SF-294-01).
   */
  openSubjectSwitcher(): void {
    if (this.switcherRef || !this.activeWorkspaceId()) {
      return;
    }
    this.atelier.runnerHostsOverview().subscribe({
      next: (hosts) => this.switchOverview.set(hosts),
      error: () => undefined,
    });
    const data: SubjectSwitcherData = {
      workspaces: this.workspaces(),
      currentId: this.activeWorkspaceId(),
      currentHostId: this.activeHostId(),
      recents: this.recentSubjects.recents(this.workspaces()),
      signals: this.switchSignals,
    };
    const full = this.narrowScreen();
    const ref = this.dialog.open<SubjectSwitcherDialogComponent, SubjectSwitcherData, string>(
      SubjectSwitcherDialogComponent, {
        data,
        width: full ? '100vw' : '640px',
        maxWidth: full ? '100vw' : 'calc(100vw - 32px)',
        height: full ? '100%' : undefined,
        position: full ? undefined : { top: '12vh' },
        panelClass: 'cg-subject-switcher',
        ariaLabel: 'Changer de sujet',
        autoFocus: false,
        restoreFocus: true,
      });
    this.switcherRef = ref;
    ref.afterClosed().subscribe((id) => {
      this.switcherRef = null;
      if (id) {
        this.switchToSubject(id);
      }
    });
  }

  /** Ouvre un autre sujet par l'adresse (aucune nouvelle route, gardes inchangées). */
  switchToSubject(id: string): void {
    if (!id || id === this.activeWorkspaceId()) {
      return;
    }
    void this.router.navigate(['/atelier', id]);
  }

  /** Ctrl/⌘+K ouvre le sélecteur ; Alt+1…3 ouvrent les trois sujets récents. Seulement quand un sujet est affiché. */
  @HostListener('document:keydown', ['$event'])
  onSwitchKeydown(event: KeyboardEvent): void {
    if (!this.activeWorkspaceId() || event.defaultPrevented || event.repeat) {
      return;
    }
    if ((event.ctrlKey || event.metaKey) && !event.altKey && !event.shiftKey && event.key?.toLowerCase() === 'k') {
      event.preventDefault();
      this.openSubjectSwitcher();
      return;
    }
    if (event.altKey && !event.ctrlKey && !event.metaKey && /^Digit[1-3]$/.test(event.code ?? '') && !this.switcherRef) {
      const targets = shortcutTargets(this.recentSubjects.entries(), this.workspaces(), this.activeWorkspaceId());
      const id = targets[Number(event.code.slice(5)) - 1];
      if (id) {
        event.preventDefault();
        this.switchToSubject(id);
      }
    }
  }

  private readonly draftKeeper = effect(() => {
    const id = this.activeWorkspaceId();
    const text = this.draft();
    untracked(() => this.recentSubjects.saveDraft(id, text));
  });
  private readonly zone = inject(NgZone);
  private readonly appRef = inject(ApplicationRef);
  private readonly dialog = inject(MatDialog);
  /** Signal in-tab (F-153 / SF-153-01) : titre d'onglet + favicon quand l'onglet est caché. */
  private readonly tabAlert = inject(TabAlertService);
  /** F-217 / SF-217-03 — le carillon : il sonne même terminal regardé, là où le Web Push se tait. */
  private readonly sound = inject(NotificationSoundService);

  /**
   * Registre des terminaux vivants (F-70 / SF-70-01). Un terminal ouvert prend une place et la
   * tient ; quatre au maximum, et le cinquième est refusé — explicitement, jamais en dormant.
   */
  private readonly liveTerminals = inject(LiveTerminalService);
  /**
   * État des postes partagé par tout l'écran (F-97 / SF-97-02) : le relevé du projet y est écrit, et
   * un refus reçu n'importe où — ce terminal, un aperçu, une tuile — y prend effet sur-le-champ.
   */
  private readonly presence = inject(HostPresenceService);

  /** Ce terminal vit : c'est ce qui allume la pastille et le mot « connecté » dans la barre. */
  readonly terminalLive = this.liveTerminals.live;

  /** Le plafond a refusé cette place : l'envoi est fermé, et le bandeau dit pourquoi. */
  readonly terminalLimitReached = this.liveTerminals.limitReached;

  /** Les terminaux vivants, nommés — le bandeau de refus doit dire lequel fermer. */
  readonly liveTerminalList = computed(() => this.liveTerminals.registry()?.terminals ?? []);

  /**
   * **Ce terminal dit ce qu'il fait** (F-76 / SF-76-02).
   *
   * <p>Un effet, et non un appel recopié à chaque événement du flux : l'aperçu est une
   * <b>conséquence</b> de l'état affiché — la demande d'autorisation en attente, le tour en cours,
   * les blocs visibles — et non un troisième état à tenir à jour. Ce qui est à l'écran et ce qui
   * est relevé ne peuvent donc pas diverger.</p>
   *
   * <p>C'est le service qui décide <b>quand</b> l'envoyer : immédiatement si l'activité change,
   * apaisé si seules les lignes défilent. Rien n'est envoyé tant qu'aucune place n'est tenue — il
   * n'y a pas de fiche à décorer.</p>
   */
  private readonly livePreviewSync = effect(() => {
    if (!this.activeWorkspaceId()) {
      return;
    }
    const pending = this.pendingConfirmation();
    const streaming = this.execStreaming();
    const blocks = streaming?.blocks ?? this.lastTerminalBlocks();
    this.liveTerminals.report(derivePreview({
      // La commande soumise à décision passe AVANT tout le reste : une demande d'autorisation
      // arrive pendant qu'un tour est « en cours », et répondre « ça travaille » à ce moment-là
      // est exactement ce qui a coûté douze heures le 2026-09-08 (F-47).
      awaitingCommand: pending ? (pending.detail || pending.tool) : null,
      running: streaming !== null || this.submitting(),
      blocks,
    }));
  });

  /** Les blocs du dernier tour terminé : ce qu'on voit encore à l'écran quand rien ne tourne. */
  private lastTerminalBlocks() {
    const messages = this.messages();
    for (let index = messages.length - 1; index >= 0; index--) {
      const terminal = messages[index].terminal;
      if (terminal && terminal.length > 0) {
        return terminal;
      }
    }
    return [];
  }

  /**
   * Le terminal ouvert **prend** une place, et la rend en le refermant (F-70 / SF-70-01).
   *
   * <p>Un effet plutôt qu'un appel recopié dans chaque ouverture : un projet s'ouvre depuis la
   * liste, depuis l'URL, depuis la vue des postes et juste après une création. Quatre chemins, une
   * seule vérité — l'identifiant du projet actif.</p>
   */
  private readonly liveTerminalSync = effect(() => {
    const id = this.activeWorkspaceId();
    if (id) {
      this.liveTerminals.start(id);
    } else {
      this.liveTerminals.stop();
    }
  });

  /**
   * Guide d'accueil (F-53 / SF-53-01) : il mène au premier succès réel — créer un projet, connecter
   * son poste, voir une commande aboutir. Le service ne fait que retenir l'avancement ; ce sont les
   * faits observés ici qui cochent les étapes.
   */
  readonly guide = inject(AtelierGuideService);

  /**
   * Vue terminal montée (F-47 / SF-47-01) : c'est elle qui sait où se trouve l'invite d'autorisation
   * dans son flux, et donc elle seule qui peut l'y ramener. Absente tant qu'aucun projet n'est
   * ouvert — le rappel ne suppose jamais qu'elle existe.
   */
  @ViewChild(AtelierTerminalComponent) private terminalView?: AtelierTerminalComponent;

  // ------------------------------------------------------------------ F-221 / F-246 : les volets

  private readonly journeyApi = inject(JourneyService);

  /**
   * **Le fil de l'écran** (F-221 / SF-221-03) : le chantier du volet de gauche d'un sujet guidé, `null` sinon (fil
   * commun). L'historique, l'envoi, le rebranchement, la précision, l'interruption et l'autorisation portent ce fil —
   * ce que l'écran montre est exactement ce que le modèle relit. Toujours égal à `paneLayout().left`.
   */
  readonly chatLane = signal<number | null>(null);

  /**
   * **Quel chantier est dans quel volet** (F-246 / SF-246-01). La disposition appartient à l'écran : le focus du
   * serveur ne la déplace plus ; seuls les gestes de l'utilisateur la changent (carte des volets, [Fermer ce volet],
   * chantier ouvert ou lancé à côté, « Basculer » dans un volet). Gardée par sujet sur l'appareil.
   */
  readonly paneLayout = signal<PaneLayout>(NO_PANES);

  /** Le fil du sujet est épinglé dans le volet de gauche par l'utilisateur (F-274 / SF-274-03). */
  readonly commonPinned = signal(false);

  /** Les chantiers en course autonome (en-tête « en autonome » du volet). */
  private readonly autonomousLanes = signal<number[]>([]);

  /** Le volet de droite du split, ou `null` hors split. */
  readonly splitPane = computed<{ chantier: number; autonomous: boolean } | null>(() => {
    const right = this.paneLayout().right;
    return right === null ? null : { chantier: right, autonomous: this.autonomousLanes().includes(right) };
  });

  /** Les chantiers ouverts du sujet, lus par le terminal (F-226 / SF-226-02 : titres et états des onglets). */
  readonly paneChantiers = signal<OpenChantier[]>([]);

  /** La carte des volets se montre dès que le sujet a deux chantiers ouverts, ou qu'un split est ouvert. */
  readonly paneMapShown = computed(() => this.paneChantiers().length >= 2 || this.splitPane() !== null);

  /** « Chantier 2 · Logs » — l'onglet ou l'en-tête d'un volet (F-226 / SF-226-02). */
  laneLabel(number: number | null): string {
    return laneLabelOf(number, this.paneChantiers());
  }

  /** L'état écrit d'un volet : « tourne », « à vous », ou rien. */
  laneState(number: number | null, autonomous = false): string | null {
    return laneStateOf(number, this.paneChantiers(), this.activeLanes(), autonomous);
  }

  /** Les chantiers dont le fil tourne (tour vivant ou course autonome) — F-226 : on ne les suggère pas. */
  readonly activeLanes = signal<number[]>([]);

  /** Sur téléphone, un volet à la fois : celui qui est montré. */
  readonly shownPane = signal<'left' | 'right'>('left');

  /** Écran étroit (< 820 px) : pas de split, des onglets (même seuil que le terminal). */
  readonly narrowScreen = signal(
    typeof window !== 'undefined' && typeof window.matchMedia === 'function'
      ? window.matchMedia('(max-width: 819px)').matches : false);

  /** Le volet de droite monté (F-246 : y envoyer la reprise d'un chantier qu'on vient d'ouvrir). */
  @ViewChild(TerminalLanePaneComponent) private rightPaneView?: TerminalLanePaneComponent;

  private readonly autonomyApi = inject(AutonomyService);

  /**
   * **« Lancer le chantier N en parallèle ? »** (F-221 / SF-221-04) — demandé par le tableau des chantiers
   * ou une suite, depuis un volet. L'overlay lit le préflight, propose le mode (avancer jusqu'au blocage
   * d'abord) ; valider fait partir le chantier dans l'AUTRE volet que celui d'où on l'a demandé (F-246), SANS
   * phrase dans le chat ; [Afficher ici] le met dans ce volet.
   */
  onParallelLaunch(request: ParallelLaunchRequest, from: PaneSide = 'left'): void {
    const id = this.activeWorkspaceId();
    if (!id) {
      return;
    }
    this.autonomyApi.board(id).pipe(catchError(() => of(null))).subscribe((board) => {
      if (!this.isDisplayed(id)) {
        return;
      }
      const entry = board?.chantiers.find((c) => c.number === request.number) ?? null;
      const choice = parallelChoice(entry, request.mode);
      const data: ParallelLaunchDialogData = {
        number: request.number, title: entry?.title ?? null, choice, offerSwitch: request.source === 'suite',
      };
      this.dialog.open<ParallelLaunchDialogComponent, ParallelLaunchDialogData, ParallelLaunchDecision>(
        ParallelLaunchDialogComponent, { data, autoFocus: 'dialog' }).afterClosed().subscribe((decision) => {
        if (!this.isDisplayed(id)) {
          return;
        }
        if (decision === 'launch' && choice.mode) {
          this.launchInParallel(id, request.number, choice.mode, from);
        } else if (decision === 'switch') {
          this.onShowChantier(request.number, from);
        }
      });
    });
  }

  /**
   * Fait partir le chantier dans l'autre volet (F-246) ; un refus ouvre quand même son volet. Dans les deux cas les
   * fils actifs sont relus (F-226 / SF-226-03) ; un refus `409` masque en plus la suggestion de ce chantier.
   */
  private launchInParallel(id: string, number: number, mode: AutonomyMode, from: PaneSide): void {
    this.autonomyApi.launch(id, number, mode, true).subscribe({
      next: () => {
        if (this.isDisplayed(id)) {
          // La course vient de partir : l'en-tête dit « en autonome » sans attendre la relecture des fils.
          this.autonomousLanes.update((lanes) => (lanes.includes(number) ? lanes : [...lanes, number]));
          this.showBeside(number, from);
          this.refreshActiveLanes(id);
        }
      },
      error: (err: HttpErrorResponse) => {
        if (!this.isDisplayed(id)) {
          return;
        }
        const body = err.error as { code?: string; message?: string } | null;
        if (err.status === 409) {
          this.terminalView?.dismissSuggestion(number);
        }
        const where = sideOf(this.paneLayout(), number) ?? otherSide(from);
        this.notifyError(body?.code === 'autonomy_subject_busy'
          ? `Le chantier ${number} tourne déjà : il s'affiche ${where === 'left' ? 'à gauche' : 'à droite'}.`
          : body?.message ?? `Le chantier ${number} n'a pas pu partir.`);
        this.showBeside(number, from);
        this.refreshActiveLanes(id);
      },
    });
  }

  /**
   * **Relit les fils actifs** (F-226 / SF-226-03) — à chaque fin de tour, après un lancement ou une reprise en
   * main : la suggestion ne propose jamais un chantier déjà en course. Lecture seule : les volets ne bougent pas.
   */
  refreshActiveLanes(id: string | null = this.activeWorkspaceId()): void {
    if (!id) {
      return;
    }
    this.atelier.getLanes(id).subscribe({
      next: ({ lanes }) => {
        if (this.isDisplayed(id)) {
          this.noteLanes(lanes ?? []);
        }
      },
      error: () => undefined,
    });
  }

  private noteLanes(lanes: AtelierLane[]): void {
    this.activeLanes.set(activeLaneNumbers(lanes));
    this.autonomousLanes.set(lanes.filter((l) => l.chantier !== null && l.autonomy).map((l) => l.chantier as number));
  }

  /** Titre du volet de gauche en split : « Gauche — Chantier 9 · titre ». */
  leftPaneTitle(): string {
    return `Gauche — ${this.laneLabel(this.chatLane())}`;
  }

  /** Titre du volet de droite : « Droite — Chantier 10 · titre ». */
  rightPaneTitle(number: number): string {
    return `Droite — ${this.laneLabel(number)}`;
  }

  /**
   * Le plus grand numéro de chantier vu sur le sujet affiché (F-295 / SF-295-04), ou `null` avant la première lecture
   * du focus : distingue l'ARRIVÉE sur le sujet d'un chantier OUVERT pendant la session.
   */
  private seenChantierMax: number | null = null;

  /**
   * Le chantier au focus du terminal NON épinglé. À l'**arrivée** sur le sujet : la disposition gardée sur l'appareil
   * revient si ses chantiers sont encore ouverts ; sinon le focus ne vient à gauche que si un tour tourne dans son fil
   * (F-295 : un chantier ouvert ne capte plus les messages d'office — la gauche montre le fil du sujet) et, si un autre
   * chantier tourne, le plus ancien à droite (F-221). **Pendant la session**, seul un chantier qui vient d'être
   * ouvert (numéro jamais vu) vient à gauche : l'utilisateur vient de le demander. Une fois le volet de gauche épinglé,
   * le focus du serveur ne déplace plus rien (F-246).
   */
  onFocusChantierChange(focus: number | null): void {
    const id = this.activeWorkspaceId();
    if (!id || focus === null) {
      return;
    }
    const known = [this.seenChantierMax ?? 0, ...this.paneChantiers().map((c) => c.number)];
    const arrival = this.seenChantierMax === null;
    const newlyOpened = !arrival && focus > Math.max(...known);
    this.seenChantierMax = Math.max(focus, ...known);
    if (this.paneLayout().left !== null || this.commonPinned()) {
      return;
    }
    if (newlyOpened) {
      this.applyLayout({ left: focus, right: this.paneLayout().right === focus ? null : this.paneLayout().right });
      return;
    }
    if (!arrival) {
      return;
    }
    const open = this.paneChantiers().length > 0 ? this.paneChantiers().map((c) => c.number) : null;
    const saved = readLayout(id);
    if (saved !== null) {
      this.applyLayout(arrivalLayout(saved, focus, [], open));
    }
    this.atelier.getLanes(id).subscribe({
      next: ({ lanes }) => {
        if (!this.isDisplayed(id)) {
          return;
        }
        this.noteLanes(lanes ?? []);
        const layout = this.paneLayout();
        if (saved === null && layout.left === null && layout.right === null && !this.commonPinned()) {
          this.applyLayout(arrivalLayout(null, focus, lanes ?? [], open));
        }
      },
      error: () => undefined,
    });
  }

  /**
   * Les chantiers ouverts, relus par un volet : un chantier clos quitte son volet, les autres ne bougent pas
   * (F-246). Un sujet revenu en Libre (plus aucun chantier) referme les volets.
   */
  onPaneChantiers(chantiers: OpenChantier[]): void {
    this.paneChantiers.set(chantiers);
    const layout = this.paneLayout();
    if (layout.left === null && layout.right === null) {
      return;
    }
    const focus = chantiers.find((c) => c.focus)?.number ?? null;
    this.applyLayout(prune(layout, chantiers.map((c) => c.number), focus));
  }

  /** La carte des volets : « mettre ce chantier à gauche / à droite ». */
  /**
   * **Le fil du sujet d'un clic** (F-274 / SF-274-03) : le volet de gauche montre le fil hors de tout chantier — il
   * relit tout le sujet ; le volet de droite ne bouge pas. Épinglé jusqu'à ce qu'un chantier revienne à gauche : le
   * focus du serveur ne l'en chasse pas.
   */
  onCommonShown(): void {
    const layout = this.paneLayout();
    this.commonPinned.set(true);
    this.applyLayout({ left: null, right: layout.right }, true);
  }

  onPanePlaced(event: { number: number; side: PaneSide }): void {
    this.applyLayout(place(this.paneLayout(), event.number, event.side), true);
  }

  /** « Basculer sur le chantier N » / « Mettre au focus » dans un volet : le chantier vient dans CE volet. */
  onShowChantier(number: number, from: PaneSide): void {
    this.applyLayout(place(this.paneLayout(), number, from), true);
  }

  /**
   * Un chantier vient d'être ouvert depuis un volet (« Ouvrir le chantier ») : il arrive dans l'AUTRE volet, et la
   * reprise (« ✓ Nouveau chantier ouvert — investigation lancée. ») part dans SON fil — jamais dans celui d'où on
   * l'a ouvert.
   */
  onChantierOpened(event: { number: number; message: string | null }, from: PaneSide): void {
    const id = this.activeWorkspaceId();
    if (!id) {
      return;
    }
    const before = this.paneLayout();
    this.showBeside(event.number, from);
    const side = sideOf(this.paneLayout(), event.number);
    if (!event.message || side === null) {
      return;
    }
    if (side === 'left') {
      const draft = this.draft();
      this.dispatchMessage(id, event.message);
      this.draft.set(draft);
      return;
    }
    // Le volet de droite vient d'être monté (ou change de chantier) : il reçoit la reprise une fois branché.
    const message = event.message;
    const deliver = () => this.rightPaneView?.sendText(message, event.number);
    if (before.right === event.number && this.rightPaneView) {
      deliver();
    } else {
      setTimeout(deliver, 0);
    }
  }

  /** Met le chantier dans l'autre volet que {@code from}, s'il n'est pas déjà affiché. */
  private showBeside(number: number, from: PaneSide): void {
    this.applyLayout(placeBeside(this.paneLayout(), number, from));
    if (this.narrowScreen()) {
      this.shownPane.set(sideOf(this.paneLayout(), number) ?? this.shownPane());
    }
  }

  /** [Fermer ce volet] à droite : le chantier continue côté serveur ; il se rouvre depuis la carte des volets. */
  closeRightPane(): void {
    this.applyLayout(closeSide(this.paneLayout(), 'right'));
  }

  /**
   * [Fermer ce volet] à gauche : le chantier de droite reste seul à l'écran ; celui de gauche continue côté serveur
   * et se rouvre depuis la carte des volets.
   */
  closeLeftPane(): void {
    this.applyLayout(closeSide(this.paneLayout(), 'left'), true);
  }

  /**
   * **Applique une disposition** (F-246) : la garde pour ce sujet, fait suivre le FIL de l'écran au volet de gauche
   * (fil relu, tour de ce fil rejoint) et, sur un geste de l'utilisateur, met ce chantier au focus côté serveur —
   * pour que les autres écrans (Cap, Jarvis) voient le même chantier principal. Sans effet si rien ne change.
   */
  private applyLayout(next: PaneLayout, userGesture = false): void {
    const id = this.activeWorkspaceId();
    const previous = this.paneLayout();
    if (!id || (previous.left === next.left && previous.right === next.right)) {
      return;
    }
    this.paneLayout.set(next);
    writeLayout(id, next);
    if (next.left !== null) {
      this.commonPinned.set(false); // F-274 : un chantier revenu à gauche désépingle le fil du sujet
    }
    if (next.right === null || (this.shownPane() === 'right' && previous.right !== next.right
        && sideOf(next, previous.right ?? -1) === 'left')) {
      this.shownPane.set('left');
    }
    if (next.left === previous.left) {
      return;
    }
    this.chatLane.set(next.left);
    this.resetTurnState();
    this.messages.set([]);
    this.loadHistory(id);
    this.reloadOnIdleFor = id;
    this.reattachTurn(id);
    // Le terminal de gauche relit SON parcours dès qu'il reçoit son nouveau fil (`laneChantier`).
    if (userGesture && next.left !== null) {
      this.journeyApi.focus(id, next.left).subscribe({ error: () => undefined });
    }
  }

  /** Ferme le split : un autre sujet repart de SA disposition gardée (jamais celle du sujet quitté). */
  private resetSplit(): void {
    this.seenChantierMax = null;
    this.chatLane.set(null);
    this.paneLayout.set(NO_PANES);
    this.commonPinned.set(false);
    this.paneChantiers.set([]);
    this.activeLanes.set([]);
    this.autonomousLanes.set([]);
    this.shownPane.set('left');
  }

  /** Attribut `accept` du sélecteur de fichier PC (texte/code uniquement, SF-28-13). */
  readonly workspaceTextAccept = WORKSPACE_TEXT_ACCEPT;

  /**
   * Accès refusé par le backend (403 `atelier_forbidden`, SF-28-06) : l'utilisateur n'est pas Gold.
   * Déclenche l'affichage du panneau d'upsell au lieu de l'écran Atelier.
   */
  readonly accessDenied = signal(false);

  /** Mode d'exécution effectif (indicateur de tête d'écran) : BYOK « vos tokens » vs Hosted « inclus ». */
  readonly providerMode = signal<ProviderMode>('HOSTED');

  /** Clé masquée (`sk-…last4`) à afficher en mode BYOK, si disponible. */
  readonly maskedKey = signal<string | null>(null);

  readonly workspaces = signal<WorkspaceSummary[]>([]);
  readonly activeWorkspaceId = signal<string | null>(null);
  readonly tree = signal<string[]>([]);
  readonly messages = signal<AtelierThreadItem[]>([]);

  // -------------------------------------------------- F-115 / SF-115-02 : dépôt de fichiers
  readonly depositing = signal(false);
  readonly depositProgress = signal<number | null>(null);
  readonly depositNotices = signal<TerminalDepositNotice[]>([]);
  private depositSub: Subscription | null = null;
  /**
   * F-201 / SF-201-02 — numérotation des marqueurs `[Image #N]` du brouillon en cours : monotone par
   * type, remise à zéro à l'envoi (jamais après un retrait, sinon deux pièces porteraient le même n°).
   */
  private mediaCounters: MediaCounters = emptyCounters();
  /** F-283 / SF-283-03 — État du bouton « Teams » du sujet ouvert (`null` : inconnu). */
  readonly teamsUiaState = signal<string | null>(null);
  readonly teamsUiaBusy = signal(false);
  /** Montré sauf sujet sans poste ou poste non Windows ; les autres refus se disent au clic. */
  readonly teamsUiaShown = computed(() => {
    const state = this.teamsUiaState();
    return !!state && state !== 'NO_HOST' && state !== 'NOT_WINDOWS';
  });
  /** F-285 / SF-285-02 — le poste du sujet (« Lecture de Teams sur … »). */
  readonly teamsHostName = signal<string | null>(null);
  /** F-303 / SF-303-02 — le poste du sujet sait déposer un brouillon dans Teams (bouton « Déposer dans Teams »). */
  readonly teamsDeposit = signal(false);
  /**
   * F-285 / SF-285-02 — L'APERÇU TEAMS du composer : `loading` pendant la lecture, puis ce qui partira. `null` :
   * fermé. Il appartient au sujet ouvert (`workspaceId`).
   */
  readonly teamsPreview = signal<{ workspaceId: string; loading: boolean; result: TeamsUiaCollectResult | null;
    /** F-298 — la portée demandée (`null` : le défaut du clic, depuis la dernière lecture). */
    scope?: TeamsUiaScope | null;
    /** F-299 — « Toutes mes conversations non lues » : la liste lue avant le relevé (annonce, puis « Relever »). */
    unreadList?: TeamsUnreadList | null }
    | null>(null);
  /** F-285 / SF-285-02 — « Tout inclure » en cours. */
  readonly teamsPreviewBusy = signal(false);
  /**
   * F-285 / SF-285-02 — LA CARTE TEAMS AJOUTÉE au message en préparation (puce du composer) : elle partira avec le
   * prochain envoi — bloc + marqueurs des captures (texte F-283), et `teamsCollectionId`.
   */
  readonly teamsAttached = signal<TeamsAttachment | null>(null);
  /** F-285 / SF-285-03 — les cartes du raccourci en attente de validation dans le sujet ouvert. */
  readonly teamsPending = signal<{ workspaceId: string; cards: TeamsUiaCollectResult[] } | null>(null);
  /** F-285 / SF-285-03 — la carte en cours de validation (une à la fois). */
  readonly teamsPendingBusy = signal<string | null>(null);
  readonly teamsPendingCards = computed(() => {
    const pending = this.teamsPending();
    return pending && pending.workspaceId === this.activeWorkspaceId() ? pending.cards : [];
  });
  /** F-285 / SF-285-02 — la puce Teams du composer (vue du terminal). */
  readonly teamsAttachedView = computed(() => {
    const attached = this.teamsAttached();
    return attached ? { title: attached.result.title, count: attached.result.newCount } : null;
  });
  /** Position du curseur au moment du collage / glisser / choix : là où les marqueurs se posent. */
  private mediaCaret: number | null = null;

  /**
   * Reprise du fil (F-39 / SF-39-04, décision D5). Le fil reprend **sans rien demander** : ce signal
   * ne passe à `true` que lorsque la reprise ne va pas de soi — projet inactif depuis plus de deux
   * semaines — et l'écran propose alors un choix explicite plutôt que de décider à la place de
   * l'utilisateur.
   */
  readonly resumeChoice = signal(false);
  /** Date du dernier message du fil, affichée dans la proposition de reprise. */
  readonly resumeLastMessageAt = signal<string | null>(null);
  /** Nombre de tours encore rejoués : à zéro, « repartir à neuf » n'aurait rien à faire. */
  readonly resumeTurns = signal(0);
  /**
   * Messages à replier derrière « Voir l'historique » (F-117 / SF-117-06) : ceux d'avant le dernier
   * nouveau départ manuel, comptés par le serveur (SF-117-05). `0` ⇒ rien de replié.
   */
  readonly resumeFoldedTurns = signal(0);

  /** Tour assistant « en cours » (étapes + texte partiel) affiché pendant le streaming (SF-28-05). */
  readonly streaming = signal<AtelierStreamingItem | null>(null);

  /**
   * Moteur qui anime le terminal du projet ouvert (F-39 / SF-39-08, décision D1). **Lu** auprès de
   * la gateway (`GET /engine`), jamais choisi ni déduit ici : la règle vivait à quatre endroits de
   * ce composant et avait déjà été inversée une fois entre F-31 et F-38.
   */
  readonly engine = signal<AtelierEngine>('HOSTED_SANDBOX');

  /** Vrai si le tour part sur la boucle maison (outils relayés vers la machine de l'utilisateur). */
  readonly localEngine = computed(() => this.engine() === 'LOCAL_MACHINE');

  /**
   * Limite du bac à sable qui justifie de proposer le runner **ici et maintenant** (F-39 / SF-39-09,
   * décision D6), ou `null` s'il n'y a rien à proposer. Calculée par la gateway (SF-39-07) : l'écran
   * ne devine jamais qu'un projet est « trop gros ».
   */
  readonly runnerHint = signal<AtelierRunnerRecommendation | null>(null);

  /**
   * Projets pour lesquels la proposition a été classée sans suite pendant cette session (D-L4-7).
   * Volontairement **non persisté** : la bande n'apparaît que sur une limite réellement rencontrée,
   * et celui qui la referme aujourd'hui aura peut-être changé d'avis demain — parce que le bac à
   * sable l'aura gêné entre-temps.
   */
  private readonly dismissedRunnerHints = new Set<string>();

  /** Tour assistant « en cours » du mode « Terminal » (état + transcription + texte partiel). */
  readonly execStreaming = signal<AtelierExecStreamingItem | null>(null);

  /** Durée écoulée du run d'exécution en secondes (F-30 SF-30-02) : seul repère de progression. */
  readonly execElapsedSeconds = signal(0);

  /** Chronomètre du run ; arrêté à `onDone`/`onError` pour ne pas laisser tourner un intervalle. */
  private execTimer: ReturnType<typeof setInterval> | null = null;

  /** Saisie du composer (liaison bidirectionnelle simple, façon Claude Code). */
  readonly draft = signal('');
  /**
   * F-282 / SF-282-04 — « ↪ Suite » : l'utilisateur dit que le prochain envoi PROLONGE la réponse précédente. Éteint
   * par défaut, rééteint après chaque envoi et au changement de sujet : un envoi rapproché non marqué est une demande
   * indépendante — c'est l'utilisateur qui décide, jamais un délai.
   */
  readonly continuation = signal(false);

  /**
   * **D'où vient le sujet ouvert** (F-179 / SF-179-02) : le terminal du poste qui a passé la main. Le
   * bandeau « Ouvert depuis le Terminal du poste · [Revenir] » en dépend. `null` hors passation — et
   * jamais restauré au rechargement : c'est un état d'écran, pas une donnée.
   */
  readonly handoffOrigin = signal<{ fromId: string; fromName: string; targetId: string; phrase: string } | null>(null);

  /** Le nom du terminal d'origine, tant que le sujet ouvert est celui de la passation ; `null` sinon. */
  readonly handoffOriginLabel = computed(() => {
    const origin = this.handoffOrigin();
    if (!origin || origin.targetId !== this.activeWorkspaceId()) {
      return null;
    }
    return origin.fromName || 'le Terminal du poste';
  });

  /**
   * Mode du tour « Réponse/Plan » vs « Agir » (F-120 / SF-120-02), à l'image du plan mode de Claude
   * Code. Choisi dans le composer, renvoyé à chaque tour (per-tour, pas persisté côté serveur).
   * **Défaut `ACT`** : l'usage actuel n'est pas surpris.
   */
  readonly mode = signal<AtelierTurnMode>('ACT');

  /**
   * Un plan a été **soumis à approbation** par le modèle au dernier tour (F-121 / SF-121-10,
   * `exit_plan_mode`) : l'écran propose « Approuver & exécuter ». Remis à faux dès qu'un tour démarre.
   */
  readonly planAwaitingApproval = signal(false);

  /**
   * Plan **reporté** du fil (F-121 / SF-121-10) : le dernier plan encore actif, restauré à l'ouverture
   * du projet et affiché au repos. Le plan vivant d'un tour en cours reste porté par `execStreaming`.
   */
  readonly carriedPlan = signal<AtelierPlanStep[]>([]);

  readonly creating = signal(false);
  readonly submitting = signal(false);

  /**
   * **Réponse non reçue** (F-131 / SF-131-01) : le tour a été lancé mais le transport est tombé sans
   * réponse rendue — flux d'émission refermé sans final, ou suivi qui abandonne. À `true`, le spinner
   * cède la place à l'état honnête « Réponse non reçue — Rejouer ? » plutôt que de tourner sans fin.
   */
  readonly unanswered = signal(false);

  /** Une vérification serveur « tour actif ? » est en cours avant un rejeu (anti-doublon, F-131). */
  readonly replaying = signal(false);

  /**
   * Dernière requête utilisateur soumise dans ce terminal (F-131 / SF-131-01) : c'est ELLE que
   * « Rejouer » re-soumet comme nouveau tour. Mémorisée à chaque `startTurn`, remise à `null` en
   * changeant de projet — une requête d'un autre projet n'a rien à faire ici.
   */
  private lastRequest: string | null = null;

  /** Panneau « Fichiers » repliable + aperçu/édition du fichier sélectionné. */
  readonly filesPanelOpen = signal(false);
  readonly selectedFilePath = signal<string | null>(null);
  readonly fileContent = signal('');
  readonly fileLoading = signal(false);
  readonly fileSaving = signal(false);

  readonly activeName = computed(() => {
    const id = this.activeWorkspaceId();
    return this.workspaces().find((w) => w.id === id)?.name ?? '';
  });

  /**
   * **Poste du projet ouvert** (F-49 / SF-49-03) — ce que l'en-tête du terminal doit dire : chez
   * quel client on travaille. Lu d'abord sur le résumé de projet, qui le connaît pour **tous** les
   * projets ; l'état runner ne sert que de repli, il n'existe qu'en cible `RUNNER` et seulement une
   * fois relevé. `null` quand le projet n'est rattaché à aucune machine : l'en-tête n'affiche alors
   * rien.
   */
  readonly activeHostName = computed<string | null>(() => {
    const id = this.activeWorkspaceId();
    const fromSummary = this.workspaces().find((w) => w.id === id)?.hostName;
    return fromSummary ?? this.runnerStatus()?.hostName ?? null;
  });

  /**
   * **Identifiant du poste du projet ouvert** (F-68 / SF-68-01), ou `null` quand il n'est pas
   * connu. Il ne sert qu'au fil d'Ariane : c'est l'ancrage `#poste-<id>` qui, depuis le niveau
   * « chez qui », ramène à la carte de ce client sur l'accueil de la Forge. Lu sur le détail du
   * projet, avec l'état runner en repli — exactement la même source que le coupe-circuit.
   */
  readonly activeHostId = computed<string | null>(() =>
    this.activeSummary()?.hostId ?? this.activeDetail()?.hostId ?? this.runnerStatus()?.hostId ?? null);

  /** Le résumé du terminal ouvert, tel que la liste le sert. */
  private readonly activeSummary = computed<WorkspaceSummary | null>(() => {
    const id = this.activeWorkspaceId();
    return id ? this.workspaces().find((w) => w.id === id) ?? null : null;
  });

  /**
   * **Le client courant suit le terminal ouvert** (F-199 / SF-199-01) : le lien « Forge » de la barre,
   * le fil d'Ariane et l'accueil de la Forge ouvrent le client de ce terminal, plus le poste par défaut.
   *
   * <p>Ouvrir le terminal d'un autre client <b>bascule</b> le contexte : l'ancien client n'est jamais
   * conservé — remplacé dès que le nouveau est connu, effacé tant qu'il ne l'est pas. Un terminal sans
   * poste (résumé servi avec `hostId: null`) est chez « Hébergé ».</p>
   */
  private readonly currentClientSync = effect(() => {
    const ref = currentClientRefOf(this.activeWorkspaceId(), this.activeSummary(), this.activeHostId());
    untracked(() => {
      if (ref === undefined) {
        return;
      }
      if (ref === null) {
        this.currentClient.clear();
      } else {
        this.currentClient.set(ref);
      }
    });
  });

  /**
   * **État de mission** du poste du projet ouvert (F-60 / SF-60-02), *à montrer* — c'est-à-dire
   * `null` quand la mission est simplement « en cours ».
   *
   * <p>On travaille dans cet écran : afficher « En cours » en tête de terminal serait une
   * décoration permanente qui ne change aucune décision. « En attente » ou « Clôturé », en
   * revanche, changent la lecture de ce qu'on est en train de faire — et s'affichent.</p>
   */
  readonly activeHostMission = computed<HostMissionStatus | null>(() => {
    const id = this.activeWorkspaceId();
    return this.missionToShow(this.workspaces().find((w) => w.id === id)?.hostMissionStatus);
  });

  /**
   * État de mission **à afficher hors de `/postes`**, ou `null` quand il n'y a rien à dire.
   *
   * <p>`null` dans deux cas : le projet n'est rattaché à aucun poste, ou la mission est « en
   * cours » — la norme. L'absence n'est jamais ambiguë, puisque l'écran de référence (`/postes`)
   * écrit toujours les trois états.</p>
   */
  missionToShow(status: string | null | undefined): HostMissionStatus | null {
    if (status === null || status === undefined) {
      return null;
    }
    const normalized = normalizeMissionStatus(status);
    return normalized === 'ACTIVE' ? null : normalized;
  }

  /**
   * Détail du projet ouvert (F-31 / SF-31-02) : porte la source et, pour un dépôt, `owner/repo` et
   * la branche montée. Nourri par le même appel que l'arborescence — aucun aller-retour de plus.
   */
  readonly activeDetail = signal<WorkspaceDetail | null>(null);

  /** Vrai si le projet ouvert est adossé à un dépôt Git. */
  readonly activeIsGit = computed(() => this.activeDetail()?.source === 'GIT');

  /**
   * **Le projet ouvert est-il le terminal Teams ?** (F-89 / SF-89-03)
   *
   * <p>C'est de là que viennent la peau du terminal et le droit d'afficher des blocs riches. Champ
   * additif : absent d'un backend antérieur ⇒ `false`, donc un terminal textuel — <i>un terminal de
   * projet reste textuel pour toujours</i>.</p>
   */
  readonly activeIsTeamsTerminal = computed(() => this.activeDetail()?.teamsTerminal === true);
  /** F-299 / SF-299-03 — le sujet ouvert est le terminal du poste (vue globale) : seul lieu du relevé des non lues. */
  readonly activeIsHostTerminal = computed(() => this.activeDetail()?.hostTerminal === true);

  /**
   * Cible d'exécution du projet ouvert (F-38 / SF-38-05). Champ additif : absent d'un backend
   * antérieur ⇒ `SANDBOX`, exactement le comportement historique.
   */
  readonly executionTarget = computed<WorkspaceExecutionTarget>(
    () => this.activeDetail()?.executionTarget ?? 'SANDBOX');

  /** Vrai si les outils du projet s'exécutent sur la machine de l'utilisateur. */
  readonly runnerTarget = computed(() => this.executionTarget() === 'RUNNER');

  /**
   * Explorateur de fichiers affiché en surcouche (F-39 / SF-39-18). Le terminal reste monté
   * derrière : c'est ce qui garde vivant le flux du tour en cours.
   */
  readonly filesExplorerOpen = signal(false);

  /** Fichier à ouvrir dans le panneau, le cas échéant (F-34 / SF-34-02). */
  readonly filesExplorerPath = signal<string | null>(null);

  /** Vrai si le projet actif vit sur la machine de l'utilisateur (F-38 / SF-38-16). */
  readonly localProject = computed(
    () => this.workspaces().find((w) => w.id === this.activeWorkspaceId())?.source === 'LOCAL',
  );

  /**
   * Dossier du projet local, tel que le runner l'a déclaré à l'appairage (F-38 / SF-38-16). Rend
   * `null` tant qu'aucune machine ne s'est appairée : mieux vaut ne rien dire que d'annoncer un
   * dossier qu'on ne connaît pas encore.
   */
  /**
   * Vrai si la machine connectée tourne en **administrateur** (F-38 / SF-38-18). Affiché là où l'on
   * autorise une commande : c'est le seul endroit où l'information change une décision.
   */
  readonly runnerElevated = computed(() => this.runnerStatus()?.elevated === true);

  /**
   * Racine déclarée par la machine — son dernier segment seulement (F-38 / SF-38-15). Elle vient
   * désormais de l'état du **poste** (F-48 / SF-48-03) : c'est une propriété de la machine, plus du
   * projet, et elle change quand un runner s'appaire, pas quand le projet est créé.
   */
  readonly localFolder = computed(() => {
    if (!this.localProject()) {
      return null;
    }
    return this.runnerStatus()?.rootName ?? null;
  });

  /**
   * Dernier état runner relevé (F-38 / SF-38-02), ou `null` tant qu'aucun relevé n'a abouti —
   * « état inconnu » se dit, il ne se devine pas.
   */
  readonly runnerStatus = signal<RunnerStatus | null>(null);

  /**
   * <b>Le statut montré</b> (F-97 / SF-97-02) : le dernier relevé du projet, dont `connected` et
   * `lastSeenAt` viennent de l'état partagé des postes. Sans lui, un « poste hors ligne » appris par
   * une commande restait « connecté » dans l'en-tête jusqu'au sondage suivant.
   */
  readonly displayedRunnerStatus = computed<RunnerStatus | null>(() => {
    const status = this.runnerStatus();
    const known = this.presence.presence(status?.hostId);
    if (!status || !known) {
      return status;
    }
    return { ...status, connected: known.connected, lastSeenAt: known.lastSeenAt };
  });

  /** Bascule de cible d'exécution en vol : le sélecteur reste inerte le temps de l'aller-retour. */
  readonly switchingTarget = signal(false);

  /** Coupe-circuit en vol : le bouton reste inerte le temps de l'aller-retour. */
  readonly killingRunner = signal(false);

  /** Sondage du statut runner ; `null` hors cible `RUNNER`. */
  private runnerStatusTimer: ReturnType<typeof setInterval> | null = null;

  /**
   * Dernier état relevé de la **liaison Teams** (F-87 / SF-87-03), ou `null` quand il n'y a pas
   * lieu de le relever — projet hors machine, ou runner absent. L'indicateur n'apparaît alors pas :
   * une pastille « navigateur non détecté » sur un projet qui n'a pas de machine serait du bruit.
   */
  readonly teamsLink = signal<TeamsLink | null>(null);

  /**
   * **Le terminal Teams ouvert n'a pas de droit Teams** (F-89 / SF-89-04). Le constat du
   * 2026-09-13 : sans ce signal, rien à l'écran ne disait pourquoi l'agent ne lisait pas Teams.
   *
   * <p>Faux par défaut, et faux sur une erreur d'appel : on n'affirme pas un refus qu'on ne connaît
   * pas. Une réponse arrivée après un changement de projet est ignorée.</p>
   */
  readonly teamsOptionInactive = signal(false);

  private readonly teamsOptionSync = effect(() => {
    const id = this.activeWorkspaceId();
    const teams = this.activeIsTeamsTerminal();
    untracked(() => {
      this.teamsOptionInactive.set(false);
      if (!id || !teams) {
        return;
      }
      this.atelier.teamsAccess().subscribe({
        next: (access) => {
          if (this.activeWorkspaceId() === id) {
            this.teamsOptionInactive.set(access.entitled !== true);
          }
        },
        error: () => this.teamsOptionInactive.set(false),
      });
    });
  });

  /** Sondage de la liaison Teams ; `null` quand aucun runner n'est connecté. */
  private teamsLinkTimer: ReturnType<typeof setInterval> | null = null;

  /**
   * Chemin du fichier d'instructions du projet (F-34 / SF-34-02), ou `null` s'il n'en porte pas.
   * Le chemin vient du backend : l'écran ne devine jamais quel fichier fait foi.
   */
  readonly instructionsPath = computed(() => this.activeDetail()?.instructionsPath ?? null);

  /** Publication sur branche en cours (F-31 / SF-31-04) : le bouton reste inerte pendant le tour. */
  readonly publishing = signal(false);

  /**
   * Demande d'interruption en vol (F-32 / SF-32-02) : le bouton reste inerte le temps que la demande
   * parte. L'arrêt lui-même vient plus tard, à une frontière sûre côté fournisseur.
   */
  readonly interrupting = signal(false);

  /**
   * Demande d'autorisation en attente (F-33 / SF-33-03), ou `null`. Une seule à la fois : l'API peut
   * en poser plusieurs, mais les arbitrer simultanément à l'écran serait confus — la suivante prend
   * la place une fois la précédente tranchée.
   */
  readonly pendingConfirmation = signal<AtelierPendingConfirmation | null>(null);

  /** Bascule de l'option « demander avant d'exécuter » en vol : le bouton reste inerte. */
  readonly togglingConfirmation = signal(false);

  /**
   * Millisecondes restant à la demande d'autorisation en attente (F-47 / SF-47-02), rafraîchies
   * chaque seconde. `null` quand rien n'attend, ou quand la gateway n'a pas annoncé de délai — les
   * deux minutes s'écoulaient jusqu'ici en silence, sans que rien ne dise qu'un délai courait.
   */
  readonly confirmationRemainingMs = signal<number | null>(null);

  /** Minuteur du compte à rebours ; jamais plus d'un à la fois. */
  private confirmationTimer: ReturnType<typeof setInterval> | null = null;

  /**
   * Reprise du cycle de rendu programmée sur la macrotâche suivante (F-47 / SF-47-03) ; jamais plus
   * d'une en vol. `null` quand aucune n'attend.
   */
  private renderNudgeRetry: ReturnType<typeof setTimeout> | null = null;

  /**
   * Temps restant, en clair, pour l'invite et le rappel. `null` quand aucun délai n'est connu :
   * l'écran n'affiche alors rien, plutôt qu'un chiffre inventé.
   */
  readonly confirmationCountdown = computed(() => {
    const remaining = this.confirmationRemainingMs();
    if (remaining === null) {
      return null;
    }
    if (remaining <= 0) {
      return 'Le délai est écoulé';
    }
    const seconds = Math.ceil(remaining / 1000);
    if (seconds < 60) {
      return `Il reste ${seconds} s pour répondre`;
    }
    const minutes = Math.floor(seconds / 60);
    const rest = seconds % 60;
    return rest === 0
      ? `Il reste ${minutes} min pour répondre`
      : `Il reste ${minutes} min ${rest} s pour répondre`;
  });

  /**
   * Question(s) structurée(s) en attente (F-164 / SF-164-02), ou `null`. Comme la demande
   * d'autorisation : une seule à la fois, la suivante prend la place une fois la précédente tranchée
   * (pauses répétées d'un même tour, SF-164-01). L'état du tour vit ici ; la carte le rend.
   */
  readonly pendingQuestion = signal<AtelierPendingQuestion | null>(null);

  /** Millisecondes restant à la question en attente (F-47 / SF-47-02), rafraîchies chaque seconde. */
  readonly questionRemainingMs = signal<number | null>(null);

  /** Minuteur du compte à rebours de la question ; jamais plus d'un à la fois. */
  private questionTimer: ReturnType<typeof setInterval> | null = null;

  /** Temps restant à la question, en clair, pour la carte. `null` quand aucun délai n'est connu. */
  readonly questionCountdown = computed(() => {
    const remaining = this.questionRemainingMs();
    if (remaining === null) {
      return null;
    }
    if (remaining <= 0) {
      return 'Le délai est écoulé';
    }
    const seconds = Math.ceil(remaining / 1000);
    if (seconds < 60) {
      return `Il reste ${seconds} s pour répondre`;
    }
    const minutes = Math.floor(seconds / 60);
    const rest = seconds % 60;
    return rest === 0
      ? `Il reste ${minutes} min pour répondre`
      : `Il reste ${minutes} min ${rest} s pour répondre`;
  });

  /** Vrai si le projet ouvert demande l'autorisation avant chaque commande (F-33 / SF-33-01). */
  readonly askBeforeBash = computed(() => this.activeDetail()?.askBeforeBash === true);

  /**
   * Dernière publication du projet ouvert. Conservée à l'écran : le lien d'ouverture de pull request
   * est l'aboutissement du parcours, il ne doit pas défiler hors de vue avec le reste du terminal.
   */
  readonly pushResult = signal<GitPushResult | null>(null);

  /**
   * Pull request ouverte pour la dernière publication (F-31 / SF-31-05), ou `null` tant qu'aucune
   * n'a été demandée. Épinglée au même endroit que la publication : c'est l'aboutissement du
   * parcours, et l'URL est la seule chose que l'utilisateur ait à emporter.
   */
  readonly pullRequest = signal<GitPullRequestResult | null>(null);

  /** Ouverture de pull request en vol : le bouton reste inerte tant que le tour n'est pas fini. */
  readonly openingPullRequest = signal(false);

  ngOnInit(): void {
    // Projet demandé par l'URL (F-30 SF-30-10) : `/atelier/{id}`. Le paramètre `?mode=terminal` des
    // liens antérieurs est **accepté et ignoré** — il n'y a plus qu'un terminal (F-39 / SF-39-08),
    // mais un lien déjà partagé doit continuer d'ouvrir le bon projet.
    this.requestedWorkspaceId = this.route.snapshot.paramMap.get('id');
    // F-245 / SF-245-03 : une ligne-lien du fil Jarvis ouvre `/atelier/{id}?chantier=N&message=M` — le chantier au
    // volet de gauche, la réponse en vue. Lus une fois, à l'ouverture du sujet demandé.
    this.readLinkTarget(this.route.snapshot.queryParamMap);
    this.takeRadarDraft();
    this.listenVideoFeedback();
    // Panneau demandé par l'URL (F-39 / SF-39-18) : `?vue=fichiers`, éventuellement `&path=…`.
    // L'état vit dans un paramètre de REQUÊTE, pas dans la route — c'est ce qui permet au bouton
    // « précédent » de refermer le panneau sans détruire le terminal.
    // `queryParamMap` peut être absent d'un ActivatedRoute simulé : on lit alors l'instantané.
    // Une synchronisation d'affichage ne doit pas empêcher l'écran de s'ouvrir.
    this.route.queryParamMap?.subscribe((params) => {
      // L'URL OUVRE le panneau, elle ne le referme jamais (F-39 / SF-39-18).
      //
      // La version d'origine reflétait l'URL dans les deux sens, et refermait donc le panneau que
      // le clic venait d'ouvrir : `router.navigate` est asynchrone, l'abonnement recevait encore
      // l'ancienne URL, et remettait le signal à faux. Cliquer sur « Fichiers » ne faisait rien.
      // La fermeture reste un geste explicite — `closeFileExplorer`, ou le bouton du panneau.
      if (params.get('vue') === 'fichiers') {
        this.filesExplorerOpen.set(true);
        this.filesExplorerPath.set(params.get('path'));
      }
    });
    // F-179 / SF-179-02 : `/atelier/A` → `/atelier/B` RÉUTILISE cet écran (même route) — `ngOnInit` ne
    // repasse pas. La passation et le bouton « précédent » changent l'adresse : l'écran suit. La
    // première émission est l'adresse d'ouverture, déjà lue par l'instantané.
    let firstParams = true;
    this.paramsSubscription = this.route.paramMap?.subscribe((params) => {
      if (firstParams) {
        firstParams = false;
        return;
      }
      // F-245 / SF-245-03 : une ligne-lien touchée depuis le fil Jarvis réutilise cet écran.
      this.readLinkTarget(this.route.snapshot?.queryParamMap ?? null);
      this.followRouteWorkspace(params.get('id'));
    }) ?? null;
    this.loadWorkspaces();
  }

  // ------------------------------------------------------------------ F-245 / SF-245-03 : la ligne-lien

  /** La cible d'une ligne-lien : le sujet, le chantier à mettre au volet de gauche, la réponse à montrer. */
  private linkTarget: { workspaceId: string; chantier: number | null; messageId: string | null } | null = null;

  /** La réponse vers laquelle le terminal défile, une fois le fil affiché (`?message=`). */
  readonly focusMessageId = signal<string | null>(null);

  /** Lit `?chantier=N&message=M` (une ligne-lien) pour le sujet de l'adresse ; rien d'autre sinon. */
  private readLinkTarget(params: { get(name: string): string | null } | null): void {
    const workspaceId = this.route.snapshot?.paramMap?.get('id') ?? null;
    const rawChantier = params?.get('chantier') ?? null;
    const messageId = params?.get('message') ?? null;
    const chantier = rawChantier !== null && /^\d{1,4}$/.test(rawChantier) && Number(rawChantier) > 0
      ? Number(rawChantier) : null;
    this.linkTarget = workspaceId && (chantier !== null || messageId)
      ? { workspaceId, chantier, messageId: messageId || null } : null;
  }

  /**
   * Le sujet demandé par une ligne-lien s'ouvre : son chantier vient au volet de gauche (le fil lu est le sien) et la
   * réponse sera montrée. Pris une seule fois. Un chantier inconnu du sujet quitte le volet dès que la liste des
   * chantiers ouverts arrive (`onPaneChantiers`).
   */
  private applyLinkLane(workspaceId: string): void {
    const target = this.linkTarget;
    this.focusMessageId.set(null);
    if (!target || target.workspaceId !== workspaceId) {
      return;
    }
    this.linkTarget = null;
    if (target.chantier !== null) {
      const layout = place(this.paneLayout(), target.chantier, 'left');
      this.paneLayout.set(layout);
      writeLayout(workspaceId, layout);
      this.chatLane.set(target.chantier);
    }
    this.focusMessageId.set(target.messageId);
  }

  /** Abonnement à l'adresse (F-179 / SF-179-02), relâché en quittant l'écran. */
  private paramsSubscription: Subscription | null = null;

  /**
   * L'adresse désigne un autre terminal que celui affiché (passation, « précédent ») : on l'ouvre s'il est
   * dans la liste — donc possédé —, sinon on relit la liste et la demande est honorée comme à l'ouverture.
   */
  private followRouteWorkspace(id: string | null): void {
    if (!id || id === this.activeWorkspaceId()) {
      return;
    }
    const found = this.workspaces().find((w) => w.id === id);
    if (found) {
      this.selectWorkspace(found);
      return;
    }
    this.requestedWorkspaceId = id;
    this.loadWorkspaces();
  }

  /**
   * **Le « go » ouvre le sujet** (F-179 / SF-179-02, D2 + D4) : en fin d'un tour LANCÉ ICI par
   * l'utilisateur, si l'agent a posé une passation, l'écran ouvre le sujet avec la phrase déposée. Jamais
   * si l'utilisateur regarde ailleurs (autre terminal, onglet caché), a commencé à taper, ou si un tour
   * tourne encore : la carte [Ouvrir le sujet] reste alors dans le fil.
   */
  private followHandoff(id: string, handoff: AtelierSubjectHandoff | null): void {
    if (!handoff || this.activeWorkspaceId() !== id || this.submitting()
        || this.draft().trim().length > 0
        || (typeof document !== 'undefined' && document.visibilityState === 'hidden')) {
      return;
    }
    this.openHandoff(handoff);
  }

  /**
   * Ouvre le sujet d'une passation (F-179 / SF-179-02) : la liste est relue (le sujet vient souvent
   * d'être créé), le terminal du sujet s'affiche, la phrase est **déposée** dans la saisie — jamais
   * envoyée —, et l'adresse suit (rechargement, « précédent »). La phrase ne voyage pas dans l'adresse
   * ni dans l'état de navigation : un rechargement ne la redépose pas.
   */
  openHandoff(handoff: AtelierSubjectHandoff, options: { send?: boolean; explicit?: boolean } = {}): void {
    // F-275 / SF-275-03 : un clic sur une action rapide est un geste explicite — il peut quitter un terminal où un tour
    // tourne (le tour continue côté serveur, F-198). La passation automatique, elle, garde sa garde.
    if (this.submitting() && !options.explicit) {
      // Jamais de navigation pendant un tour (D4) : la carte reste, le geste se refera.
      this.notifyError('Un tour est en cours : le sujet s\'ouvrira une fois le tour fini.');
      return;
    }
    const fromId = this.activeWorkspaceId();
    const fromName = this.activeName();
    this.atelier.listWorkspaces().subscribe({
      next: (list) => {
        this.workspaces.set(list);
        const target = list.find((w) => w.id === handoff.workspaceId);
        if (!target) {
          this.notifyError('Sujet introuvable.');
          return;
        }
        // F-275 / SF-275-03 : l'envoi attend que le moteur du sujet ouvert soit relevé (loadEngine, déclenché par
        // selectWorkspace) — sinon la phrase partirait par le chemin du terminal quitté. Posé AVANT la sélection.
        this.pendingQuickSend = options.send ? { id: target.id, phrase: handoff.phrase } : null;
        this.engineReadyFor = null;
        this.selectWorkspace(target);
        this.draft.set(handoff.phrase);
        if (this.pendingQuickSend && this.engineReadyFor === target.id) {
          // Moteur déjà relevé pendant la sélection (réponse immédiate) : la phrase, déposée juste au-dessus, part.
          this.pendingQuickSend = null;
          if (!this.submitting()) {
            this.send();
          }
        }
        // F-275 / SF-275-03 : une phrase envoyée d'office n'est plus « prête dans la saisie » — pas de bandeau.
        this.handoffOrigin.set(fromId && fromId !== target.id && !options.send
          ? { fromId, fromName, targetId: target.id, phrase: handoff.phrase }
          : null);
        void this.router.navigate(['/atelier', target.id]);
      },
      error: () => this.notifyError('Impossible d\'ouvrir le sujet.'),
    });
  }

  /**
   * **Lancer une action rapide** (F-275 / SF-275-03, D5). Le lancement est enregistré (dernière exécution), sans
   * bloquer. Un sujet cible autre que le terminal affiché s'ouvre comme une passation (phrase déposée, envoyée si
   * l'action le dit). Ici : envoyée seulement si la saisie est vide et qu'aucun tour ne tourne — **jamais un brouillon
   * écrasé** ; sinon la phrase est déposée devant le brouillon, et l'écran le dit.
   */
  launchQuickAction(action: QuickAction): void {
    const id = this.activeWorkspaceId();
    if (!id) {
      return;
    }
    // F-301 / SF-301-03 : une routine qui déclare `sujets:` ouvre d'abord le sélecteur des sujets à suivre. Sans sujets,
    // ou si la question échoue, la phrase part comme avant (F-275).
    if (action.source === 'SKILL') {
      const target = action.targetWorkspaceId && !action.targetMissing ? action.targetWorkspaceId : id;
      this.quickActionsApi.subjects(target, action.phrase).subscribe({
        next: (view) => view.subjects.length > 0
          ? this.chooseSubjects(id, target, action, view)
          : this.runQuickAction(id, action),
        error: () => this.runQuickAction(id, action),
      });
      return;
    }
    this.runQuickAction(id, action);
  }

  /**
   * Les sujets cochés au dernier lancement d'une routine, à joindre au PREMIER envoi de sa phrase vers son terminal
   * (F-301 / SF-301-03). Expire au premier envoi suivant de ce terminal, utilisé ou non.
   */
  private pendingSubjects: { workspaceId: string; phrase: string; subjects: string[] } | null = null;

  /** Le sélecteur des sujets à suivre (F-301 / SF-301-03) ; « Annuler » ne lance rien et n'enregistre rien. */
  private chooseSubjects(id: string, target: string, action: QuickAction, view: SubjectChoiceView): void {
    const storage = typeof localStorage === 'undefined' ? null : localStorage;
    const last = readLastChoice(storage, target, view.trigger);
    this.dialog.open(SubjectChoiceDialogComponent, { data: { view, last }, autoFocus: false })
      .afterClosed().subscribe((chosen: string[] | null | undefined) => {
        if (!chosen) {
          return;
        }
        writeLastChoice(storage, target, view.trigger, { chosen, known: view.subjects.map((s) => s.name) });
        const subjects = selectionToSend(view, new Set(chosen));
        this.pendingSubjects = subjects ? { workspaceId: target, phrase: action.phrase, subjects } : null;
        this.runQuickAction(id, action);
      });
  }

  /** La sélection en attente pour cet envoi, si c'est bien la phrase de la routine ; consommée dans tous les cas. */
  private takePendingSubjects(id: string, content: string): string[] | null {
    const pending = this.pendingSubjects;
    if (!pending || pending.workspaceId !== id) {
      return null;
    }
    this.pendingSubjects = null;
    return content.trim() === pending.phrase.trim() ? pending.subjects : null;
  }

  /** Le lancement d'une action rapide tel que F-275 le fait (enregistré, puis envoyé, passé ou déposé). */
  private runQuickAction(id: string, action: QuickAction): void {
    this.quickActionsApi.recordLaunch(id, action.key).subscribe({ error: () => undefined });
    const send = action.clickMode === 'ENVOYER';
    if (action.targetWorkspaceId && action.targetWorkspaceId !== id && !action.targetMissing) {
      this.openHandoff({ workspaceId: action.targetWorkspaceId, name: action.targetName ?? action.label,
        phrase: action.phrase }, { send, explicit: true });
      return;
    }
    if (send && this.draft().trim().length === 0 && !this.submitting()) {
      this.draft.set(action.phrase);
      this.send();
      return;
    }
    this.draft.set(draftWithMessage(action.phrase, this.draft()));
    if (send) {
      this.snackBar.open(this.submitting()
        ? 'Un tour est en cours : la phrase est déposée dans la saisie, à envoyer ensuite.'
        : 'Votre brouillon est gardé : la phrase est déposée devant, à envoyer.', 'OK', { duration: 5000 });
    }
  }

  /** « Revenir » (F-179 / SF-179-02) : retour au terminal du poste ; une phrase non touchée est retirée. */
  returnFromHandoff(): void {
    const origin = this.handoffOrigin();
    if (!origin) {
      return;
    }
    if (this.draft() === origin.phrase) {
      this.draft.set('');
    }
    this.handoffOrigin.set(null);
    const found = this.workspaces().find((w) => w.id === origin.fromId);
    if (found) {
      this.selectWorkspace(found);
    }
    void this.router.navigate(['/atelier', origin.fromId]);
  }

  /**
   * **Un brouillon venu du Radar** (F-103 / SF-103-03) — *Ajuster en discutant* depuis la page d'un sujet :
   * le texte arrive par l'état de navigation et se dépose dans la zone de saisie, **sans être envoyé**
   * (l'envoi consomme, il reste le geste de l'utilisateur). Il est retiré de l'état aussitôt repris : un
   * rechargement de la page ne le redépose pas.
   */
  private takeRadarDraft(): void {
    if (typeof history === 'undefined') {
      return;
    }
    const draft = radarDraftFrom(history.state);
    if (draft === null) {
      return;
    }
    this.draft.set(draft);
    const rest: Record<string, unknown> = { ...(history.state as Record<string, unknown>) };
    delete rest[RADAR_DRAFT_STATE];
    history.replaceState(rest, '');
  }

  /**
   * **Les retours d'une vidéo, envoyés depuis la galerie** (F-214 / SF-214-02) : un autre onglet propose le
   * message ; s'il vise le sujet affiché, il rejoint la saisie — **sans être envoyé** (patron Cap / Plume) — et
   * l'onglet de la galerie le sait. Un brouillon en cours est gardé sous le message.
   */
  private listenVideoFeedback(): void {
    this.stopDraftBridge?.();
    this.stopDraftBridge = this.draftBridge.listen((workspaceId, text) => {
      if (!workspaceId || workspaceId !== this.activeWorkspaceId()) {
        return false;
      }
      this.draft.set(draftWithMessage(text, this.draft()));
      this.snackBar.open('Retours de la galerie placés dans la saisie : relisez, puis envoyez.', 'OK',
        { duration: 5000 });
      return true;
    });
  }

  /** Projet réclamé par l'URL, honoré une fois la liste chargée (ou ignoré s'il n'existe pas). */
  private requestedWorkspaceId: string | null = null;

  /**
   * Applique le projet demandé par l'URL, si l'utilisateur le possède. Un identifiant inconnu ou
   * appartenant à quelqu'un d'autre n'apparaît pas dans la liste : on retombe alors sur l'écran
   * habituel avec un message, plutôt que sur un écran vide.
   */
  private applyRequestedWorkspace(list: WorkspaceSummary[]): void {
    const id = this.requestedWorkspaceId;
    this.requestedWorkspaceId = null;
    if (!id) {
      return;
    }
    const found = list.find((w) => w.id === id);
    if (!found) {
      this.explainMissing(id);
      return;
    }
    this.selectWorkspace(found);
  }

  /**
   * **Un lien vers un sujet rangé** (F-292 / SF-292-04) : un sujet fusionné ouvre sa cible (l'adresse suit) ; un
   * sujet à la corbeille le dit, avec [Restaurer] ; sinon « Projet introuvable. ».
   */
  private explainMissing(id: string): void {
    this.subjectArchive.fate(id).subscribe({
      next: (fate) => {
        if (fate.state === 'MERGED' && fate.mergedIntoId) {
          this.snackBar.open(`« ${fate.name} » a été fusionné dans « ${fate.mergedIntoName ?? 'un autre sujet'} » : `
            + 'ouverture de ce sujet.', 'OK', { duration: 5000 });
          void this.router.navigate(['/atelier', fate.mergedIntoId]);
          return;
        }
        if (fate.state === 'TRASHED') {
          this.snackBar.open(`« ${fate.name} » est à la corbeille (restaurable jusqu'au ${frenchDay(fate.restoreUntil)}).`,
            'Restaurer', { duration: 10000 })?.onAction().subscribe(() => this.restoreAndOpen(id));
          return;
        }
        this.notifyError('Projet introuvable.');
      },
      error: () => this.notifyError('Projet introuvable.'),
    });
  }

  private restoreAndOpen(id: string): void {
    this.subjectArchive.restore(id).subscribe({
      next: () => {
        this.requestedWorkspaceId = id;
        this.loadWorkspaces();
      },
      error: (error: HttpErrorResponse) =>
        this.notifyError(error?.error?.message ?? 'La restauration a échoué. Réessayez dans un instant.'),
    });
  }

  /** F-245 / SF-245-01 — crée (au besoin) le fil Jarvis puis relit la liste s'il n'y figurait pas. Jamais bloquant. */
  private ensureJarvisThread(): void {
    this.jarvisThreads.open().subscribe({
      next: (thread) => {
        if (this.workspaces().some((w) => w.id === thread.id)) {
          return;
        }
        this.atelier.listWorkspaces().subscribe({
          next: (list) => this.workspaces.set(list),
          error: () => undefined,
        });
      },
      error: () => undefined,
    });
  }

  private loadWorkspaces(space?: 'VIGIE'): void {
    const request = space === undefined
      ? this.atelier.listWorkspaces()
      : this.atelier.listWorkspaces(space);
    request.subscribe({
      next: (list) => {
        // F-107 / SF-107-07 : relue depuis la Vigie, la liste ne porte que des terminaux Teams. Un
        // projet demandé n'y est pas — c'est la Forge qui manque, et c'est elle qu'on présente.
        if (space === 'VIGIE' && !list.some((w) => w.id === this.requestedWorkspaceId)) {
          this.requestedWorkspaceId = null;
          this.accessDenied.set(true);
          return;
        }
        this.workspaces.set(list);
        // F-245 / SF-245-01 — le fil Jarvis naît à la première ouverture de l'Atelier : absent de la liste ⇒ demandé
        // au serveur (idempotent), puis la liste est relue pour qu'il apparaisse en tête. Best-effort.
        if (space === undefined && !list.some((w) => w.jarvisThread)) {
          this.ensureJarvisThread();
        }
        // Étape 1 du guide (F-53) : elle se coche sur un fait — un projet EXISTE —, jamais sur le
        // clic qui a ouvert le dialogue de création.
        if (list.length > 0) {
          this.guide.markStep('project');
        }
        this.applyRequestedWorkspace(list);
        // Accès accordé : charger le mode d'exécution pour l'indicateur de tête d'écran.
        this.loadProviderMode();
      },
      error: (err) => {
        // 403 `atelier_forbidden` (non-Gold) : upsell silencieux, sans snackbar d'erreur (SF-28-06).
        if (isForgeAccessDenied(err)) {
          // F-107 / SF-107-07 : le runner est commun aux deux espaces. Un compte Vigie seul qui ouvre
          // son terminal Teams n'a pas la liste des projets ; on relit la sienne, celle de la Vigie.
          if (space === undefined && this.requestedWorkspaceId !== null) {
            this.loadWorkspaces('VIGIE');
            return;
          }
          this.accessDenied.set(true);
          return;
        }
        if (space === 'VIGIE' && err instanceof HttpErrorResponse && err.status === 403) {
          this.accessDenied.set(true);
          return;
        }
        this.notifyError('Impossible de charger les projets.');
      },
    });
  }

  /**
   * Charge le statut de clé pour déterminer le mode d'exécution affiché.
   * BYOK si le mode renvoyé vaut `BYOK` **ou** si une clé est présente (`maskedKey` non-null) : le
   * backend ne facture pas ces tokens sur le quota Hosted, l'utilisateur doit le voir clairement.
   * Échec silencieux → repli sur Hosted (non bloquant, l'écran reste utilisable).
   */
  private loadProviderMode(): void {
    this.apiKeyService.getStatus().subscribe({
      next: (status) => {
        this.maskedKey.set(status.maskedKey);
        this.providerMode.set(status.mode === 'BYOK' || status.maskedKey !== null ? 'BYOK' : 'HOSTED');
      },
      error: () => this.providerMode.set('HOSTED'),
    });
  }

  /** Redirige vers l'écran de facturation pour souscrire. */
  goToBilling(): void {
    this.router.navigate(['/billing']);
  }

  /**
   * Conduit à **l'endroit exact** où un code d'accès se saisit (F-85 / SF-85-04). C'est la sortie
   * qu'on oubliait de nommer : beaucoup de ceux qui voient ce panneau ont déjà un code, reçu par
   * courriel, et ne savent pas où le mettre.
   */
  goToAccessCode(): void {
    this.router.navigate(['/billing'], { fragment: FORGE_ACCESS_CODE_FRAGMENT });
  }

  // L'IMPORT D'ARCHIVE ET L'OUVERTURE D'UN DÉPÔT ONT QUITTÉ CET ÉCRAN (F-72 / SF-72-04) : ils
  // vivent sur la carte « Hébergé » de l'accueil de la Forge, où ils sont enfin à leur place —
  // un dépôt ou une archive n'a pas de machine. Le bouton « Nouveau projet » qui les portait
  // faisait partir du PROJET au lieu du poste, et c'est de là que venait la confusion.

  /** Demande un nom à l'utilisateur, pré-rempli, puis exécute l'action. Annuler ne fait rien. */
  private promptForName(title: string, initialValue: string, then: (name: string) => void): void {
    const data: TextPromptDialogData = {
      title,
      label: 'Nom du projet',
      confirmLabel: 'Valider',
      initialValue,
      hint: 'Une étiquette : deux projets peuvent porter le même nom.',
    };
    this.dialog
      .open(TextPromptDialogComponent, { data, width: '420px' })
      .afterClosed()
      .subscribe((name) => {
        if (name && name.trim().length > 0) {
          then(name.trim());
        }
      });
  }

  /**
   * **Supprime un projet** (F-69 / SF-69-02) — le geste que le PO ne trouvait nulle part, alors que
   * la gateway savait le faire depuis F-28.
   *
   * <p>La confirmation passe par un dialogue qui <b>écrit</b> ce qui part et ce qui ne bouge pas —
   * au premier rang, <b>le dossier sur la machine, qui n'est jamais touché</b>. C'est la question
   * que se pose quelqu'un qui hésite devant ce bouton, et elle doit avoir sa réponse à l'écran.</p>
   *
   * <p><b>Jamais de retrait optimiste</b> : la ligne ne quitte la liste qu'à la réponse. La retirer
   * avant la ferait réapparaître au prochain chargement si l'appel échoue — et le doute porterait
   * alors sur ce qui a été effacé, ce qui est exactement ce qu'on veut éviter ici.</p>
   *
   * <p>Un <b>404</b> fait exception et retire la ligne : le projet n'existe plus (supprimé depuis un
   * autre onglet), c'est l'écran qui était en retard.</p>
   */
  deleteWorkspace(workspace: WorkspaceSummary): void {
    const data: DeleteProjectDialogData = {
      projectName: workspace.name,
      hostName: workspace.hostName ?? null,
    };
    this.dialog
      .open(DeleteProjectDialogComponent, { data, width: '520px' })
      .afterClosed()
      .subscribe((confirmed) => {
        if (confirmed === true) {
          this.performDelete(workspace);
        }
      });
  }

  private performDelete(workspace: WorkspaceSummary): void {
    this.atelier.deleteWorkspace(workspace.id).subscribe({
      next: () => {
        this.forgetWorkspace(workspace.id);
        this.snackBar.open(
          'Projet supprimé. Le dossier sur votre machine n\'a pas été touché.',
          'Fermer',
          { duration: 5000 },
        );
      },
      error: (err: unknown) => {
        if (err instanceof HttpErrorResponse && err.status === 404) {
          // Déjà supprimé ailleurs : l'écran était en retard, il se met à jour.
          this.forgetWorkspace(workspace.id);
          this.notifyError('Projet introuvable. Il a peut-être déjà été supprimé.');
          return;
        }
        if (isForgeAccessDenied(err)) {
          // Un refus d'ACCÈS n'est pas un échec de suppression : il se dit, et il conduit
          // (F-85 / SF-85-04).
          openForgeAccessSnackBar(this.snackBar, this.router);
          return;
        }
        this.notifyError("Le projet n'a pas pu être supprimé. Rien n'a été effacé.");
      },
    });
  }

  /** Retire le projet de la liste et, si c'était celui ouvert, referme le terminal. */
  private forgetWorkspace(id: string): void {
    this.workspaces.update((list) => list.filter((w) => w.id !== id));
    if (this.activeWorkspaceId() === id) {
      this.closeWorkspace();
    }
  }

  /** Renomme le projet actif (F-28 SF-28-16) : étiquette seule, rien d'autre ne bouge. */
  renameActiveWorkspace(): void {
    const id = this.activeWorkspaceId();
    if (!id) {
      return;
    }
    this.promptForName('Renommer le projet', this.activeName(), (name) => {
      this.atelier.renameWorkspace(id, name).subscribe({
        next: (detail) => {
          this.workspaces.update((list) =>
            list.map((w) => (w.id === id ? { ...w, name: detail.name } : w)),
          );
          this.snackBar.open('Projet renommé.', 'Fermer', { duration: 3000 });
        },
        error: (err: unknown) =>
          this.notifyError(
            err instanceof HttpErrorResponse && err.status === 404
              ? 'Projet introuvable.'
              : "Le projet n'a pas pu être renommé. Veuillez réessayer.",
          ),
      });
    });
  }

  /**
   * Publie le travail de la session sur une branche dédiée (F-31 / SF-31-04), puis affiche le lien
   * d'ouverture de pull request.
   *
   * Le résultat n'est **pas** déduit de ce que Claude répond : le backend constate l'existence de la
   * branche auprès de GitHub. Un échec revient donc en `200` avec sa cause, et c'est cette cause que
   * l'écran montre.
   */
  openPushDialog(): void {
    const id = this.activeWorkspaceId();
    const detail = this.activeDetail();
    if (!id || !detail || detail.source !== 'GIT' || this.publishing()) {
      return;
    }
    this.dialog
      .open(GitPushDialogComponent, {
        width: '520px',
        autoFocus: false,
        data: {
          gitRepo: detail.gitRepo,
          baseBranch: detail.gitBranch,
          suggestedBranch: this.suggestedBranch(),
        },
      })
      .afterClosed()
      .subscribe((picked: PickedGitPush | undefined) => {
        if (!picked) {
          return;
        }
        this.publishing.set(true);
        // Une nouvelle publication rend caduque la pull request de la précédente : la laisser à
        // l'écran ferait pointer un lien vers un travail qui n'est plus celui qu'on vient de pousser.
        this.pullRequest.set(null);
        this.atelier.pushBranch(id, picked).subscribe({
          next: (result) => {
            this.publishing.set(false);
            this.pushResult.set(result);
            this.snackBar.open(
              result.pushed ? `Branche ${result.branch} publiée.` : "Rien n'a été publié.",
              'Fermer',
              { duration: 4000 },
            );
            this.refreshTree(id);
          },
          error: (err) => {
            this.publishing.set(false);
            this.notifyError(this.pushErrorMessage(err));
          },
        });
      });
  }

  /**
   * Ouvre la pull request de la branche qui vient d'être publiée (F-31 / SF-31-05).
   *
   * Rien n'est deviné côté client : la branche envoyée est celle que le backend a **constatée** au
   * push. Et le résultat n'est pas déduit de ce que Claude répond — le backend constate l'existence
   * de la pull request auprès de GitHub. Un échec revient donc en `200` avec sa cause.
   */
  openPullRequest(): void {
    const id = this.activeWorkspaceId();
    const push = this.pushResult();
    if (!id || !push || !push.pushed || this.openingPullRequest()) {
      return;
    }
    this.openingPullRequest.set(true);
    this.atelier.createPullRequest(id, { branch: push.branch }).subscribe({
      next: (result) => {
        this.openingPullRequest.set(false);
        this.pullRequest.set(result);
        this.snackBar.open(
          result.created
            ? `Pull request #${result.number} ouverte.`
            : "Aucune pull request n'a été ouverte.",
          'Fermer',
          { duration: 4000 },
        );
      },
      error: (err) => {
        this.openingPullRequest.set(false);
        this.notifyError(this.pushErrorMessage(err));
      },
    });
  }

  /**
   * Message d'erreur de publication. Comme à l'ouverture d'un dépôt, chaque cause appelle un geste
   * différent : relancer une commande, changer de branche, réenregistrer un jeton, réessayer.
   *
   * Partagé avec l'ouverture de pull request (SF-31-05) : les causes et les gestes correctifs sont
   * exactement les mêmes — dupliquer la table ferait diverger les deux messages sans raison.
   */
  private pushErrorMessage(err: unknown): string {
    const code =
      err instanceof HttpErrorResponse ? (err.error as { error?: string } | null)?.error : undefined;
    switch (code) {
      case 'no_active_session':
        return "Aucun travail en cours : demandez d'abord une modification à Claude.";
      case 'invalid_git_branch':
        return 'Nom de branche invalide, ou branche par défaut du dépôt.';
      case 'git_workspace_required':
        return "Ce projet n'est pas adossé à un dépôt Git.";
      case 'git_token_missing':
        return 'Aucun jeton GitHub enregistré : ajoutez-en un dans vos réglages.';
      case 'invalid_git_token':
        return 'GitHub a refusé votre jeton. Remplacez-le dans vos réglages.';
      case 'github_unavailable':
        return 'GitHub est momentanément indisponible : le résultat de la publication est inconnu.';
      default:
        return httpErrorMessage(err, 'La publication a échoué.');
    }
  }

  /** Branche proposée par défaut : préfixe reconnaissable + horodatage, comme côté backend. */
  private suggestedBranch(): string {
    const now = new Date();
    const pad = (n: number) => String(n).padStart(2, '0');
    return (
      `claude/atelier-${now.getUTCFullYear()}${pad(now.getUTCMonth() + 1)}${pad(now.getUTCDate())}` +
      `-${pad(now.getUTCHours())}${pad(now.getUTCMinutes())}`
    );
  }

  /** Rejoue la prise de place après un refus (F-70 / SF-70-01) — bouton « Réessayer ». */
  retryLiveTerminal(): void {
    this.liveTerminals.retry();
  }

  /**
   * Quitte le terminal (F-39 / SF-39-08). Il n'y a plus d'autre mode vers lequel basculer : quitter,
   * c'est refermer le projet et revenir à la liste.
   */
  leaveTerminal(): void {
    this.closeWorkspace();
  }

  /** Referme le projet ouvert et revient à la liste. */
  private closeWorkspace(): void {
    this.activeWorkspaceId.set(null);
    this.activeDetail.set(null);
    this.tree.set([]);
    this.messages.set([]);
    this.pushResult.set(null);
    this.pullRequest.set(null);
    this.stopRunnerPolling();
    this.runnerStatus.set(null);
    this.resetFilePanel();
    this.engine.set('HOSTED_SANDBOX');
    this.runnerHint.set(null);
  }

  /** Place un workspace fraîchement créé en tête de liste, l'ouvre, et réinitialise l'écran. */
  private adoptWorkspace(workspace: WorkspaceDetail): void {
    this.workspaces.update((list) => [
      {
        id: workspace.id,
        name: workspace.name,
        createdAt: workspace.createdAt,
        source: workspace.source,
        gitRepo: workspace.gitRepo,
      },
      ...list.filter((w) => w.id !== workspace.id),
    ]);
    this.activeWorkspaceId.set(workspace.id);
    this.tree.set(workspace.files);
    this.activeDetail.set(workspace);
    this.messages.set([]);
    this.pushResult.set(null);
    this.pullRequest.set(null);
    this.resetFilePanel();
    this.loadEngine(workspace);
    this.syncRunnerPolling();
  }

  /**
   * Relève le moteur du projet auprès de la gateway (F-39 / SF-39-07). C'est **elle** qui tranche :
   * l'écran ne déduit plus rien de la source ni de la cible.
   *
   * <p>Un relevé manqué ne doit jamais fermer l'Atelier : on retombe alors sur la cible déjà connue
   * du détail du projet, qui donne exactement la même réponse dans tous les cas nominaux — c'est un
   * repli, pas une seconde règle.</p>
   */
  private loadEngine(detail: WorkspaceDetail): void {
    this.loadTeamsUia(detail.id);
    this.engine.set(engineFromTarget(detail));
    this.atelier.getEngine(detail.id).subscribe({
      next: (status) => {
        this.engine.set(status.engine);
        this.runnerHint.set(this.hintFor(detail.id, status));
        this.flushQuickSend(detail.id);
      },
      error: () => {
        this.engine.set(engineFromTarget(detail));
        // Ne rien proposer vaut mieux que proposer au hasard : sans relevé, aucune bande.
        this.runnerHint.set(null);
        this.flushQuickSend(detail.id);
      },
    });
  }

  /** Le sujet ouvert par une action rapide « envoyer », dont la phrase part dès son moteur relevé (F-275). */
  private pendingQuickSend: { id: string; phrase: string } | null = null;

  /** Envoie la phrase de l'action rapide si ce sujet est celui qui l'attend, affiché, et sa saisie intacte. */
  private flushQuickSend(id: string): void {
    this.engineReadyFor = id;
    const pending = this.pendingQuickSend;
    // La phrase doit être celle déposée par l'action, intacte : jamais un autre brouillon (moteur relevé pendant la
    // sélection, avant le dépôt ⇒ openHandoff rappelle juste après ; saisie retouchée entre-temps ⇒ rien ne part).
    if (!pending || pending.id !== id || this.draft() !== pending.phrase) {
      return;
    }
    this.pendingQuickSend = null;
    if (this.isDisplayed(id) && !this.submitting()) {
      this.send();
    }
  }

  /** Le dernier terminal dont le moteur a été relevé (F-275 / SF-275-03). */
  private engineReadyFor: string | null = null;

  /**
   * Motif à afficher, ou `null`. Un `recommendRunner` sans motif ne dit rien — le motif **est** le
   * message — et un projet déjà classé sans suite pendant cette session n'est plus sollicité (D-L4-7).
   */
  private hintFor(workspaceId: string, status: AtelierEngineStatus): AtelierRunnerRecommendation | null {
    if (!status.recommendRunner || this.dismissedRunnerHints.has(workspaceId)) {
      return null;
    }
    return status.recommendReason;
  }

  /**
   * Classe la proposition sans suite pour ce projet (F-39 / SF-39-09). Le geste est un « plus tard »,
   * pas un « jamais » : rien n'est enregistré au-delà de la session.
   */
  dismissRunnerHint(): void {
    const id = this.activeWorkspaceId();
    if (id) {
      this.dismissedRunnerHints.add(id);
    }
    this.runnerHint.set(null);
  }

  /**
   * Ajoute un fichier **texte/code** du PC au workspace actif (SF-28-13). Les binaires (PDF, image)
   * sont refusés côté client avec un message orientant vers la bibliothèque : le workspace est
   * textuel et l'OCR relève de la bibliothèque (F-08), pas de l'Atelier (Provider-First). Lecture
   * via {@link FileReader#readAsText} puis `writeFile` (endpoint existant `PUT /file`).
   */
  async onWorkspaceFilePicked(event: Event): Promise<void> {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    input.value = '';
    const id = this.activeWorkspaceId();
    if (!file || !id) {
      return;
    }
    if (this.isBinaryWorkspaceFile(file)) {
      this.notifyError("Les fichiers binaires (PDF, image) s'ajoutent via la bibliothèque après OCR.");
      return;
    }
    let content: string;
    try {
      content = await this.readAsText(file);
    } catch {
      this.notifyError('Impossible de lire le fichier sélectionné.');
      return;
    }
    this.atelier.writeFile(id, file.name, content).subscribe({
      next: () => {
        this.refreshTree(id);
        this.snackBar.open('Fichier ajouté.', 'Fermer', { duration: 3000 });
      },
      error: (err) => this.notifyError(httpErrorMessage(err, "L'ajout du fichier a échoué.")),
    });
  }

  /**
   * Ouvre le sélecteur de documents de la bibliothèque (réutilise {@link LibraryPickerDialogComponent}
   * de F-24) et importe le texte des documents choisis dans le workspace actif via `importLibrary`
   * (SF-28-13). L'isolation (workspace possédé + documents possédés) est garantie côté backend.
   */
  openWorkspaceLibraryPicker(): void {
    const id = this.activeWorkspaceId();
    if (!id) {
      return;
    }
    this.dialog
      .open(LibraryPickerDialogComponent, { width: '560px', autoFocus: false })
      .afterClosed()
      .subscribe((picked: PickedLibraryDocument[] | undefined) => {
        if (!picked || picked.length === 0) {
          return;
        }
        this.atelier.importLibrary(id, picked.map((d) => d.id)).subscribe({
          next: (detail) => {
            this.tree.set(detail.files);
            this.snackBar.open(
              picked.length > 1 ? 'Documents importés.' : 'Document importé.',
              'Fermer',
              { duration: 3000 },
            );
          },
          error: (err) => this.notifyError(httpErrorMessage(err, 'Import impossible.')),
        });
      });
  }

  /**
   * Détecte un fichier binaire (à refuser à l'ajout PC) : type MIME image/audio/vidéo/PDF/archive/
   * binaire générique, ou extension absente de la liste texte/code autorisée quand le MIME n'est pas
   * `text/*`. Conservateur : en cas de doute, on oriente vers la bibliothèque.
   */
  private isBinaryWorkspaceFile(file: File): boolean {
    const type = (file.type || '').toLowerCase();
    if (type.startsWith('image/') || type.startsWith('audio/') || type.startsWith('video/')) {
      return true;
    }
    if (type === 'application/pdf' || type === 'application/zip' || type === 'application/octet-stream') {
      return true;
    }
    const dot = file.name.lastIndexOf('.');
    const ext = dot >= 0 ? file.name.slice(dot + 1).toLowerCase() : '';
    return !WORKSPACE_TEXT_EXTENSIONS.includes(ext) && !type.startsWith('text/');
  }

  /** Lit un fichier en texte (UTF-8) via {@link FileReader}, sous forme de promesse testable. */
  private readAsText(file: File): Promise<string> {
    return new Promise<string>((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(String(reader.result ?? ''));
      reader.onerror = () => reject(reader.error ?? new Error('read_error'));
      reader.readAsText(file);
    });
  }

  /** Ouvre un workspace : charge l'historique de conversation puis l'arborescence. */
  selectWorkspace(workspace: WorkspaceSummary): void {
    if (this.activeWorkspaceId() === workspace.id) {
      return;
    }
    // F-179 / SF-179-02 : le bandeau « Ouvert depuis le Terminal du poste » ne suit pas ailleurs.
    if (this.handoffOrigin()?.targetId !== workspace.id) {
      this.handoffOrigin.set(null);
    }
    // F-294 / SF-294-01 : le brouillon du sujet quitté reste à ce sujet ; celui du sujet ouvert revient. Seule
    // exception, la toute première ouverture : une phrase déjà déposée (brouillon Radar, lien) garde la priorité.
    // La passation et les actions rapides déposent leur phrase APRÈS cette sélection : elles gagnent aussi.
    const leaving = this.activeWorkspaceId();
    if (leaving) {
      this.recentSubjects.saveDraft(leaving, this.draft());
      this.recentSubjects.leave(leaving);
    }
    this.activeWorkspaceId.set(workspace.id);
    this.recentSubjects.visit(workspace.id);
    if (leaving !== null || this.draft().trim().length === 0) {
      this.draft.set(this.recentSubjects.draftOf(workspace.id));
    }
    // F-221 / SF-221-03 : le fil et le split appartenaient au sujet quitté.
    this.resetSplit();
    // F-245 / SF-245-03 : le chantier demandé par une ligne-lien vient au volet de gauche AVANT la lecture du fil.
    this.applyLinkLane(workspace.id);
    // F-198 / SF-198-01 : tout ce qui était vivant à l'écran appartenait au sujet quitté.
    this.resetTurnState();
    this.messages.set([]);
    // F-131 / SF-131-01 : le filet « réponse non reçue » et la dernière requête appartiennent au
    // projet quitté — les garder proposerait de rejouer une demande d'un autre client.
    this.unanswered.set(false);
    this.lastRequest = null;
    this.tree.set([]);
    this.activeDetail.set(null);
    this.pushResult.set(null);
    this.pullRequest.set(null);
    // L'état runner appartient au projet quitté : le garder afficherait le statut d'une autre machine.
    this.stopRunnerPolling();
    this.runnerStatus.set(null);
    this.resetFilePanel();
    this.resumeChoice.set(false);
    this.resumeLastMessageAt.set(null);
    this.resumeTurns.set(0);
    this.resumeFoldedTurns.set(0);
    this.loadHistory(workspace.id);
    this.loadResumeState(workspace.id);
    this.refreshTree(workspace.id);
    // F-198 / SF-198-02 : si le rebranchement dit « rien ne tourne », le fil est relu une fois — un
    // tour fini entre la lecture de l'historique et le rebranchement n'est pas perdu (voir `onIdle`).
    this.reloadOnIdleFor = workspace.id;
    // Un tour peut très bien être EN COURS sur ce projet, lancé avant l'ouverture de cet écran
    // (F-84 / SF-84-02) : on s'y rebranche plutôt que de faire comme s'il n'existait pas.
    this.reattachTurn(workspace.id);
  }

  private loadHistory(id: string): void {
    this.atelier.getHistory(id, this.chatLane()).subscribe({
      next: (history) => {
        // F-198 / SF-198-01 : la réponse d'un sujet quitté n'écrit jamais dans le sujet affiché.
        if (!this.isDisplayed(id)) {
          return;
        }
        // Les tours Terminal restituent leur transcription (F-30 SF-30-09) : sans elle, recharger la
        // page vidait l'écran alors que la sandbox, elle, gardait son état.
        this.messages.set(history.map((m) => toThreadItem(m)));
      },
      error: () => {
        if (this.isDisplayed(id)) {
          this.notifyError("Impossible de charger l'historique de conversation.");
        }
      },
    });
  }

  /** Vrai si `id` est le sujet affiché (F-198 / SF-198-01) : la garde de toute réponse asynchrone. */
  private isDisplayed(id: string): boolean {
    return this.activeWorkspaceId() === id;
  }

  /**
   * Époque d'affichage (F-198 / SF-198-01) : incrémentée à chaque changement de sujet. Un flux
   * d'émission lancé avant n'a plus le droit d'écrire à l'écran — voir {@link guardHandlers}.
   */
  private displayEpoch = 0;

  /** Enveloppe les rappels d'un flux lancé maintenant : muets dès que le sujet affiché change. */
  private forThisSubject<T extends object>(handlers: T): T {
    const epoch = this.displayEpoch;
    return guardHandlers(handlers, () => epoch === this.displayEpoch);
  }

  /**
   * Remet à zéro tout l'état de tour (F-198 / SF-198-01). Appelé au changement de sujet : le
   * spinner, le chrono, la ligne vivante, une autorisation ou une question en attente, les blocs du
   * tour, les précisions différées, l'invite de plan… appartenaient tous au sujet quitté. Le tour de
   * ce sujet, lui, continue côté serveur : rien n'est interrompu ni abandonné là-bas.
   */
  private resetTurnState(): void {
    this.displayEpoch += 1;
    this.detachTurn();
    this.submitting.set(false);
    this.interrupting.set(false);
    this.replaying.set(false);
    this.endTurnDisplay();
    this.execElapsedSeconds.set(0);
    this.cardsOfTurn = [];
    this.deferredPrecisions = [];
    this.continuation.set(false);
    this.planAwaitingApproval.set(false);
    this.carriedPlan.set([]);
    this.compactingNow.set(false);
    this.compactionMarker.set(null);
    this.bilanReport.set(null);
  }

  /**
   * État de reprise du fil (F-39 / SF-39-04). Un échec est **silencieux** : ne pas savoir s'il faut
   * proposer un choix ne doit pas empêcher de travailler — le fil reprend, comme avant.
   */
  private loadResumeState(id: string): void {
    this.atelier.getResume(id).subscribe({
      next: (resume) => {
        // F-198 / SF-198-01 : la reprise d'un sujet quitté ne s'applique pas au sujet affiché.
        if (!this.isDisplayed(id)) {
          return;
        }
        this.resumeTurns.set(resume.turns);
        this.resumeLastMessageAt.set(resume.lastMessageAt);
        this.resumeChoice.set(resume.prompt === 'IDLE');
        // F-117 / SF-117-06 : le repli de l'historique tient au rechargement parce qu'il vient d'ici
        // (donnée serveur), pas d'un état d'écran éphémère. 0 hors nouveau départ manuel.
        this.resumeFoldedTurns.set(resume.foldedTurns ?? 0);
        // F-121 / SF-121-10 : restaurer le mode persisté du fil (null ⇒ ACT) et réafficher le dernier
        // plan encore actif. Un plan soumis n'est plus « en attente » après un rechargement : c'est un
        // état de fin de tour, pas de fil ; on repart sans invite d'approbation.
        this.mode.set(resume.mode === 'ANSWER_PLAN' ? 'ANSWER_PLAN' : 'ACT');
        this.carriedPlan.set(resume.plan ?? []);
        this.planAwaitingApproval.set(false);
      },
      error: () => {
        if (this.isDisplayed(id)) {
          this.resumeChoice.set(false);
        }
      },
    });
  }

  /** « Reprendre le fil » : le comportement par défaut, la bannière disparaît. */
  keepThread(): void {
    this.resumeChoice.set(false);
  }

  /**
   * « Repartir à neuf » (F-39 / SF-39-04, décision D1) : les tours passés cessent d'être rejoués.
   * **Rien n'est supprimé** — l'historique se replie derrière « Voir l'historique » (F-117 /
   * SF-117-06), ré-affichable en un tap ; c'est ce qui rend le geste réversible, et pourquoi il ne
   * demande pas de confirmation destructive.
   */
  restartThread(): void {
    const id = this.activeWorkspaceId();
    if (!id) {
      return;
    }
    this.atelier.restartThread(id).subscribe({
      next: (resume) => {
        this.resumeTurns.set(resume.turns);
        this.resumeLastMessageAt.set(null);
        this.resumeChoice.set(false);
        // F-117 / SF-117-06 : tout le fil est désormais replié derrière « Voir l'historique ».
        this.resumeFoldedTurns.set(resume.foldedTurns ?? 0);
        // F-155 / SF-155-07 : le bilan de la session qui vient de se fermer. Il était calculé,
        // gardé en base et JETÉ ICI — l'écran n'affichait qu'un bandeau générique, et le PO a cru
        // la fonctionnalité non livrée. Absent ⇒ rien ne s'ouvre, comportement d'avant.
        this.bilanReport.set(resume.bilanReport ?? null);
        this.snackBar.open(
          'Nouveau départ : Claude repart sans le contexte des tours précédents. '
            + 'L\'historique est replié derrière « Voir l\'historique » — rien n\'est supprimé.',
          'Fermer',
          { duration: 5000 },
        );
      },
      error: () => this.notifyError('Impossible de repartir à neuf.'),
    });
  }

  /** Compaction manuelle en cours (F-162 / SF-162-04) : pilote la barre indéterminée du terminal. */
  readonly compactingNow = signal(false);

  /**
   * Marqueur de la dernière compaction manuelle (F-162 / SF-162-04) : « Conversation compactée · N
   * tours résumés », rendu comme un marqueur de flux (SF-162-03). `null` tant qu'aucune n'a réussi.
   */
  readonly compactionMarker = signal<AtelierFluxMarker | null>(null);

  /**
   * « Compacter maintenant » (F-162 / SF-162-04) : la **compaction douce** à la demande. Elle résume
   * les vieux tours pour alléger le contexte vif **en gardant le résumé** — c'est ce qui la distingue
   * du « Nouveau départ » ({@link restartThread}), qui repart à blanc. Au succès (N>0), un marqueur
   * « Conversation compactée · N tours résumés » reste affiché ; rien à compacter (N=0) le dit sans erreur.
   */
  /**
   * F-183 / SF-183-02 — « Lancer maintenant » : la routine a ouvert un tour vivant sur ce sujet ; l'écran
   * s'y rebranche comme à l'ouverture d'un sujet dont un tour tourne déjà (F-84 / SF-84-02).
   */
  /** F-292 / SF-292-04 — un sujet restauré depuis `/corbeille` revient dans la liste. */
  onSubjectsChanged(): void {
    this.atelier.listWorkspaces().subscribe({
      next: (list) => this.workspaces.set(list),
      error: () => undefined,
    });
  }

  onRoutineStarted(): void {
    const id = this.activeWorkspaceId();
    if (id) {
      this.reattachTurn(id);
    }
  }

  compactNow(): void {
    const id = this.activeWorkspaceId();
    if (!id || this.compactingNow()) {
      return;
    }
    this.compactingNow.set(true);
    this.atelier.compactThread(id).subscribe({
      next: (result) => {
        this.compactingNow.set(false);
        if (result.compacted && result.summarizedTurns > 0) {
          this.compactionMarker.set({
            kind: 'compaction',
            label: compactionMarkerLabel(result.summarizedTurns),
          });
          // La taille du fil rejouable a baissé : la reprise le reflète.
          this.loadResumeState(id);
        } else {
          this.snackBar.open('Rien à compacter : la conversation est déjà légère.', 'Fermer', {
            duration: 4000,
          });
        }
      },
      error: () => {
        this.compactingNow.set(false);
        this.notifyError('Impossible de compacter maintenant.');
      },
    });
  }

  /** Le bilan de la dernière session fermée, ou `null` — un panneau, pas une route. */
  readonly bilanReport = signal<AtelierBilanReport | null>(null);

  closeBilan(): void {
    this.bilanReport.set(null);
  }

  private refreshTree(id: string): void {
    this.atelier.getWorkspace(id).subscribe({
      next: (detail) => {
        // F-198 / SF-198-01 : l'arborescence d'un sujet quitté ne remplace pas celle du sujet affiché.
        if (!this.isDisplayed(id)) {
          return;
        }
        this.tree.set(detail.files);
        this.activeDetail.set(detail);
        this.loadEngine(detail);
        // Le statut runner n'a de sens qu'en cible RUNNER : le sondage suit la cible du projet.
        this.syncRunnerPolling();
      },
      error: () => {
        if (this.isDisplayed(id)) {
          this.notifyError("Impossible de charger l'arborescence du projet.");
        }
      },
    });
  }

  /**
   * Envoie le message courant en **streaming** (SF-28-05) : affiche les étapes (lecture/écriture/…)
   * et le commentaire au fil de l'eau, puis remplace par la réponse finale et rafraîchit l'arborescence.
   * Le flux tourne hors zone Angular (fetch) : chaque mise à jour de signal passe par {@link NgZone}.
   */
  send(): void {
    const id = this.activeWorkspaceId();
    const typed = this.draft().trim();
    // F-285 / SF-285-02 : une carte Teams ajoutée suffit à faire un envoi (la saisie peut rester vide).
    const withTeams = !!id && this.teamsAttached()?.workspaceId === id;
    if (!id || (typed.length === 0 && !withTeams)) {
      return;
    }
    // Le texte qui part : la saisie, puis le bloc Teams et les marqueurs de ses captures (texte F-283, D4).
    const content = withTeams ? this.previewTeamsContent(id, typed) : typed;
    // F-222 / SF-222-03 — UN MESSAGE NE PART QU'UNE FOIS. Mesure du 31/10 : 5 messages du PO dupliqués (jusqu'à
    // trois fois). Deux chemins le permettaient : un envoi avec @-mentions garde la saisie le temps de lire les
    // fichiers (une 2e Entrée renvoyait le même texte), et un double geste (double clic, Entrée répétée) dans la
    // même seconde. Le même texte vers le même sujet dans les 3 s, ou pendant la lecture des mentions, est ignoré.
    //
    // F-222 / SF-222-04 — sans rien perdre : la lecture des mentions ne bloque QUE son sujet (un autre sujet s'envoie
    // pendant ce temps), et l'envoi n'est mémorisé qu'une fois le message réellement parti — un envoi refusé par le
    // plafond de terminaux peut être renvoyé aussitôt.
    const now = Date.now();
    if (this.resolvingMentionsFor.has(id)
        || (this.lastSent !== null && this.lastSent.id === id && this.lastSent.content === content
            && now - this.lastSent.at < DUPLICATE_SEND_WINDOW_MS)) {
      return;
    }
    // Le plafond refuse cette place : on ne démarre pas un tour dans un terminal qui n'est pas
    // vivant (F-70 / SF-70-01). C'est ce refus qui fait du plafond un garde-fou de dépense.
    if (this.liveTerminals.limitReached()) {
      return;
    }
    this.lastSent = { id, content, at: now };
    // F-282 / SF-282-04 : l'indicateur part avec CET envoi, puis le bouton se rééteint.
    const continuation = this.continuation();
    this.continuation.set(false);
    // F-285 / SF-285-02 : la carte Teams part avec CET envoi (la puce se vide quand le message part vraiment).
    const attachedTeams = withTeams ? this.teamsAttached() : null;
    const teams = attachedTeams ? cardOf(attachedTeams.result) : null;
    // F-121 / SF-121-24 : les @-mentions reconnues font LIRE leur fichier (lecture bornée, isolée
    // par `requireOwned` + cible du workspace) et APPOSENT leur contenu au message. Le champ fait
    // foi : un `@chemin` inconnu ou effacé n'entraîne aucune lecture (mémoire SF-146-01). Aucune
    // capacité IA réimplémentée (Provider-First) et aucun ajout au prompt système (cache F-134) : le
    // contenu va dans le message utilisateur. Sans mention, le flux reste synchrone.
    const paths = mentionedPaths(content, this.tree());
    if (paths.length === 0) {
      this.releaseTeamsAttached(attachedTeams);
      this.dispatchMessage(id, content, continuation, teams);
      return;
    }
    this.resolvingMentionsFor.add(id);
    this.resolveMentions(id, paths).subscribe({
      next: (files) => {
        this.resolvingMentionsFor.delete(id);
        this.releaseTeamsAttached(attachedTeams);
        this.dispatchMessage(id, content + buildContextBlock(files), continuation, teams);
      },
      error: () => {
        // Rien n'est parti : le message reste dans la saisie et peut être renvoyé tout de suite — avec la « suite »
        // demandée toujours allumée (F-282 / SF-282-04).
        this.resolvingMentionsFor.delete(id);
        this.lastSent = null;
        this.continuation.set(continuation);
        this.notifyError('Le message n\'a pas pu partir : réessayez.');
      },
    });
  }

  /**
   * Les sujets dont un envoi lit ses @-mentions : un 2e envoi du MÊME sujet attendrait le même texte (F-222 /
   * SF-222-03) ; un autre sujet n'est pas bloqué (SF-222-04).
   */
  private readonly resolvingMentionsFor = new Set<string>();

  /** Le dernier envoi, pour ne pas faire partir deux fois le même message (F-222 / SF-222-03). */
  private lastSent: { id: string; content: string; at: number } | null = null;

  /**
   * Aiguille un message prêt (mentions déjà résolues) vers un nouveau tour ou une précision.
   *
   * <p>Un tour travaille déjà : ce message est une PRÉCISION, pas un second tour (F-39 / SF-39-19,
   * F-84 / SF-84-06). L'agent la lira au début de son étape suivante ; rien ne s'arrête. Le bac à
   * sable hébergé n'a pas de précision : pendant un de ses tours, l'envoi reste refusé.</p>
   */
  private dispatchMessage(id: string, content: string, continuation = false, teams: TeamsCard | null = null): void {
    if (this.submitting()) {
      if (this.localEngine()) {
        // F-169 / SF-169-01 : le message (précision) part → on purge les puces de pièces jointes.
        // Le dépôt reste « chemin uniquement » côté backend (l'agent lit par `read_file`) : purger
        // l'affichage ne change RIEN à la consommation des fichiers au tour suivant.
        // F-282 / SF-282-02 : la capture collée pendant le tour s'affiche DANS la bulle de la précision ; la
        // passerelle la rattache à la précision par son marqueur `[Image #N = chemin]` (SF-282-01).
        this.steer(id, content, this.pendingAttachments().files, continuation, teams);
        this.depositNotices.set([]);
        this.mediaCounters = emptyCounters();
        this.mediaCaret = null;
      }
      return;
    }
    // F-169 / SF-169-03 : capturer les réfs des puces AVANT la purge — elles sont jointes à CE
    // message (rendu dans la bulle + `attachedDepositIds` envoyés au backend, SF-169-02).
    const attachments = this.pendingAttachments();
    this.draft.set('');
    // F-169 / SF-169-01 : le message part → purge des puces (voir ci-dessus, aucune régression backend).
    this.depositNotices.set([]);
    this.mediaCounters = emptyCounters();
    this.mediaCaret = null;
    this.startTurn(id, content, false, attachments, continuation, teams);
  }

  /**
   * F-169 / SF-169-03 — Les pièces jointes en attente dans le composer, prêtes à partir avec le
   * message : leurs chemins + tailles (rendu dans la bulle) et leurs identifiants de dépôt
   * (`attachedDepositIds` envoyés au backend). Les puces d'échec / annulées sont ignorées.
   */
  private pendingAttachments(): { files: DepositedFileRef[]; ids: string[] } {
    const files: DepositedFileRef[] = [];
    const ids: string[] = [];
    for (const notice of this.depositNotices()) {
      if (notice.error || notice.cancelled || !notice.path) {
        continue;
      }
      files.push({ path: notice.path, size: notice.size ?? 0, id: notice.depositId ?? null });
      if (notice.depositId) {
        ids.push(notice.depositId);
      }
    }
    return { files, ids };
  }

  /**
   * Lit chaque fichier mentionné via l'endpoint borné et isolé existant (`GET /workspaces/{id}/file`).
   * Un fichier illisible (hors ligne / exclu / refus runner) devient un contenu {@code null} : l'envoi
   * n'est pas bloqué, un marqueur le signalera dans le message.
   */
  private resolveMentions(id: string, paths: string[]): Observable<MentionedFile[]> {
    return forkJoin(
      paths.map((path) =>
        this.atelier.getFile(id, path).pipe(
          map((file) => ({ path, content: file.content }) as MentionedFile),
          catchError(() => of({ path, content: null } as MentionedFile)),
        ),
      ),
    );
  }

  /**
   * « Approuver & exécuter » (F-121 / SF-121-10), à l'image de l'approbation d'*ExitPlanMode* de Claude
   * Code : l'utilisateur valide le plan proposé, on bascule en mode **Agir** et on lance aussitôt un
   * tour d'exécution. La passerelle réinjecte le plan validé en tête de la consigne de ce tour ACT.
   *
   * <p>Sans plan en attente, le bouton n'a que son sens historique (basculer en Agir) : on bascule le
   * mode sans lancer de tour.</p>
   */
  approveAndExecute(): void {
    const awaiting = this.planAwaitingApproval();
    this.mode.set('ACT');
    this.planAwaitingApproval.set(false);
    if (!awaiting) {
      return;
    }
    const id = this.activeWorkspaceId();
    if (!id || this.submitting() || this.liveTerminals.limitReached()) {
      return;
    }
    // La consigne matérialise le geste d'approbation ; la passerelle y préfixe le plan validé.
    this.startTurn(id, 'Exécute le plan approuvé.');
  }

  /** Lance un tour avec cette demande — depuis la saisie, ou pour une précision arrivée trop tard. */
  private startTurn(id: string, content: string, force = false,
      attachments: { files: DepositedFileRef[]; ids: string[] } = { files: [], ids: [] },
      continuation = false, teams: TeamsCard | null = null): void {
    const userItem: AtelierThreadItem = {
      id: `local-user-${Date.now()}`,
      role: 'USER',
      content,
      actions: [],
      // F-282 / SF-282-04 : la mention « ↪ suite » sur le message que l'utilisateur a marqué.
      ...(continuation ? { continuation: true } : {}),
      // F-285 / SF-285-02 : la carte Teams, tout de suite dans la bulle (la même que celle du rechargement).
      ...(teams ? { teams } : {}),
      // F-169 / SF-169-03 : les pièces jointes s'affichent DANS la bulle du message (elles défilent
      // avec le fil). Vide ⇒ champ absent, bulle sans bloc de fichiers.
      ...(attachments.files.length > 0 ? { files: attachments.files } : {}),
    };
    this.messages.update((current) => [...current, userItem]);
    this.submitting.set(true);
    // F-121 / SF-121-10 : un nouveau tour démarre — l'éventuel plan « en attente d'approbation » du
    // tour précédent est superposé par celui-ci ; on retire l'invite (elle reviendra si le modèle
    // resoumet un plan). Le plan reporté, lui, reste vivant dans le flux du tour.
    this.planAwaitingApproval.set(false);
    // F-131 / SF-131-01 : on retient la requête pour un éventuel rejeu, et on efface tout état
    // « réponse non reçue » d'un tour précédent — un nouveau tour repart d'un écran propre.
    this.lastRequest = content;
    this.unanswered.set(false);

    // Le moteur décide du chemin d'envoi (F-39 / SF-39-08) — jamais l'utilisateur, qui a saisi la
    // même demande dans le même terminal quel que soit l'endroit où elle s'exécutera.
    if (!this.localEngine()) {
      this.sendExec(id, content, userItem);
      return;
    }

    // Le flux d'émission qui s'ouvre porte tous les événements du nouveau tour : garder en plus un
    // rebranchement sur l'ancien afficherait deux fois la même chose (F-84 / SF-84-02).
    this.detachTurn();
    this.streaming.set({ steps: [], text: '' });
    // La boucle maison s'affiche dans la même vue terminal que le flux d'agent : les étapes du tour
    // sont converties en blocs (commande puis sortie) au fil de l'eau (D-L4-5).
    this.execStreaming.set({ status: '', blocks: [], text: '', tokens: null, plan: [] });
    // Les blocs riches du tour (F-89 / SF-89-02) : ils ne viennent pas des étapes, ils viennent de
    // l'agent. Vidés à chaque envoi, comme tout ce qui appartient au tour.
    this.cardsOfTurn = [];
    this.startExecTimer();
    // Un nouveau tour, une nouvelle numérotation (F-84 / SF-84-04) : tout ce qui arriverait encore
    // d'un tour précédent — un flux relâché d'un bloc par un proxy — est écarté par sa génération.
    const generation = this.openTurnGate();
    // L'envoi a REJOINT un tour qui tournait déjà (F-84 / SF-84-06) : le message est devenu une
    // précision, persistée par la gateway — la fin du tour recharge le fil au lieu d'y ajouter.
    let joined = false;
    // Un tour de suite est parti : la demande de départ est persistée, une erreur ne la retire plus.
    let followedUp = false;
    // F-179 / SF-179-02 : la passation posée par CE tour, lancé ici — suivie en fin de tour.
    let handoffOfTurn: AtelierSubjectHandoff | null = null;
    const steerHandlers = this.steerHandlers();

    // F-198 / SF-198-01 : muets dès que l'utilisateur change de sujet — le tour continue là-bas.
    const handlers: AtelierStreamHandlers = this.forThisSubject<AtelierStreamHandlers>({
      acceptSeq: (seq) => this.acceptTurnSeq(generation, seq),
      ...steerHandlers,
      onSteered: (steered) =>
        this.zone.run(() => {
          if (generation !== this.turnGeneration) {
            return;
          }
          joined = true;
          this.markAsPrecision(userItem.id, steered.steerId);
          this.joinRunningTurn(steered.startedAt);
        }),
      onSteerQueued: (queued) =>
        this.zone.run(() => {
          if (this.bindPrecision(queued)) {
            return;
          }
          // L'aparté `steered` peut ne jamais arriver — c'est le cas même d'un proxy qui retient le
          // flux (SF-84-04) : le suivi par fenêtres rejoue alors le tour rejoint, et c'est l'annonce
          // de NOTRE texte, avant tout autre précision, qui dit que l'envoi est devenu une précision.
          if (!joined && queued.text === content) {
            joined = true;
            this.markAsPrecision(userItem.id, queued.steerId);
            return;
          }
          this.addPrecision(queued);
        }),
      // La demande est prise en main : l'écran le dit, et la sonde de flux retenu se tait.
      onStarted: () => this.zone.run(() => this.markTurnHeard(true)),
      onAction: (action) =>
        this.zone.run(() => {
          this.streaming.update((current) =>
            current ? { ...current, steps: [...current.steps, action] } : current,
          );
          this.mirrorLocalSteps();
        }),
      // F-210 / SF-210-03 : les questions du tour découpé — l'instantané remplace le précédent.
      onQuestions: (questions) =>
        this.zone.run(() =>
          this.execStreaming.update((current) => (current ? { ...current, questions } : current)),
        ),
      onText: (text) =>
        this.zone.run(() => {
          this.streaming.update((current) =>
            current ? { ...current, text: current.text + text } : current,
          );
          this.execStreaming.update((current) =>
            current ? { ...current, text: current.text + text } : current,
          );
        }),
      // Sortie de commande (F-38 / SF-38-07) : elle appartient à l'étape en cours — celle qui vient
      // d'être relayée. L'accumuler ailleurs la détacherait de la commande qui la produit.
      onOutput: (chunk) =>
        this.zone.run(() => {
          this.streaming.update((current) => {
            if (!current || current.steps.length === 0) {
              return current;
            }
            const steps = [...current.steps];
            const last = steps[steps.length - 1];
            steps[steps.length - 1] = { ...last, output: (last.output ?? '') + chunk };
            return { ...current, steps };
          });
          this.mirrorLocalSteps();
        }),
      // Autorisation demandée avant d'exécuter sur la machine connectée (F-38 / SF-38-08) : le
      // tour est en pause tant que rien n'est décidé, et le silence vaut refus.
      onConfirmRequest: (request) =>
        this.zone.run(() => this.showConfirmation(request, 'LOCAL_MACHINE')),
      onConfirmResolved: (resolved) => this.zone.run(() => this.clearConfirmation(resolved)),
      // Question structurée posée par l'agent (F-164 / SF-164-02) : le tour est en pause tant que rien
      // n'est répondu, exactement comme l'autorisation dont elle partage le mécanisme (SF-164-01).
      onQuestionRequest: (request) => this.zone.run(() => this.showQuestion(request)),
      onQuestionResolved: (resolved) => this.zone.run(() => this.clearQuestion(resolved)),
      // Consommation relevée après chaque itération (F-39 / SF-39-15) : la ligne vivante affichait
      // les étapes et la durée, jamais les tokens, sur le moteur qui exécute réellement.
      onProgress: (tokens) =>
        this.zone.run(() =>
          this.execStreaming.update((current) => (current ? { ...current, tokens } : current)),
        ),
      // Plan de travail (F-39 / SF-39-13) : la liste complète REMPLACE la précédente. La ligne
      // vivante dit ce qui se passe à l'instant ; le plan dit ce qui reste.
      onPlan: (steps) =>
        this.zone.run(() =>
          this.execStreaming.update((current) => (current ? { ...current, plan: steps } : current)),
        ),
      // COMPACTION VISIBLE (F-162 / SF-162-03) : barre pendant, marqueur « Conversation compactée · N »
      // après. De l'affichage seul — rien du contexte envoyé au modèle ne change.
      onCompaction: (event) => this.zone.run(() => this.applyCompaction(event)),
      // RAPPEL VISIBLE (F-162 / SF-162-03) : « Détail rappelé · tour N » après une recherche d'historique.
      onRecalled: (event) => this.zone.run(() => this.applyRecalled(event)),
      // UN BLOC RICHE posé dans le fil (F-89 / SF-89-02) : carte, moments, liste. On le range avec
      // le NOMBRE D'ÉTAPES déjà reçues — les blocs vivants sont recalculés à chaque étape, et une
      // carte simplement ajoutée serait effacée au relais suivant.
      onCard: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: cardBlock(event.toolUseId, event.card),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // UNE PAGE publiée (F-109 / SF-109-03) : rangée comme une carte, pour survivre au recalcul des blocs.
      onPage: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: pageBlock(event.toolUseId, event.page),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // LA PROPOSITION DE GOUVERNANCE (F-177 / SF-177-02) : rangée comme une carte.
      onProposal: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: proposalBlock(event.toolUseId, event.proposal),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // LES CAPTURES DE PREUVE (F-212 / SF-212-04) : rangées comme une carte.
      onProof: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: proofBlock(event.toolUseId, event.proof),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // UNE GALERIE D'IMAGES (F-278 / SF-278-02) : rangée comme une carte.
      onGallery: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: galleryBlock(event.toolUseId, event.gallery),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // UNE VIDÉO / DES SONS PUBLIÉS (F-213 / SF-213-02) : rangés comme une carte.
      onVideo: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: videoBlock(event.toolUseId, event.video),
            },
          ];
          this.mirrorLocalSteps();
        }),
      onAudio: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: audioBlock(event.toolUseId, event.audio),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // LE BESOIN DE L'APPLICATION (F-205 / SF-205-02) : rangé comme une carte.
      onAppRequest: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: besoinBlock(event.toolUseId, event.besoin),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // LA PASSATION (F-179 / SF-179-02) : la carte, et le sujet à ouvrir en fin de tour.
      onHandoff: (event) =>
        this.zone.run(() => {
          handoffOfTurn = event.handoff;
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: handoffBlock(event.toolUseId, event.handoff),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // UNE CARTE D'ATTENTE (F-175 / SF-175-05) : rangée comme une carte, pour survivre au recalcul des blocs.
      onAttente: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: attenteBlock(event.toolUseId, event.attente),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // UN COURRIEL mis en file (F-110 / SF-110-02) : rangé comme une carte, pour survivre au recalcul des blocs.
      onEmail: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: emailBlock(event.toolUseId, event.email),
            },
          ];
          this.mirrorLocalSteps();
        }),
      onDone: (done) =>
        this.zone.run(() => {
          // Un tour de suite part dans le même flux (F-84 / SF-84-06) : la réponse de ce tour est
          // posée dans le fil, et le terminal RESTE en tour — `steer_followup` dit pourquoi.
          if (done.followUp) {
            followedUp = true;
            this.appendTurnReply(done);
            this.reopenForFollowUp();
            return;
          }
          this.stopTurnWindows();
          this.submitting.set(false);
          this.interrupting.set(false);
          // F-226 / SF-226-03 : un tour fini a pu lancer ou arrêter un chantier — les fils actifs sont relus.
          this.refreshActiveLanes(id);
          // F-153 / SF-153-01 — Le tour s'achève : si l'onglet est caché, l'onglet s'allume
          // (« Réponse prête »). Un « tour de suite » (followUp) est déjà reparti ci-dessus.
          // F-185 / SF-185-05 : un plan soumis n'est pas « une réponse prête » — il attend un accord.
          if (done.planSubmitted === true) {
            this.tabAlert.signalPlanAwaiting();
            this.sound.play('action');
          } else {
            this.tabAlert.signalTurnDone();
            this.sound.info();
          }
          // F-121 / SF-121-10 : le modèle a-t-il soumis un plan à approbation (exit_plan_mode) ? Si
          // oui, l'écran proposera « Approuver & exécuter ». On retient aussi le dernier plan pour
          // l'afficher au repos, une fois le tour refermé.
          this.planAwaitingApproval.set(done.planSubmitted === true);
          this.carriedPlan.set(this.execStreaming()?.plan ?? this.carriedPlan());
          if (joined) {
            // Ce tour a été demandé avant cet envoi : le fil est rechargé plutôt que complété,
            // comme pour un rebranchement — c'est le serveur qui sait ce qui a été dit.
            this.endTurnDisplay();
            this.loadHistory(id);
            this.refreshTree(id);
            this.flushDeferredPrecisions(id);
            return;
          }
          this.appendTurnReply(done);
          this.endTurnDisplay();
          // Étape 3 du guide (F-53) : le premier succès visé est un tour qui S'ACHÈVE sur le
          // poste. Un tour interrompu compte — il a bien été exécuté sur la machine ; une erreur de
          // flux, non : elle passe par `onError`, qui ne coche rien.
          this.guide.markStep('command');
          // Un tour a pu écrire des fichiers : rafraîchir l'arborescence (et l'aperçu ouvert).
          this.refreshTree(id);
          const openPath = this.selectedFilePath();
          if (openPath && (done.actions ?? []).some((a) => a.type === 'write' && a.path === openPath)) {
            this.openFile(openPath);
          }
          this.flushDeferredPrecisions(id);
          // F-179 / SF-179-02 : le « go » a posé une passation — le sujet s'ouvre, la phrase déposée.
          this.followHandoff(id, handoffOfTurn);
        }),
      onError: (code, reason) =>
        this.zone.run(() => {
          this.stopTurnWindows();
          this.submitting.set(false);
          this.interrupting.set(false);
          this.endTurnDisplay();
          // Le tour lancé sur le poste n'a pas abouti (F-53 / SF-53-02) : le guide le dit et propose
          // d'aller vérifier la machine, plutôt que de laisser l'étape muette.
          this.guide.markTurnFailed();
          // Retire le message utilisateur optimiste : rien n'a été persisté côté serveur. SAUF s'il
          // est devenu une précision, ou s'il a déjà mené à un tour de suite (F-84 / SF-84-06) :
          // la gateway l'a alors persisté, et le retirer mentirait sur le fil.
          if (!joined && !followedUp) {
            this.messages.update((current) => current.filter((m) => m.id !== userItem.id));
          }
          // F-161 / SF-161-01 : la porte du runner n'est pas une panne — c'est un refus décidé,
          // et l'utilisateur seul sait si sa question touche vraiment la machine. On lui rend le
          // geste plutôt qu'un simple constat.
          if (RUNNER_DOOR_CODES.includes(code)) {
            this.offerAskAnyway(id, content, code, reason, teams);
          } else {
            this.notifyError(this.streamErrorMessage(code));
          }
          this.flushDeferredPrecisions(id);
        }),
      // Le flux d'émission s'est refermé SANS réponse finale (F-131 / SF-131-01) : le serveur a
      // peut-être fini alors que le transport est tombé. On tente un rattrapage, puis, à défaut,
      // l'état honnête « réponse non reçue » — jamais le spinner sans fin.
      onClosed: () => this.zone.run(() => this.onTurnStreamClosed(id, generation)),
      // Le suivi par fenêtres a ABANDONNÉ (F-84 / SF-84-04) : rien ne tourne côté serveur et le
      // flux retenu n'a rien livré. Sans ce filet (F-131), l'écran restait en spinner ; désormais
      // il bascule sur « réponse non reçue — Rejouer ? ».
      onIdle: () => this.zone.run(() => this.showUnanswered(generation)),
    });
    // F-169 / SF-169-02 : les dépôts joints à CE message (première demande du tour) partent avec la
    // requête ; le backend les associe exactement à ce message. Une précision (steer) n'en porte pas.
    // F-301 / SF-301-03 : les sujets cochés au lancement de la routine, s'il y en a pour cette phrase.
    const subjects = this.takePendingSubjects(id, content);
    if (subjects) {
      void this.atelier.streamChat(id, content, handlers, this.mode(), force, attachments.ids,
        this.chatLane(), this.splitPane() !== null, null, null, false, continuation, teams?.id ?? null, subjects);
    } else {
      void this.atelier.streamChat(id, content, handlers, this.mode(), force, attachments.ids,
        this.chatLane(), this.splitPane() !== null, null, null, false, continuation, ...teamsArg(teams));
    }
    // Si la prise en main n'arrive pas, un proxy retient le flux : on suit le tour par fenêtres, EN
    // PLUS du flux d'origine — qui garde la fin du tour s'il est relâché le premier.
    this.armStreamProbe(id, handlers);
  }

  /**
   * Recopie les étapes de la boucle maison dans la transcription terminal (F-39 / SF-39-08).
   *
   * <p>Les deux flux de l'Atelier n'ont pas la même forme ; c'est ici qu'ils se rejoignent, pour que
   * les acquis §4 de F-30 — commande puis sortie, repli des sorties longues, ligne vivante,
   * transcription conservée — valent des deux côtés.</p>
   */
  private mirrorLocalSteps(): void {
    const steps = this.streaming()?.steps ?? [];
    this.execStreaming.update((current) =>
      // Les blocs riches reçus pendant ce tour sont replacés à l'endroit où ils sont arrivés
      // (F-89 / SF-89-03) : entre les commandes qui les précèdent et celles qui les suivent.
      current
        ? { ...current, blocks: withCards(chatStepsToBlocks(steps), this.cardsOfTurn) }
        : current,
    );
  }

  /**
   * Rend la COMPACTION visible (F-162 / SF-162-03). Pendant : une barre indéterminée (`compacting`).
   * Après : la barre s'éteint et, si des tours ont été résumés, un marqueur « Conversation compactée ·
   * N tours résumés » est rangé comme une carte — il survit au recalcul des blocs et reste dans le fil.
   * Rien à résumer (`summarizedTurns === 0`) ⇒ la barre disparaît sans marqueur.
   */
  private applyCompaction(event: AtelierCompactionEvent): void {
    this.execStreaming.update((current) =>
      current ? { ...current, compacting: event.running } : current,
    );
    if (!event.running && event.summarizedTurns > 0) {
      this.cardsOfTurn = [
        ...this.cardsOfTurn,
        {
          afterSteps: this.streaming()?.steps.length ?? 0,
          block: compactionMarkerBlock(event.summarizedTurns),
        },
      ];
      this.mirrorLocalSteps();
    }
  }

  /**
   * Rend le RAPPEL visible (F-162 / SF-162-03) : « Détail rappelé · tour N », rangé comme une carte à
   * la suite de l'étape « Recherche dans l'historique… ». Sans repère, rien n'est posé.
   */
  private applyRecalled(event: AtelierRecallEvent): void {
    if (!event.repere) {
      return;
    }
    this.cardsOfTurn = [
      ...this.cardsOfTurn,
      {
        afterSteps: this.streaming()?.steps.length ?? 0,
        block: recallMarkerBlock(event.repere),
      },
    ];
    this.mirrorLocalSteps();
  }

  /**
   * Blocs riches reçus pendant le tour en cours (F-89 / SF-89-02), avec le nombre d'étapes déjà
   * relayées quand chacun est arrivé. Vidé à chaque envoi : un compte rendu appartient à son tour.
   */
  private cardsOfTurn: { afterSteps: number; block: AtelierTerminalBlock }[] = [];

  /**
   * Pose la réponse d'un tour dans le fil, avec sa transcription et son coût. Appelé à la fin d'un
   * tour lancé ici, et au `done` qui précède un tour de suite (F-84 / SF-84-06).
   */
  private appendTurnReply(done: AtelierStreamDone): void {
    // La transcription est reprise dans le tour final : sans cela, tout ce qui a défilé
    // pendant le tour disparaîtrait de l'écran (acquis F-30 SF-30-02).
    const transcript = this.execStreaming()?.blocks ?? [];
    // F-210 / SF-210-03 : les questions du tour restent sur la réponse.
    const questionsOfTurn = this.execStreaming()?.questions;
    // F-304 / SF-304-03 : le contrôle des faits des messages prêts à partir.
    const factChecks = normalizeFactChecks(done.factCheck);
    // La durée est relevée par le backend (F-39 / SF-39-15) ; le chronomètre d'écran sert de
    // repli quand le champ manque — un backend antérieur ne l'émet pas.
    const elapsed = done.activeSeconds ?? this.execElapsedSeconds();
    // Consommation à zéro = relevé manqué : on n'affiche alors aucun chiffre, plutôt qu'un
    // « 0 token » qui passerait pour une mesure (même règle qu'un relevé manqué côté agent,
    // F-30 SF-30-05).
    const tokens = (done.inputTokens ?? 0) + (done.outputTokens ?? 0);
    this.messages.update((current) => [
      ...current,
      {
        id: done.messageId,
        role: 'ASSISTANT',
        content: done.reply,
        actions: done.actions ?? [],
        terminal: transcript.length > 0 ? transcript : undefined,
        // Ce qu'a coûté le tour (acquis §4 n°6, SF-30-05) : la boucle maison ne le relevait
        // pas, si bien que l'acquis ne valait pas sur le moteur qui exécute réellement.
        // `amount` n'est POSÉ que s'il existe : une clé à `undefined` n'est pas la même chose
        // qu'une clé absente — pour l'égalité stricte comme pour qui relit l'objet.
        cost: tokens > 0
          ? { elapsedSeconds: elapsed, tokens, ...(done.costEur ? { amount: done.costEur } : {}) }
          : undefined,
        // Plafond de consommation de CE message atteint (F-39 / SF-39-15) : le travail est
        // conservé, et l'écran le dit — un arrêt au milieu sans explication serait le pire
        // des deux mondes.
        budgetReached: done.budgetReached === true,
        // F-192 / SF-192-02 : les suites proposées par l'agent, sous la réponse.
        ...(done.nextSteps && done.nextSteps.length > 0 ? { nextSteps: done.nextSteps } : {}),
        // F-196 / SF-196-02 : l'avancement du chantier guidé ouvert, avec les suites.
        ...(done.nextStepsChantier ? { nextStepsChantier: done.nextStepsChantier } : {}),
        ...(questionsOfTurn ? { questions: questionsOfTurn } : {}),
        ...(factChecks.length > 0 ? { factChecks } : {}),
      },
    ]);
  }

  /** Retire tout ce qui est vivant à l'écran : chronomètre, ligne vivante, invite d'autorisation. */
  private endTurnDisplay(): void {
    this.stopExecTimer();
    this.streaming.set(null);
    this.execStreaming.set(null);
    // Plus rien n'attend de décision : une invite restée à l'écran serait un piège.
    this.clearPendingConfirmation();
    // Idem pour une question : le tour est fini, plus rien ne l'attend (F-164 / SF-164-02).
    this.clearPendingQuestion();
  }

  // ---------------------------- F-84 / SF-84-06 : un message pendant un tour devient une précision

  /**
   * Précisions refusées faute de tour vivant (`409 no_live_turn`) : le tour venait de rendre sa
   * réponse. Elles partent comme **un** message dès que l'écran voit la fin du tour — jamais perdues.
   */
  private deferredPrecisions: { itemId: string; content: string; continuation: boolean;
    teams?: TeamsCard | null }[] = [];

  /** Numéro local des précisions : deux dépôts dans la même milliseconde restent distincts. */
  private precisionSeq = 0;

  /** Ce que font toutes les vues d'un tour des événements de précision. */
  private steerHandlers(): Pick<AtelierStreamHandlers,
    'onSteerQueued' | 'onSteerApplied' | 'onSteerFollowUp' | 'onSteersDropped'> {
    return {
      onSteerQueued: (queued) =>
        this.zone.run(() => {
          if (!this.bindPrecision(queued)) {
            this.addPrecision(queued);
          }
        }),
      onSteerApplied: (applied) =>
        this.zone.run(() =>
          this.updatePrecision(applied.steerId, (steer) => ({
            ...steer, status: 'applied', step: applied.step,
          })),
        ),
      onSteerFollowUp: (followUp) =>
        this.zone.run(() =>
          this.updatePrecision(followUp.steerId, (steer) => ({ ...steer, status: 'followup' })),
        ),
      onSteersDropped: (dropped) =>
        this.zone.run(() => {
          for (const steerId of dropped.steerIds) {
            this.updatePrecision(steerId, (steer) => ({ ...steer, status: 'dropped' }));
          }
        }),
    };
  }

  /**
   * Rattache l'annonce d'une précision à celle déjà affichée : par identifiant, ou — l'annonce du
   * tour pouvant précéder la réponse HTTP — à la première précision en attente du même texte encore
   * sans identifiant. Rend `false` si aucune ne correspond.
   */
  private bindPrecision(queued: AtelierSteerQueued): boolean {
    const items = this.messages();
    if (items.some((m) => m.steer?.steerId === queued.steerId)) {
      return true;
    }
    const waiting = items.find(
      (m) => m.steer && m.steer.steerId === null && m.content === queued.text,
    );
    if (!waiting) {
      return false;
    }
    this.setPrecisionId(waiting.id, queued.steerId);
    return true;
  }

  /**
   * Affiche une précision déposée ailleurs — un autre onglet, ou avant ce rebranchement. Pas si le
   * même texte figure déjà parmi les demandes du tour en cours : relue de l'historique, elle a été
   * persistée, donc prise en compte.
   */
  private addPrecision(queued: AtelierSteerQueued): void {
    const items = this.messages();
    for (let i = items.length - 1; i >= 0 && items[i].role === 'USER'; i--) {
      if (items[i].content === queued.text) {
        return;
      }
    }
    this.messages.update((current) => [
      ...current,
      {
        id: `steer-${queued.steerId}`,
        role: 'USER',
        content: queued.text,
        actions: [],
        steer: { steerId: queued.steerId, status: 'pending' },
      },
    ]);
  }

  /** Fait de ce message une précision en attente, portant cet identifiant. */
  private markAsPrecision(itemId: string, steerId: string): void {
    this.messages.update((current) =>
      current.map((m) => (m.id === itemId ? { ...m, steer: { steerId, status: 'pending' } } : m)),
    );
  }

  /** Pose l'identifiant rendu par la gateway, sans jamais écraser celui déjà connu. */
  private setPrecisionId(itemId: string, steerId: string): void {
    this.messages.update((current) =>
      current.map((m) =>
        m.id === itemId && m.steer && m.steer.steerId === null
          ? { ...m, steer: { ...m.steer, steerId } }
          : m,
      ),
    );
  }

  private updatePrecision(
    steerId: string,
    change: (steer: AtelierSteerState) => AtelierSteerState,
  ): void {
    this.messages.update((current) =>
      current.map((m) => (m.steer?.steerId === steerId ? { ...m, steer: change(m.steer) } : m)),
    );
  }

  /**
   * L'envoi a rejoint un tour qui tournait déjà (F-84 / SF-84-06) : l'écran se met en tour, comme
   * pour un rebranchement — le rejeu qui suit reconstruit ce qui a été fait.
   */
  private joinRunningTurn(startedAt: number): void {
    this.markTurnHeard(false);
    this.submitting.set(true);
    this.streaming.set({ steps: [], text: '' });
    this.execStreaming.set({ status: '', blocks: [], text: '', tokens: null, plan: [], accepted: true });
    this.cardsOfTurn = [];
    this.startExecTimer();
    if (startedAt > 0) {
      this.execElapsedSeconds.set(Math.max(0, Math.round((Date.now() - startedAt) / 1000)));
    }
  }

  /** Le tour de suite part : ligne vivante neuve, chronomètre relancé, terminal toujours en tour. */
  private reopenForFollowUp(): void {
    this.clearPendingConfirmation();
    this.clearPendingQuestion();
    this.submitting.set(true);
    this.streaming.set({ steps: [], text: '' });
    this.execStreaming.set({ status: '', blocks: [], text: '', tokens: null, plan: [], accepted: true });
    this.cardsOfTurn = [];
    this.startExecTimer();
  }

  /** Envoie comme un message les précisions arrivées après la fin du tour ; rien s'il en tourne un. */
  private flushDeferredPrecisions(id: string): void {
    if (this.deferredPrecisions.length === 0 || this.submitting()) {
      return;
    }
    const deferred = this.deferredPrecisions;
    this.deferredPrecisions = [];
    const ids = new Set(deferred.map((d) => d.itemId));
    this.messages.update((current) => current.filter((m) => !ids.has(m.id)));
    // F-282 / SF-282-04 : une précision différée marquée « suite » repart comme message marqué.
    this.startTurn(id, deferred.map((d) => d.content).join('\n\n'), false, undefined,
      deferred.some((d) => d.continuation),
      // F-285 / SF-285-02 : une précision différée qui portait une carte Teams la garde (déjà envoyée : rattachée).
      deferred.find((d) => d.teams)?.teams ?? null);
  }

  /**
   * Le refus de la porte du runner (F-161 / SF-161-01), avec l'échappatoire à portée de clic. La
   * raison vient du serveur : elle nomme le poste et l'ancienneté de son dernier signe, ce qu'un
   * code seul ne pourrait pas dire.
   */
  private offerAskAnyway(id: string, content: string, code: string, reason?: string,
      teams: TeamsCard | null = null): void {
    const message = reason && reason.trim() ? reason : this.streamErrorMessage(code);
    this.snackBar
      .open(message, 'Demander quand même', { duration: 12000, panelClass: 'snack-error' })
      .onAction()
      // F-285 / SF-285-02 : la carte Teams déjà envoyée se rattache au renvoi (rien n'est consommé deux fois).
      .subscribe(() => this.startTurn(id, content, true, undefined, false, teams));
  }

  /** Traduit un code d'erreur de flux en message utilisateur lisible (SF-28-05). */
  private streamErrorMessage(code: string): string {
    switch (code) {
      case 'runner_offline':
        return "Le poste de ce projet ne répond plus : aucun tour ne pourrait y exécuter de commande.";
      case 'runner_missing_capability':
        return "Le runner de ce poste ne déclare pas les capacités nécessaires à ce tour.";
      case 'runner_unresponsive':
        // SF-161-04 : le poste PARLE encore (son battement est frais) mais ne TRAVAILLE plus —
        // la distinction est utile, elle oriente vers un redémarrage plutôt que vers l'attente.
        return "Le poste de ce projet répond encore mais n'exécute plus rien : relancez son runner.";
      case 'too_many_steers':
        // SF-121-11 : le refus vient du VOLUME en attente, pas du nombre de précisions — au-delà
        // de dix, elles se fondent dans la dernière au lieu d'être refusées.
        return 'Trop de texte en attente pour ce message ; laissez-le avancer.';
      case 'quota_exceeded':
        return 'Quota de consommation atteint. Rachetez des tokens ou attendez la prochaine période.';
      case 'workspace_not_found':
        return 'Projet introuvable.';
      case 'provider_unavailable':
      case 'provider_error':
        return 'Le service IA est momentanément indisponible.';
      default:
        return "Le message n'a pas pu être envoyé. Veuillez réessayer.";
    }
  }

  /**
   * Demande l'interruption du run en cours (F-32 / SF-32-02). Sans confirmation : l'action est
   * réversible (on renvoie un message) et l'urgence est le motif même du bouton.
   *
   * <p>L'arrêt est <b>asynchrone</b> — la session s'arrête à une frontière sûre côté fournisseur —
   * donc rien n'est retiré de l'écran ici : c'est le `done` du flux en cours qui clôt le tour, marqué
   * comme interrompu.</p>
   */
  interruptRun(): void {
    // Un seul bouton « Interrompre » à l'écran (F-39 / SF-39-08) : c'est le moteur qui décide à qui
    // la demande s'adresse. Les deux chemins existent déjà et n'ont pas la même destination.
    if (this.localEngine()) {
      this.interruptLocalRun();
      return;
    }
    const id = this.activeWorkspaceId();
    if (!id || !this.submitting() || this.interrupting()) {
      return;
    }
    this.interrupting.set(true);
    this.atelier.interruptAgentSession(id).subscribe({
      next: () =>
        this.snackBar.open('Interruption demandée : arrêt en cours…', 'Fermer', { duration: 4000 }),
      error: (err: unknown) => {
        this.interrupting.set(false);
        this.notifyError(this.interruptErrorMessage(err));
      },
    });
  }

  /**
   * Interrompt le tour de la **boucle maison** en cours (F-38 / SF-38-07). Utile surtout en cible
   * `RUNNER`, où une commande peut tourner plusieurs minutes sur la machine de l'utilisateur : sans
   * ce bouton, la seule sortie serait de fermer l'onglet en laissant la commande derrière soi.
   */
  interruptLocalRun(): void {
    const id = this.activeWorkspaceId();
    if (!id || !this.submitting() || this.interrupting()) {
      return;
    }
    this.interrupting.set(true);
    this.atelier.interruptChat(id, this.chatLane()).subscribe({
      next: () => {
        this.interrupting.set(false);
        this.snackBar.open('Interruption demandée : arrêt en cours…', 'Fermer', { duration: 4000 });
      },
      error: (err: unknown) => {
        this.interrupting.set(false);
        this.notifyError(this.interruptErrorMessage(err));
      },
    });
  }

  /** Traduit l'échec d'une demande d'interruption en message lisible (F-32 / SF-32-02). */
  private interruptErrorMessage(err: unknown): string {
    if (err instanceof HttpErrorResponse) {
      if (err.status === 409) {
        return "Aucune exécution en cours à interrompre.";
      }
      if (err.status === 404) {
        return 'Projet introuvable.';
      }
    }
    return "L'interruption n'a pas pu être transmise. Veuillez réessayer.";
  }

  /**
   * Affiche la demande d'autorisation posée par l'agent (F-33 / SF-33-03). L'invite vit **dans le
   * flux**, là où l'utilisateur regarde déjà défiler la sortie : une modale masquerait précisément
   * les commandes précédentes, qui sont ce qui permet de juger.
   */
  private showConfirmation(request: AtelierConfirmRequest, source: AtelierEngine): void {
    // « Toujours autoriser cette commande » (F-121 / SF-121-02-FE) : le drapeau vient de la
    // gateway. L'aparté `confirm_state` (SF-84-03) ne le porte pas — quand il arrive pour LA MÊME
    // demande, on conserve ce qu'on sait déjà d'elle plutôt que de faire disparaître le bouton.
    // Demande inconnue sans drapeau ⇒ faux : repli sûr, aucune règle persistante proposée à tort.
    const known = this.pendingConfirmation();
    const allowAlwaysOffered = request.allowAlwaysOffered === true
      || (request.allowAlwaysOffered === undefined
        && known?.toolUseId === request.toolUseId
        && known.allowAlwaysOffered === true);
    this.pendingConfirmation.set({
      toolUseId: request.toolUseId,
      tool: request.tool,
      detail: request.detail,
      source,
      answering: false,
      denying: false,
      reason: '',
      // Le délai vient de la gateway (F-47 / SF-47-02), il n'est jamais deviné ici : le coder en
      // dur ferait mentir l'écran le jour où la configuration change.
      deadline: request.timeoutMs ? Date.now() + request.timeoutMs : null,
      timeoutMs: request.timeoutMs ?? null,
      allowAlwaysOffered,
    });
    this.startConfirmationCountdown();
    // F-153 / SF-153-01 — Transition critique : le silence vaut refus (timeoutMs). Si l'onglet est
    // caché, l'onglet s'allume (« Autorisation demandée ») pour ne pas laisser expirer sans le voir.
    this.tabAlert.signalAwaitingAuthorization();
    // F-217 / SF-217-03 : une NOUVELLE demande sonne (rejouée à 30 s si elle attend encore) ; l'aparté
    // `confirm_state` de la même demande ne re-sonne pas.
    if (known?.toolUseId !== request.toolUseId) {
      this.sound.actionRequired(`confirm:${request.toolUseId}`);
    }
    this.nudgeRender();
  }

  /**
   * Retire l'invite **et** arrête son compte à rebours (F-47 / SF-47-02). Un seul point de sortie :
   * l'invite disparaît de sept endroits (décision, expiration, fin de tour, erreur, coupe-circuit),
   * et un minuteur oublié à l'un d'eux décompterait dans le vide.
   */
  private clearPendingConfirmation(): void {
    const pending = this.pendingConfirmation();
    if (pending) {
      this.sound.settle(`confirm:${pending.toolUseId}`);
    }
    this.pendingConfirmation.set(null);
    this.stopConfirmationCountdown();
  }

  /**
   * Démarre (ou redémarre) le compte à rebours de la demande en attente (F-47 / SF-47-02). Sans
   * délai annoncé, aucun minuteur n'est lancé : l'écran préfère se taire qu'inventer un chiffre.
   */
  private startConfirmationCountdown(): void {
    this.stopConfirmationCountdown();
    const deadline = this.pendingConfirmation()?.deadline ?? null;
    if (deadline === null) {
      return;
    }
    this.confirmationRemainingMs.set(Math.max(0, deadline - Date.now()));
    this.confirmationTimer = setInterval(() => {
      this.zone.run(() => {
        const current = this.pendingConfirmation()?.deadline ?? null;
        if (current === null) {
          this.stopConfirmationCountdown();
          return;
        }
        const remaining = Math.max(0, current - Date.now());
        this.confirmationRemainingMs.set(remaining);
        if (remaining === 0) {
          // Plus rien à décompter, mais « Le délai est écoulé » reste affiché : la résolution du
          // serveur suit d'un instant et c'est elle qui retirera l'invite.
          this.clearConfirmationTimer();
        }
        // Le flux se tait pendant toute l'attente : sans forçage, le compte à rebours ne serait
        // pas plus peint que l'invite elle-même (même cause qu'en SF-47-01).
        this.nudgeRender();
      });
    }, 1000);
  }

  /** Arrête le compte à rebours ; idempotent (décision prise, nouvelle demande, écran fermé). */
  private stopConfirmationCountdown(): void {
    this.clearConfirmationTimer();
    this.confirmationRemainingMs.set(null);
  }

  /** Coupe le minuteur sans effacer le temps affiché — utile à l'échéance, où « 0 » veut dire quelque chose. */
  private clearConfirmationTimer(): void {
    if (this.confirmationTimer !== null) {
      clearInterval(this.confirmationTimer);
      this.confirmationTimer = null;
    }
  }

  /**
   * Force un cycle de rendu (F-47 / SF-47-01).
   *
   * <p><b>Pourquoi.</b> Le flux <b>se tait</b> juste après une demande d'autorisation : le serveur
   * attend la décision, donc plus aucune microtâche ne survient — et Angular, en mode zone, ne relit
   * les gabarits qu'à la fin d'un lot de microtâches. Mesuré en production : le signal est bien
   * positionné, mais le gabarit n'est pas relu (1297 lectures avant le {@code set}, 1297 après,
   * 1298 dès qu'un {@code tick()} est forcé). L'invite était donc émise, reçue, posée… et jamais
   * peinte, jusqu'à ce qu'un autre événement passe par là. C'est le seul événement du flux suivi
   * d'un silence : tous les autres sont suivis d'un événement dont la lecture relance le rendu.</p>
   *
   * <p><b>Deux passes</b> (F-47 / SF-47-03). La passe synchrone peint dans le cas courant. Elle
   * peut cependant être <b>refusée</b> — {@code ApplicationRef.tick()} lève quand un cycle tourne
   * déjà — ou n'avoir <b>rien repeint</b> ; rien ne distingue de l'extérieur un succès d'un no-op.
   * Le pari d'origine (« le cycle qui tourne lira le signal de toute façon ») ne tient que s'il n'a
   * pas déjà traversé cette vue : s'il l'a fait, plus rien ne repeint et le flux se tait pour deux
   * minutes. Une seconde passe est donc programmée sur la <b>macrotâche</b> suivante — une
   * macrotâche ne peut pas s'imbriquer dans un cycle en cours, elle n'est donc jamais refusée pour
   * cette raison, et elle rend en prime la zone instable, ce qui déclenche un cycle de plus.</p>
   */
  private nudgeRender(): void {
    this.runRenderCycle();
    if (this.renderNudgeRetry !== null) {
      // Une reprise est déjà en vol : deux demandes rapprochées (invite puis compte à rebours) ne
      // doivent pas empiler deux cycles pour le même repaint.
      return;
    }
    this.renderNudgeRetry = setTimeout(() => {
      this.renderNudgeRetry = null;
      this.runRenderCycle();
    });
  }

  /** Une passe de rendu, dont l'échec ne remonte jamais à l'utilisateur (F-47 / SF-47-01). */
  private runRenderCycle(): void {
    try {
      this.appRef.tick();
    } catch {
      // Cycle déjà en cours (tick ré-entrant) : rien à forcer maintenant. Surtout, l'invite est
      // posée — la faire échouer ici serait pire que le défaut qu'on corrige. La reprise
      // programmée sur la macrotâche suivante repassera, elle, hors de tout cycle.
    }
  }

  /** Annule la reprise de rendu en attente ; idempotent. */
  private cancelRenderNudgeRetry(): void {
    if (this.renderNudgeRetry !== null) {
      clearTimeout(this.renderNudgeRetry);
      this.renderNudgeRetry = null;
    }
  }

  /**
   * Ramène l'utilisateur à la demande d'autorisation en attente (F-47 / SF-47-01) : ferme le
   * panneau superposé s'il en masque le flux, puis fait défiler l'invite dans le champ de vision.
   *
   * <p>Le rappel ne porte <b>aucun</b> bouton de décision : autoriser reste un geste pris devant la
   * commande, à côté de ce qui permet de la juger (F-33 / SF-33-03).</p>
   */
  focusPendingConfirmation(): void {
    if (this.filesExplorerOpen()) {
      this.closeFileExplorer();
    }
    // Le terminal est peut-être resté masqué : laisser le gabarit se recomposer avant de défiler.
    setTimeout(() => this.terminalView?.revealPendingAsk());
  }

  /**
   * Retire l'invite quand la demande a été tranchée — ici, dans un autre onglet, ou par expiration
   * du délai. Le refus automatique est **dit** : sans cela, l'utilisateur croirait sa décision encore
   * attendue alors que la commande a déjà été refusée.
   */
  private clearConfirmation(resolved: AtelierConfirmResolved): void {
    const pending = this.pendingConfirmation();
    if (pending && pending.toolUseId !== resolved.toolUseId) {
      return;
    }
    const timeoutMs = pending?.timeoutMs ?? null;
    this.clearPendingConfirmation();
    if (resolved.decision === 'timeout') {
      // « Commande refusée » se lisait comme un refus DU SYSTÈME — c'est exactement ce qu'a compris
      // l'utilisateur de l'incident du 2026-09-08, qui a parlé d'un problème de permissions. Rien
      // n'a été refusé : une question est restée sans réponse (F-47 / SF-47-02).
      this.snackBar.open(
        `Personne n'a répondu à la demande d'autorisation ${delayLabel(timeoutMs)} : la commande `
          + "n'a pas été exécutée.",
        'Fermer',
        { duration: 8000 },
      );
    }
    // Même silence qu'à la pose (F-47 / SF-47-01) : la résolution arrive elle aussi sans qu'aucun
    // autre événement ne suive, et sans forçage l'invite resterait affichée après coup.
    this.nudgeRender();
  }

  /** Ouvre le champ de motif : refuser tient en un clic, motiver est un second geste, facultatif. */
  startDenying(): void {
    this.pendingConfirmation.update((current) =>
      current ? { ...current, denying: true } : current);
  }

  /** Saisie du motif de refus (le composant terminal reste une vue de présentation). */
  setConfirmationReason(reason: string): void {
    this.pendingConfirmation.update((current) =>
      current ? { ...current, reason } : current);
  }

  /**
   * Répond à la demande en attente (F-33 / SF-33-03) : autorise, ou refuse avec le motif saisi — que
   * l'agent recevra, pour qu'il propose autre chose plutôt que de rester bloqué.
   *
   * <p>L'invite n'est retirée qu'à la **résolution** relayée par le flux : c'est elle qui prouve que
   * la décision est bien arrivée jusqu'à la session.</p>
   */
  answerConfirmation(allow: boolean, allowAll = false, alwaysAllowCommand = false): void {
    const id = this.activeWorkspaceId();
    const pending = this.pendingConfirmation();
    if (!id || !pending || pending.answering) {
      return;
    }
    this.sound.settle(`confirm:${pending.toolUseId}`);
    this.pendingConfirmation.set({ ...pending, answering: true });
    const reason = pending.reason.trim();
    const decision = {
      toolUseId: pending.toolUseId,
      decision: (allow ? 'allow' : 'deny') as 'allow' | 'deny',
      reason: !allow && reason.length > 0 ? reason : undefined,
      // « Tout autoriser pour ce message » (F-38 / SF-38-20) : la portée est le tour, le message
      // suivant redemandera. La clé n'est posée que si elle vaut quelque chose — un `undefined`
      // explicite alourdirait le corps envoyé pour ne rien dire.
      ...(allow && allowAll ? { allowAll: true } : {}),
      // « Toujours autoriser cette commande » (F-121 / SF-121-02-FE) : la portée n'est plus le
      // tour mais le PROJET, sans limite de durée — la gateway écrit une règle persistante. Même
      // discipline que ci-dessus : la clé n'est posée que quand le geste est celui-là.
      ...(allow && alwaysAllowCommand ? { alwaysAllowCommand: true } : {}),
    };
    // La question est la même des deux côtés, la destination non : boucle maison sur machine
    // connectée (F-38 / SF-38-08) ou session de bac à sable (F-33).
    const answer = pending.source === 'LOCAL_MACHINE'
      ? this.atelier.confirmChatToolUse(id, decision, this.chatLane())
      : this.atelier.confirmToolUse(id, decision);
    answer
      .subscribe({
        error: (err: unknown) => {
          // La demande n'est plus à trancher (déjà expirée, session close) : retirer l'invite plutôt
          // que de laisser l'utilisateur cliquer dans le vide.
          this.clearPendingConfirmation();
          this.notifyError(this.confirmErrorMessage(err));
        },
      });
  }

  /** Traduit l'échec d'une réponse d'autorisation en message lisible (F-33 / SF-33-03). */
  private confirmErrorMessage(err: unknown): string {
    if (err instanceof HttpErrorResponse) {
      if (err.status === 409) {
        return "L'exécution n'attend plus de réponse.";
      }
      if (err.status === 404) {
        return 'Projet introuvable.';
      }
      if (err.status === 502) {
        return "Votre réponse n'a pas pu être transmise : la demande n'était plus à trancher.";
      }
    }
    return "Votre réponse n'a pas pu être transmise. Veuillez réessayer.";
  }

  // -------------------------------------- F-164 / SF-164-02 : les QUESTIONS structurées

  /**
   * Affiche une question structurée posée par l'agent (F-164 / SF-164-02). Comme la porte
   * d'autorisation, l'invite vit **dans le flux** et met le tour en pause. Alimentée par
   * `question_request` (posée maintenant) et par l'aparté `question_state` (rejoué à l'attache) : si
   * la même question ({@code callId}) revient, on conserve les choix déjà commencés et on **recale**
   * seulement le compte à rebours sur le temps restant recalculé par la gateway (SF-47-02).
   */
  private showQuestion(request: AtelierQuestionRequest): void {
    const known = this.pendingQuestion();
    const sameQuestion = known?.callId === request.callId;
    this.pendingQuestion.set({
      callId: request.callId,
      questions: request.questions,
      // Un rejeu (`question_state`) d'une question déjà répondue ici ne la rouvre pas : on garde son
      // état. Sinon, c'est une question en attente, interactive.
      status: sameQuestion ? (known?.status ?? 'awaiting') : 'awaiting',
      answering: sameQuestion ? (known?.answering ?? false) : false,
      answeredHere: sameQuestion ? (known?.answeredHere ?? false) : false,
      chosenSummary: sameQuestion ? (known?.chosenSummary ?? '') : '',
      deadline: request.timeoutMs ? Date.now() + request.timeoutMs : null,
      timeoutMs: request.timeoutMs ?? null,
    });
    this.startQuestionCountdown();
    // F-153 / SF-153-01 : le silence vaut expiration. Si l'onglet est caché, on l'allume pour ne pas
    // laisser la question expirer sans la voir. F-185 / SF-185-05 : avec son vrai nom.
    this.tabAlert.signalQuestionAsked();
    // F-217 / SF-217-03 : une NOUVELLE question en attente sonne ; un rejeu de la même ne re-sonne pas.
    if (!sameQuestion && this.pendingQuestion()?.status === 'awaiting') {
      this.sound.actionRequired(`question:${request.callId}`);
    }
    this.nudgeRender();
  }

  /**
   * Retire (ou verrouille) la question quand elle a été tranchée — ici, sur un autre appareil, ou par
   * expiration. Répondue **ici** : la carte reste un instant à « répondu » avec le choix fait. Ailleurs
   * ou expirée : elle passe à un état terminal lisible, puis cède la place à la question suivante ou à
   * la fin du tour.
   */
  private clearQuestion(resolved: AtelierQuestionResolved): void {
    const pending = this.pendingQuestion();
    if (pending && resolved.callId && pending.callId !== resolved.callId) {
      return;
    }
    this.stopQuestionCountdown();
    if (pending) {
      this.sound.settle(`question:${pending.callId}`);
      const expired = resolved.status === 'timeout';
      // F-164 / SF-164-06 : au timeout, l'agent a retenu l'option recommandée — on le montre.
      const defaults = expired ? (resolved.defaults ?? []) : [];
      this.pendingQuestion.set({
        ...pending,
        status: expired ? 'expired' : 'answered',
        answering: false,
        ...(defaults.length > 0 ? { defaults } : {}),
      });
      if (expired) {
        this.snackBar.open(
          defaults.length > 0
            ? "Personne n'a répondu à la question dans le délai : le tour a repris sur l'option recommandée, décidée par défaut."
            : "Personne n'a répondu à la question dans le délai : le tour a repris sans réponse.",
          'Fermer',
          { duration: 8000 },
        );
      }
    }
    // Même silence qu'à la pose (F-47 / SF-47-01) : la résolution arrive sans qu'aucun autre événement
    // ne suive, et sans forçage la carte resterait figée dans son état d'avant.
    this.nudgeRender();
  }

  /** Retire l'invite de question **et** arrête son compte à rebours. Un seul point de sortie. */
  private clearPendingQuestion(): void {
    const pending = this.pendingQuestion();
    if (pending) {
      this.sound.settle(`question:${pending.callId}`);
    }
    this.pendingQuestion.set(null);
    this.stopQuestionCountdown();
  }

  /** Démarre (ou redémarre) le compte à rebours de la question en attente (F-47 / SF-47-02). */
  private startQuestionCountdown(): void {
    this.stopQuestionCountdown();
    const deadline = this.pendingQuestion()?.deadline ?? null;
    if (deadline === null) {
      return;
    }
    this.questionRemainingMs.set(Math.max(0, deadline - Date.now()));
    this.questionTimer = setInterval(() => {
      this.zone.run(() => {
        const current = this.pendingQuestion()?.deadline ?? null;
        if (current === null) {
          this.stopQuestionCountdown();
          return;
        }
        const remaining = Math.max(0, current - Date.now());
        this.questionRemainingMs.set(remaining);
        if (remaining === 0) {
          this.clearQuestionTimer();
        }
        this.nudgeRender();
      });
    }, 1000);
  }

  /** Arrête le compte à rebours de la question ; idempotent. */
  private stopQuestionCountdown(): void {
    this.clearQuestionTimer();
    this.questionRemainingMs.set(null);
  }

  /** Coupe le minuteur de question sans effacer le temps affiché. */
  private clearQuestionTimer(): void {
    if (this.questionTimer !== null) {
      clearInterval(this.questionTimer);
      this.questionTimer = null;
    }
  }

  /**
   * Poste la réponse à la question en attente (F-164 / SF-164-02) sur l'endpoint **isolé** existant
   * (SF-164-01), qui reprend le tour. La carte est verrouillée (`answering`) et passe à « répondu »
   * (montrant le choix fait) le temps de l'aller-retour ; la résolution relayée par le flux
   * (`question_resolved`) confirme. Un échec retire la carte plutôt que de laisser cliquer dans le vide.
   */
  submitQuestionAnswer(body: AtelierAnswerRequest): void {
    const id = this.activeWorkspaceId();
    const pending = this.pendingQuestion();
    if (!id || !pending || pending.answering || pending.status !== 'awaiting') {
      return;
    }
    this.sound.settle(`question:${pending.callId}`);
    this.pendingQuestion.set({
      ...pending,
      answering: true,
      status: 'answered',
      answeredHere: true,
      chosenSummary: this.summarizeAnswer(body),
    });
    this.nudgeRender();
    this.atelier.answerQuestion(id, body).subscribe({
      error: (err: unknown) => {
        this.clearPendingQuestion();
        this.notifyError(this.confirmErrorMessage(err));
        this.nudgeRender();
      },
    });
  }

  /** Compose un compte rendu lisible du choix fait, pour l'état « répondu » de la carte. */
  private summarizeAnswer(body: AtelierAnswerRequest): string {
    return body.answers
      .map((entry) => {
        const parts: string[] = [];
        if (entry.selected && entry.selected.length > 0) {
          parts.push(entry.selected.join(', '));
        }
        if (entry.other && entry.other.trim().length > 0) {
          parts.push(`Autre : ${entry.other.trim()}`);
        }
        const answer = parts.join(' — ') || '(sans réponse)';
        return entry.header ? `${entry.header} : ${answer}` : answer;
      })
      .join('\n');
  }

  /**
   * Bascule l'option « demander avant d'exécuter » du projet (F-33 / SF-33-01).
   *
   * <p>La politique d'outils est fixée à l'ouverture de la sandbox : quand une session tourne déjà,
   * le backend le dit (`appliesToCurrentSession: false`) et on le répète à l'utilisateur — annoncer
   * une protection qui n'est pas en vigueur serait pire que ne rien annoncer.</p>
   */
  toggleAskBeforeBash(): void {
    const id = this.activeWorkspaceId();
    if (!id || this.togglingConfirmation()) {
      return;
    }
    const enabled = !this.askBeforeBash();
    this.togglingConfirmation.set(true);
    this.atelier.setAskBeforeBash(id, enabled).subscribe({
      next: (state) => {
        this.togglingConfirmation.set(false);
        this.activeDetail.update((detail) =>
          detail ? { ...detail, askBeforeBash: state.enabled } : detail);
        this.snackBar.open(this.confirmationToggleMessage(state.enabled,
          state.appliesToCurrentSession), 'Fermer', { duration: 6000 });
      },
      error: (err: unknown) => {
        this.togglingConfirmation.set(false);
        this.notifyError(
          err instanceof HttpErrorResponse && err.status === 404
            ? 'Projet introuvable.'
            : "Le réglage n'a pas pu être enregistré. Veuillez réessayer.");
      },
    });
  }

  /**
   * Bascule la **cible d'exécution** du projet (F-38 / SF-38-06) : sandbox hébergé ⇄ ma machine.
   *
   * <p>Aucune valeur optimiste : l'écran n'affiche la nouvelle cible qu'après confirmation du
   * backend. Cette cible décide d'où l'agent lit et où il écrit — annoncer « ma machine » alors que
   * le serveur a refusé enverrait des écritures là où l'utilisateur ne les attend pas.</p>
   */
  setExecutionTarget(target: WorkspaceExecutionTarget): void {
    const id = this.activeWorkspaceId();
    if (!id || this.switchingTarget() || this.submitting() || target === this.executionTarget()) {
      return;
    }
    this.switchingTarget.set(true);
    this.atelier.setExecutionTarget(id, target).subscribe({
      next: (detail) => {
        this.switchingTarget.set(false);
        this.activeDetail.set(detail);
        this.tree.set(detail.files);
        // La cible vient de changer : le moteur en découle, on le redemande à la gateway.
        this.loadEngine(detail);
        this.syncRunnerPolling();
      },
      error: (err: unknown) => {
        this.switchingTarget.set(false);
        this.notifyError(
          err instanceof HttpErrorResponse && err.status === 404
            ? 'Projet introuvable.'
            : "La cible d'exécution n'a pas pu être changée. Veuillez réessayer.");
      },
    });
  }

  /**
   * Dépose les fichiers glissés / collés / choisis dans le terminal (F-115 / SF-115-02). Le terminal
   * est présentation seule : c'est ici que l'appel HTTP part, la progression est suivie, et les blocs
   * « fichier déposé » (ou l'échec nommé) sont poussés dans le fil.
   */
  onFilesSelected(files: File[]): void {
    const id = this.activeWorkspaceId();
    if (!id || files.length === 0 || this.depositing()) {
      return;
    }
    this.depositing.set(true);
    this.depositProgress.set(null);
    this.depositSub = this.atelier.deposit(id, files).subscribe({
      next: (event) => {
        if (event.type === HttpEventType.UploadProgress && event.total) {
          this.depositProgress.set(Math.round((event.loaded / event.total) * 100));
        } else if (event.type === HttpEventType.Response && event.body) {
          const markers: string[] = [];
          for (const file of event.body.files) {
            // F-201 / SF-201-02 : chaque pièce reçoit son marqueur, posé au curseur (voir plus bas).
            const next = nextMarker(this.mediaCounters, mediaKindOf(file.path));
            this.mediaCounters = next.counters;
            markers.push(next.marker);
            this.pushDepositNotice({
              marker: next.marker,
              id: this.depositNoticeId(),
              path: file.path,
              sizeLabel: humanFileSize(file.size),
              // F-169 / SF-169-02/03 : on retient l'id du dépôt (joint au message à l'envoi) et sa
              // taille brute (rendu de la pièce jointe dans la bulle).
              depositId: file.id,
              size: file.size,
            });
          }
          this.insertMediaMarkers(markers);
          this.finishDeposit();
        }
      },
      error: (err: unknown) => {
        this.pushDepositNotice({
          id: this.depositNoticeId(),
          error: httpErrorMessage(err, 'Le dépôt a échoué. Veuillez réessayer.'),
        });
        this.finishDeposit();
      },
    });
  }

  /** F-283 / SF-283-03 — Relève l'état du bouton « Teams » du sujet (silencieux en cas d'échec). */
  private loadTeamsUia(id: string): void {
    this.teamsUiaState.set(null);
    this.teamsHostName.set(null);
    this.teamsDeposit.set(false);
    this.teamsPending.set(null);
    // F-285 / SF-285-02 : un aperçu ou une carte d'un AUTRE sujet est abandonné (rien n'est consommé ; ses captures
    // ne repartiront pas au tour suivant de cet autre sujet).
    this.dropTeamsOf((workspaceId) => workspaceId !== id);
    this.teamsUia.subjectState(id).subscribe({
      next: (state) => {
        if (this.activeWorkspaceId() === id) {
          this.teamsUiaState.set(state.state);
          this.teamsHostName.set(state.hostName ?? null);
          this.teamsDeposit.set(state.deposit === true);
          // F-285 / SF-285-03 : les cartes du raccourci qui attendent leur validation (ouverture depuis le push).
          if (this.teamsUiaShown()) {
            this.loadTeamsPending(id);
          }
        }
      },
      error: () => this.teamsUiaState.set(null),
    });
  }

  /**
   * F-283 / SF-283-03, refait par F-285 / SF-285-02 (D1) — Le bouton « Teams » : lit la conversation ouverte sur le
   * poste du sujet et montre l'APERÇU de ce qui partira. Rien n'est inséré ni consommé avant « Ajouter » puis l'envoi.
   */
  onTeamsUiaRead(all = false, scope: TeamsUiaScope | null = null): void {
    const id = this.activeWorkspaceId();
    if (!id || this.teamsUiaBusy()) {
      return;
    }
    // Un aperçu déjà ouvert est remplacé (rien n'est consommé).
    this.dropTeamsOf((workspaceId) => workspaceId === id, true);
    if (scope === 'unread') {
      this.listTeamsUnread(id);
      return;
    }
    this.collectTeams(id, all, scope, null);
  }

  /**
   * F-299 / SF-299-02 — « Toutes mes conversations non lues », 1er temps : la LISTE, lue sans rien ouvrir dans Teams,
   * et l'annonce (Teams au premier plan ~N s). Le relevé ne part que sur « Relever » ({@link onTeamsUnreadConfirm}).
   */
  private listTeamsUnread(id: string): void {
    this.teamsUiaBusy.set(true);
    this.teamsPreview.set({ workspaceId: id, loading: true, result: null, scope: 'unread', unreadList: null });
    this.teamsUia.unreadList(id).subscribe({
      next: (unreadList) => {
        this.teamsUiaBusy.set(false);
        const open = this.teamsPreview();
        if (this.activeWorkspaceId() !== id || !open || open.workspaceId !== id || !open.loading) {
          return;
        }
        this.teamsPreview.set({ workspaceId: id, loading: false, result: null, scope: 'unread', unreadList });
      },
      error: (err: unknown) => {
        this.teamsUiaBusy.set(false);
        if (this.teamsPreview()?.workspaceId === id) {
          this.teamsPreview.set(null);
        }
        this.notifyError(httpErrorMessage(err, "Les conversations Teams non lues n'ont pas pu être listées."));
      },
    });
  }

  /** F-299 / SF-299-02 — « Relever » : le relevé part ; la liste reste pour le libellé et l'estimation. */
  onTeamsUnreadConfirm(): void {
    const id = this.activeWorkspaceId();
    const open = this.teamsPreview();
    if (!id || !open || open.workspaceId !== id || open.loading || !open.unreadList || this.teamsUiaBusy()) {
      return;
    }
    this.collectTeams(id, false, 'unread', open.unreadList);
  }

  /** La lecture (ou le relevé) puis l'aperçu ; un aperçu annulé entre-temps fait annuler la collecte revenue. */
  private collectTeams(id: string, all: boolean, scope: TeamsUiaScope | null,
      unreadList: TeamsUnreadList | null): void {
    this.teamsUiaBusy.set(true);
    this.teamsPreview.set({ workspaceId: id, loading: true, result: null, scope, unreadList });
    this.teamsUia.collect(id, all, scope).subscribe({
      next: (result) => {
        this.teamsUiaBusy.set(false);
        const open = this.teamsPreview();
        if (this.activeWorkspaceId() !== id || !open || open.workspaceId !== id || !open.loading) {
          // L'aperçu a été annulé, ou le sujet a changé pendant la lecture : on ne garde rien.
          this.teamsUia.cancel(id, result.id).subscribe({ error: () => undefined });
          return;
        }
        this.teamsPreview.set({ workspaceId: id, loading: false, result, scope, unreadList });
      },
      error: (err: unknown) => {
        this.teamsUiaBusy.set(false);
        if (this.teamsPreview()?.workspaceId === id) {
          this.teamsPreview.set(null);
        }
        this.notifyError(httpErrorMessage(err, "La conversation Teams n'a pas pu être lue."));
      },
    });
  }

  /** F-285 / SF-285-03 — relit les cartes du raccourci en attente de validation (silencieux en cas d'échec). */
  private loadTeamsPending(id: string): void {
    this.teamsUia.pending(id).subscribe({
      next: (cards) => {
        if (this.activeWorkspaceId() === id) {
          this.teamsPending.set({ workspaceId: id, cards });
        }
      },
      error: () => undefined,
    });
  }

  /**
   * F-285 / SF-285-03 (D5) — « Valider » une carte du raccourci : la gateway envoie (tour, ou précision si un tour
   * tourne), carte rattachée au message ; l'écran se rebranche sur le tour comme pour une routine lancée.
   */
  onTeamsPendingValidate(collectionId: string): void {
    const id = this.activeWorkspaceId();
    if (!id || this.teamsPendingBusy() !== null) {
      return;
    }
    this.teamsPendingBusy.set(collectionId);
    this.teamsUia.validate(id, collectionId).subscribe({
      next: (result) => {
        this.teamsPendingBusy.set(null);
        if (!result.sent) {
          this.notifyError(result.message);
          return;
        }
        this.dropPendingCard(id, collectionId);
        if (this.activeWorkspaceId() === id && !this.submitting()) {
          this.reattachTurn(id);
        }
      },
      error: (err: unknown) => {
        this.teamsPendingBusy.set(null);
        // Déjà envoyée ou écartée ailleurs (bulle du poste, autre écran) : la carte quitte la liste.
        this.dropPendingCard(id, collectionId);
        this.notifyError(httpErrorMessage(err, "La carte Teams n'a pas pu être envoyée."));
      },
    });
  }

  /** F-285 / SF-285-03 — « Écarter » (Échap) une carte du raccourci : rien n'est consommé. */
  onTeamsPendingDismiss(collectionId: string): void {
    const id = this.activeWorkspaceId();
    if (!id) {
      return;
    }
    this.dropPendingCard(id, collectionId);
    this.teamsUia.cancel(id, collectionId).subscribe({ error: () => undefined });
  }

  private dropPendingCard(workspaceId: string, collectionId: string): void {
    const pending = this.teamsPending();
    if (pending && pending.workspaceId === workspaceId) {
      this.teamsPending.set({ workspaceId, cards: pending.cards.filter((c) => c.id !== collectionId) });
    }
  }

  /** F-285 / SF-285-02 — « Ajouter » (Entrée) : la carte rejoint le message en préparation ; les captures, ses pièces. */
  onTeamsPreviewAdd(): void {
    const open = this.teamsPreview();
    const result = open?.result;
    if (!open || !result || result.newCount === 0 || !result.block) {
      return;
    }
    const markers: string[] = [];
    const noticeIds: string[] = [];
    for (const file of result.deposits ?? []) {
      const next = nextMarker(this.mediaCounters, mediaKindOf(file.path));
      this.mediaCounters = next.counters;
      // Le marqueur part RÉSOLU après le bloc (texte F-283 : « [Image #1 = chemin] ») ; la puce n'en porte pas,
      // sinon la saisie, qui ne le contient pas, la retirerait au premier caractère tapé (F-201).
      markers.push(resolvedMarker(next.marker, file.path));
      const noticeId = this.depositNoticeId();
      noticeIds.push(noticeId);
      this.pushDepositNotice({
        id: noticeId,
        path: file.path,
        sizeLabel: humanFileSize(file.size),
        depositId: file.id,
        size: file.size,
      });
    }
    this.teamsPreview.set(null);
    this.teamsAttached.set({ workspaceId: open.workspaceId, result, markers, noticeIds });
  }

  /** F-285 / SF-285-02 — « Annuler » (Échap) : l'aperçu se ferme, rien n'est consommé. */
  onTeamsPreviewCancel(): void {
    const open = this.teamsPreview();
    this.teamsPreview.set(null);
    if (open?.result) {
      this.teamsUia.cancel(open.workspaceId, open.result.id).subscribe({ error: () => undefined });
    }
  }

  /** F-285 / SF-285-02 — « Tout inclure » : tous les messages visibles, sans relire Teams. */
  onTeamsPreviewIncludeAll(): void {
    const open = this.teamsPreview();
    if (!open?.result || this.teamsPreviewBusy()) {
      return;
    }
    this.teamsPreviewBusy.set(true);
    this.teamsUia.includeAll(open.workspaceId, open.result.id).subscribe({
      next: (result) => {
        this.teamsPreviewBusy.set(false);
        if (this.teamsPreview()?.result?.id === result.id) {
          // F-298 / F-299 : la trace de la lecture (remontée, relevé) ne revient pas avec « Tout inclure » : on la garde.
          this.teamsPreview.set({ workspaceId: open.workspaceId, loading: false, scope: open.scope,
            result: { ...result, history: result.history ?? open.result?.history,
              unread: result.unread ?? open.result?.unread } });
        }
      },
      error: (err: unknown) => {
        this.teamsPreviewBusy.set(false);
        this.teamsPreview.set(null);
        this.notifyError(httpErrorMessage(err, "L'aperçu Teams n'a pas pu être élargi."));
      },
    });
  }

  /** F-285 / SF-285-02 (D3) — « Ouvrir *Y* » : l'aperçu est abandonné et le sujet habituel s'ouvre. */
  onTeamsOpenSubject(workspaceId: string): void {
    this.onTeamsPreviewCancel();
    void this.router.navigate(['/atelier', workspaceId]);
  }

  /** F-285 / SF-285-02 — la vignette de la capture s'ouvre dans l'aperçu des pièces (F-228). */
  onTeamsOpenCapture(capture: TeamsCaptureRef): void {
    this.terminalView?.openDeposit({ id: capture.id, path: capture.path, size: capture.size });
  }

  /** F-285 / SF-285-02 — la croix de la puce Teams : la carte quitte le message, rien n'est consommé. */
  onTeamsAttachedRemove(): void {
    const attached = this.teamsAttached();
    if (!attached) {
      return;
    }
    this.teamsAttached.set(null);
    this.depositNotices.update((list) => list.filter((n) => !attached.noticeIds.includes(n.id)));
    this.teamsUia.cancel(attached.workspaceId, attached.result.id).subscribe({ error: () => undefined });
  }

  /**
   * F-285 / SF-285-02 — abandonne l'aperçu et la carte des sujets désignés (changement de sujet, nouvelle lecture).
   * `keepAttached` : une nouvelle lecture du même sujet ne retire pas la carte déjà ajoutée.
   */
  private dropTeamsOf(matches: (workspaceId: string) => boolean, keepAttached = false): void {
    const open = this.teamsPreview();
    if (open && matches(open.workspaceId)) {
      this.teamsPreview.set(null);
      if (open.result) {
        this.teamsUia.cancel(open.workspaceId, open.result.id).subscribe({ error: () => undefined });
      }
    }
    const attached = this.teamsAttached();
    if (!keepAttached && attached && matches(attached.workspaceId)) {
      this.teamsAttached.set(null);
      this.depositNotices.update((list) => list.filter((n) => !attached.noticeIds.includes(n.id)));
      this.teamsUia.cancel(attached.workspaceId, attached.result.id).subscribe({ error: () => undefined });
    }
  }

  /** F-285 / SF-285-02 — le texte qui partira avec la carte ajoutée (sans la retirer de la puce). */
  private previewTeamsContent(id: string, draft: string): string {
    const attached = this.teamsAttached();
    if (!attached || attached.workspaceId !== id || !attached.result.block) {
      return draft;
    }
    const block = attached.markers.length > 0
      ? `${attached.result.block}\n${attached.markers.join(' ')}` : attached.result.block;
    return draft.length > 0 ? `${draft}\n\n${block}` : block;
  }

  /** F-285 / SF-285-02 — la carte est partie avec le message : la puce se vide (rien n'est annulé côté serveur). */
  private releaseTeamsAttached(attached: TeamsAttachment | null): void {
    if (attached && this.teamsAttached() === attached) {
      this.teamsAttached.set(null);
    }
  }

  /** Annule le dépôt en cours : la requête est interrompue et un bloc « annulé » est posé. */
  cancelDeposit(): void {
    if (!this.depositing()) {
      return;
    }
    this.depositSub?.unsubscribe();
    this.depositSub = null;
    this.pushDepositNotice({ id: this.depositNoticeId(), cancelled: true });
    this.finishDeposit();
  }

  /**
   * F-201 / SF-201-02 — Le terminal signale où était le curseur au moment du collage / glisser /
   * choix de fichier : les marqueurs s'y poseront au retour du dépôt.
   */
  onFilesCaret(caret: number): void {
    this.mediaCaret = caret;
  }

  /** Pose les marqueurs des pièces déposées à la position mémorisée du curseur (à défaut, en fin). */
  private insertMediaMarkers(markers: string[]): void {
    if (markers.length === 0) {
      return;
    }
    const result = insertAtCaret(this.draft(), this.mediaCaret, markers.join(' '));
    this.draft.set(result.draft);
    // Un second dépôt sans nouveau signal du terminal se pose juste après le précédent.
    this.mediaCaret = result.caret;
  }

  private finishDeposit(): void {
    this.depositing.set(false);
    this.depositProgress.set(null);
    this.depositSub = null;
  }

  private pushDepositNotice(notice: TerminalDepositNotice): void {
    this.depositNotices.update((list) => [...list, notice]);
  }

  /**
   * F-169 / SF-169-01 — Retrait d'une pièce jointe avant l'envoi (croix d'une puce du composer). On
   * retire la référence de l'état front UNIQUEMENT : le dépôt est « chemin uniquement » et aucun
   * endpoint backend de suppression n'existe (décision par défaut documentée dans la mini-spec).
   */
  onDepositRemove(id: string): void {
    this.depositNotices.update((list) => list.filter((notice) => notice.id !== id));
  }

  private depositNoticeId(): string {
    return `deposit-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
  }

  /**
   * Relève l'état runner du projet ouvert. **Silencieux en cas d'échec** : ce relevé se répète toutes
   * les 15 secondes, une snackbar par tentative ratée noierait l'écran. L'état retombe simplement à
   * « inconnu » et le relevé suivant corrige.
   */
  refreshRunnerStatus(): void {
    const id = this.activeWorkspaceId();
    if (!id || !this.runnerTarget()) {
      return;
    }
    this.atelier.getRunnerStatus(id).subscribe({
      next: (status) => {
        // L'état partagé d'abord (F-97 / SF-97-02) : un refus plus récent que ce relevé y reste
        // en vigueur, et la Forge suit ce que ce projet vient d'apprendre.
        this.presence.record(status.hostId, status.connected, status.lastSeenAt);
        this.runnerStatus.set(status);
        // Étape 2 du guide (F-53) : le poste est connecté quand la gateway le voit connecté.
        if (status.connected) {
          this.guide.markStep('host');
        }
        this.syncTeamsLinkPolling(status.connected);
      },
      error: () => {
        this.runnerStatus.set(null);
        this.syncTeamsLinkPolling(false);
      },
    });
  }

  /**
   * Relève l'état de la **liaison Teams** (F-87 / SF-87-03). **Silencieux en cas d'échec**, comme
   * le relevé runner : l'indicateur disparaît plutôt que d'afficher une erreur, et le relevé
   * suivant corrige. Un navigateur non lancé, lui, n'est pas un échec : c'est un **état**, et il
   * s'affiche.
   */
  refreshTeamsLink(): void {
    const id = this.activeWorkspaceId();
    if (!id || !this.runnerTarget()) {
      return;
    }
    // F-285 / SF-285-03 : le raccourci du poste a pu déposer une carte à valider pendant que l'écran est ouvert.
    if (this.teamsUiaShown()) {
      this.loadTeamsPending(id);
    }
    this.teamsLinkService.getLink(id).subscribe({
      next: (link) => this.teamsLink.set(link),
      error: () => this.teamsLink.set(null),
    });
  }

  /**
   * Le relevé Teams ne tourne que lorsqu'une machine est **connectée** : sans runner, il n'y a
   * personne pour regarder un navigateur, et l'indicateur n'aurait rien à dire.
   */
  private syncTeamsLinkPolling(runnerConnected: boolean): void {
    if (!runnerConnected) {
      this.stopTeamsLinkPolling();
      this.teamsLink.set(null);
      return;
    }
    if (this.teamsLinkTimer === null) {
      this.refreshTeamsLink();
      this.teamsLinkTimer = setInterval(
        () => this.zone.run(() => this.refreshTeamsLink()), TEAMS_LINK_POLL_MS);
    }
  }

  /** Arrête le relevé Teams ; idempotent (fermeture de projet, runner perdu, destruction). */
  private stopTeamsLinkPolling(): void {
    if (this.teamsLinkTimer !== null) {
      clearInterval(this.teamsLinkTimer);
      this.teamsLinkTimer = null;
    }
  }

  /**
   * Guide d'accueil — étape « projet » : le guide **mène à l'accueil de la Forge**, où vivent
   * désormais les deux gestes (F-72 / SF-72-04).
   *
   * <p>Il ouvrait jusqu'ici le parcours « Sur ma machine », c'est-à-dire celui qui part du
   * <b>projet</b> — le défaut même que F-72 supprime : on créait un projet en croyant déclarer un
   * client, puis on redemandait un poste. Le guide n'a rien à recopier : il conduit là où les deux
   * gestes sont, dans le bon ordre.</p>
   */
  guideCreateProject(): void {
    this.router.navigate(['/forge']);
  }

  /**
   * Guide d'accueil — étape « poste » : **mène à l'accueil de la Forge** (F-82 / SF-82-05, D7),
   * d'où l'on connecte une **machine**.
   *
   * <p>Il ouvrait jusqu'ici la mise en service depuis le projet courant. C'est précisément le
   * chemin que D7 supprime : on ne connecte pas un dossier, on connecte un poste — une fois par
   * machine, et ses projets viennent ensuite de sa carte. Le guide ne recopie rien, il conduit là
   * où le geste vit, exactement comme son étape « projet » depuis F-72 / SF-72-04.</p>
   */
  guideConnectHost(): void {
    this.router.navigate(['/forge']);
  }

  /**
   * Guide d'accueil — écrit la première demande dans la zone de saisie (F-53 / SF-53-02), sans
   * l'envoyer : l'envoi consomme des tokens, il reste le geste de l'utilisateur.
   */
  guideWriteCommand(): void {
    this.draft.set(ATELIER_GUIDE_FIRST_COMMAND);
  }

  /** Ouvre le journal d'activité de la machine (F-38 / SF-38-08, décision D11). */
  openRunnerAudit(): void {
    const id = this.activeWorkspaceId();
    if (!id) {
      return;
    }
    const data: RunnerAuditDialogData = { workspaceId: id, workspaceName: this.activeName() };
    this.dialog.open(RunnerAuditDialogComponent, { data, width: '640px', maxWidth: '95vw' });
  }

  /**
   * **Coupe-circuit** (F-38 / SF-38-08) : coupe la liaison avec la machine, révoque ses jetons et
   * ramène **tous** ses projets sur le sandbox hébergé.
   *
   * <p>Le bouton <b>reste ici</b> (F-82 / SF-82-05, D7) : c'est le geste d'urgence, et quand ça se
   * passe mal l'utilisateur est <b>dans le terminal en train de le regarder</b> — l'obliger à
   * naviguer ajouterait une étape au pire moment.</p>
   *
   * <p>Mais <b>une seule formulation</b> : sa confirmation promettait moins que ce que le geste
   * fait — ni les projets ramenés au bac à sable, ni le processus qui continue de tourner sur la
   * machine. C'est donc exactement {@code KillHostDialogComponent}, celle de la carte du poste
   * (SF-82-02), qui s'ouvre ici. Un seul composant : deux copies divergeraient à la première
   * retouche.</p>
   *
   * <p>Cette confirmation <b>nomme les projets un par un</b> — et le terminal ne connaît que le
   * sien. D'où le relevé préalable de l'aperçu des postes, et un troisième état honnête quand il
   * n'aboutit pas : liste <b>inconnue</b>, jamais « aucun projet ».</p>
   */
  killRunner(): void {
    // Le coupe-circuit vise le POSTE depuis F-48 / SF-48-01 : on ne coupe pas un dossier, on coupe
    // une machine. Sans poste rattaché, il n'y a rien à couper.
    const hostId = this.activeDetail()?.hostId ?? this.runnerStatus()?.hostId ?? null;
    if (!hostId || this.killingRunner()) {
      return;
    }
    this.killingRunner.set(true);
    this.atelier.runnerHostsOverview().subscribe({
      next: (hosts) => {
        this.killingRunner.set(false);
        const host = hosts.find((candidate) => candidate.id === hostId) ?? null;
        this.confirmKillRunner(hostId, host?.name ?? null, host?.projects ?? null);
      },
      // Le relevé a échoué : on ouvre quand même — un coupe-circuit qu'on n'atteint plus parce
      // qu'une lecture a raté serait la régression que SF-82-02 vient de corriger.
      error: () => {
        this.killingRunner.set(false);
        this.confirmKillRunner(hostId, null, null);
      },
    });
  }

  private confirmKillRunner(
    hostId: string, hostName: string | null, projects: HostProjectSummary[] | null): void {
    // Le nom est retenu MAINTENANT et porté jusqu'au message final : le geste met l'état runner à
    // `null`, et le relire ensuite rendrait « ce poste » là où on venait de nommer la machine.
    const named = hostName ?? this.activeHostName() ?? 'ce poste';
    const data: KillHostDialogData = { hostName: named, projects };
    this.dialog
      .open(KillHostDialogComponent, { data, width: '560px', maxWidth: '95vw' })
      .afterClosed()
      .subscribe((confirmed) => {
        if (confirmed === true) {
          this.performKillRunner(hostId, named);
        }
      });
  }

  private performKillRunner(hostId: string, hostName: string): void {
    this.killingRunner.set(true);
    this.atelier.killHost(hostId).subscribe({
      next: (result) => {
        this.killingRunner.set(false);
        // Le poste coupé, la gateway ramène TOUS ses projets au bac à sable ; celui qui est ouvert
        // suit, sans qu'on ait à deviner ce qu'elle a décidé pour les autres.
        const detail = this.activeDetail();
        if (detail) {
          const updated = { ...detail, executionTarget: 'SANDBOX' as const };
          this.activeDetail.set(updated);
          this.loadEngine(updated);
        }
        this.clearPendingConfirmation();
        this.clearPendingQuestion();
        this.runnerStatus.set(null);
        this.syncRunnerPolling();
        // Le MÊME message que la carte du poste (SF-82-02) : il dit ce que la gateway a
        // réellement fait, et que le runner continue de tourner sur la machine.
        this.snackBar.open(killHostSuccessMessage(hostName, result), 'Fermer', { duration: 6000 });
      },
      error: (err: unknown) => {
        this.killingRunner.set(false);
        this.notifyError(
          err instanceof HttpErrorResponse && err.status === 404
            ? "Ce poste n'existe plus."
            : "La liaison n'a pas pu être coupée. Veuillez réessayer.");
      },
    });
  }

  /** Libellé de la pastille d'état runner. « Inconnu » tant qu'aucun relevé n'a abouti. */
  runnerStatusLabel(): string {
    const status = this.displayedRunnerStatus();
    if (!status) {
      return 'État du runner inconnu';
    }
    return status.connected ? 'Runner connecté' : 'Aucun runner connecté';
  }

  /**
   * Aligne le sondage du statut runner sur la cible courante : il ne tourne qu'en cible `RUNNER`,
   * avec un projet ouvert. Ailleurs, il est arrêté et l'état effacé.
   */
  private syncRunnerPolling(): void {
    if (!this.runnerTarget() || !this.activeWorkspaceId()) {
      this.stopRunnerPolling();
      this.runnerStatus.set(null);
      return;
    }
    this.refreshRunnerStatus();
    if (this.runnerStatusTimer === null) {
      this.runnerStatusTimer = setInterval(
        () => this.zone.run(() => this.refreshRunnerStatus()), RUNNER_STATUS_POLL_MS);
    }
  }

  /**
   * Arrête le sondage ; idempotent (fermeture de projet, bascule de cible, destruction).
   *
   * <p>Le relevé de la liaison Teams s'arrête <b>avec</b> lui, ici et nulle part ailleurs : il n'a
   * de sens que quand une machine répond, et un relevé laissé tourner sur un projet quitté
   * afficherait l'état du navigateur de quelqu'un d'autre.</p>
   */
  private stopRunnerPolling(): void {
    if (this.runnerStatusTimer !== null) {
      clearInterval(this.runnerStatusTimer);
      this.runnerStatusTimer = null;
    }
    this.stopTeamsLinkPolling();
    this.teamsLink.set(null);
  }

  /** Message de bascule : dit franchement quand le réglage ne vaut que pour la prochaine sandbox. */
  private confirmationToggleMessage(enabled: boolean, appliesNow: boolean): string {
    const state = enabled
      ? 'Validation activée : Claude demandera avant chaque commande.'
      : 'Validation désactivée : Claude exécutera sans demander.';
    return appliesNow
      ? state
      : `${state} Prend effet à la prochaine sandbox — réinitialisez pour l'appliquer maintenant.`;
  }

  /**
   * Réinitialise la sandbox du workspace (F-30 SF-30-06). L'action ne détruit aucun fichier du
   * projet, mais elle jette un environnement qui a pu coûter plusieurs minutes d'installation : la
   * confirmation dit explicitement ce qui est perdu et ce qui est conservé.
   */
  resetSandbox(): void {
    const id = this.activeWorkspaceId();
    if (!id || this.submitting()) {
      return;
    }
    const data: ConfirmDialogData = {
      title: 'Réinitialiser la sandbox',
      message:
        "L'environnement d'exécution (dépendances installées, état des processus) sera perdu. "
        + 'Les fichiers de votre projet sont conservés. Le prochain message repartira d\'un '
        + 'environnement neuf.',
      confirmLabel: 'Réinitialiser',
    };
    this.dialog
      .open(ConfirmDialogComponent, { data, width: '420px' })
      .afterClosed()
      .subscribe((confirmed) => {
        if (confirmed) {
          this.atelier.resetAgentSession(id).subscribe({
            next: () => this.snackBar.open('Sandbox réinitialisée.', 'Fermer', { duration: 4000 }),
            error: (err: unknown) =>
              this.notifyError(
                err instanceof HttpErrorResponse && err.status === 404
                  ? 'Projet introuvable.'
                  : "La sandbox n'a pas pu être réinitialisée. Veuillez réessayer.",
              ),
          });
        }
      });
  }

  /**
   * Envoie le message courant en mode **Terminal** (SF-28-11) : relaie l'état de session, les étapes
   * d'outils (bash, tests…) et le commentaire au fil de l'eau, puis ajoute la réponse finale et la
   * liste des fichiers modifiés, et rafraîchit l'arborescence. Le flux tourne hors zone Angular
   * (fetch) : chaque mise à jour de signal passe par {@link NgZone}. En cas d'erreur, le tour
   * utilisateur optimiste est retiré (rien n'a été persisté) et un message lisible est affiché.
   */
  private sendExec(id: string, content: string, userItem: AtelierThreadItem): void {
    this.execStreaming.set({ status: '', blocks: [], text: '', tokens: null, plan: [] });
    this.startExecTimer();

    // F-198 / SF-198-01 : la session du sujet quitté n'écrit plus dans le sujet affiché.
    void this.atelier.streamAgent(id, content, this.forThisSubject<AtelierAgentStreamHandlers>({
      onStatus: (state) =>
        this.zone.run(() => {
          this.execStreaming.update((current) => (current ? { ...current, status: state } : current));
        }),
      // Consommation relevée pendant le run (F-30 / SF-30-13) : alimente la ligne vivante.
      onProgress: (tokens) =>
        this.zone.run(() => {
          this.execStreaming.update((current) => (current ? { ...current, tokens } : current));
        }),
      onAction: (action) =>
        this.zone.run(() => {
          this.execStreaming.update((current) =>
            current ? { ...current, blocks: [...current.blocks, openBlock(action)] } : current,
          );
        }),
      onActionResult: (result) =>
        this.zone.run(() => {
          this.execStreaming.update((current) =>
            current ? { ...current, blocks: attachOutput(current.blocks, result) } : current,
          );
        }),
      onAgent: (text) =>
        this.zone.run(() => {
          this.execStreaming.update((current) =>
            current ? { ...current, text: current.text + text } : current,
          );
        }),
      onConfirmRequest: (request) => this.zone.run(() => this.showConfirmation(request, 'HOSTED_SANDBOX')),
      onConfirmResolved: (resolved) => this.zone.run(() => this.clearConfirmation(resolved)),
      onDone: (done) =>
        this.zone.run(() => {
          this.submitting.set(false);
          this.interrupting.set(false);
          // Plus rien n'attend de décision : une invite restée à l'écran serait un piège.
          this.clearPendingConfirmation();
          // La transcription est reprise dans le tour final : sans cela, tout ce qui a défilé
          // pendant le run disparaîtrait de l'écran (F-30 SF-30-02).
          const transcript = this.execStreaming()?.blocks ?? [];
          const elapsed = this.execElapsedSeconds();
          this.stopExecTimer();
          this.execStreaming.set(null);
          // Consommation à zéro = relevé manqué côté backend : on n'affiche alors aucun chiffre.
          const tokens = (done.inputTokens ?? 0) + (done.outputTokens ?? 0);
          this.messages.update((current) => [
            ...current,
            {
              id: `local-assistant-${Date.now()}`,
              role: 'ASSISTANT',
              content: done.reply,
              actions: [],
              changedFiles: done.changedFiles ?? [],
              terminal: transcript,
              cost: tokens > 0
                ? { elapsedSeconds: elapsed, tokens, ...(done.costEur ? { amount: done.costEur } : {}) }
                : undefined,
              // Le tour interrompu reste affiché : il a eu lieu et il est facturé (F-32).
              interrupted: done.interrupted === true,
              // Plafond de dépense de ce run atteint (F-36 SF-36-04) : le tour est conservé, et
              // l'écran le dit — un arrêt au milieu sans explication serait le pire des deux mondes.
              budgetReached: done.budgetReached === true,
              // Ce qui a changé dans les fichiers (F-37 SF-37-02) : replié, sous le commentaire.
              diffs: toDiffViews(done.diffs),
            },
          ]);
          // La session a pu exécuter du code et modifier des fichiers : rafraîchir l'arborescence.
          this.refreshTree(id);
        }),
      onError: (code) =>
        this.zone.run(() => {
          this.submitting.set(false);
          this.interrupting.set(false);
          this.clearPendingConfirmation();
          this.stopExecTimer();
          this.execStreaming.set(null);
          // Retire le message utilisateur optimiste : rien n'a été persisté côté serveur.
          this.messages.update((current) => current.filter((m) => m.id !== userItem.id));
          this.notifyError(this.mapAgentError(code));
        }),
    }));
  }

  /** Traduit un code d'erreur du flux Terminal en message utilisateur lisible (SF-28-11). */
  private mapAgentError(code: string): string {
    switch (code) {
      case 'forbidden':
        return "L'exécution est réservée à l'offre Gold.";
      case 'agent_disabled':
        return "L'exécution est momentanément indisponible.";
      case 'workspace_not_found':
        return 'Projet introuvable.';
      case 'credit_exhausted':
        // Limite de la plateforme, pas du compte utilisateur : réessayer n'y changerait rien.
        return "Le service d'exécution est indisponible : le crédit du fournisseur est épuisé. "
          + "Contactez l'administrateur.";
      case 'session_timeout':
        return 'La session a dépassé le temps imparti. Réessayez sur une tâche plus courte.';
      default:
        return "L'exécution a échoué. Veuillez réessayer.";
    }
  }

  /** Libellé de l'en-tête d'un bloc terminal : la commande si connue, sinon le nom de l'outil. */
  blockLabel(block: AtelierTerminalBlock): string {
    return blockLabelOf(block);
  }

  /**
   * Sortie effectivement affichée : repliée au-delà de {@link TERMINAL_COLLAPSE_LINES} lignes tant
   * que l'utilisateur ne l'a pas dépliée. La sortie est déjà bornée côté backend (SF-30-01) : ici on
   * ne perd rien, on masque.
   */
  visibleOutput(block: AtelierTerminalBlock): string {
    if (block.expanded) {
      return block.output;
    }
    return visibleOutput(block);
  }

  /** Nombre de lignes masquées par le repli ; `0` si la sortie tient sous le seuil. */
  hiddenLineCount(block: AtelierTerminalBlock): number {
    return hiddenLineCount(block);
  }

  /** Déplie/replie la sortie d'un bloc terminal (tour en cours ou tour déjà dans le fil). */
  toggleBlock(block: AtelierTerminalBlock): void {
    block.expanded = !block.expanded;
    this.execStreaming.update((current) => (current ? { ...current } : current));
    this.messages.update((current) => [...current]);
  }

  /** Durée écoulée du run, format `m:ss`. */
  execElapsedLabel(): string {
    return formatElapsed(this.execElapsedSeconds());
  }

  /** Coût d'un tour terminé : « m:ss · N tokens » (F-30 SF-30-05). */
  costLabel(cost: AtelierTurnCost): string {
    const base = `${formatElapsed(cost.elapsedSeconds)} · ${cost.tokens.toLocaleString('fr-FR')} tokens`;
    // Le montant n'arrive que pour l'administrateur (F-133 / SF-133-02) : rien à cacher ici, il
    // est simplement absent pour les autres.
    return cost.amount ? `${base} · ${cost.amount}` : base;
  }

  /** Démarre le chronomètre du run (hors zone : il ne pilote qu'un signal). */
  private startExecTimer(): void {
    this.stopExecTimer();
    this.execElapsedSeconds.set(0);
    this.execTimer = setInterval(() => {
      this.zone.run(() => this.execElapsedSeconds.update((value) => value + 1));
    }, 1000);
  }

  /** Arrête le chronomètre ; idempotent (appelé à la fin du run et à la destruction du composant). */
  private stopExecTimer(): void {
    if (this.execTimer !== null) {
      clearInterval(this.execTimer);
      this.execTimer = null;
    }
  }


  // ------------------------------------------------------- F-84 / SF-84-02 : revenir sur un tour

  /**
   * Le rebranchement en cours, s'il y en a un. L'abandonner **détache le spectateur** : depuis F-84
   * (SF-84-01), cela n'arrête plus le tour — c'était précisément le défaut.
   */
  private turnAttach: AbortController | null = null;

  /** Dernier numéro d'événement reçu : le curseur d'un éventuel rebranchement suivant. */
  private turnCursor = 0;

  /**
   * **Se rebrancher sur le tour en cours** (F-84 / SF-84-02).
   *
   * Rouvrir un projet ne relance rien : l'écran rejoue ce qu'il a manqué, puis reprend le direct.
   * Le curseur repart de zéro parce que l'écran, lui, repart de zéro — un composant recréé n'a
   * gardé aucun événement, il n'y a donc rien à ne pas rejouer.
   */
  private reattachTurn(id: string): void {
    this.detachTurn();
    // F-198 / SF-198-01 : un rebranchement n'écrit que dans le sujet qui l'a ouvert.
    const handlers = this.forThisSubject(this.attachHandlers(id, this.openTurnGate()));
    this.turnAttach = this.atelier.attachTurn(id, 0, handlers, this.chatLane());
    // Même sonde qu'à l'envoi (F-84 / SF-84-04) : l'aparté `attached` — ou `idle` — part tout de
    // suite. S'il n'arrive pas, le rebranchement est retenu : on l'abandonne pour des fenêtres.
    this.armStreamProbe(id, handlers);
  }

  /**
   * Abandonne le rebranchement, la sonde et les fenêtres. Idempotent, et sans effet sur le tour
   * lui-même.
   */
  private detachTurn(): void {
    this.stopTurnWindows();
    this.turnAttach?.abort();
    this.turnAttach = null;
  }

  // ------------------------------------------ F-84 / SF-84-04 : le direct traverse les proxys

  /** Le suivi par fenêtres en cours, s'il y en a un. */
  private turnWindows: AtelierTurnFollower | null = null;

  /** La sonde de flux retenu en attente, s'il y en a une. */
  private streamProbe: ReturnType<typeof setTimeout> | null = null;

  /** Vrai dès que le flux du tour a prouvé qu'il passe (prise en main, `attached` ou `idle`). */
  private turnHeard = false;

  /** Génération du tour suivi : un événement d'un tour précédent n'est jamais appliqué. */
  private turnGeneration = 0;

  /** Ouvre la numérotation d'un nouveau tour suivi, et rend sa génération. */
  private openTurnGate(): number {
    this.turnGeneration += 1;
    this.turnCursor = 0;
    this.turnHeard = false;
    return this.turnGeneration;
  }

  /**
   * Un événement de tour ne s'applique qu'une fois, quelle que soit la source qui le livre — le
   * flux d'origine, un rebranchement ou une fenêtre — et jamais s'il appartient à un tour précédent.
   */
  private acceptTurnSeq(generation: number, seq: number): boolean {
    if (generation !== this.turnGeneration || seq <= this.turnCursor) {
      return false;
    }
    this.turnCursor = seq;
    return true;
  }

  /**
   * Sujet dont le fil doit être relu au premier `idle` du rebranchement (F-198 / SF-198-02), ou
   * `null`. Posé à l'ouverture d'un sujet, consommé une fois.
   */
  private reloadOnIdleFor: string | null = null;

  /**
   * Retour sur un sujet (F-198 / SF-198-02) : `idle` prouve que rien ne tourne plus. L'historique
   * lu à l'ouverture a pu partir AVANT la fin d'un tour achevé pendant l'absence ; on le relit une
   * fois, avec l'arborescence, pour que l'écran soit l'état serveur — sans F5.
   */
  private reloadAfterIdle(id: string): void {
    if (this.reloadOnIdleFor !== id || !this.isDisplayed(id)) {
      return;
    }
    this.reloadOnIdleFor = null;
    this.zone.run(() => {
      this.loadHistory(id);
      this.refreshTree(id);
    });
  }

  /** Le flux passe : la sonde se tait. `started` dit en plus que la demande est prise en main. */
  private markTurnHeard(started: boolean): void {
    this.turnHeard = true;
    this.clearStreamProbe();
    if (started) {
      this.execStreaming.update((current) => (current ? { ...current, accepted: true } : current));
    }
  }

  /** Arme la sonde : sans nouvelles du flux sous {@link TURN_STREAM_PROBE_MS}, suivi par fenêtres. */
  private armStreamProbe(id: string, handlers: AtelierStreamHandlers): void {
    this.clearStreamProbe();
    const generation = this.turnGeneration;
    this.streamProbe = setTimeout(() => {
      this.streamProbe = null;
      if (this.turnHeard || generation !== this.turnGeneration || this.activeWorkspaceId() !== id) {
        return;
      }
      // Un rebranchement retenu ne livrera rien avant la fin du tour : on l'abandonne, sans quoi il
      // rejouerait tout d'un bloc — `attached` compris, qui remettrait l'écran à zéro. Le flux
      // d'émission, lui, n'a pas d'aparté : il reste ouvert, et porte la fin du tour.
      this.turnAttach?.abort();
      this.turnAttach = null;
      this.turnWindows?.stop();
      this.turnWindows = this.atelier.followTurnInWindows(id, () => this.turnCursor, handlers,
        { chantier: this.chatLane() });
    }, TURN_STREAM_PROBE_MS);
  }

  private clearStreamProbe(): void {
    if (this.streamProbe !== null) {
      clearTimeout(this.streamProbe);
      this.streamProbe = null;
    }
  }

  /** Arrête la sonde et les fenêtres ; idempotent. */
  private stopTurnWindows(): void {
    this.clearStreamProbe();
    this.turnWindows?.stop();
    this.turnWindows = null;
  }

  // -------------------------------------- F-131 / SF-131-01 : le filet « réponse non reçue / rejouer »

  /**
   * Le flux d'émission d'un tour s'est **refermé sans réponse finale** (F-131 / SF-131-01).
   *
   * <p>C'est le cas du spinner qui tournait sans fin : le transport est tombé (SSE coupé, proxy,
   * onglet réveillé) alors que le serveur avait peut-être terminé. On ne peut pas repousser dans un
   * flux mort — mais le serveur, lui, sait. On tente donc un <b>rattrapage par fenêtres</b> (F-84,
   * même endpoint, même numérotage) pour récupérer la vraie fin ; si le serveur a fini, le fil se
   * recharge normalement. S'il n'a rien de vivant (`idle`) ou si le rattrapage échoue, l'écran
   * bascule sur l'état honnête « réponse non reçue — Rejouer ? » plutôt que de rester en spinner.</p>
   */
  private onTurnStreamClosed(id: string, generation: number): void {
    // Ce n'est plus le tour courant, ou il s'est déjà conclu : rien à rattraper.
    if (generation !== this.turnGeneration || !this.submitting()) {
      return;
    }
    // Un suivi par fenêtres tourne déjà (proxy qui retient le flux, F-84 / SF-84-04) : c'est LUI qui
    // porte la fin du tour — le laisser faire évite deux rattrapages en parallèle.
    if (this.turnWindows) {
      return;
    }
    // On réutilise les handlers d'un tour rejoint (rechargement du fil sur `done`), en redirigeant
    // seulement l'abandon (`idle`) et l'erreur vers l'état honnête « réponse non reçue ».
    const recovery: AtelierStreamHandlers = {
      ...this.attachHandlers(id, generation),
      onIdle: () => this.zone.run(() => this.showUnanswered(generation)),
      onError: () => this.zone.run(() => this.showUnanswered(generation)),
    };
    this.turnWindows = this.atelier.followTurnInWindows(id, () => this.turnCursor, recovery,
      { chantier: this.chatLane() });
  }

  /**
   * Bascule l'écran sur l'état honnête **« réponse non reçue — Rejouer ? »** (F-131 / SF-131-01) :
   * on coupe le spinner et le vivant, et le message utilisateur optimiste RESTE — c'est lui qu'un
   * clic « Rejouer » re-soumettra. Garde la génération : un rattrapage tardif d'un tour déjà remplacé
   * ne bascule jamais l'écran d'un nouveau tour.
   */
  private showUnanswered(generation: number): void {
    if (generation !== this.turnGeneration) {
      return;
    }
    this.stopTurnWindows();
    this.submitting.set(false);
    this.interrupting.set(false);
    this.endTurnDisplay();
    this.unanswered.set(true);
  }

  /**
   * **Rejoue la dernière requête utilisateur** comme un nouveau tour (F-131 / SF-131-01).
   *
   * <p>Anti-doublon : si un tour est visiblement en cours ici (`submitting`), on refuse — jamais deux
   * tours en parallèle. Sinon, on interroge le serveur (`GET /chat/turn`, F-84) : le transport a pu
   * tomber alors que le tour tourne encore ; dans ce cas on se <b>rebranche</b> plutôt que d'en lancer
   * un second. Si `/turn` est injoignable, le filet rejoue quand même — mieux vaut un tour de trop
   * qu'un utilisateur coincé. Le rejeu <b>produit une nouvelle réponse</b> : il ne restaure pas le
   * tour perdu à l'identique, et l'écran le dit.</p>
   */
  replayLastRequest(): void {
    const id = this.activeWorkspaceId();
    const request = this.lastRequest;
    if (!id || !request || request.trim().length === 0) {
      return;
    }
    // Un tour tourne visiblement dans cet écran : on n'en lance jamais un second par-dessus.
    if (this.submitting()) {
      this.notifyError('Un tour est encore en cours ici. Laissez-le finir avant de rejouer.');
      return;
    }
    if (this.replaying()) {
      return;
    }
    this.replaying.set(true);
    // Vérité serveur (F-84) : le tour tourne peut-être encore alors que l'écran croit l'avoir perdu.
    this.atelier.getTurnState(id, this.chatLane()).subscribe({
      next: (state) => {
        this.replaying.set(false);
        if (state.live) {
          // On ne relance pas un second tour : on se rebranche sur celui qui tourne toujours.
          this.unanswered.set(false);
          this.snackBar.open(
            'Un tour est encore actif sur ce projet : on s’y rebranche au lieu d’en lancer un second.',
            'Fermer',
            { duration: 6000 },
          );
          this.reattachTurn(id);
          return;
        }
        this.launchReplay(id, request);
      },
      error: () => {
        // `/turn` injoignable : le filet doit fonctionner quand même — on rejoue.
        this.replaying.set(false);
        this.launchReplay(id, request);
      },
    });
  }

  /** Lance effectivement le rejeu : nouveau tour, message clair, état « réponse non reçue » effacé. */
  private launchReplay(id: string, request: string): void {
    this.unanswered.set(false);
    this.snackBar.open(
      'Nouvel envoi de votre dernière demande — cela produit une nouvelle réponse.',
      'Fermer',
      { duration: 6000 },
    );
    this.startTurn(id, request);
  }

  // -------------------------------------- F-162 / SF-162-05 : le filet HUMAIN de rappel

  /**
   * **Le filet HUMAIN de rappel** (F-162 / SF-162-05) : parfois c'est l'utilisateur qui voit, avant
   * le modèle, qu'un détail d'un échange ancien manque. Le terminal l'a signalé sous la dernière
   * réponse ; ici on **relance un tour CIBLÉ** en composant un message utilisateur qui invite
   * explicitement le modèle à appeler l'outil {@code recall} (SF-162-01) sur le sujet de la question
   * précédente, PUIS à répondre.
   *
   * <p>C'est un rappel <b>chirurgical</b>, PAS un « recharge tout l'ancien contexte » (qui recréerait
   * le coût qu'on fuit). On <b>réutilise le chemin d'envoi existant</b> ({@link #startTurn}, celui de
   * « Rejouer ») : aucun nouvel appel réseau, aucun nouvel endpoint. La consigne est un <b>message
   * utilisateur</b> — jamais un ajout volatil à la consigne système (préfixe stable, cache intact).</p>
   *
   * <p>Anti-doublon : si un tour tourne visiblement ici, on refuse — jamais deux tours en parallèle ;
   * le plafond de place borne comme pour un envoi ordinaire.</p>
   */
  requestContextRecall(): void {
    const id = this.activeWorkspaceId();
    const question = this.lastUserQuestion();
    if (!id || !question) {
      return;
    }
    if (this.submitting()) {
      this.notifyError('Un tour est encore en cours ici. Laissez-le finir avant de relancer une recherche.');
      return;
    }
    if (this.liveTerminals.limitReached()) {
      return;
    }
    // La consigne CIBLE le sujet de la question précédente et pointe l'outil `recall` : le modèle
    // retrouve le détail manquant dans l'historique durable, puis répond — sans qu'on rejoue tout.
    const prompt =
      'Il te manque peut-être un détail d\'un échange antérieur. Utilise d\'abord l\'outil recall pour '
      + `retrouver dans l'historique le contexte pertinent à ma demande précédente («${question}»), `
      + 'puis réponds.';
    this.snackBar.open(
      'Recherche du contexte pertinent dans l’historique…',
      'Fermer',
      { duration: 6000 },
    );
    this.startTurn(id, prompt);
  }

  /** La dernière question de l'utilisateur dans le fil — la question à laquelle se rattache la réponse. */
  private lastUserQuestion(): string | null {
    const items = this.messages();
    for (let i = items.length - 1; i >= 0; i -= 1) {
      const item = items[i];
      if (item.role === 'USER' && item.content.trim().length > 0) {
        return item.content.trim();
      }
    }
    return null;
  }

  /**
   * Ce que fait l'écran de ce qu'il reçoit d'un tour **déjà commencé**.
   *
   * La différence avec un tour qu'on vient de lancer tient en une chose : aucun message optimiste
   * n'a été posé ici, puisque ce tour a été demandé avant. La fin de tour **recharge donc le fil**
   * plutôt que d'y ajouter une réponse — c'est le serveur qui sait ce qui a été dit.
   */
  private attachHandlers(id: string, generation: number): AtelierStreamHandlers {
    return {
      acceptSeq: (seq) => this.acceptTurnSeq(generation, seq),
      // Les précisions du tour rejoint, déposées ici ou ailleurs (F-84 / SF-84-06).
      ...this.steerHandlers(),
      onAttached: (state) =>
        this.zone.run(() => {
          // Un aparté n'a pas de numéro : seule la génération dit qu'il appartient au tour suivi.
          if (generation !== this.turnGeneration) {
            return;
          }
          // F-198 / SF-198-02 : un tour vivant — c'est sa fin (`done`) qui relira le fil.
          this.reloadOnIdleFor = null;
          this.markTurnHeard(false);
          this.submitting.set(true);
          this.streaming.set({ steps: [], text: '' });
          // Un tour rejoint a, par définition, pris sa demande en main.
          this.execStreaming.set({
            status: '', blocks: [], text: '', tokens: null, plan: [], accepted: true,
          });
          // Le rejeu de F-84 reconstruit TOUT le tour, blocs riches compris : garder ceux d'un
          // rebranchement précédent les afficherait deux fois.
          this.cardsOfTurn = [];
          this.startExecTimer();
          // La durée vient du tour, pas de l'écran : il tourne peut-être depuis dix minutes, et
          // repartir de zéro afficherait une mesure fausse.
          if (state.startedAt > 0) {
            this.execElapsedSeconds.set(
              Math.max(0, Math.round((Date.now() - state.startedAt) / 1000)),
            );
          }
        }),
      // Rien ne tourne sur ce projet : l'écran reste tel quel. C'est l'état d'avant F-84, et il
      // n'y a rien à annoncer — un écran au repos n'est pas une anomalie.
      onIdle: () => {
        // `idle` prouve aussi que le flux passe : rien à suivre par fenêtres. Pas s'il vient d'un
        // rebranchement ABANDONNÉ (un envoi l'a remplacé) : il ferait taire la sonde du nouveau tour.
        if (generation === this.turnGeneration) {
          this.turnHeard = true;
          this.clearStreamProbe();
          this.reloadAfterIdle(id);
        }
      },
      onStarted: () => this.zone.run(() => this.markTurnHeard(true)),
      onTruncated: () =>
        this.zone.run(() =>
          this.snackBar.open(
            "Ce tour a commencé il y a un moment : seule la suite est rejouée.",
            'Fermer',
            { duration: 5000 },
          ),
        ),
      onAction: (action) =>
        this.zone.run(() => {
          this.streaming.update((current) =>
            current ? { ...current, steps: [...current.steps, action] } : current,
          );
          this.mirrorLocalSteps();
        }),
      // F-210 / SF-210-03 : les questions du tour découpé — l'instantané remplace le précédent.
      onQuestions: (questions) =>
        this.zone.run(() =>
          this.execStreaming.update((current) => (current ? { ...current, questions } : current)),
        ),
      onText: (text) =>
        this.zone.run(() => {
          this.streaming.update((current) =>
            current ? { ...current, text: current.text + text } : current,
          );
          this.execStreaming.update((current) =>
            current ? { ...current, text: current.text + text } : current,
          );
        }),
      onOutput: (chunk) =>
        this.zone.run(() => {
          this.streaming.update((current) => {
            if (!current || current.steps.length === 0) {
              return current;
            }
            const steps = [...current.steps];
            const last = steps[steps.length - 1];
            steps[steps.length - 1] = { ...last, output: (last.output ?? '') + chunk };
            return { ...current, steps };
          });
          this.mirrorLocalSteps();
        }),
      // Une autorisation demandée PENDANT l'absence est rejouée ici : c'est tout l'objet de F-84 —
      // elle n'est plus perdue avec le flux qui l'a portée.
      onConfirmRequest: (request) =>
        this.zone.run(() => this.showConfirmation(request, 'LOCAL_MACHINE')),
      onConfirmResolved: (resolved) => this.zone.run(() => this.clearConfirmation(resolved)),
      // Une QUESTION posée pendant l'absence est rejouée à l'attache via l'aparté `question_state`
      // (F-164 / SF-164-02) : un autre appareil la retrouve et peut y répondre (cross-device F-84).
      onQuestionRequest: (request) => this.zone.run(() => this.showQuestion(request)),
      onQuestionResolved: (resolved) => this.zone.run(() => this.clearQuestion(resolved)),
      onProgress: (tokens) =>
        this.zone.run(() =>
          this.execStreaming.update((current) => (current ? { ...current, tokens } : current)),
        ),
      onPlan: (steps) =>
        this.zone.run(() =>
          this.execStreaming.update((current) => (current ? { ...current, plan: steps } : current)),
        ),
      // COMPACTION VISIBLE (F-162 / SF-162-03) : barre pendant, marqueur « Conversation compactée · N »
      // après. De l'affichage seul — rien du contexte envoyé au modèle ne change.
      onCompaction: (event) => this.zone.run(() => this.applyCompaction(event)),
      // RAPPEL VISIBLE (F-162 / SF-162-03) : « Détail rappelé · tour N » après une recherche d'historique.
      onRecalled: (event) => this.zone.run(() => this.applyRecalled(event)),
      // UN BLOC RICHE posé dans le fil (F-89 / SF-89-02) : carte, moments, liste. On le range avec
      // le NOMBRE D'ÉTAPES déjà reçues — les blocs vivants sont recalculés à chaque étape, et une
      // carte simplement ajoutée serait effacée au relais suivant.
      onCard: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: cardBlock(event.toolUseId, event.card),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // UNE PAGE publiée (F-109 / SF-109-03) : rangée comme une carte, pour survivre au recalcul des blocs.
      onPage: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: pageBlock(event.toolUseId, event.page),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // LA PROPOSITION DE GOUVERNANCE (F-177 / SF-177-02) : rangée comme une carte.
      onProposal: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: proposalBlock(event.toolUseId, event.proposal),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // LES CAPTURES DE PREUVE (F-212 / SF-212-04) : rangées comme une carte.
      onProof: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: proofBlock(event.toolUseId, event.proof),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // UNE GALERIE D'IMAGES (F-278 / SF-278-02) : rangée comme une carte.
      onGallery: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: galleryBlock(event.toolUseId, event.gallery),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // UNE VIDÉO / DES SONS PUBLIÉS (F-213 / SF-213-02) : rangés comme une carte.
      onVideo: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: videoBlock(event.toolUseId, event.video),
            },
          ];
          this.mirrorLocalSteps();
        }),
      onAudio: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: audioBlock(event.toolUseId, event.audio),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // LE BESOIN DE L'APPLICATION (F-205 / SF-205-02) : rangé comme une carte.
      onAppRequest: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: besoinBlock(event.toolUseId, event.besoin),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // LA PASSATION (F-179 / SF-179-02) : rebranché, l'écran n'a pas lancé ce tour — la carte seule.
      onHandoff: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: handoffBlock(event.toolUseId, event.handoff),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // UNE CARTE D'ATTENTE (F-175 / SF-175-05) : rangée comme une carte, pour survivre au recalcul des blocs.
      onAttente: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: attenteBlock(event.toolUseId, event.attente),
            },
          ];
          this.mirrorLocalSteps();
        }),
      // UN COURRIEL mis en file (F-110 / SF-110-02) : rangé comme une carte, pour survivre au recalcul des blocs.
      onEmail: (event) =>
        this.zone.run(() => {
          this.cardsOfTurn = [
            ...this.cardsOfTurn,
            {
              afterSteps: this.streaming()?.steps.length ?? 0,
              block: emailBlock(event.toolUseId, event.email),
            },
          ];
          this.mirrorLocalSteps();
        }),
      onDone: (done) =>
        this.zone.run(() => {
          // Un tour de suite part (F-84 / SF-84-06) : la réponse est posée, le terminal reste en tour.
          if (done.followUp) {
            this.appendTurnReply(done);
            this.reopenForFollowUp();
            return;
          }
          this.stopTurnWindows();
          this.submitting.set(false);
          this.interrupting.set(false);
          this.endTurnDisplay();
          this.refreshActiveLanes(id); // F-226 / SF-226-03
          // Le fil est rechargé plutôt que complété : ce tour a été demandé avant l'ouverture de
          // cet écran, qui n'a donc aucun message optimiste à corriger.
          this.loadHistory(id);
          this.refreshTree(id);
          this.flushDeferredPrecisions(id);
        }),
      onError: () =>
        this.zone.run(() => {
          this.stopTurnWindows();
          this.submitting.set(false);
          this.interrupting.set(false);
          this.endTurnDisplay();
          this.flushDeferredPrecisions(id);
        }),
    };
  }

  /** Quitter l'écran ne doit laisser tourner ni le chronomètre, ni le sondage du statut runner. */
  ngOnDestroy(): void {
    // F-294 / SF-294-01 : quitter l'écran est un dernier passage sur le sujet affiché.
    const shown = this.activeWorkspaceId();
    if (shown) {
      this.recentSubjects.leave(shown);
    }
    // F-217 / SF-217-03 : quitter le terminal annule les rejeux de son en attente (le tour vit dans le flux).
    this.sound.settleAll();
    this.paramsSubscription?.unsubscribe();
    this.stopDraftBridge?.();
    // Quitter l'écran rend la place : un terminal qui n'est plus affiché n'est plus vivant, et
    // le hors-périmètre de F-70 est explicite — aucun agent ne travaille onglet fermé.
    this.liveTerminals.stop();
    // Quitter l'écran DÉTACHE le spectateur, et rien de plus (F-84 / SF-84-01) : le tour continue
    // côté gateway, et l'écran s'y rebranchera en revenant.
    this.detachTurn();
    this.stopExecTimer();
    this.stopRunnerPolling();
    // Un compte à rebours laissé tourner survivrait à l'écran qu'il décompte (F-47 / SF-47-02).
    this.stopConfirmationCountdown();
    // Un cycle de rendu programmé sur un écran détruit ne repeint rien (F-47 / SF-47-03).
    this.cancelRenderNudgeRetry();
  }

  /** Ouvre/ferme le panneau « Fichiers ». */
  toggleFilesPanel(): void {
    this.filesPanelOpen.update((open) => !open);
  }

  /**
   * Ouvre l'explorateur **par-dessus le terminal**, sans changer de route (F-39 / SF-39-18).
   *
   * <p>C'est tout le correctif : changer de route détruisait `AtelierComponent`, donc le flux SSE du
   * tour en cours — et une demande d'autorisation partie dans un flux mort était refusée au bout de
   * 120 s, sans que personne l'ait vue. Un paramètre de requête, lui, ne détruit rien : l'URL reste
   * partageable et le bouton « précédent » utile, sans le prix.</p>
   */
  openFileExplorer(path?: string): void {
    const id = this.activeWorkspaceId();
    if (!id) {
      return;
    }
    this.filesExplorerPath.set(path ?? null);
    this.filesExplorerOpen.set(true);
    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams: { vue: 'fichiers', path: path ?? null },
      queryParamsHandling: 'merge',
      replaceUrl: false,
    });
  }

  /** Referme le panneau et rend la main au terminal, resté monté derrière. */
  closeFileExplorer(): void {
    this.filesExplorerOpen.set(false);
    this.filesExplorerPath.set(null);
    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams: { vue: null, path: null },
      queryParamsHandling: 'merge',
    });
  }

  /**
   * Ouvre l'explorateur de fichiers sur le fichier d'instructions du projet (F-34 / SF-34-02).
   *
   * <p>Réutilise l'explorateur plutôt qu'un éditeur dédié : c'est là que le fichier s'édite déjà, et
   * un projet Git y est en lecture seule sans traitement particulier.</p>
   */
  openInstructions(): void {
    const id = this.activeWorkspaceId();
    const path = this.instructionsPath();
    if (!id || !path) {
      return;
    }
    // Même panneau que l'explorateur (F-39 / SF-39-18) : ouvrir le fichier d'instructions ne doit
    // pas non plus détruire le terminal.
    this.openFileExplorer(path);
  }

  /**
   * F-89 / SF-89-11 — bouton **Réessayer** du bloc d'échec de lecture Teams : dépose une précision
   * qui relance la lecture Teams. C'est une précision (SF-84-06), jamais un repli : la question de
   * fond n'est pas répondue depuis le projet.
   */
  retryTeamsRead(): void {
    const id = this.activeWorkspaceId();
    if (id) {
      this.steer(id, RETRY_TEAMS_READ_PRECISION);
    }
  }

  /**
   * F-89 / SF-89-11 — bouton **Chercher dans le projet à la place** : dépose la précision qui
   * **autorise** le repli sur le poste. La gateway ne répond depuis le projet qu'après ce geste, et
   * marque alors la réponse d'un bandeau « basée sur le projet, pas sur Teams ».
   */
  searchProjectInstead(): void {
    const id = this.activeWorkspaceId();
    if (id) {
      this.steer(id, SEARCH_PROJECT_INSTEAD_PRECISION);
    }
  }

  /**
   * Dépose une précision pour le tour en cours (F-39 / SF-39-19) et l'affiche aussitôt dans le fil,
   * à sa place chronologique — l'utilisateur doit voir ce qu'il vient de dire, même si l'agent ne
   * le lira qu'à l'étape suivante.
   */
  private steer(id: string, content: string, files: DepositedFileRef[] = [], continuation = false,
      teams: TeamsCard | null = null): void {
    this.draft.set('');
    this.precisionSeq += 1;
    const itemId = `local-steer-${Date.now()}-${this.precisionSeq}`;
    // F-84 / SF-84-06 : la précision dit où elle en est — en attente, jusqu'à ce que le tour la lise.
    this.messages.update((items: AtelierThreadItem[]) => [
      ...items,
      {
        id: itemId,
        role: 'USER' as const,
        content,
        actions: [],
        steer: { steerId: null, status: 'pending' },
        ...(files.length > 0 ? { files } : {}),
        // F-282 / SF-282-04 : la précision marquée « suite » le dit dans sa bulle.
        ...(continuation ? { continuation: true } : {}),
        // F-285 / SF-285-02 : la carte Teams de la précision.
        ...(teams ? { teams } : {}),
      },
    ]);
    this.atelier.steerChat(id, content, this.chatLane(), continuation, ...teamsArg(teams)).subscribe({
      next: (accepted) => this.setPrecisionId(itemId, accepted.steerId),
      error: (err: unknown) => {
        // Le tour venait de rendre sa réponse : la précision partira comme un message dès que
        // l'écran en voit la fin — ou tout de suite, s'il l'a déjà vue.
        if (err instanceof HttpErrorResponse && err.status === 409
            && (err.error as { error?: string } | null)?.error === 'no_live_turn') {
          this.deferredPrecisions.push({ itemId, content, continuation, teams });
          this.flushDeferredPrecisions(id);
          return;
        }
        this.messages.update((items) =>
          items.map((m) => (m.id === itemId && m.steer
            ? { ...m, steer: { ...m.steer, status: 'dropped' as const } }
            : m)),
        );
        this.notifyError(
          httpErrorMessage(err, "La précision n'a pas pu être transmise. Réessayez."),
        );
      },
    });
  }

  /** Charge le contenu d'un fichier dans l'aperçu éditable. */
  openFile(path: string): void {
    const id = this.activeWorkspaceId();
    if (!id) {
      return;
    }
    this.selectedFilePath.set(path);
    this.fileLoading.set(true);
    this.atelier.getFile(id, path).subscribe({
      next: (file) => {
        this.fileContent.set(file.content);
        this.fileLoading.set(false);
      },
      error: () => {
        this.fileLoading.set(false);
        this.notifyError('Impossible de charger le fichier.');
      },
    });
  }

  /** Enregistre le contenu édité du fichier sélectionné. */
  saveFile(): void {
    const id = this.activeWorkspaceId();
    const path = this.selectedFilePath();
    if (!id || !path || this.fileSaving()) {
      return;
    }
    this.fileSaving.set(true);
    this.atelier.writeFile(id, path, this.fileContent()).subscribe({
      next: () => {
        this.fileSaving.set(false);
        this.snackBar.open('Fichier enregistré.', 'Fermer', { duration: 2000 });
      },
      error: () => {
        this.fileSaving.set(false);
        this.notifyError("L'enregistrement du fichier a échoué.");
      },
    });
  }

  /** Icône Material pour une action fichier (lecture / écriture). */
  actionIcon(type: string): string {
    return type === 'write' ? 'edit' : 'visibility';
  }

  /** Libellé humain d'une action fichier. */
  actionLabel(action: AtelierAction): string {
    return action.type === 'write' ? `${action.path} modifié` : `${action.path} lu`;
  }

  /**
   * Icône Material d'une étape de streaming. Le type est une **chaîne libre** : le backend en ajoute
   * (`bash` en SF-38-07) et un type inconnu doit rester présentable, jamais déguisé en lecture.
   */
  stepIcon(type: string): string {
    switch (type) {
      case 'read':
        return 'visibility';
      case 'write':
        return 'edit';
      case 'list':
        return 'folder_open';
      case 'search':
        return 'search';
      case 'bash':
        return 'terminal';
      default:
        return 'bolt';
    }
  }

  /**
   * Libellé humain d'une étape de streaming en cours. Un type inconnu affiche son argument brut
   * plutôt qu'une étiquette fausse : mieux vaut « npm test » que « Lecture de npm test ».
   */
  stepLabel(step: AtelierStreamAction): string {
    switch (step.type) {
      case 'read':
        return `Lecture de ${step.path}`;
      case 'write':
        return `Édition de ${step.path}`;
      case 'list':
        return 'Liste des fichiers';
      case 'search':
        return `Recherche « ${step.path} »`;
      default:
        return step.path ?? step.type;
    }
  }

  private resetFilePanel(): void {
    this.selectedFilePath.set(null);
    this.fileContent.set('');
    this.fileLoading.set(false);
  }

  private notifyError(message: string): void {
    this.snackBar.open(message, 'Fermer', { duration: 4000, panelClass: 'snack-error' });
  }
}


/**
 * Moteur déduit de la cible d'exécution (F-39 / SF-39-08) — **repli seulement**, quand le relevé
 * `GET /engine` n'a pas abouti. La règle de référence vit côté gateway (SF-39-07) ; celle-ci existe
 * pour qu'un aller-retour manqué n'empêche pas d'ouvrir un projet, jamais pour la doubler.
 */
function engineFromTarget(detail: WorkspaceDetail): AtelierEngine {
  return detail.executionTarget === 'RUNNER' ? 'LOCAL_MACHINE' : 'HOSTED_SANDBOX';
}

/** Ouvre un bloc terminal pour une commande relayée (F-30 SF-30-02). */
function openBlock(action: AtelierAgentStreamAction): AtelierTerminalBlock {
  return {
    tool: action.tool,
    command: action.detail,
    toolUseId: action.toolUseId ?? null,
    threadId: action.threadId ?? null,
    output: '',
    hasOutput: false,
    error: false,
    expanded: false,
  };
}

/**
 * Rattache une sortie à sa commande (F-30 SF-30-02). Priorité au `toolUseId` ; à défaut, la dernière
 * commande encore sans sortie. Si aucune ne convient, un bloc **orphelin** est créé : afficher une
 * sortie sans en-tête vaut mieux que la perdre.
 */
function attachOutput(
  blocks: AtelierTerminalBlock[],
  result: AtelierAgentStreamActionResult,
): AtelierTerminalBlock[] {
  let index = result.toolUseId
    ? blocks.findIndex((block) => block.toolUseId === result.toolUseId)
    : -1;
  if (index < 0) {
    for (let i = blocks.length - 1; i >= 0; i -= 1) {
      if (!blocks[i].hasOutput) {
        index = i;
        break;
      }
    }
  }
  if (index < 0) {
    return [
      ...blocks,
      {
        tool: result.tool,
        toolUseId: result.toolUseId,
        threadId: result.threadId ?? null,
        output: result.output,
        hasOutput: true,
        error: result.error,
        expanded: false,
      },
    ];
  }
  const target = blocks[index];
  const merged: AtelierTerminalBlock = {
    ...target,
    toolUseId: target.toolUseId ?? result.toolUseId,
    // Mieux vaut un fil tardif qu'aucun : une commande sans fil adopte celui de sa sortie.
    threadId: target.threadId ?? result.threadId ?? null,
    // Plusieurs sorties pour une même commande : concaténées dans l'ordre d'arrivée.
    output: target.hasOutput && target.output ? `${target.output}\n${result.output}` : result.output,
    hasOutput: true,
    error: target.error || result.error,
  };
  return blocks.map((block, i) => (i === index ? merged : block));
}

/**
 * Durée annoncée par la gateway, dite en clair (F-47 / SF-47-02) : « dans les 2 minutes ». Sans
 * délai connu, on se replie sur « dans le délai imparti » plutôt que d'inventer une durée.
 */
export function delayLabel(timeoutMs: number | null): string {
  if (timeoutMs === null || timeoutMs <= 0) {
    return 'dans le délai imparti';
  }
  const seconds = Math.round(timeoutMs / 1000);
  if (seconds < 60) {
    return `dans les ${seconds} secondes`;
  }
  const minutes = Math.round(seconds / 60);
  return minutes === 1 ? 'dans la minute' : `dans les ${minutes} minutes`;
}

/** Les chantiers dont le fil tourne : tour vivant ou course autonome (F-226). */
export function activeLaneNumbers(lanes: AtelierLane[]): number[] {
  return lanes.filter((lane) => lane.chantier !== null && (lane.live || lane.autonomy))
    .map((lane) => lane.chantier as number);
}
