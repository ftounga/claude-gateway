import { Component, DestroyRef, OnInit, computed, effect, inject, signal, untracked } from '@angular/core';
import { NgTemplateOutlet } from '@angular/common';
import { toSignal } from '@angular/core/rxjs-interop';
import { map } from 'rxjs';
import { HttpErrorResponse } from '@angular/common/http';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatTooltipModule } from '@angular/material/tooltip';

import { MatDialog } from '@angular/material/dialog';
import { MatDividerModule } from '@angular/material/divider';
import { MatMenuModule } from '@angular/material/menu';
import { MatSnackBar } from '@angular/material/snack-bar';

import { AtelierService } from '../core/services/atelier.service';
import { GovernanceService } from '../core/services/governance.service';
import { PosteBillingService } from '../core/services/poste-billing.service';
import { TerminalActionsService } from '../core/services/terminal-actions.service';
import { TerminalActionCount } from '../core/models/terminal-actions.models';
import { HostPresenceService } from '../core/services/host-presence.service';
import { VigieService } from '../core/services/vigie.service';
import { RadarSubjectRef } from '../core/models/radar-subject.models';
import {
  GovernanceIntegrite,
  GovernanceIntegriteConstat,
  GovernanceMap,
  GovernanceMapFile,
  GovernanceMapGain,
  GovernanceMapGrowth,
  HostLearning,
} from '../core/models/governance.models';
import {
  HostFolder,
  HostProjectSummary,
  RunnerHostOverview,
} from '../core/models/atelier.models';
import { HostBadgeComponent } from '../shared/host-badge/host-badge.component';
import { ForgeCostAlertComponent } from '../shared/forge-cost-alert/forge-cost-alert.component';
import { ForgeMemoryNoticeComponent } from '../shared/forge-memory-notice/forge-memory-notice.component';
import { WeeklyBudgetComponent } from '../shared/weekly-budget/weekly-budget.component';
import { WeeklyBudgetService } from '../core/services/weekly-budget.service';
import { LiveBadgeComponent } from '../shared/live-badge/live-badge.component';
import { HostCommandsComponent } from '../shared/host-commands/host-commands.component';
import { HostTeamsUiaComponent } from '../shared/teams-uia/host-teams-uia.component';
import { HostPagesComponent } from '../shared/pages/host-pages.component';
import { PresentationsPanelComponent } from '../shared/presentations/presentations-panel.component';
import { GeneratedDocumentsPanelComponent } from '../shared/generated-documents/generated-documents-panel.component';
import { VideoGalleryComponent } from '../shared/videos/video-gallery.component';
import { ARCHIVE_ACCEPT } from '../shared/file-selectors';
import { HostTone, hostTone } from '../shared/host-identity';
import { MissionBadgeComponent } from '../shared/mission-badge/mission-badge.component';
import { SpacePitchComponent } from '../shared/space-pitch/space-pitch.component';
import { HostMailAddressComponent } from '../shared/host-mail-address/host-mail-address.component';
import { RunnerUpdateNoticeComponent } from '../shared/runner-update/runner-update-notice.component';
import { updatingPresence } from '../shared/runner-update/runner-update';
import { TerminalPreviewComponent } from '../shared/terminal-preview/terminal-preview.component';
import {
  FORGE_ACCESS_CODE_FRAGMENT,
  FORGE_ACCESS_BILLING_ROUTE,
  isForgeAccessDenied,
  openForgeAccessSnackBar,
} from '../shared/forge-access';
import {
  RunnerPairingDialogComponent,
  RunnerPairingDialogData,
} from '../atelier/runner/runner-pairing-dialog.component';
import {
  GitRepoDialogComponent,
  PickedGitRepository,
} from '../atelier/git/git-repo-dialog.component';
import { gitErrorMessage } from '../atelier/git/git-error.util';
import {
  TextPromptDialogComponent,
  TextPromptDialogData,
} from '../atelier/files/text-prompt-dialog.component';
import { MAX_UPLOAD_BYTES, httpErrorMessage, oversizeMessage } from '../shared/http-error.util';
import {
  AddProjectDialogComponent,
  AddProjectDialogData,
} from './add-project-dialog/add-project-dialog.component';
import {
  DeleteHostDialogComponent,
  DeleteHostDialogData,
} from './delete-host-dialog/delete-host-dialog.component';
import {
  CloseMissionDialogComponent,
  CloseMissionDialogData,
  CloseMissionDialogResult,
} from '../vigie/close-mission-dialog/close-mission-dialog.component';
import {
  MapFileDialogComponent,
  MapFileDialogData,
} from './map-file-dialog/map-file-dialog.component';
import { ForgeMapComponent } from './forge-map/forge-map.component';
import { ForgeRailComponent, RailRevenue } from './forge-rail/forge-rail.component';
import { CraDialogComponent } from './cra-dialog/cra-dialog.component';
import { eurosLabel } from '../shared/money';
import { ForgeProjectTileComponent } from './forge-project-tile/forge-project-tile.component';
import {
  ForgeRow,
  HOSTED_REF,
  awaitingCount,
  defaultHostRef,
  filterMatch,
  groupHosts,
  hostRef,
} from './forge-fleet';
import { CurrentClientService } from '../core/services/current-client.service';
import {
  FORGE_PROJECT_SORTS,
  ForgeProjectSort,
  filterProjects,
  sortProjects,
} from './forge-projects';
import {
  FORGE_TAB_LABELS,
  ForgeTab,
  GovernanceTabSummary,
  defaultTab,
  effectiveTab,
  governanceTabSummary,
  mapTabSummary,
  tabsFor,
} from './forge-tabs';
import { ClientBoardComponent } from './client-board/client-board.component';
import {
  KillHostDialogComponent,
  KillHostDialogData,
} from '../shared/kill-host-dialog/kill-host-dialog.component';
import { killHostSuccessMessage } from '../shared/kill-host-dialog/kill-host-messages';
import {
  HostMissionStatus,
  MISSION_STATUSES,
  isMissionClosed,
  missionHint,
  missionIcon,
  missionLabel,
  normalizeMissionStatus,
} from '../shared/mission-status';

/** Période de rafraîchissement de la vue, en millisecondes. */
export const POSTES_REFRESH_MS = 15_000;

/** Ce qui empêche la vue d'exister — distinct d'un simple hoquet pendant un rafraîchissement. */
export type PostesError = 'none' | 'network' | 'forbidden';

/**
 * Gains de carte montrés (F-93 / SF-93-03). **Trois**, pas six : le serveur en retient jusqu'à six,
 * l'écran en montre ce qu'on lit d'un coup d'œil. Au-delà, ce n'est plus un fait qu'on constate,
 * c'est une liste — et le PO a dit que ce n'était pas un tableau de bord.
 */
export const MAX_SHOWN_GAINS = 3;

/**
 * Constats d'intégrité montrés **par niveau** (F-95 / SF-95-03). Trois, pour la même raison que les
 * gains : chaque constat porte déjà son geste en une phrase complète, et une colonne de dix en
 * ferait un tableau de bord que personne ne lit.
 */
export const MAX_SHOWN_CONSTATS = 3;

/**
 * La carte « Hébergé » **vide** (F-72 / SF-72-04). Elle est toujours à l'écran depuis qu'elle porte
 * les deux gestes sans machine : une carte de gestes qui disparaît quand elle est vide met ses
 * gestes hors de portée. Constante partagée — une référence stable, jamais un objet neuf à chaque
 * cycle de détection.
 */
const EMPTY_HOSTED: RunnerHostOverview = {
  id: null,
  name: 'Hébergé',
  virtual: true,
  connected: false,
  activeProjects: 0,
  createdAt: '',
  projects: [],
};

/**
 * Écran **Postes** (F-49 / SF-49-02) : le seul endroit d'où l'on voit **toutes ses machines** —
 * connectées ou non, depuis quand, sous quel système, quel interpréteur, quels droits, quels projets
 * vivent dessous et ce qui tourne. Le terminal d'un projet est à **un clic**.
 *
 * <p>F-48 a réuni les projets sous un poste, mais les informations restaient éparpillées : la
 * présence dans le dialogue d'appairage d'un projet, l'interpréteur dans son détail, l'activité dans
 * le journal de chacun. Pour savoir si sa machine du bureau était encore connectée, il fallait ouvrir
 * un projet qui vit dessus.</p>
 *
 * <p><b>Une vue d'état, pas des terminaux vivants</b> (arbitrage n° 3 du cadrage du 2026-09-10) :
 * cet écran n'ouvre <b>aucun</b> canal SSE ou WebSocket. Il rejoue une lecture toutes les quinze
 * secondes, et <b>rien du tout</b> quand l'onglet est masqué — une vue que personne ne regarde n'a
 * aucune raison d'appeler la gateway.</p>
 *
 * <p><b>Presque en lecture seule</b> : renommer une machine ou révoquer un jeton restent dans le
 * dialogue de mise en service — une vue d'ensemble qui porterait tous ces gestes sur chaque carte
 * deviendrait un champ de mines. Trois exceptions, et trois seulement : l'<b>état de mission</b>
 * (F-60 / SF-60-02), qui est la question même de cet écran ; <b>supprimer le poste</b> (F-69 /
 * SF-69-02), parce que les postes ne sont listés <b>nulle part ailleurs</b> — inventer un écran de
 * réglages pour un seul bouton serait disproportionné ; et <b>couper la liaison</b> (F-82 /
 * SF-82-02), parce que son bouton ne vivait que dans l'en-tête d'un terminal et qu'<b>un poste
 * connecté sans aucun projet n'a pas de terminal</b>. Les deux dernières sont sous menu de
 * dépassement, derrière un dialogue, et jamais en accès direct sur la carte.</p>
 *
 * <p>L'isolation est garantie côté gateway : l'appel ne porte aucun identifiant, la vue part du
 * JWT.</p>
 */
@Component({
  selector: 'app-postes',
  imports: [
    NgTemplateOutlet,
    RouterLink,
    ClientBoardComponent,
    HostPagesComponent,
    HostCommandsComponent,
    HostTeamsUiaComponent,
    PresentationsPanelComponent,
    GeneratedDocumentsPanelComponent,
    VideoGalleryComponent,
    ForgeMapComponent,
    ForgeRailComponent,
    ForgeProjectTileComponent,
    ForgeCostAlertComponent,
    ForgeMemoryNoticeComponent,
    WeeklyBudgetComponent,
    HostBadgeComponent,
    LiveBadgeComponent,
    MissionBadgeComponent,
    SpacePitchComponent,
    HostMailAddressComponent,
    RunnerUpdateNoticeComponent,
    TerminalPreviewComponent,
    MatButtonModule,
    MatCardModule,
    MatDividerModule,
    MatFormFieldModule,
    MatIconModule,
    MatInputModule,
    MatMenuModule,
    MatProgressSpinnerModule,
    MatTooltipModule,
  ],
  templateUrl: './postes.component.html',
  styleUrl: './postes.component.scss',
})
export class PostesComponent implements OnInit {
  private readonly atelier = inject(AtelierService);
  private readonly governance = inject(GovernanceService);
  private readonly billing = inject(PosteBillingService);
  private readonly terminalActions = inject(TerminalActionsService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  /** Le client courant (F-199 / SF-199-01) : `/forge` sans référence l'ouvre ; `/forge/<ref>` le fixe. */
  private readonly currentClient = inject(CurrentClientService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly snackBar = inject(MatSnackBar);
  private readonly dialog = inject(MatDialog);
  /**
   * État des postes partagé par tout l'écran (F-97 / SF-97-02) : cette vue l'alimente à chaque
   * lecture, et le lit — si bien qu'un refus reçu dans un terminal la fait suivre sans rien relire.
   */
  private readonly presence = inject(HostPresenceService);
  /** Où l'on en est du budget de la semaine (F-133 / SF-133-15) — une lecture pour tous les écrans. */
  private readonly weeklyBudget = inject(WeeklyBudgetService);
  private readonly vigie = inject(VigieService);

  /** Les trois états proposés au choix, dans l'ordre : du plus vivant au plus rangé. */
  readonly missionStatuses = MISSION_STATUSES;

  /**
   * L'attribut `accept` du sélecteur d'archive, **dérivé** de `ARCHIVE_EXTENSIONS` (F-85 /
   * SF-85-01). L'import d'archive n'a pas de liste blanche en configuration serveur — une archive
   * est validée en la décompressant — sa source unique vit donc dans `shared/file-selectors.ts`,
   * et ce gabarit la lit au lieu de répéter `.zip`.
   */
  readonly archiveAccept = ARCHIVE_ACCEPT;

  /**
   * Où conduire quand l'accès est refusé (F-85 / SF-85-04) : la Facturation, **à l'endroit exact**
   * de la section « Vous avez un code d'accès ? ». Lus depuis la source unique, jamais recopiés.
   */
  readonly billingRoute = FORGE_ACCESS_BILLING_ROUTE;

  readonly accessCodeFragment = FORGE_ACCESS_CODE_FRAGMENT;

  readonly hosts = signal<RunnerHostOverview[]>([]);
  /** Premier chargement : c'est le seul moment où l'écran a le droit d'être vide. */
  readonly loading = signal(true);
  readonly error = signal<PostesError>('none');
  /** Heure de la dernière lecture réussie — ce qui permet de juger si la vue vieillit. */
  readonly lastUpdatedAt = signal<Date | null>(null);

  /**
   * Les **machines**, à l'exclusion du poste « Hébergé » — qui n'en est pas une (F-71) et qui a
   * désormais sa propre place, en bas de l'écran (F-72 / SF-72-04).
   */
  readonly realHosts = computed(() => this.hosts().filter((host) => !this.isHosted(host)));

  /**
   * Le poste **« Hébergé »** tel que la gateway le rend, ou une carte **vide** quand elle n'en rend
   * aucun (F-72 / SF-72-04, arbitrage A2).
   *
   * <p>SF-71-01 le masquait quand il ne portait rien, parce qu'il ne portait **que** des projets.
   * Il porte maintenant les deux seules portes d'entrée sans machine — dépôt GitHub, archive — et
   * une carte de gestes qui disparaît quand elle est vide met ses gestes hors de portée. La
   * gateway, elle, n'est pas touchée : c'est l'écran qui complète.</p>
   */
  readonly hostedHost = computed<RunnerHostOverview>(() =>
    this.hosts().find((host) => this.isHosted(host)) ?? EMPTY_HOSTED);

  readonly isEmpty = computed(() => !this.loading() && this.error() === 'none'
    && this.realHosts().length === 0);

  /**
   * **Ce qui reste au premier plan** (F-60 / SF-60-02) : les missions en cours et en attente. Un
   * poste clôturé n'est pas perdu, il descend dans le repli — « se ranger sans disparaître ».
   */
  readonly openHosts = computed(() =>
    this.realHosts().filter((host) => !isMissionClosed(host.missionStatus)));

  /**
   * **Terminaux vivants**, tous postes confondus (F-70 / SF-70-01). Affiché en tête d'écran avec ce
   * qu'il engage : quatre flux vivants, ce sont quatre tours facturés en parallèle.
   */
  readonly liveTerminalCount = computed(() =>
    this.hosts().reduce((total, host) => total + (host.liveTerminals ?? 0), 0));

  /** Plafond tranché par le PO. Écrit à côté du compte pour que la limite soit prévisible. */
  readonly liveTerminalLimit = 4;

  /** Les missions clôturées, rangées : hors de la vue principale, à un clic de la consultation. */
  readonly closedHosts = computed(() =>
    this.realHosts().filter((host) => isMissionClosed(host.missionStatus)));

  /**
   * Repli des clôturées : **refermé** à l'ouverture de l'écran. Sa raison d'être est de retirer
   * les missions closes du champ de vision ; l'ouvrir d'office annulerait le rangement.
   */
  readonly closedOpen = signal(false);

  /** Poste dont l'état est en train de partir à la gateway — le temps d'un aller-retour. */
  readonly savingHostId = signal<string | null>(null);

  /** Poste dont la suppression est en cours : la carte se verrouille le temps de l'aller-retour. */
  readonly deletingHostId = signal<string | null>(null);

  /**
   * Poste dont le coupe-circuit est en cours (F-82 / SF-82-02). Même verrou que la suppression, et
   * pour la même raison : un second clic pendant l'aller-retour partirait deux fois.
   */
  readonly killingHostId = signal<string | null>(null);

  // -------------------------- les dossiers non encore ouverts (F-72 / SF-72-03)

  /**
   * **Ce que la machine contient et que vous n'avez pas encore ouvert**, par poste.
   *
   * <p>Demande du PO : voir les dossiers de la racine <b>sans que rien ne soit créé</b>. Créer
   * automatiquement un projet par dossier noierait la vue — un <code>~/dev</code> de consultant en
   * contient vingt ou trente, dont deux servent — et ne rien montrer oblige à chercher.</p>
   *
   * <p>La clef est l'identifiant du poste ; l'absence d'entrée signifie « pas encore lu », ce qui
   * n'est pas la même chose qu'une liste vide.</p>
   */
  private readonly rootFolders = signal<Record<string, HostFolder[]>>({});

  /** Postes dont la racine a été tronquée : on le **dit** plutôt que de laisser croire. */
  private readonly rootTruncated = signal<Record<string, boolean>>({});

  /** Postes déjà interrogés dans cette page — la lecture n'est **pas** rejouée par le sondage. */
  private readonly foldersRead = new Set<string>();

  /**
   * **Ce que la machine sait** — le relevé de la carte de chaque poste (F-92 / SF-92-03).
   *
   * <p>La carte, ce sont les fichiers posés à la <b>racine</b> du poste, à côté des dossiers de
   * projets. Les montrer ici est ce qui les fait <b>exister</b> : un fichier qu'on ne voit jamais
   * n'est pas un savoir, c'est un fichier.</p>
   *
   * <p>La clef est l'identifiant du poste ; l'absence d'entrée signifie « pas encore lu », ce qui
   * n'est <b>pas</b> la même chose qu'une carte vide.</p>
   */
  private readonly maps = signal<Record<string, GovernanceMap>>({});
  /**
   * La mesure d'apprentissage par poste (F-140 / SF-140-01) : appels d'outils par tour, sur deux
   * fenêtres. Lue avec la carte, au même rythme et sous la même garde — c'est une lecture en base,
   * elle ne touche pas la machine.
   */
  private readonly learnings = signal<Record<string, HostLearning>>({});

  /** Postes dont la carte a déjà été lue dans cette page — le sondage ne la relit jamais. */
  private readonly mapsRead = new Set<string>();

  /**
   * **Les sujets de la Vigie liés à chaque projet** (F-106 / SF-106-06), par identifiant de projet. Lus une
   * fois par client activé dans la Vigie, et sur « Rafraîchir » — un lien ne bouge pas au sondage.
   */
  private readonly projectSubjects = signal<Record<string, RadarSubjectRef[]>>({});

  /** Clients dont les sujets liés ont déjà été lus dans cette page. */
  private readonly projectSubjectsRead = new Set<string>();

  /**
   * **L'intégrité de chaque poste** (F-95 / SF-95-03) — ce qui empêche la gouvernance de
   * fonctionner, et ce qui la fait vieillir mal.
   *
   * <p>Elle vit ici, à côté de la carte, parce qu'un **avertissement n'a pas d'autre lecteur** : un
   * verdict de fin de tour ne connaît que « passer » ou « bloquer », et un avertissement ne bloque
   * jamais. Sans cet écran, la moitié informative de la feature serait écrite et jamais lue.</p>
   *
   * <p>Comme la carte : lue **une fois par page**, hors du sondage de 15 s, et jamais pour un poste
   * non connecté.</p>
   */
  private readonly integrites = signal<Record<string, GovernanceIntegrite>>({});

  /** Postes dont l'intégrité a déjà été lue dans cette page. */
  private readonly integritesRead = new Set<string>();

  /** Création en cours depuis la carte « Hébergé » — dépôt GitHub ou archive (F-72 / SF-72-04). */
  readonly creating = signal(false);

  /**
   * Poste dont le **terminal** est en cours d'ouverture (F-74 / SF-74-02) : le bouton se verrouille
   * le temps de l'aller-retour. Deux clics rapides ne créeraient pas deux terminaux — l'endpoint est
   * idempotent — mais ils lanceraient deux navigations, et la seconde annulerait la première.
   */
  readonly openingTerminalHostId = signal<string | null>(null);

  /**
   * **Le compte a-t-il le droit Teams ?** (F-89 / SF-89-03)
   *
   * <p>Lu **une fois** au chargement de l'écran, et c'est de lui seul que dépend l'existence du
   * geste « Terminal Teams » sur une carte. Sans le droit, il n'y a <b>pas de bouton</b> — ni grisé,
   * ni menant à un refus : <i>le terminal existe, ou il n'existe pas</i>.</p>
   *
   * <p><b>Fail-closed</b> : si la lecture échoue, le bouton n'apparaît pas. Un bouton qui mène à un
   * 403 n'est pas une porte, c'est un piège.</p>
   */
  readonly teamsEntitled = signal(false);

  /** Client en cours d'activation dans la Vigie (F-106 / SF-106-03). */
  readonly activatingVigieHostId = signal<string | null>(null);

  /**
   * Des postes existent, mais **toutes** leurs missions sont clôturées. La vue principale est vide
   * et le dit ; le repli, lui, reste présent et ouvrable — rien n'a disparu.
   */
  readonly allClosed = computed(() => !this.loading() && this.error() === 'none'
    && this.realHosts().length > 0 && this.openHosts().length === 0);

  private timer: ReturnType<typeof setInterval> | null = null;

  // ------------------------------------------ la colonne et le poste ouvert (F-98 / SF-98-01)

  /**
   * La référence du poste demandé par l'URL — `/forge/:hostRef` —, ou `null` sur `/forge`.
   *
   * <p>Une seule route sert les deux chemins (`forgeMatcher`) : le composant n'est pas recréé quand on
   * change de poste, il suit ce paramètre.</p>
   */
  private readonly routeHostRef = toSignal(
    this.route.paramMap.pipe(map((params) => params.get('hostRef'))),
    { initialValue: null },
  );

  /** Le filtre de la colonne : noms de postes ET de projets. Non retenu — il ne survit pas à la page. */
  readonly filter = signal('');

  /** Tous les postes de la colonne : les machines, puis « Hébergé » (toujours présent, F-72 A2). */
  private readonly fleetHosts = computed(() => [...this.realHosts(), this.hostedHost()]);

  /** Les groupes de la colonne, rangés par ce qu'ils demandent (D4) et filtrés. */
  readonly groups = computed(() =>
    groupHosts(this.fleetHosts(), (host) => this.online(host), this.filter()));

  /**
   * La référence du poste **ouvert** : celle de l'URL si elle désigne un poste connu, sinon le poste
   * par défaut — un lien vers un poste supprimé ne produit jamais d'erreur.
   */
  readonly selectedRef = computed(() => {
    const wanted = this.routeHostRef();
    const hosts = this.fleetHosts();
    if (wanted && hosts.some((host) => hostRef(host) === wanted)) {
      return wanted;
    }
    // F-199 / SF-199-01 : sans référence, la Forge rouvre le client courant — celui du terminal qu'on
    // vient de quitter —, pas le poste par défaut. Un client courant inconnu de la flotte est ignoré.
    const current = this.currentClient.ref();
    if (current && hosts.some((host) => hostRef(host) === current)) {
      return current;
    }
    return defaultHostRef(hosts, (host) => this.online(host));
  });

  /** `/forge/<ref>` d'un poste connu : ce client devient le client courant (F-199 / SF-199-01). */
  private readonly currentClientSync = effect(() => {
    const wanted = this.routeHostRef();
    const known = !!wanted && this.fleetHosts().some((host) => hostRef(host) === wanted);
    untracked(() => {
      if (known) {
        this.currentClient.set(wanted);
      }
    });
  });

  /**
   * Vrai quand l'URL désigne un poste (`/forge/<id>`) : sur téléphone, c'est le détail qui s'affiche,
   * avec son retour ; sur `/forge`, c'est la liste (F-98 / SF-98-05). Même URL, deux tailles.
   */
  readonly detailOpen = computed(() => this.routeHostRef() !== null);

  /** Le poste ouvert à droite — un seul, quel que soit le nombre de clients. */
  readonly selectedHost = computed<RunnerHostOverview>(() =>
    this.fleetHosts().find((host) => hostRef(host) === this.selectedRef()) ?? this.hostedHost());

  /** Postes réels **non clôturés** : c'est la flotte dont le bandeau parle. */
  readonly onlineHostCount = computed(() =>
    this.openHosts().filter((host) => this.online(host)).length);

  /**
   * **Autorisations qui attendent**, tous postes et terminaux confondus (D4) : visibles sans clic,
   * dans le bandeau, quel que soit le poste ouvert.
   */
  readonly awaitingTotal = computed(() =>
    this.fleetHosts().reduce((total, host) => total + awaitingCount(host), 0));

  /** Le poste dont le repli des clôturées a déjà été ouvert d'office — une fois, pas à chaque lecture. */
  private closedRevealedFor: string | null = null;

  // ------------------------------------------------ les onglets du poste (F-98 / SF-98-02)

  /** L'onglet demandé par `?onglet=` — lu dans l'URL pour qu'un lien ou un retour arrière y ramène. */
  private readonly routeTab = toSignal(
    this.route.queryParamMap.pipe(map((params) => params.get('onglet'))),
    { initialValue: null },
  );

  /** L'onglet ouvert : celui de l'URL s'il existe pour ce poste, sinon Projets. */
  readonly activeTab = computed<ForgeTab>(() => effectiveTab(this.routeTab(), this.selectedHost()));

  /**
   * **Paquets à mettre à jour, par poste** (F-96), lus sur `GET /api/governance/hosts`. C'est ce qui
   * fait dire « à appliquer » à l'onglet Gouvernance **sans l'ouvrir**. Lu une fois par page et sur
   * « Rafraîchir » — jamais au sondage : un paquet ne se republie pas toutes les quinze secondes.
   */
  private readonly outdatedByHost = signal<Record<string, number>>({});

  /** Chantiers ouverts par poste (F-220), tels que le tableau les a lus — le badge de l'onglet Chantiers. */
  private readonly chantierCounts = signal<Record<string, number>>({});

  /** Le badge de l'onglet Chantiers : connu une fois le tableau lu, sinon rien. */
  chantierCount(host: RunnerHostOverview): number | null {
    return host.id === null ? null : this.chantierCounts()[host.id] ?? null;
  }

  /** Le tableau du client a été lu : on retient son nombre de chantiers ouverts. */
  onChantierCount(hostId: string, count: number): void {
    this.chantierCounts.update((counts) => ({ ...counts, [hostId]: count }));
  }

  // ---------------------------------------------- suivi de revenu (F-124 / SF-124-01)

  /** Le **TJM par poste** (F-124 / SF-124-01), en centimes d'euro HT, indexé par identifiant de poste. */
  readonly rates = signal<Record<string, number>>({});

  /** Le **mois de départ** du cumul (F-124 / SF-124-01), format {@code YYYY-MM} ; défaut serveur `2025-09`. */
  readonly startMonth = signal<string>('2025-09');

  /** Le poste dont le TJM est en cours d'enregistrement (désactive son bouton). */
  readonly savingTjmHostId = signal<string | null>(null);

  /** Vrai pendant l'enregistrement du mois de départ. */
  readonly savingStartMonth = signal(false);

  /** **Le cumul de revenu par poste** (F-124 / SF-124-02), indexé par identifiant de poste. */
  readonly revenueByHost = signal<Record<string, RailRevenue>>({});

  /** **Les attentes ouvertes par poste** (F-175 / SF-175-06), indexées par identifiant de poste. */
  readonly attentesByHost = signal<Record<string, TerminalActionCount>>({});

  /** **Le revenu total tous clients** (F-124 / SF-124-02), en centimes, et sa part supposée. */
  readonly revenueTotalCents = signal(0);
  readonly revenueSupposedCents = signal(0);

  /** L'activité du poste ouvert : ses projets, du plus récent au plus ancien, ceux sans trace à la fin. */
  readonly selectedActivity = computed<HostProjectSummary[]>(() =>
    [...this.selectedHost().projects]
      .filter((project) => !!project.lastActivityAt || project.active)
      .sort((a, b) => (b.lastActivityAt ?? '').localeCompare(a.lastActivityAt ?? '')));

  ngOnInit(): void {
    this.redirectLegacyFragment();
    this.load(true);
    this.loadTeamsAccess();
    this.loadGovernanceHosts();
    this.loadBilling();
    this.loadAttentes();
    // F-133 / SF-133-15 : une seule lecture du budget de la semaine, partagée avec le terminal.
    // Silencieuse : sans droit de lecture, rien ne s'affiche et rien ne casse.
    this.weeklyBudget.load();
    this.startPolling();
    document.addEventListener('visibilitychange', this.onVisibilityChange);
    // Les libellés datés avancent à la seconde, sans appel (F-97 / SF-97-02).
    const releaseClock = this.presence.watchClock();
    this.destroyRef.onDestroy(() => {
      releaseClock();
      this.stopPolling();
      document.removeEventListener('visibilitychange', this.onVisibilityChange);
    });
  }

  /**
   * **L'ancien ancrage `#poste-<id>` redirige vers `/forge/<id>`** (F-98 / SF-98-01).
   *
   * <p>Le fil d'Ariane de F-68 ramenait à la carte d'un client par ce fragment, dans une page qui les
   * portait toutes. Il existe maintenant une adresse par poste ; les liens collés, les onglets restés
   * ouverts et les notifications qui portent encore le fragment <b>ne cassent pas</b> — ils mènent au
   * poste, et l'entrée d'historique est remplacée pour que « retour » ne ramène pas au fragment.</p>
   *
   * <p>Un fragment qui ne désigne aucun poste connu mène à `/forge/<id>`, où la sélection par défaut
   * s'applique : un fil d'Ariane ne produit jamais d'erreur.</p>
   */
  private redirectLegacyFragment(): void {
    const fragment = this.route.snapshot?.fragment;
    if (!fragment || !fragment.startsWith('poste-')) {
      return;
    }
    const id = fragment.slice('poste-'.length).trim();
    if (id.length === 0) {
      return;
    }
    void this.router.navigate(['/forge', id], { replaceUrl: true });
  }

  /** Ouvre un poste de la colonne : son adresse, et les paramètres de requête en place (`?onglet=`). */
  selectHost(row: ForgeRow): void {
    void this.router.navigate(['/forge', row.ref], { queryParamsHandling: 'preserve' });
  }

  /**
   * Ouvre d'office le repli des clôturées quand le poste ouvert en fait partie — sinon sa ligne
   * serait introuvable dans la colonne. Une seule fois par poste : l'utilisateur peut le refermer.
   */
  private revealClosedSelection(): void {
    const host = this.selectedHost();
    const ref = hostRef(host);
    if (ref !== HOSTED_REF && isMissionClosed(host.missionStatus) && this.closedRevealedFor !== ref) {
      this.closedRevealedFor = ref;
      this.closedOpen.set(true);
    }
  }

  /** Relecture demandée par l'utilisateur (bouton « Rafraîchir » ou « Réessayer »). */
  refresh(): void {
    // Une relecture DEMANDÉE relit aussi les racines (F-72 / SF-72-03) et les cartes (F-92 /
    // SF-92-03) : c'est le geste par lequel on dit « j'ai lancé le runner » ou « j'ai écrit dans la
    // carte ». Le sondage automatique, lui, ne les relit jamais.
    this.foldersRead.clear();
    this.mapsRead.clear();
    this.projectSubjectsRead.clear();
    this.integritesRead.clear();
    this.loadGovernanceHosts();
    this.loadBilling();
    this.loadAttentes();
    this.load(this.hosts().length === 0);
  }

  // ------------------------------------------------ onglets (F-98 / SF-98-02)

  /** Les onglets de ce poste : quatre pour une machine, Projets seul pour « Hébergé ». */
  tabsFor(host: RunnerHostOverview): readonly ForgeTab[] {
    return tabsFor(host);
  }

  tabLabel(tab: ForgeTab): string {
    return FORGE_TAB_LABELS[tab];
  }

  /** Les noms des projets du poste par identifiant : une page dit de quel projet elle vient (F-109 / SF-109-04). */
  projectNamesOf(host: RunnerHostOverview): Record<string, string> {
    return Object.fromEntries(host.projects.map((project) => [project.id, project.name]));
  }

  /**
   * Ouvre un onglet : il entre dans l'URL (`?onglet=`), et dans l'historique — un retour arrière
   * ramène à l'onglet d'avant. L'onglet d'ouverture du poste (Chantiers pour une machine depuis F-220,
   * Projets pour « Hébergé ») n'encombre pas l'adresse.
   */
  selectTab(tab: ForgeTab): void {
    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams: { onglet: tab === defaultTab(this.selectedHost()) ? null : tab },
      queryParamsHandling: 'merge',
    });
  }

  /** Le résumé de l'onglet Carte, sans l'ouvrir : « 12 faits », « hors ligne », ou rien. */
  mapTabSummary(host: RunnerHostOverview): string | null {
    return mapTabSummary(this.hostMap(host), this.online(host));
  }

  /** Le résumé de l'onglet Gouvernance, sans l'ouvrir : « à appliquer », « à corriger », ou rien. */
  governanceTabSummary(host: RunnerHostOverview): GovernanceTabSummary | null {
    const hostId = host.id;
    if (hostId === null) {
      return null;
    }
    return governanceTabSummary(this.outdatedOn(host), this.integrites()[hostId] ?? null);
  }

  /** Nombre de paquets actifs sur ce poste dont une version plus récente existe (F-96). */
  outdatedOn(host: RunnerHostOverview): number {
    return host.id === null ? 0 : this.outdatedByHost()[host.id] ?? 0;
  }

  /**
   * Lit, une fois, le nombre de mises à jour qui attendent sur chaque poste (F-96). **Échec
   * silencieux** : sans ce compte, l'onglet ne dit rien — il ne ment pas, et un rouge ici enverrait
   * chercher au mauvais endroit.
   */
  private loadGovernanceHosts(): void {
    this.governance.getHosts().subscribe({
      next: (hosts) => {
        const byHost: Record<string, number> = {};
        for (const summary of hosts ?? []) {
          if (summary.id) {
            byHost[summary.id] = summary.outdated ?? 0;
          }
        }
        this.outdatedByHost.set(byHost);
      },
      error: () => this.outdatedByHost.set({}),
    });
  }

  /**
   * **Le TJM par poste et le mois de départ** (F-124 / SF-124-01). Un enrichissement : un échec de
   * lecture n'efface pas la vue ni ne bloque la Forge — le TJM ne s'affiche simplement pas.
   */
  private loadBilling(): void {
    this.billing.rates().subscribe({
      next: (rates) => {
        const byHost: Record<string, number> = {};
        for (const rate of rates ?? []) {
          byHost[rate.hostId] = rate.dailyRateCents;
        }
        this.rates.set(byHost);
      },
      error: () => { /* le TJM est un enrichissement : son absence ne casse pas la Forge */ },
    });
    this.billing.settings().subscribe({
      next: (settings) => this.startMonth.set(settings.startMonth),
      error: () => { /* défaut applicatif conservé */ },
    });
    this.loadRevenue();
  }

  /**
   * **Les attentes par poste** (F-175 / SF-175-06) pour le rail. Enrichissement : un échec n'efface rien
   * et ne bloque pas la Forge.
   */
  private loadAttentes(): void {
    this.terminalActions.summary().subscribe({
      next: (summary) => {
        const byHost: Record<string, TerminalActionCount> = {};
        for (const count of summary?.hosts ?? []) {
          byHost[count.id] = count;
        }
        this.attentesByHost.set(byHost);
      },
      error: () => { /* les attentes sont un enrichissement : leur absence ne casse pas la Forge */ },
    });
  }

  /** **Le cumul par poste et le total** (F-124 / SF-124-02). Enrichissement : un échec n'efface rien. */
  private loadRevenue(): void {
    this.billing.revenue().subscribe({
      next: (summary) => {
        const byHost: Record<string, RailRevenue> = {};
        for (const poste of summary.postes ?? []) {
          byHost[poste.hostId] = {
            cumulCents: poste.cumulCents,
            supposedCents: poste.supposedCents,
          };
        }
        this.revenueByHost.set(byHost);
        this.revenueTotalCents.set(summary.totalCents);
        this.revenueSupposedCents.set(summary.totalSupposedCents);
      },
      error: () => { /* le cumul est un enrichissement : son absence ne casse pas la Forge */ },
    });
  }

  /** Le revenu total tous clients, « 42 500 € », pour le bandeau de la Forge (F-124 / SF-124-02). */
  revenueTotalLabel(): string {
    return eurosLabel(this.revenueTotalCents());
  }

  /**
   * Ouvre le dialogue **CRA** (F-124 / SF-124-03) : l'utilisateur déclare ses jours en langage
   * naturel. À la fermeture, si un CRA a été écrit, on relit le cumul.
   */
  openCra(): void {
    this.dialog.open(CraDialogComponent, { width: CraDialogComponent.DIALOG_WIDTH })
      .afterClosed()
      .subscribe((changed) => {
        if (changed) {
          this.loadRevenue();
        }
      });
  }

  /** « dont 12 000 € supposés », ou `null` quand rien n'est estimé. */
  revenueSupposedLabel(): string | null {
    const supposed = this.revenueSupposedCents();
    return supposed > 0 ? `dont ${eurosLabel(supposed)} supposés` : null;
  }

  /** Le TJM du poste ouvert en euros, pour préremplir le champ (vide s'il n'y en a pas). */
  tjmEurosOf(host: RunnerHostOverview): string {
    const id = host.id;
    if (!id) {
      return '';
    }
    const cents = this.rates()[id];
    return cents == null ? '' : String(cents / 100);
  }

  /** Enregistre le TJM (€ HT/jour) du poste ouvert. Le montant saisi est en euros, converti en centimes. */
  saveTjm(host: RunnerHostOverview, raw: string): void {
    const id = host.id;
    if (!id) {
      return;
    }
    const euros = Number((raw ?? '').replace(',', '.').trim());
    if (!Number.isFinite(euros) || euros < 0) {
      this.snackBar.open('Le TJM doit être un montant positif.', 'Fermer', { duration: 4000 });
      return;
    }
    const cents = Math.round(euros * 100);
    this.savingTjmHostId.set(id);
    this.billing.setRate(id, cents).subscribe({
      next: (rate) => {
        this.rates.update((map) => ({ ...map, [id]: rate.dailyRateCents }));
        this.savingTjmHostId.set(null);
        this.snackBar.open('TJM enregistré.', 'Fermer', { duration: 4000 });
        this.loadRevenue(); // le cumul dépend du TJM (F-124 / SF-124-02)
      },
      error: (err: unknown) => {
        this.savingTjmHostId.set(null);
        this.snackBar.open(httpErrorMessage(err, 'Enregistrement du TJM impossible.'),
          'Fermer', { duration: 4000 });
      },
    });
  }

  /** Enregistre le mois de départ du cumul (réglage global de l'utilisateur). */
  saveStartMonth(raw: string): void {
    const month = (raw ?? '').trim();
    if (!/^\d{4}-(0[1-9]|1[0-2])$/.test(month)) {
      this.snackBar.open('Le mois de départ doit être au format AAAA-MM.', 'Fermer', { duration: 4000 });
      return;
    }
    this.savingStartMonth.set(true);
    this.billing.setStartMonth(month).subscribe({
      next: (settings) => {
        this.startMonth.set(settings.startMonth);
        this.savingStartMonth.set(false);
        this.snackBar.open('Mois de départ enregistré.', 'Fermer', { duration: 4000 });
        this.loadRevenue(); // le cumul dépend du mois de départ (F-124 / SF-124-02)
      },
      error: (err: unknown) => {
        this.savingStartMonth.set(false);
        this.snackBar.open(httpErrorMessage(err, 'Enregistrement du mois de départ impossible.'),
          'Fermer', { duration: 4000 });
      },
    });
  }

  /** L'état écrit dans la pastille de l'en-tête : « En ligne », « Hors ligne », « Jamais connecté ». */
  presenceState(host: RunnerHostOverview): string {
    // F-111 / SF-111-04 : pendant la bascule d'une mise à jour, le runner n'est pas « hors ligne ».
    const updating = updatingPresence(host, this.online(host));
    if (updating) {
      return updating;
    }
    const [state] = this.hostStateLabel(host).split(' · ');
    return state.charAt(0).toUpperCase() + state.slice(1);
  }

  /** « vu il y a 12 s », à côté de la pastille — ou `null` pour un poste qui n'a jamais battu. */
  presenceSeen(host: RunnerHostOverview): string | null {
    return this.hostStateLabel(host).split(' · ')[1] ?? null;
  }

  /**
   * **Connecte un poste** (F-72 / SF-72-02) — le premier des deux gestes, et le seul geste de
   * création qui reste à la racine de la Forge.
   *
   * <p>Il part de la <b>machine</b> : on nomme le client, on vérifie le réseau, on appaire, on
   * lance le runner qui déclare sa racine. <b>Aucun projet n'est créé</b>, et c'est normal — ils
   * viendront de la carte de ce poste, autant qu'on veut, sans jamais réappairer.</p>
   *
   * <p>C'est l'inversion que F-72 apporte : le parcours d'avant partait du <b>projet</b>, puis
   * ramassait un poste en chemin dans la fenêtre d'appairage, et redemandait le même nom — d'où
   * deux entités nommées comme le client, et un utilisateur perdu.</p>
   */
  connectHost(): void {
    this.dialog
      .open(RunnerPairingDialogComponent, {
        // Aucune donnée de projet : c'est l'absence qui met le dialogue en mode POSTE. Un drapeau
        // pourrait contredire les données, l'absence non.
        data: {} satisfies RunnerPairingDialogData,
        width: RunnerPairingDialogComponent.DIALOG_WIDTH,
        maxWidth: '95vw',
        autoFocus: false,
      })
      .afterClosed()
      .subscribe(() => {
        // Le poste existe peut-être maintenant, connecté ou non : la vue doit le montrer. On relit
        // sans vider l'écran — un poste de plus n'est pas une raison de faire clignoter le reste.
        this.load(false);
      });
  }

  /**
   * **Réappairer un poste existant** (F-194 / SF-194-02) : un nouveau code pour CE poste, quand son
   * jeton a expiré ou que la machine a changé. Le dialogue s'ouvre en mode poste sur l'identifiant
   * fourni — aucun poste n'est créé. Avant, il fallait créer un faux client pour obtenir un code.
   */
  reconnectHost(host: RunnerHostOverview): void {
    if (host.id === null) {
      return;
    }
    this.dialog
      .open(RunnerPairingDialogComponent, {
        data: { hostId: host.id, hostName: host.name } satisfies RunnerPairingDialogData,
        width: RunnerPairingDialogComponent.DIALOG_WIDTH,
        maxWidth: '95vw',
        autoFocus: false,
      })
      .afterClosed()
      .subscribe(() => this.load(false));
  }

  /**
   * **Poste virtuel « Hébergé »** (F-71 / SF-71-03) : les projets sans machine — dépôt GitHub,
   * archive importée — que l'accueil, organisé par postes, n'avait nulle part où ranger.
   *
   * <p><b>Ce n'est pas un poste</b> : sa carte ne porte ni appairage, ni état de connexion, ni
   * mission, ni suppression. Il vient de la gateway telle quelle et n'apparaît que s'il porte
   * quelque chose — l'écran ne le fabrique pas.</p>
   */
  isHosted(host: RunnerHostOverview): boolean {
    return host.virtual === true;
  }

  /**
   * Clef de suivi d'une carte. L'identifiant d'un poste réel ; une constante pour le poste virtuel,
   * qui n'en a pas — il n'existe aucune ligne en base pour lui.
   */
  hostKey(host: RunnerHostOverview): string {
    return host.id ?? 'heberge';
  }

  /**
   * Ton d'identité d'un poste (F-49 / SF-49-03) : **dérivé de son nom**, jamais rangé nulle part.
   * C'est ce qui rattache visuellement chaque projet à sa machine — le filet de la carte et celui
   * de chaque projet dessous sortent d'ici. Le nom reste écrit à côté : la couleur ne porte jamais
   * seule l'information.
   */
  tone(host: RunnerHostOverview): HostTone | null {
    // Le §9 réserve ses dix tons à l'identification d'une MACHINE. Le poste « Hébergé » n'en est
    // pas une : il garde le gris neutre du §5, et l'absence de couleur n'est pas un registre de
    // plus. Renvoyer un ton ici lui donnerait une identité de machine qu'il n'a pas.
    return this.isHosted(host) ? null : hostTone(host.name);
  }

  /** Ouvre le terminal du projet — le « à un clic » que la vue promet. */
  openTerminal(project: HostProjectSummary): void {
    this.router.navigate(['/atelier', project.id]);
  }

  // -------------------------------------------- terminal du poste (F-74 / SF-74-02)

  /**
   * **Ouvre le terminal du poste** — un terminal comme les autres, rattaché à la machine.
   *
   * <p>Ce qu'il débloque : le premier jour d'une mission, la racine est <b>vide</b> — pas de projet,
   * donc pas de terminal, donc aucun moyen de cloner un dépôt depuis le produit. Et au-delà, `git`,
   * un VPN, `terraform`, l'installation d'un outil n'appartiennent à aucun projet.</p>
   *
   * <p>L'appel est <b>idempotent</b> : la gateway retrouve le terminal ou le crée, et rend le même
   * `200` dans les deux cas. L'écran n'a donc rien à distinguer — il demande, il ouvre.</p>
   *
   * <p>La navigation n'a lieu <b>qu'au succès</b> : partir vers un terminal qu'on n'a pas obtenu
   * afficherait une page d'erreur à la place d'un message, et perdrait la carte au passage.</p>
   */
  openHostTerminal(host: RunnerHostOverview): void {
    const hostId = host.id;
    if (hostId === null || this.openingTerminalHostId() !== null) {
      // Le poste « Hébergé » n'est pas une machine (F-71) : un terminal de poste n'y voudrait rien
      // dire. Le gabarit n'offre pas ce geste ; la garde le rend vrai du CODE aussi.
      return;
    }
    this.openingTerminalHostId.set(hostId);
    this.atelier.openHostTerminal(hostId).subscribe({
      next: (terminal) => {
        this.openingTerminalHostId.set(null);
        this.router.navigate(['/atelier', terminal.id]);
      },
      error: (err: unknown) => {
        this.openingTerminalHostId.set(null);
        // Un refus d'ACCÈS n'est pas une panne : le dire « n'a pas pu être ouvert » enverrait
        // réessayer un geste qui échouera toujours (F-85 / SF-85-04).
        this.notifyFailure(err, "Le terminal de ce poste n'a pas pu être ouvert. Rien n'a été créé.");
        // L'écran était peut-être en retard — un poste supprimé dans un autre onglet. On relit
        // plutôt que de laisser la carte mentir.
        this.load(false);
      },
    });
  }

  // -------------------------------------------- terminal Teams (F-89 / SF-89-03)

  /**
   * Lit le **droit Teams** du compte, une fois, au chargement de l'écran.
   *
   * <p>Il n'est pas relu au sondage : un droit ne change pas pendant qu'on regarde ses postes, et le
   * relire chaque minute ajouterait un appel à un écran qui en fait déjà beaucoup.</p>
   *
   * <p><b>Fail-closed</b> : une lecture qui échoue laisse le droit fermé, donc aucun bouton. Rien
   * n'est dit à l'utilisateur — il ne demandait rien, et annoncer l'absence d'une option qu'il n'a
   * pas souscrite serait de la réclame là où il travaille.</p>
   */
  private loadTeamsAccess(): void {
    this.atelier.teamsAccess().subscribe({
      next: (access) => this.teamsEntitled.set(access.entitled === true),
      error: () => this.teamsEntitled.set(false),
    });
  }

  /** Vrai si la carte de ce poste doit porter le geste « Terminal Teams ». */
  showTeamsTerminal(host: RunnerHostOverview): boolean {
    // Le poste « Hébergé » (F-71) n'est pas une machine : aucun navigateur n'y est observable, donc
    // rien à lire. Et sans le droit, le terminal n'existe pas pour ce compte.
    return !host.virtual && host.id !== null && this.teamsEntitled();
  }

  /** Vrai si ce client est activé dans la Vigie (F-106) — où vit désormais le terminal Teams. */
  inVigie(host: RunnerHostOverview): boolean {
    return (host.spaces ?? []).includes('VIGIE');
  }

  /**
   * **Active ce client dans la Vigie** (F-106 / SF-106-03), puis y ouvre ses conversations. Aucun
   * appairage : c'est la même machine. Le terminal Teams, qui s'ouvrait d'ici, vit là-bas.
   */
  activateInVigie(host: RunnerHostOverview): void {
    const hostId = host.id;
    if (hostId === null || this.activatingVigieHostId() !== null) {
      return;
    }
    this.activatingVigieHostId.set(hostId);
    this.vigie.activate(hostId, 'VIGIE').subscribe({
      next: () => {
        this.activatingVigieHostId.set(null);
        void this.router.navigate(['/vigie', hostId], { queryParams: { onglet: 'conversations' } });
      },
      error: (err: unknown) => {
        this.activatingVigieHostId.set(null);
        this.snackBar.open(
          httpErrorMessage(err, "Le client n'a pas pu être activé dans la Vigie. Rien n'a changé."),
          'Fermer', { duration: 6000, panelClass: 'snack-error' });
      },
    });
  }

  // -------------------------------------------- ajouter un projet (F-72 / SF-72-03)

  /**
   * **Ajoute un projet** sous ce poste — le second des deux gestes.
   *
   * <p>Le poste est déjà appairé : il n'y a <b>rien à réinstaller</b>. L'explorateur liste les
   * dossiers de la machine, on clique, et le projet existe — <b>sans qu'aucun nom soit demandé</b>.
   * Autant de fois qu'on veut, <b>sans jamais réappairer</b>.</p>
   */
  addProject(host: RunnerHostOverview): void {
    const hostId = host.id;
    if (hostId === null) {
      // Le poste « Hébergé » n'a pas de machine à parcourir (F-71). Le gabarit n'offre pas ce
      // geste ; la garde est là pour que ce soit vrai du CODE et pas seulement du gabarit.
      return;
    }
    const data: AddProjectDialogData = { hostId, hostName: host.name };
    this.dialog
      .open(AddProjectDialogComponent, {
        data,
        width: AddProjectDialogComponent.DIALOG_WIDTH,
        maxWidth: '95vw',
        autoFocus: false,
      })
      .afterClosed()
      .subscribe((changed) => {
        if (changed === true) {
          // Des projets sont apparus : la vue ET la liste des dossiers non ouverts sont en retard.
          this.forgetFolders(hostId);
          this.load(false);
        }
      });
  }

  /**
   * **Combien de dossiers de la racine ce poste n'a pas encore ouverts** — ce que dit la tuile
   * fantôme (F-98 / SF-98-03), ou `null` tant que la racine n'a pas été lue.
   *
   * <p>La tuile remplace la liste (F-72 / SF-72-03) : un <code>~/dev</code> de consultant contient
   * vingt ou trente dossiers, et les lister faisait grandir la page. Le geste d'ouverture reste
   * celui de l'explorateur « Ajouter un projet », à un clic. Ce qui est <b>exclu</b> (<code>
   * .runnerignore</code>, bruit de construction, dossiers cachés) est écarté par le runner et la
   * gateway avant d'arriver : l'écran n'ajoute aucun filtre.</p>
   */
  unopenedCount(host: RunnerHostOverview): number | null {
    const hostId = host.id;
    const folders = hostId === null ? undefined : this.rootFolders()[hostId];
    return folders ? folders.filter((folder) => !folder.used).length : null;
  }

  /** Vrai si la machine a tronqué sa liste : le compte est un minimum, et la tuile le dit (SF-38-21). */
  unopenedTruncated(host: RunnerHostOverview): boolean {
    return host.id !== null && this.rootTruncated()[host.id] === true;
  }

  // ------------------------------------------------ la grille des projets (F-98 / SF-98-03)

  /** Les tris proposés, dans l'ordre du sélecteur. */
  readonly projectSorts = FORGE_PROJECT_SORTS;

  /** Le tri de la grille : « Actifs d'abord » par défaut. Non retenu — il ne survit pas à la page. */
  readonly projectSort = signal<ForgeProjectSort>('actifs');

  /**
   * Vrai quand le filtre de la colonne ne retient le poste ouvert **que par ses projets** : la grille
   * ne montre alors que ceux qui correspondent — c'est eux qu'on cherchait.
   */
  readonly gridFiltered = computed(() => {
    const filter = this.filter();
    return filter.trim().length > 0 && filterMatch(this.selectedHost(), filter) !== 'host';
  });

  /** Les tuiles du poste ouvert, filtrées si besoin, dans l'ordre du tri. */
  readonly gridProjects = computed<HostProjectSummary[]>(() => {
    const projects = this.selectedHost().projects;
    const shown = this.gridFiltered() ? filterProjects(projects, this.filter()) : projects;
    return sortProjects(shown, this.projectSort());
  });

  /**
   * Relit la racine d'un poste **connecté**, une seule fois par page.
   *
   * <p><b>Hors du sondage de 15 s</b> (arbitrage A1 du cadrage) : y attacher une lecture de la
   * machine ferait 240 <code>list_files</code> par heure et par poste pour une liste qui ne bouge
   * presque jamais — et chacun est une ligne d'audit sur la machine du client.</p>
   */
  private loadFolders(hosts: RunnerHostOverview[]): void {
    for (const host of hosts) {
      const hostId = host.id;
      // Le poste « Hébergé » n'a pas de machine ; un poste déconnecté n'a personne pour lister —
      // et la carte n'affiche alors aucune section, plutôt qu'une liste vide qui mentirait.
      if (hostId === null || !this.online(host) || this.foldersRead.has(hostId)) {
        continue;
      }
      this.foldersRead.add(hostId);
      this.atelier.runnerHostFolders(hostId).subscribe({
        next: (response) => {
          this.rootFolders.update((all) => ({ ...all, [hostId]: response.folders ?? [] }));
          this.rootTruncated.update((all) => ({ ...all, [hostId]: response.truncated === true }));
        },
        // SILENCIEUX : cette liste est un confort. Un rouge ici enverrait chercher au mauvais
        // endroit, alors que la carte, elle, est exacte. Le refus explicite existe là où le geste
        // est demandé — dans le dialogue « Ajouter un projet ».
        error: () => this.forgetFolders(hostId),
      });
    }
  }

  /**
   * Le relevé de la carte d'un poste, ou {@code null} tant qu'il n'a pas été lu.
   *
   * <p>Distinguer « pas lu » de « vide » est tout le sujet : une machine éteinte n'a pas une carte
   * vide, elle a une carte qu'on n'a pas pu lire.</p>
   */
  hostMap(host: RunnerHostOverview): GovernanceMap | null {
    const hostId = host.id;
    return hostId === null ? null : this.maps()[hostId] ?? null;
  }

  /**
   * Ce que la carte porte, en une phrase — le seul chiffre qui répond à la question du PO :
   * « à chaque projet qu'on rajoute, la connaissance de l'infra augmente ».
   */
  mapSummary(map: GovernanceMap): string {
    if (map.facts === 0) {
      return `aucun fait encore — ${map.filesPresent} / ${map.filesExpected} fichiers en place`;
    }
    return `${map.facts} fait(s) · ${map.filesPresent} / ${map.filesExpected} fichiers`;
  }

  /**
   * **Ce que la carte a gagné**, ou `null` s'il n'y a rien à constater (F-93 / SF-93-03).
   *
   * <p>Le bloc n'apparaît que lorsqu'un gain existe. Un « +0 depuis le 2 septembre » affiché chaque
   * jour se lirait comme un reproche et deviendrait invisible en trois jours ; le bloc qui ne paraît
   * que lorsqu'il a quelque chose à dire <b>est</b> le constat.</p>
   */
  mapGrowth(map: GovernanceMap): GovernanceMapGrowth | null {
    const growth = map.growth;
    if (!growth) {
      return null;
    }
    return growth.gained > 0 || growth.recent.length > 0 ? growth : null;
  }

  /**
   * La phrase du gain — celle que le PO attend : la connaissance de l'infra a augmenté, et voilà de
   * combien.
   *
   * <p>Le point de départ est une <b>date</b>, pas une durée : « il y a 11 j » ne se retient pas,
   * « le 2 septembre » se retient.</p>
   */
  mapGrowthLabel(map: GovernanceMap, growth: GovernanceMapGrowth): string {
    const since = this.dayLabel(growth.since);
    if (!since) {
      return `cette carte a gagné ${growth.gained} fait(s) depuis la première lecture`;
    }
    return `depuis le ${since}, cette carte est passée de ${growth.sinceFacts} à ${map.facts} fait(s)`;
  }

  /**
   * **La mesure qui décide** (F-140 / SF-140-01) : l'agent cherche-t-il moins qu'avant ?
   *
   * <p>Absente tant qu'aucun tour n'a eu lieu sur la fenêtre longue — un ratio calculé sur rien
   * n'apprendrait rien, et « 0,0 appel par tour » se lirait comme un succès éclatant.</p>
   */
  learningOf(host: RunnerHostOverview): HostLearning | null {
    const id = host.id;
    if (id === null) {
      return null;
    }
    const learning = this.learnings()[id];
    return learning && learning.longCallsPerTurn !== null ? learning : null;
  }

  /** La phrase de la mesure, avec les deux fenêtres côte à côte : c'est l'écart qui informe. */
  learningLabel(learning: HostLearning): string {
    const long = learning.longCallsPerTurn?.toFixed(1).replace('.', ',');
    if (learning.recentCallsPerTurn === null) {
      return `${long} appel(s) d'outil par tour sur 30 jours`;
    }
    const recent = learning.recentCallsPerTurn.toFixed(1).replace('.', ',');
    return `${recent} appel(s) d'outil par tour sur 7 jours, contre ${long} sur 30 jours`;
  }

  /** Vrai quand l'agent cherche moins qu'avant : c'est la promesse de F-136 et F-137, vérifiée. */
  learningImproving(learning: HostLearning): boolean {
    return (
      learning.recentCallsPerTurn !== null &&
      learning.longCallsPerTurn !== null &&
      learning.recentCallsPerTurn < learning.longCallsPerTurn
    );
  }

  /** Les constats montrés par niveau : trois au plus, erreurs et avertissements jamais mêlés. */
  integriteConstats(constats: GovernanceIntegriteConstat[]): GovernanceIntegriteConstat[] {
    return constats.slice(0, MAX_SHOWN_CONSTATS);
  }

  /** Les gains récents montrés : trois au plus — au-delà ce n'est plus un constat, c'est une liste. */
  mapRecentGains(growth: GovernanceMapGrowth): GovernanceMapGain[] {
    return growth.recent.slice(0, MAX_SHOWN_GAINS);
  }

  /** Une ligne de gain : le fichier, ce qu'il a gagné, et quand on l'a constaté. */
  mapGainLabel(gain: GovernanceMapGain): string {
    const when = this.elapsedLabel(gain.gainedAt);
    return when ? `${gain.path} +${gain.gained} · ${when}` : `${gain.path} +${gain.gained}`;
  }

  /**
   * L'intégrité d'un poste, **ou `null` s'il n'y a rien à dire** (F-95 / SF-95-03).
   *
   * <p>Le bloc n'apparaît que lorsqu'il a quelque chose à dire — même règle que le gain (F-93) : un
   * « aucune erreur » affiché en permanence deviendrait invisible en trois jours. Un poste **non
   * inspecté** ne dit rien non plus : ce n'est pas « tout va bien », c'est « on n'a rien lu », et
   * la section dit déjà comment y remédier.</p>
   */
  hostIntegrite(host: RunnerHostOverview): GovernanceIntegrite | null {
    const hostId = host.id;
    if (hostId === null) {
      return null;
    }
    const integrite = this.integrites()[hostId] ?? null;
    if (!integrite || !integrite.inspected) {
      return null;
    }
    return integrite.errors.length > 0 || integrite.warnings.length > 0 ? integrite : null;
  }

  /**
   * Un jour, en toutes lettres — « 2 septembre ».
   *
   * <p>Rend `null` sur une date illisible plutôt qu'un « Invalid Date » : une phrase amputée de sa
   * date reste vraie, une phrase qui affiche « NaN » n'apprend rien et fait douter du reste.</p>
   */
  private dayLabel(instant: string | null | undefined): string | null {
    if (!instant) {
      return null;
    }
    const date = new Date(instant);
    if (Number.isNaN(date.getTime())) {
      return null;
    }
    return date.toLocaleDateString('fr-FR', { day: 'numeric', month: 'long' });
  }

  /** Ce qu'une ligne de fichier dit à droite de son titre. */
  mapFileLabel(file: GovernanceMapFile): string {
    if (!file.readable) {
      return 'non lu';
    }
    if (!file.present) {
      return 'absent';
    }
    return file.facts === 0 ? 'encore vide' : `${file.facts} fait(s)`;
  }

  /**
   * Ouvre un fichier de la carte : ses sections, puis son contenu exact.
   *
   * <p>C'est le geste qui donne son sens à la feature — relire les pièges d'un client <b>sans
   * ouvrir un terminal</b>.</p>
   */
  openMapFile(host: RunnerHostOverview, file: GovernanceMapFile): void {
    const hostId = host.id;
    if (hostId === null) {
      return;
    }
    this.dialog.open<MapFileDialogComponent, MapFileDialogData>(MapFileDialogComponent, {
      width: '720px',
      maxWidth: '95vw',
      data: { hostRef: hostId, hostName: host.name, file },
    });
  }

  /**
   * Lit la carte d'un poste **connecté**, une seule fois par page.
   *
   * <p><b>Hors du sondage de 15 s</b>, exactement comme les dossiers non ouverts (F-72 / SF-72-03)
   * et pour la même raison : six lectures de fichier par poste toutes les quinze secondes, ce sont
   * 1 440 allers-retours par heure sur la machine d'un client — et autant de lignes d'audit — pour
   * un contenu qui bouge quelques fois par jour.</p>
   *
   * <p>Un poste <b>non connecté</b> n'est pas interrogé du tout : la section le dit et propose son
   * geste, plutôt que de faire attendre un délai pour l'apprendre.</p>
   */
  /**
   * Lit, une fois par client activé dans la Vigie, les sujets liés à ses projets (F-106 / SF-106-06).
   * Silencieux : la Vigie absente ou illisible ne dit rien sur la tuile.
   */
  private loadProjectSubjects(hosts: RunnerHostOverview[]): void {
    for (const host of hosts) {
      const hostId = host.id;
      if (hostId === null || host.virtual === true || !this.inVigie(host) || this.projectSubjectsRead.has(hostId)) {
        continue;
      }
      this.projectSubjectsRead.add(hostId);
      this.vigie.projectSubjects(hostId).subscribe((list) => {
        const byProject: Record<string, RadarSubjectRef[]> = {};
        for (const entry of list ?? []) {
          byProject[entry.workspaceId] = entry.subjects;
        }
        this.projectSubjects.update((all) => ({ ...all, ...byProject }));
      });
    }
  }

  /** Les sujets de la Vigie liés à ce projet — aucun si le client n'est pas (ou plus) dans la Vigie. */
  vigieSubjectsOf(host: RunnerHostOverview, project: HostProjectSummary): RadarSubjectRef[] {
    return this.inVigie(host) ? this.projectSubjects()[project.id] ?? [] : [];
  }

  private loadMaps(hosts: RunnerHostOverview[]): void {
    for (const host of hosts) {
      const hostId = host.id;
      if (hostId === null || !this.online(host) || this.mapsRead.has(hostId)) {
        continue;
      }
      this.mapsRead.add(hostId);
      this.loadIntegrite(hostId);
      this.governance.getLearning(hostId).subscribe({
        next: (learning) =>
          this.learnings.update((all) => ({ ...all, [hostId]: learning })),
        // Silencieux : une mesure absente n'empêche rien, et un rouge ici ferait croire à une panne
        // de la carte elle-même.
        error: () => undefined,
      });
      this.governance.getMap(hostId).subscribe({
        next: (map) => this.maps.update((all) => ({ ...all, [hostId]: map })),
        // SILENCIEUX, comme la liste des dossiers : la carte du poste reste exacte, et un rouge ici
        // enverrait chercher au mauvais endroit. Le relevé porte lui-même ses messages quand il
        // arrive ; c'est seulement l'appel qui a échoué qu'on tait.
        error: () => this.forgetMap(hostId),
      });
    }
  }

  /**
   * Lit l'intégrité d'un poste **connecté**, une seule fois par page (F-95 / SF-95-03).
   *
   * <p>Même régime que la carte, et pour la même raison : l'inspection lit la racine et les projets
   * sur la machine d'un client. L'attacher au sondage de 15 s en ferait des centaines
   * d'allers-retours par heure pour un état qui bouge quelques fois par jour.</p>
   *
   * <p>L'échec est <b>silencieux</b> : le bloc ne paraît pas. Un rouge ici enverrait chercher au
   * mauvais endroit — c'est déjà le choix fait pour la carte et pour la liste des dossiers.</p>
   */
  private loadIntegrite(hostId: string): void {
    if (this.integritesRead.has(hostId)) {
      return;
    }
    this.integritesRead.add(hostId);
    this.governance.getIntegrite(hostId).subscribe({
      next: (integrite) =>
        this.integrites.update((all) => ({ ...all, [hostId]: integrite })),
      error: () => this.forgetIntegrite(hostId),
    });
  }

  /** Oublie l'intégrité d'un poste : la prochaine lecture demandée la relira. */
  private forgetIntegrite(hostId: string): void {
    this.integritesRead.delete(hostId);
    this.integrites.update((all) => {
      const next = { ...all };
      delete next[hostId];
      return next;
    });
  }

  /** Oublie le relevé d'un poste : la prochaine lecture demandée le relira. */
  private forgetMap(hostId: string): void {
    this.mapsRead.delete(hostId);
    this.forgetIntegrite(hostId);
    this.maps.update((all) => {
      const next = { ...all };
      delete next[hostId];
      return next;
    });
  }

  /** Oublie ce qu'on savait de la racine d'un poste : la prochaine lecture la relira. */
  private forgetFolders(hostId: string): void {
    this.foldersRead.delete(hostId);
    this.rootFolders.update((all) => {
      const next = { ...all };
      delete next[hostId];
      return next;
    });
  }

  // ------------------------ les sources sans machine (F-72 / SF-72-04) ------------------------

  /**
   * **Ouvre un dépôt GitHub** (F-31 / SF-31-02) — depuis la carte « Hébergé », qui est l'endroit
   * juste : un dépôt n'a pas de machine, il vit chez la gateway.
   *
   * <p>Le geste est celui d'avant, au mot près ; seul son <b>emplacement</b> change. Il était sous
   * « Nouveau projet », à la racine — la porte qui faisait partir du projet au lieu du poste.</p>
   */
  openGitRepo(): void {
    this.dialog
      .open(GitRepoDialogComponent, { width: '520px', autoFocus: false })
      .afterClosed()
      .subscribe((picked: PickedGitRepository | undefined) => {
        if (!picked) {
          return;
        }
        this.creating.set(true);
        this.atelier.createGitWorkspace(picked).subscribe({
          next: (workspace) => {
            this.creating.set(false);
            this.snackBar.open(`Dépôt « ${workspace.name} » ouvert.`, 'Fermer',
              { duration: 4000, panelClass: 'snack-info' });
            this.load(false);
          },
          error: (err: unknown) => {
            this.creating.set(false);
            this.notifyFailure(err, gitErrorMessage(err));
          },
        });
      });
  }

  /**
   * **Importe une archive `.zip`** — l'autre source sans machine.
   *
   * <p>La taille est contrôlée <b>avant</b> l'envoi : l'ingress couperait une archive hors limite
   * par un 413 opaque, et l'utilisateur n'aurait aucun geste à faire.</p>
   */
  onZipPicked(event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    input.value = '';
    if (!file) {
      return;
    }
    if (file.size > MAX_UPLOAD_BYTES) {
      this.snackBar.open(oversizeMessage(file.size), 'Fermer',
        { duration: 6000, panelClass: 'snack-error' });
      return;
    }
    // Le nom EST demandé ici, et c'est cohérent : une archive n'a pas de dossier sur une machine
    // dont on pourrait tirer son nom. Le nom du fichier est proposé, modifiable.
    const data: TextPromptDialogData = {
      title: 'Nommer le projet',
      label: 'Nom du projet',
      confirmLabel: 'Valider',
      initialValue: file.name.replace(/\.zip$/i, ''),
      hint: 'Une étiquette : deux projets peuvent porter le même nom.',
    };
    this.dialog
      .open(TextPromptDialogComponent, { data, width: '420px' })
      .afterClosed()
      .subscribe((name: string | undefined) => {
        if (name && name.trim().length > 0) {
          this.uploadZip(file, name.trim());
        }
      });
  }

  private uploadZip(file: File, name: string): void {
    this.creating.set(true);
    this.atelier.createWorkspace(file, name).subscribe({
      next: () => {
        this.creating.set(false);
        this.snackBar.open('Projet importé.', 'Fermer',
          { duration: 4000, panelClass: 'snack-info' });
        this.load(false);
      },
      error: (err: unknown) => {
        this.creating.set(false);
        this.notifyFailure(err, httpErrorMessage(err,
          "L'import du projet a échoué. Vérifiez qu'il s'agit d'une archive .zip."));
      },
    });
  }

  // -------------------------------------------- état de mission (F-60 / SF-60-02)

  /** Ouvre ou referme le repli des missions clôturées. */
  toggleClosed(): void {
    this.closedOpen.update((open) => !open);
  }

  /** État de mission d'un poste, jamais nul : une valeur absente se lit « En cours ». */
  mission(host: RunnerHostOverview): HostMissionStatus {
    return normalizeMissionStatus(host.missionStatus);
  }

  /** Libellé **écrit** de l'état — c'est lui que la couleur double, et jamais l'inverse. */
  missionLabel(status: string | null | undefined): string {
    return missionLabel(status);
  }

  /** Icône de l'entrée de menu. Décorative : le libellé l'accompagne toujours. */
  missionIcon(status: string | null | undefined): string {
    return missionIcon(status);
  }

  /** Ce que l'entrée de menu explique, pour que le choix ne soit pas une devinette. */
  missionHint(status: string | null | undefined): string {
    return missionHint(status);
  }

  /**
   * Déclare où en est la mission de ce poste.
   *
   * <p><b>Jamais de mise à jour optimiste</b> : clôturer *range* la carte hors de la vue
   * principale. La faire disparaître avant de savoir si l'ordre a abouti la ferait réapparaître à
   * la relecture suivante. L'écran attend donc la réponse — c'est elle qui fait foi.</p>
   *
   * <p>Sur échec, l'état affiché ne bouge pas d'un pixel et un message le dit : la vue reste
   * exacte, même quand la gateway ne répond pas.</p>
   */
  setMission(host: RunnerHostOverview, status: HostMissionStatus): void {
    // Le poste « Hébergé » n'a pas de mission — ni de client, ni de machine. Le gabarit ne propose
    // pas le menu ; cette garde tient même si quelqu'un l'y remet un jour.
    if (host.id === null || this.mission(host) === status || this.savingHostId() !== null) {
      return;
    }
    const hostId = host.id;
    if (isMissionClosed(status) && this.inVigie(host)) {
      // F-99 / SF-99-07 : un client de la Vigie a un Radar — son export, et son effacement, sont proposés.
      this.dialog
        .open<CloseMissionDialogComponent, CloseMissionDialogData, CloseMissionDialogResult>(
          CloseMissionDialogComponent,
          { data: { hostId, hostName: host.name }, width: '560px', maxWidth: '95vw', autoFocus: false })
        .afterClosed()
        .subscribe((result) => {
          if (result?.confirmed === true) {
            this.saveMission(host, status, result.purgeRadar === true);
          }
        });
      return;
    }
    this.saveMission(host, status, false);
  }

  private saveMission(host: RunnerHostOverview, status: HostMissionStatus, purgeRadar: boolean): void {
    if (host.id === null) {
      return;
    }
    const hostId = host.id;
    this.savingHostId.set(hostId);
    this.atelier.setHostMissionStatus(hostId, status).subscribe({
      next: (updated) => {
        this.savingHostId.set(null);
        // C'est la réponse qui décide, pas la valeur demandée.
        const confirmed = normalizeMissionStatus(updated.missionStatus);
        this.hosts.update((hosts) => hosts.map((h) =>
          h.id === host.id ? { ...h, missionStatus: confirmed } : h));
        if (!isMissionClosed(confirmed)) {
          return;
        }
        if (!purgeRadar) {
          // La carte vient de quitter la vue principale : on dit où elle est allée.
          this.snackBar.open(`Mission clôturée. « ${host.name} » est rangé, rien n'est coupé.`,
            'Fermer', { duration: 4000, panelClass: 'snack-info' });
          return;
        }
        // La purge vient APRÈS la clôture confirmée : la gateway exige une mission close (SF-99-05).
        this.vigie.purgeRadar(hostId, 'MISSION_CLOSED').subscribe({
          next: () => this.snackBar.open(`Mission clôturée. « ${host.name} » est rangé, et son Radar est effacé.`,
            'Fermer', { duration: 5000, panelClass: 'snack-info' }),
          error: () => this.snackBar.open("Mission clôturée, mais son Radar n'a pas pu être effacé.",
            'Fermer', { duration: 8000, panelClass: 'snack-error' }),
        });
      },
      error: (err: unknown) => {
        this.savingHostId.set(null);
        this.notifyFailure(err, "L'état de la mission n'a pas pu être enregistré.");
      },
    });
  }

  // -------------------------------------------- suppression d'un poste (F-69 / SF-69-02)

  /**
   * **Supprime un poste** — ou explique pourquoi c'est refusé.
   *
   * <p>Décision du PO : <b>pas de cascade</b>. Tant que des projets vivent sous ce poste, le
   * dialogue est un <b>refus</b> : il dit combien il en reste et où ils sont, et <b>aucun appel ne
   * part</b>. Proposer un bouton qui refusera à coup sûr serait une fausse promesse.</p>
   *
   * <p>L'écran peut malgré tout être en retard — un projet créé dans un autre onglet, la vue relue
   * il y a quinze secondes. C'est pourquoi la gateway refuse elle aussi, en 409 : c'est <b>elle</b>
   * qui fait foi, et son message porte le compte exact. L'écran le reprend tel quel et relit.</p>
   */
  deleteHost(host: RunnerHostOverview): void {
    // Rien à supprimer sur un poste qui n'existe pas en base (F-71) : ses projets se suppriment un
    // par un, comme partout ailleurs.
    if (host.id === null || this.deletingHostId() !== null) {
      return;
    }
    const data: DeleteHostDialogData = {
      hostName: host.name,
      remainingProjects: host.projects.length,
      // F-99 / SF-99-07 : la suppression efface son Radar — l'écran le dit et propose l'export.
      radarHostId: this.inVigie(host) ? host.id : null,
    };
    this.dialog
      .open(DeleteHostDialogComponent, { data, width: '520px' })
      .afterClosed()
      .subscribe((confirmed) => {
        if (confirmed === true) {
          this.performHostDeletion(host);
        }
      });
  }

  private performHostDeletion(host: RunnerHostOverview): void {
    const hostId = host.id;
    if (hostId === null) {
      // Inatteignable depuis l'écran : le poste « Hébergé » n'expose pas ce geste. La garde est là
      // pour que ce soit vrai du CODE et pas seulement du gabarit.
      return;
    }
    this.deletingHostId.set(hostId);
    this.atelier.deleteRunnerHost(hostId).subscribe({
      next: () => {
        this.deletingHostId.set(null);
        // La carte ne quitte l'écran qu'à la réponse : la retirer avant la ferait revenir au
        // rafraîchissement suivant si l'ordre avait échoué.
        this.hosts.update((hosts) => hosts.filter((h) => h.id === null || h.id !== hostId));
        this.snackBar.open(
          `Poste « ${host.name} » supprimé. Rien n'a été effacé sur la machine.`,
          'Fermer',
          { duration: 5000, panelClass: 'snack-info' },
        );
      },
      error: (err: unknown) => {
        this.deletingHostId.set(null);
        this.notifyFailure(err, this.deletionErrorMessage(err));
        // La vue était en retard sur la gateway : on la relit plutôt que de la laisser mentir.
        this.load(false);
      },
    });
  }

  /**
   * Le message d'échec. Sur un **409**, celui du serveur est repris **tel quel** : il porte le
   * nombre exact de projets restants, que l'écran ne connaissait manifestement pas.
   */
  private deletionErrorMessage(err: unknown): string {
    if (err instanceof HttpErrorResponse) {
      if (err.status === 409 && typeof err.error?.message === 'string') {
        return err.error.message;
      }
      if (err.status === 404) {
        return 'Poste introuvable. Il a peut-être déjà été supprimé.';
      }
    }
    return "Le poste n'a pas pu être supprimé. Rien n'a été effacé.";
  }

  // ------------------------------------------------ coupe-circuit (F-82 / SF-82-02)

  /**
   * **Coupe la liaison** avec un poste — le coupe-circuit de SF-38-08, enfin atteignable là où
   * vivent les postes.
   *
   * <p>Son bouton ne vivait que dans l'en-tête d'un terminal. Or <b>un poste connecté sans aucun
   * projet n'a pas de terminal, donc pas de bouton</b> : on voyait la machine branchée sans rien
   * pouvoir en faire. C'est le cas vécu le 2026-09-12.</p>
   *
   * <p>Ce que fait le coupe-circuit est <b>inchangé</b> : cette subfeature le rend atteignable et
   * compréhensible, elle ne le redessine pas. Toute la valeur est donc dans le dialogue, qui dit
   * ce que le libellé ne laissait pas deviner — les projets ramenés au bac à sable, le processus qui
   * continue de tourner sur la machine, et comment l'arrêter <b>là-bas</b>.</p>
   */
  killHost(host: RunnerHostOverview): void {
    // Le poste « Hébergé » n'est pas une machine (F-71) : il n'y a aucune liaison à couper. La garde
    // est ici en plus du gabarit, pour que ce soit vrai du CODE et pas seulement de l'affichage.
    if (host.id === null || this.killingHostId() !== null) {
      return;
    }
    const data: KillHostDialogData = {
      hostName: host.name,
      projects: host.projects ?? [],
    };
    this.dialog
      .open(KillHostDialogComponent, { data, width: '560px', maxWidth: '95vw' })
      .afterClosed()
      .subscribe((confirmed) => {
        if (confirmed === true) {
          this.performHostKill(host);
        }
      });
  }

  private performHostKill(host: RunnerHostOverview): void {
    const hostId = host.id;
    if (hostId === null) {
      return;
    }
    this.killingHostId.set(hostId);
    this.atelier.killHost(hostId).subscribe({
      next: (result) => {
        this.killingHostId.set(null);
        this.snackBar.open(killHostSuccessMessage(host.name, result), 'Fermer',
          { duration: 6000, panelClass: 'snack-info' });
        // C'est la gateway qui fait foi sur ce qu'elle a coupé et ramené : on relit plutôt que de
        // reconstruire l'état de la carte à partir d'une supposition.
        this.load(false);
      },
      error: (err: unknown) => {
        this.killingHostId.set(null);
        this.notifyFailure(err, this.killErrorMessage(err));
        this.load(false);
      },
    });
  }

  private killErrorMessage(err: unknown): string {
    if (err instanceof HttpErrorResponse) {
      if (err.status === 404) {
        return 'Poste introuvable. Il a peut-être déjà été supprimé.';
      }
    }
    return "La liaison n'a pas pu être coupée. Rien n'a changé.";
  }

  /**
   * **Dit l'échec — et distingue le refus d'accès de la panne** (F-85 / SF-85-04).
   *
   * <p>Un {@code 403} de la garde et une gateway injoignable se disaient pareil, et l'un des deux
   * mentait. Le refus d'accès rend désormais les <b>deux sorties</b> — souscrire, ou saisir le code
   * d'accès reçu — et <b>y conduit</b> ; tout le reste garde son message, qui est le bon.</p>
   */
  private notifyFailure(err: unknown, message: string): void {
    if (isForgeAccessDenied(err)) {
      openForgeAccessSnackBar(this.snackBar, this.router);
      return;
    }
    this.snackBar.open(message, 'Fermer', { duration: 6000, panelClass: 'snack-error' });
  }

  // ---------------------------------------------------------------- libellés

  /**
   * Durée écoulée depuis un instant, en relatif. Calculée **à l'écran** : une durée calculée au
   * serveur vieillit dans le navigateur et redevient fausse entre deux rafraîchissements.
   */
  elapsedLabel(instant: string | null | undefined): string | null {
    if (!instant) {
      return null;
    }
    const elapsed = Math.floor((Date.now() - new Date(instant).getTime()) / 1000);
    if (!Number.isFinite(elapsed) || elapsed < 0) {
      return null;
    }
    if (elapsed < 60) {
      return `il y a ${elapsed} s`;
    }
    if (elapsed < 3600) {
      return `il y a ${Math.floor(elapsed / 60)} min`;
    }
    if (elapsed < 86_400) {
      return `il y a ${Math.floor(elapsed / 3600)} h`;
    }
    return `il y a ${Math.floor(elapsed / 86_400)} j`;
  }

  /**
   * <b>En ligne ou non</b>, selon l'état partagé de l'écran (F-97 / SF-97-02) : le dernier relevé, ou
   * un refus plus récent reçu n'importe où — terminal, aperçu, tuile. À défaut, la donnée lue ici.
   */
  online(host: RunnerHostOverview): boolean {
    return this.presence.isOnline(host.id, host.connected);
  }

  /**
   * État de la machine, <b>daté</b> plutôt qu'affirmé (F-97 / SF-97-02) : « en ligne · vu il y a
   * 12 s », « hors ligne · vu il y a 18 min », « jamais connecté ». La date avance à la seconde.
   */
  hostStateLabel(host: RunnerHostOverview): string {
    return this.presence.label(host.id, host.connected, host.lastSeenAt);
  }

  /** Ce qui tourne sur cette machine, ou `null` quand il n'y a rien à dire. */
  activityLabel(host: RunnerHostOverview): string | null {
    if (host.activeProjects > 0) {
      return host.activeProjects === 1 ? '1 projet actif'
        : `${host.activeProjects} projets actifs`;
    }
    const last = this.elapsedLabel(host.lastActivityAt);
    return last ? `Dernière activité ${last}` : null;
  }

  /** Ce que le projet a fait en dernier — le nom de l'outil, jamais sa cible. */
  projectActivityLabel(project: HostProjectSummary): string | null {
    const last = this.elapsedLabel(project.lastActivityAt);
    if (!last) {
      return null;
    }
    return project.lastTool ? `${project.lastTool} · ${last}` : last;
  }

  /** L'infobulle du bouton « Rafraîchir » : ce qu'il fait, et de quand date la vue. */
  refreshTooltip(): string {
    const updated = this.lastUpdatedLabel();
    return updated ? `Relire l'état des postes — mis à jour à ${updated}` : "Relire l'état des postes";
  }

  /** Heure de la dernière lecture réussie, en clair. */
  lastUpdatedLabel(): string | null {
    const at = this.lastUpdatedAt();
    if (!at) {
      return null;
    }
    const pad = (value: number) => String(value).padStart(2, '0');
    return `${pad(at.getHours())}:${pad(at.getMinutes())}`;
  }

  // ---------------------------------------------------------------- interne

  /**
   * Lit la vue.
   *
   * @param blocking vrai au premier chargement : c'est le seul cas où l'on a le droit de vider
   *        l'écran. Un échec pendant un rafraîchissement **conserve** la vue précédente — une vue
   *        d'état qui clignote à chaque hoquet réseau est pire que la même vue légèrement en retard.
   */
  private load(blocking: boolean): void {
    if (blocking) {
      this.loading.set(true);
    }
    this.atelier.runnerHostsOverview().subscribe({
      next: (hosts) => {
        // Ce que l'écran savait AVANT ce relevé : qui était hors ligne (F-98 / SF-98-05). Lu sur
        // l'état partagé, pour qu'un refus reçu dans un terminal compte comme n'importe quelle panne.
        const offlineBefore = new Set(this.realHosts()
          .filter((host) => host.id !== null && !this.online(host))
          .map((host) => host.id as string));
        // L'état partagé d'abord (F-97 / SF-97-02) : c'est lui que lisent la pastille et les lectures
        // qui suivent. Un refus plus récent que ce relevé y reste en vigueur.
        for (const host of hosts) {
          this.presence.record(host.id, host.connected, host.lastSeenAt);
        }
        this.forgetMapsBackOnline(hosts, offlineBefore);
        this.hosts.set(hosts.map((host) => ({ ...host, projects: host.projects ?? [] })));
        // La racine de chaque poste connecté, lue UNE fois (F-72 / SF-72-03, arbitrage A1) : le
        // sondage de 15 s ne la rejoue pas — lire la machine du client 240 fois par heure pour une
        // liste qui ne bouge presque jamais n'a aucun sens.
        this.loadFolders(hosts);
        // La carte de chaque poste connecté, lue UNE fois (F-92 / SF-92-03) : même règle, même
        // motif. Six lectures de fichier toutes les 15 s sur la machine d'un client n'ont aucun
        // sens pour un contenu qui bouge quelques fois par jour.
        this.loadMaps(hosts);
        this.loadProjectSubjects(hosts);
        this.error.set('none');
        this.loading.set(false);
        this.lastUpdatedAt.set(new Date());
        this.revealClosedSelection();
      },
      error: (err: unknown) => {
        this.loading.set(false);
        if (err instanceof HttpErrorResponse && err.status === 403) {
          // L'accès Atelier est refusé : la vue n'existera pas, quelle que soit la relecture.
          this.error.set('forbidden');
          this.hosts.set([]);
          this.stopPolling();
          return;
        }
        if (blocking) {
          this.error.set('network');
        }
      },
    });
  }

  /**
   * **La carte d'un poste revenu en ligne est relue, une fois** (F-98 / SF-98-05).
   *
   * <p>La règle A1 (F-72 / SF-72-03) tient : le sondage ne relit jamais la carte. Mais « la carte sera
   * lue à la prochaine connexion » est une promesse, et c'est ce passage hors ligne → en ligne qui la
   * tient — sans rien à cliquer, et sans aucun sondage de la machine en plus. Oublier la carte suffit :
   * la lecture qui suit la relit, et l'intégrité avec elle.</p>
   */
  private forgetMapsBackOnline(hosts: RunnerHostOverview[], offlineBefore: Set<string>): void {
    for (const host of hosts) {
      if (host.id !== null && offlineBefore.has(host.id) && this.online(host)) {
        this.forgetMap(host.id);
      }
    }
  }

  private startPolling(): void {
    this.stopPolling();
    if (this.error() === 'forbidden') {
      // Un refus d'accès ne se répare pas en relisant : on n'arme pas le sondage.
      return;
    }
    this.timer = setInterval(() => this.load(false), POSTES_REFRESH_MS);
  }

  private stopPolling(): void {
    if (this.timer !== null) {
      clearInterval(this.timer);
      this.timer = null;
    }
  }

  /**
   * Onglet masqué : on cesse d'appeler. Retour au premier plan : on relit tout de suite, parce que
   * ce que l'écran montre a pu vieillir de plusieurs minutes.
   */
  private readonly onVisibilityChange = (): void => {
    if (document.visibilityState === 'hidden') {
      this.stopPolling();
      return;
    }
    if (this.error() !== 'forbidden') {
      this.load(false);
      this.startPolling();
    }
  };
}
