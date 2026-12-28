import {
  viewChild,
  AfterViewChecked,
  ChangeDetectorRef,
  Component,
  ElementRef,
  EventEmitter,
  HostListener,
  Input,
  OnDestroy,
  Output,
  ViewChild,
  computed,
  effect,
  inject,
  signal,
  untracked,
} from '@angular/core';
import { NgTemplateOutlet } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatButtonToggleModule } from '@angular/material/button-toggle';
import { MatIconModule } from '@angular/material/icon';
import { MatMenuModule } from '@angular/material/menu';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTooltipModule } from '@angular/material/tooltip';
import { RouterLink } from '@angular/router';

import { MessageFactCheck } from '../../shared/message-fact-check';
import { MessageReviewGate, SendGesture } from '../../shared/message-review/message-review-gate';
import {
  ForgeBreadcrumbComponent,
  ForgeCrumb,
} from '../../shared/forge-breadcrumb/forge-breadcrumb.component';
import { LiveBadgeComponent } from '../../shared/live-badge/live-badge.component';
import { WeeklyBudgetComponent } from '../../shared/weekly-budget/weekly-budget.component';
import { ProviderGaugesComponent } from '../../shared/provider-gauges/provider-gauges.component';
import { ProviderSpendService } from '../../core/services/provider-spend.service';
import { WeeklyBudgetService } from '../../core/services/weekly-budget.service';
import { ProjectCostComponent } from '../../shared/project-cost/project-cost.component';
import { ProjectCostService } from '../../core/services/project-cost.service';
import { TerminalNextStepsComponent } from './terminal-next-steps.component';
import { TerminalQuestionTracksComponent } from './terminal-question-tracks.component';
import { DecisionNotesFeed } from './decision-notes-feed';
import { TerminalDecisionNotesComponent } from './terminal-decision-notes.component';
import { PlumeView, TerminalPlumeComponent, looksLikeVideoRequest } from './terminal-plume.component';
import { TerminalBarTier, terminalBarTier } from './terminal-bar-tier';
import { PlumeService } from '../../core/services/plume.service';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { AtelierMessageLink, AtelierNextStep, AtelierNextStepsChantier, AtelierQuestionAnswer, DepositedFileRef } from '../../core/models/atelier.models';
import {
  DictationButtonComponent,
  DictationState,
} from '../../shared/dictation/dictation-button.component';
import {
  PastedText,
  countLines,
  expand,
  referenceOf,
  removeReference,
  shouldFold,
} from './pasted-text';
import { insertAtCaret, removeMarker, translateMarkers, vanishedMarkers } from './media-markers';
import {
  expandSlashCommand,
  slashSuggestions,
} from './slash-commands';
import {
  SlashPanel,
  SlashPanelCommand,
  ThreadCostBudget,
  ThreadHandoff,
  buildPanel,
  findPanelCommand,
  panelCommandSuggestions,
  parsePanelCommand,
} from './slash-panel-commands';
import { AtelierSlashPanelComponent } from './atelier-slash-panel.component';
import { AtelierSlashHelpComponent } from './atelier-slash-help.component';
import { AtelierSlashCostComponent } from './atelier-slash-cost.component';
import { AtelierSlashContexteComponent } from './atelier-slash-contexte.component';
import { AtelierSlashPassationComponent } from './atelier-slash-passation.component';
import { AtelierSlashQuotaComponent } from './atelier-slash-quota.component';
import { AtelierSlashBudgetComponent } from './atelier-slash-budget.component';
import { AtelierSlashPosteComponent } from './atelier-slash-poste.component';
import { AtelierSlashSujetComponent } from './atelier-slash-sujet.component';
import { SituationDialogData, SituationDialogResult, TerminalSituationDialogComponent } from './terminal-situation-dialog.component';
import { MatDialog, MatDialogRef } from '@angular/material/dialog';
import { DepositPreviewData, DepositPreviewDialogComponent } from './deposit-preview-dialog.component';
import { previewKindOf } from './deposit-preview';
import { SituationService } from '../../core/services/situation.service';
import {
  Situation,
  readLastVisit,
  recordVisit,
  situationIdleThreshold,
  situationOpensOnEntry,
} from '../../core/models/situation.models';
import { AtelierSlashRecallComponent } from './atelier-slash-recall.component';
import { AtelierSlashActionComponent } from './atelier-slash-action.component';
import { AtelierSlashRoutinesComponent } from './atelier-slash-routines.component';
import { AtelierSlashCostRoutinesComponent } from './atelier-slash-cost-routines.component';
import { TerminalRoutinesBandComponent } from './terminal-routines-band.component';
import { AtelierSlashVeillesComponent } from './atelier-slash-veilles.component';
import { AtelierSlashCorbeilleComponent } from './atelier-slash-corbeille.component';
import { TerminalVeillesBandComponent } from './terminal-veilles-band.component';
import { BackgroundProcessesComponent } from '../../shared/background-processes/background-processes.component';
import { TerminalJarvisAbsenceComponent } from './terminal-jarvis-absence.component';
import { AtelierCostService } from '../../core/services/atelier-cost.service';
import { AtelierContextService } from '../../core/services/atelier-context.service';
import { UsageService } from '../../core/services/usage.service';
import { AtelierService } from '../../core/services/atelier.service';
import { AtelierRecallService } from '../../core/services/atelier-recall.service';
import {
  ActiveMention,
  activeMention,
  applyMention,
  suggestPaths,
} from './file-mentions';
import { httpErrorMessage, humanFileSize } from '../../shared/http-error.util';
import { MarkdownPipe } from '../../shared/markdown.pipe';
import { TeamsLinkBadgeComponent } from '../../shared/teams-link-badge/teams-link-badge.component';
import { TeamsLink } from '../teams/teams-link.service';
import { TeamsDepositCandidate, TeamsDepositResult, TeamsUiaService } from '../../core/services/teams-uia.service';

import {
  AtelierEngine,
  AtelierRunnerRecommendation,
  AtelierTeamsCard,
  AtelierTeamsLine,
  AtelierTeamsMoment,
  AtelierTerminalBlock,
  AtelierSubjectHandoff,
  AtelierFluxMarker,
  GitPullRequestResult,
  GitPushResult,
  LiveTerminalEntry,
  RunnerStatus,
  AtelierTurnMode,
  AtelierPlanStep,
  AtelierAnswerRequest,
  TerminalDepositNotice,
  WorkspaceExecutionTarget,
  AtelierProofBlock,
  AtelierProofCapture,
} from '../../core/models/atelier.models';
import { HostPresenceService, presenceLabel } from '../../core/services/host-presence.service';
import {
  AtelierExecStreamingItem,
  AtelierPendingConfirmation,
  AtelierPendingQuestion,
  AtelierSteerState,
  AtelierThreadItem,
  AtelierTurnCost,
} from '../atelier.types';
import {
  blockLabel,
  formatElapsed,
  hiddenLineCount,
  subtaskIndexes,
  subtaskLabel,
  visibleOutput,
} from './terminal-block';
import {
  exploreGroupAt,
  isGroupedExploreMember,
  isTaskBlock,
  SubAgentExploreGroup,
  subAgentQuestion,
} from './sub-agents';
import { splitEssential, splitEssentialWithFallback } from './essential';
import { CopyBlockComponent } from '../../chat/copy-block/copy-block.component';
import { MessageBlocksPipe } from '../../shared/message-blocks.pipe';
import { hasBlockSegment, messageBlockIndex, splitMessageBlocks } from '../../shared/message-segments';
import { CopyBlock } from '../../shared/copy-block.model';
import { MessageSendsService } from '../../core/services/message-sends.service';
import { MessageSend } from '../../core/models/message-sends.models';
import {
  cardAsText,
  cardOf,
  certaintyLabel,
  failureCardOf,
  failureSeverity,
  fallbackBannerOf,
  gapsLabel,
  isUncertain,
  momentSpeaker,
  shortTime,
} from './teams-block';
import { TerminalEmailComponent } from './terminal-email.component';
import { PageBlockComponent } from './page-block.component';
import { PagePanelComponent } from './page-panel.component';
import { TerminalActionsPanelComponent } from './terminal-actions-panel.component';
import { TerminalAttentesBandComponent } from './terminal-attentes-band.component';
import { TerminalMorningBandComponent } from './terminal-morning-band.component';
import {
  DOCK_ITEMS, DockChip, DockKey, attentesChip, journeyAwaitsGesture, journeyChip, planChip, readDockHidden, writeDockHidden,
} from './terminal-dock';
import { PushActivationService } from '../../core/services/push-activation.service';
import { TerminalFilComponent } from './terminal-fil.component';
import { SubjectSwitchButtonComponent } from '../switcher/subject-switch-button.component';
import { AttenteCardComponent } from './attente-card.component';
import { TerminalQuickActionsComponent } from './terminal-quick-actions.component';
import { QuickAction } from '../../core/services/quick-actions.service';
import { HandoffCardComponent, HandoffOriginComponent } from './handoff-card.component';
import { ProposalCardComponent } from './proposal-card.component';
import { BesoinCardComponent } from './besoin-card.component';
import { ProofCapturesComponent, proofClipboardImages } from './proof-captures.component';
import { GalleryBlockComponent } from './gallery-block.component';
import { ClipboardImage } from '../../shared/message-clipboard';
import { VideoBlockComponent } from './video-block.component';
import { VideoReviewSend } from '../../shared/videos/video-review.component';
import { draftWithMessage } from '../../shared/videos/video-review';
import { AudioBlockComponent } from './audio-block.component';
import { SkillCatalogService, SkillEntry, skillSuggestions } from '../../core/services/skill-catalog.service';
import {
  AGENT_COMMAND,
  NamedAgentCatalogService,
  NamedAgentEntry,
  agentCommandSuggested,
  agentMenuDescription,
  agentSuggestions,
} from '../../core/services/named-agent-catalog.service';
import { TerminalJourneyChipComponent } from './terminal-journey-chip.component';
import { TerminalJourneyChantiersComponent } from './terminal-journey-chantiers.component';
import { TerminalChantiersBoardComponent } from './terminal-chantiers-board.component';
import { AutonomyMode } from '../../core/models/autonomy.models';
import { TerminalPaneHeadComponent } from './terminal-pane-head.component';
import { TerminalHandComponent } from './terminal-hand.component';
import { Hand, HandTarget, handOf } from './terminal-hand';
import { JourneyGesture, TerminalJourneyStripComponent } from './terminal-journey-strip.component';
import { JourneyService } from '../../core/services/journey.service';
import {
  ChantierResolution, ClosedChantier, JourneyMode, OpenChantier, SubjectJourney, chantierResolution,
  chantiersGestures, focusChantierNumber, journeyResumeMessage,
} from '../../core/models/journey.models';
import { TerminalAction, TerminalActionBoard } from '../../core/models/terminal-actions.models';
import { AtelierTerminalDemandeComponent } from './atelier-terminal-demande.component';
import { TerminalActionsService } from '../../core/services/terminal-actions.service';
import {
  TEAMS_SCOPES,
  TeamsCard,
  TeamsDetectionItem,
  TeamsUiaCollectResult,
  TeamsUiaScope,
  TeamsUnreadList,
} from '../../core/services/teams-uia.service';
import { TeamsCaptureRef, TeamsPreviewComponent } from '../../shared/teams-uia/teams-preview.component';
import { TeamsRoutingComponent } from '../../shared/teams-uia/teams-routing.component';
import { TeamsCardComponent } from '../../shared/teams-uia/teams-card.component';
import { TEAMS_READ_TOOL, parseTeamsBlock, withoutTeamsBlock } from '../../shared/teams-uia/teams-view';
import {
  AtelierFileDiffView,
  DiffLine,
  diffCountLabel,
  diffLines,
  omittedLabel,
} from './terminal-diff';

/** Aucune suite — une seule référence, stable d'une détection de changements à l'autre. */
const NO_NEXT_STEPS: AtelierNextStep[] = [];

/**
 * **Commande de reprise d'un poste appairé** (F-82 / SF-82-05), telle que l'en-tête du terminal la
 * propose quand la machine est connue mais éteinte.
 *
 * <p>Le <b>lanceur nu</b>, sans le moindre argument : l'appairage a mémorisé la passerelle et la
 * racine à côté du jeton (F-46 / SF-46-01). C'est la forme <b>jar</b>, la seule connaissable
 * d'ici — le dialogue d'appairage, lui, sait quel paquet a été retenu et propose son lanceur
 * propre ; le terminal, non. L'écran dit donc d'où la lancer plutôt que de fabriquer un chemin.</p>
 */
/** F-207 / SF-207-02 — pastilles montrées par la lisière du rail « Vos questions », au plus. */
export const QRAIL_EDGE_MAX = 12;

/** F-207 — délai avant de replier un tiroir quand la souris le quitte (pas de clignotement au frôlement). */
export const QRAIL_HIDE_DELAY_MS = 350;

/** F-207 / SF-207-04 — délai d'intention avant d'ouvrir le tiroir au survol de l'en-tête. */
export const TOP_DRAWER_INTENT_MS = 250;

export const RUNNER_RESUME_COMMAND = 'java -jar claude-runner.jar';

/** Ce que dit la barre d'un terminal Teams, à côté du client (F-89 / SF-89-07). */
export const TEAMS_TERMINAL_BAR_LABEL = 'Conversations Teams';

/**
 * Une entrée du menu de slash-commands, commune aux deux familles : les **macros de prompt** (F-121,
 * envoyées au modèle) et les **commandes vue/action** (F-165, dispatchées localement). Le menu les
 * fusionne ; c'est la `family` qui décide du comportement à la validation.
 */
export interface SlashMenuEntry {
  readonly name: string;
  readonly title: string;
  readonly description: string;
  readonly family: 'macro' | 'panel' | 'skill' | 'agent';
  /** Uniquement pour la famille `panel` : la commande attend-elle un argument ? */
  readonly takesArgument?: boolean;
}

/**
 * Le message d'un échec de Plume (F-193 / SF-193-02) : celui du serveur s'il en donne un, sinon une
 * phrase qui rassure sur l'essentiel — le texte saisi n'a pas bougé.
 */
export function plumeErrorMessage(failure: HttpErrorResponse | null | undefined): string {
  const serverMessage = failure?.error && typeof failure.error === 'object' ? failure.error.error : null;
  if (typeof serverMessage === 'string' && serverMessage.trim().length > 0) {
    return serverMessage;
  }
  if (failure?.status === 503) {
    return 'Plume est indisponible pour le moment. Votre texte est intact.';
  }
  return "L'enrichissement a échoué. Votre texte est intact, réessayez.";
}

/**
 * Vue **terminal immersive** du mode Terminal de l'Atelier (F-30 SF-30-07).
 *
 * <p>Occupe tout l'écran de l'Atelier : ni liste de projets, ni bulles de conversation — un flux
 * continu en monospace où la demande de l'utilisateur apparaît en ligne d'invite {@code >}, chaque
 * commande en {@code $}, et sa sortie dessous. Composant de <b>présentation</b> : il ne fait aucun
 * appel réseau, reçoit l'état et émet des événements.</p>
 *
 * <p>L'invite ressemble à un shell, mais ce qu'on y saisit est une <b>demande en langue naturelle</b> :
 * l'API ne permet pas d'exécuter une commande arbitraire (ADR-014), c'est l'agent qui décide.</p>
 */
@Component({
  selector: 'app-atelier-terminal',
  imports: [
    TeamsPreviewComponent, TeamsCardComponent, TeamsRoutingComponent,
    FormsModule, ForgeBreadcrumbComponent, LiveBadgeComponent, MarkdownPipe, MatButtonModule,
    TeamsLinkBadgeComponent, NgTemplateOutlet, TerminalEmailComponent, PageBlockComponent, PagePanelComponent,
    TerminalActionsPanelComponent, TerminalAttentesBandComponent, TerminalMorningBandComponent, TerminalFilComponent, SubjectSwitchButtonComponent,
    AttenteCardComponent,
    TerminalQuickActionsComponent,
    HandoffCardComponent, HandoffOriginComponent, ProposalCardComponent, BesoinCardComponent, ProofCapturesComponent, GalleryBlockComponent, VideoBlockComponent, AudioBlockComponent,
    TerminalJourneyChipComponent, TerminalJourneyStripComponent, TerminalJourneyChantiersComponent,
    TerminalChantiersBoardComponent,
    TerminalHandComponent,
    TerminalPaneHeadComponent,
    AtelierTerminalDemandeComponent,
    AtelierSlashPanelComponent, AtelierSlashHelpComponent, AtelierSlashCostComponent,
    AtelierSlashContexteComponent, AtelierSlashQuotaComponent, AtelierSlashBudgetComponent,
    AtelierSlashPosteComponent, AtelierSlashSujetComponent,
    AtelierSlashRecallComponent, AtelierSlashActionComponent, AtelierSlashPassationComponent,
    AtelierSlashRoutinesComponent, TerminalRoutinesBandComponent, AtelierSlashCostRoutinesComponent,
    AtelierSlashVeillesComponent, AtelierSlashCorbeilleComponent, TerminalVeillesBandComponent,
    BackgroundProcessesComponent, TerminalJarvisAbsenceComponent,
    MatButtonToggleModule, MatIconModule, MatMenuModule, MatProgressBarModule, MatProgressSpinnerModule,
    MatTooltipModule, RouterLink,
    WeeklyBudgetComponent, ProviderGaugesComponent, ProjectCostComponent, DictationButtonComponent,
    TerminalNextStepsComponent, TerminalPlumeComponent, TerminalQuestionTracksComponent, TerminalDecisionNotesComponent,
    CopyBlockComponent, MessageBlocksPipe,
  ],
  providers: [DecisionNotesFeed],
  templateUrl: './atelier-terminal.component.html',
  // DEUX FEUILLES, ET C'EST DÉLIBÉRÉ (F-83 / SF-83-02) : la peau « lecture seule » vit à part.
  // Le budget de style par composant (12 kB, `angular.json`) est une limite de build, et la feuille
  // du terminal en était à un cheveu ; l'y avoir ajoutée a cassé `ng build` sans casser les tests.
  // Séparer range aussi ce qui appartient à un mode dans un fichier qui le nomme.
  // TROIS FEUILLES, pour la raison qui en avait imposé deux (F-83 / SF-83-02) : le budget de style
  // par composant (12 ko, `angular.json`) est une limite de BUILD, et la peau du terminal Teams
  // (F-89 / SF-89-03) vit donc à part — dans un fichier qui la nomme.
  styleUrls: [
    './atelier-terminal.component.scss',
    './atelier-terminal-readonly.component.scss',
    './atelier-terminal-teams.component.scss',
    // QUATRE FEUILLES (F-30 / SF-30-14) : le Markdown rendu du commentaire de l'agent, sous
    // `::ng-deep` borné — le seul moyen d'atteindre le HTML inséré par `[innerHTML]`.
    './atelier-terminal-markdown.component.scss',
    // CINQ FEUILLES (F-117 / SF-117-03) : compaction, repli d'historique et marqueurs de flux vivent à
    // part, la feuille principale ayant atteint le budget de build de 12 ko (angular.json).
    './atelier-terminal-compaction.component.scss',
    // SIX FEUILLES (F-115 / SF-115-02) : le dépôt de fichiers (voile, trombone, progression, blocs)
    // vit à part, la feuille principale étant au budget de build de 12 ko (angular.json).
    './atelier-terminal-deposit.component.scss',
    // SEPT FEUILLES (F-126 / SF-126-01) : la mise en avant de la réponse essentielle vit à part,
    // la feuille principale étant au plafond de build de 12 ko (angular.json).
    './atelier-terminal-essential.component.scss',
    // F-210 / SF-210-04 : une carte par question, feuille à part (budget de la feuille principale).
    './atelier-terminal-answers.component.scss',
    // HUIT FEUILLES (F-126 / SF-126-02) : les questions repérables et leur rail « Vos questions »
    // vivent à part, pour la même raison de budget de build.
    './atelier-terminal-questions.component.scss',
    './atelier-terminal-dock.component.scss',
    // NEUF FEUILLES (F-146 / SF-146-01) : les textes collés repliés vivent à part, pour la même
    // raison que les quatre précédentes — le budget de 12 ko de la feuille principale, dont le
    // dépassement fait ÉCHOUER le build (constaté ici : 12,53 ko).
    './atelier-terminal-pastes.component.scss',
    // DIX FEUILLES (F-145 / SF-145-02) : l'état de dictée dans la zone de saisie, à part comme les
    // précédentes — le budget de 12 ko de la feuille principale fait échouer le build.
    './atelier-terminal-dictation.component.scss',
    // ONZE FEUILLES (F-121 / SF-121-23) : le menu de slash-commands vit à part, pour la même raison
    // de budget de build (12 ko) de la feuille principale.
    './atelier-terminal-slash.component.scss',
    // DOUZE FEUILLES (F-121 / SF-121-24) : l'autocomplétion des @-mentions de fichiers, à part comme
    // les précédentes — le budget de 12 ko de la feuille principale fait échouer le build.
    './atelier-terminal-mentions.component.scss',
    // TREIZE FEUILLES (F-150 / SF-150-06) : le rendu des sous-agents en action (lot d'explorations
    // parallèles, badge/filet du sous-agent `task`) vit à part, pour la même raison de budget de
    // build (12 ko) de la feuille principale.
    './atelier-terminal-subagents.component.scss',
    // QUINZE FEUILLES (F-121 / SF-121-02-FE) : la rangée de boutons de l'invite d'autorisation,
    // désormais à quatre gestes, vit à part pour la même raison de budget de build (12 ko) de la
    // feuille principale. Déclarée AVANT la feuille mobile, à dessein : une `@media` n'ajoute
    // aucune spécificité, et la feuille mobile doit rester celle qui gagne sous 819 px
    // (`flex-direction: column` + `align-items: stretch`, empilement au pouce de SF-158-13).
    './atelier-terminal-ask.component.scss',
    // F-193 / SF-193-02 : le bouton « ✨ Enrichir » et la zone multiligne de Plume, à part pour la
    // même raison de budget de build (12 ko). Avant la feuille mobile, qui doit rester la dernière.
    './atelier-terminal-plume.component.scss',
    // F-282 / SF-282-04 : le bouton « ↪ Suite » et sa mention dans la bulle, à part pour la même raison de budget de
    // build (12 ko). Avant la feuille mobile.
    './atelier-terminal-suite.component.scss',
    // F-200 / SF-200-01 : l'en-tête à paliers sur écran de portable (fil sur une ligne, rien ne se
    // chevauche), à part pour la même raison de budget de build. Avant la feuille mobile.
    './atelier-terminal-header.component.scss',
    // QUATORZE FEUILLES (F-151 / SF-151-03) : le confort au doigt de la barre du terminal (barre
    // d'en-tête et actions qui passent à la ligne sous 819 px, boutons de décision au pouce) vit à
    // part, pour la même raison de budget de build (12 ko) de la feuille principale.
    './atelier-terminal-mobile.component.scss',
    './atelier-terminal-teams-deposit.component.scss',
  ],
})
export class AtelierTerminalComponent implements AfterViewChecked, OnDestroy {

  private readonly projectNameValue = signal('');
  private readonly projectIdValue = signal<string | null>(null);
  private readonly hostNameValue = signal<string | null>(null);
  private readonly hostIdValue = signal<string | null>(null);
  private readonly hostMissionValue = signal<string | null>(null);

  /** Nom du projet, affiché dans l'en-tête — dernier niveau du fil d'Ariane. */
  @Input()
  set projectName(value: string) {
    this.projectNameValue.set(value ?? '');
  }
  get projectName(): string {
    return this.projectNameValue();
  }

  /**
   * Identifiant du projet ouvert (F-68 / SF-68-01), ou `null` quand l'appelant ne le connaît pas
   * encore. Sert uniquement à rendre **cliquable** le dernier niveau du fil d'Ariane — décision du
   * PO : chaque niveau est un lien.
   */
  @Input()
  set projectId(value: string | null) {
    const previous = this.projectIdValue();
    this.projectIdValue.set(value ?? null);
    if (value !== previous) {
      // F-225 / SF-225-03 : quitter un terminal compte comme sa dernière visite sur cet appareil.
      if (previous) {
        this.noteVisit(previous);
      }
      // F-223 / SF-223-01 : une reprise différée appartient au sujet quitté — jamais envoyée ailleurs.
      this.deferredResume.set(null);
      // F-193 : Plume appartient au terminal ouvert ; changer de terminal le referme.
      this.closePlume();
      // F-198 / SF-198-01 : l'historique révélé l'était pour le terminal quitté ; le suivant repart replié.
      this.historyRevealed.set(false);
      // F-311 / SF-311-04 : les décisions déjà relevées dans ses échanges ; sans terminal, la relecture s'arrête.
      this.decisionNotes.open(value ?? null);
    }
    if (value && value !== previous) {
      this.loadActionCount(value);
      // F-176 : le parcours du sujet (mode, phase) suit le terminal ouvert.
      this.journey.set(null);
      // F-221 / SF-221-03 : le focus du nouveau sujet sera redit à l'écran, même numéro compris.
      this.lastFocusEmitted = undefined;
      this.chantiersOpen.set(false);
      this.boardOpen.set(false);
      this.loadJourney(value);
      // F-177 / SF-177-03 : les skills du sujet et du poste, pour l'autocomplétion du `/`.
      this.loadSkills(value);
      // F-182 / SF-182-02 : les agents nommés, pour l'autocomplétion de `/agent <nom>`.
      this.loadAgents(value);
      // F-211 / SF-211-02 : les encarts déjà marqués envoyés.
      this.loadSentBlocks(value);
      // F-225 / SF-225-02 : revenu après une longue absence, le point de situation s'ouvre de lui-même.
      // SF-225-04 : la pop-up d'un autre sujet ne survit pas au changement de sujet.
      this.situationDialog?.close();
      this.openSituationIfIdle(value);
      // F-175 / SF-175-07 : après la pose des entrées (lecture seule comprise), la reprise de l'existant.
      void Promise.resolve().then(() => this.checkReview(true));
    }
  }
  get projectId(): string | null {
    return this.projectIdValue();
  }

  /**
   * **Nom du poste** sur lequel ce projet vit (F-49 / SF-49-03), ou `null` s'il n'est rattaché à
   * aucune machine.
   *
   * <p>C'est l'écran où l'on travaille, et donc celui où l'on doit savoir <b>chez quel client on
   * est</b> : l'en-tête ouvre sur la pastille du poste — ses initiales sur la couleur dérivée de son
   * nom — suivie de son nom <b>écrit</b>. Rien n'est affiché quand il vaut `null` : un projet non
   * rattaché n'a pas de client, et « aucun poste » se lirait comme un défaut.</p>
   *
   * <p>Depuis F-68 / SF-68-01, ce niveau est aussi le <b>« chez qui »</b> du fil d'Ariane : la
   * pastille est la même, elle est simplement devenue un lien vers la carte du poste.</p>
   */
  @Input()
  set hostName(value: string | null) {
    this.hostNameValue.set(value ?? null);
  }
  get hostName(): string | null {
    return this.hostNameValue();
  }

  /**
   * Identifiant du poste (F-68 / SF-68-01), ou `null` quand il n'est pas connu. Il n'apporte
   * qu'une chose : l'ancrage `#poste-<id>` qui ramène, depuis le fil d'Ariane, à la carte de ce
   * client sur l'accueil de la Forge. Sans lui le niveau reste cliquable, sans ancrage.
   */
  @Input()
  set hostId(value: string | null) {
    this.hostIdValue.set(value ?? null);
    // F-133 / SF-133-15 : c'est ici qu'on sait DE QUEL client il s'agit — donc ici qu'on demande le
    // budget de la semaine. Le service ne lit qu'une fois, même si la Forge l'a déjà fait, et se
    // tait s'il n'y a pas de droit de lecture.
    if (value) {
      this.weeklyBudget.load();
      // F-279 / SF-279-02 : les deux pots du mois (relus au plus toutes les 5 min, rien sans droit).
      this.providerSpend.load();
      // F-143 / SF-143-01 : ce que ce projet a coûté, lu une fois et partagé avec la Forge.
      this.projectCosts.load();
    }
  }
  get hostId(): string | null {
    return this.hostIdValue();
  }

  /**
   * **État de mission** du poste, *à montrer* (F-60 / SF-60-02) : `'PENDING'`, `'CLOSED'`, ou
   * `null` quand il n'y a rien à dire — projet non rattaché, ou mission simplement « en cours ».
   *
   * <p>Le tri est fait par l'appelant ({@code AtelierComponent.missionToShow}) : ici on
   * travaille, et une pastille « En cours » permanente en tête de barre serait une décoration qui
   * ne change aucune décision. « En attente » ou « Clôturé » en changent une, et s'affichent — avec
   * leur libellé écrit, comme partout.</p>
   */
  @Input()
  set hostMission(value: string | null) {
    this.hostMissionValue.set(value ?? null);
  }
  get hostMission(): string | null {
    return this.hostMissionValue();
  }

  /**
   * **Fil d'Ariane de la barre du terminal** (F-68 / SF-68-01) — « Forge › CAGIP › mon-projet ».
   *
   * <p>La barre disait déjà le poste puis le projet, séparés par une barre oblique. F-68 n'y
   * <b>retire</b> rien : il ajoute l'ancêtre qui manquait — la Forge — et rend les niveaux
   * cliquables, maintenant que l'onglet « Postes » a disparu de la barre de navigation.</p>
   *
   * <p>Le niveau « Forge » est ajouté par le composant de fil lui-même ; on ne lui donne ici que
   * ce qui vient du projet ouvert.</p>
   */
  readonly crumbs = computed<ForgeCrumb[]>(() => {
    const trail: ForgeCrumb[] = [];
    const host = this.hostNameValue();
    if (host) {
      // F-106 / SF-106-03 : un terminal Teams ramène à son client dans la Vigie, où il a déménagé.
      const inVigie = this.teamsTerminalValue();
      trail.push({
        label: host,
        // F-98 / SF-98-01 : une adresse par poste. L'ancien fragment `#poste-<id>` redirige encore.
        link: this.hostIdValue()
          ? [inVigie ? '/vigie' : '/forge', this.hostIdValue()]
          : [inVigie ? '/vigie' : '/forge'],
        queryParams: inVigie && this.hostIdValue() ? { onglet: 'conversations' } : null,
        hostName: host,
        missionStatus: this.hostMissionValue(),
      });
    }
    const project = this.projectNameValue();
    if (project) {
      const id = this.projectIdValue();
      // F-89 / SF-89-07 : la barre du terminal Teams dit ce qu'on y fait — « Conversations Teams »,
      // à côté du client. Seul le libellé change ; l'adresse reste celle du terminal.
      const label = this.teamsTerminalValue() ? TEAMS_TERMINAL_BAR_LABEL : project;
      trail.push({ label, link: id ? ['/atelier', id] : ['/atelier'] });
    }
    return trail;
  });

  /**
   * Dossier de la machine, tel que le runner l'a déclaré (F-38 / SF-38-16). Affiché à côté du nom
   * du projet quand il est connu : c'est le seul endroit où l'utilisateur voit **où** son travail
   * a lieu. `null` tant qu'aucune machine ne s'est appairée.
   */
  @Input() localFolder: string | null = null;

  /**
   * La machine connectée tourne en **administrateur** (F-38 / SF-38-18). Rappelé dans la demande
   * d'autorisation : autoriser une commande n'a pas le même poids selon les droits sous lesquels
   * elle s'exécutera.
   */
  @Input() runnerElevated = false;

  /**
   * Marque d'une étape du plan (F-39 / SF-39-13). Un caractère, pas une icône : le plan s'affiche
   * dans un terminal, et une puce Material y jurerait.
   */
  planMark(status: string): string {
    return switch_(status);
  }

  /**
   * **« Et maintenant ? »** (F-192 / SF-192-02) : les suites proposées par l'agent à la fin du DERNIER
   * élément du fil, s'il est une réponse de l'agent. Rien en lecture seule, pendant un tour, avec une
   * question en attente (la carte F-164 suffit), ni après un tour interrompu ou coupé au plafond (le
   * terminal propose déjà de reprendre).
   */
  nextStepsOfTurn(): AtelierNextStep[] {
    if (this.readOnly || this.submittingValue || this.streaming || this.pendingQuestion) {
      return NO_NEXT_STEPS;
    }
    const last = this.messages[this.messages.length - 1];
    if (!last || last.role !== 'ASSISTANT' || last.interrupted || last.budgetReached) {
      return NO_NEXT_STEPS;
    }
    // F-210 / SF-210-04 : une réponse découpée porte ses suites dans chaque carte, pas en panneau global.
    if (this.answerCards(last)) {
      return NO_NEXT_STEPS;
    }
    return last.nextSteps ?? NO_NEXT_STEPS;
  }

  /** Les réponses par question d'un message (F-210 / SF-210-04), ou `null` : rendu habituel. */
  answerCards(message: AtelierThreadItem): AtelierQuestionAnswer[] | null {
    const answers = message.role === 'ASSISTANT' ? message.questions?.answers : undefined;
    return answers && answers.length > 0 ? answers : null;
  }

  /**
   * Le badge d'une carte (F-210 / SF-210-04) : « Ch.4 · étape 3/14 » quand une suite est rattachée à une étape
   * du chantier, « Ch.4 · 2/14 » sinon, « Hors chantier » sans chantier ouvert.
   */
  answerBadge(answer: AtelierQuestionAnswer): string {
    const chantier = answer.chantier;
    if (!chantier) {
      return 'Hors chantier';
    }
    const anchored = answer.nextSteps.find((step) => step.scope === 'CHANTIER' && !!step.stepIndex
      && (!step.chantier || step.chantier === chantier.number));
    return anchored
      ? `Ch.${chantier.number} · étape ${anchored.stepIndex}/${chantier.total}`
      : `Ch.${chantier.number} · ${chantier.done}/${chantier.total}`;
  }

  /**
   * Les suites d'une carte (F-210 / SF-210-05) : sous la **dernière réponse de l'agent** seulement — une
   * réponse plus récente les rend caduques. Chaque question garde les siennes tant que le PO n'y a pas
   * répondu : un message parti avec la suite de Q2 n'efface que celles de Q2, y compris pendant le tour qu'il
   * lance et après un rechargement (dérivé du fil, rien de stocké).
   */
  answerStepsOf(message: AtelierThreadItem, answer: AtelierQuestionAnswer): AtelierNextStep[] {
    if (this.readOnly || this.pendingQuestion || message.interrupted || message.budgetReached
        || !this.isLastAssistantMessage(message) || this.isAnswerAnswered(message, answer)) {
      return NO_NEXT_STEPS;
    }
    return answer.nextSteps;
  }

  /**
   * La question a-t-elle reçu sa réponse (F-210 / SF-210-05) ? Oui si un message du PO POSTÉRIEUR à la
   * réponse reprend la demande d'une de ses suites (cochée, ou « Lancer » qui la compose avec ses prérequis).
   */
  isAnswerAnswered(message: AtelierThreadItem, answer: AtelierQuestionAnswer): boolean {
    const index = this.messages.indexOf(message);
    if (index < 0) {
      return false;
    }
    const requests = answer.nextSteps.map((step) => (step.request ?? '').trim()).filter((r) => r.length > 0);
    if (requests.length === 0) {
      return false;
    }
    return this.messages.slice(index + 1)
      .some((item) => item.role === 'USER' && requests.some((r) => item.content.includes(r)));
  }

  /**
   * Ce que chaque panneau de carte a posé dans la saisie (F-210 / SF-210-05), par clé de panneau. La saisie
   * est commune : sans ce registre, le texte posé par le panneau de Q2 passait, pour ceux de Q1 et Q3, pour
   * une frappe de l'utilisateur — et ils se repliaient.
   */
  private readonly cardPicks = new Map<string, string>();

  /** L'enchaînement des demandes posées par les panneaux des cartes, dans l'ordre des gestes. */
  private cardPicksText(): string {
    return [...this.cardPicks.values()].filter((t) => t.trim().length > 0).join('\n\n');
  }

  /**
   * La saisie telle qu'un panneau de carte doit la voir : si elle ne contient que ce que les panneaux y ont
   * posé, chacun n'y voit que SON texte (il reste ouvert) ; une frappe libre, elle, replie tout le monde.
   */
  cardDraft(key: string): string {
    const draft = (this.draft ?? '').trim();
    if (this.cardPicks.size > 0 && draft === this.cardPicksText().trim()) {
      return this.cardPicks.get(key) ?? '';
    }
    return this.draft ?? '';
  }

  /** Un panneau de carte a coché/décoché : sa demande rejoint celles des autres cartes dans la saisie. */
  onCardStepPick(key: string, text: string): void {
    if ((this.draft ?? '').trim() !== this.cardPicksText().trim()) {
      // La saisie a changé depuis (envoi, frappe) : on repart de zéro.
      this.cardPicks.clear();
    }
    if (text.trim().length > 0) {
      this.cardPicks.set(key, text);
    } else {
      this.cardPicks.delete(key);
    }
    this.onNextStepPick(this.cardPicksText());
  }

  /** L'avancement du chantier d'une carte ; le parcours en direct prime (comme `nextStepsChantierOfTurn`). */
  answerChantierOf(answer: AtelierQuestionAnswer): AtelierNextStepsChantier | null {
    const live = this.journey();
    if (live && (live.mode !== 'GUIDE' || live.phase === 'CLOS')) {
      return null;
    }
    return answer.chantier;
  }

  /** Seul le premier panneau de suites d'une réponse découpée répond aux touches sans focus. */
  isFirstCardWithSteps(message: AtelierThreadItem, answer: AtelierQuestionAnswer): boolean {
    const first = (this.answerCards(message) ?? []).find((a) => this.answerStepsOf(message, a).length > 0);
    return first?.id === answer.id;
  }

  /**
   * L'avancement du chantier guidé ouvert qui accompagne les suites (F-196 / SF-196-02), ou `null`.
   * Le parcours **en direct** prime : un sujet repassé en Libre ou clos depuis n'affiche plus rien
   * du chantier, même si la dernière réponse le portait.
   */
  nextStepsChantierOfTurn(): AtelierNextStepsChantier | null {
    if (this.nextStepsOfTurn().length === 0) {
      return null;
    }
    const live = this.journey();
    if (live && (live.mode !== 'GUIDE' || live.phase === 'CLOS')) {
      return null;
    }
    const last = this.messages[this.messages.length - 1];
    return last?.nextStepsChantier ?? null;
  }

  /**
   * La marque de résolution du chantier en tête d'un message utilisateur (F-196 / SF-196-03), rendue
   * en séparateur dans le fil ; `null` pour un message ordinaire.
   */
  resolutionOf(message: AtelierThreadItem): ChantierResolution | null {
    return message.role === 'USER' ? chantierResolution(message.content) : null;
  }

  /** La bulle « Votre question » est-elle rendue ? Non pour une marque de résolution seule. */
  showsQuestion(message: AtelierThreadItem): boolean {
    const resolution = this.resolutionOf(message);
    return !resolution || resolution.rest.length > 0 || (message.files?.length ?? 0) > 0;
  }

  /** Le texte de la bulle : le message, ou — après une marque de résolution — le brouillon parti avec elle. */
  questionText(message: AtelierThreadItem): string {
    const resolution = this.resolutionOf(message);
    const text = resolution ? resolution.rest : message.content;
    // F-285 / SF-285-02 (D4) : la carte Teams remplace le bloc texte à l'écran ; l'agent a reçu le texte entier.
    return message.teams ? withoutTeamsBlock(text, message.teams) : text;
  }

  /**
   * F-285 / SF-285-02 (D6) — la carte d'une lecture de Teams par l'agent (outil `teams_conversation_ouverte`), relue
   * depuis le texte que l'agent a reçu ; `null` si ce n'est pas cet outil ou si le texte n'a pas la forme du bloc.
   */
  teamsReadCard(block: AtelierTerminalBlock): TeamsCard | null {
    if (block.tool !== TEAMS_READ_TOOL || block.error || !block.output) {
      return null;
    }
    const cached = this.teamsReadCards.get(block.output);
    if (cached !== undefined) {
      return cached;
    }
    const card = parseTeamsBlock(block.output);
    this.teamsReadCards.set(block.output, card);
    return card;
  }

  /** Les cartes déjà relues, par texte (le gabarit les redemande à chaque détection de changements). */
  private readonly teamsReadCards = new Map<string, TeamsCard | null>();

  /** L'identité du dernier tour : un nouveau tour rouvre le panneau des suites. */
  lastTurnId(): string | null {
    const last = this.messages[this.messages.length - 1];
    return last ? last.id : null;
  }

  /**
   * Les suites cochées : leur enchaînement **remplit** la saisie — rien n'est envoyé. Le focus reste
   * au panneau pour pouvoir en cocher d'autres au clavier (SF-192-04).
   */
  onNextStepPick(request: string): void {
    this.draftChange.emit(request);
  }

  /**
   * « Fusionner » / « Séparer » (F-210 / SF-210-03) : la demande est posée dans la saisie PUIS envoyée par le
   * chemin normal — pendant un tour, elle devient une précision. Visible, jamais silencieuse.
   */
  onQuestionRequest(request: string): void {
    this.draftChange.emit(request);
    this.send.emit();
  }

  /**
   * **« Envoyer à l'agent » d'un lecteur vidéo** (F-214 / SF-214-02) : le message des retours à la seconde
   * rejoint la saisie, **rien n'est envoyé** — patron Cap (F-192) et Plume (F-193), l'utilisateur garde la
   * main. Un brouillon déjà tapé est gardé sous le message.
   */
  onVideoFeedback(event: VideoReviewSend): void {
    if (this.readOnly) {
      return;
    }
    this.draftChange.emit(draftWithMessage(event.message, this.draft));
    setTimeout(() => (this.draftAreaRef?.nativeElement ?? this.draftFieldRef?.nativeElement)?.focus());
    this.snackBar.open('Retours placés dans la saisie : relisez, puis envoyez.', 'OK', { duration: 4000 });
  }

  /** « Autre chose : tapez votre suite » : la main à la saisie. */
  focusDraft(): void {
    queueMicrotask(() => this.draftFieldRef?.nativeElement.focus());
  }

  /** Le champ de saisie, pour lui rendre la main après le choix d'une suite (F-192). */
  @ViewChild('draftField') private draftFieldRef?: ElementRef<HTMLInputElement>;

  // ------------------------------------------------------------------ Plume (F-193 / SF-193-02)

  private readonly plumeService = inject(PlumeService);
  /** Ce que Plume montre au-dessus de la saisie ; `null` = rien. */
  readonly plume = signal<PlumeView | null>(null);
  /** Le texte d'origine, restauré à l'identique par « Revenir à mon texte ». */
  private plumeOriginal = '';
  /** Le terminal de l'enrichissement en cours : une réponse arrivée après un changement est ignorée. */
  private plumeFor: string | null = null;

  /** Vrai pendant l'appel d'enrichissement. */
  plumeRunning(): boolean {
    return this.plume()?.phase === 'running';
  }

  /** La demande enrichie est dans la saisie (zone multiligne), tant qu'elle n'est pas vidée. */
  plumeEnriched(): boolean {
    return this.plume()?.phase === 'enriched' && this.draft.length > 0;
  }

  /**
   * La saisie est multiligne (F-202 / SF-202-02) : tant que Plume est ouvert sur une demande enrichie,
   * **ou** tant que le brouillon contient un retour à la ligne — refermer le panneau ne doit pas rendre
   * un champ d'une ligne qui effacerait les retours d'un prompt rédigé.
   */
  multilineDraft(): boolean {
    return this.plumeEnriched() || (this.draft ?? '').includes('\n');
  }

  /**
   * « ✨ Enrichir » : la phrase saisie part au serveur, la demande structurée revient dans la saisie.
   * Rien n'est envoyé à l'agent ; en cas d'échec, le brouillon n'est jamais touché.
   */
  enrichDraft(): void {
    const text = this.draft;
    const workspaceId = this.projectId;
    if (!workspaceId || text.trim().length === 0 || this.plumeRunning() || this.readOnly) {
      return;
    }
    this.plumeOriginal = this.plume()?.phase === 'enriched' ? this.plumeOriginal : text;
    this.plumeFor = workspaceId;
    this.plume.set({ phase: 'running', video: looksLikeVideoRequest(text) });
    this.plumeService.enrich(workspaceId, text).subscribe({
      next: (response) => {
        if (this.plumeFor !== workspaceId || this.plume()?.phase !== 'running') {
          return; // Terminal changé ou panneau fermé entre-temps : on ne réécrit rien.
        }
        this.plume.set({
          phase: 'enriched',
          original: this.plumeOriginal,
          toConfirm: response.toConfirm ?? [],
          sources: response.sources ?? [],
          video: response.mode === 'video',
        });
        this.draftChange.emit(response.enrichedPrompt);
        queueMicrotask(() => this.draftAreaRef?.nativeElement.focus());
      },
      error: (failure: HttpErrorResponse) => {
        if (this.plumeFor !== workspaceId || this.plume()?.phase !== 'running') {
          return;
        }
        this.plume.set({ phase: 'error', message: plumeErrorMessage(failure) });
      },
    });
  }

  /** « Revenir à mon texte » : l'original, à l'identique. */
  restorePlume(): void {
    this.draftChange.emit(this.plumeOriginal);
    this.closePlume();
    this.focusDraft();
  }

  /** Referme Plume sans toucher au brouillon. */
  closePlume(): void {
    this.plume.set(null);
    this.plumeFor = null;
  }

  /** Frappe dans la demande enrichie ; la vider entièrement referme Plume. */
  onPlumeInput(value: string): void {
    this.draftChange.emit(value);
    if (value.length === 0) {
      this.closePlume();
    }
  }

  /** Dans la zone multiligne : Entrée va à la ligne, Ctrl/⌘ + Entrée envoie. */
  onPlumeKeydown(event: KeyboardEvent): void {
    if (event.key === 'Enter' && (event.ctrlKey || event.metaKey)) {
      event.preventDefault();
      this.submit();
    }
  }

  /** La zone multiligne de la demande enrichie. */
  @ViewChild('draftArea') private draftAreaRef?: ElementRef<HTMLTextAreaElement>;

  /**
   * Moteur qui anime ce terminal (F-39 / SF-39-08). **Affiché, jamais choisi** : la pastille dit où
   * le code s'exécute, ce qui est la seule chose que l'utilisateur ait à comprendre. Les mots
   * « Assistant » et « Terminal » ont disparu de l'écran avec les modes qu'ils désignaient.
   */
  @Input() engine: AtelierEngine = 'HOSTED_SANDBOX';

  /**
   * Cible d'exécution du projet (F-38 / SF-38-05). Ce n'est **pas** un mode : c'est un réglage de
   * projet, qui suit donc l'écran unique plutôt que de disparaître avec l'ancienne mise en page
   * (décision D-L4-4).
   */
  @Input() executionTarget: WorkspaceExecutionTarget = 'SANDBOX';

  /**
   * Mode du tour (F-120 / SF-120-02), à l'image du *plan mode* de Claude Code. Contrairement à
   * {@link executionTarget}, c'est bien **un mode** : l'utilisateur le choisit et il est renvoyé à
   * chaque tour (per-tour, pas persisté). `ANSWER_PLAN` : l'agent répond / propose un plan sans
   * exécuter ; `ACT` : panoplie complète. **Défaut `ACT`** pour ne pas surprendre l'usage actuel.
   */
  @Input() mode: AtelierTurnMode = 'ACT';

  /**
   * Un plan a été **soumis à approbation** par le modèle ce tour (F-121 / SF-121-10, `exit_plan_mode`) :
   * le bouton d'exécution devient « Approuver & exécuter » et s'affiche même hors du mode Réponse/Plan.
   */
  @Input() planAwaitingApproval = false;

  /**
   * Plan **reporté** du fil (F-121 / SF-121-10), affiché au repos (aucun tour en cours) : le dernier
   * plan encore actif, restauré à l'ouverture du projet. Vide ⇒ rien n'est affiché.
   */
  @Input() carriedPlan: AtelierPlanStep[] = [];

  /** Bascule de cible en vol : le sélecteur reste inerte le temps de l'aller-retour. */
  @Input() switchingTarget = false;

  /**
   * Vrai quand ce qu'on autorise s'exécutera **sur la machine de l'utilisateur** (F-73 / SF-73-03).
   *
   * <p>C'est ce qui décide d'afficher la mention de portée dans l'invite d'autorisation. En cible
   * `SANDBOX`, rien n'est dit : le bac à sable est jetable et ne touche pas la machine — y écrire
   * la même phrase serait faux. Une cible inconnue n'affiche rien non plus : on n'affirme pas une
   * portée qu'on ne connaît pas.</p>
   */
  get runnerScope(): boolean {
    return this.executionTarget === 'RUNNER';
  }

  /**
   * Dernier état runner relevé (F-38 / SF-38-02), ou `null` tant qu'aucun relevé n'a abouti —
   * « état inconnu » se dit, il ne se devine pas.
   */
  @Input() runnerStatus: RunnerStatus | null = null;

  /** Coupe-circuit en vol : le bouton reste inerte le temps de l'aller-retour. */
  @Input() killingRunner = false;

  /**
   * Limite du bac à sable qui justifie de proposer le runner (F-39 / SF-39-09, décision D6), ou
   * `null` s'il n'y a rien à proposer. Le runner est le chemin **recommandé**, jamais le premier
   * pas : la bande ne tombe qu'au moment où le bac à sable devient réellement la limite.
   */
  @Input() runnerHint: AtelierRunnerRecommendation | null = null;

  /**
   * Tours déjà terminés (demande, commentaire, transcription, coût).
   *
   * <p>L'entrée est adossée à un <b>signal</b> (F-117 / SF-117-07) pour que tout calcul dérivé de la
   * longueur du fil — au premier chef {@link #foldedCount} — se recalcule quand les messages
   * arrivent. Sans cela, un tableau `@Input()` nu n'invalide aucun `computed()` : en prod l'état de
   * reprise (`foldedTurns`) arrive AVANT le fil, `foldedCount` se mémoïsait à 0 sur un fil encore
   * vide et le repli « Voir l'historique » ne s'affichait jamais. Le getter renvoie exactement la
   * référence posée, donc tous les usages existants de {@code this.messages} (dont la clé WeakMap de
   * {@link #questionNumberCache}) sont inchangés.</p>
   */
  @Input()
  set messages(value: AtelierThreadItem[]) {
    this.messagesValue.set(value ?? []);
  }
  get messages(): AtelierThreadItem[] {
    return this.messagesValue();
  }
  private readonly messagesValue = signal<AtelierThreadItem[]>([]);

  /**
   * Nombre de messages à **replier** en tête du fil derrière « Voir l'historique » (F-117 /
   * SF-117-06) : ceux d'avant le dernier **nouveau départ manuel**, tel que l'état de reprise
   * (`GET .../chat/resume`, SF-117-05) le compte. `0` (défaut) ⇒ rien n'est replié — la compaction
   * automatique (SF-117-01), qui ne pose pas le marqueur, laisse donc tout affiché.
   */
  @Input()
  set foldedTurns(value: number) {
    this.foldedTurnsValue.set(value ?? 0);
  }
  private readonly foldedTurnsValue = signal(0);

  /** Tour en cours, ou `null` hors exécution. */
  @Input() streaming: AtelierExecStreamingItem | null = null;

  /**
   * **Compaction manuelle en cours** (F-162 / SF-162-04) : le temps de l'appel « Compacter maintenant ».
   * Affiche la même barre indéterminée que la compaction automatique (SF-162-03), hors tour vivant.
   */
  @Input() compactingNow = false;

  /**
   * **Marqueur de la dernière compaction manuelle** (F-162 / SF-162-04) : « Conversation compactée · N
   * tours résumés », rendu avec le même style que les marqueurs de flux (SF-162-03). `null` : rien à montrer.
   */
  @Input() compactionMarker: AtelierFluxMarker | null = null;

  /** Durée écoulée du run en cours, déjà formatée. */
  @Input() elapsedLabel = '';

  /**
   * **Lecture seule** (F-83 / SF-83-01) : le même terminal, le même flux, **sans un geste**.
   *
   * <p>C'est ce qui permet à la mosaïque de F-83 de montrer <b>le terminal</b> — le vrai, avec le
   * contenu réel de son flux — plutôt qu'une copie qui divergerait à la première retouche. Une
   * tuile montre donc exactement ce qu'un terminal ouvert montre : blocs, sorties, commentaire de
   * l'agent, plan et ligne vivante.</p>
   *
   * <p><b>Ce qui disparaît</b> est tout ce qui sert à <b>agir</b> : la barre d'en-tête, le réglage
   * d'exécution, l'état du poste, la publication, le bandeau de plafond — et l'<b>invite</b>. Le PO
   * l'a posé deux fois : écrire reste un geste pris dans le terminal entier, devant son flux, et
   * les terminaux doivent prendre une <b>très grosse partie de l'écran</b> ; tout ce qui n'est pas
   * du terminal se réduit ici à rien.</p>
   *
   * <p><b>Ce qui ne disparaît pas</b> : une autorisation attendue. Elle perd ses boutons — décider
   * est un geste — mais garde son <b>libellé écrit</b> et la commande en cause. C'est l'exigence
   * non négociable de F-76, et elle vaut plus encore là où l'on regarde quatre choses à la fois.</p>
   */
  @Input() readOnly = false;

  /**
   * **La page ouverte dans le panneau à droite** (F-109 / SF-109-03) : un état d'écran, jamais une adresse.
   * `null` : panneau fermé.
   */
  readonly openedPageId = signal<string | null>(null);

  openPage(pageId: string): void {
    this.openedPageId.set(pageId);
  }

  /**
   * **La galerie Vidéos du sujet** (F-213 / SF-213-03), dans un nouvel onglet : le tour vit dans le flux du
   * terminal, le quitter le tuerait.
   */
  openVideos(): void {
    if (this.projectId) {
      window.open(`/atelier/${encodeURIComponent(this.projectId)}/videos`, '_blank', 'noopener');
    }
  }

  closePage(): void {
    this.openedPageId.set(null);
  }

  /**
   * **Les actions à faire, dans le panneau à droite** (F-154 / SF-154-03) : un état d'écran, comme
   * le panneau d'une page. La pastille de la barre, elle, est visible **sans** ouvrir le panneau —
   * c'est tout son intérêt.
   */
  readonly actionsOpen = signal(false);

  /**
   * Combien d'attentes ouvertes (À faire + Demandé) sur le poste de ce terminal — ou sur le terminal
   * seul s'il est hébergé (F-175 / SF-175-04). Zéro = pas de pastille du tout.
   */
  readonly pendingActions = signal(0);

  /**
   * **Le tableau des attentes** (F-175 / SF-175-04) : ce qui nourrit la bande au-dessus de la saisie.
   * Relu à l'ouverture du terminal, **à chaque fin de tour** et à chaque geste du panneau — la pastille
   * de F-154 ne se relisait qu'au changement de terminal, et une attente inscrite pendant un tour
   * restait invisible.
   */
  readonly attentesBoard = signal<TerminalActionBoard | null>(null);

  private readonly terminalActions = inject(TerminalActionsService);

  openActions(): void {
    this.actionsOpen.set(true);
  }

  /**
   * F-183 — le compteur qui fait relire la bande des routines (proposition validée, routine changée,
   * fin de tour : une routine a pu tourner ou l'agent en proposer une).
   */
  readonly routinesTick = signal(0);

  /**
   * F-231 / SF-231-06 — la dernière visite de ce terminal sur cet appareil, lue à l'entrée AVANT d'inscrire celle-ci :
   * l'encart « Pendant ton absence, via Jarvis » montre ce qui est né à la voix depuis. `undefined` tant que l'entrée
   * n'est pas faite (et toujours dans un volet du split).
   */
  readonly jarvisSince = signal<string | null | undefined>(undefined);

  /** F-183 / SF-183-01 — une routine a changé (panneau ou carte) : la bande se relit. */
  onRoutinesChanged(): void {
    this.routinesTick.update((tick) => tick + 1);
  }

  /**
   * F-183 / SF-183-04 — [Voir] sur une ligne de compte rendu : amène la DERNIÈRE demande de cette routine
   * (« Routine « Nom » (exécution automatique…) ») dans le champ de vision — le compte rendu, c'est la
   * réponse qui la suit.
   */
  revealRoutine(name: string): void {
    const marker = `Routine « ${name} »`;
    const prompts = Array.from(
      (this.hostElement.nativeElement as HTMLElement).querySelectorAll<HTMLElement>('.terminal-question'),
    ).filter((element) => (element.textContent ?? '').includes(marker));
    prompts[prompts.length - 1]?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  }

  /** F-183 / SF-183-01 — [Modifier] sur la carte : ouvre le panneau `/routines` dans le fil. */
  openRoutinesPanel(): void {
    const command = findPanelCommand('routines');
    if (command) {
      // Sans passer par le composer : le brouillon de l'utilisateur reste intact.
      const id = `slash-${this.slashPanelSeq++}`;
      this.slashPanels.update((panels) => [...panels, buildPanel(command, '', id)]);
    }
  }

  closeActions(): void {
    this.actionsOpen.set(false);
    // La reprise a pu être validée dans le panneau : la bande suit, sans rouvrir quoi que ce soit.
    if (this.reviewPending() > 0) {
      this.checkReview(false);
    }
  }

  /**
   * L'état vivant d'une attente pour sa carte dans le fil (F-175 / SF-175-05) : `undefined` tant que le
   * tableau n'est pas chargé, `null` si l'attente n'y est plus (fermée depuis longtemps, hors portée).
   */
  liveAttente(actionId: string): TerminalAction | null | undefined {
    const board = this.attentesBoard();
    if (!board) {
      return undefined;
    }
    return [...board.here, ...board.host].find(a => a.id === actionId) ?? null;
  }

  /** Une carte du fil a fait un geste : la bande et les autres cartes suivent. */
  reloadAttentes(): void {
    if (this.projectId) {
      this.loadActionCount(this.projectId);
    }
  }

  /**
   * « Relancer » (F-175 / SF-175-06, décision D8) : le brouillon rejoint la zone de saisie, le panneau
   * se ferme — **rien n'est envoyé**. L'envoi reste le geste de l'utilisateur.
   */
  /**
   * [Modifier] sur une carte de proposition (F-177 / SF-177-02) : une amorce rejoint la saisie, rien
   * n'est envoyé — l'utilisateur dit ce qu'il veut changer, l'agent repropose.
   */
  onProposalModify(name: string): void {
    const prefix = `Modifie la proposition « ${name} » : `;
    this.draftChange.emit(this.draft ? `${prefix}${this.draft}` : prefix);
  }

  onFollowUp(text: string): void {
    this.draftChange.emit(text);
    this.actionsOpen.set(false);
  }

  /** Le panneau a relu le tableau après un geste : la bande et la pastille suivent. */
  onBoardChanged(board: TerminalActionBoard): void {
    this.applyBoard(board);
  }

  private applyBoard(board: TerminalActionBoard | null): void {
    this.attentesBoard.set(board);
    this.pendingActions.set(board ? board.aFaire + board.demande : 0);
  }

  /**
   * **Le parcours du sujet** (F-176) : Libre par défaut, ou Guidé. Relu à l'ouverture du terminal et
   * à chaque fin de tour. `null` tant que rien n'est chargé — l'en-tête dit alors « Libre ».
   */
  readonly journey = signal<SubjectJourney | null>(null);

  /** Un changement de mode est en cours. */
  readonly journeyBusy = signal(false);

  private readonly journeys = inject(JourneyService);

  /**
   * **Le fil de ce volet** (F-221 / SF-221-03) : le chantier qu'un volet du split montre, ou `null` pour le
   * terminal ordinaire, qui suit le chantier au focus. Avec un fil, la bande du parcours montre CE
   * chantier (vue du fil, focus persisté intact) et ses gestes le visent.
   */
  @Input()
  set laneChantier(value: number | null) {
    const previous = this.laneChantierValue;
    this.laneChantierValue = value ?? null;
    this.laneSignal.set(this.laneChantierValue);
    // F-246 : le volet change de chantier — la bande, la barre et le tableau relisent CE chantier tout de suite ;
    // jamais le parcours du chantier quitté sous le fil du nouveau.
    const workspaceId = this.projectIdValue();
    if (previous !== this.laneChantierValue && workspaceId) {
      this.lastFocusEmitted = undefined;
      this.journey.set(null);
      this.historyRevealed.set(false); // F-246 / SF-246-02 : le contexte du nouveau chantier repart replié
      this.loadJourney(workspaceId);
    }
  }
  get laneChantier(): number | null {
    return this.laneChantierValue;
  }
  private laneChantierValue: number | null = null;
  /** Le même fil, en signal, pour le repli du passé commun (F-246 / SF-246-02). */
  private readonly laneSignal = signal<number | null>(null);

  /**
   * **Le volet de gauche** (F-246 / SF-246-01) : l'écran principal, épinglé sur `laneChantier` (il ne suit plus le
   * focus du serveur). Il garde ce qu'un volet de droite n'a pas : suggestion du chantier parallèle, carte de
   * situation, chantiers ouverts relus pour la carte des volets.
   */
  @Input() primaryPane = false;

  /** « Basculer sur le chantier N » dans un volet épinglé (F-246) : l'écran met N dans CE volet. */
  @Output() showChantier = new EventEmitter<number>();

  /**
   * Un chantier vient d'être ouvert depuis ce volet épinglé (F-246) : l'écran le met dans l'AUTRE volet et y envoie
   * la reprise — elle ne part jamais dans le fil d'où on l'a ouvert.
   */
  @Output() chantierOpened = new EventEmitter<{ number: number; message: string | null }>();

  /** Le fil de chantier affiché, pour ranger un ajout à la main (F-227 / SF-227-03) : le volet, sinon le focus. */
  actionsChantier(): number | null {
    return this.laneChantier ?? focusChantierNumber(this.journey());
  }

  /** Les chantiers ouverts du sujet, auxquels rattacher une attente depuis le panneau (F-227 / SF-227-03). */
  actionsOpenChantiers(): number[] {
    return (this.journey()?.chantiers ?? []).map((c) => c.number);
  }

  /** En-tête de volet du split (F-221 / SF-221-03) : « Chantier N · titre », ou `null` hors split. */
  @Input() paneTitle: string | null = null;

  /** Ce que fait le chantier du volet, dit dans son en-tête : « en autonome », « tour en cours »… */
  @Input() paneActivity: string | null = null;

  /** Les chantiers dont le fil tourne déjà (tour vivant ou course autonome) — F-226 : jamais suggérés. */
  @Input() set activeLanes(value: number[] | null) {
    this.activeLanesValue.set(value ?? []);
  }
  private readonly activeLanesValue = signal<number[]>([]);

  /** Au plus autant de courses en même temps (F-219) : au-delà, on ne suggère plus. */
  static readonly MAX_PARALLEL = 4;

  /** La suggestion est coupée dans le menu (préférence de l'appareil). */
  readonly suggestOff = signal<boolean>(readFlag(SUGGEST_OFF_KEY));

  /** Les suggestions masquées par ✕, jusqu'à ce que l'état du chantier change (clé = numéro + état). */
  private readonly dismissedSuggestions = signal<ReadonlySet<string>>(new Set());

  /** Vrai juste après « Valider et lancer », jusqu'à la fin du tour qui s'ensuit (moment creux). */
  readonly justLaunched = signal(false);

  /** Les chantiers qui peuvent avancer seuls (qui débloque : l'outil). */
  readonly asideCapable = computed<number[]>(() => (this.journey()?.chantiers ?? [])
    .filter((c) => c.unblocker?.who === 'OUTIL').map((c) => c.number));

  /**
   * **⚡ Ch.N peut avancer seul · [Lancer à côté] · ✕** (F-226 / SF-226-01) — sans pop-up, dans la barre du bas,
   * aux seuls moments creux : le chantier affiché attend l'utilisateur ou un tiers (hors tour), juste après
   * « Valider et lancer », ou pendant une course autonome du chantier affiché. Un chantier non affiché, que
   * l'outil peut faire avancer, qui ne tourne pas, avec moins de 4 courses en cours. Données déjà présentes.
   */
  suggestion(): { number: number; title: string | null } | null {
    const j = this.journey();
    if (!j || this.suggestOff() || this.readOnly || (this.laneChantier !== null && !this.primaryPane)) {
      return null;
    }
    const chantiers = j.chantiers ?? [];
    const shown = focusChantierNumber(j);
    const displayed = chantiers.find((c) => c.number === shown);
    const running = this.activeLanesValue();
    if (running.length >= AtelierTerminalComponent.MAX_PARALLEL || !displayed) {
      return null;
    }
    const who = displayed.unblocker?.who;
    const quiet = (!this.submittingValue && (who === 'MOI' || who === 'AUTRUI'))
      || this.justLaunched() || running.includes(displayed.number);
    if (!quiet) {
      return null;
    }
    const dismissed = this.dismissedSuggestions();
    const candidate = chantiers.find((c) => c.number !== shown && c.unblocker?.who === 'OUTIL'
      && !running.includes(c.number) && !dismissed.has(suggestionKey(c)));
    return candidate ? { number: candidate.number, title: candidate.title } : null;
  }

  /** [Lancer à côté] depuis la suggestion, l'onglet de la bande ou une suite : l'overlay « à côté » existant. */
  launchAside(number: number, source: ParallelLaunchRequest['source'] = 'tab'): void {
    if (this.readOnly || !this.projectId) {
      return;
    }
    this.parallelLaunch.emit({ number, mode: null, source });
  }

  /** ✕ sur la suggestion : masquée jusqu'à ce que l'état du chantier change. */
  dismissSuggestion(number: number): void {
    const c = (this.journey()?.chantiers ?? []).find((x) => x.number === number);
    if (!c) {
      return;
    }
    this.dismissedSuggestions.update((set) => new Set([...set, suggestionKey(c)]));
  }

  /** Menu ⚙ : couper ou rétablir la suggestion du chantier parallèle. */
  toggleSuggestions(): void {
    const off = !this.suggestOff();
    this.suggestOff.set(off);
    writeFlag(SUGGEST_OFF_KEY, off);
  }

  /** Les chantiers ouverts du sujet, à chaque relecture du parcours (F-226 : titres et états des onglets du split). */
  @Output() chantiersChange = new EventEmitter<OpenChantier[]>();

  private readonly emitChantiers = effect(() => {
    const journey = this.journey();
    const chantiers = journey?.chantiers ?? [];
    untracked(() => {
      // F-246 : tout volet relit les chantiers ouverts (un chantier clos quitte son volet) ; rien tant que le
      // parcours n'est pas lu — une liste vide veut alors dire « plus aucun chantier », jamais « pas encore lu ».
      if (journey !== null) {
        this.chantiersChange.emit(chantiers);
      }
    });
  });

  /** [Fermer ce volet] (F-221 / SF-221-03) : le chantier continue côté serveur. */
  @Output() closePane = new EventEmitter<void>();

  /**
   * **Lancer un autre chantier en parallèle ?** (F-221 / SF-221-04) — le tableau des chantiers (un autre
   * chantier que celui du volet) ou une suite « Basculer sur le chantier N ». L'écran ouvre l'overlay.
   */
  @Output() parallelLaunch = new EventEmitter<ParallelLaunchRequest>();

  /** Un chantier a été lancé ou repris en main au tableau (F-226 / SF-226-03) : l'écran relit les fils actifs. */
  @Output() lanesChanged = new EventEmitter<void>();

  /**
   * Une suite propose un autre chantier (F-206) : en lecture seule, la bascule d'avant ; sinon l'overlay
   * « en parallèle » (F-221 / SF-221-04), qui garde [Basculer ici].
   */
  onSuiteOtherChantier(number: number): void {
    // F-226 : depuis une suite, « Lancer à côté » (le chantier peut avancer seul) ouvre l'overlay ; [Afficher ici] y reste.
    if (this.readOnly || !this.projectId) {
      this.onSwitchChantier(number);
      return;
    }
    this.parallelLaunch.emit({ number, mode: null, source: 'suite' });
  }

  /**
   * Le chantier au focus a changé (F-221 / SF-221-03) : l'écran ordinaire suit le FIL de ce chantier.
   * Jamais émis par un volet à fil explicite.
   */
  @Output() focusChantierChange = new EventEmitter<number | null>();

  private lastFocusEmitted: number | null | undefined = undefined;

  private readonly emitFocusChange = effect(() => {
    const focus = focusChantierNumber(this.journey());
    const loaded = this.journey() !== null;
    untracked(() => {
      if (!loaded || this.laneChantier !== null || focus === this.lastFocusEmitted) {
        return;
      }
      this.lastFocusEmitted = focus;
      this.focusChantierChange.emit(focus);
    });
  });

  /**
   * **Le parcours en direct** (F-208 / SF-208-03) : l'événement SSE `journey` signale qu'un outil du parcours
   * vient d'être appliqué ; le terminal QUI TOURNE relit son parcours sans attendre la fin du tour — la
   * bande, la barre et le tableau des chantiers suivent.
   */
  private readonly liveJourney = effect(() => {
    if (this.journeys.liveChanges() === 0) {
      return;
    }
    untracked(() => {
      if (this.projectId && this.submittingValue) {
        this.loadJourney(this.projectId);
      }
    });
  });

  /** **Le tableau des chantiers** (F-208 / SF-208-03) : l'overlay est ouvert. */
  readonly boardOpen = signal(false);

  /** Un chantier au moins est ouvert : le bouton « Chantiers » existe. */
  readonly hasOpenChantiers = computed(() => (this.journey()?.chantiers?.length ?? 0) > 0);

  /** Le badge du bouton : les gestes attendus sur tous les chantiers ouverts. */
  readonly chantiersBadge = computed(() => chantiersGestures(this.journey()));

  openBoard(): void {
    this.boardOpen.set(true);
  }

  closeBoard(): void {
    this.boardOpen.set(false);
  }

  /**
   * **Une demande du tableau des chantiers** (F-208 / SF-208-04) — « Faire cette étape », « Relancer
   * l'attente » : posée dans la saisie puis envoyée par le chemin normal, donc **visible dans le fil** ;
   * pendant un tour, elle devient une précision (F-195). Un brouillon en cours part avec elle. L'overlay se
   * ferme pour montrer la demande partie.
   */
  onBoardRequest(text: string): void {
    if (this.readOnly || this.liveLimitReached) {
      return;
    }
    if (this.submittingValue && !this.steerable) {
      this.snackBar.open('Un tour est en cours : attendez sa fin pour lancer cette étape.', 'OK', { duration: 4000 });
      return;
    }
    const draft = (this.draft ?? '').trim();
    this.draftChange.emit(draft.length > 0 ? `${text}\n\n${draft}` : text);
    this.send.emit();
    this.boardOpen.set(false);
  }

  /** Le libellé accessible du bouton « Chantiers ». */
  boardButtonLabel(): string {
    const n = this.chantiersBadge();
    return n > 0 ? `Tableau des chantiers — ${n} geste${n > 1 ? 's' : ''} attendu${n > 1 ? 's' : ''}`
      : 'Tableau des chantiers';
  }

  /** Le menu du terminal : Libre ou Guidé (F-176 / SF-176-01). */
  onJourneyMode(mode: JourneyMode): void {
    const workspaceId = this.projectId;
    if (!workspaceId) {
      return;
    }
    this.journeyBusy.set(true);
    this.journeys.setMode(workspaceId, mode).subscribe({
      next: journey => {
        if (this.projectId === workspaceId) {
          this.journey.set(journey);
        }
        this.journeyBusy.set(false);
      },
      error: () => {
        this.journeyBusy.set(false);
        this.snackBar.open('Le mode du sujet n\'a pas pu être changé.', 'OK', { duration: 4000 });
      },
    });
  }

  /**
   * Un geste sur le parcours (F-176) : [Passer en guidé] / [Rester libre] (SF-176-02). La gateway rend
   * le parcours à jour ; un échec le dit sans rien changer à l'écran.
   */
  onJourneyGesture(gesture: JourneyGesture): void {
    const workspaceId = this.projectId;
    if (!workspaceId) {
      return;
    }
    const before = this.journey();
    const plan = before?.plan;
    // F-222 / SF-222-03 : le geste vise le chantier AFFICHÉ, par son numéro — jamais « le focus du moment » côté
    // serveur, qui a pu changer entre l'affichage et le clic (validation du plan v2 perdue, 29/10).
    const target = this.laneChantier ?? focusChantierNumber(before);
    // F-223 / SF-223-03 : le brouillon tel qu'au CLIC — c'est lui qui part avec une reprise différée.
    const draftAtClick = currentDraft(this.draft);
    let call;
    switch (gesture) {
      case 'accept-guided': call = this.journeys.acceptGuided(workspaceId); break;
      case 'decline-guided': call = this.journeys.declineGuided(workspaceId); break;
      case 'confirm-diagnosis': call = this.journeys.confirmDiagnosis(workspaceId, target); break;
      case 'dismiss-diagnosis': call = this.journeys.dismissDiagnosis(workspaceId, target); break;
      case 'close': call = this.journeys.close(workspaceId, target); break;
      case 'dismiss-close': call = this.journeys.dismissClose(workspaceId, target); break;
      case 'validate-plan':
      case 'validate-plan-only':
        if (!plan) {
          return;
        }
        call = this.journeys.validatePlan(workspaceId, plan.version, target);
        break;
    }
    this.journeyBusy.set(true);
    call.subscribe({
      next: journey => {
        if (this.projectId === workspaceId) {
          // F-221 / SF-221-03 : un geste par chantier rend le parcours AU FOCUS ; un volet relit son fil.
          if (this.laneChantier !== null) {
            this.loadJourney(workspaceId);
          } else {
            this.journey.set(journey);
          }
          // F-246 : « Ouvrir le chantier » depuis un volet épinglé — le nouveau chantier (rendu au focus) va dans
          // l'autre volet et sa reprise part dans SON fil, pas dans celui-ci.
          const opened = gesture === 'accept-guided' && this.laneChantier !== null
            ? focusChantierNumber(journey) : null;
          if (opened !== null && opened !== this.laneChantier) {
            this.chantierOpened.emit({ number: opened,
              message: this.readOnly || this.liveLimitReached ? null : journeyResumeMessage(gesture, before) });
          } else {
            this.resumeAfterGesture(gesture, before, draftAtClick);
          }
          // F-226 / SF-226-01 : juste après « Valider et lancer », un moment creux — la suggestion peut paraître.
          if (gesture === 'validate-plan') {
            this.justLaunched.set(true);
          }
        }
        this.journeyBusy.set(false);
      },
      error: (err: unknown) => {
        this.journeyBusy.set(false);
        // F-222 / SF-222-03 : le geste refusé dit POURQUOI (plan changé depuis, plus rien à valider…) et
        // l'écran se relit — jamais un clic perdu en silence.
        this.snackBar.open(httpErrorMessage(err, 'Le parcours du sujet n\'a pas pu être mis à jour.'), 'OK',
          { duration: 8000 });
        this.loadJourney(workspaceId);
      },
    });
  }

  /** Le chantier au focus du parcours en direct (F-206), ou `null`. */
  focusChantier(): number | null {
    return focusChantierNumber(this.journey());
  }

  /**
   * **[Basculer sur le chantier N]** (F-206 / SF-206-04) — depuis la bande du parcours ou une suite.
   * Un geste de lecture du parcours : il ne relance aucun tour et reste permis pendant un tour.
   */
  onSwitchChantier(number: number): void {
    const workspaceId = this.projectId;
    // F-246 : un volet épinglé ne déplace pas le focus du serveur — l'écran met le chantier dans CE volet.
    if (this.laneChantier !== null) {
      if (workspaceId && number !== this.laneChantier) {
        this.showChantier.emit(number);
      }
      return;
    }
    if (!workspaceId || number === this.focusChantier()) {
      return;
    }
    this.journeyBusy.set(true);
    this.journeys.focus(workspaceId, number).subscribe({
      next: journey => {
        if (this.projectId === workspaceId) {
          this.journey.set(journey);
        }
        this.journeyBusy.set(false);
      },
      error: () => {
        this.journeyBusy.set(false);
        this.snackBar.open('Le parcours du sujet n\'a pas pu être mis à jour.', 'OK', { duration: 4000 });
      },
    });
  }

  /**
   * **Un clic = la décision ET la reprise** (F-176 / SF-176-09, décision D6). Le geste est enregistré
   * par la gateway ; s'il fait avancer le travail, un tour démarre aussitôt par le chemin d'envoi
   * normal, avec un message visible dans le fil (« ✓ Plan v2 validé — exécution lancée. »). Un brouillon
   * en cours part avec lui, rien n'est perdu. Jamais pendant un tour, en lecture seule ou au plafond.
   */
  private resumeAfterGesture(gesture: JourneyGesture, before: SubjectJourney | null, draftAtClick: string): void {
    const message = journeyResumeMessage(gesture, before);
    if (!message || this.readOnly || this.liveLimitReached) {
      return;
    }
    if (this.submittingValue) {
      // F-223 / SF-223-01 : le geste est enregistré TOUT DE SUITE ; seule la reprise attend la fin du tour.
      // SF-223-03 : le brouillon et le chantier visés sont ceux du CLIC, pas ceux de la fin du tour.
      this.deferredResume.set({ workspaceId: this.projectId, chantier: this.actionsChantier(), message,
        draft: draftAtClick });
      return;
    }
    this.emitResume(message, currentDraft(this.draft));
  }

  /** La reprise part avec le brouillon donné (celui du clic) ; un message vide de brouillon part seul. */
  private emitResume(message: string, draft: string): void {
    this.draftChange.emit(draft.length > 0 ? `${message}\n\n${draft}` : message);
    this.send.emit();
  }

  /**
   * La reprise d'un geste fait pendant un tour (F-223 / SF-223-01), envoyée une fois à sa fin. SF-223-03 : elle
   * MÉMORISE au clic le brouillon et le chantier visé, et se voit sous la carte (« Reprise en attente »).
   */
  readonly deferredResume = signal<DeferredResume | null>(null);

  /** Vrai tant qu'une reprise attend la fin du tour. */
  get resumeDeferred(): boolean {
    return this.deferredResume() !== null;
  }

  /** [Annuler] la reprise en attente (F-223 / SF-223-03) : le geste reste enregistré, rien ne repart. */
  cancelDeferredResume(): void {
    this.deferredResume.set(null);
  }

  private flushDeferredResume(): void {
    const pending = this.deferredResume();
    if (!pending) {
      return;
    }
    // Après le cycle courant : l'écran a pu relancer un tour (précisions différées) — on attend alors sa fin.
    queueMicrotask(() => {
      if (this.deferredResume() !== pending || this.submittingValue) {
        return;
      }
      this.deferredResume.set(null);
      if (pending.workspaceId !== this.projectId || this.readOnly || this.liveLimitReached) {
        return;
      }
      // SF-223-03 : un autre chantier est affiché — la reprise l'appliquerait au mauvais chantier. On le dit.
      if (pending.chantier !== this.actionsChantier()) {
        this.snackBar.open(`La reprise du chantier ${pending.chantier ?? ''} n'est pas partie : un autre chantier est affiché. `
          + 'Revenez-y pour relancer.', 'OK', { duration: 8000 });
        return;
      }
      // SF-223-03 : un brouillon retouché pendant le tour n'est jamais envoyé à la place de l'utilisateur —
      // la reprise part seule (avec le brouillon du clic s'il est resté tel quel) et la saisie est rendue.
      const now = currentDraft(this.draft);
      if (now === pending.draft) {
        this.emitResume(pending.message, pending.draft);
        return;
      }
      this.emitResume(pending.message, '');
      if (now.length > 0) {
        this.draftChange.emit(now);
      }
    });
  }

  /**
   * **À qui la main** (F-176 / SF-176-10, D7), sous la saisie — dérivé de l'état du terminal : une
   * autorisation, une question ou un geste du parcours en attente ; sinon un tour en cours ; sinon vous.
   */
  get hand(): Hand {
    return handOf({
      submitting: this.submittingValue,
      pendingConfirmation: this.pendingConfirmation,
      pendingQuestion: this.pendingQuestion,
      journey: this.journey(),
    });
  }

  private readonly hostElement = inject(ElementRef<HTMLElement>);

  /** Ramène en vue ce que l'agent attend (l'ancre « ↑ » de l'indicateur). */
  revealHand(target: HandTarget): void {
    if (target === 'ask') {
      this.revealPendingAsk();
      return;
    }
    const selector = target === 'question' ? 'app-atelier-terminal-demande' : 'app-terminal-journey-strip';
    const element = (this.hostElement.nativeElement as HTMLElement).querySelector(selector);
    element?.scrollIntoView({ behavior: 'smooth', block: 'center' });
  }

  /** La liste des chantiers clos est ouverte (F-176 / SF-176-11). */
  readonly chantiersOpen = signal(false);
  readonly chantiersList = signal<ClosedChantier[]>([]);
  readonly chantiersLoading = signal(false);

  /** « Chantiers clos : N — voir » (F-176 / SF-176-11) : la liste se lit à la demande. */
  onShowChantiers(): void {
    const workspaceId = this.projectId;
    if (!workspaceId) {
      return;
    }
    this.chantiersOpen.set(true);
    this.chantiersLoading.set(true);
    this.journeys.chantiers(workspaceId).subscribe({
      next: list => {
        if (this.projectId === workspaceId) {
          this.chantiersList.set(list);
        }
        this.chantiersLoading.set(false);
      },
      error: () => {
        this.chantiersLoading.set(false);
        this.chantiersOpen.set(false);
        this.snackBar.open('Les chantiers clos n\'ont pas pu être lus.', 'OK', { duration: 4000 });
      },
    });
  }

  /** Le chantier en cours de réouverture (F-295 / SF-295-02). */
  readonly chantierReopening = signal<number | null>(null);

  /**
   * **[Rouvrir]** un chantier fermé automatiquement (F-295 / SF-295-02) : il revient dans sa phase d'avant, au focus ;
   * le parcours et la liste sont relus, et le chantier est mis à l'écran — l'utilisateur vient de le demander.
   */
  onReopenChantier(number: number): void {
    const workspaceId = this.projectId;
    if (!workspaceId || this.readOnly) {
      return;
    }
    this.chantierReopening.set(number);
    this.journeys.reopenChantier(workspaceId, number).subscribe({
      next: journey => {
        this.chantierReopening.set(null);
        if (this.projectId !== workspaceId) {
          return;
        }
        this.journey.set(journey);
        this.chantiersOpen.set(false);
        this.showChantier.emit(number);
      },
      error: () => {
        this.chantierReopening.set(null);
        this.snackBar.open('Le chantier ' + number + ' n\'a pas pu être rouvert.', 'OK', { duration: 4000 });
        this.onShowChantiers();
      },
    });
  }

  /** Relit le parcours ; un échec laisse l'affichage tel quel (jamais un faux « Guidé »). */
  loadJourney(workspaceId: string): void {
    this.journeys.get(workspaceId, this.laneChantier).subscribe({
      next: journey => {
        if (this.projectId === workspaceId) {
          this.journey.set(journey);
        }
      },
      error: () => undefined,
    });
  }

  /** Combien d'attentes héritées restent « à vérifier » (F-175 / SF-175-07) — la bande le dit. */
  readonly reviewPending = signal(0);

  /**
   * **La reprise de l'existant** (F-175 / SF-175-07, décision D9) : s'il reste des attentes héritées à
   * vérifier, le panneau s'ouvre **une fois par session** pour les présenter. Rien n'y change sans la
   * validation de l'utilisateur ; « Plus tard » le referme.
   */
  private checkReview(autoOpen: boolean): void {
    if (this.readOnly) {
      return;
    }
    this.terminalActions.review().subscribe({
      next: items => {
        const count = items?.length ?? 0;
        this.reviewPending.set(count);
        if (autoOpen && count > 0 && !AtelierTerminalComponent.reviewShownThisSession()) {
          AtelierTerminalComponent.markReviewShown();
          this.actionsOpen.set(true);
        }
      },
      error: () => this.reviewPending.set(0),
    });
  }

  private static readonly REVIEW_SHOWN_KEY = 'cg.attentes.reprise.vue';

  private static reviewShownThisSession(): boolean {
    try {
      return sessionStorage.getItem(AtelierTerminalComponent.REVIEW_SHOWN_KEY) === '1';
    } catch {
      return true; // stockage indisponible : ne pas rouvrir à chaque terminal
    }
  }

  private static markReviewShown(): void {
    try {
      sessionStorage.setItem(AtelierTerminalComponent.REVIEW_SHOWN_KEY, '1');
    } catch {
      // rien : au pire, la reprise se présentera de nouveau
    }
  }

  /**
   * Relit le tableau des attentes du terminal. Un échec laisse la bande et la pastille éteintes :
   * mieux vaut ne rien annoncer qu'annoncer un chiffre faux.
   */
  private loadActionCount(workspaceId: string): void {
    this.terminalActions.board(workspaceId).subscribe({
      next: board => {
        if (this.projectId === workspaceId) {
          this.applyBoard(board);
        }
      },
      error: () => this.applyBoard(null),
    });
  }

  /**
   * **Ce terminal est le terminal Teams** (F-89 / SF-89-03). C'est de cette marque, et d'elle
   * seule, que découlent la <b>peau</b> — sa surface « Prune » et le flux en prose plutôt qu'en
   * monospace — et le droit d'afficher des <b>blocs riches</b>.
   *
   * <p><b>La règle non négociable du volet, tenue ici pour la troisième fois</b> : <i>un terminal
   * de projet reste textuel pour toujours</i>. Sans cette marque, un bloc porteur de carte est rendu
   * <b>en texte</b> — jamais masqué : masquer ferait disparaître une information sans le dire, et
   * la règle interdit la carte, pas le contenu.</p>
   *
   * <p><b>Le basculement est chromatique et typographique</b> (SF-89-07, charte §15) : la surface
   * prend les jetons `--cg-terminal-teams-*`, pour qu'un terminal Teams se reconnaisse au premier
   * regard à côté d'un terminal de poste ; le flux passe en prose. La même marque, posée sur une
   * tuile de mosaïque, lui donne la même peau.</p>
   */
  @Input()
  set teamsTerminal(value: boolean | null | undefined) {
    this.teamsTerminalValue.set(value === true);
  }
  get teamsTerminal(): boolean {
    return this.teamsTerminalValue();
  }

  /** Terminal Teams : son fil ramène à la Vigie (F-106 / SF-106-03). */
  private readonly teamsTerminalValue = signal(false);

  /**
   * Vrai pendant un envoi : un tour tourne. Le passage de vrai à faux est **la fin du tour**.
   *
   * <p>F-192 / SF-192-03 : la suite prédite de F-144 (appel séparé au modèle rapide) est retirée — les
   * suites viennent désormais de l'agent principal, avec sa réponse (« Et maintenant ? »).</p>
   */
  @Input()
  set submitting(value: boolean) {
    const wasSubmitting = this.submittingValue;
    this.submittingValue = value === true;
    if (wasSubmitting && !this.submittingValue) {
      // F-226 / SF-226-01 : le tour qui suivait « Valider et lancer » est fini ; la règle ordinaire reprend.
      if (!this.deferredResume()) {
        this.justLaunched.set(false);
      }
      // F-223 / SF-223-01 : le geste validé pendant le tour relance le travail maintenant qu'il est fini.
      this.flushDeferredResume();
      // F-175 / SF-175-04 : le tour a pu inscrire, faire avancer ou proposer de fermer une attente —
      // la bande se relit à chaque fin de tour.
      if (this.projectId) {
        this.loadActionCount(this.projectId);
        // F-176 : le tour a pu faire avancer le parcours (proposition, plan, phase).
        this.loadJourney(this.projectId);
        // F-183 : l'agent a pu proposer une routine — la carte en tête du fil se relit.
        this.routinesTick.update((tick) => tick + 1);
        // F-311 / SF-311-04 : le relevé des décisions suit le tour ; la ligne arrive sans recharger.
        this.decisionNotes.turnEnded();
      }
    }
  }
  get submitting(): boolean {
    return this.submittingValue;
  }
  private submittingValue = false;

  /**
   * **Réponse non reçue** (F-131 / SF-131-01) : le dernier tour a été lancé mais le transport est
   * tombé sans réponse rendue. À `true`, une bannière honnête « Réponse non reçue — Rejouer ? »
   * remplace le spinner et propose de rejouer la dernière requête.
   */
  @Input() unanswered = false;

  /** Vrai pendant la vérification serveur « tour actif ? » qui précède un rejeu (F-131). */
  @Input() replaying = false;

  /**
   * Un message envoyé pendant un tour devient une **précision** (F-84 / SF-84-06) : le champ reste
   * actif et le bouton dit « Préciser ». Vrai pour la boucle maison (terminal de projet, de poste,
   * Teams) ; faux pour le bac à sable hébergé, qui n'a pas de précision.
   */
  @Input() steerable = false;

  /** Saisie courante (le parent reste propriétaire de l'état). */
  @Input() draft = '';

  /**
   * F-282 / SF-282-04 — « ↪ Suite » allumé : le prochain envoi prolonge la réponse précédente (ou, pendant un tour,
   * complète la demande en cours). Le parent reste propriétaire de l'état et le rééteint après l'envoi.
   */
  @Input() continuation = false;

  /**
   * Chemins relatifs des fichiers du projet (F-121 / SF-121-24) — la matière de l'autocomplétion
   * des @-mentions. Fournis par le parent (signal `tree()` / `WorkspaceDetail.files`), déjà chargés.
   */
  @Input() filePaths: string[] = [];

  /**
   * Projet adossé à un dépôt Git (F-31 / SF-31-04) : le bouton de publication n'apparaît que là.
   */
  @Input() gitProject = false;

  /** Publication en cours : le bouton reste inerte tant que le tour n'est pas fini. */
  @Input() publishing = false;

  /**
   * Demande d'interruption en vol (F-32 / SF-32-02) : le bouton reste inerte le temps que la demande
   * parte. L'arrêt lui-même vient à une frontière sûre, plus tard.
   */
  @Input() interrupting = false;

  /** Dernière publication, ou `null`. Conservée à l'écran : c'est là que se trouve le lien de PR. */
  @Input() pushResult: GitPushResult | null = null;

  /**
   * Pull request ouverte pour cette publication (F-31 / SF-31-05), ou `null` tant qu'aucune n'a été
   * demandée. Son URL est **constatée par le backend** auprès de GitHub, jamais fabriquée.
   */
  @Input() pullRequest: GitPullRequestResult | null = null;

  /** Ouverture de pull request en vol : le bouton reste inerte le temps du tour. */
  @Input() openingPullRequest = false;

  /**
   * Chemin du fichier d'instructions du projet (F-34 / SF-34-02), ou `null` s'il n'en porte pas.
   * Sans lui, rien ne dit à l'écran que l'agent suit des consignes propres à ce projet.
   */
  @Input() instructionsPath: string | null = null;

  /**
   * Demande d'autorisation en attente (F-33 / SF-33-03), ou `null`. Tant qu'elle est là, la session
   * est en pause : c'est la décision de l'utilisateur qui la relance.
   */
  @Input() pendingConfirmation: AtelierPendingConfirmation | null = null;

  /** Le projet demande l'autorisation avant chaque commande (F-33 / SF-33-01). */
  @Input() askBeforeBash = false;

  /** Bascule de l'option en vol : le bouton reste inerte le temps de l'enregistrement. */
  @Input() togglingConfirmation = false;

  /**
   * Temps restant à la demande d'autorisation, déjà mis en mots par le parent (F-47 / SF-47-02).
   * `null` quand la gateway n'a annoncé aucun délai : l'invite n'affiche alors rien plutôt qu'un
   * chiffre inventé. Le composant reste une vue — il ne compte pas, il montre.
   */
  @Input() confirmationCountdown: string | null = null;

  /**
   * Question(s) structurée(s) en attente (F-164 / SF-164-02), ou `null`. Comme la demande
   * d'autorisation, tant qu'elle est là le tour est en pause : c'est la réponse de l'utilisateur qui
   * le relance. L'état vit dans le parent ; la carte de rendu ({@code app-atelier-terminal-demande})
   * la reçoit et émet la réponse composée.
   */
  @Input() pendingQuestion: AtelierPendingQuestion | null = null;

  /**
   * Temps restant à la question en attente, déjà mis en mots par le parent (F-47 / SF-47-02).
   * `null` quand aucun délai n'est connu : la carte n'affiche alors aucun chiffre.
   */
  @Input() questionCountdown: string | null = null;

  /** Réponse composée à la question en attente (F-164 / SF-164-02), relayée au parent qui la poste. */
  @Output() questionAnswer = new EventEmitter<AtelierAnswerRequest>();

  /**
   * Ce terminal **vit** : il tient une place au registre (F-70 / SF-70-01). C'est ce qui allume la
   * pastille et le mot « connecté » dans la barre.
   */
  @Input() live = false;

  /**
   * Le plafond a **refusé** cette place. Le seul cas qui bloque l'envoi : un refus explicite vaut
   * mieux qu'un agent qu'on croit actif et qui dort. Une panne réseau, elle, ne bloque rien.
   */
  @Input() liveLimitReached = false;

  /** Les terminaux vivants, nommés : le bandeau de refus doit dire **lequel fermer**. */
  @Input() liveTerminals: LiveTerminalEntry[] = [];

  /**
   * **L'état de la liaison Teams** (F-87 / SF-87-03), ou `null` quand il n'a pas lieu d'être relevé
   * — projet sans machine, runner absent. Il ne porte **aucune action** : c'est une fenêtre sur un
   * état, pas un panneau de contrôle.
   */
  @Input() teamsLink: TeamsLink | null = null;

  /**
   * **Le volet Teams n'est pas actif sur ce compte** (F-89 / SF-89-04). Ne vaut que sur un terminal
   * Teams : le bandeau le dit, avec les deux gestes qui l'ouvrent, sans rien retirer du fil.
   */
  @Input() teamsOptionInactive = false;

  /** Conduit à la saisie d'un code d'accès (F-89 / SF-89-04) — l'essai du volet Teams. */
  @Output() openAccessCode = new EventEmitter<void>();

  /**
   * F-294 / SF-294-02 — le bouton « changer de sujet » après le fil d'Ariane (volet principal seulement), et le
   * nombre de sujets du poste qui attendent un geste. Le sélecteur lui-même est ouvert par l'écran parent.
   */
  @Input() subjectSwitch = false;
  @Input() subjectSwitchWaiting = 0;
  @Output() openSubjectSwitcher = new EventEmitter<void>();

  @Output() draftChange = new EventEmitter<string>();
  /** F-282 / SF-282-04 — l'utilisateur bascule « ↪ Suite ». */
  @Output() continuationChange = new EventEmitter<boolean>();
  @Output() send = new EventEmitter<void>();
  /** Rejoue la dernière requête utilisateur comme nouveau tour (F-131 / SF-131-01). */
  @Output() replay = new EventEmitter<void>();
  /**
   * Filet HUMAIN de rappel (F-162 / SF-162-05) : l'utilisateur juge que le modèle a « perdu un
   * détail » d'un échange ancien. Le parent relance un tour CIBLÉ en invitant explicitement le
   * modèle à appeler `recall` (SF-162-01) sur le sujet de la question précédente — un rappel
   * chirurgical, PAS un « recharge tout ».
   */
  @Output() recallContext = new EventEmitter<void>();
  @Output() quit = new EventEmitter<void>();
  /** Nouveau départ (F-117 / SF-117-03) : Claude repart sans le contexte des tours précédents. */
  @Output() restart = new EventEmitter<void>();
  /**
   * Compacter maintenant (F-162 / SF-162-04) : compaction **douce** à la demande — elle allège le
   * contexte en résumant les vieux tours **et garde le résumé**, contrairement au « Nouveau départ ».
   */
  @Output() compactNow = new EventEmitter<void>();
  /** F-183 / SF-183-02 — une routine vient d'être lancée ici : le parent se rebranche sur son tour. */
  @Output() routineStarted = new EventEmitter<void>();
  /** F-292 / SF-292-04 — un sujet a été restauré depuis `/corbeille` : le parent relit la liste des sujets. */
  @Output() subjectsChanged = new EventEmitter<void>();
  @Output() resetSandbox = new EventEmitter<void>();
  @Output() openFiles = new EventEmitter<void>();
  @Output() publish = new EventEmitter<void>();
  /** Demande d'arrêt du run en cours (F-32 / SF-32-02). */
  @Output() interrupt = new EventEmitter<void>();
  /** Rejoue la prise de place après un refus — le bouton « Réessayer » du bandeau. */
  @Output() retryLive = new EventEmitter<void>();
  /** Ouverture du fichier d'instructions du projet (F-34 / SF-34-02). */
  @Output() openInstructions = new EventEmitter<void>();

  /**
   * F-89 / SF-89-11 : dans le bloc d'échec de lecture Teams, l'utilisateur choisit **Réessayer**
   * (relance la lecture Teams) ou **Chercher dans le projet à la place** (autorise le repli). Chaque
   * clic dépose une précision (SF-84-06) ; l'agent la lira au tour vivant, ou elle partira comme un
   * message s'il n'y en a plus.
   */
  @Output() teamsRetryRead = new EventEmitter<void>();
  @Output() teamsSearchProject = new EventEmitter<void>();
  /** Décision sur la demande en attente (F-33 / SF-33-03) : `true` autorise, `false` refuse. */
  @Output() confirmDecision = new EventEmitter<boolean>();

  /**
   * Autorise toutes les commandes du message en cours (F-38 / SF-38-20). Séparé de
   * {@link #confirmDecision} : ce n'est pas un cran de plus sur la même échelle, c'est un autre
   * geste — on autorise la suite d'un travail dont on vient de voir le premier pas.
   */
  @Output() confirmAll = new EventEmitter<void>();

  /**
   * Autorise **durablement** cette commande dans ce projet (F-121 / SF-121-02-FE) : la gateway
   * écrit une règle de permission persistante. Encore un autre geste que {@link #confirmAll} — la
   * portée n'est plus le tour mais le projet, sans limite de durée. Proposé uniquement quand la
   * gateway l'annonce (`allowAlwaysOffered`).
   */
  @Output() confirmAlways = new EventEmitter<void>();
  /** Ouverture du champ de motif de refus. */
  @Output() denyWithReason = new EventEmitter<void>();
  /** Saisie du motif de refus (le parent reste propriétaire de l'état). */
  @Output() reasonChange = new EventEmitter<string>();
  /** Bascule de l'option « demander avant d'exécuter » (F-33 / SF-33-01). */
  @Output() toggleAskBeforeBash = new EventEmitter<void>();

  /**
   * Ouvre l'écran de facturation (F-36 / SF-36-04) : proposé quand un tour s'est arrêté sur le
   * plafond de dépense du run, en second recours — relancer débloque dans le cas courant.
   */
  @Output() openBilling = new EventEmitter<void>();
  /** Demande d'ouverture de la pull request de la branche publiée (F-31 / SF-31-05). */
  @Output() openPullRequest = new EventEmitter<void>();

  /** Bascule de la cible d'exécution du projet (F-38 / SF-38-05, D-L4-4). */
  @Output() executionTargetChange = new EventEmitter<WorkspaceExecutionTarget>();
  /** Changement du mode du tour « Réponse/Plan » ↔ « Agir » (F-120 / SF-120-02). */
  @Output() modeChange = new EventEmitter<AtelierTurnMode>();
  /** « Passer à l'exécution » : demande de bascule du mode vers `ACT` (F-120 / SF-120-02). */
  @Output() switchToAct = new EventEmitter<void>();
  /** Relevé manuel de l'état runner (F-38 / SF-38-06). */
  @Output() refreshRunner = new EventEmitter<void>();
  /** Ouverture du journal d'activité de la machine (F-38 / SF-38-08). */
  @Output() openRunnerAudit = new EventEmitter<void>();
  /** Coupe-circuit : coupe la liaison avec la machine (F-38 / SF-38-08). */
  @Output() killRunner = new EventEmitter<void>();
  /** « Plus tard » sur la proposition de runner (F-39 / SF-39-09). */
  @Output() dismissRunnerHint = new EventEmitter<void>();

  // -------------------------------------------------- F-115 / SF-115-02 : dépôt de fichiers

  /** Un dépôt est en cours (barre de progression + bouton annuler). */
  @Input() depositing = false;
  /** Progression du dépôt en cours, 0–100, ou `null` si indéterminée. */
  @Input() depositProgress: number | null = null;
  /**
   * F-169 / SF-169-01 — Pièces jointes JOINTES AU MESSAGE, rendues comme des puces DANS le composer
   * (et non plus dans une bande figée hors du fil, jamais purgée). Une puce de succès porte
   * `path` + `sizeLabel` ; `error` / `cancelled` deviennent des puces d'échec / d'annulation. Le
   * parent vide ce tableau à l'envoi (purge à l'envoi) et sur retrait d'une puce.
   */
  @Input() depositNotices: TerminalDepositNotice[] = [];

  /** Fichiers choisis par glisser, coller ou trombone : le parent les dépose (D1, présentation seule). */
  @Output() filesSelected = new EventEmitter<File[]>();
  /**
   * F-201 / SF-201-02 — Position du curseur dans la saisie au moment du collage / glisser / choix,
   * émise juste AVANT {@link filesSelected} : le parent y posera les marqueurs `[Image #N]`.
   */
  @Output() filesCaret = new EventEmitter<number>();
  /** Annulation du dépôt en cours. */
  @Output() depositCancel = new EventEmitter<void>();
  /** F-283 / SF-283-03 — Le bouton « Teams » est montré (sujet sur un poste qui peut lire Teams). */
  @Input() teamsUiaShown = false;
  /** F-283 / SF-283-03 — Une lecture de Teams est en cours. */
  @Input() teamsUiaBusy = false;
  /**
   * F-283 / SF-283-03 — Lire la conversation Teams ouverte sur le poste : le curseur part d'abord par
   * {@link filesCaret}, le parent y insérera le bloc et les marqueurs des captures.
   */
  @Output() teamsUiaRead = new EventEmitter<TeamsUiaScope | null>();
  /** F-298 / SF-298-02 — les portées du menu ▾ accolé au bouton. */
  readonly teamsScopes = TEAMS_SCOPES;
  /**
   * F-285 / SF-285-02 — l'aperçu Teams du composer (`null` : fermé). F-298 : `scope` = la portée demandée.
   * F-302 / SF-302-02 : une capture qui a reconnu des messages envoyés fait relire l'état « Envoyé » des encarts.
   */
  @Input() set teamsPreview(value: { workspaceId: string; loading: boolean; result: TeamsUiaCollectResult | null;
    scope?: TeamsUiaScope | null; unreadList?: TeamsUnreadList | null } | null) {
    const before = this.teamsPreviewValue?.result?.id ?? null;
    this.teamsPreviewValue = value;
    const result = value?.result ?? null;
    if (value && result && result.id !== before) {
      this.markedProposals.set(new Set());
      if ((result.detection?.detected?.length ?? 0) > 0 && this.projectId === value.workspaceId) {
        this.loadSentBlocks(value.workspaceId);
      }
    }
  }

  get teamsPreview(): { workspaceId: string; loading: boolean; result: TeamsUiaCollectResult | null;
    scope?: TeamsUiaScope | null; unreadList?: TeamsUnreadList | null } | null {
    return this.teamsPreviewValue;
  }

  private teamsPreviewValue: { workspaceId: string; loading: boolean; result: TeamsUiaCollectResult | null;
    scope?: TeamsUiaScope | null; unreadList?: TeamsUnreadList | null } | null = null;

  /** F-302 / SF-302-02 — les propositions de l'aperçu marquées envoyées par l'utilisateur (`messageId#rang`). */
  readonly markedProposals = signal<ReadonlySet<string>>(new Set());
  /** F-302 / SF-302-02 — la proposition en cours de marquage. */
  readonly markingProposal = signal<string | null>(null);
  /** F-285 / SF-285-02 — « Tout inclure » en cours. */
  @Input() teamsPreviewBusy = false;
  /** F-285 / SF-285-02 — le poste lu (« Lecture de Teams sur … »). */
  @Input() teamsHostName: string | null = null;
  /** F-303 / SF-303-02 — le poste sait déposer un brouillon dans Teams (bouton sur les blocs ```message). */
  @Input() teamsDeposit = false;
  /** F-303 — le bloc en cours de dépôt (`messageId:index`). */
  readonly teamsDepositing = signal<string | null>(null);
  /**
   * F-303 — le résultat d'un dépôt sous son encart : la phrase à lire, et les conversations à choisir quand le
   * destinataire est ambigu ou introuvable (rien n'a bougé dans Teams).
   */
  readonly depositOutcome = signal<{ key: string; result: TeamsDepositResult } | null>(null);
  /** F-285 / SF-285-02 — la carte Teams ajoutée au message en préparation (puce du composer). */
  @Input() teamsAttached: { title: string; count: number } | null = null;
  @Output() teamsPreviewAdd = new EventEmitter<void>();
  @Output() teamsPreviewCancel = new EventEmitter<void>();
  @Output() teamsPreviewIncludeAll = new EventEmitter<void>();
  /** F-299 / SF-299-02 — « Relever » : le relevé des conversations non lues part (Teams passe au premier plan). */
  @Output() teamsUnreadConfirm = new EventEmitter<void>();
  /**
   * F-299 / SF-299-03 — vrai seulement dans le **terminal du poste** (`hostTerminal`, vue globale) : l'entrée « Toutes
   * mes conversations non lues » n'existe que là (la gateway refuse ailleurs).
   */
  @Input() teamsUnreadAllowed = false;
  /**
   * F-300 / SF-300-03 — l'écran de ventilation ouvert sur ce relevé des non lues (`null` : fermé). Terminal du poste
   * seulement ; il remplace l'aperçu du relevé le temps de ventiler.
   */
  readonly teamsRoutingFor = signal<string | null>(null);

  /** F-300 / SF-300-03 — « Ventiler vers les sujets » est proposé sur le résultat d'un relevé des non lues. */
  canRouteTeams(): boolean {
    const open = this.teamsPreview;
    return this.teamsUnreadAllowed && !!open && !open.loading && open.scope === 'unread' && !!open.result
      && (open.result.messages?.length ?? 0) > 0;
  }

  openTeamsRouting(): void {
    const id = this.teamsPreview?.result?.id;
    if (id) {
      this.teamsRoutingFor.set(id);
    }
  }

  /** Fermé : si quelque chose a été déposé dans les sujets, le relevé du terminal du poste est retiré (annulé). */
  onTeamsRoutingClosed(deposited: boolean): void {
    this.teamsRoutingFor.set(null);
    if (deposited) {
      this.teamsPreviewCancel.emit();
    }
  }
  @Output() teamsOpenSubject = new EventEmitter<string>();
  @Output() teamsOpenCapture = new EventEmitter<TeamsCaptureRef>();
  @Output() teamsAttachedRemove = new EventEmitter<void>();
  /** F-285 / SF-285-03 — les cartes du raccourci en attente de validation (au-dessus de la saisie). */
  @Input() teamsPending: TeamsUiaCollectResult[] = [];
  /** F-285 / SF-285-03 — la carte en cours de validation. */
  @Input() teamsPendingBusy: string | null = null;
  @Output() teamsPendingValidate = new EventEmitter<string>();
  @Output() teamsPendingDismiss = new EventEmitter<string>();
  /**
   * F-169 / SF-169-01 — Retrait d'une pièce jointe avant l'envoi (croix de la puce). On émet l'`id`
   * de la notice ; le parent retire la référence de son état front (aucun endpoint backend de
   * suppression n'est inventé — comportement documenté dans la mini-spec).
   */
  @Output() depositRemove = new EventEmitter<string>();
  /** [Ouvrir le sujet] sur une carte de passation (F-179 / SF-179-02) : l'écran ouvre le sujet. */
  @Output() openSubject = new EventEmitter<AtelierSubjectHandoff>();

  /**
   * **Le bouton « Actions rapides »** (F-275 / SF-275-03) : présent seulement si l'écran le demande (volet principal de
   * l'Atelier) — jamais en lecture seule, au volet d'un chantier ni au terminal Teams.
   */
  @Input() quickActions = false;

  /** Une action rapide cliquée : l'écran la lance dans le bon terminal (F-275 / SF-275-03). */
  @Output() quickAction = new EventEmitter<QuickAction>();
  /** Le terminal d'où vient ce sujet (F-179 / SF-179-02), ou `null` : la bande « Ouvert depuis… ». */
  @Input() handoffFromName: string | null = null;
  /** « Revenir » au terminal d'origine (F-179 / SF-179-02). */
  @Output() handoffReturn = new EventEmitter<void>();

  /**
   * Nom court d'une pièce jointe (dernier segment du chemin), pour une puce compacte. Le chemin
   * complet reste lisible en `title` (survol). Vide si le chemin est absent.
   */
  shortName(path: string | undefined): string {
    if (!path) {
      return '';
    }
    const segments = path.split('/').filter((segment) => segment.length > 0);
    return segments.length > 0 ? segments[segments.length - 1] : path;
  }

  /** Vrai dès qu'au moins une pièce a été déposée avec succès (pilote le libellé « joint au message »). */
  get hasAttachments(): boolean {
    return this.depositNotices.some((notice) => !notice.error && !notice.cancelled);
  }

  /**
   * Taille d'une pièce jointe rendue dans la bulle (F-169 / SF-169-03), en octets humanisés
   * (« 2,3 Mo »). Réutilise l'utilitaire partagé, comme le composer côté parent.
   */
  fileSizeLabel(size: number): string {
    return humanFileSize(size);
  }

  /** Champ de fichier caché ouvert par le trombone. */
  @ViewChild('depositInput') private depositInput?: ElementRef<HTMLInputElement>;

  /** Vrai pendant qu'un fichier survole le terminal — pilote le voile « Déposer ici ». */
  readonly dragging = signal(false);

  /** Un glisser porte-t-il des fichiers ? (on ignore un glisser de texte / de sélection). */
  private dragHasFiles(event: DragEvent): boolean {
    const types = event.dataTransfer?.types;
    return types ? Array.from(types).includes('Files') : false;
  }

  onDragOver(event: DragEvent): void {
    if (!this.dragHasFiles(event)) {
      return;
    }
    // Sans preventDefault, le navigateur ouvrirait le fichier au lâcher, hors de l'application.
    event.preventDefault();
    this.dragging.set(true);
  }

  onDragLeave(event: DragEvent): void {
    // Ne retirer le voile qu'en quittant vraiment le terminal, pas en survolant un enfant.
    const related = event.relatedTarget as Node | null;
    const host = event.currentTarget as Node | null;
    if (related && host && host.contains(related)) {
      return;
    }
    this.dragging.set(false);
  }

  onDrop(event: DragEvent): void {
    event.preventDefault();
    this.dragging.set(false);
    const files = this.extractFiles(event.dataTransfer);
    if (files.length > 0) {
      this.emitFiles(files);
    }
  }

  /** Émet la position du curseur puis les fichiers (F-201 / SF-201-02 : marqueurs au curseur). */
  private emitFiles(files: File[]): void {
    this.filesCaret.emit(this.caretSelection().start);
    this.filesSelected.emit(files);
  }

  /**
   * Sélection courante du champ de saisie. Un champ sans focus garde sa dernière sélection ; sans
   * champ (rendu partiel, tests), on vise la fin du brouillon.
   */
  private caretSelection(): { start: number; end: number } {
    const field = this.draftFieldRef?.nativeElement;
    const length = (this.draft ?? '').length;
    const start = field?.selectionStart ?? length;
    const end = field?.selectionEnd ?? start;
    // Le champ peut être en retard sur le brouillon (valeur posée par le parent) : on borne.
    return { start: Math.min(start, length), end: Math.min(Math.max(end, start), length) };
  }

  /**
   * F-201 / SF-201-02 — Retire une pièce jointe ET son marqueur du champ : ce qu'on voit est ce qui part.
   */
  removeAttachment(notice: TerminalDepositNotice): void {
    if (notice.marker && (this.draft ?? '').includes(notice.marker)) {
      this.draftChange.emit(removeMarker(this.draft, notice.marker));
    }
    this.depositRemove.emit(notice.id);
  }

  /**
   * F-201 / SF-201-02 — L'utilisateur a effacé un marqueur à la main : la pièce correspondante est
   * retirée (pièce jointe comme texte collé). Le champ fait foi.
   */
  private pruneVanishedMarkers(value: string): void {
    for (const notice of vanishedMarkers(value, this.depositNotices)) {
      this.depositRemove.emit(notice.id);
    }
    const kept = this.pastes().filter((paste) => (value ?? '').includes(referenceOf(paste.index)));
    if (kept.length !== this.pastes().length) {
      this.pastes.set(kept);
    }
  }

  /**
   * Collage (Cmd/Ctrl+V) d'une image ou d'un fichier dans le terminal (comme Claude Code). Un collage
   * de texte seul est ignoré — c'est le champ de saisie qui s'en charge.
   */
  @HostListener('paste', ['$event'])
  onPaste(event: ClipboardEvent): void {
    const files = this.extractFiles(event.clipboardData);
    if (files.length > 0) {
      event.preventDefault();
      this.emitFiles(files);
      return;
    }
    // F-146 / SF-146-01 — UN LONG TEXTE COLLÉ NE NOIE PAS LA SAISIE. Le champ tient sur une ligne :
    // y déverser trois cents lignes le rend illisible. On y met une RÉFÉRENCE, et le texte complet
    // revient à l'envoi. Un collage court n'est pas replié : ce qui tient dans le champ y reste.
    if (this.readOnly) {
      return;
    }
    const text = event.clipboardData?.getData('text/plain') ?? '';
    if (!shouldFold(text)) {
      return;
    }
    event.preventDefault();
    // F-201 / SF-201-02 : numérotation monotone (jamais `length + 1`, qui redonnait un numéro encore
    // porté après un retrait) et référence posée AU CURSEUR, à la place de la sélection.
    const index = ++this.pasteCounter;
    this.pastes.update((all) => [...all, { index, text, lines: countLines(text) }]);
    const selection = this.caretSelection();
    const result = insertAtCaret(this.draft, selection.start, referenceOf(index), selection.end);
    this.draftChange.emit(result.draft);
    this.placeCaret(result.caret);
  }

  /** Dernier numéro de texte collé attribué dans ce brouillon (remis à zéro à l'envoi). */
  private pasteCounter = 0;

  /** Repose le curseur après une insertion, une fois la nouvelle valeur reflétée dans le champ. */
  private placeCaret(caret: number): void {
    const field = this.draftFieldRef?.nativeElement;
    if (!field) {
      return;
    }
    setTimeout(() => {
      try {
        field.setSelectionRange(caret, caret);
      } catch {
        // Champ non encore mis à jour : sans gravité, le texte est en place.
      }
    });
  }

  /**
   * Les textes collés mis de côté pour ce message (F-146 / SF-146-01).
   *
   * <p>Ils vivent le temps du message : après l'envoi, la liste repart de zéro — un collage du
   * message précédent n'a rien à faire dans le suivant.</p>
   */
  readonly pastes = signal<PastedText[]>([]);

  /**
   * Où en est la dictée (F-145 / SF-145-02) — **la zone de saisie elle-même** le traduit.
   *
   * <p>Une icône qui change de couleur dans un coin ne suffit pas : quand on parle, l'œil est sur le
   * champ. C'est donc lui qui doit dire qu'on écoute, et qu'on n'écoute plus.</p>
   */
  readonly dictationState = signal<DictationState>('idle');

  /** Ce que le champ annonce pendant une dictée, à la place de son invite ordinaire. */
  dictationPlaceholder(): string | null {
    switch (this.dictationState()) {
      case 'recording':
        return 'Parlez — relâchez la barre d\'espace pour transcrire';
      case 'transcribing':
        return 'Transcription en cours…';
      default:
        return null;
    }
  }

  /** Retire un collage : sa référence disparaît du champ, et son texte ne partira pas. */
  removePaste(paste: PastedText): void {
    this.pastes.update((all) => all.filter((item) => item.index !== paste.index));
    this.draftChange.emit(removeReference(this.draft, paste.index));
  }

  // ------------------------------------------------------------------------------------------------
  // F-121 / SF-121-24 — @-MENTIONS DE FICHIERS. L'autocomplétion vit ici (le champ est ici) ; la
  // LECTURE et l'apposition du contenu à l'envoi vivent chez le parent (qui a l'id du workspace et
  // le service). Ce qu'on voit est ce qui part : une référence effacée n'est pas réinjectée.
  // ------------------------------------------------------------------------------------------------

  /** La liste d'autocomplétion est-elle ouverte ? */
  readonly mentionOpen = signal(false);
  /** Les chemins proposés pour le jeton `@…` courant. */
  readonly mentionSuggestions = signal<string[]>([]);
  /** L'entrée surlignée (navigation clavier). */
  readonly mentionActiveIndex = signal(0);
  /** Le jeton `@…` courant, repéré au curseur — cible d'une insertion. */
  private currentMention: ActiveMention | null = null;

  /**
   * Réévalue le jeton `@…` au curseur pour l'autocomplétion (appelée depuis {@link #onDraftInput},
   * qui porte aussi la logique de slash-commands de SF-121-23).
   */
  refreshMentionOnInput(value: string, field: HTMLInputElement): void {
    this.updateMention(value, field.selectionStart ?? value.length);
  }

  /** Déplacement du curseur (clic) : réévaluer le jeton sur la valeur courante du champ. */
  refreshMention(field: HTMLInputElement): void {
    this.updateMention(field.value, field.selectionStart ?? field.value.length);
  }

  /** Relâchement de touche hors navigation : réévaluer (flèches gauche/droite, etc.). */
  onMentionKeyup(field: HTMLInputElement): void {
    this.updateMention(field.value, field.selectionStart ?? field.value.length);
  }

  /** Recalcule le jeton `@…` au curseur et la liste de suggestions. */
  private updateMention(draft: string, caret: number): void {
    const mention = activeMention(draft, caret);
    if (!mention) {
      this.closeMentions();
      return;
    }
    const suggestions = suggestPaths(this.filePaths, mention.query);
    if (suggestions.length === 0) {
      this.closeMentions();
      return;
    }
    this.currentMention = mention;
    this.mentionSuggestions.set(suggestions);
    // Garder l'entrée surlignée dans les bornes de la nouvelle liste.
    this.mentionActiveIndex.update((i) => Math.min(Math.max(i, 0), suggestions.length - 1));
    this.mentionOpen.set(true);
  }

  /** Referme la liste d'autocomplétion et oublie le jeton courant. */
  closeMentions(): void {
    if (this.mentionOpen()) {
      this.mentionOpen.set(false);
    }
    this.mentionSuggestions.set([]);
    this.mentionActiveIndex.set(0);
    this.currentMention = null;
  }

  /**
   * Navigation clavier de la liste ouverte : flèches pour surligner, Entrée/Tab pour valider, Échap
   * pour fermer. Tant que la liste est ouverte, ces touches ne tombent PAS dans l'envoi du formulaire.
   */
  onMentionKeydown(event: KeyboardEvent, field: HTMLInputElement): void {
    if (!this.mentionOpen()) {
      return;
    }
    const items = this.mentionSuggestions();
    switch (event.key) {
      case 'ArrowDown':
        event.preventDefault();
        this.mentionActiveIndex.update((i) => (i + 1) % items.length);
        break;
      case 'ArrowUp':
        event.preventDefault();
        this.mentionActiveIndex.update((i) => (i - 1 + items.length) % items.length);
        break;
      case 'Enter':
      case 'Tab': {
        const picked = items[this.mentionActiveIndex()];
        if (picked) {
          event.preventDefault();
          this.insertMention(picked, field);
        }
        break;
      }
      case 'Escape':
        event.preventDefault();
        this.closeMentions();
        break;
      default:
        break;
    }
  }

  /** Clic sur une suggestion. `mousedown` (avant le blur) + preventDefault gardent le focus. */
  pickMention(path: string, field: HTMLInputElement, event: Event): void {
    event.preventDefault();
    this.insertMention(path, field);
  }

  /** Pose la référence `@chemin ` à la place du jeton, émet la saisie, referme la liste. */
  private insertMention(path: string, field: HTMLInputElement): void {
    if (!this.currentMention) {
      return;
    }
    const result = applyMention(this.draft, this.currentMention, path);
    this.draftChange.emit(result.draft);
    this.closeMentions();
    // Reposer le curseur juste après la référence insérée, une fois la valeur reflétée dans le champ.
    setTimeout(() => {
      field.focus();
      try {
        field.setSelectionRange(result.caret, result.caret);
      } catch {
        // Certains navigateurs refusent setSelectionRange sur un champ non encore mis à jour ; sans
        // gravité — le focus suffit.
      }
    });
  }

  /** Ouvre le sélecteur de fichiers du trombone. */
  openFilePicker(): void {
    this.depositInput?.nativeElement.click();
  }

  /**
   * F-283 / SF-283-03 — Le bouton « Teams » : le curseur, puis la demande de lecture. F-298 / SF-298-02 : le clic
   * simple n'a pas de portée (le serveur remonte depuis la dernière lecture) ; le menu ▾ en choisit une.
   */
  readTeams(scope: TeamsUiaScope | null = null): void {
    this.filesCaret.emit(this.caretSelection().start);
    this.teamsUiaRead.emit(scope);
  }

  onFilePicked(event: Event): void {
    const input = event.target as HTMLInputElement;
    const files = input.files ? Array.from(input.files) : [];
    if (files.length > 0) {
      this.emitFiles(files);
    }
    // Réinitialise pour qu'un même fichier redéposé redéclenche l'événement.
    input.value = '';
  }

  /** Fichiers d'un `DataTransfer` : `files` d'abord, puis les `items` de type fichier (images collées). */
  private extractFiles(data: DataTransfer | null): File[] {
    if (!data) {
      return [];
    }
    if (data.files && data.files.length > 0) {
      return Array.from(data.files);
    }
    const collected: File[] = [];
    if (data.items) {
      for (const item of Array.from(data.items)) {
        if (item.kind === 'file') {
          const file = item.getAsFile();
          if (file) {
            collected.push(file);
          }
        }
      }
    }
    return collected;
  }

  /**
   * Ce que l'utilisateur gagne à connecter sa machine, dit **au moment où il en a besoin**
   * (D-L4-9). « Installez le runner » décrit une corvée ; ceci décrit un bénéfice.
   *
   * <p>Rend {@code null} sur un motif inconnu — une version future du backend peut en ajouter, et un
   * libellé manquant ne doit pas casser l'écran ni produire une bande vide.</p>
   */
  runnerHintText(): string | null {
    switch (this.runnerHint) {
      case 'GIT':
        return "Ce projet vient d'un dépôt Git. Sur votre machine, Claude travaille sur votre clone "
          + 'local — vos branches, vos outils, vos variables d\'environnement.';
      case 'FILE_LIMIT':
        return 'Ce projet dépasse ce que le bac à sable monte : Claude n\'y voit qu\'une partie des '
          + 'fichiers. Sur votre machine, il les voit tous.';
      default:
        return null;
    }
  }

  /** Vrai si les outils de ce projet s'exécutent sur la machine de l'utilisateur. */
  get runnerTarget(): boolean {
    return this.executionTarget === 'RUNNER';
  }

  /**
   * Libellé de la pastille de moteur. Dit **où le code s'exécute**, jamais un nom de mode. En cible
   * « ma machine », l'état du runner fait partie du libellé : travailler sans savoir que le runner
   * est éteint est précisément ce qu'on ne veut plus.
   */
  engineLabel(): string {
    if (this.engine !== 'LOCAL_MACHINE') {
      return 'bac à sable hébergé';
    }
    if (this.runnerStatus === null) {
      return 'ma machine — état inconnu';
    }
    // F-97 / SF-97-02 : l'état DATE au lieu d'affirmer — « en ligne · vu il y a 12 s ». La date
    // avance à la seconde sans appel ; un statut qui date se lit juste même quand il est en retard.
    return `ma machine — ${presenceLabel(this.runnerStatus.connected, this.runnerStatus.lastSeenAt,
      this.presence.now())}`;
  }

  /** Icône de la pastille de moteur : le nuage pour l'hébergé, la machine pour le local. */
  engineIcon(): string {
    return this.engine === 'LOCAL_MACHINE' ? 'dns' : 'cloud';
  }

  // ------------------------------------------------ état du poste (F-82 / SF-82-05, décision D7)

  /**
   * <b>L'état du poste, à la place du bouton « Connecter une machine »</b> (F-82 / SF-82-05).
   *
   * <p>Le geste de mise en service a quitté le terminal d'un projet : la connexion se fait
   * <b>par poste</b>, depuis la Forge, et une fois par machine. Ce que ce bouton couvrait
   * réellement — « mon poste est éteint, je veux le rallumer » — n'est pas une connexion mais une
   * <b>reprise</b>, et SF-82-04 vient de la mettre en premier.</p>
   *
   * <p>Ce qui reste ici est donc un <b>état</b> et non une action : qui (le poste), dans quel état,
   * et quoi faire — la commande de reprise quand elle a un sens, un lien vers la carte du poste
   * quand il en existe une.</p>
   */
  hostStateLabel(): string {
    if (!this.hostKnown()) {
      // Aucun poste : un projet hébergé (F-71) n'a ni machine, ni reprise, ni carte à montrer.
      return "Ce projet n'est rattaché à aucun poste.";
    }
    const host = this.hostNameValue() ?? 'ce poste';
    if (this.runnerStatus === null) {
      return `Ce projet vit sur ${host} — état inconnu.`;
    }
    return this.runnerStatus.connected
      ? `Ce projet vit sur ${host} — poste connecté.`
      : `Ce projet vit sur ${host} — poste non connecté.`;
  }

  /** Vrai quand le projet est rattaché à une machine dont on peut montrer la carte. */
  hostKnown(): boolean {
    return this.hostIdValue() !== null || this.hostNameValue() !== null;
  }

  /**
   * <b>La reprise</b> (F-82 / SF-82-04, rappelée ici par SF-82-05) : le poste porte un jeton
   * utilisable et son runner ne tourne pas. Il n'y a alors <b>aucun code à générer</b> — seulement
   * à relancer le runner sur la machine.
   *
   * <p>Muette dans les deux autres cas, et c'est voulu : un poste connecté n'a rien à reprendre, un
   * poste sans jeton utilisable — jamais appairé, ou coupé par le coupe-circuit — se remet en
   * service depuis sa carte, pas d'ici.</p>
   */
  resumeAvailable(): boolean {
    return this.hostKnown()
      && this.runnerStatus !== null
      && this.runnerStatus.connected === false
      && this.runnerStatus.paired === true;
  }

  // ------------------------------------------------ repli de l'historique (F-117 / SF-117-06)

  /**
   * L'historique d'avant le dernier nouveau départ est **révélé** (`true`) ou **replié** (`false`,
   * défaut). État d'écran local, non persisté : le repli qui TIENT au rechargement vient de
   * {@link #foldedTurnsValue} (donnée serveur SF-117-05), pas de ce drapeau.
   */
  readonly historyRevealed = signal(false);

  /**
   * Combien de messages sont effectivement repliés : jamais plus que ce que le fil chargé contient
   * (bornage — un `foldedTurns` en avance sur l'historique ne masque pas des messages absents).
   */
  readonly foldedCount = computed(() => Math.max(
    Math.min(this.foldedTurnsValue(), this.messagesValue().length), this.contextFoldCount()));

  /**
   * **Le passé commun d'un chantier, replié** (F-246 / SF-246-02) : dans le fil du chantier N, les messages de tête
   * venus d'un AUTRE fil (le fil commun ou un autre chantier, d'avant l'ouverture de N) — ce que l'agent relit comme
   * contexte, mais qui n'est pas le fil de N. Un message sans fil connu (optimiste) n'est jamais replié.
   */
  readonly contextFoldCount = computed(() => leadingForeignCount(this.messagesValue(), this.laneSignal()));

  /** Le repli en tête est celui du passé commun (libellé « Contexte d'avant le chantier N »), pas un nouveau départ. */
  contextFold(): boolean {
    const context = this.contextFoldCount();
    return context > 0 && context >= Math.min(this.foldedTurnsValue(), this.messagesValue().length);
  }

  /** Vrai si un historique replié existe et reste caché : c'est ce qui affiche « Voir l'historique ». */
  hasFoldedHistory(): boolean {
    return this.foldedCount() > 0;
  }

  /**
   * Les messages **affichés** : le fil entier une fois l'historique révélé, sinon seulement ce qui
   * suit la frontière du dernier nouveau départ (les {@link #foldedCount} premiers sont repliés).
   * Le fil est chargé en ordre chronologique croissant ({@code GET .../chat}) : replier = masquer
   * les N premiers, et les nouveaux messages, ajoutés en fin, ne sont jamais repliés.
   */
  get displayedMessages(): AtelierThreadItem[] {
    if (this.historyRevealed()) {
      return this.messages;
    }
    const folded = this.foldedCount();
    return folded > 0 ? this.messages.slice(folded) : this.messages;
  }

  /**
   * Révèle ou replie l'historique. On **absorbe** le changement de hauteur qui en résulte pour ne
   * pas déclencher l'auto-scroll au fond (SF-158-23) : révéler l'historique doit garder la vue là où
   * elle est (l'utilisateur veut lire le haut), pas sauter en bas.
   */
  toggleHistory(): void {
    this.historyRevealed.update((revealed) => !revealed);
    this.absorbNextScrollChange = true;
  }

  /** Prochain cycle de vue : mettre à jour la hauteur de référence SANS défiler (voir {@link #toggleHistory}). */
  private absorbNextScrollChange = false;

  /**
   * La commande de reprise : <b>le lanceur, nu</b>.
   *
   * <p>Ni passerelle, ni racine, ni code — l'appairage les a mémorisés à côté du jeton
   * (F-46 / SF-46-01). Et surtout aucun `cd` préfixé : d'ici on ne connaît pas le dossier où le
   * runner a été déposé sur la machine, et un chemin d'exemple ferait une commande faussement
   * prête (même arbitrage qu'à SF-82-04, D5-b). L'écran dit donc <b>d'où</b> la lancer.</p>
   */
  readonly resumeCommand = RUNNER_RESUME_COMMAND;

  /** Racine déclarée par la machine, quand la gateway la connaît — pour dire d'où relancer. */
  hostRootName(): string | null {
    return this.runnerStatus?.rootName ?? null;
  }

  /**
   * Adresse du poste dans la Forge — `/forge/<id>` depuis F-98 / SF-98-01 —, ou `null` : on ne
   * fabrique pas un lien.
   */
  hostLink(): string[] | null {
    const id = this.hostIdValue();
    return id ? ['/forge', id] : null;
  }

  /**
   * Copie la commande de reprise. Échec <b>doux</b> : un presse-papiers indisponible — page non
   * sécurisée, navigateur restreint — ne doit rien casser, la commande reste lisible à l'écran.
   */
  copyResumeCommand(): void {
    const clipboard = navigator.clipboard;
    if (!clipboard || typeof clipboard.writeText !== 'function') {
      this.snackBar.open('Copie impossible dans ce contexte.', 'Fermer', { duration: 3000 });
      return;
    }
    clipboard.writeText(this.resumeCommand).then(
      () => this.snackBar.open('Commande de relance copiée.', 'Fermer', { duration: 2000 }),
      () => this.snackBar.open('Copie impossible dans ce contexte.', 'Fermer', { duration: 3000 }),
    );
  }

  /**
   * Ce qu'on fait après un tour arrêté sur le plafond de dépense (F-36 / SF-36-04, étendu à la
   * boucle maison par F-39 / SF-39-15).
   *
   * <p>Le texte de F-36 promettait de reprendre « dans la même sandbox » : sur la machine de
   * l'utilisateur il n'y a pas de sandbox, et lui parler d'un environnement qui n'existe pas
   * l'enverrait chercher une explication au mauvais endroit. Le reste — travail conservé, relancer
   * débloque — vaut des deux côtés.</p>
   */
  budgetHint(): string {
    const tail =
      this.engine === 'LOCAL_MACHINE'
        ? 'la suite repart d’un plafond neuf, sur votre machine.'
        : 'la suite repart d’un plafond neuf, dans la même sandbox.';
    return `Le travail déjà fait est conservé. Renvoyez un message pour continuer : ${tail}`;
  }

  @ViewChild('scrollback') private scrollback?: ElementRef<HTMLElement>;

  /**
   * Sentinelle posée en toute fin du fil (F-158 / SF-158-23). Le suivi du flux la fait entrer dans
   * le champ de vision : `scrollIntoView` défile **l'ancêtre défilant quel qu'il soit** — la fenêtre
   * sur mobile (≤ 819 px, où `.terminal-scrollback` n'est PAS le scroller), le conteneur
   * `.terminal-scrollback` sur desktop. C'est ce qui remplace l'ancien `scrollTop = scrollHeight`,
   * no-op sur mobile.
   */
  @ViewChild('bottomSentinel') private bottomSentinel?: ElementRef<HTMLElement>;

  /** Invite d'autorisation affichée dans le flux (F-33 / SF-33-03), quand il y en a une. */
  @ViewChild('askBlock') private askBlock?: ElementRef<HTMLElement>;

  /**
   * Ramène l'invite d'autorisation dans le champ de vision (F-47 / SF-47-01), sur demande du rappel
   * persistant. Sans effet quand aucune invite n'est posée : le rappel et l'invite peuvent
   * disparaître entre le clic et son traitement.
   */
  revealPendingAsk(): void {
    this.askBlock?.nativeElement.scrollIntoView({ behavior: 'smooth', block: 'center' });
  }

  /**
   * Ce que « toujours autoriser » autoriserait **réellement** (F-121 / SF-121-02-FE).
   *
   * <p>Le libellé de Claude Code — « toujours autoriser cette commande » — est un raccourci
   * trompeur : pour `bash`, la gateway écrit une règle sur le <b>premier mot</b>
   * (`AtelierPermissionService.alwaysAllowCommand`). Autoriser « toujours »
   * {@code git commit -m "x"} autorise donc <b>tout {@code git}</b>. L'écran nomme cette portée,
   * exactement comme la gateway la calcule : premier mot, en minuscules. Pour tout autre outil, la
   * règle porte sur l'outil entier.</p>
   *
   * <p>Chaîne vide quand aucune invite n'attend : le bouton n'est alors pas affiché.</p>
   */
  get alwaysAllowScope(): string {
    const ask = this.pendingConfirmation;
    if (!ask) {
      return '';
    }
    const scope = ask.tool === 'bash'
      ? (ask.detail ?? '').trim().split(/\s+/)[0]?.toLowerCase() ?? ''
      : ask.tool;
    if (!scope) {
      // Une commande vide ne peut pas être nommée : la gateway tomberait sur la règle d'outil.
      return ask.tool;
    }
    // Un premier mot démesuré (chemin absolu, ligne collée) est coupé : le bouton doit rester
    // lisible, et la portée est déjà dite en toutes lettres par l'infobulle.
    return scope.length > 32 ? `${scope.slice(0, 32)}…` : scope;
  }

  /**
   * La portée, dite sans l'adoucir (F-121 / SF-121-02-FE) : ce geste ne vaut pas pour ce message,
   * il vaut pour ce projet et sans limite de durée — et aucun écran ne permet encore de revenir
   * dessus. C'est exactement ce qu'il faut lire avant de cliquer, pas après.
   */
  get alwaysAllowHint(): string {
    const ask = this.pendingConfirmation;
    const scope = this.alwaysAllowScope;
    const what = ask?.tool === 'bash'
      ? `Toutes les commandes commençant par « ${scope} »`
      : `Toutes les utilisations de « ${scope} »`;
    return `${what} s'exécuteront sans demander dans ce projet, sans limite de durée. `
      + "Il n'existe pas encore d'écran pour retirer cette règle.";
  }

  /** Hauteur de contenu au dernier défilement : évite de forcer le scroll à chaque cycle. */
  private lastScrollHeight = 0;

  /**
   * Images du spinner braille de la ligne vivante (F-30 / SF-30-13) : la même séquence que les
   * outils en ligne de commande, pour un écran qui se donne pour un terminal.
   */
  private static readonly SPINNER_FRAMES = ['⠋', '⠙', '⠹', '⠸', '⠼', '⠴', '⠦', '⠧', '⠇', '⠏'];

  /** Cadence du spinner : assez vive pour vivre, assez lente pour ne pas scintiller. */
  private static readonly SPINNER_INTERVAL_MS = 120;

  /** Le budget de la semaine, partagé avec la Forge (F-133 / SF-133-15). */
  private readonly weeklyBudget = inject(WeeklyBudgetService);
  private readonly providerSpend = inject(ProviderSpendService);
  /** F-165 / SF-165-02 : la lecture de l'économie du fil pour la commande vue `/cout` (aucun tour). */
  private readonly atelierCost = inject(AtelierCostService);
  private readonly atelierContext = inject(AtelierContextService);
  private readonly usage = inject(UsageService);
  private readonly atelier = inject(AtelierService);
  private readonly atelierRecall = inject(AtelierRecallService);
  /** Ce que chaque projet a coûté (F-143 / SF-143-01), partagé avec la Forge. */
  private readonly projectCosts = inject(ProjectCostService);

  private readonly changeDetector = inject(ChangeDetectorRef);
  private readonly snackBar = inject(MatSnackBar);

  private readonly previewDialog = inject(MatDialog);

  /** [Aperçu] d'une pièce jointe (F-228 / SF-228-02) : au clic, dans une boîte ; jamais au survol. */
  openDeposit(file: DepositedFileRef): void {
    const workspaceId = this.projectId;
    if (!workspaceId || !file.id) {
      return;
    }
    const data: DepositPreviewData = { workspaceId, depositId: file.id, path: file.path, size: file.size };
    this.previewDialog.open(DepositPreviewDialogComponent, { data, maxWidth: '96vw', autoFocus: 'dialog' });
  }

  /** L'icône d'une pièce, par sa vue d'aperçu. */
  depositIcon(path: string): string {
    switch (previewKindOf(path)) {
      case 'image':
      case 'svg':
        return 'image';
      case 'pdf':
        return 'picture_as_pdf';
      case 'video':
        return 'movie';
      case 'audio':
        return 'audiotrack';
      case 'csv':
      case 'xlsx':
        return 'table_chart';
      case 'text':
      case 'docx':
        return 'description';
      default:
        return 'insert_drive_file';
    }
  }
  private readonly pushActivation = inject(PushActivationService);
  /** Horloge des libellés datés (F-97 / SF-97-02), partagée avec la Forge. */
  private readonly presence = inject(HostPresenceService);
  private readonly releaseClock = this.presence.watchClock();

  // ------------------------------------------------------ F-158 / SF-158-12 : en-tête compact mobile
  /**
   * **Vue téléphone** (F-158 / SF-158-12) : vrai sous le point de rupture 819 px de la charte.
   *
   * <p>Pilote la bascule de la barre d'en-tête — bandeau d'actions complet en desktop, en-tête
   * compact + menu ⋯ en mobile. Alimenté par `matchMedia` : un signal, jamais une largeur relue à
   * chaque rendu. Repli `false` sans `window` (rendu desktop, aucune erreur). Le rendu desktop
   * (≥ 820 px) ne dépend donc jamais de ce signal.</p>
   */
  readonly isNarrow = signal(AtelierTerminalComponent.narrowMedia()?.matches ?? false);

  /** La requête média suivie, pour brancher puis débrancher le listener proprement. */
  private readonly narrowQuery = AtelierTerminalComponent.narrowMedia();

  /** Le viewport a franchi le point de rupture : l'en-tête bascule compact ↔ complet. */
  private readonly onNarrowChange = (event: MediaQueryListEvent): void => {
    this.isNarrow.set(event.matches);
    this.changeDetector.markForCheck();
  };

  private static narrowMedia(): MediaQueryList | null {
    return typeof window !== 'undefined' && typeof window.matchMedia === 'function'
      ? window.matchMedia('(max-width: 819px)')
      : null;
  }

  // ------------------------------------------------- F-200 / SF-200-01 : en-tête à paliers
  /**
   * **Largeur réelle de l'en-tête** (F-200 / SF-200-01), relevée par un `ResizeObserver` sur l'hôte —
   * pas la fenêtre : le terminal peut vivre dans une grille. 0 = inconnue (rendu complet historique).
   * Un signal, pour que les tests posent une largeur sans layout.
   */
  readonly barWidth = signal(0);

  /** Palier de l'en-tête : complet, compact (actions secondaires sous ⋯) ou téléphone. */
  readonly barTier = computed<TerminalBarTier>(() => terminalBarTier(this.barWidth(), this.isNarrow()));

  private readonly barResize: ResizeObserver | null =
    typeof ResizeObserver === 'undefined'
      ? null
      : new ResizeObserver((entries) => this.onBarResize(entries[entries.length - 1]?.contentRect.width ?? 0));

  /** Relevé du `ResizeObserver` : seul le PALIER compte — pas de rendu à chaque pixel. */
  onBarResize(width: number): void {
    if (terminalBarTier(width, false) !== terminalBarTier(this.barWidth(), false)) {
      this.barWidth.set(width);
      this.changeDetector.markForCheck();
    }
  }

  constructor() {
    this.narrowQuery?.addEventListener('change', this.onNarrowChange);
    this.barResize?.observe(this.hostElement.nativeElement);
  }

  /** Image courante du spinner ; seule la ligne vivante la lit. */
  spinnerFrame = AtelierTerminalComponent.SPINNER_FRAMES[0];

  private spinnerTimer?: ReturnType<typeof setInterval>;
  private spinnerIndex = 0;

  /**
   * Le spinner ne tourne que pendant un tour : une animation qui tourne dans le vide consomme du
   * temps de rendu et ment sur l'état du système.
   */
  @Input() set streamingActive(active: boolean) {
    if (active) {
      this.startSpinner();
    } else {
      this.stopSpinner();
    }
  }

  ngOnDestroy(): void {
    if (this.projectId) {
      this.noteVisit(this.projectId);
    }
    this.clearQrailTimer();
    this.clearTopDrawerTimer();
    this.clearDockTimer();
    this.stopSpinner();
    this.releaseClock();
    this.narrowQuery?.removeEventListener('change', this.onNarrowChange);
    this.barResize?.disconnect();
    this.situationDialog?.close();
  }

  private startSpinner(): void {
    if (this.spinnerTimer) {
      return;
    }
    this.spinnerTimer = setInterval(() => {
      this.spinnerIndex = (this.spinnerIndex + 1) % AtelierTerminalComponent.SPINNER_FRAMES.length;
      this.spinnerFrame = AtelierTerminalComponent.SPINNER_FRAMES[this.spinnerIndex];
      this.changeDetector.markForCheck();
    }, AtelierTerminalComponent.SPINNER_INTERVAL_MS);
  }

  private stopSpinner(): void {
    if (this.spinnerTimer) {
      clearInterval(this.spinnerTimer);
      this.spinnerTimer = undefined;
    }
    this.spinnerIndex = 0;
    this.spinnerFrame = AtelierTerminalComponent.SPINNER_FRAMES[0];
  }

  /**
   * Ce que l'agent fait à l'instant : le dernier outil annoncé dont la sortie n'est pas arrivée.
   *
   * <p>Aucune action encore reçue ⇒ « démarrage… ». Ne rien afficher laisserait croire à un blocage,
   * ce qui est précisément le doute que cette ligne lève.</p>
   *
   * <p>La demande prise en main par la gateway (F-84 / SF-84-04) ⇒ « demande reçue — Claude
   * réfléchit… » : le premier aller-retour du modèle peut durer des dizaines de secondes, et l'écran
   * doit montrer qu'il a pris la demande en main avant de montrer ce qu'il en fait.</p>
   */
  liveActionLabel(live: AtelierExecStreamingItem): string {
    for (let i = live.blocks.length - 1; i >= 0; i -= 1) {
      const block = live.blocks[i];
      // Un marqueur de flux (F-162 / SF-162-03) n'est pas une étape : il ne pilote pas la ligne vivante.
      if (block.marker) {
        continue;
      }
      if ((block.command || block.tool) && !block.hasOutput) {
        return blockLabel(block);
      }
    }
    if (live.blocks.some((block) => !block.marker)) {
      return 'traitement…';
    }
    return live.accepted ? 'demande reçue — Claude réfléchit…' : 'démarrage…';
  }

  /** Étapes déjà faites : les blocs portant une commande ou un outil (jamais un marqueur de flux). */
  liveStepLabel(live: AtelierExecStreamingItem): string | null {
    const steps = live.blocks.filter((block) => !block.marker && (block.command || block.tool)).length;
    if (steps === 0) {
      return null;
    }
    return steps === 1 ? '1 étape' : `${steps} étapes`;
  }

  /** L'icône d'un marqueur de flux (F-162 / SF-162-03) : compaction condensée, ou rappel d'historique. */
  fluxMarkerIcon(marker: AtelierFluxMarker): string {
    return marker.kind === 'compaction' ? 'compress' : 'history';
  }

  /**
   * Consommation du tour, quand elle est connue. Tant qu'aucun relevé n'est arrivé — backend
   * antérieur, ou relevé désactivé — la mention est absente : un « 0 token » se lirait comme une
   * mesure, alors que c'est une absence de mesure.
   */
  liveTokenLabel(live: AtelierExecStreamingItem): string | null {
    if (live.tokens === null || live.tokens === undefined) {
      return null;
    }
    return `${live.tokens.toLocaleString('fr-FR')} tokens`;
  }

  /**
   * Le flux suit le nouveau contenu, comme un vrai terminal — et à l'ENTRÉE dans le terminal, la vue
   * se pose directement sur le dernier message (fond du fil), sur mobile comme sur desktop.
   *
   * <p>On garde le déclencheur bon marché : ne défiler que quand la hauteur du contenu a changé
   * (nouveau contenu, ou premier rendu où elle passe de 0 au fil complet — ce qui couvre l'entrée) ;
   * le contenu asynchrone (images, markdown) qui grandit ensuite re-déclenche, de sorte que le saut
   * TIENT une fois le contenu posé. L'ancien `el.scrollTop = el.scrollHeight` ne visait que
   * `.terminal-scrollback` : sur mobile ce n'est pas le conteneur défilant (c'est la fenêtre), donc
   * c'était un no-op et la vue restait en haut. On passe par la sentinelle : voir {@link #scrollToBottom}.</p>
   */
  ngAfterViewChecked(): void {
    const el = this.scrollback?.nativeElement;
    if (el && el.scrollHeight !== this.lastScrollHeight) {
      this.lastScrollHeight = el.scrollHeight;
      // F-117 / SF-117-06 : replier/révéler l'historique change la hauteur ; on l'absorbe une fois
      // sans défiler, sinon révéler l'historique ferait sauter le fil en bas — l'inverse du besoin.
      if (this.absorbNextScrollChange) {
        this.absorbNextScrollChange = false;
        return;
      }
      this.scrollToBottom();
    }
  }

  /**
   * Amène le fond du fil dans le champ de vision. `scrollIntoView` défile l'ancêtre défilant réel —
   * la fenêtre sur mobile, `.terminal-scrollback` sur desktop —, ce qu'un `scrollTop =` sur le seul
   * scrollback ne faisait pas sur mobile. Saut INSTANTANÉ (aucun `behavior:'smooth'`, aucune règle
   * `scroll-behavior:smooth` sur le scroller) : pas d'animation longue à l'entrée, rien à contrarier
   * côté `prefers-reduced-motion`.
   */
  private scrollToBottom(): void {
    this.bottomSentinel?.nativeElement.scrollIntoView({ block: 'end' });
  }

  // ------------------------------------------------ slash-commands du composer (F-121 / SF-121-23)
  //                                                   + commandes vue/action (F-165 / SF-165-01)

  /** Index surligné dans le menu de slash-commands (borné par `highlightedSlash`). */
  private readonly slashHighlight = signal(0);
  /** Menu fermé à la main (Échap) ou après acceptation, jusqu'à la frappe suivante. */
  private readonly slashDismissed = signal(false);

  /**
   * F-165 / SF-165-01 : les panneaux de commandes slash rendus dans le fil. AFFICHAGE LOCAL — ils
   * vivent ici, jamais dans `displayedMessages` (le fil venu du parent/backend), donc ils ne rejoignent
   * JAMAIS l'historique envoyé au modèle. Purement éphémères (non persistés).
   */
  readonly slashPanels = signal<SlashPanel[]>([]);

  /** F-177 / SF-177-03 : les skills du sujet et du poste, proposés au bout du `/`. */
  readonly skillCatalog = signal<SkillEntry[]>([]);
  private readonly skillCatalogService = inject(SkillCatalogService);

  /** Charge le catalogue de skills du terminal ; une panne laisse le menu sans skills (jamais d'erreur). */
  private loadSkills(workspaceId: string): void {
    this.skillCatalog.set([]);
    this.skillCatalogService.list(workspaceId).subscribe({
      next: (skills) => {
        if (this.projectId === workspaceId) {
          this.skillCatalog.set(skills ?? []);
        }
      },
      error: () => undefined,
    });
  }
  /** F-182 / SF-182-02 : les agents nommés du sujet et du poste, proposés après `/agent `. */
  readonly agentCatalog = signal<NamedAgentEntry[]>([]);
  private readonly agentCatalogService = inject(NamedAgentCatalogService);

  /** Charge les agents nommés du terminal ; une panne laisse le menu sans agents (jamais d'erreur). */
  private loadAgents(workspaceId: string): void {
    this.agentCatalog.set([]);
    this.agentCatalogService.list(workspaceId).subscribe({
      next: (agents) => {
        if (this.projectId === workspaceId) {
          this.agentCatalog.set(agents ?? []);
        }
      },
      error: () => undefined,
    });
  }

  /** Compteur d'identifiants locaux pour les panneaux (unicité du `track` sans dépendre de l'horloge). */
  private slashPanelSeq = 0;

  /**
   * Les commandes à proposer pour le brouillon courant, DEUX familles fusionnées : les commandes
   * vue/action F-165 (`/aide`…) d'abord, puis les macros de prompt F-121 (`/revue`…). Vide → aucun
   * menu, et la frappe/l'envoi gardent EXACTEMENT le comportement d'avant (aucune régression).
   */
  get slashMenu(): SlashMenuEntry[] {
    if (this.slashDismissed()) {
      return [];
    }
    const panels: SlashMenuEntry[] = panelCommandSuggestions(this.draft).map((command) => ({
      name: command.name,
      title: command.title,
      description: command.description,
      family: 'panel',
      takesArgument: command.takesArgument,
    }));
    const macros: SlashMenuEntry[] = slashSuggestions(this.draft).map((command) => ({
      name: command.name,
      title: command.title,
      description: command.description,
      family: 'macro',
    }));
    // F-177 / SF-177-03 : les SKILLS du sujet et du poste, après les commandes — un nom déjà pris par une
    // commande ou une macro reste à la commande (elle est interceptée avant l'envoi).
    const taken = new Set([...panels, ...macros].map((entry) => entry.name));
    // F-182 / SF-182-02 : `/agent` est réservé à la délégation — jamais un skill homonyme.
    taken.add(AGENT_COMMAND);
    const skills: SlashMenuEntry[] = skillSuggestions(this.draft, this.skillCatalog())
      .filter((skill) => !taken.has(skill.name))
      .map((skill) => ({
        name: skill.name,
        title: `/${skill.name}`,
        description: `${skill.description ? skill.description + ' · ' : ''}skill du ${skill.origin === 'POSTE' ? 'poste' : 'sujet'}`,
        family: 'skill',
      }));
    // F-182 / SF-182-02 : la commande `/agent`, puis — une fois `/agent ` tapé — les agents utilisables.
    const agents: SlashMenuEntry[] = [];
    if (agentCommandSuggested(this.draft, this.agentCatalog())) {
      agents.push({
        name: AGENT_COMMAND,
        title: '/agent <nom>',
        description: 'Délègue la demande à un agent nommé (sa consigne, ses outils)',
        family: 'agent',
      });
    }
    for (const agent of agentSuggestions(this.draft, this.agentCatalog())) {
      agents.push({
        name: `${AGENT_COMMAND} ${agent.name}`,
        title: `/agent ${agent.name}`,
        description: agentMenuDescription(agent),
        family: 'agent',
      });
    }
    return [...panels, ...macros, ...skills, ...agents];
  }

  /** Vrai quand le menu de slash-commands est ouvert. */
  get slashMenuOpen(): boolean {
    return this.slashMenu.length > 0;
  }

  /** Index surligné, borné au menu courant ; `-1` si le menu est vide. */
  highlightedSlash(): number {
    const menu = this.slashMenu;
    if (menu.length === 0) {
      return -1;
    }
    return Math.min(Math.max(this.slashHighlight(), 0), menu.length - 1);
  }

  /**
   * Frappe dans le champ : le parent reste propriétaire du brouillon, mais on rouvre le menu de
   * slash-commands (une fermeture par Échap ne vaut que pour le jeton en cours) et on remet le
   * surlignage en tête. On réévalue aussi le jeton `@…` pour l'autocomplétion (SF-121-24).
   */
  onDraftInput(value: string, field: HTMLInputElement): void {
    this.slashDismissed.set(false);
    this.slashHighlight.set(0);
    this.draftChange.emit(value);
    this.pruneVanishedMarkers(value);
    this.refreshMentionOnInput(value, field);
  }

  /**
   * Clavier du composer. Le menu de slash-commands est prioritaire quand il est ouvert (SF-121-23) :
   * ↑/↓ déplacent le surlignage, Tab/Entrée complètent la commande surlignée (sans envoyer), Échap
   * ferme le menu. Sinon, si la liste d'@-mentions est ouverte (SF-121-24), elle prend le clavier.
   * Aucun menu ouvert : l'événement suit son cours (Entrée envoie via le `ngSubmit` du formulaire).
   */
  onComposerKeydown(event: KeyboardEvent, field: HTMLInputElement): void {
    const menu = this.slashMenu;
    if (menu.length === 0) {
      // Pas de slash-command en cours : laisser la liste d'@-mentions gérer le clavier si ouverte.
      this.onMentionKeydown(event, field);
      return;
    }
    switch (event.key) {
      case 'ArrowDown':
        event.preventDefault();
        this.slashHighlight.set((this.highlightedSlash() + 1) % menu.length);
        break;
      case 'ArrowUp':
        event.preventDefault();
        this.slashHighlight.set((this.highlightedSlash() - 1 + menu.length) % menu.length);
        break;
      case 'Tab':
      case 'Enter':
        event.preventDefault();
        this.acceptSlash(menu[this.highlightedSlash()]);
        break;
      case 'Escape':
        event.preventDefault();
        this.slashDismissed.set(true);
        break;
      default:
        break;
    }
  }

  /**
   * Validation d'une entrée du menu (Tab/Entrée/clic).
   *
   * - **Macro de prompt** (F-121) : complète le brouillon en `/<nom> ` — la complétion ÉCRIT, elle
   *   n'envoie pas ; l'espace clôt le jeton, donc le menu se referme de lui-même (inchangé).
   * - **Commande vue/action** (F-165) SANS argument (`/aide`) : **dispatch immédiat** (aucun tour).
   * - **Commande vue/action** avec argument (`/rappel …`, SF-165-06) : complète en `/<nom> ` pour
   *   laisser saisir l'argument avant l'envoi.
   */
  acceptSlash(entry: SlashMenuEntry): void {
    this.slashDismissed.set(true);
    this.slashHighlight.set(0);
    if (entry.family === 'panel') {
      const command = findPanelCommand(entry.name);
      if (command && !command.takesArgument) {
        this.dispatchPanelCommand(command, '');
        return;
      }
    }
    this.draftChange.emit(`/${entry.name} `);
    // F-182 / SF-182-02 : `/agent ` rouvre aussitôt le menu sur la liste des agents.
    if (entry.family === 'agent' && entry.name === AGENT_COMMAND) {
      this.slashDismissed.set(false);
    }
  }

  /**
   * F-165 / SF-165-01 — dispatch d'une commande vue/action.
   *
   * GARANTIE STRUCTURELLE « aucun tour modèle » : cette méthode n'appelle JAMAIS `send.emit()`. Elle
   * efface le brouillon (le parent en est propriétaire) et ajoute un panneau LOCAL au fil. Les SF
   * suivantes (02→06) brancheront ici l'appel aux endpoints REST de lecture pour les VUES ; aucune ne
   * passe par la boucle modèle. *Vérifier son coût ne doit rien coûter.*
   */
  dispatchPanelCommand(command: SlashPanelCommand, arg: string): void {
    this.slashDismissed.set(false);
    this.slashHighlight.set(0);
    this.closeMentions();
    // Le brouillon a été consommé par la commande : on le vide (le parent applique).
    this.draftChange.emit('');
    // F-225 / SF-225-04 : `/situation` ouvre la pop-up du point de situation, plus un panneau dans le fil.
    if (command.panelKind === 'situation') {
      this.openSituationPanel();
      return;
    }
    const id = `slash-${this.slashPanelSeq++}`;
    const panel = buildPanel(command, arg, id);
    this.slashPanels.update((panels) => [...panels, panel]);
    // F-165 / SF-165-02 : `/cout` est une VUE — elle interroge un endpoint REST de LECTURE (jamais la
    // boucle modèle) et met à jour SON panneau à la réponse. Aucun `send.emit()` : aucun tour.
    if (command.panelKind === 'cost') {
      this.loadCostPanel(id);
    }
    // F-165 / SF-165-03 : `/contexte` est une VUE — même règle qu'au-dessus, un GET de lecture.
    if (command.panelKind === 'context') {
      this.loadContextPanel(id);
    }
    // F-117 / SF-117-09 : `/passation` est une VUE — un GET de lecture de la passation, jamais un tour.
    if (command.panelKind === 'handoff') {
      this.loadHandoffPanel(id);
    }
    // F-165 / SF-165-04 : `/quota` est une VUE — un GET de lecture (`/api/usage`, isolé user_id).
    if (command.panelKind === 'quota') {
      this.loadQuotaPanel(id);
    }
    // F-165 / SF-165-04 : `/budget` réutilise le service PARTAGÉ `WeeklyBudgetService` — le corps du
    // panneau le lit lui-même (réactif) ; rien à charger ici, et jamais aucun tour.
    // F-165 / SF-165-05 : `/poste` et `/sujet` sont des VUES — des GET de lecture, jamais le modèle.
    if (command.panelKind === 'poste') {
      this.loadPostePanel(id);
    }
    if (command.panelKind === 'sujet') {
      this.loadSujetPanel(id);
    }
    // F-165 / SF-165-06 : `/compacter` et `/nouveau` sont des ACTIONS — elles ÉMETTENT les sorties
    // EXISTANTES du terminal (déjà câblées au parent), jamais `send`. Le panneau n'est qu'un accusé.
    if (command.panelKind === 'compact') {
      this.compactNow.emit();
    }
    if (command.panelKind === 'restart') {
      this.restart.emit();
    }
    // F-165 / SF-165-06 : `/rappel` est une recherche (lecture), jamais un tour.
    if (command.panelKind === 'recall') {
      this.loadRecallPanel(id, arg);
    }
  }

  /**
   * F-165 / SF-165-06 — charge les extraits pour le panneau `/rappel` et le fait passer de `loading` à
   * `ready`/`empty`/`error`. LECTURE seule (`GET .../chat/recall`, isolé `user_id` + `requireOwned`) :
   * aucun tour. Sans terme → invite ; sans projet → échec, sans appel.
   */
  private loadRecallPanel(id: string, arg: string): void {
    const term = (arg ?? '').trim();
    if (!term) {
      this.patchPanel(id, { recallState: 'empty' });
      return;
    }
    const workspaceId = this.projectId;
    if (!workspaceId) {
      this.patchPanel(id, { recallState: 'error' });
      return;
    }
    this.atelierRecall.recall(workspaceId, term).subscribe({
      next: (recall) => this.patchPanel(id, { recallState: 'ready', recall }),
      error: () => this.patchPanel(id, { recallState: 'error' }),
    });
  }

  /**
   * F-165 / SF-165-02 — charge l'économie du fil pour le panneau `/cout` et le fait passer de
   * `loading` à `ready`/`error`. LECTURE seule : aucun tour modèle. Sans projet connu, le panneau
   * bascule directement en échec (rien à lire).
   */
  private loadCostPanel(id: string): void {
    const workspaceId = this.projectId;
    if (!workspaceId) {
      this.patchPanel(id, { costState: 'error' });
      return;
    }
    this.atelierCost.costSummary(workspaceId).subscribe({
      next: (cost) => this.patchPanel(id, { costState: 'ready', cost }),
      error: () => this.patchPanel(id, { costState: 'error' }),
    });
  }

  /**
   * F-165 / SF-165-03 — charge l'état mémoire du fil pour le panneau `/contexte` et le fait passer de
   * `loading` à `ready`/`error`. LECTURE seule : aucun tour modèle. Sans projet connu, le panneau bascule
   * directement en échec (rien à lire).
   */
  private loadContextPanel(id: string): void {
    const workspaceId = this.projectId;
    if (!workspaceId) {
      this.patchPanel(id, { contextState: 'error' });
      return;
    }
    this.atelierContext.contextSummary(workspaceId).subscribe({
      next: (context) => this.patchPanel(id, { contextState: 'ready', context }),
      error: () => this.patchPanel(id, { contextState: 'error' }),
    });
  }

  /**
   * F-117 / SF-117-09 — « Voir la passation » depuis le panneau `/contexte` ou un marqueur de compaction :
   * ouvre le panneau de la passation SANS toucher au brouillon (ce n'est pas une commande tapée), puis
   * l'amène en vue — le panneau naît en bas du fil, loin du marqueur cliqué.
   */
  openHandoffPanel(): void {
    const command = findPanelCommand('passation');
    if (!command) {
      return;
    }
    const id = `slash-${this.slashPanelSeq++}`;
    this.slashPanels.update((panels) => [...panels, buildPanel(command, '', id)]);
    this.loadHandoffPanel(id);
    setTimeout(() => {
      const panels = (this.hostElement.nativeElement as HTMLElement)
        .querySelectorAll<HTMLElement>('app-atelier-slash-panel');
      panels[panels.length - 1]?.scrollIntoView?.({ behavior: 'smooth', block: 'start' });
    });
  }

  private readonly situations = inject(SituationService);

  private readonly dialogs = inject(MatDialog);
  private situationDialog: MatDialogRef<TerminalSituationDialogComponent, SituationDialogResult> | null = null;
  /** La pop-up du point de situation est ouverte (F-225 / SF-225-04). */
  readonly situationDialogOpen = signal(false);

  /**
   * **Le point de situation en pop-up** (F-225 / SF-225-04) — bouton de la barre, entrée du menu ⋯, `/situation`, ou
   * de lui-même à l'entrée. Une fenêtre modale (`MatDialog` : focus piégé puis rendu, Échap, croix, clic dehors) :
   * « L'essentiel » en 3 à 5 lignes, puis « Détail » (la carte complète d'avant). Une seule à la fois. Ne touche pas
   * au brouillon. Une ligne cliquée mène au chantier (bascule F-206) ou au bas du fil.
   *
   * @param situation la lecture déjà faite pour décider de l'ouverture à l'entrée — la pop-up ne relit pas.
   */
  openSituationPanel(situation: Situation | null = null): void {
    if (this.situationDialog) {
      return;
    }
    const data: SituationDialogData = {
      workspaceId: this.projectId, readOnly: this.readOnly, chantier: this.laneChantier, situation,
      onSendsChanged: () => this.onSituationSendsChanged(),
    };
    const ref = this.dialogs.open<TerminalSituationDialogComponent, SituationDialogData, SituationDialogResult>(
      TerminalSituationDialogComponent, {
        data, width: '640px', maxWidth: 'calc(100vw - 32px)', panelClass: 'cg-situation-dialog',
        ariaLabelledBy: 'sitd-title', ariaModal: true, autoFocus: 'dialog', restoreFocus: true,
      });
    this.situationDialog = ref;
    this.situationDialogOpen.set(true);
    ref.afterClosed().subscribe((target) => {
      this.situationDialog = null;
      this.situationDialogOpen.set(false);
      if (target?.kind === 'chantier') {
        this.onSwitchChantier(target.number);
        setTimeout(() => this.scrollToBottom());
      } else if (target?.kind === 'thread') {
        setTimeout(() => this.scrollToBottom());
      }
    });
  }

  /**
   * À l'entrée : inactif depuis au moins le seuil réglé (défaut 4 h) → la carte s'ouvre. Jamais en lecture seule.
   *
   * <p>SF-225-03 : l'inactivité part du plus récent de votre dernier message ÉCRIT et de votre dernière visite sur
   * cet appareil (lue AVANT d'inscrire celle-ci) ; jamais dans un volet du split, jamais par-dessus un tour qui
   * tourne (signalé par le serveur, ou déjà visible ici : tour, autorisation, question).</p>
   */
  private openSituationIfIdle(workspaceId: string): void {
    // Les entrées du volet (`laneChantier`, `paneTitle`) sont toutes posées au tour suivant.
    void Promise.resolve().then(() => {
      if (this.isLanePane() || this.projectId !== workspaceId) {
        return;
      }
      const lastVisit = readLastVisit(workspaceId);
      // F-231 / SF-231-06 : la même dernière visite borne l'encart « Pendant ton absence, via Jarvis ».
      this.jarvisSince.set(lastVisit);
      this.noteVisit(workspaceId);
      const threshold = situationIdleThreshold();
      if (this.readOnly || threshold <= 0) {
        return;
      }
      this.situations.situation(workspaceId).subscribe({
        next: (situation) => {
          if (this.projectId === workspaceId && !this.turnVisibleHere()
              && situationOpensOnEntry(situation, threshold, lastVisit)) {
            this.openSituationPanel(situation);
          }
        },
        error: () => {
          // Best-effort : sans lecture, rien ne s'ouvre ; le menu et `/situation` restent là.
        },
      });
    });
  }

  /** Un volet du split (F-221) : jamais d'ouverture d'elle-même, et ce n'est pas lui qui note la visite. */
  private isLanePane(): boolean {
    return !this.primaryPane && (this.laneChantier !== null || this.paneTitle !== null);
  }

  /** Un tour, une autorisation ou une question déjà visibles ici : la carte ne s'impose pas par-dessus. */
  private turnVisibleHere(): boolean {
    return this.submittingValue || !!this.streaming || !!this.pendingQuestion || !!this.pendingConfirmation;
  }

  /** La dernière visite de ce terminal sur cet appareil (SF-225-03) — l'écran principal seul la note. */
  private noteVisit(workspaceId: string): void {
    if (!this.isLanePane()) {
      recordVisit(workspaceId);
    }
  }

  /** L'onglet passe en arrière-plan : c'est aussi une fin de visite. */
  @HostListener('document:visibilitychange')
  onVisibilityChange(): void {
    if (typeof document !== 'undefined' && document.hidden && this.projectId) {
      this.noteVisit(this.projectId);
    }
  }

  /**
   * [Marquer envoyé] / [Annuler] faits depuis le point de situation (SF-225-03) : la carte a fait le geste F-211 ;
   * le fil relit ses envois marqués et le compte des attentes, pour que la bulle dise la même chose.
   */
  onSituationSendsChanged(): void {
    const workspaceId = this.projectId;
    if (workspaceId) {
      this.loadSentBlocks(workspaceId);
      this.loadActionCount(workspaceId);
    }
  }

  /** F-117 / SF-117-09 — la passation vient d'être corrigée : le panneau montre le texte enregistré. */
  onHandoffSaved(panelId: string, handoff: ThreadHandoff): void {
    this.patchPanel(panelId, { handoffState: 'ready', handoff });
  }

  /**
   * F-117 / SF-117-09 — charge la passation pour son panneau : `loading` → `ready`/`none`/`error`.
   * LECTURE seule (`GET .../chat/handoff`, isolé `requireOwned`) : aucun tour modèle.
   */
  private loadHandoffPanel(id: string): void {
    const workspaceId = this.projectId;
    if (!workspaceId) {
      this.patchPanel(id, { handoffState: 'error' });
      return;
    }
    this.atelierContext.handoff(workspaceId).subscribe({
      next: (handoff) =>
        this.patchPanel(id, handoff?.summary
          ? { handoffState: 'ready', handoff }
          : { handoffState: 'none' }),
      error: () => this.patchPanel(id, { handoffState: 'error' }),
    });
  }

  /**
   * F-165 / SF-165-04 — charge la consommation du plan pour le panneau `/quota` et le fait passer de
   * `loading` à `ready`/`error`. LECTURE seule (`GET /api/usage`, isolé `user_id` par le JWT) : aucun
   * tour modèle. La consommation est celle de l'utilisateur, pas d'un projet : aucun `projectId` requis.
   */
  private loadQuotaPanel(id: string): void {
    this.usage.getUsage().subscribe({
      next: (quota) => this.patchPanel(id, { quotaState: 'ready', quota }),
      error: () => this.patchPanel(id, { quotaState: 'error' }),
    });
  }

  /**
   * F-165 / SF-165-05 — charge l'état du poste pour le panneau `/poste`. LECTURE seule
   * (`GET /api/runner-hosts`, isolé `user_id`) : aucun tour. Sans poste (terminal hébergé/orphelin), le
   * panneau bascule en « pas de poste » sans aucun appel.
   */
  private loadPostePanel(id: string): void {
    const hostId = this.hostId;
    if (!hostId) {
      this.patchPanel(id, { posteState: 'none' });
      return;
    }
    this.atelier.listRunnerHosts().subscribe({
      next: (hosts) => {
        const host = hosts.find((h) => h.id === hostId);
        if (!host) {
          this.patchPanel(id, { posteState: 'none' });
          return;
        }
        this.patchPanel(id, {
          posteState: 'ready',
          poste: {
            name: host.name,
            rootName: host.rootName ?? null,
            os: host.os ?? null,
            shell: host.shell ?? null,
            elevated: !!host.elevated,
            connected: host.connected,
            lastSeenAt: host.lastSeenAt ?? null,
          },
        });
      },
      error: () => this.patchPanel(id, { posteState: 'error' }),
    });
  }

  /**
   * F-165 / SF-165-05 — charge la carte du projet courant pour le panneau `/sujet`. LECTURE seule
   * (`GET /api/workspaces/{id}/chat/resume`, isolé `user_id` + `requireOwned`) : aucun tour. Sans projet
   * connu, le panneau bascule en échec (rien à lire).
   */
  private loadSujetPanel(id: string): void {
    const workspaceId = this.projectId;
    if (!workspaceId) {
      this.patchPanel(id, { sujetState: 'error' });
      return;
    }
    this.atelier.getResume(workspaceId).subscribe({
      next: (resume) =>
        this.patchPanel(id, {
          sujetState: 'ready',
          sujet: {
            turns: resume.turns,
            mode: resume.mode ?? null,
            planTotal: resume.plan?.length ?? 0,
            hasFrontier: !!resume.threadStartedAt,
          },
        }),
      error: () => this.patchPanel(id, { sujetState: 'error' }),
    });
  }

  /** Met à jour un panneau par son id, sans toucher aux autres. */
  private patchPanel(id: string, patch: Partial<SlashPanel>): void {
    this.slashPanels.update((panels) =>
      panels.map((panel) => (panel.id === id ? { ...panel, ...patch } : panel)),
    );
  }

  /**
   * Le budget hebdomadaire applicable au fil, s'il est DÉJÀ lisible (lecture admin `WeeklyBudgetService`,
   * déjà chargée par le terminal) — sinon `null`, et le panneau `/cout` n'affiche aucun budget (jamais
   * un plafond inventé). La vue budget non-admin par projet est reportée à SF-165-04 (cadrage §7).
   */
  costBudget(): ThreadCostBudget | null {
    const client = this.weeklyBudget.clientOf(this.hostId);
    if (!client || client.budgetEur === null) {
      return null;
    }
    return { hostName: client.hostName, budgetEur: client.budgetEur, spentEur: client.spentEur };
  }

  /** Retire un panneau du fil (bouton fermer). Purement local. */
  dismissPanel(panel: SlashPanel): void {
    this.slashPanels.update((panels) => panels.filter((p) => p.id !== panel.id));
  }

  /** Envoie la demande saisie (touche Entrée ou bouton), sauf pendant un envoi. */
  submit(): void {
    // LECTURE SEULE STRICTE (F-83 / SF-83-01) : le gabarit ne rend aucune invite, et le code refuse
    // aussi — un envoi n'a pas à dépendre du seul fait qu'un champ soit absent de l'écran.
    if (this.readOnly) {
      return;
    }
    // F-165 / SF-165-01 : une commande vue/action est INTERCEPTÉE AVANT tout `send`. Elle se dispatche
    // localement (panneau) et ne consomme AUCUN tour modèle — même au plafond de terminaux vivants, car
    // une vue gratuite ne coûte rien. Une macro F-121 ou un message normal, eux, ne sont PAS interceptés.
    const panelCommand = parsePanelCommand(this.draft);
    if (panelCommand) {
      this.dispatchPanelCommand(panelCommand.command, panelCommand.arg);
      return;
    }
    // Le refus du plafond bloque l'envoi — c'est ce qui fait du plafond un garde-fou de dépense
    // plutôt qu'un message décoratif (F-70 / SF-70-01).
    if (this.liveLimitReached) {
      return;
    }
    // F-285 / SF-285-02 : une carte Teams ajoutée suffit à faire un envoi.
    if (this.draft.trim().length === 0 && !this.teamsAttached) {
      return;
    }
    // Pendant un tour, envoyer PRÉCISE (F-84 / SF-84-06) — le parent en décide. Sans précision
    // possible (bac à sable hébergé), un envoi pendant un tour reste refusé.
    if (!this.submitting || this.steerable) {
      // F-204 / SF-204-01 — notifications actives par défaut : la demande du navigateur, s'il faut
      // la faire, se greffe UNE fois sur ce geste (exigé par le navigateur), sans bannière.
      this.pushActivation.askOnceOnGesture();
      // F-146 / SF-146-01 : les références encore présentes reprennent leur texte intégral. Celles
      // que l'utilisateur a effacées ne sont PAS réinjectées — rien ne part qu'il n'ait sous les
      // yeux. Le brouillon est réécrit avant l'émission, car c'est lui que le parent envoie.
      let outgoing = this.draft;
      const pastes = this.pastes();
      if (pastes.length > 0) {
        outgoing = expand(this.draft, pastes);
        this.pastes.set([]);
      }
      this.pasteCounter = 0;
      // F-201 / SF-201-02 : chaque marqueur `[Image #N]` encore présent devient une référence explicite
      // au fichier déposé, À SA PLACE dans le texte. Un marqueur effacé n'est pas réinjecté.
      outgoing = translateMarkers(outgoing, this.depositNotices);
      // F-121 / SF-121-23 : une slash-command CONNUE est expansée de façon déterministe en son
      // prompt imposé (arguments libres ajoutés en contexte). Une commande inconnue part littérale.
      const commandExpansion = expandSlashCommand(outgoing);
      if (commandExpansion !== null) {
        outgoing = commandExpansion;
      }
      if (outgoing !== this.draft) {
        this.draftChange.emit(outgoing);
      }
      this.slashDismissed.set(false);
      this.slashHighlight.set(0);
      // F-193 : la demande part — Plume a fini son office.
      this.closePlume();
      this.send.emit();
    }
  }

  /** Où en est une précision, en toutes lettres (F-84 / SF-84-06). */
  steerStateLabel(steer: AtelierSteerState): string {
    switch (steer.status) {
      case 'applied':
        // F-282 / SF-282-02 : l'envoi rejoint la réponse en cours — le dire, plutôt que « précision ».
        return steer.step
          ? `ajouté à l’analyse en cours · lu à l’étape ${steer.step}`
          : 'ajouté à l’analyse en cours';
      case 'followup':
        return 'ouvre un tour de suite';
      case 'dropped':
        return 'non prise en compte — tour arrêté';
      default:
        // SF-121-11 : la file est consultée entre les appels d'outils, plus seulement à la
        // frontière d'étape. Promettre « l'étape suivante » promettrait plus d'attente qu'il n'y en a.
        return 'ajouté à l’analyse en cours — lu dès la fin de l’outil en cours';
    }
  }

  /**
   * Nomme un terminal vivant pour le bandeau de refus : « projet — chez poste ». Sans le nom, un
   * refus qui dit « fermez-en un » ne dit pas lequel, et n'est donc pas actionnable
   * (F-70 / SF-70-01).
   */
  liveTerminalLabel(entry: LiveTerminalEntry): string {
    const project = entry.workspaceName?.trim() || 'Projet sans nom';
    const host = entry.hostName?.trim();
    return host ? `${project} — chez ${host}` : project;
  }

  blockLabel = blockLabel;
  visibleOutput = visibleOutput;
  hiddenLineCount = hiddenLineCount;
  /**
   * Découpe « L'essentiel » / « Le détail » d'une réponse d'agent (F-126 / SF-126-01). Le gabarit
   * l'interroge pour chaque message : sans marqueur, `essential` est `null` et le rendu reste celui
   * d'avant F-126 (repli gracieux).
   */
  splitEssential = splitEssential;
  splitEssentialWithFallback = splitEssentialWithFallback;
  /** F-203 / SF-203-02 : la réponse porte-t-elle un bloc « message à envoyer » (encart copiable) ? */
  hasBlockSegment = hasBlockSegment;

  // ---- F-211 / SF-211-02 : « Marquer envoyé » sur un encart mail/message ----

  private readonly messageSends = inject(MessageSendsService);
  /** Les décisions relevées dans les échanges affichés (F-311 / SF-311-04). */
  protected readonly decisionNotes = inject(DecisionNotesFeed);
  private readonly reviewGate = inject(MessageReviewGate);

  /**
   * F-313 / SF-313-02 — le dernier message prêt à partir du fil : son arrivée fait relire l'état du relecteur (rien de
   * plus qu'une lecture en mode observation).
   */
  private readonly lastMessageToSend = computed(() => {
    const items = this.messagesValue();
    for (let i = items.length - 1; i >= 0; i--) {
      if (items[i].role === 'ASSISTANT' && AtelierTerminalComponent.PERSISTED_ID.test(items[i].id ?? '')
        && hasBlockSegment(splitMessageBlocks(items[i].content))) {
        return items[i].id;
      }
    }
    return null;
  });
  private readonly followReviews = effect(() => {
    const workspaceId = this.projectIdValue();
    if (workspaceId && this.lastMessageToSend()) {
      untracked(() => this.reviewGate.follow(workspaceId));
    }
  });

  /** Une garde par encart, stable d'un rendu à l'autre. */
  private readonly reviewGuards = new Map<string, (gesture: SendGesture, proceed: () => void) => void>();

  /** F-313 — la garde de « Copier » sur l'encart, ou `null` s'il ne désigne pas une réponse persistée. */
  reviewGuardOf(message: AtelierThreadItem | null | undefined, index: number) {
    if (!message || index < 0) {
      return null;
    }
    const key = AtelierTerminalComponent.sendKey(message.id, index);
    let guard = this.reviewGuards.get(key);
    if (!guard) {
      guard = (gesture, proceed) => this.reviewGate.run(message.id, index, gesture, proceed);
      this.reviewGuards.set(key, guard);
    }
    return guard;
  }
  private readonly teamsUiaApi = inject(TeamsUiaService);

  /** Les envois marqués du terminal ouvert, par « messageId#rang ». */
  readonly sentBlocks = signal<Record<string, MessageSend>>({});

  /** Les encarts dont l'appel est en cours (« messageId#rang »). */
  readonly sendingBlocks = signal<ReadonlySet<string>>(new Set());

  private static sendKey(messageId: string, index: number): string {
    return `${messageId}#${index}`;
  }

  /** Un identifiant de message persisté (UUID) : seuls ceux-là se marquent envoyés. */
  private static readonly PERSISTED_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

  /**
   * Le rang de l'encart dans la réponse **complète** — même rendu dans « L'essentiel », « Le détail »
   * ou une carte par question —, ou -1 s'il ne se marque pas (flux en direct, message non persisté).
   */
  private readonly http = inject(HttpClient);

  /** Aucune image jointe : référence stable pour l'encart. */
  readonly noImages: readonly ClipboardImage[] = [];

  /** Les images d'un encart, mémorisées par terminal et captures (référence stable d'un rendu à l'autre). */
  private readonly clipboardImagesCache = new Map<string, readonly ClipboardImage[]>();

  /**
   * **Ce que « Copier » de l'encart emporte** (F-212 / SF-212-05) : les captures jointes, chargées par la
   * route isolée du propriétaire au moment du clic seulement. Jamais envoyées au modèle.
   */
  clipboardImagesOf(proof: AtelierProofBlock): readonly ClipboardImage[] {
    const key = `${this.projectId ?? ''}|${proof.captures.map((capture) => capture.id).join(',')}`;
    let images = this.clipboardImagesCache.get(key);
    if (!images) {
      images = proofClipboardImages(proof, this.projectId, this.http);
      this.clipboardImagesCache.set(key, images);
    }
    return images;
  }

  /**
   * **Les captures jointes à un encart** (F-212 / SF-212-04, usage cible) : celles que la balise désigne
   * (```message preuves=<id1>,<id2>), cherchées dans tout le fil et dans le tour en cours — une capture
   * introuvable est affichée quand même par sa route (SF-212-06) ; à défaut de référence dans la réponse,
   * celles du tour s’affichent sous son DERNIER encart. `null` : rien à joindre.
   */
  attachedProof(message: AtelierThreadItem | null | undefined, block: CopyBlock): AtelierProofBlock | null {
    if (block.preuves && block.preuves.length > 0) {
      // F-212 / SF-212-06 : les blocs du fil chargé ET ceux du tour en cours — l'encart s'écrit souvent
      // dans le tour même qui a pris les captures.
      const blocks = [
        ...this.messages.flatMap((item) => item.terminal ?? []),
        ...(this.streaming?.blocks ?? []),
      ];
      const found: { capture: AtelierProofCapture; proof: AtelierProofBlock | null }[] = [];
      for (const id of block.preuves) {
        const owner = blocks.find((candidate) => candidate.proof?.captures.some((capture) => capture.id === id));
        const capture = owner?.proof?.captures.find((candidate) => candidate.id === id);
        // REPLI (SF-212-06) : une capture qui n'est pas dans le fil chargé (autre fil, tour non relu) est
        // affichée quand même, par sa route isolée — mieux qu'une image qui ne vient jamais.
        found.push(capture && owner?.proof ? { capture, proof: owner.proof } : { capture: { id, width: null, height: null }, proof: null });
      }
      const proofs = [...new Set(found.map((entry) => entry.proof).filter((proof): proof is AtelierProofBlock => !!proof))];
      return {
        title: proofs.length > 0 ? proofs.map((proof) => proof.title).join(' · ') : 'Captures jointes',
        step: proofs[0]?.step ?? null,
        host: proofs[0]?.host ?? null,
        os: proofs[0]?.os ?? null,
        shell: proofs[0]?.shell ?? null,
        captures: found.map((entry) => entry.capture),
        commands: proofs.flatMap((proof) => proof.commands),
        // F-268 : les fichiers des captures désignées, dans l'ordre de la balise.
        files: block.preuves.flatMap((id) => proofs.flatMap((proof) => proof.files ?? [])
          .filter((file) => file.captureId === id)),
      };
    }
    if (!message) {
      return null;
    }
    const proofs = (message.terminal ?? [])
      .map((terminalBlock) => terminalBlock.proof)
      .filter((proof): proof is AtelierProofBlock => !!proof && proof.captures.length > 0);
    if (proofs.length === 0) {
      return null;
    }
    const encarts = splitMessageBlocks(message.content)
      .filter((segment) => segment.kind === 'block')
      .map((segment) => (segment as { block: CopyBlock }).block);
    if (encarts.some((candidate) => (candidate.preuves?.length ?? 0) > 0)) {
      return null;
    }
    if (messageBlockIndex(message.content, block) !== encarts.length - 1) {
      return null;
    }
    return {
      ...proofs[0],
      title: proofs.map((proof) => proof.title).join(' · '),
      captures: proofs.flatMap((proof) => proof.captures),
      commands: proofs.flatMap((proof) => proof.commands),
      files: proofs.flatMap((proof) => proof.files ?? []),
    };
  }

  sendIndexOf(message: AtelierThreadItem | null | undefined, block: CopyBlock): number {
    if (!message || !AtelierTerminalComponent.PERSISTED_ID.test(message.id ?? '')) {
      return -1;
    }
    return messageBlockIndex(message.content, block);
  }

  /** Le contrôle des faits du bloc (F-304 / SF-304-03), ou `null` : réponse d'avant F-304, rang inconnu. */
  factCheckOf(message: AtelierThreadItem | null | undefined, index: number): MessageFactCheck | null {
    return index < 0 ? null : (message?.factChecks?.find((check) => check.index === index) ?? null);
  }

  /** L'instant de l'envoi marqué, ou `null`. */
  sentAtOf(message: AtelierThreadItem | null | undefined, index: number): string | null {
    if (!message || index < 0) {
      return null;
    }
    return this.sentBlocks()[AtelierTerminalComponent.sendKey(message.id, index)]?.sentAt ?? null;
  }

  isSending(message: AtelierThreadItem | null | undefined, index: number): boolean {
    return !!message && index >= 0
      && this.sendingBlocks().has(AtelierTerminalComponent.sendKey(message.id, index));
  }

  /** Relit les envois marqués du terminal ouvert (à son ouverture : l'état survit au rechargement). */
  private loadSentBlocks(workspaceId: string): void {
    this.sentBlocks.set({});
    this.messageSends.list(workspaceId).subscribe({
      next: (sends) => {
        if (this.projectId !== workspaceId) {
          return;
        }
        const byKey: Record<string, MessageSend> = {};
        for (const send of sends ?? []) {
          byKey[AtelierTerminalComponent.sendKey(send.messageId, send.blockIndex)] = send;
        }
        this.sentBlocks.set(byKey);
      },
      error: () => {
        // Best-effort : sans l'état, l'encart propose simplement « Marquer envoyé ».
      },
    });
  }

  /** F-303 — le dépôt de cet encart est en cours. */
  isDepositing(message: AtelierThreadItem | null | undefined, index: number): boolean {
    return !!message && index >= 0 && this.teamsDepositing() === AtelierTerminalComponent.sendKey(message.id, index);
  }

  /** F-303 — le résultat du dernier dépôt de cet encart, ou `null`. */
  depositOutcomeOf(message: AtelierThreadItem | null | undefined, index: number): TeamsDepositResult | null {
    const outcome = this.depositOutcome();
    return !!message && index >= 0 && outcome?.key === AtelierTerminalComponent.sendKey(message.id, index)
      ? outcome.result : null;
  }

  /**
   * F-303 / SF-303-02 — [Déposer dans Teams] : le poste ouvre la conversation du destinataire et y dépose le
   * message en brouillon. JAMAIS envoyé : l'utilisateur relit et appuie sur Entrée dans Teams. `choice` : la
   * conversation choisie dans la liste proposée.
   */
  onDeposit(message: AtelierThreadItem, index: number, choice: TeamsDepositCandidate | null = null): void {
    const workspaceId = this.projectId;
    if (!workspaceId || index < 0 || this.readOnly || this.teamsDepositing()) {
      return;
    }
    this.reviewGate.run(message.id, index, 'deposit', () => this.depositNow(workspaceId, message, index, choice));
  }

  private depositNow(workspaceId: string, message: AtelierThreadItem, index: number,
    choice: TeamsDepositCandidate | null): void {
    const key = AtelierTerminalComponent.sendKey(message.id, index);
    this.teamsDepositing.set(key);
    this.depositOutcome.set(null);
    this.teamsUiaApi.deposit(workspaceId, message.id, index,
      choice ? { aid: choice.aid, label: choice.label } : null).subscribe({
      next: (result) => {
        this.teamsDepositing.set(null);
        if (this.projectId === workspaceId) {
          this.depositOutcome.set({ key, result });
        }
      },
      error: (err) => {
        this.teamsDepositing.set(null);
        this.snackBar.open(httpErrorMessage(err, 'Le message n\'a pas pu être déposé dans Teams.'), 'OK',
          { duration: 6000 });
      },
    });
  }

  /** F-303 — ferme le résultat d'un dépôt. */
  closeDepositOutcome(): void {
    this.depositOutcome.set(null);
  }

  /** [Marquer envoyé] — aucun tour n'est lancé ; l'agent l'apprendra au tour suivant. */
  onMarkSent(message: AtelierThreadItem, index: number): void {
    const workspaceId = this.projectId;
    if (!workspaceId || index < 0 || this.readOnly) {
      return;
    }
    this.reviewGate.run(message.id, index, 'mark', () => this.markSentNow(workspaceId, message, index));
  }

  private markSentNow(workspaceId: string, message: AtelierThreadItem, index: number): void {
    const key = AtelierTerminalComponent.sendKey(message.id, index);
    this.setSending(key, true);
    this.messageSends.mark(workspaceId, message.id, index).subscribe({
      next: (send) => {
        this.setSending(key, false);
        if (this.projectId !== workspaceId) {
          return;
        }
        this.sentBlocks.update((current) => ({ ...current, [key]: send }));
        if (send.attenteKey) {
          this.loadActionCount(workspaceId); // l'attente liée est passée « Demandé »
        }
      },
      error: () => {
        this.setSending(key, false);
        this.snackBar.open('Impossible de marquer ce message comme envoyé.', 'OK', { duration: 4000 });
      },
    });
  }

  /** F-302 / SF-302-02 — l'envoi a été reconnu dans une capture Teams (et non marqué à la main). */
  sentDetectedOf(message: AtelierThreadItem | null | undefined, index: number): boolean {
    if (!message || index < 0) {
      return false;
    }
    return this.sentBlocks()[AtelierTerminalComponent.sendKey(message.id, index)]?.origin === 'DETECTED';
  }

  /**
   * F-302 / SF-302-02 — « Marquer envoyé » sur un message que la capture Teams a seulement proposé : même geste que
   * sur l'encart (F-211), sans tour.
   */
  onMarkProposed(item: TeamsDetectionItem): void {
    const workspaceId = this.projectId;
    if (!workspaceId || this.readOnly || this.markingProposal()) {
      return;
    }
    const key = AtelierTerminalComponent.sendKey(item.messageId, item.blockIndex);
    this.markingProposal.set(key);
    this.messageSends.mark(workspaceId, item.messageId, item.blockIndex).subscribe({
      next: (send) => {
        this.markingProposal.set(null);
        if (this.projectId !== workspaceId) {
          return;
        }
        this.markedProposals.update((current) => new Set([...current, key]));
        this.sentBlocks.update((current) => ({ ...current, [key]: send }));
        if (send.attenteKey) {
          this.loadActionCount(workspaceId);
        }
      },
      error: () => {
        this.markingProposal.set(null);
        this.snackBar.open('Impossible de marquer ce message comme envoyé.', 'OK', { duration: 4000 });
      },
    });
  }

  /** [Annuler] l'envoi marqué ; l'attente liée revient comme avant si elle n'a pas bougé. */
  onCancelSent(message: AtelierThreadItem, index: number): void {
    const workspaceId = this.projectId;
    if (!workspaceId || index < 0 || this.readOnly) {
      return;
    }
    const key = AtelierTerminalComponent.sendKey(message.id, index);
    const hadAttente = !!this.sentBlocks()[key]?.attenteKey;
    this.setSending(key, true);
    this.messageSends.cancel(workspaceId, message.id, index).subscribe({
      next: () => {
        this.setSending(key, false);
        if (this.projectId !== workspaceId) {
          return;
        }
        this.sentBlocks.update((current) => {
          const next = { ...current };
          delete next[key];
          return next;
        });
        if (hadAttente) {
          this.loadActionCount(workspaceId);
        }
      },
      error: () => {
        this.setSending(key, false);
        this.snackBar.open('Impossible d\'annuler.', 'OK', { duration: 4000 });
      },
    });
  }

  private setSending(key: string, on: boolean): void {
    this.sendingBlocks.update((current) => {
      const next = new Set(current);
      if (on) {
        next.add(key);
      } else {
        next.delete(key);
      }
      return next;
    });
  }

  /**
   * Numérotation des fils, mémorisée **par tableau de blocs** (F-35 SF-35-03). Le gabarit interroge
   * chaque bloc : sans mémo, la table serait recalculée à chaque bloc et à chaque cycle de détection.
   * Le tour en cours produit un nouveau tableau à chaque événement, ce qui invalide naturellement
   * l'entrée — d'où la `WeakMap`, qui n'a rien à purger.
   */
  private readonly subtaskCache = new WeakMap<AtelierTerminalBlock[], Map<string, number>>();

  /**
   * Libellé de sous-tâche d'un bloc, ou `null` s'il appartient au travail principal. Un run
   * séquentiel n'en produit aucun : l'écran est alors strictement celui d'avant F-35.
   */
  subtaskLabel(blocks: AtelierTerminalBlock[], block: AtelierTerminalBlock): string | null {
    let indexes = this.subtaskCache.get(blocks);
    if (!indexes) {
      indexes = subtaskIndexes(blocks);
      this.subtaskCache.set(blocks, indexes);
    }
    return subtaskLabel(block, indexes);
  }

  // ------------------------------------------------ sous-agents en action (F-150 / SF-150-06)

  /**
   * Si le bloc à `index` **ouvre** un lot d'explorations parallèles (≥ 2 `explore` adjacents), rend
   * le lot pour le gabarit ; sinon `null`. Voir `sub-agents.ts` : le regroupement se lit de la
   * transcription, sans identifiant de groupe backend.
   */
  exploreGroupAt(blocks: AtelierTerminalBlock[], index: number): SubAgentExploreGroup | null {
    return exploreGroupAt(blocks, index);
  }

  /** Vrai si le bloc à `index` est un membre non-ouvrant d'un lot regroupé : le gabarit le masque. */
  isGroupedExploreMember(blocks: AtelierTerminalBlock[], index: number): boolean {
    return isGroupedExploreMember(blocks, index);
  }

  /** Vrai si le bloc est une sous-tâche écrivaine `task` : le gabarit lui pose son badge/filet. */
  isTaskBlock(block: AtelierTerminalBlock): boolean {
    return isTaskBlock(block);
  }

  /** La question d'un sous-agent d'exploration, sans habillage — pour la liste du bloc groupé. */
  subAgentQuestion(block: AtelierTerminalBlock): string {
    return subAgentQuestion(block);
  }

  // ------------------------------------------------ questions repérables + navigateur (F-126 / SF-126-02)

  /**
   * Numérotation des questions de l'utilisateur, mémorisée **par tableau de messages** (même geste que
   * `subtaskCache`). Chaque message `USER` reçoit son rang d'apparition (1, 2, 3…) ; le gabarit
   * l'interroge pour le badge « Q<n> » et pour l'ancre `terminal-q-<n>`, et le rail lit la même table.
   */
  private readonly questionNumberCache = new WeakMap<AtelierThreadItem[], Map<string, number>>();

  private questionNumbers(): Map<string, number> {
    let map = this.questionNumberCache.get(this.messages);
    if (!map) {
      map = new Map<string, number>();
      let n = 0;
      for (const message of this.messages) {
        if (message.role === 'USER') {
          n += 1;
          map.set(message.id, n);
        }
      }
      this.questionNumberCache.set(this.messages, map);
    }
    return map;
  }

  /** Rang d'une question de l'utilisateur (1, 2, 3…), ou `null` si le message n'est pas une question. */
  questionNumber(message: AtelierThreadItem): number | null {
    return this.questionNumbers().get(message.id) ?? null;
  }

  /**
   * Vrai si ce message est le **dernier message utilisateur** du fil (F-131 / SF-131-01) : c'est le
   * seul à porter le bouton « Rejouer » manuel — celui qu'un clic re-soumettra.
   */
  isLastUserMessage(message: AtelierThreadItem): boolean {
    for (let i = this.messages.length - 1; i >= 0; i -= 1) {
      if (this.messages[i].role === 'USER') {
        return this.messages[i].id === message.id;
      }
    }
    return false;
  }

  /**
   * Vrai si ce message est la **dernière réponse de l'assistant** du fil (F-162 / SF-162-05) : c'est
   * la seule à porter le filet HUMAIN de rappel « Chercher dans l'historique ». On ne le pose que là
   * pour rester discret — jamais sous chaque réponse.
   */
  isLastAssistantMessage(message: AtelierThreadItem): boolean {
    for (let i = this.messages.length - 1; i >= 0; i -= 1) {
      if (this.messages[i].role !== 'USER') {
        return this.messages[i].id === message.id;
      }
    }
    return false;
  }

  /** Ancre stable d'une question, pour le saut depuis le rail (`id` du bloc dans le fil). */
  questionAnchorId(message: AtelierThreadItem): string {
    const number = this.questionNumber(message);
    return number === null ? '' : `terminal-q-${number}`;
  }

  /**
   * Les questions de l'utilisateur, numérotées, pour le rail « Vos questions ». Vide → le rail ne
   * s'affiche pas. Le contenu sert de libellé cliquable ; l'ancre pointe vers le bloc du fil.
   */
  get userQuestions(): { number: number; content: string; anchorId: string }[] {
    const out: { number: number; content: string; anchorId: string }[] = [];
    // F-117 / SF-117-06 : le rail ne liste que les questions AFFICHÉES — sinon il proposerait de
    // sauter vers un bloc replié, dont l'ancre n'est pas dans le DOM. La numérotation reste globale
    // (basée sur le fil complet), donc après un repli le rail commence honnêtement à Q5, Q6…
    for (const message of this.displayedMessages) {
      if (message.role === 'USER') {
        const number = this.questionNumbers().get(message.id) ?? out.length + 1;
        out.push({ number, content: message.content, anchorId: `terminal-q-${number}` });
      }
    }
    return out;
  }

  /**
   * Saute à une question depuis le rail. On cherche l'ancre **dans le fil de CE terminal** (jamais
   * dans le document entier : plusieurs terminaux peuvent coexister), puis on l'amène en tête du
   * conteneur de défilement.
   */
  // ---------------------------------------------------- barre d'état du bas (F-207 / SF-207-03)

  readonly dockItems = DOCK_ITEMS;
  /** Les puces retirées par l'utilisateur (préférence par appareil). */
  readonly dockHidden = signal<Set<DockKey>>(readDockHidden());
  /** Le tiroir de la barre d'état est-il ouvert ? */
  readonly dockOpen = signal(false);
  private dockTimer: ReturnType<typeof setTimeout> | null = null;
  /** Le point du matin calcule lui-même s'il a quelque chose à dire : on le lui demande. */
  private readonly morningBand = viewChild(TerminalMorningBandComponent);

  /** Le parcours attend une décision : elle reste dans le flux, jamais repliée. */
  journeyAwaitsGesture(): boolean {
    return journeyAwaitsGesture(this.journey());
  }

  /** La puce est-elle affichée (non retirée par l'utilisateur) ? */
  dockShows(key: DockKey): boolean {
    return !this.dockHidden().has(key);
  }

  /** Tout ce qui pourrait avoir une puce, retirée ou non : la barre existe pour qu'on puisse la régler. */
  private dockCandidates(): DockChip[] {
    const chips: (DockChip | null)[] = [
      journeyChip(this.journey()),
      planChip(this.carriedPlan, this.streaming !== null),
      this.morningBand()?.visible()
        ? { key: 'matin', icon: 'wb_sunny', label: 'Point du matin', await: false, warn: false }
        : null,
      attentesChip(this.attentesBoard(), this.reviewPending()),
    ];
    return chips.filter((chip): chip is DockChip => chip !== null);
  }

  /** Les puces de la barre : une décision attendue s'y montre même si la puce a été retirée. */
  dockChips(): DockChip[] {
    return this.dockCandidates().filter((chip) => this.dockShows(chip.key) || chip.await);
  }

  /**
   * La barre existe dès qu'une puce pourrait s'y montrer, même retirée : c'est là qu'on la remet.
   * Le tiroir, lui, est toujours rendu (vide, il ne prend aucune place) — c'est ce qui permet au point
   * du matin, qui lit sa propre source, de dire s'il a quelque chose.
   */
  dockBarVisible(): boolean {
    return this.dockCandidates().length > 0;
  }

  toggleDockItem(key: DockKey): void {
    const next = new Set(this.dockHidden());
    if (next.has(key)) {
      next.delete(key);
    } else {
      next.add(key);
    }
    this.dockHidden.set(next);
    writeDockHidden(next);
  }

  openDock(): void {
    this.clearDockTimer();
    this.dockOpen.set(true);
  }

  toggleDock(): void {
    this.clearDockTimer();
    this.dockOpen.update((open) => !open);
  }

  closeDockSoon(): void {
    this.clearDockTimer();
    this.dockTimer = setTimeout(() => {
      this.dockTimer = null;
      this.dockOpen.set(false);
    }, QRAIL_HIDE_DELAY_MS);
  }

  closeDockNow(): void {
    this.clearDockTimer();
    this.dockOpen.set(false);
  }

  onDockFocusOut(event: FocusEvent): void {
    const next = event.relatedTarget as Node | null;
    if (next && (event.currentTarget as HTMLElement | null)?.contains(next)) {
      return;
    }
    this.closeDockSoon();
  }

  private clearDockTimer(): void {
    if (this.dockTimer !== null) {
      clearTimeout(this.dockTimer);
      this.dockTimer = null;
    }
  }

  /** Le tiroir d'en-tête (cible d'exécution, poste connecté) est-il ouvert (F-207 / SF-207-04) ? */
  readonly topDrawerOpen = signal(false);
  private topDrawerTimer: ReturnType<typeof setTimeout> | null = null;

  /** Ouvert par un geste, ou d'office pendant une bascule de cible (on la voit aboutir). */
  topDrawerShown(): boolean {
    return this.topDrawerOpen() || this.switchingTarget;
  }

  /**
   * La ligne d'état du poste est NOMINALE (poste connu, runner connecté) : elle peut se ranger dans le
   * tiroir. Sinon c'est une alerte (inconnu, déconnecté, reprise) et elle reste dans le flux.
   */
  hostNominal(): boolean {
    return this.hostKnown() && this.runnerStatus?.connected === true;
  }

  /** La souris entre dans l'en-tête : ouvrir après un court délai d'intention (on peut juste passer). */
  onBarEnter(): void {
    this.clearTopDrawerTimer();
    this.topDrawerTimer = setTimeout(() => {
      this.topDrawerTimer = null;
      this.topDrawerOpen.set(true);
    }, TOP_DRAWER_INTENT_MS);
  }

  openTopDrawer(): void {
    this.clearTopDrawerTimer();
    this.topDrawerOpen.set(true);
  }

  toggleTopDrawer(): void {
    this.clearTopDrawerTimer();
    this.topDrawerOpen.update((open) => !open);
  }

  closeTopDrawerSoon(): void {
    this.clearTopDrawerTimer();
    this.topDrawerTimer = setTimeout(() => {
      this.topDrawerTimer = null;
      this.topDrawerOpen.set(false);
    }, QRAIL_HIDE_DELAY_MS);
  }

  closeTopDrawerNow(): void {
    this.clearTopDrawerTimer();
    this.topDrawerOpen.set(false);
  }

  onTopDrawerFocusOut(event: FocusEvent): void {
    const next = event.relatedTarget as Node | null;
    if (next && (event.currentTarget as HTMLElement | null)?.contains(next)) {
      return;
    }
    this.closeTopDrawerSoon();
  }

  private clearTopDrawerTimer(): void {
    if (this.topDrawerTimer !== null) {
      clearTimeout(this.topDrawerTimer);
      this.topDrawerTimer = null;
    }
  }

  /** Le rail « Vos questions » est-il déployé par-dessus le fil (F-207 / SF-207-02) ? */
  readonly qrailOpen = signal(false);
  /** Hauteur max du rail ouvert : la partie visible du fil, pour qu'il ne soit jamais coupé. */
  readonly qrailMax = signal<string | null>(null);
  private qrailTimer: ReturnType<typeof setTimeout> | null = null;

  /** Les pastilles de la lisière : les 12 dernières questions, au plus. */
  qrailEdgeQuestions(): { number: number; content: string; anchorId: string }[] {
    return this.userQuestions.slice(-QRAIL_EDGE_MAX);
  }

  /** Combien de questions plus anciennes la lisière ne montre pas (« +N »), 0 sinon. */
  qrailHiddenCount(): number {
    return Math.max(0, this.userQuestions.length - QRAIL_EDGE_MAX);
  }

  openQrail(): void {
    this.clearQrailTimer();
    const visible = this.scrollback?.nativeElement?.clientHeight ?? 0;
    this.qrailMax.set(visible > 0 ? `${Math.max(160, visible - 16)}px` : null);
    this.qrailOpen.set(true);
  }

  /** Repli différé : la souris qui frôle la lisière ne fait pas clignoter le rail. */
  closeQrailSoon(): void {
    this.clearQrailTimer();
    this.qrailTimer = setTimeout(() => {
      this.qrailTimer = null;
      this.qrailOpen.set(false);
    }, QRAIL_HIDE_DELAY_MS);
  }

  closeQrailNow(): void {
    this.clearQrailTimer();
    this.qrailOpen.set(false);
  }

  onQrailFocusOut(event: FocusEvent): void {
    const next = event.relatedTarget as Node | null;
    if (next && (event.currentTarget as HTMLElement | null)?.contains(next)) {
      return;
    }
    this.closeQrailSoon();
  }

  private clearQrailTimer(): void {
    if (this.qrailTimer !== null) {
      clearTimeout(this.qrailTimer);
      this.qrailTimer = null;
    }
  }

  // ------------------------------------------------------------------ F-245 / SF-245-03 : la ligne-lien

  /** Les paramètres de l'adresse d'une ligne-lien : le chantier (s'il y en a un) et la réponse (si le tour a fini). */
  linkQuery(link: AtelierMessageLink): Record<string, string> {
    const query: Record<string, string> = {};
    if (link.chantier !== null && link.chantier !== undefined) {
      query['chantier'] = String(link.chantier);
    }
    if (link.messageId) {
      query['message'] = link.messageId;
    }
    return query;
  }

  /** Le texte d'une ligne-lien sur une ligne : « ↗ Helios · chantier 3 — « … » · fait — 🎙 … ». */
  linkText(content: string): string {
    return (content ?? '').split('\n').map((line) => line.trim()).filter((line) => line.length > 0).join(' — ');
  }

  /**
   * La réponse vers laquelle défiler une fois le fil affiché (`?message=` d'une ligne-lien, F-245 / SF-245-03) ;
   * `null` : rien à faire. Prise une seule fois : le fil reprend ensuite son comportement ordinaire.
   */
  @Input()
  set focusMessageId(value: string | null) {
    this.focusMessageValue.set(value ?? null);
  }
  private readonly focusMessageValue = signal<string | null>(null);

  private readonly focusMessageEffect = effect(() => {
    const id = this.focusMessageValue();
    if (!id || !this.messagesValue().some((m) => m.id === id)) {
      return;
    }
    this.focusMessageValue.set(null);
    // Après le rendu du fil (et son défilement vers le bas) : l'ancre de la réponse vient en tête.
    setTimeout(() => {
      const container = this.scrollback?.nativeElement ?? (this.hostElement.nativeElement as HTMLElement);
      container?.querySelector<HTMLElement>(`[data-message-id="${id}"]`)
        ?.scrollIntoView?.({ behavior: 'smooth', block: 'start' });
    }, 120);
  });

  scrollToQuestion(anchorId: string): void {
    const container = this.scrollback?.nativeElement;
    const target = container?.querySelector<HTMLElement>(`[id="${anchorId}"]`);
    target?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  }

  /** Coût d'un tour : « m:ss · N tokens ». */
  costLabel(cost: AtelierTurnCost): string {
    const base = `${formatElapsed(cost.elapsedSeconds)} · ${cost.tokens.toLocaleString('fr-FR')} tokens`;
    // Le montant n'arrive que pour l'administrateur (F-133 / SF-133-02) : rien à cacher ici, il
    // est simplement absent pour les autres.
    return cost.amount ? `${base} · ${cost.amount}` : base;
  }

  /** Déplie/replie la sortie d'un bloc. */
  toggleBlock(block: AtelierTerminalBlock): void {
    block.expanded = !block.expanded;
  }

  // ------------------------------------------------ blocs riches (F-89 / SF-89-03)

  certaintyLabel = certaintyLabel;
  isUncertain = isUncertain;
  shortTime = shortTime;
  gapsLabel = gapsLabel;
  momentSpeaker = momentSpeaker;
  cardAsText = cardAsText;
  failureSeverity = failureSeverity;

  /** Le bloc d'échec de lecture Teams à afficher pour ce bloc, ou `null` (F-89 / SF-89-11). */
  failureCardOf(block: AtelierTerminalBlock): AtelierTeamsCard | null {
    return failureCardOf(block, this.teamsTerminal);
  }

  /** Le bandeau « réponse basée sur le projet » à afficher pour ce bloc, ou `null` (F-89 / SF-89-11). */
  fallbackBannerOf(block: AtelierTerminalBlock): AtelierTeamsCard | null {
    return fallbackBannerOf(block, this.teamsTerminal);
  }

  /**
   * L'image de moment **agrandie**, ou `null`. Un état d'<b>écran</b>, jamais une adresse : le
   * porter dans l'URL rouvrirait la page — et donc le fil — au moindre retour arrière. C'est
   * exactement le raisonnement de la mosaïque (F-83 / SF-83-03), et c'est son geste qu'on reprend.
   */
  readonly zoomedMomentId = signal<string | null>(null);

  /**
   * Images qui n'ont pas chargé. Leur moment <b>reste</b> : la phrase et l'heure suffisent à en
   * faire un moment, et le perdre avec son image perdrait ce qui a été dit.
   */
  private readonly failedImages = signal<ReadonlySet<string>>(new Set());

  /** La carte à afficher pour ce bloc, ou `null` — la garde d'affichage vit dans `teams-block.ts`. */
  cardOf(block: AtelierTerminalBlock): AtelierTeamsCard | null {
    return cardOf(block, this.teamsTerminal);
  }

  /** Adresse de l'image d'un moment, servie par la gateway sous l'isolation du terminal. */
  momentImageUrl(moment: AtelierTeamsMoment): string {
    return `/api/workspaces/${this.projectId ?? ''}/teams/moments/${encodeURIComponent(moment.imageId)}`;
  }

  /** Vrai si l'image de ce moment est agrandie. */
  isMomentZoomed(moment: AtelierTeamsMoment): boolean {
    return this.zoomedMomentId() === moment.imageId && moment.imageId.length > 0;
  }

  /** Vrai si l'image de ce moment n'a pas chargé. */
  isMomentImageBroken(moment: AtelierTeamsMoment): boolean {
    return this.failedImages().has(moment.imageId);
  }

  /**
   * **Un clic agrandit, un second rend l'image à sa place** — le geste de la mosaïque
   * (charte §13, F-83 / SF-83-03), qu'on n'invente pas deux fois.
   */
  toggleMomentZoom(moment: AtelierTeamsMoment): void {
    if (!moment.imageId) {
      return;
    }
    this.zoomedMomentId.update((current) => (current === moment.imageId ? null : moment.imageId));
  }

  /** Le libellé dit **l'état**, jamais une icône seule — même règle qu'en mosaïque. */
  momentZoomLabel(moment: AtelierTeamsMoment): string {
    const time = shortTime(moment.at);
    return this.isMomentZoomed(moment)
      ? `Réduire l'image de ${time}`
      : `Agrandir l'image de ${time}`;
  }

  /** Échap rend l'image à sa place. Le geste standard pour « revenir ». */
  @HostListener('document:keydown.escape')
  closeMomentZoom(): void {
    this.zoomedMomentId.set(null);
  }

  /**
   * L'image n'a pas chargé : on le <b>dit</b>, à sa place, et le moment reste. Une image manquante
   * qui laisserait un cadre vide ferait douter du reste du compte rendu.
   */
  onMomentImageError(moment: AtelierTeamsMoment): void {
    this.failedImages.update((current) => new Set([...current, moment.imageId]));
    if (this.zoomedMomentId() === moment.imageId) {
      this.zoomedMomentId.set(null);
    }
  }

  /** Ce qu'on écrit sous une ligne : l'auteur, s'il est connu. */
  lineAuthor(line: AtelierTeamsLine): string {
    return line.author;
  }

  diffCountLabel = diffCountLabel;
  omittedLabel = omittedLabel;

  /**
   * Lignes typées d'un diff, mémorisées **par vue de fichier** (F-37 SF-37-02). Le gabarit les
   * demande à chaque cycle de détection tant que le fichier est déplié : sans mémo, un diff de
   * quatre cents lignes serait redécoupé en boucle. La `WeakMap` n'a rien à purger — la vue meurt
   * avec le tour qui la porte.
   */
  private readonly diffCache = new WeakMap<AtelierFileDiffView, DiffLine[]>();

  /** Lignes du diff d'un fichier, prêtes à styler. */
  diffLines(view: AtelierFileDiffView): DiffLine[] {
    let lines = this.diffCache.get(view);
    if (!lines) {
      lines = diffLines(view);
      this.diffCache.set(view, lines);
    }
    return lines;
  }

  /**
   * Déplie/replie les modifications d'**un** fichier. Chaque fichier a son état : on ouvre celui
   * qu'on veut relire, les autres restent des lignes de une ligne.
   */
  toggleDiff(view: AtelierFileDiffView): void {
    view.expanded = !view.expanded;
  }
}

/** Marque d'état : fait, en cours, à faire. */
function switch_(status: string): string {
  switch (status) {
    case 'done':
      return '\u2713';
    case 'active':
      return '\u203A';
    default:
      return '\u00B7';
  }
}

/** Une demande « en parallèle » (F-221 / SF-221-04) : le chantier, le mode demandé (ou à choisir), l'origine. */
export interface ParallelLaunchRequest {
  number: number;
  mode: AutonomyMode | null;
  /** F-226 : `suggestion` (la puce de la barre du bas), `tab` (l'onglet de la bande). */
  source: 'board' | 'suite' | 'suggestion' | 'tab';
}

/** La préférence « ne plus suggérer de chantier parallèle » (F-226), par appareil. */
const SUGGEST_OFF_KEY = 'cg.suggestParallel.off';

/** Une reprise différée (F-223 / SF-223-01) et ce qu'elle a mémorisé au clic (SF-223-03). */
interface DeferredResume {
  workspaceId: string | null;
  /** Le chantier visé au clic (volet ou focus) : jamais appliquée à un autre. */
  chantier: number | null;
  message: string;
  /** Le brouillon au clic : il ne part que s'il est resté tel quel. */
  draft: string;
}

function currentDraft(draft: string | null | undefined): string {
  return (draft ?? '').trim();
}

function readFlag(key: string): boolean {
  try {
    return localStorage.getItem(key) === '1';
  } catch {
    return false;
  }
}

function writeFlag(key: string, on: boolean): void {
  try {
    if (on) {
      localStorage.setItem(key, '1');
    } else {
      localStorage.removeItem(key);
    }
  } catch {
    // stockage indisponible : la préférence vaut pour la page
  }
}

/** La clé d'une suggestion masquée : elle revient quand l'état du chantier change. */
function suggestionKey(c: { number: number; phase: string | null; done: number; unblocker?: { detail?: string | null } | null }): string {
  return `${c.number}|${c.phase}|${c.done}|${c.unblocker?.detail ?? ''}`;
}

/**
 * Combien de messages de tête ne sont pas du fil {@code lane} (F-246 / SF-246-02) : on compte tant que le message
 * porte un fil connu différent ; le premier message du chantier — ou sans fil connu — arrête le compte.
 */
export function leadingForeignCount(messages: readonly AtelierThreadItem[], lane: number | null): number {
  if (lane === null) {
    return 0;
  }
  let count = 0;
  for (const message of messages) {
    if (message.chantier === undefined || message.chantier === lane) {
      break;
    }
    count += 1;
  }
  return count;
}
