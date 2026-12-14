import { HttpErrorResponse, HttpEvent, HttpEventType, provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ApplicationRef } from '@angular/core';
import { ComponentFixture, TestBed, discardPeriodicTasks, fakeAsync, flush, tick } from '@angular/core/testing';
import { provideNoopAnimations } from '@angular/platform-browser/animations';
import { ActivatedRoute, ParamMap, Router, convertToParamMap, provideRouter } from '@angular/router';
import {
  KillHostDialogComponent,
  KillHostDialogData,
} from '../shared/kill-host-dialog/kill-host-dialog.component';
import { MatDialog, MatDialogRef } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { BehaviorSubject, Subject, of, throwError } from 'rxjs';
import { SubjectSwitcherData, SubjectSwitcherDialogComponent } from './switcher/subject-switcher-dialog.component';

import { MAX_UPLOAD_BYTES } from '../shared/http-error.util';

import { TabAlertService } from '../core/services/tab-alert.service';
import { NotificationSoundService } from '../core/services/notification-sound.service';
import { CurrentClientService } from '../core/services/current-client.service';
import { AutonomyService } from '../core/services/autonomy.service';
import { JourneyService } from '../core/services/journey.service';
import { OpenChantier, SubjectJourney } from '../core/models/journey.models';
import { AtelierComponent, delayLabel, toThreadItem } from './atelier.component';
import { AtelierThreadItem } from './atelier.types';
import { QuickAction } from '../core/services/quick-actions.service';
import { AtelierService } from '../core/services/atelier.service';
import { TeamsUiaCollectResult, TeamsUiaService } from '../core/services/teams-uia.service';
import { ApiKeyService } from '../core/services/api-key.service';
import { LiveTerminalService } from '../core/services/live-terminal.service';
import { HostPresenceService } from '../core/services/host-presence.service';
import { ApiKeyStatus } from '../core/models/api-key.models';
import {
  AtelierMessage,
  AtelierStreamHandlers,
  DepositResponse,
  FileContent,
  RunnerHostOverview,
  WorkspaceDetail,
  WorkspaceSummary,
} from '../core/models/atelier.models';

describe('AtelierComponent', () => {
  let fixture: ComponentFixture<AtelierComponent>;
  let component: AtelierComponent;
  let service: jasmine.SpyObj<AtelierService>;
  let apiKeyService: jasmine.SpyObj<ApiKeyService>;
  let snackBar: jasmine.SpyObj<MatSnackBar>;
  let dialog: jasmine.SpyObj<MatDialog>;

  const hostedStatus: ApiKeyStatus = {
    present: false,
    maskedKey: null,
    last4: null,
    provider: null,
    mode: 'HOSTED',
    validatedAt: null,
    createdAt: null,
  };
  const byokStatus: ApiKeyStatus = {
    present: true,
    maskedKey: 'sk-…a1b2',
    last4: 'a1b2',
    provider: 'anthropic',
    mode: 'BYOK',
    validatedAt: '2026-07-11T00:00:00Z',
    createdAt: '2026-07-11T00:00:00Z',
  };

  const summary: WorkspaceSummary = {
    id: 'w1',
    name: 'projet',
    createdAt: '2026-07-11T00:00:00Z',
    source: 'ARCHIVE',
    gitRepo: null,
  };
  const detail: WorkspaceDetail = {
    id: 'w1',
    name: 'projet',
    fileCount: 1,
    files: ['src/main.ts'],
    createdAt: '2026-07-11T00:00:00Z',
    source: 'ARCHIVE',
    gitRepoUrl: null,
    gitRepo: null,
    gitBranch: null,
    truncated: false,
  };

  /** Projet adossé à un dépôt (F-31 / SF-31-02). */
  const gitDetail: WorkspaceDetail = {
    id: 'w2',
    name: 'hello',
    fileCount: 0,
    files: [],
    createdAt: '2026-08-25T00:00:00Z',
    source: 'GIT',
    gitRepoUrl: 'https://github.com/octocat/hello',
    gitRepo: 'octocat/hello',
    gitBranch: 'main',
    truncated: false,
  };

  function setup(): void {
    // Guide d'accueil (F-53) : sa mémoire vit dans `localStorage`, partagé par toute la suite. On
    // repart d'un guide neuf à chaque test, sinon l'avancement de l'un déciderait de l'écran d'un
    // autre.
    localStorage.removeItem('cg_atelier_guide');
    service = jasmine.createSpyObj<AtelierService>('AtelierService', [
      'createWorkspace',
      'createGitWorkspace',
      'createLocalWorkspace',
      'pushBranch',
      'createPullRequest',
      'listWorkspaces',
      'getWorkspace',
      'getFile',
      'writeFile',
      'importLibrary',
      'chat',
      'streamChat',
      'attachTurn',
      'followTurnInWindows',
      'getTurnState',
      'streamAgent',
      'resetAgentSession',
      'renameWorkspace',
      'deleteWorkspace',
      'interruptAgentSession',
      'interruptChat',
      'setAskBeforeBash',
      'confirmToolUse',
      'confirmChatToolUse',
      'steerChat',
      'getHistory',
      'getLanes',
      'getResume',
      'restartThread',
      'setExecutionTarget',
      'deposit',
      'getRunnerStatus',
      'getEngine',
      'createHostPairingCode',
      'downloadRunnerJar',
      'teamsAccess',
    ]);
    apiKeyService = jasmine.createSpyObj<ApiKeyService>('ApiKeyService', ['getStatus']);
    snackBar = jasmine.createSpyObj<MatSnackBar>('MatSnackBar', ['open']);
    dialog = jasmine.createSpyObj<MatDialog>('MatDialog', ['open']);

    // Valeurs par défaut : la liste est chargée à l'init.
    service.listWorkspaces.and.returnValue(of([summary]));
    // Aucun runner par défaut : le sondage d'état ne doit jamais faire tomber un test d'écran.
    service.getRunnerStatus.and.returnValue(of({ connected: false, lastSeenAt: null }));
    service.getWorkspace.and.returnValue(of(detail));
    service.getHistory.and.returnValue(of([]));
    // F-226 / SF-226-03 : les fils actifs sont relus à chaque fin de tour — aucun par défaut.
    service.getLanes.and.returnValue(of({ lanes: [] }));
    // F-84 / SF-84-02 : par défaut, aucun tour n'est en cours — se rebrancher ne trouve rien et
    // rend simplement de quoi se détacher.
    service.attachTurn.and.returnValue(new AbortController());
    service.getTurnState.and.returnValue(
      of({ live: false, turnId: null, cursor: 0, startedAt: null, pending: null }),
    );
    // Projet d'archive en bac à sable : la gateway rend donc le moteur hébergé (SF-39-07).
    service.getEngine.and.returnValue(of({
      engine: 'HOSTED_SANDBOX' as const, runnerConnected: false, runnerLastSeenAt: null,
      recommendRunner: false, recommendReason: null,
    }));
    // SF-39-04 : par défaut, la reprise du fil ne demande rien.
    service.getResume.and.returnValue(
      of({ turns: 0, lastMessageAt: null, threadStartedAt: null, prompt: 'NONE' as const }),
    );
    apiKeyService.getStatus.and.returnValue(of(hostedStatus));

    TestBed.configureTestingModule({
      imports: [AtelierComponent],
      providers: [
        provideNoopAnimations(),
        // F-70 / SF-70-01 : l'écran prend une place au registre des terminaux vivants.
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AtelierService, useValue: service },
        { provide: ApiKeyService, useValue: apiKeyService },
        { provide: MatSnackBar, useValue: snackBar },
        { provide: MatDialog, useValue: dialog },
      ],
    });

    fixture = TestBed.createComponent(AtelierComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  // F-245 / SF-245-01 — le fil Jarvis : en tête, son icône, sans « Supprimer le projet » ; créé s'il manque.
  describe('fil Jarvis (F-245 / SF-245-01)', () => {
    const thread: WorkspaceSummary = {
      id: 'jt', name: 'Jarvis', createdAt: '2026-11-03T00:00:00Z', source: 'ARCHIVE', gitRepo: null,
      jarvisThread: true,
    };

    it('est affiché en tête, avec son icône, sans menu de suppression', () => {
      setup();
      component.workspaces.set([thread, summary]);
      fixture.detectChanges();
      const items = Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('.workspace-list a'));
      expect(items.length).toBe(2);
      expect(items[0].textContent).toContain('Jarvis');
      expect(items[0].textContent).toContain('record_voice_over');
      expect(items[0].querySelector('.workspace-menu-trigger')).toBeNull();
      expect(items[1].querySelector('.workspace-menu-trigger')).not.toBeNull();
    });

    it('absent de la liste : le demande au serveur puis relit la liste', () => {
      setup();
      const http = TestBed.inject(HttpTestingController);
      service.listWorkspaces.calls.reset();
      service.listWorkspaces.and.returnValue(of([thread, summary]));
      http.expectOne('/api/jarvis/thread').flush({ id: 'jt', name: 'Jarvis' });
      expect(service.listWorkspaces).toHaveBeenCalledTimes(1);
      expect(component.workspaces()[0].id).toBe('jt');
    });

    it('déjà affiché quand le serveur répond : la liste n’est pas relue', () => {
      setup();
      component.workspaces.set([thread, summary]);
      service.listWorkspaces.calls.reset();
      TestBed.inject(HttpTestingController).expectOne('/api/jarvis/thread').flush({ id: 'jt', name: 'Jarvis' });
      expect(service.listWorkspaces).not.toHaveBeenCalled();
    });
  });

  // F-185 / SF-185-05 — l'onglet dit ce qui attend : un plan soumis n'est pas « une réponse prête ».
  it('coupe tout débordement horizontal sur desktop : la page ne devient jamais défilable (F-207 / SF-207-06)', () => {
    // Karma tourne à 1440 px (≥ 820) : le garde-fou s'applique. `clip`, pas `hidden` — pas de conteneur défilable.
    setup();
    fixture.detectChanges();
    expect(getComputedStyle(fixture.nativeElement as HTMLElement).overflowX).toBe('clip');
  });

  // F-222 / SF-222-03 — un message ne part qu'une fois.
  describe('un message ne part qu’une fois (F-222 / SF-222-03)', () => {
    afterEach(() => jasmine.clock().uninstall());

    it('le même texte renvoyé dans les 3 s est ignoré ; au-delà, il repart', () => {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      jasmine.clock().install();
      jasmine.clock().mockDate(new Date('2026-10-31T10:00:00Z'));
      // Le tour reste en cours : un 2e envoi deviendrait une PRÉCISION — c'est là que naissaient les doublons.
      service.streamChat.and.returnValue(new Promise<void>(() => undefined));
      service.steerChat.and.returnValue(of({ steerId: 's1' }) as never);
      const sends = () => service.streamChat.calls.count() + service.steerChat.calls.count();
      component.draft.set('relance le déploiement');
      component.send();
      component.draft.set('relance le déploiement');
      component.send();
      expect(sends()).toBe(1);
      component.draft.set('autre chose');
      component.send();
      expect(sends()).toBe(2);
      jasmine.clock().tick(3100);
      component.draft.set('autre chose');
      component.send();
      expect(sends()).toBe(3);
    });

    it('SF-222-04 : un envoi refusé par le plafond de terminaux peut repartir aussitôt', () => {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.and.returnValue(new Promise<void>(() => undefined));
      const live = TestBed.inject(LiveTerminalService);
      const limit = spyOn(live, 'limitReached').and.returnValue(true);
      component.draft.set('relance le déploiement');
      component.send();
      expect(service.streamChat).not.toHaveBeenCalled();
      limit.and.returnValue(false);
      component.draft.set('relance le déploiement');
      component.send();
      expect(service.streamChat).toHaveBeenCalledTimes(1);
    });
  });

  describe('« ↪ Suite » : c’est l’utilisateur qui dit la suite (F-282 / SF-282-04)', () => {
    it('éteint par défaut : le nouveau tour part SANS indicateur', () => {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.and.returnValue(new Promise<void>(() => undefined));

      expect(component.continuation()).toBeFalse();
      component.draft.set('quelle heure à Montréal ?');
      component.send();

      expect(service.streamChat).toHaveBeenCalledTimes(1);
      expect(service.streamChat.calls.mostRecent().args[11]).toBeFalse();
      expect(component.messages().at(-1)?.continuation).toBeUndefined();
    });

    it('allumé : le tour part avec l’indicateur, la bulle dit « suite », puis le bouton se rééteint', () => {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.and.returnValue(new Promise<void>(() => undefined));

      component.continuation.set(true);
      component.draft.set('il vient de répondre ceci');
      component.send();

      expect(service.streamChat.calls.mostRecent().args[11]).toBeTrue();
      expect(component.messages().at(-1)?.continuation).toBeTrue();
      expect(component.continuation()).toBeFalse();
    });

    it('pendant un tour : la précision marquée part avec l’indicateur sur /steer, puis le bouton se rééteint', () => {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.and.returnValue(new Promise<void>(() => undefined));
      service.steerChat.and.returnValue(of({ steerId: 's1' }) as never);
      component.draft.set('analyse ce fil');
      component.send();

      component.continuation.set(true);
      component.draft.set('entre temps il a écrit ça');
      component.send();

      expect(service.steerChat).toHaveBeenCalledTimes(1);
      expect(service.steerChat.calls.mostRecent().args[3]).toBeTrue();
      expect(component.messages().at(-1)?.continuation).toBeTrue();
      expect(component.continuation()).toBeFalse();

      component.draft.set('et une question à part');
      component.send();
      expect(service.steerChat.calls.mostRecent().args[3]).toBeFalse();
    });
  });

  describe('alerte d\'onglet en fin de tour (F-185 / SF-185-05)', () => {
    function finish(planSubmitted: boolean): { plan: jasmine.Spy; done: jasmine.Spy } {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      const tabAlert = TestBed.inject(TabAlertService);
      const plan = spyOn(tabAlert, 'signalPlanAwaiting');
      const done = spyOn(tabAlert, 'signalTurnDone');
      service.streamChat.and.callFake((_id, _message, handlers) => {
        handlers.onDone({ reply: 'Voilà.', actions: [], messageId: 'm1', planSubmitted });
        return Promise.resolve();
      });
      component.draft.set('fais-le');
      component.send();
      return { plan, done };
    }

    it('plan soumis → « Plan à approuver »', () => {
      const { plan, done } = finish(true);
      expect(plan).toHaveBeenCalled();
      expect(done).not.toHaveBeenCalled();
    });

    it('tour ordinaire → « Réponse prête »', () => {
      const { plan, done } = finish(false);
      expect(done).toHaveBeenCalled();
      expect(plan).not.toHaveBeenCalled();
    });
  });

  // F-217 / SF-217-03 — le carillon branché sur le terminal.
  describe('le carillon du terminal (F-217 / SF-217-03)', () => {
    let sound: NotificationSoundService;

    function finishWith(planSubmitted: boolean): void {
      setup();
      sound = TestBed.inject(NotificationSoundService);
      spyOn(sound, 'play');
      spyOn(sound, 'info');
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.and.callFake((_id, _message, handlers) => {
        handlers.onDone({ reply: 'Voilà.', actions: [], messageId: 'm1', planSubmitted });
        return Promise.resolve();
      });
      component.draft.set('fais-le');
      component.send();
    }

    function attached(): AtelierStreamHandlers {
      setup();
      sound = TestBed.inject(NotificationSoundService);
      spyOn(sound, 'actionRequired');
      spyOn(sound, 'settle');
      let handlers: AtelierStreamHandlers | undefined;
      service.attachTurn.and.callFake((_id, _cursor, given) => {
        handlers = given;
        return new AbortController();
      });
      component.selectWorkspace(summary);
      fixture.detectChanges();
      handlers!.onAttached?.({ turnId: 't1', cursor: 0, startedAt: Date.now() });
      return handlers!;
    }

    it('fin de tour ordinaire → son « information » ; plan soumis → son « action »', () => {
      finishWith(false);
      expect(sound.info).toHaveBeenCalled();
      expect(sound.play).not.toHaveBeenCalledWith('action');
    });

    it('plan soumis → son « action »', () => {
      finishWith(true);
      expect(sound.play).toHaveBeenCalledWith('action');
      expect(sound.info).not.toHaveBeenCalled();
    });

    it('une demande d\'accord sonne une fois (son rejeu d\'état ne re-sonne pas) et se tait à son retrait', () => {
      const handlers = attached();
      handlers.onConfirmRequest?.({ toolUseId: 'call-9', tool: 'bash', detail: 'npm test', timeoutMs: 120_000 });
      handlers.onConfirmRequest?.({ toolUseId: 'call-9', tool: 'bash', detail: 'npm test', timeoutMs: 20_000 });
      expect(sound.actionRequired).toHaveBeenCalledOnceWith('confirm:call-9');
      handlers.onConfirmResolved?.({ toolUseId: 'call-9', decision: 'allow' } as never);
      expect(sound.settle).toHaveBeenCalledWith('confirm:call-9');
    });

    it('une question en attente sonne, et se tait quand elle est tranchée', () => {
      const handlers = attached();
      handlers.onQuestionRequest?.({ callId: 'q-1', questions: [], timeoutMs: 60_000 });
      expect(sound.actionRequired).toHaveBeenCalledOnceWith('question:q-1');
      handlers.onQuestionResolved?.({ callId: 'q-1', status: 'answered' } as never);
      expect(sound.settle).toHaveBeenCalledWith('question:q-1');
    });
  });

  // F-179 / SF-179-02 — le « go » ouvre le sujet, la phrase déposée, jamais envoyée.
  describe('passation vers un sujet (F-179 / SF-179-02)', () => {
    const subject: WorkspaceSummary = {
      id: 's1', name: 'data-platform', createdAt: '2026-10-06T00:00:00Z', source: 'LOCAL', gitRepo: null,
    } as WorkspaceSummary;
    const handoff = { workspaceId: 's1', name: 'data-platform', phrase: 'Reprends data-platform : lis le plan.' };

    // La passation ne s'ouvre que si l'onglet est regardé : on le pose explicitement, la visibilité
    // réelle du navigateur de test dépend de l'ordre des specs (un onglet ouvert ailleurs la cache).
    beforeEach(() => spyOnProperty(document, 'visibilityState', 'get').and.returnValue('visible'));

    function goTurn(): jasmine.Spy {
      service.streamChat.and.callFake((_id, _message, handlers) => {
        handlers.onHandoff?.({ toolUseId: 'tu-1', handoff });
        handlers.onDone({ reply: 'Je t\'ouvre le sujet.', actions: [], messageId: 'm1' });
        return Promise.resolve();
      });
      return spyOn(TestBed.inject(Router), 'navigate').and.returnValue(Promise.resolve(true));
    }

    it('en fin du tour lancé ici, ouvre le sujet avec la phrase dans la saisie, sans l\'envoyer', () => {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      service.listWorkspaces.and.returnValue(of([summary, subject]));
      const navigate = goTurn();

      component.draft.set('go');
      component.send();

      expect(component.activeWorkspaceId()).toBe('s1');
      expect(component.draft()).toBe(handoff.phrase);
      expect(service.streamChat).toHaveBeenCalledTimes(1);
      expect(navigate).toHaveBeenCalledWith(['/atelier', 's1']);
      expect(component.handoffOriginLabel()).toBe('projet');
    });

    it('n\'ouvre rien si l\'utilisateur a commencé à taper : la carte reste', () => {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      service.listWorkspaces.and.returnValue(of([summary, subject]));
      service.streamChat.and.callFake((_id, _message, handlers) => {
        handlers.onHandoff?.({ toolUseId: 'tu-1', handoff });
        component.draft.set('attends');
        handlers.onDone({ reply: 'ok', actions: [], messageId: 'm1' });
        return Promise.resolve();
      });

      component.draft.set('go');
      component.send();

      expect(component.activeWorkspaceId()).toBe('w1');
      expect(component.draft()).toBe('attends');
    });

    it('un tour rebranché (non lancé ici) ne navigue pas', () => {
      setup();
      service.attachTurn.and.callFake((_id, _cursor, given) => {
        given.onHandoff?.({ toolUseId: 'tu-1', handoff });
        given.onDone({ reply: 'ok', actions: [], messageId: 'm1' });
        return new AbortController();
      });
      service.listWorkspaces.and.returnValue(of([summary, subject]));

      component.selectWorkspace(summary);

      expect(component.activeWorkspaceId()).toBe('w1');
      expect(component.draft()).toBe('');
    });

    it('[Revenir] rend le terminal d\'origine et retire la phrase non touchée', () => {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      service.listWorkspaces.and.returnValue(of([summary, subject]));
      const navigate = goTurn();
      component.draft.set('go');
      component.send();

      component.returnFromHandoff();

      expect(component.activeWorkspaceId()).toBe('w1');
      expect(component.draft()).toBe('');
      expect(component.handoffOriginLabel()).toBeNull();
      expect(navigate).toHaveBeenCalledWith(['/atelier', 'w1']);
    });

    it('un sujet absent de la liste (pas à moi) n\'est pas ouvert', () => {
      setup();
      component.selectWorkspace(summary);
      service.listWorkspaces.and.returnValue(of([summary]));
      spyOn(TestBed.inject(Router), 'navigate').and.returnValue(Promise.resolve(true));

      component.openHandoff(handoff);

      expect(component.activeWorkspaceId()).toBe('w1');
      expect(snackBar.open).toHaveBeenCalled();
    });
  });

  // F-275 / SF-275-03 — une action rapide se lance dans le bon terminal, sans écraser un brouillon.
  describe('actions rapides (F-275 / SF-275-03)', () => {
    const subject: WorkspaceSummary = {
      id: 's1', name: 'reporting-securite', createdAt: '2026-10-06T00:00:00Z', source: 'LOCAL', gitRepo: null,
    } as WorkspaceSummary;

    function action(over: Partial<QuickAction> = {}): QuickAction {
      return {
        key: 'c:1', source: 'PERSO', id: '1', label: 'Point hebdo', phrase: 'point hebdo', skill: null, scope: 'POSTE',
        targetWorkspaceId: null, targetName: null, targetMissing: false, clickMode: 'DEPOSER', suggestDays: [],
        suggestMoment: null, lastRunAt: null, ...over,
      };
    }

    function launches(): string[] {
      return TestBed.inject(HttpTestingController)
        .match((r) => r.url.endsWith('/quick-actions/launches')).map((r) => r.request.body.key);
    }

    beforeEach(() => spyOnProperty(document, 'visibilityState', 'get').and.returnValue('visible'));

    function streamOk(): void {
      service.streamChat.and.callFake((_id, _message, handlers) => {
        handlers.onDone({ reply: 'ok', actions: [], messageId: 'm1' });
        return Promise.resolve();
      });
    }

    it('ici, « déposer » met la phrase dans la saisie sans l\'envoyer et enregistre le lancement', () => {
      setup();
      component.selectWorkspace(summary);

      component.launchQuickAction(action());

      expect(component.draft()).toBe('point hebdo');
      expect(service.streamChat).not.toHaveBeenCalled();
      expect(launches()).toEqual(['c:1']);
    });

    it('ici, « envoyer » part directement quand la saisie est vide', () => {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      streamOk();

      component.launchQuickAction(action({ clickMode: 'ENVOYER' }));

      expect(service.streamChat).toHaveBeenCalledTimes(1);
      expect(service.streamChat.calls.mostRecent().args[1]).toBe('point hebdo');
    });

    it('« envoyer » n\'écrase jamais un brouillon : la phrase est déposée devant, et l\'écran le dit', () => {
      setup();
      component.selectWorkspace(summary);
      component.draft.set('mon brouillon');

      component.launchQuickAction(action({ clickMode: 'ENVOYER' }));

      expect(service.streamChat).not.toHaveBeenCalled();
      expect(component.draft()).toBe('point hebdo\n\nmon brouillon');
      expect(snackBar.open).toHaveBeenCalled();
    });

    it('un autre sujet s\'ouvre avec la phrase, puis elle part si l\'action le dit', () => {
      setup();
      component.selectWorkspace(summary);
      service.getEngine.and.returnValue(of({
        engine: 'LOCAL_MACHINE' as const, runnerConnected: true, runnerLastSeenAt: null,
        recommendRunner: false, recommendReason: null,
      }));
      service.listWorkspaces.and.returnValue(of([summary, subject]));
      service.getWorkspace.and.callFake((id: string) => of({ ...detail, id }));
      const navigate = spyOn(TestBed.inject(Router), 'navigate').and.returnValue(Promise.resolve(true));
      streamOk();

      component.launchQuickAction(action({ targetWorkspaceId: 's1', targetName: 'reporting-securite',
        clickMode: 'ENVOYER' }));

      expect(component.activeWorkspaceId()).toBe('s1');
      expect(navigate).toHaveBeenCalledWith(['/atelier', 's1']);
      expect(service.streamChat).toHaveBeenCalledTimes(1);
      expect(service.streamChat.calls.mostRecent().args[0]).toBe('s1');
      expect(component.handoffOriginLabel()).toBeNull();
    });

    it('un autre sujet en « déposer » s\'ouvre avec la phrase et le bandeau [Revenir]', () => {
      setup();
      component.selectWorkspace(summary);
      service.listWorkspaces.and.returnValue(of([summary, subject]));
      spyOn(TestBed.inject(Router), 'navigate').and.returnValue(Promise.resolve(true));

      component.launchQuickAction(action({ targetWorkspaceId: 's1', targetName: 'reporting-securite' }));

      expect(component.activeWorkspaceId()).toBe('s1');
      expect(component.draft()).toBe('point hebdo');
      expect(service.streamChat).not.toHaveBeenCalled();
      expect(component.handoffOriginLabel()).toBe('projet');
    });

    it('un sujet cible introuvable : la phrase reste ici', () => {
      setup();
      component.selectWorkspace(summary);

      component.launchQuickAction(action({ targetWorkspaceId: 'gone', targetMissing: true }));

      expect(component.activeWorkspaceId()).toBe('w1');
      expect(component.draft()).toBe('point hebdo');
    });

    // F-301 / SF-301-03 — le sélecteur des sujets à suivre.
    function subjectsReply(subjects: { name: string; launch?: boolean }[]): void {
      const req = TestBed.inject(HttpTestingController).expectOne((r) => r.url.endsWith('/skills/subjects'));
      expect(req.request.params.get('phrase')).toBe('suivi du jour');
      req.flush({
        skill: 'suivi-hebdo', trigger: 'suivi du jour', aggregationEur: null, defaultPassEur: null,
        subjects: subjects.map((x) => ({ name: x.name, launch: x.launch ?? false, estimatedEur: null, measuredPasses: 0 })),
      });
    }

    function skillAction(): QuickAction {
      return action({ key: 's:poste:suivi-hebdo:suivi du jour', source: 'SKILL', phrase: 'suivi du jour',
        skill: 'suivi-hebdo', clickMode: 'ENVOYER' });
    }

    it('F-301 : une routine à sujets ouvre le sélecteur, puis part avec les sujets cochés', () => {
      localStorage.removeItem('cg.subjectChoice.w1.suivi du jour');
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      streamOk();
      dialog.open.and.returnValue({ afterClosed: () => of(['alarm4tech', 'reporting-securite']) } as never);

      component.launchQuickAction(skillAction());
      subjectsReply([{ name: 'alarm4tech' }, { name: 'vulnman' }, { name: 'reporting-securite', launch: true }]);

      expect(dialog.open).toHaveBeenCalledTimes(1);
      expect(service.streamChat).toHaveBeenCalledTimes(1);
      const args = service.streamChat.calls.mostRecent().args;
      expect(args[1]).toBe('suivi du jour');
      expect(args[13]).toEqual(['alarm4tech', 'reporting-securite']);
      expect(launches()).toEqual(['s:poste:suivi-hebdo:suivi du jour']);
      expect(JSON.parse(localStorage.getItem('cg.subjectChoice.w1.suivi du jour')!).chosen)
        .toEqual(['alarm4tech', 'reporting-securite']);
      localStorage.removeItem('cg.subjectChoice.w1.suivi du jour');
    });

    it('F-301 : tout coché, la phrase part sans sélection (tous suivis) ; « Annuler » ne lance rien', () => {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      streamOk();
      dialog.open.and.returnValue({ afterClosed: () => of(null) } as never);

      component.launchQuickAction(skillAction());
      subjectsReply([{ name: 'alarm4tech' }, { name: 'vulnman' }]);

      expect(service.streamChat).not.toHaveBeenCalled();
      expect(launches()).toEqual([]);

      dialog.open.and.returnValue({ afterClosed: () => of(['alarm4tech', 'vulnman']) } as never);
      component.launchQuickAction(skillAction());
      subjectsReply([{ name: 'alarm4tech' }, { name: 'vulnman' }]);

      expect(service.streamChat).toHaveBeenCalledTimes(1);
      expect(service.streamChat.calls.mostRecent().args[13]).toBeUndefined();
      localStorage.removeItem('cg.subjectChoice.w1.suivi du jour');
    });

    it('F-301 : sans sujets déclarés, la routine part comme avant, sans sélecteur', () => {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      streamOk();

      component.launchQuickAction(skillAction());
      subjectsReply([]);

      expect(dialog.open).not.toHaveBeenCalled();
      expect(service.streamChat).toHaveBeenCalledTimes(1);
      expect(service.streamChat.calls.mostRecent().args[13]).toBeUndefined();
    });
  });

  // F-115 / SF-115-02 — dépôt de fichiers depuis le terminal (le conteneur fait l'appel).
  describe('bouton Teams du sujet (F-283 / SF-283-03)', () => {
    const BLOCK = 'Conversation Teams « David Martin » — 1 nouveau message\n— David Martin, 02/12 10:39 :\nSalut';

    function collectReturns(result: Partial<TeamsUiaCollectResult>): jasmine.Spy {
      const teams = TestBed.inject(TeamsUiaService);
      return spyOn(teams, 'collect').and.returnValue(of({
        id: 'c1', title: 'David Martin', newCount: 0, totalCount: 3, block: null, deposits: [], imageNotice: null,
        messages: [], usualSubject: null, includeAll: false, ...result,
      } as TeamsUiaCollectResult));
    }

    function fresh(): Partial<TeamsUiaCollectResult> {
      return {
        newCount: 1,
        block: BLOCK,
        messages: [{ id: 'm1', author: 'David Martin', mine: false, timestamp: null, timestampIso: null,
          time: '02/12 10:39', text: 'Salut', links: [], hasImage: true, fresh: true }],
        deposits: [{ id: 'd1', path: '.atelier/entrees/teams-capture.jpg', size: 10, target: 'RUNNER' }],
      };
    }

    // F-285 / SF-285-02 (D1) : la lecture montre un APERÇU ; rien n'est inséré ni consommé.
    it('lit puis montre l\'aperçu, sans rien insérer dans la saisie', () => {
      setup();
      component.activeWorkspaceId.set('w1');
      const collect = collectReturns(fresh());
      component.draft.set('regarde');

      component.onTeamsUiaRead();

      expect(collect).toHaveBeenCalledWith('w1', false, null);
      expect(component.teamsPreview()?.result?.id).toBe('c1');
      expect(component.teamsPreview()?.loading).toBeFalse();
      expect(component.draft()).toBe('regarde');
      expect(component.depositNotices()).toEqual([]);
      expect(component.teamsUiaBusy()).toBeFalse();

      // F-298 / SF-298-02 — une portée du menu ▾ part telle quelle et reste connue de l'aperçu.
      component.onTeamsUiaRead(false, 'last50');
      expect(collect).toHaveBeenCalledWith('w1', false, 'last50');
      expect(component.teamsPreview()?.scope).toBe('last50');
    });

    it('Ajouter puis envoyer : le texte F-283 (saisie, bloc, capture) part avec la collecte et la carte', () => {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.and.returnValue(new Promise<void>(() => undefined));
      collectReturns(fresh());
      component.onTeamsUiaRead();

      component.onTeamsPreviewAdd();
      expect(component.teamsPreview()).toBeNull();
      expect(component.teamsAttachedView()).toEqual({ title: 'David Martin', count: 1 });
      expect(component.depositNotices().map((n) => n.depositId)).toEqual(['d1']);
      expect(component.depositNotices()[0].marker).toBeUndefined();

      component.draft.set('regarde');
      component.send();

      const args = service.streamChat.calls.mostRecent().args;
      expect(args[1]).toBe(`regarde\n\n${BLOCK}\n[Image #1 = .atelier/entrees/teams-capture.jpg]`);
      expect(args[5]).toEqual(['d1']);
      expect(args[12]).toBe('c1');
      expect(component.messages().at(-1)?.teams?.id).toBe('c1');
      expect(component.messages().at(-1)?.teams?.messages.length).toBe(1);
      expect(component.teamsAttached()).toBeNull();
    });

    it('une carte seule suffit à envoyer ; pendant un tour, elle part en précision', () => {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.and.returnValue(new Promise<void>(() => undefined));
      service.steerChat.and.returnValue(of({ steerId: 's1' }) as never);
      component.draft.set('analyse');
      component.send();
      collectReturns({ ...fresh(), deposits: [] });
      component.onTeamsUiaRead();
      component.onTeamsPreviewAdd();

      component.send();

      expect(service.steerChat).toHaveBeenCalledTimes(1);
      expect(service.steerChat.calls.mostRecent().args[1]).toBe(BLOCK);
      expect(service.steerChat.calls.mostRecent().args[4]).toBe('c1');
      expect(component.messages().at(-1)?.teams?.id).toBe('c1');
    });

    it('Annuler l\'aperçu ou retirer la carte : rien n\'est consommé (collecte annulée)', () => {
      setup();
      component.activeWorkspaceId.set('w1');
      const teams = TestBed.inject(TeamsUiaService);
      const cancel = spyOn(teams, 'cancel').and.returnValue(of(undefined));
      collectReturns(fresh());
      component.onTeamsUiaRead();
      component.onTeamsPreviewCancel();
      expect(component.teamsPreview()).toBeNull();
      expect(cancel).toHaveBeenCalledWith('w1', 'c1');

      component.onTeamsUiaRead();
      component.onTeamsPreviewAdd();
      component.onTeamsAttachedRemove();
      expect(component.teamsAttached()).toBeNull();
      expect(component.depositNotices()).toEqual([]);
      expect(cancel).toHaveBeenCalledTimes(2);
    });

    it('Tout inclure élargit l\'aperçu sans relire Teams', () => {
      setup();
      component.activeWorkspaceId.set('w1');
      const teams = TestBed.inject(TeamsUiaService);
      const collect = collectReturns({});
      const includeAll = spyOn(teams, 'includeAll').and.returnValue(of({
        id: 'c1', title: 'David Martin', newCount: 3, totalCount: 3, block: BLOCK, deposits: [], imageNotice: null,
        messages: [], usualSubject: null, includeAll: true,
      } as TeamsUiaCollectResult));
      component.onTeamsUiaRead();
      expect(component.teamsPreview()?.result?.newCount).toBe(0);

      component.onTeamsPreviewIncludeAll();

      expect(includeAll).toHaveBeenCalledWith('w1', 'c1');
      expect(collect).toHaveBeenCalledTimes(1);
      expect(component.teamsPreview()?.result?.includeAll).toBeTrue();
    });

    it('« Ouvrir Y » abandonne l\'aperçu et ouvre le sujet habituel', () => {
      setup();
      component.activeWorkspaceId.set('w1');
      const teams = TestBed.inject(TeamsUiaService);
      spyOn(teams, 'cancel').and.returnValue(of(undefined));
      const navigate = spyOn(TestBed.inject(Router), 'navigate').and.returnValue(Promise.resolve(true));
      collectReturns({ ...fresh(), usualSubject: { id: 'w2', name: 'Facturation' } });
      component.onTeamsUiaRead();

      component.onTeamsOpenSubject('w2');

      expect(component.teamsPreview()).toBeNull();
      expect(navigate).toHaveBeenCalledWith(['/atelier', 'w2']);
    });

    it('une lecture en échec ferme l\'aperçu et le dit', () => {
      setup();
      component.activeWorkspaceId.set('w1');
      spyOn(TestBed.inject(TeamsUiaService), 'collect').and.returnValue(
        throwError(() => new HttpErrorResponse({ status: 409, error: { message: 'Teams n\'est pas ouvert sur ce poste.' } })));
      component.onTeamsUiaRead();
      expect(component.teamsPreview()).toBeNull();
      expect(snackBar.open).toHaveBeenCalled();
    });

    // F-285 / SF-285-03 — les cartes du raccourci en attente de validation.
    it('liste les cartes en attente, Valider envoie et se rebranche, Écarter annule', () => {
      setup();
      component.selectWorkspace(summary);
      const teams = TestBed.inject(TeamsUiaService);
      const card = { id: 'p1', title: 'Naïma Kherbouche', newCount: 1, totalCount: 1, block: BLOCK, deposits: [],
        imageNotice: null, messages: [], usualSubject: null, includeAll: false, status: 'PENDING',
        origin: 'RACCOURCI' } as TeamsUiaCollectResult;
      spyOn(teams, 'pending').and.returnValue(of([card, { ...card, id: 'p2' }]));
      const validate = spyOn(teams, 'validate').and.returnValue(of({ sent: true, message: '1 message envoyé.' }));
      const cancel = spyOn(teams, 'cancel').and.returnValue(of(undefined));
      (component as unknown as { loadTeamsPending(id: string): void }).loadTeamsPending('w1');
      expect(component.teamsPendingCards().map((c) => c.id)).toEqual(['p1', 'p2']);

      component.onTeamsPendingValidate('p1');
      expect(validate).toHaveBeenCalledWith('w1', 'p1');
      expect(component.teamsPendingCards().map((c) => c.id)).toEqual(['p2']);
      // Rien ne part du composer : la gateway envoie elle-même.
      expect(service.streamChat).not.toHaveBeenCalled();

      component.onTeamsPendingDismiss('p2');
      expect(cancel).toHaveBeenCalledWith('w1', 'p2');
      expect(component.teamsPendingCards()).toEqual([]);
    });

    it('une validation refusée garde la carte et le dit', () => {
      setup();
      component.selectWorkspace(summary);
      const teams = TestBed.inject(TeamsUiaService);
      const card = { id: 'p1', title: 'X', newCount: 1, totalCount: 1, block: BLOCK, deposits: [], imageNotice: null,
        messages: [], usualSubject: null, includeAll: false } as TeamsUiaCollectResult;
      spyOn(teams, 'pending').and.returnValue(of([card]));
      spyOn(teams, 'validate').and.returnValue(of({ sent: false, message: 'File pleine : réessayez.' }));
      (component as unknown as { loadTeamsPending(id: string): void }).loadTeamsPending('w1');

      component.onTeamsPendingValidate('p1');

      expect(component.teamsPendingCards().length).toBe(1);
      expect(snackBar.open).toHaveBeenCalled();
    });

    it('montre le bouton sauf sujet sans poste ou poste non Windows', () => {
      setup();
      component.teamsUiaState.set('NO_HOST');
      expect(component.teamsUiaShown()).toBeFalse();
      component.teamsUiaState.set('NOT_WINDOWS');
      expect(component.teamsUiaShown()).toBeFalse();
      component.teamsUiaState.set('OFFLINE');
      expect(component.teamsUiaShown()).toBeTrue();
    });
  });

  describe('dépôt de fichiers (F-115 / SF-115-02)', () => {
    it('dépose les fichiers choisis et pousse un bloc « fichier déposé » dans le fil', () => {
      setup();
      component.activeWorkspaceId.set('w1');
      service.deposit.and.returnValue(of({
        type: HttpEventType.Response,
        body: { files: [{ id: 'dep-1', path: 'entrees/notes.txt', size: 2_411_000, target: 'HOSTED' }] },
      } as HttpEvent<DepositResponse>));

      component.onFilesSelected([new File(['x'], 'notes.txt')]);

      expect(service.deposit).toHaveBeenCalledWith('w1', jasmine.any(Array));
      expect(component.depositing()).toBeFalse();
      const notices = component.depositNotices();
      expect(notices.length).toBe(1);
      expect(notices[0].path).toBe('entrees/notes.txt');
      expect(notices[0].sizeLabel).toContain('Mo');
      // F-169 / SF-169-02/03 : l'id du dépôt et la taille brute sont retenus dans la puce.
      expect(notices[0].depositId).toBe('dep-1');
      expect(notices[0].size).toBe(2_411_000);
    });

    // F-201 / SF-201-02 — les marqueurs se posent au curseur, numérotés par type, remis à zéro à l'envoi.
    it('pose les marqueurs [Image #N] au curseur signalé par le terminal', () => {
      setup();
      component.activeWorkspaceId.set('w1');
      service.deposit.and.returnValue(of({
        type: HttpEventType.Response,
        body: { files: [
          { id: 'd1', path: '.atelier/entrees/capture-a.png', size: 10, target: 'RUNNER' },
          { id: 'd2', path: '.atelier/entrees/capture-b.png', size: 10, target: 'RUNNER' },
          { id: 'd3', path: '.atelier/entrees/notes.pdf', size: 10, target: 'RUNNER' },
        ] },
      } as HttpEvent<DepositResponse>));
      component.draft.set('compare avec la maquette');

      component.onFilesCaret(7);
      component.onFilesSelected([new File(['x'], 'image.png')]);

      expect(component.draft()).toBe('compare [Image #1] [Image #2] [Fichier #1] avec la maquette');
      expect(component.depositNotices().map((n) => n.marker)).toEqual(['[Image #1]', '[Image #2]', '[Fichier #1]']);

      // Un second dépôt continue la numérotation, juste après les marqueurs précédents.
      service.deposit.and.returnValue(of({
        type: HttpEventType.Response,
        body: { files: [{ id: 'd4', path: '.atelier/entrees/capture-c.png', size: 10, target: 'RUNNER' }] },
      } as HttpEvent<DepositResponse>));
      component.onFilesSelected([new File(['x'], 'image.png')]);
      expect(component.draft()).toBe('compare [Image #1] [Image #2] [Fichier #1] [Image #3] avec la maquette');
    });

    // F-169 / SF-169-03 — les pièces jointes partent AVEC le message et s'affichent dans sa bulle.
    it('joint les réfs des puces au message et les pose dans la bulle (send)', () => {
      setup();
      component.activeWorkspaceId.set('w1');
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.and.callFake((_id, _message, handlers) => {
        handlers.onDone({ reply: 'ok', actions: [], messageId: 'm1' });
        return Promise.resolve();
      });
      component.depositNotices.set([
        { id: 'a', path: 'entrees/capture.png', sizeLabel: '2,4 Mo', depositId: 'dep-1', size: 2_411_000 },
      ]);
      component.draft.set('décris l\'image');

      component.send();

      // Les ids partent dans le corps de requête (6ᵉ argument de streamChat).
      const args = service.streamChat.calls.mostRecent().args;
      expect(args[5]).toEqual(['dep-1']);
      // Le message local porte ses pièces jointes, pour le rendu dans la bulle.
      const userItem = component.messages().find((m) => m.role === 'USER');
      expect(userItem?.files).toEqual([{ path: 'entrees/capture.png', size: 2_411_000, id: 'dep-1' }]); // F-228 : l'aperçu
    });

    it('n\'envoie aucune réf de dépôt quand le message n\'a pas de pièce jointe (send)', () => {
      setup();
      component.activeWorkspaceId.set('w1');
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.and.callFake((_id, _message, handlers) => {
        handlers.onDone({ reply: 'ok', actions: [], messageId: 'm1' });
        return Promise.resolve();
      });
      component.draft.set('bonjour');

      component.send();

      const args = service.streamChat.calls.mostRecent().args;
      expect(args[5]).toEqual([]);
      const userItem = component.messages().find((m) => m.role === 'USER');
      expect(userItem?.files).toBeUndefined();
    });

    it('affiche un bloc d\'échec nommé si le dépôt échoue', () => {
      setup();
      component.activeWorkspaceId.set('w1');
      service.deposit.and.returnValue(throwError(() => new HttpErrorResponse({
        status: 409, error: { error: 'runner_offline', message: 'Le poste est hors ligne.' },
      })));

      component.onFilesSelected([new File(['x'], 'x.bin')]);

      const notices = component.depositNotices();
      expect(notices.length).toBe(1);
      expect(notices[0].error).toContain('hors ligne');
      expect(component.depositing()).toBeFalse();
    });

    // F-169 / SF-169-01 — retrait d'une puce et purge à l'envoi.
    it('onDepositRemove retire la pièce jointe correspondante (côté front uniquement)', () => {
      setup();
      component.depositNotices.set([
        { id: 'a', path: 'entrees/1.txt', sizeLabel: '1 Ko' },
        { id: 'b', path: 'entrees/2.txt', sizeLabel: '2 Ko' },
      ]);

      component.onDepositRemove('a');

      const remaining = component.depositNotices();
      expect(remaining.length).toBe(1);
      expect(remaining[0].id).toBe('b');
      // Aucun endpoint backend de suppression n'est appelé (dépôt « chemin uniquement »).
      expect(service.deposit).not.toHaveBeenCalled();
    });

    it('purge les pièces jointes à l\'envoi du message (send)', () => {
      setup();
      component.activeWorkspaceId.set('w1');
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.and.callFake((_id, _message, handlers) => {
        handlers.onDone({ reply: 'ok', actions: [], messageId: 'm1' });
        return Promise.resolve();
      });
      component.depositNotices.set([{ id: 'a', path: 'entrees/1.txt', sizeLabel: '1 Ko' }]);
      component.draft.set('Lis 1.txt');

      component.send();

      expect(service.streamChat).toHaveBeenCalled();
      expect(component.depositNotices()).toEqual([]);
    });
  });

  /**
   * **Le refus de la sonde est un refus de la porte** (F-161 / SF-161-04).
   *
   * `runner_unresponsive` dit une chose que les deux autres codes ne disent pas : le poste *parle*
   * encore, il ne *travaille* plus. L'écran doit donc l'orienter vers un redémarrage — et, comme
   * pour les deux autres, lui rendre le geste : rien n'a été dépensé, et l'utilisateur seul sait si
   * sa question touche vraiment la machine.
   */
  describe('refus de la sonde du runner (F-161 / SF-161-04)', () => {
    it('propose « Demander quand même » et dit que le poste n\'exécute plus', () => {
      setup();
      snackBar.open.and.returnValue({ onAction: () => of(undefined) } as never);

      (component as unknown as {
        offerAskAnyway: (id: string, content: string, code: string, reason?: string) => void;
      }).offerAskAnyway('m1', 'lance les tests', 'runner_unresponsive');

      const [message, action] = snackBar.open.calls.mostRecent().args;
      expect(message as string).toContain('n\'exécute plus rien');
      expect(action as string)
        .withContext('un refus de la porte se passe outre d\'un clic — SF-161-01')
        .toBe('Demander quand même');
    });

    it('préfère la raison du serveur, qui nomme le poste', () => {
      setup();
      snackBar.open.and.returnValue({ onAction: () => of(undefined) } as never);

      (component as unknown as {
        offerAskAnyway: (id: string, content: string, code: string, reason?: string) => void;
      }).offerAskAnyway('m1', 'go', 'runner_unresponsive',
        'Le runner du poste « CAGIP » donne signe de vie mais n\'exécute plus rien.');

      expect(snackBar.open.calls.mostRecent().args[0] as string).toContain('CAGIP');
    });
  });

  /**
   * **Le direct traverse les proxys qui retiennent le flux** (F-84 / SF-84-04).
   *
   * Constat du PO en production, le 2026-09-13 : derrière Netskope, un tour de 492 s et 29 appels
   * d'outils, et le terminal resté sur « démarrage… » — le corps de `POST /chat/stream` n'a été
   * relâché qu'à la dernière seconde. Ces tests jouent exactement cela : un flux d'origine qui ne
   * livre RIEN.
   */
  describe('flux retenu par un proxy (F-84 / SF-84-04)', () => {
    function heldStream(): void {
      // Retenu : aucun octet, aucune fin — ce que l'écran a vécu pendant 492 s.
      service.streamChat.and.returnValue(new Promise<void>(() => undefined));
    }

    function captureWindows(): { handlers: () => AtelierStreamHandlers; stop: jasmine.Spy } {
      let given: AtelierStreamHandlers | undefined;
      const stop = jasmine.createSpy('stop');
      service.followTurnInWindows.and.callFake((_id, _cursor, handlers) => {
        given = handlers;
        return { stop };
      });
      return { handlers: () => given!, stop };
    }

    function terminalText(): string {
      return (fixture.nativeElement as HTMLElement).textContent?.replace(/\s+/g, ' ') ?? '';
    }

    function sendLong(): void {
      component.activeWorkspaceId.set('w1');
      component.engine.set('LOCAL_MACHINE');
      component.draft.set('Une longue demande');
      component.send();
      fixture.detectChanges();
    }

    it('montre chaque appel d’outil reçu par fenêtre alors que le flux d’origine ne livre rien', fakeAsync(() => {
      setup();
      heldStream();
      const windows = captureWindows();
      sendLong();
      expect(terminalText()).toContain('démarrage…');

      tick(4_000);

      expect(service.followTurnInWindows)
        .withContext('la prise en main n’est pas arrivée : le flux est retenu, on suit par fenêtres')
        .toHaveBeenCalledWith('w1', jasmine.any(Function), jasmine.anything(), { chantier: null });
      const handlers = windows.handlers();
      if (handlers.acceptSeq?.(1) ?? true) {
        handlers.onStarted?.({ turnId: 't1', startedAt: Date.now() });
      }
      if (handlers.acceptSeq?.(2) ?? true) {
        handlers.onAction({ type: 'bash', path: 'npm test' });
      }
      fixture.detectChanges();

      expect(terminalText()).toContain('npm test');
      fixture.destroy();
      discardPeriodicTasks();
    }));

    it('un événement déjà reçu par fenêtre est ignoré quand le flux d’origine est relâché', fakeAsync(() => {
      setup();
      heldStream();
      const windows = captureWindows();
      sendLong();
      tick(4_000);
      const handlers = windows.handlers();

      expect(handlers.acceptSeq?.(1)).toBeTrue();
      expect(handlers.acceptSeq?.(2)).toBeTrue();
      // Le flux d'origine, relâché d'un bloc à la fin, rejoue ce que les fenêtres ont déjà livré.
      expect(handlers.acceptSeq?.(1)).withContext('déjà vu').toBeFalse();
      expect(handlers.acceptSeq?.(2)).withContext('déjà vu').toBeFalse();
      expect(handlers.acceptSeq?.(3)).toBeTrue();
      fixture.destroy();
      discardPeriodicTasks();
    }));

    it('la fin du tour arrête les fenêtres', fakeAsync(() => {
      setup();
      heldStream();
      const windows = captureWindows();
      sendLong();
      tick(4_000);

      windows.handlers().onDone({ reply: 'Fait.', actions: [], messageId: 'm1' });

      expect(windows.stop).toHaveBeenCalled();
      expect(component.submitting()).toBeFalse();
      fixture.destroy();
      discardPeriodicTasks();
    }));

    it('sur un réseau direct, la prise en main arrive et aucune fenêtre n’est ouverte', fakeAsync(() => {
      setup();
      service.streamChat.and.callFake((_id, _message, handlers) => {
        handlers.onStarted?.({ turnId: 't1', startedAt: Date.now() });
        return new Promise<void>(() => undefined);
      });
      sendLong();

      expect(terminalText())
        .withContext('la demande est prise en main : l’écran le dit avant la première étape')
        .toContain('demande reçue');
      tick(10_000);

      expect(service.followTurnInWindows).not.toHaveBeenCalled();
      fixture.destroy();
      discardPeriodicTasks();
    }));

    it('quitter l’écran arrête la sonde et les fenêtres', fakeAsync(() => {
      setup();
      heldStream();
      const windows = captureWindows();
      sendLong();
      tick(4_000);

      component.ngOnDestroy();

      expect(windows.stop).toHaveBeenCalled();
      fixture.destroy();
      discardPeriodicTasks();
    }));

    it('un rebranchement abandonné par un envoi ne fait pas taire la sonde du nouveau tour', fakeAsync(() => {
      setup();
      let staleHandlers: AtelierStreamHandlers | undefined;
      service.attachTurn.and.callFake((_id, _cursor, given) => {
        staleHandlers = given;
        return new AbortController();
      });
      component.selectWorkspace(summary);
      heldStream();
      captureWindows();
      sendLong();
      // L'abandon du rebranchement se termine APRÈS l'envoi : son `idle` arrive en retard.
      staleHandlers?.onIdle?.();

      tick(4_000);

      expect(service.followTurnInWindows).toHaveBeenCalled();
      fixture.destroy();
      discardPeriodicTasks();
    }));

    it('un rebranchement retenu passe lui aussi aux fenêtres, sans rouvrir l’état à chaque fenêtre', fakeAsync(() => {
      setup();
      const abort = new AbortController();
      const aborted = spyOn(abort, 'abort').and.callThrough();
      service.attachTurn.and.returnValue(abort);
      const windows = captureWindows();
      component.selectWorkspace(summary);
      fixture.detectChanges();

      tick(4_000);

      expect(aborted).withContext('le rebranchement retenu est abandonné').toHaveBeenCalled();
      expect(service.followTurnInWindows).toHaveBeenCalledWith('w1', jasmine.any(Function), jasmine.anything(),
        { chantier: null });
      const handlers = windows.handlers();
      handlers.onAttached?.({ turnId: 't1', cursor: 3, startedAt: Date.now() });
      handlers.onAction({ type: 'bash', path: 'ls -la' });
      fixture.detectChanges();

      expect(component.submitting()).toBeTrue();
      expect(terminalText()).toContain('ls -la');
      fixture.destroy();
      discardPeriodicTasks();
    }));
  });

  /**
   * **Rejouer la dernière requête** (F-131 / SF-131-01).
   *
   * Le vécu du PO : un spinner tourne 40 min alors que le serveur a fini — le flux SSE s'est
   * détaché. Ces tests couvrent le filet côté client : détecter la non-réponse, ne plus laisser le
   * spinner sans fin, et rejouer la dernière requête sans en lancer deux en parallèle.
   */
  describe('rejouer la dernière requête (F-131 / SF-131-01)', () => {
    function captureWindows(): { handlers: () => AtelierStreamHandlers; stop: jasmine.Spy } {
      let given: AtelierStreamHandlers | undefined;
      const stop = jasmine.createSpy('stop');
      service.followTurnInWindows.and.callFake((_id, _cursor, handlers) => {
        given = handlers;
        return { stop };
      });
      return { handlers: () => given!, stop };
    }

    function sendLocal(text = 'Analyse le dépôt'): AtelierStreamHandlers {
      let captured: AtelierStreamHandlers | undefined;
      service.streamChat.and.callFake((_id, _message, handlers) => {
        captured = handlers;
        // Flux ouvert : ni done ni error tant que le test ne les provoque pas.
        return new Promise<void>(() => undefined);
      });
      component.activeWorkspaceId.set('w1');
      component.engine.set('LOCAL_MACHINE');
      component.draft.set(text);
      component.send();
      fixture.detectChanges();
      return captured!;
    }

    it('flux fermé sans final, sans tour serveur vivant → « réponse non reçue » (spinner honnête)',
      fakeAsync(() => {
        setup();
        const windows = captureWindows();
        const handlers = sendLocal();
        // La demande est prise en main, puis le transport tombe SANS événement final.
        handlers.onStarted?.({ turnId: 't1', startedAt: Date.now() });
        handlers.onClosed?.();

        // Un rattrapage par fenêtres est tenté (le serveur a peut-être fini).
        expect(service.followTurnInWindows).toHaveBeenCalled();
        // Le serveur n'a rien de vivant : les fenêtres abandonnent → état honnête.
        windows.handlers().onIdle?.();
        fixture.detectChanges();

        expect(component.unanswered()).toBeTrue();
        expect(component.submitting()).toBeFalse();
        fixture.destroy();
        discardPeriodicTasks();
      }));

    it('flux fermé mais le serveur a réellement fini → le rattrapage recharge le fil (pas d’erreur)',
      fakeAsync(() => {
        setup();
        const windows = captureWindows();
        const handlers = sendLocal();
        handlers.onStarted?.({ turnId: 't1', startedAt: Date.now() });
        handlers.onClosed?.();

        service.getHistory.calls.reset();
        windows.handlers().onDone({ reply: 'Fait.', actions: [], messageId: 'm1' });
        fixture.detectChanges();

        expect(component.unanswered()).toBeFalse();
        expect(component.submitting()).toBeFalse();
        // La fin d'un tour rejoint RECHARGE le fil depuis le serveur (F-84).
        expect(service.getHistory).toHaveBeenCalledWith('w1', null);
        fixture.destroy();
        discardPeriodicTasks();
      }));

    it('tour sans rendu dont les fenêtres de suivi abandonnent → « réponse non reçue »',
      fakeAsync(() => {
        setup();
        // Flux retenu (proxy) : rien n'est jamais entendu.
        service.streamChat.and.returnValue(new Promise<void>(() => undefined));
        const windows = captureWindows();
        component.activeWorkspaceId.set('w1');
        component.engine.set('LOCAL_MACHINE');
        component.draft.set('Une longue demande');
        component.send();
        fixture.detectChanges();

        tick(4_000); // la sonde bascule sur le suivi par fenêtres
        expect(service.followTurnInWindows).toHaveBeenCalled();
        windows.handlers().onIdle?.(); // les fenêtres abandonnent

        fixture.detectChanges();
        expect(component.unanswered()).toBeTrue();
        expect(component.submitting()).toBeFalse();
        fixture.destroy();
        discardPeriodicTasks();
      }));

    it('rejouer est refusé si un tour est visiblement en cours (anti-doublon local)', () => {
      setup();
      component.activeWorkspaceId.set('w1');
      component.submitting.set(true);
      (component as unknown as { lastRequest: string }).lastRequest = 'refais';

      component.replayLastRequest();

      expect(service.streamChat).not.toHaveBeenCalled();
      expect(snackBar.open).toHaveBeenCalled();
    });

    it('rejouer avec un tour serveur encore vivant → rebranchement, pas de second tour',
      fakeAsync(() => {
        setup();
        component.activeWorkspaceId.set('w1');
        component.unanswered.set(true);
        (component as unknown as { lastRequest: string }).lastRequest = 'refais';
        service.getTurnState.and.returnValue(
          of({ live: true, turnId: 't1', cursor: 2, startedAt: Date.now(), pending: null }),
        );

        component.replayLastRequest();

        expect(service.attachTurn).toHaveBeenCalled();
        expect(service.streamChat).not.toHaveBeenCalled();
        expect(component.unanswered()).toBeFalse();
        fixture.destroy();
        discardPeriodicTasks();
      }));

    it('rejouer re-soumet la dernière requête comme nouveau tour', fakeAsync(() => {
      setup();
      service.streamChat.and.returnValue(new Promise<void>(() => undefined));
      component.activeWorkspaceId.set('w1');
      component.engine.set('LOCAL_MACHINE');
      component.unanswered.set(true);
      (component as unknown as { lastRequest: string }).lastRequest = 'Analyse le dépôt';
      // `/turn` non vivant par défaut → rejeu direct.

      component.replayLastRequest();

      expect(service.streamChat).toHaveBeenCalledWith(
        // L'avant-dernier argument est « demander quand même » (F-161 / SF-161-01) : un rejeu ordinaire
        // ne force RIEN — il repasse par la porte du runner comme le tour d'origine.
        // F-169 / SF-169-02 : dernier argument = pièces jointes désignées (vide pour un rejeu).
        // F-282 / SF-282-04 : un rejeu n'est jamais marqué « suite » (dernier argument).
        'w1', 'Analyse le dépôt', jasmine.anything(), jasmine.anything(), false, [], null, false,
        null, null, false, false,
      );
      expect(component.unanswered()).toBeFalse();
      expect(component.submitting()).toBeTrue();
      fixture.destroy();
      discardPeriodicTasks();
    }));

    it('un nouvel envoi efface l’état « réponse non reçue » et mémorise la requête', fakeAsync(() => {
      setup();
      component.unanswered.set(true);
      sendLocal('Corrige le bug');

      expect(component.unanswered()).toBeFalse();
      // La requête est mémorisée pour un futur rejeu.
      expect((component as unknown as { lastRequest: string }).lastRequest).toBe('Corrige le bug');
      fixture.destroy();
      discardPeriodicTasks();
    }));
  });

  // ------------------------------ le filet HUMAIN de rappel (F-162 / SF-162-05)

  describe('filet humain de rappel (F-162 / SF-162-05)', () => {
    function primeThread(): void {
      component.activeWorkspaceId.set('w1');
      component.engine.set('LOCAL_MACHINE');
      component.messages.set([
        { id: 'u1', role: 'USER', content: 'Quel port pour la base ?', actions: [] },
        { id: 'a1', role: 'ASSISTANT', content: 'La dernière réponse.', actions: [] },
      ]);
    }

    it('relance un tour CIBLÉ qui guide le modèle vers `recall` et cite la question précédente',
      fakeAsync(() => {
        setup();
        service.streamChat.and.returnValue(new Promise<void>(() => undefined));
        primeThread();

        component.requestContextRecall();

        expect(service.streamChat).toHaveBeenCalledTimes(1);
        const [id, message] = service.streamChat.calls.mostRecent().args;
        expect(id).toBe('w1');
        // La consigne pointe l'outil recall ET cite le sujet de la question précédente.
        expect(message).toContain('recall');
        expect(message).toContain('Quel port pour la base ?');
        expect(component.submitting()).toBeTrue();
        fixture.destroy();
        discardPeriodicTasks();
      }));

    it('refuse si un tour est visiblement en cours (anti-doublon)', () => {
      setup();
      primeThread();
      component.submitting.set(true);

      component.requestContextRecall();

      expect(service.streamChat).not.toHaveBeenCalled();
      expect(snackBar.open).toHaveBeenCalled();
    });

    it('refuse si le plafond de place est atteint', () => {
      setup();
      const live = TestBed.inject(LiveTerminalService);
      spyOn(live, 'limitReached').and.returnValue(true);
      primeThread();

      component.requestContextRecall();

      expect(service.streamChat).not.toHaveBeenCalled();
    });

    it('ne relance rien si le fil n’a aucune question utilisateur', () => {
      setup();
      component.activeWorkspaceId.set('w1');
      component.engine.set('LOCAL_MACHINE');
      component.messages.set([
        { id: 'a1', role: 'ASSISTANT', content: 'Bonjour.', actions: [] },
      ]);

      component.requestContextRecall();

      expect(service.streamChat).not.toHaveBeenCalled();
    });
  });

  // ------------------------------ « Nouveau projet » a disparu (F-72 / SF-72-04)


  /**
   * Ce terminal **dit ce qu'il fait** (F-76 / SF-76-02). Ce qui se vérifie ici est la règle qui a
   * coûté douze heures le 2026-09-08 : une demande d'autorisation arrive **pendant** qu'un tour
   * est en cours, et c'est elle — pas « ça travaille » — que l'aperçu doit porter.
   */

  /**
   * **Revenir sur un tour en cours** (F-84 / SF-84-02).
   *
   * Ce qui se vérifie ici est le geste du PO, celui par lequel le défaut a été rapporté : quitter
   * le terminal pendant qu'il réfléchit, puis y revenir. Depuis F-84, partir détache le spectateur
   * et revenir le rebranche — le tour, lui, n'a jamais cessé.
   */
  describe('revenir sur un tour en cours (F-84 / SF-84-02)', () => {
    it('se rebranche en ouvrant un projet, depuis le début de ce qui reste', () => {
      setup();

      component.selectWorkspace(summary);
      fixture.detectChanges();

      expect(service.attachTurn).toHaveBeenCalled();
      const [id, cursor] = service.attachTurn.calls.mostRecent().args;
      expect(id).toBe(summary.id);
      expect(cursor)
        .withContext("un écran recréé n'a rien vu : il n'a rien à ne pas rejouer")
        .toBe(0);
    });

    it('quitter l’écran DÉTACHE le spectateur, et rien de plus', () => {
      setup();
      const abort = new AbortController();
      const aborted = spyOn(abort, 'abort');
      service.attachTurn.and.returnValue(abort);
      component.selectWorkspace(summary);
      fixture.detectChanges();

      component.ngOnDestroy();

      expect(aborted).toHaveBeenCalled();
      expect(service.interruptChat)
        .withContext('quitter un écran n’a jamais été une demande d’interruption')
        .not.toHaveBeenCalled();
    });

    it('un tour rejoint remet l’écran en travail, avec la durée du TOUR', () => {
      setup();
      let handlers: AtelierStreamHandlers | undefined;
      service.attachTurn.and.callFake((_id, _cursor, given) => {
        handlers = given;
        return new AbortController();
      });
      component.selectWorkspace(summary);
      fixture.detectChanges();

      handlers?.onAttached?.({ turnId: 't1', cursor: 4, startedAt: Date.now() - 90_000 });
      fixture.detectChanges();

      expect(component.submitting()).toBeTrue();
      expect(component.execElapsedSeconds())
        .withContext('le tour tourne depuis 90 s, pas depuis que cet écran existe')
        .toBeGreaterThanOrEqual(89);
    });

    it('une autorisation posée pendant l’absence est encore là au retour', () => {
      setup();
      let handlers: AtelierStreamHandlers | undefined;
      service.attachTurn.and.callFake((_id, _cursor, given) => {
        handlers = given;
        return new AbortController();
      });
      component.selectWorkspace(summary);
      fixture.detectChanges();

      handlers?.onAttached?.({ turnId: 't1', cursor: 0, startedAt: Date.now() });
      handlers?.onConfirmRequest?.({
        toolUseId: 'call-1',
        tool: 'bash',
        detail: 'rm -rf build',
        timeoutMs: 120_000,
      });
      fixture.detectChanges();

      expect(component.pendingConfirmation()?.toolUseId).toBe('call-1');
      expect(component.pendingConfirmation()?.detail).toBe('rm -rf build');
    });

    it('le compte à rebours part du temps RESTANT, pas du délai d’origine (SF-84-03)', () => {
      setup();
      let handlers: AtelierStreamHandlers | undefined;
      service.attachTurn.and.callFake((_id, _cursor, given) => {
        handlers = given;
        return new AbortController();
      });
      component.selectWorkspace(summary);
      fixture.detectChanges();
      handlers?.onAttached?.({ turnId: 't1', cursor: 1, startedAt: Date.now() - 100_000 });

      // Le rejeu livre la demande telle qu'elle fut : deux minutes annoncées à l'époque.
      handlers?.onConfirmRequest?.({
        toolUseId: 'call-1', tool: 'bash', detail: 'rm -rf build', timeoutMs: 120_000,
      });
      // Puis l'état du tour corrige : il ne reste que vingt secondes.
      handlers?.onConfirmRequest?.({
        toolUseId: 'call-1', tool: 'bash', detail: 'rm -rf build', timeoutMs: 20_000,
      });
      fixture.detectChanges();

      expect(component.pendingConfirmation()?.timeoutMs).toBe(20_000);
      expect(component.confirmationRemainingMs() ?? 0)
        .withContext('vingt secondes restantes, pas deux minutes')
        .toBeLessThanOrEqual(20_000);
    });

    it('rien ne tourne : l’écran reste au repos, sans rien annoncer', () => {
      setup();
      let handlers: AtelierStreamHandlers | undefined;
      service.attachTurn.and.callFake((_id, _cursor, given) => {
        handlers = given;
        return new AbortController();
      });
      component.selectWorkspace(summary);
      fixture.detectChanges();
      snackBar.open.calls.reset();

      handlers?.onIdle?.();
      fixture.detectChanges();

      expect(component.submitting()).toBeFalse();
      expect(snackBar.open)
        .withContext('un écran au repos n’est pas une anomalie à signaler')
        .not.toHaveBeenCalled();
    });
  });

  // F-198 / SF-198-01 — changer de sujet sans rafraîchir : l'état affiché est celui du sujet ouvert.
  describe('changer de sujet (F-198 / SF-198-01)', () => {
    const other: WorkspaceSummary = {
      id: 'w9', name: 'autre', createdAt: '2026-10-16T00:00:00Z', source: 'ARCHIVE', gitRepo: null,
    };
    const otherDetail: WorkspaceDetail = { ...detail, id: 'w9', name: 'autre', files: ['b.txt'] };
    const msg = (id: string, content: string): AtelierMessage =>
      ({ id, role: 'ASSISTANT', content, createdAt: '2026-10-16T00:00:00Z' }) as AtelierMessage;

    /** A en plein tour (boucle maison) : spinner, chrono, ligne vivante, autorisation en attente. */
    function turnRunningOnA(): AtelierStreamHandlers {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      let handlers: AtelierStreamHandlers | undefined;
      service.streamChat.and.callFake((_id, _message, given) => {
        handlers = given;
        return new Promise<void>(() => undefined);
      });
      component.draft.set('lance les tests');
      component.send();
      handlers!.onConfirmRequest?.({ toolUseId: 'c1', tool: 'bash', detail: 'npm test' });
      expect(component.submitting()).toBeTrue();
      expect(component.pendingConfirmation()).not.toBeNull();
      return handlers!;
    }

    it('B au repos : ni spinner, ni ligne vivante, ni invite héritée de A', () => {
      turnRunningOnA();

      component.selectWorkspace(other);

      expect(component.submitting()).toBeFalse();
      expect(component.interrupting()).toBeFalse();
      expect(component.execStreaming()).toBeNull();
      expect(component.streaming()).toBeNull();
      expect(component.pendingConfirmation()).toBeNull();
      expect(component.pendingQuestion()).toBeNull();
      expect(component.execElapsedSeconds()).toBe(0);
      expect(component.planAwaitingApproval()).toBeFalse();
    });

    it('la fin du tour de A, arrivée pendant B, n\'écrit rien dans le fil de B', () => {
      const handlersOfA = turnRunningOnA();
      service.getHistory.and.returnValue(of([msg('b1', 'fil de B')]));
      component.selectWorkspace(other);

      handlersOfA.onDone({ reply: 'réponse de A', actions: [], messageId: 'mA' });

      expect(component.messages().map((m) => m.content)).toEqual(['fil de B']);
      expect(component.submitting()).toBeFalse();
    });

    it('une erreur du flux de A, arrivée pendant B, ne s\'affiche pas dans B', () => {
      const handlersOfA = turnRunningOnA();
      service.getHistory.and.returnValue(of([msg('b1', 'fil de B')]));
      component.selectWorkspace(other);
      snackBar.open.calls.reset();

      handlersOfA.onError('request_failed');
      handlersOfA.onClosed?.();

      expect(snackBar.open).not.toHaveBeenCalled();
      expect(component.messages().map((m) => m.content)).toEqual(['fil de B']);
      expect(service.followTurnInWindows).not.toHaveBeenCalled();
    });

    it('réponses dans le désordre : celles de A, arrivées après B, n\'écrasent pas B', () => {
      setup();
      const historyA = new Subject<AtelierMessage[]>();
      const detailA = new Subject<WorkspaceDetail>();
      service.getHistory.and.callFake((id: string) =>
        id === 'w1' ? historyA.asObservable() : of([msg('b1', 'fil de B')]));
      service.getWorkspace.and.callFake((id: string) =>
        id === 'w1' ? detailA.asObservable() : of(otherDetail));

      component.selectWorkspace(summary);
      component.selectWorkspace(other);
      historyA.next([msg('a1', 'fil de A')]);
      historyA.complete();
      detailA.next(detail);
      detailA.complete();

      expect(component.messages().map((m) => m.content)).toEqual(['fil de B']);
      expect(component.tree()).toEqual(['b.txt']);
      expect(component.activeDetail()?.id).toBe('w9');
    });

    it('une erreur de chargement de A, arrivée après B, reste muette', () => {
      setup();
      const historyA = new Subject<AtelierMessage[]>();
      service.getHistory.and.callFake((id: string) =>
        id === 'w1' ? historyA.asObservable() : of([]));
      component.selectWorkspace(summary);
      component.selectWorkspace(other);
      snackBar.open.calls.reset();

      historyA.error(new Error('boom'));

      expect(snackBar.open).not.toHaveBeenCalled();
    });

    it('B peut lancer son propre tour pendant que A tourne encore', () => {
      turnRunningOnA();
      component.selectWorkspace(other);
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.calls.reset();
      service.streamChat.and.returnValue(new Promise<void>(() => undefined));

      component.draft.set('question pour B');
      component.send();

      expect(service.streamChat).toHaveBeenCalledTimes(1);
      expect(service.streamChat.calls.mostRecent().args[0]).toBe('w9');
      expect(component.submitting()).toBeTrue();
    });
  });

  // F-294 / SF-294-01 — chaque sujet garde son brouillon ; la bascule n'interrompt rien.
  describe('brouillon par sujet (F-294 / SF-294-01)', () => {
    const other: WorkspaceSummary = {
      id: 'w9', name: 'autre', createdAt: '2026-10-16T00:00:00Z', source: 'ARCHIVE', gitRepo: null,
    };

    it('A → B : le brouillon de A ne suit pas ; B → A : il revient', () => {
      setup();
      component.selectWorkspace(summary);
      component.draft.set('vérifie les logs');
      fixture.detectChanges();

      component.selectWorkspace(other);
      expect(component.draft()).toBe('');
      component.draft.set('brouillon de B');
      fixture.detectChanges();

      component.selectWorkspace(summary);
      expect(component.draft()).toBe('vérifie les logs');
      component.selectWorkspace(other);
      expect(component.draft()).toBe('brouillon de B');
    });

    it('un brouillon envoyé (vidé) ne revient pas', () => {
      setup();
      component.selectWorkspace(summary);
      component.draft.set('éphémère');
      fixture.detectChanges();
      component.draft.set('');
      fixture.detectChanges();

      component.selectWorkspace(other);
      component.selectWorkspace(summary);

      expect(component.draft()).toBe('');
    });

    it('première ouverture : une phrase déjà déposée (brouillon Radar, lien) garde la priorité', () => {
      setup();
      component.activeWorkspaceId.set(null);
      component.draft.set('phrase déposée');

      component.selectWorkspace(other);

      expect(component.draft()).toBe('phrase déposée');
    });

    it('un tour en cours sur A n\'est pas interrompu par la bascule, et on s\'y rebranche au retour', () => {
      setup();
      component.selectWorkspace(summary);
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.and.returnValue(new Promise<void>(() => undefined));
      component.draft.set('lance les tests');
      component.send();
      expect(component.submitting()).toBeTrue();

      component.selectWorkspace(other);
      service.attachTurn.calls.reset();
      service.getTurnState.calls.reset();
      component.selectWorkspace(summary);

      expect(service.interruptChat).not.toHaveBeenCalled();
      expect(service.interruptAgentSession).not.toHaveBeenCalled();
      const reattached = service.getTurnState.calls.allArgs().some((args) => args[0] === 'w1')
        || service.attachTurn.calls.allArgs().some((args) => args[0] === 'w1');
      expect(reattached).toBeTrue();
    });
  });

  // F-294 / SF-294-02 — le sélecteur de sujets : Ctrl/⌘+K, Alt+1…3, bascule par l'adresse.
  describe('sélecteur de sujets (F-294 / SF-294-02)', () => {
    const other: WorkspaceSummary = {
      id: 'w9', name: 'autre', createdAt: '2026-10-16T00:00:00Z', source: 'ARCHIVE', gitRepo: null,
    };
    const payload = btoa(JSON.stringify({ sub: 'u-294', role: 'USER' })).replace(/=+$/, '');

    function setupSwitch(): jasmine.Spy {
      localStorage.setItem('cg_token', `h.${payload}.s`);
      setup();
      (service as unknown as { runnerHostsOverview: jasmine.Spy }).runnerHostsOverview =
        jasmine.createSpy('runnerHostsOverview').and.returnValue(of([]));
      component.workspaces.set([summary, other]);
      return spyOn(TestBed.inject(Router), 'navigate').and.returnValue(Promise.resolve(true));
    }

    afterEach(() => {
      localStorage.removeItem('cg_token');
      Object.keys(localStorage).filter((k) => k.startsWith('cg.subjects.')).forEach((k) => localStorage.removeItem(k));
      Object.keys(sessionStorage).filter((k) => k.startsWith('cg.subjects.')).forEach((k) => sessionStorage.removeItem(k));
    });

    const press = (init: KeyboardEventInit) => {
      const event = new KeyboardEvent('keydown', { bubbles: true, cancelable: true, ...init });
      document.dispatchEvent(event);
      return event;
    };

    it('Ctrl+K ouvre le sélecteur ; le sujet choisi s\'ouvre par l\'adresse', () => {
      const navigate = setupSwitch();
      component.selectWorkspace(summary);
      dialog.open.and.returnValue({ afterClosed: () => of('w9') } as never);

      const event = press({ key: 'k', ctrlKey: true });

      expect(event.defaultPrevented).toBeTrue();
      expect(dialog.open.calls.mostRecent().args[0]).toBe(SubjectSwitcherDialogComponent);
      const data = dialog.open.calls.mostRecent().args[1]?.data as SubjectSwitcherData;
      expect(data.currentId).toBe('w1');
      expect(data.workspaces.map((w) => w.id)).toEqual(['w1', 'w9']);
      expect(navigate).toHaveBeenCalledWith(['/atelier', 'w9']);
    });

    it('⌘K aussi ; fermé sans choix : rien ne bouge', () => {
      const navigate = setupSwitch();
      component.selectWorkspace(summary);
      dialog.open.and.returnValue({ afterClosed: () => of(undefined) } as never);

      press({ key: 'K', metaKey: true });

      expect(dialog.open).toHaveBeenCalled();
      expect(navigate).not.toHaveBeenCalled();
    });

    it('Alt+1 rouvre le sujet précédent (ordre des récents, par compte)', () => {
      const navigate = setupSwitch();
      component.selectWorkspace(summary);
      component.selectWorkspace(other);

      const event = press({ key: '1', code: 'Digit1', altKey: true });

      expect(event.defaultPrevented).toBeTrue();
      expect(navigate).toHaveBeenCalledWith(['/atelier', 'w1']);
    });

    it('Alt+2 sans deuxième récent : le geste est laissé au navigateur', () => {
      const navigate = setupSwitch();
      component.selectWorkspace(summary);
      component.selectWorkspace(other);

      const event = press({ key: '2', code: 'Digit2', altKey: true });

      expect(event.defaultPrevented).toBeFalse();
      expect(navigate).not.toHaveBeenCalled();
    });

    it('sans sujet affiché, les raccourcis ne font rien', () => {
      setupSwitch();
      component.activeWorkspaceId.set(null);

      const event = press({ key: 'k', ctrlKey: true });

      expect(event.defaultPrevented).toBeFalse();
      expect(dialog.open).not.toHaveBeenCalled();
    });
  });

  // F-198 / SF-198-02 — revenir sur un sujet : l'écran est l'état serveur, sans F5.
  describe('revenir sur un sujet (F-198 / SF-198-02)', () => {
    const other: WorkspaceSummary = {
      id: 'w9', name: 'autre', createdAt: '2026-10-16T00:00:00Z', source: 'ARCHIVE', gitRepo: null,
    };
    const msg = (id: string, content: string): AtelierMessage =>
      ({ id, role: 'ASSISTANT', content, createdAt: '2026-10-16T00:00:00Z' }) as AtelierMessage;

    /** Capture les handlers de chaque rebranchement, par sujet. */
    function captureAttaches(): Map<string, AtelierStreamHandlers[]> {
      const byId = new Map<string, AtelierStreamHandlers[]>();
      service.attachTurn.and.callFake((id, _cursor, given) => {
        byId.set(id, [...(byId.get(id) ?? []), given]);
        return new AbortController();
      });
      return byId;
    }

    const historyCalls = (id: string): number =>
      service.getHistory.calls.allArgs().filter(([given]) => given === id).length;

    it('va-et-vient A↔B pendant un tour de A : B au repos, retour sur A rattaché au tour vivant', () => {
      setup();
      const attaches = captureAttaches();
      service.getHistory.and.callFake((id: string) =>
        of([msg(`${id}-1`, id === 'w1' ? 'fil de A' : 'fil de B')]));

      component.selectWorkspace(summary);
      attaches.get('w1')![0].onAttached?.({ turnId: 't1', cursor: 3, startedAt: Date.now() - 5_000 });
      expect(component.submitting()).toBeTrue();

      component.selectWorkspace(other);
      attaches.get('w9')![0].onIdle?.();
      expect(component.submitting()).toBeFalse();
      expect(component.execStreaming()).toBeNull();
      expect(component.messages().map((m) => m.content)).toEqual(['fil de B']);

      component.selectWorkspace(summary);
      const back = attaches.get('w1')![1];
      expect(service.attachTurn.calls.mostRecent().args.slice(0, 2)).toEqual(['w1', 0]);
      back.onAttached?.({ turnId: 't1', cursor: 3, startedAt: Date.now() - 20_000 });
      expect(component.submitting()).toBeTrue();
      expect(component.messages().map((m) => m.content)).toEqual(['fil de A']);

      service.getHistory.and.returnValue(of([msg('w1-1', 'fil de A'), msg('w1-2', 'réponse de A')]));
      back.onDone({ reply: 'réponse de A', actions: [], messageId: 'w1-2' });

      expect(component.submitting()).toBeFalse();
      expect(component.messages().map((m) => m.content)).toEqual(['fil de A', 'réponse de A']);
    });

    it('le tour de A s\'est fini pendant l\'absence : au retour, le fil est relu une fois', () => {
      setup();
      const attaches = captureAttaches();
      component.selectWorkspace(summary);
      component.selectWorkspace(other);
      // L'historique lu à l'ouverture précède la fin du tour : il est encore sans la réponse.
      service.getHistory.and.returnValue(of([msg('a1', 'question')]));
      component.selectWorkspace(summary);
      expect(component.messages().map((m) => m.content)).toEqual(['question']);
      const before = historyCalls('w1');

      service.getHistory.and.returnValue(of([msg('a1', 'question'), msg('a2', 'réponse finie')]));
      attaches.get('w1')![1].onIdle?.();

      expect(historyCalls('w1')).toBe(before + 1);
      expect(component.messages().map((m) => m.content)).toEqual(['question', 'réponse finie']);

      attaches.get('w1')![1].onIdle?.();
      expect(historyCalls('w1')).withContext('une seule relecture par ouverture').toBe(before + 1);
    });

    it('l\'idle du rebranchement de A, arrivé après B, ne relit ni n\'écrit rien', () => {
      setup();
      const attaches = captureAttaches();
      component.selectWorkspace(summary);
      service.getHistory.and.returnValue(of([msg('b1', 'fil de B')]));
      component.selectWorkspace(other);
      const before = historyCalls('w1');

      attaches.get('w1')![0].onIdle?.();

      expect(historyCalls('w1')).toBe(before);
      expect(component.messages().map((m) => m.content)).toEqual(['fil de B']);
    });

    it('un tour vivant au retour : pas de relecture sur idle, c\'est sa fin qui relit le fil', () => {
      setup();
      const attaches = captureAttaches();
      component.selectWorkspace(summary);
      const handlers = attaches.get('w1')![0];
      handlers.onAttached?.({ turnId: 't1', cursor: 1, startedAt: Date.now() });
      const before = historyCalls('w1');

      handlers.onIdle?.();

      expect(historyCalls('w1')).toBe(before);
    });
  });

  describe('aperçu vivant (F-76)', () => {
    it('dit qu’il attend une autorisation, dès qu’il l’affiche', () => {
      setup();
      component.selectWorkspace(summary);
      fixture.detectChanges();
      const live = TestBed.inject(LiveTerminalService);
      const report = spyOn(live, 'report');

      component.pendingConfirmation.set({
        toolUseId: 'call-1',
        tool: 'bash',
        detail: 'rm -rf build',
        source: 'LOCAL_MACHINE',
        answering: false,
        denying: false,
        reason: '',
        deadline: null,
        timeoutMs: null,
      });
      fixture.detectChanges();

      expect(report).toHaveBeenCalled();
      const preview = report.calls.mostRecent().args[0];
      expect(preview.activity).toBe('AWAITING_APPROVAL');
      expect(preview.activityDetail).toBe('rm -rf build');
    });
  });

  // ------------------------------------------- F-89 / SF-89-04 : un terminal Teams sans droit le dit

  describe('terminal Teams sans droit (F-89 / SF-89-04)', () => {
    function openTerminal(teamsTerminal: boolean): void {
      // Le détail relu à l'ouverture doit porter la marque, sinon il l'écrase aussitôt.
      service.getWorkspace.and.returnValue(of({ ...detail, teamsTerminal }));
      component.activeWorkspaceId.set('w1');
      component.activeDetail.set({ ...detail, teamsTerminal });
      // Effet de composant : il se joue avec la détection de changements.
      fixture.detectChanges();
    }

    it('un terminal Teams dont le droit est fermé lève le signal du bandeau', () => {
      setup();
      service.teamsAccess.and.returnValue(of({ entitled: false }));

      openTerminal(true);

      expect(service.teamsAccess).toHaveBeenCalled();
      expect(component.teamsOptionInactive()).toBeTrue();
    });

    it('avec le droit, aucun bandeau', () => {
      setup();
      service.teamsAccess.and.returnValue(of({ entitled: true }));

      openTerminal(true);

      expect(component.teamsOptionInactive()).toBeFalse();
    });

    it('un terminal de projet ne demande même pas le droit Teams', () => {
      setup();
      openTerminal(false);

      expect(service.teamsAccess).not.toHaveBeenCalled();
      expect(component.teamsOptionInactive()).toBeFalse();
    });

    it('une erreur d\'appel n\'affirme aucun refus', () => {
      setup();
      service.teamsAccess.and.returnValue(throwError(() => new Error('réseau')));

      openTerminal(true);

      expect(component.teamsOptionInactive()).toBeFalse();
    });
  });

  it('n\'offre plus « Nouveau projet » à la racine', () => {
    setup();
    fixture.detectChanges();

    // Ce bouton ne posait pas la mauvaise question : il la posait dans le MAUVAIS ORDRE. On
    // créait un projet en croyant déclarer un client, puis on redemandait un poste.
    expect((fixture.nativeElement as HTMLElement).textContent).not.toContain('Nouveau projet');
    expect((fixture.nativeElement as HTMLElement).querySelector('.zip-input')).toBeNull();
  });

  it('mène à l\'accueil de la Forge, où vivent les deux gestes', () => {
    setup();
    fixture.detectChanges();
    const link = (fixture.nativeElement as HTMLElement)
      .querySelector('.sidebar-header a[href]') as HTMLAnchorElement;

    expect(link?.textContent).toContain('Connecter un poste');
    expect(link?.getAttribute('href')).toBe('/forge');
  });

  it('dit le nouvel ordre quand la liste est vide : le poste, PUIS les projets', () => {
    setup();
    component.workspaces.set([]);
    fixture.detectChanges();
    const empty = (fixture.nativeElement as HTMLElement)
      .querySelector('.sidebar-empty') as HTMLElement;

    expect(empty.textContent).toContain('Connectez d\'abord un poste');
    expect(empty.textContent).toContain('Hébergé');
  });

  it('conduit le guide d\'accueil vers la Forge, et non vers l\'ancien parcours', () => {
    setup();
    const router = TestBed.inject(Router);
    const navigate = spyOn(router, 'navigate');

    component.guideCreateProject();

    expect(navigate).toHaveBeenCalledWith(['/forge']);
  });

  // ------------------------------------------------ appartenance dans la liste (F-49 / SF-49-03)

  it('ÉCRIT le nom du poste et pose sa pastille sur un projet rattaché', () => {
    setup();
    component.workspaces.set([{ ...summary, hostName: 'Poste CAGIP' }]);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;

    expect(root.querySelector('.workspace-belonging .host-badge__name')?.textContent?.trim())
      .toBe('Poste CAGIP');
    expect((root.querySelector('.host-badge__mark') as HTMLElement).textContent?.trim())
      .toBe('PC');
  });

  it('n\'affiche RIEN pour un projet non rattaché — jamais « aucun poste »', () => {
    setup();
    component.workspaces.set([{ ...summary, hostName: null }]);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;

    expect(root.querySelector('.host-badge')).toBeNull();
    expect(root.textContent).not.toContain('Aucun poste');
  });

  // ---------------------------------- le client courant suit le terminal ouvert (F-199 / SF-199-01)

  it('ouvrir le terminal d\'un client en fait le client courant, et le fil d\'Ariane y mène aussitôt', () => {
    setup();
    const current = TestBed.inject(CurrentClientService);
    const cagip: WorkspaceSummary = { ...summary, hostName: 'CAGIP', hostId: 'h-cagip' };
    const edenred: WorkspaceSummary = { ...summary, id: 'w2', name: 'api', hostName: 'EDENRED', hostId: 'h-edenred' };
    component.workspaces.set([cagip, edenred]);

    component.selectWorkspace(cagip);
    fixture.detectChanges();
    expect(current.ref()).toBe('h-cagip');

    component.selectWorkspace(edenred);
    fixture.detectChanges();
    // Sans attendre le détail du projet : le résumé suffit.
    expect(component.activeHostId()).toBe('h-edenred');
    expect(current.ref()).toBe('h-edenred');
  });

  it('un terminal sans poste met « Hébergé » en client courant ; un poste encore inconnu efface l\'ancien', () => {
    setup();
    const current = TestBed.inject(CurrentClientService);
    current.set('h-cagip');
    const heberge: WorkspaceSummary = { ...summary, hostName: null, hostId: null };
    const ancien: WorkspaceSummary = { ...summary, id: 'w3', name: 'ancien', hostName: 'FREE' };
    component.workspaces.set([heberge, ancien]);

    component.selectWorkspace(heberge);
    fixture.detectChanges();
    expect(current.ref()).toBe('heberge');

    component.selectWorkspace(ancien);
    fixture.detectChanges();
    expect(current.ref()).toBeNull();
  });

  it('donne au terminal le poste du projet ouvert', () => {
    setup();
    component.workspaces.set([{ ...summary, hostName: 'Poste CAGIP' }]);
    component.activeWorkspaceId.set('w1');

    expect(component.activeHostName()).toBe('Poste CAGIP');
  });

  it('n\'annonce aucun poste quand le projet ouvert n\'est rattaché à rien', () => {
    setup();
    component.workspaces.set([{ ...summary, hostName: null }]);
    component.activeWorkspaceId.set('w1');

    expect(component.activeHostName()).toBeNull();
  });

  // ------------------------------------------------ nouveau départ visible (F-117 / SF-117-03)

  it('« Nouveau départ » appelle le service et remet la taille du fil à zéro', () => {
    setup();
    service.restartThread.and.returnValue(
      of({ turns: 0, lastMessageAt: null, threadStartedAt: '2026-09-14T00:00:00Z',
        foldedTurns: 12, prompt: 'NONE' as const }),
    );
    component.activeWorkspaceId.set('w1');
    component.resumeTurns.set(60);

    component.restartThread();

    expect(service.restartThread).toHaveBeenCalledWith('w1');
    expect(component.resumeTurns()).toBe(0);
    // F-117 / SF-117-06 : tout le fil est désormais replié derrière « Voir l'historique ».
    expect(component.resumeFoldedTurns()).toBe(12);
    // Sans bilan dans la réponse, aucun panneau : le geste est exactement celui d'avant.
    expect(component.bilanReport()).toBeNull();
  });

  it('« Nouveau départ » annonce le repli de l\'historique, sans plus dire « reste affichée »', () => {
    setup();
    service.restartThread.and.returnValue(
      of({ turns: 0, lastMessageAt: null, threadStartedAt: '2026-09-14T00:00:00Z',
        foldedTurns: 3, prompt: 'NONE' as const }),
    );
    component.activeWorkspaceId.set('w1');

    component.restartThread();

    const message = snackBar.open.calls.mostRecent().args[0] as string;
    expect(message).toContain('Voir l\'historique');
    expect(message).not.toContain('reste affichée');
  });

  // ------------------------------------------ le bilan de session (F-155 / SF-155-07)

  it('« Nouveau départ » ouvre le bilan quand la réponse en porte un', () => {
    setup();
    service.restartThread.and.returnValue(
      of({
        turns: 0,
        lastMessageAt: null,
        threadStartedAt: '2026-09-26T01:27:47Z',
        prompt: 'NONE' as const,
        bilan: 'AUTOMATIQUE',
        bilanReport: {
          kept: true,
          workspaceName: 'agenor',
          turns: 113,
          elapsedMinutes: 936,
          costEur: 152.58,
          cacheShare: 86,
          toolCalls: 412,
          failedTools: 31,
          filesWritten: 47,
          model: 'claude-opus-5',
          discarded: 1,
          suggestions: [],
        },
      }),
    );
    component.activeWorkspaceId.set('w1');

    component.restartThread();

    // C'EST LE DÉFAUT DU 2026-09-26 : le serveur envoyait déjà de quoi afficher un bilan, et
    // l'écran le jetait. Le PO a coupé le contexte d'une session à 152,58 € et n'a rien vu.
    expect(component.bilanReport()?.costEur).toBe(152.58);
    expect(component.bilanReport()?.turns).toBe(113);

    component.closeBilan();
    expect(component.bilanReport()).toBeNull();
  });

  // ------------------------------------------------ état de mission (F-60 / SF-60-02)

  it('écrit l’état de mission d’un projet dont la mission n’avance pas', () => {
    setup();
    component.workspaces.set([
      { ...summary, hostName: 'Poste CAGIP', hostMissionStatus: 'PENDING' },
    ]);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;

    expect(root.querySelector('.workspace-belonging app-mission-badge')).not.toBeNull();
    expect(root.textContent).toContain('En attente');
  });

  it('reste silencieux sur une mission en cours — c’est la norme, pas une information', () => {
    // Ici on travaille : répéter « En cours » sur chaque ligne serait du bruit. L'absence n'est
    // pas ambiguë, puisque /postes écrit toujours les trois états.
    setup();
    component.workspaces.set([
      { ...summary, hostName: 'Poste CAGIP', hostMissionStatus: 'ACTIVE' },
    ]);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;

    expect(root.querySelector('app-mission-badge')).toBeNull();
    expect(root.textContent).not.toContain('En cours');
  });

  it('n’écrit aucun état pour un projet non rattaché', () => {
    setup();
    component.workspaces.set([{ ...summary, hostName: null, hostMissionStatus: null }]);
    fixture.detectChanges();

    expect((fixture.nativeElement as HTMLElement).querySelector('app-mission-badge')).toBeNull();
    expect(component.missionToShow(null)).toBeNull();
  });

  it('donne au terminal l’état de mission du projet ouvert, sauf quand il est en cours', () => {
    setup();
    component.workspaces.set([
      { ...summary, hostName: 'Poste CAGIP', hostMissionStatus: 'CLOSED' },
    ]);
    component.activeWorkspaceId.set('w1');
    expect(component.activeHostMission()).toBe('CLOSED');

    component.workspaces.set([
      { ...summary, hostName: 'Poste CAGIP', hostMissionStatus: 'ACTIVE' },
    ]);
    expect(component.activeHostMission()).toBeNull();
  });

  it('loads the workspace list on init', () => {
    setup();
    expect(service.listWorkspaces).toHaveBeenCalled();
    expect(component.workspaces()).toEqual([summary]);
  });

  it('affiche le panneau d\'upsell (sans snackbar) sur un 403 atelier_forbidden', () => {
    service = jasmine.createSpyObj<AtelierService>('AtelierService', [
      'createWorkspace',
      'createGitWorkspace',
      'pushBranch',
      'createPullRequest',
      'listWorkspaces',
      'getWorkspace',
      'getEngine',
      'getFile',
      'writeFile',
      'importLibrary',
      'chat',
      'streamChat',
      'attachTurn',
      'getTurnState',
      'getHistory',
      'getLanes',
      'getResume',
      'restartThread',
    ]);
    apiKeyService = jasmine.createSpyObj<ApiKeyService>('ApiKeyService', ['getStatus']);
    apiKeyService.getStatus.and.returnValue(of(hostedStatus));
    snackBar = jasmine.createSpyObj<MatSnackBar>('MatSnackBar', ['open']);
    service.listWorkspaces.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 403,
            error: { error: 'atelier_forbidden', message: 'Réservé à l\'offre Gold.' },
          }),
      ),
    );

    TestBed.configureTestingModule({
      imports: [AtelierComponent],
      providers: [
        provideNoopAnimations(),
        // F-70 / SF-70-01 : l'écran prend une place au registre des terminaux vivants.
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AtelierService, useValue: service },
        { provide: ApiKeyService, useValue: apiKeyService },
        { provide: MatSnackBar, useValue: snackBar },
      ],
    });
    fixture = TestBed.createComponent(AtelierComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();

    expect(component.accessDenied()).toBeTrue();
    expect(snackBar.open).not.toHaveBeenCalled();
    // Le statut de clé n'est pas interrogé quand l'accès est refusé.
    expect(apiKeyService.getStatus).not.toHaveBeenCalled();

    // F-40 : le droit n'est plus un plan. L'écran de refus est le point exact où la falaise ×8 se
    // rencontrait — il doit proposer les DEUX chemins, l'option d'abord, et ne plus dire « réservé ».
    const text: string = fixture.nativeElement.textContent;
    expect(text).not.toContain("réservé à l'offre Gold");
    expect(text).toContain("Ajouter l'option Forge");
    expect(text).toContain("Voir l'offre Gold");
    expect(text).toContain('quota de tokens');
    // F-85 / SF-85-04 : la TROISIÈME sortie, celle qu'aucun de ces deux chemins ne nommait — un
    // code déjà reçu, et personne ne disait où le saisir. Les deux chemins d'achat de F-40 sont
    // intacts ; ce qui s'ajoute ne remplace rien.
    expect(text).toContain("code d'accès");
    expect(text).toContain('Où saisir mon code');
  });

  it("conduit à la SECTION du code, pas seulement à la page de facturation (SF-85-04)", () => {
    setup();
    const router = TestBed.inject(Router);
    const navigate = spyOn(router, 'navigate');

    component.goToAccessCode();

    expect(navigate).toHaveBeenCalledWith(['/billing'], { fragment: 'code-acces' });
  });

  it('charge le mode d\'exécution après un accès accordé et détecte BYOK', () => {
    setup();
    apiKeyService.getStatus.and.returnValue(of(byokStatus));
    // Recharge explicite pour appliquer le statut BYOK.
    (component as unknown as { loadProviderMode: () => void }).loadProviderMode();

    expect(component.accessDenied()).toBeFalse();
    expect(apiKeyService.getStatus).toHaveBeenCalled();
    expect(component.providerMode()).toBe('BYOK');
    expect(component.maskedKey()).toBe('sk-…a1b2');
  });

  it('reste en mode Hosted par défaut quand aucune clé n\'est présente', () => {
    setup();
    expect(apiKeyService.getStatus).toHaveBeenCalled();
    expect(component.providerMode()).toBe('HOSTED');
    expect(component.maskedKey()).toBeNull();
  });

  it('sur une 500, montre le message d\'erreur sans passer en upsell', () => {
    service = jasmine.createSpyObj<AtelierService>('AtelierService', [
      'createWorkspace',
      'createGitWorkspace',
      'pushBranch',
      'createPullRequest',
      'listWorkspaces',
      'getWorkspace',
      'getEngine',
      'getFile',
      'writeFile',
      'importLibrary',
      'chat',
      'streamChat',
      'attachTurn',
      'getTurnState',
      'getHistory',
      'getLanes',
      'getResume',
      'restartThread',
    ]);
    apiKeyService = jasmine.createSpyObj<ApiKeyService>('ApiKeyService', ['getStatus']);
    apiKeyService.getStatus.and.returnValue(of(hostedStatus));
    snackBar = jasmine.createSpyObj<MatSnackBar>('MatSnackBar', ['open']);
    service.listWorkspaces.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 500 })),
    );

    TestBed.configureTestingModule({
      imports: [AtelierComponent],
      providers: [
        provideNoopAnimations(),
        // F-70 / SF-70-01 : l'écran prend une place au registre des terminaux vivants.
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AtelierService, useValue: service },
        { provide: ApiKeyService, useValue: apiKeyService },
        { provide: MatSnackBar, useValue: snackBar },
      ],
    });
    fixture = TestBed.createComponent(AtelierComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();

    expect(component.accessDenied()).toBeFalse();
    expect(snackBar.open).toHaveBeenCalled();
  });

  it('notifies when the workspace list fails to load', () => {
    service = jasmine.createSpyObj<AtelierService>('AtelierService', [
      'createWorkspace',
      'createGitWorkspace',
      'pushBranch',
      'createPullRequest',
      'listWorkspaces',
      'getWorkspace',
      'getEngine',
      'getFile',
      'writeFile',
      'importLibrary',
      'chat',
      'streamChat',
      'attachTurn',
      'getTurnState',
      'getHistory',
      'getLanes',
      'getResume',
      'restartThread',
    ]);
    apiKeyService = jasmine.createSpyObj<ApiKeyService>('ApiKeyService', ['getStatus']);
    apiKeyService.getStatus.and.returnValue(of(hostedStatus));
    snackBar = jasmine.createSpyObj<MatSnackBar>('MatSnackBar', ['open']);
    service.listWorkspaces.and.returnValue(throwError(() => new Error('boom')));

    TestBed.configureTestingModule({
      imports: [AtelierComponent],
      providers: [
        provideNoopAnimations(),
        // F-70 / SF-70-01 : l'écran prend une place au registre des terminaux vivants.
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AtelierService, useValue: service },
        { provide: ApiKeyService, useValue: apiKeyService },
        { provide: MatSnackBar, useValue: snackBar },
      ],
    });
    fixture = TestBed.createComponent(AtelierComponent);
    fixture.detectChanges();

    expect(snackBar.open).toHaveBeenCalled();
  });

  // L'IMPORT D'ARCHIVE A QUITTÉ CET ÉCRAN (F-72 / SF-72-04) : il vit sur la carte « Hébergé » de
  // l'accueil de la Forge, et ses tests avec lui (`postes.component.spec.ts`). Le bouton
  // « Nouveau projet » qui le portait faisait partir du PROJET au lieu du poste.

  it('loads history and tree when a workspace is selected', () => {
    setup();
    const history: AtelierMessage[] = [
      { id: 'm1', role: 'USER', content: 'Salut', createdAt: '2026-07-11T00:00:00Z' },
    ];
    service.getHistory.and.returnValue(of(history));
    service.getResume.and.returnValue(
      of({ turns: 0, lastMessageAt: null, threadStartedAt: null, prompt: 'NONE' as const }),
    );

    component.selectWorkspace(summary);

    expect(service.getHistory).toHaveBeenCalledWith('w1', null);
    expect(service.getWorkspace).toHaveBeenCalledWith('w1');
    expect(component.messages().length).toBe(1);
    expect(component.tree()).toEqual(['src/main.ts']);
  });

  it('F-221 : l\'écran suit le fil du chantier au focus et s\'ouvre en split si un autre chantier est actif', () => {
    setup();
    localStorage.removeItem('cg.atelier.panes.v2.w1');
    service.getResume.and.returnValue(
      of({ turns: 0, lastMessageAt: null, threadStartedAt: null, prompt: 'NONE' as const }),
    );
    service.getLanes.and.returnValue(of({ lanes: [
      { chantier: 7, live: true, autonomy: false, startedAt: 1 },
      { chantier: 8, live: false, autonomy: true, startedAt: 2 },
    ] }));
    component.selectWorkspace(summary);
    service.getHistory.calls.reset();

    component.onFocusChantierChange(7);

    expect(component.chatLane()).toBe(7);
    expect(service.getHistory).toHaveBeenCalledWith('w1', 7);
    expect(service.attachTurn.calls.mostRecent().args[3]).toBe(7);
    expect(component.splitPane()).toEqual({ chantier: 8, autonomous: true });

    component.closeRightPane();
    component.onFocusChantierChange(7);
    expect(component.splitPane()).withContext('un volet refermé ne revient pas tout seul').toBeNull();
    localStorage.removeItem('cg.atelier.panes.v2.w1');
  });

  describe('F-246 / SF-246-01 — chaque chantier garde son volet', () => {
    let journeyApi: JourneyService;
    let focus: jasmine.Spy;

    function arrive(lanes: { chantier: number; live: boolean; autonomy: boolean; startedAt: number }[],
                    focusNumber = 10): void {
      setup();
      service.getResume.and.returnValue(
        of({ turns: 0, lastMessageAt: null, threadStartedAt: null, prompt: 'NONE' as const }),
      );
      service.getLanes.and.returnValue(of({ lanes }));
      journeyApi = TestBed.inject(JourneyService);
      focus = spyOn(journeyApi, 'focus').and.returnValue(of({} as never as SubjectJourney));
      component.selectWorkspace(summary);
      component.onPaneChantiers([9, 10, 11].map((n) => openChantier(n, n === focusNumber)));
      component.onFocusChantierChange(focusNumber);
    }

    function openChantier(number: number, isFocus = false): OpenChantier {
      return { number, title: `Titre ${number}`, openedAt: null, phase: 'EXECUTION', phaseLabel: 'Exécution',
        focus: isFocus, planVersion: 1, validatedVersion: 1, awaitingValidation: false, diagnosisPending: false,
        closeProposed: false, executing: true, done: 0, total: 3 };
    }

    const both = [
      { chantier: 10, live: true, autonomy: false, startedAt: 1 },
      { chantier: 11, live: true, autonomy: false, startedAt: 2 },
    ];

    beforeEach(() => localStorage.removeItem('cg.atelier.panes.v2.w1'));
    afterEach(() => localStorage.removeItem('cg.atelier.panes.v2.w1'));

    it('F-295 : arrivée sans tour dans le fil du focus — la gauche montre le fil du sujet', () => {
      arrive([]);

      expect(component.paneLayout()).toEqual({ left: null, right: null });
      expect(component.chatLane()).toBeNull();
      expect(focus).not.toHaveBeenCalled();
    });

    it('F-295 : un chantier ouvert pendant la session vient à gauche ; un focus déjà connu ne bouge rien', () => {
      arrive([]);

      component.onFocusChantierChange(9);
      expect(component.paneLayout()).withContext('9 est déjà connu').toEqual({ left: null, right: null });

      component.onFocusChantierChange(12);
      expect(component.paneLayout()).toEqual({ left: 12, right: null });
      expect(component.chatLane()).toBe(12);
    });

    it('10 à gauche, 11 à droite ; le focus du serveur qui bouge ne déplace rien', () => {
      arrive(both);
      expect(component.paneLayout()).toEqual({ left: 10, right: 11 });

      component.onFocusChantierChange(9);

      expect(component.paneLayout()).toEqual({ left: 10, right: 11 });
      expect(component.chatLane()).toBe(10);
    });

    it('F-274 : le fil du sujet d\'un clic à gauche ; le focus du serveur ne l\'en chasse pas ; un chantier le remplace', () => {
      arrive(both);
      service.getHistory.calls.reset();

      component.onCommonShown();

      expect(component.paneLayout()).toEqual({ left: null, right: 11 });
      expect(component.chatLane()).toBeNull();
      expect(component.commonPinned()).toBeTrue();
      expect(service.getHistory).toHaveBeenCalledWith('w1', null);
      expect(focus).not.toHaveBeenCalled();

      component.onFocusChantierChange(10);
      expect(component.paneLayout()).withContext('le fil du sujet reste épinglé').toEqual({ left: null, right: 11 });

      component.onPanePlaced({ number: 9, side: 'left' });
      expect(component.paneLayout()).toEqual({ left: 9, right: 11 });
      expect(component.commonPinned()).toBeFalse();
    });

    it('ouvrir 9 à gauche : 11 reste à droite, le fil de gauche devient celui de 9, le focus suit', () => {
      arrive(both);
      service.getHistory.calls.reset();

      component.onShowChantier(9, 'left');

      expect(component.paneLayout()).toEqual({ left: 9, right: 11 });
      expect(component.chatLane()).toBe(9);
      expect(service.getHistory).toHaveBeenCalledWith('w1', 9);
      expect(focus).toHaveBeenCalledWith('w1', 9);
    });

    it('« Basculer » dans le volet de droite : le chantier vient À DROITE, la gauche ne bouge pas', () => {
      arrive(both);

      component.onShowChantier(9, 'right');

      expect(component.paneLayout()).toEqual({ left: 10, right: 9 });
      expect(focus).not.toHaveBeenCalled();
    });

    it('fermer la droite puis rouvrir le même chantier depuis la carte', () => {
      arrive(both);

      component.closeRightPane();
      expect(component.splitPane()).toBeNull();
      component.onPanePlaced({ number: 11, side: 'right' });

      expect(component.paneLayout()).toEqual({ left: 10, right: 11 });
    });

    it('fermer la gauche : 11 reste seul ; 10 se rouvre à droite', () => {
      arrive(both);

      component.closeLeftPane();
      expect(component.paneLayout()).toEqual({ left: 11, right: null });
      expect(component.chatLane()).toBe(11);
      component.onPanePlaced({ number: 10, side: 'right' });

      expect(component.paneLayout()).toEqual({ left: 11, right: 10 });
    });

    it('échanger les volets pendant un tour : chaque fil suit son chantier', () => {
      arrive(both);
      service.attachTurn.calls.reset();

      component.onPanePlaced({ number: 10, side: 'right' });

      expect(component.paneLayout()).toEqual({ left: 11, right: 10 });
      expect(service.attachTurn.calls.mostRecent().args[3]).withContext('la gauche rejoint le tour de 11').toBe(11);
    });

    it('rechargement : la disposition revient telle quelle, même chantier inactif et focus déplacé', () => {
      arrive(both);
      component.onShowChantier(9, 'left');
      expect(component.paneLayout()).toEqual({ left: 9, right: 11 });

      // Recharger = repartir d'un écran vierge sur ce sujet (la disposition ne vit plus que sur l'appareil).
      component.selectWorkspace({ ...summary, id: 'w9' });
      service.getLanes.and.returnValue(of({ lanes: [] }));
      component.selectWorkspace(summary);
      component.onPaneChantiers([9, 10, 11, 12].map((n) => openChantier(n, n === 12)));
      component.onFocusChantierChange(12);

      expect(component.paneLayout()).toEqual({ left: 9, right: 11 });
      expect(component.chatLane()).toBe(9);
    });

    it('un chantier clos quitte son volet ; les autres ne bougent pas', () => {
      arrive(both);

      component.onPaneChantiers([openChantier(9), openChantier(10, true)]);

      expect(component.paneLayout()).toEqual({ left: 10, right: null });
    });

    it('un autre sujet repart de SA disposition, jamais celle du sujet quitté', () => {
      arrive(both);
      component.selectWorkspace({ ...summary, id: 'w9' });

      expect(component.paneLayout()).toEqual({ left: null, right: null });
      expect(component.chatLane()).toBeNull();
      expect(localStorage.getItem('cg.atelier.panes.v2.w1')).toContain('"left":10');
    });

    it('« Ouvrir le chantier » depuis la gauche : il arrive à droite et sa reprise part dans SON fil', fakeAsync(() => {
      arrive([{ chantier: 10, live: true, autonomy: false, startedAt: 1 }]);
      expect(component.paneLayout()).toEqual({ left: 10, right: null });
      const pane = { sendText: jasmine.createSpy('sendText') };
      (component as unknown as { rightPaneView: unknown }).rightPaneView = pane;
      service.streamChat.calls.reset();

      component.onChantierOpened({ number: 12, message: '✓ Nouveau chantier ouvert — investigation lancée.' }, 'left');
      tick(1);

      expect(component.paneLayout()).toEqual({ left: 10, right: 12 });
      expect(pane.sendText).toHaveBeenCalledWith('✓ Nouveau chantier ouvert — investigation lancée.', 12);
      expect(service.streamChat).withContext('rien dans le fil de 10').not.toHaveBeenCalled();
    }));

    it('« Ouvrir le chantier » depuis la droite : il arrive à gauche, la reprise part dans le fil de gauche', () => {
      arrive(both);
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.and.returnValue(Promise.resolve());
      component.draft.set('mon brouillon');

      component.onChantierOpened({ number: 12, message: '✓ Nouveau chantier ouvert — investigation lancée.' }, 'right');

      expect(component.paneLayout()).toEqual({ left: 12, right: 11 });
      const call = service.streamChat.calls.mostRecent().args;
      expect(call[1]).toBe('✓ Nouveau chantier ouvert — investigation lancée.');
      expect(call[6]).withContext('fil du nouveau chantier').toBe(12);
      expect(component.draft()).withContext('le brouillon n\'est pas perdu').toBe('mon brouillon');
    });

    it('lancer un chantier en parallèle depuis la droite : il arrive à gauche, la droite ne bouge pas', () => {
      arrive(both);
      const autonomy = TestBed.inject(AutonomyService);
      spyOn(autonomy, 'board').and.returnValue(of({ running: 0, maxParallel: 4, chantiers: [{
        number: 9, title: null, run: null, estimate: null, preflight: { number: 9, ready: true, reasons: [] },
      }] }));
      spyOn(autonomy, 'launch').and.returnValue(of({} as never as import('../core/models/autonomy.models').AutonomyRun));
      dialog.open.and.returnValue({ afterClosed: () => of('launch') } as never);

      component.onParallelLaunch({ number: 9, mode: null, source: 'board' }, 'right');

      expect(component.paneLayout()).toEqual({ left: 9, right: 11 });
    });

    it('[Afficher ici] depuis une suite du volet de droite : le chantier vient à droite', () => {
      arrive(both);
      const autonomy = TestBed.inject(AutonomyService);
      spyOn(autonomy, 'board').and.returnValue(throwError(() => new Error('hors ligne')));
      dialog.open.and.returnValue({ afterClosed: () => of('switch') } as never);

      component.onParallelLaunch({ number: 9, mode: null, source: 'suite' }, 'right');

      expect(component.paneLayout()).toEqual({ left: 10, right: 9 });
    });
  });

  it('F-221 / SF-221-04 : « en parallèle » validé lance le chantier à droite, focus gardé, sans rien dire au chat', () => {
    setup();
    component.selectWorkspace(summary);
    const autonomy = TestBed.inject(AutonomyService);
    spyOn(autonomy, 'board').and.returnValue(of({ running: 0, maxParallel: 4, chantiers: [{
      number: 8, title: 'Bascule DNS', run: null, estimate: null,
      preflight: { number: 8, ready: false, reasons: [], advance: { possible: true, toolSteps: [1], remaining: [], label: null } },
    }] }));
    const launch = spyOn(autonomy, 'launch').and.returnValue(of({} as never as import('../core/models/autonomy.models').AutonomyRun));
    dialog.open.and.returnValue({ afterClosed: () => of('launch') } as never);
    service.getLanes.and.returnValue(of({ lanes: [{ chantier: 8, live: false, autonomy: true, startedAt: 1 }] }));
    service.streamChat.calls.reset();

    component.onParallelLaunch({ number: 8, mode: null, source: 'board' });

    expect(launch).toHaveBeenCalledWith('w1', 8, 'UNTIL_BLOCKED', true);
    expect(service.streamChat).not.toHaveBeenCalled();
    expect(component.splitPane()).toEqual({ chantier: 8, autonomous: true });
  });

  it('SF-226-03 : un lancement à côté réussi relit les fils actifs', () => {
    setup();
    component.selectWorkspace(summary);
    const autonomy = TestBed.inject(AutonomyService);
    spyOn(autonomy, 'board').and.returnValue(of({ running: 0, maxParallel: 4, chantiers: [{
      number: 8, title: null, run: null, estimate: null, preflight: { number: 8, ready: true, reasons: [] },
    }] }));
    spyOn(autonomy, 'launch').and.returnValue(of({} as never as import('../core/models/autonomy.models').AutonomyRun));
    dialog.open.and.returnValue({ afterClosed: () => of('launch') } as never);
    service.getLanes.and.returnValue(of({ lanes: [{ chantier: 8, live: false, autonomy: true, startedAt: 1 }] }));

    component.onParallelLaunch({ number: 8, mode: null, source: 'suggestion' });

    expect(component.activeLanes()).toEqual([8]);
  });

  it('SF-226-03 : 409 « tourne déjà » → message clair, suggestion masquée, fils actifs relus', () => {
    setup();
    component.selectWorkspace(summary);
    const autonomy = TestBed.inject(AutonomyService);
    spyOn(autonomy, 'board').and.returnValue(of({ running: 1, maxParallel: 4, chantiers: [{
      number: 8, title: null, run: null, estimate: null, preflight: { number: 8, ready: true, reasons: [] },
    }] }));
    spyOn(autonomy, 'launch').and.returnValue(throwError(() => new HttpErrorResponse({ status: 409,
      error: { code: 'autonomy_subject_busy', message: 'Le chantier 8 tourne déjà : une course à la fois par chantier.' } })));
    dialog.open.and.returnValue({ afterClosed: () => of('launch') } as never);
    service.getLanes.and.returnValue(of({ lanes: [{ chantier: 8, live: true, autonomy: false, startedAt: 1 }] }));
    const terminal = { dismissSuggestion: jasmine.createSpy('dismissSuggestion') };
    (component as unknown as { terminalView: unknown }).terminalView = terminal;
    snackBar.open.calls.reset();

    component.onParallelLaunch({ number: 8, mode: null, source: 'suggestion' });

    expect(terminal.dismissSuggestion).toHaveBeenCalledWith(8);
    expect(snackBar.open.calls.mostRecent().args[0]).toBe('Le chantier 8 tourne déjà : il s\'affiche à droite.');
    expect(component.activeLanes()).toEqual([8]);
    expect(component.splitPane()?.chantier).toBe(8);
  });

  it('SF-226-03 : la fin d’un tour relit les fils actifs, sans réévaluer le split', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onDone({ reply: 'Fait.', actions: [], messageId: 'm1' });
      return Promise.resolve();
    });
    service.getLanes.and.returnValue(of({ lanes: [
      { chantier: 3, live: false, autonomy: true, startedAt: 1 },
      { chantier: null, live: true, autonomy: false, startedAt: 2 },
    ] }));
    service.getLanes.calls.reset();

    component.draft.set('Lance le chantier 3');
    component.send();

    expect(service.getLanes).toHaveBeenCalledWith('w1');
    expect(component.activeLanes()).toEqual([3]);
    expect(component.splitPane()).withContext('le split ne bouge qu’au changement de focus').toBeNull();
  });

  it('streams a message: relays a step then replaces it with the final reply and refreshes the tree', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    // Boucle maison : c'est le moteur « ma machine » qui emprunte `chat/stream`
    // (F-39 / SF-39-08). Le moteur n'est plus un mode, il conditionne le chemin d'envoi.
    component.engine.set('LOCAL_MACHINE');
    // Le flux relaie une étape « read », un commentaire, puis la réponse finale.
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onAction({ type: 'read', path: 'src/main.ts' });
      handlers.onText('Je regarde le fichier…');
      handlers.onDone({
        reply: "C'est fait.",
        actions: [{ type: 'write', path: 'src/main.ts' }],
        messageId: 'm-assistant',
      });
      return Promise.resolve();
    });
    service.getWorkspace.calls.reset();

    component.draft.set('Modifie main.ts');
    component.send();

    // F-120 / SF-120-02 : le mode du tour est passé en 4e argument (défaut ACT).
    // F-169 / SF-169-02 : 6e argument = pièces jointes désignées (vide sans pièce jointe).
    expect(service.streamChat)
      .toHaveBeenCalledWith('w1', 'Modifie main.ts', jasmine.anything(), 'ACT', false, [], null, false,
        null, null, false, false);
    const messages = component.messages();
    expect(messages.length).toBe(2);
    expect(messages[0].role).toBe('USER');
    expect(messages[1].role).toBe('ASSISTANT');
    expect(messages[1].content).toBe("C'est fait.");
    expect(messages[1].actions.length).toBe(1);
    // Le tour « en cours » est effacé une fois la réponse finale reçue.
    expect(component.streaming()).toBeNull();
    expect(component.submitting()).toBeFalse();
    expect(component.draft()).toBe('');
    // L'arborescence est rafraîchie car un tour a pu écrire des fichiers.
    expect(service.getWorkspace).toHaveBeenCalledWith('w1');
  });

  it('accumulates streamed steps and partial text on the in-progress turn', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    // Boucle maison : c'est le moteur « ma machine » qui emprunte `chat/stream`
    // (F-39 / SF-39-08). Le moteur n'est plus un mode, il conditionne le chemin d'envoi.
    component.engine.set('LOCAL_MACHINE');
    // Ne termine pas le flux : on inspecte l'état « en cours ».
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onAction({ type: 'read', path: 'a.txt' });
      handlers.onAction({ type: 'write', path: 'b.txt' });
      handlers.onText('Voilà ');
      handlers.onText('ce que je fais.');
      return Promise.resolve();
    });

    component.draft.set('Fais un truc');
    component.send();

    const live = component.streaming();
    expect(live).not.toBeNull();
    expect(live!.steps.map((s) => s.type)).toEqual(['read', 'write']);
    expect(live!.text).toBe('Voilà ce que je fais.');
    expect(component.submitting()).toBeTrue();
  });

  it("attache la sortie d'une commande à l'étape bash en cours (F-38 / SF-38-07)", () => {
    setup();
    component.activeWorkspaceId.set('w1');
    // Boucle maison : c'est le moteur « ma machine » qui emprunte `chat/stream`
    // (F-39 / SF-39-08). Le moteur n'est plus un mode, il conditionne le chemin d'envoi.
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onAction({ type: 'read', path: 'a.txt' });
      handlers.onAction({ type: 'bash', path: 'npm test' });
      handlers.onOutput?.('ok 1\n');
      handlers.onOutput?.('ok 2\n');
      return Promise.resolve();
    });

    component.draft.set('lance les tests');
    component.send();

    const live = component.streaming();
    // La sortie appartient à l'étape qui la produit, pas au tour entier.
    expect(live!.steps[0].output).toBeUndefined();
    expect(live!.steps[1].output).toBe('ok 1\nok 2\n');
  });

  it("demande l'interruption du tour Assistant en cours (F-38 / SF-38-07)", () => {
    setup();
    component.activeWorkspaceId.set('w1');
    // Boucle maison : c'est le moteur « ma machine » qui emprunte `chat/stream`
    // (F-39 / SF-39-08). Le moteur n'est plus un mode, il conditionne le chemin d'envoi.
    component.engine.set('LOCAL_MACHINE');
    service.interruptChat.and.returnValue(of(void 0));
    service.streamChat.and.callFake(() => Promise.resolve()); // tour laissé en cours
    component.draft.set('lance');
    component.send();

    component.interruptLocalRun();

    expect(service.interruptChat).toHaveBeenCalledWith('w1', null);
    expect(snackBar.open).toHaveBeenCalled();
  });

  it("n'interrompt rien quand aucun tour n'est en cours (F-38 / SF-38-07)", () => {
    setup();
    component.activeWorkspaceId.set('w1');
    // Boucle maison : c'est le moteur « ma machine » qui emprunte `chat/stream`
    // (F-39 / SF-39-08). Le moteur n'est plus un mode, il conditionne le chemin d'envoi.
    component.engine.set('LOCAL_MACHINE');

    component.interruptLocalRun();

    expect(service.interruptChat).not.toHaveBeenCalled();
  });

  it('does not send when the draft is blank', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    // Boucle maison : c'est le moteur « ma machine » qui emprunte `chat/stream`
    // (F-39 / SF-39-08). Le moteur n'est plus un mode, il conditionne le chemin d'envoi.
    component.engine.set('LOCAL_MACHINE');
    component.draft.set('   ');
    component.send();
    expect(service.streamChat).not.toHaveBeenCalled();
  });

  it('removes the optimistic user turn and notifies when the stream fails', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    // Boucle maison : c'est le moteur « ma machine » qui emprunte `chat/stream`
    // (F-39 / SF-39-08). Le moteur n'est plus un mode, il conditionne le chemin d'envoi.
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onError('internal_error');
      return Promise.resolve();
    });

    component.draft.set('Fais un truc');
    component.send();

    expect(component.messages().length).toBe(0);
    expect(component.streaming()).toBeNull();
    expect(component.submitting()).toBeFalse();
    expect(snackBar.open).toHaveBeenCalled();
  });

  it('shows a quota message when the stream reports quota_exceeded', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    // Boucle maison : c'est le moteur « ma machine » qui emprunte `chat/stream`
    // (F-39 / SF-39-08). Le moteur n'est plus un mode, il conditionne le chemin d'envoi.
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onError('quota_exceeded');
      return Promise.resolve();
    });

    component.draft.set('Fais un truc');
    component.send();

    const message = snackBar.open.calls.mostRecent().args[0] as string;
    expect(message).toContain('Quota de consommation atteint');
    expect(component.messages().length).toBe(0);
  });

  // SF-121-11 : au-delà de dix précisions, le serveur les FOND dans la dernière au lieu de les
  // refuser. Le seul refus restant vient du VOLUME de texte en attente — l'écran doit dire cette
  // cause-là, pas « trop de précisions », qui n'existe plus.
  it('dit que c’est le TEXTE en attente qui est de trop sur too_many_steers (SF-121-11)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onError('too_many_steers');
      return Promise.resolve();
    });

    component.draft.set('Fais un truc');
    component.send();

    const message = snackBar.open.calls.mostRecent().args[0] as string;
    expect(message).toBe('Trop de texte en attente pour ce message ; laissez-le avancer.');
  });

  it('moteur « ma machine » : send() appelle streamChat, pas streamAgent (F-39 SF-39-08)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    // Boucle maison : c'est le moteur « ma machine » qui emprunte `chat/stream`
    // (F-39 / SF-39-08). Le moteur n'est plus un mode, il conditionne le chemin d'envoi.
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onDone({ reply: 'ok', actions: [], messageId: 'm1' });
      return Promise.resolve();
    });

    component.draft.set('Lis main.ts');
    component.send();

    expect(service.streamChat).toHaveBeenCalled();
    expect(service.streamAgent).not.toHaveBeenCalled();
  });

  it('moteur « bac à sable » : send() appelle streamAgent (pas streamChat) et ajoute la réponse finale', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    // Le flux relaie un état, une commande bash, un commentaire, puis la réponse finale.
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onStatus('running');
      handlers.onAction({ tool: 'bash', detail: 'npm test' });
      handlers.onAgent('Je lance les tests…');
      handlers.onDone({
        reply: 'Tests OK.',
        changedFiles: ['src/main.ts'],
        inputTokens: 0,
        outputTokens: 0,
        activeSeconds: 0,
        interrupted: false,
      });
      return Promise.resolve();
    });
    service.getWorkspace.calls.reset();

    component.draft.set('Lance les tests');
    component.send();

    expect(service.streamAgent).toHaveBeenCalledWith('w1', 'Lance les tests', jasmine.anything());
    expect(service.streamChat).not.toHaveBeenCalled();
    const messages = component.messages();
    expect(messages.length).toBe(2);
    expect(messages[0].role).toBe('USER');
    expect(messages[1].role).toBe('ASSISTANT');
    expect(messages[1].content).toBe('Tests OK.');
    expect(messages[1].changedFiles).toEqual(['src/main.ts']);
    // Le tour « en cours » est effacé et l'arborescence rafraîchie après la session.
    expect(component.execStreaming()).toBeNull();
    expect(component.submitting()).toBeFalse();
    expect(service.getWorkspace).toHaveBeenCalledWith('w1');
  });

  it('mode Terminal : accumule l\'état, les étapes d\'outil et le texte partiel du tour en cours', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    // Ne termine pas le flux : on inspecte l'état « en cours ».
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onStatus('running');
      handlers.onAction({ tool: 'bash', detail: 'npm install' });
      handlers.onAction({ tool: 'bash', detail: 'npm test' });
      handlers.onAgent('Installation ');
      handlers.onAgent('puis tests.');
      return Promise.resolve();
    });

    component.draft.set('Build le projet');
    component.send();

    const live = component.execStreaming();
    expect(live).not.toBeNull();
    expect(live!.status).toBe('running');
    expect(live!.blocks.map((b) => component.blockLabel(b))).toEqual(['npm install', 'npm test']);
    expect(live!.text).toBe('Installation puis tests.');
    expect(component.submitting()).toBeTrue();
  });

  it('mode Terminal : onError(forbidden) affiche le message Gold sans ajouter de message assistant', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onError('forbidden');
      return Promise.resolve();
    });

    component.draft.set('Lance les tests');
    component.send();

    // Le tour utilisateur optimiste est retiré : aucune persistance côté serveur.
    expect(component.messages().length).toBe(0);
    expect(component.execStreaming()).toBeNull();
    expect(component.submitting()).toBeFalse();
    const message = snackBar.open.calls.mostRecent().args[0] as string;
    expect(message).toContain('Gold');
  });

  it('mode Terminal : onError(session_timeout) affiche un message de délai dépassé', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onError('session_timeout');
      return Promise.resolve();
    });

    component.draft.set('Tâche longue');
    component.send();

    const message = snackBar.open.calls.mostRecent().args[0] as string;
    expect(message).toContain('temps imparti');
    expect(component.messages().length).toBe(0);
  });

  it('ne change pas de cible d\'exécution pendant un envoi en cours (F-39 SF-39-08)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    // Flux qui ne se termine pas : submitting reste vrai.
    service.streamAgent.and.callFake(() => Promise.resolve());
    component.draft.set('Tâche');
    component.send();
    expect(component.submitting()).toBeTrue();

    // Il n'y a plus de mode à basculer ; ce qui reste réglable, c'est *où* les outils s'exécutent —
    // et le changer au milieu d'un tour enverrait les écritures ailleurs qu'attendu.
    component.setExecutionTarget('RUNNER');

    expect(service.setExecutionTarget).not.toHaveBeenCalled();
  });

  it('opens a file into the editable preview', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    const content: FileContent = { path: 'src/main.ts', content: 'export const x = 1;' };
    service.getFile.and.returnValue(of(content));

    component.openFile('src/main.ts');

    expect(service.getFile).toHaveBeenCalledWith('w1', 'src/main.ts');
    expect(component.selectedFilePath()).toBe('src/main.ts');
    expect(component.fileContent()).toBe('export const x = 1;');
  });

  it('saves the edited file content', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.selectedFilePath.set('src/main.ts');
    component.fileContent.set('updated');
    service.writeFile.and.returnValue(of(void 0));

    component.saveFile();

    expect(service.writeFile).toHaveBeenCalledWith('w1', 'src/main.ts', 'updated');
    expect(snackBar.open).toHaveBeenCalled();
  });

  it('notifies when saving a file fails', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.selectedFilePath.set('src/main.ts');
    component.fileContent.set('updated');
    service.writeFile.and.returnValue(throwError(() => new Error('boom')));

    component.saveFile();

    expect(snackBar.open).toHaveBeenCalled();
  });

  it('ajoute un fichier texte du PC via writeFile puis rafraîchit l\'arborescence (SF-28-13)', async () => {
    setup();
    component.activeWorkspaceId.set('w1');
    service.writeFile.and.returnValue(of(void 0));
    service.getWorkspace.calls.reset();
    const file = new File(['export const x = 1;'], 'main.ts', { type: 'text/plain' });
    const event = { target: { files: [file], value: 'x' } } as unknown as Event;

    await component.onWorkspaceFilePicked(event);

    expect(service.writeFile).toHaveBeenCalledWith('w1', 'main.ts', 'export const x = 1;');
    expect(service.getWorkspace).toHaveBeenCalledWith('w1');
    expect(snackBar.open.calls.mostRecent().args[0]).toBe('Fichier ajouté.');
  });

  it('refuse un fichier binaire (image) du PC sans appeler writeFile (SF-28-13)', async () => {
    setup();
    component.activeWorkspaceId.set('w1');
    const file = new File(['\x00\x01'], 'photo.png', { type: 'image/png' });
    const event = { target: { files: [file], value: 'x' } } as unknown as Event;

    await component.onWorkspaceFilePicked(event);

    expect(service.writeFile).not.toHaveBeenCalled();
    const message = snackBar.open.calls.mostRecent().args[0] as string;
    expect(message).toContain('bibliothèque');
  });

  it('importe les documents choisis dans la bibliothèque via importLibrary + refresh (SF-28-13)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    const imported: WorkspaceDetail = {
      ...detail,
      files: ['src/main.ts', 'bibliotheque/contrat.pdf.md'],
    };
    service.importLibrary.and.returnValue(of(imported));
    dialog.open.and.returnValue({
      afterClosed: () => of([{ id: 'd1', filename: 'contrat.pdf' }]),
    } as MatDialogRef<unknown, unknown>);

    component.openWorkspaceLibraryPicker();

    expect(service.importLibrary).toHaveBeenCalledWith('w1', ['d1']);
    expect(component.tree()).toEqual(['src/main.ts', 'bibliotheque/contrat.pdf.md']);
    expect(snackBar.open.calls.mostRecent().args[0]).toBe('Document importé.');
  });

  it('n\'appelle pas importLibrary si le sélecteur de bibliothèque est fermé sans choix (SF-28-13)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    dialog.open.and.returnValue({
      afterClosed: () => of(undefined),
    } as MatDialogRef<unknown, unknown>);

    component.openWorkspaceLibraryPicker();

    expect(service.importLibrary).not.toHaveBeenCalled();
  });
  // ---- F-30 SF-30-02 : rendu terminal (commande + sortie) ----

  it('mode Terminal : apparie la sortie à sa commande par toolUseId (F-30)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onAction({ tool: 'bash', detail: 'npm test', toolUseId: 'tu_1' });
      handlers.onAction({ tool: 'bash', detail: 'npm run build', toolUseId: 'tu_2' });
      // Sorties dans le désordre : seul l'identifiant garantit le bon rattachement.
      handlers.onActionResult({ tool: 'bash', toolUseId: 'tu_2', output: 'build ok', error: false });
      handlers.onActionResult({ tool: 'bash', toolUseId: 'tu_1', output: '12 passing', error: false });
      return Promise.resolve();
    });

    component.draft.set('Lance tout');
    component.send();

    const blocks = component.execStreaming()!.blocks;
    expect(blocks.map((b) => component.blockLabel(b))).toEqual(['npm test', 'npm run build']);
    expect(blocks[0].output).toBe('12 passing');
    expect(blocks[1].output).toBe('build ok');
  });

  it('mode Terminal : sans toolUseId, la sortie va à la dernière commande sans sortie (F-30)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onAction({ tool: 'bash', detail: 'npm test', toolUseId: null });
      handlers.onActionResult({ tool: 'bash', toolUseId: null, output: '12 passing', error: false });
      return Promise.resolve();
    });

    component.draft.set('Teste');
    component.send();

    const blocks = component.execStreaming()!.blocks;
    expect(blocks.length).toBe(1);
    expect(blocks[0].output).toBe('12 passing');
    expect(blocks[0].hasOutput).toBeTrue();
  });

  it('mode Terminal : une sortie sans commande connue crée un bloc orphelin (jamais perdue, F-30)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onActionResult({ tool: 'bash', toolUseId: 'inconnu', output: 'orpheline', error: false });
      return Promise.resolve();
    });

    component.draft.set('Teste');
    component.send();

    const blocks = component.execStreaming()!.blocks;
    expect(blocks.length).toBe(1);
    expect(blocks[0].command).toBeUndefined();
    expect(blocks[0].output).toBe('orpheline');
  });

  it('mode Terminal : une sortie en échec marque le bloc en erreur (F-30)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onAction({ tool: 'bash', detail: 'npm run build', toolUseId: 'tu_1' });
      handlers.onActionResult({
        tool: 'bash',
        toolUseId: 'tu_1',
        output: 'command not found',
        error: true,
      });
      return Promise.resolve();
    });

    component.draft.set('Build');
    component.send();

    expect(component.execStreaming()!.blocks[0].error).toBeTrue();
  });

  it('mode Terminal : une sortie longue est repliée puis dépliable (F-30)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    const long = Array.from({ length: 30 }, (_, i) => `ligne ${i + 1}`).join('\n');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onAction({ tool: 'bash', detail: 'npm install', toolUseId: 'tu_1' });
      handlers.onActionResult({ tool: 'bash', toolUseId: 'tu_1', output: long, error: false });
      return Promise.resolve();
    });

    component.draft.set('Installe');
    component.send();

    const block = component.execStreaming()!.blocks[0];
    expect(component.hiddenLineCount(block)).toBe(10);
    expect(component.visibleOutput(block).split('\n').length).toBe(20);

    component.toggleBlock(block);

    expect(component.visibleOutput(block)).toBe(long);
  });

  it('mode Terminal : la transcription reste dans le fil après la fin du run (F-30)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onAction({ tool: 'bash', detail: 'npm test', toolUseId: 'tu_1' });
      handlers.onActionResult({ tool: 'bash', toolUseId: 'tu_1', output: '12 passing', error: false });
      handlers.onDone({
        reply: 'Tests verts.',
        changedFiles: [],
        inputTokens: 0,
        outputTokens: 0,
        activeSeconds: 0,
        interrupted: false,
      });
      return Promise.resolve();
    });

    component.draft.set('Teste');
    component.send();

    expect(component.execStreaming()).toBeNull();
    const last = component.messages()[component.messages().length - 1];
    expect(last.content).toBe('Tests verts.');
    expect(last.terminal!.length).toBe(1);
    expect(last.terminal![0].output).toBe('12 passing');
    expect(component.blockLabel(last.terminal![0])).toBe('npm test');
  });
  // ---- F-30 SF-30-03 : modes « Assistant » et « Terminal » ----

  it('le sélecteur de mode a disparu de l\'écran (F-39 SF-39-08, D1)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    fixture.detectChanges();

    // Les mots « Assistant » et « Terminal » désignaient un moteur : ils n'ont plus de référent.
    expect(fixture.nativeElement.querySelector('.mode-selector')).toBeNull();
    expect(fixture.nativeElement.querySelector('.mode-toggle')).toBeNull();
  });

  it('les messages d\'erreur ne nomment plus un mode (F-39 SF-39-08)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onError('agent_disabled');
      return Promise.resolve();
    });

    component.draft.set('Teste');
    component.send();

    expect(snackBar.open.calls.mostRecent().args[0]).toBe(
      "L'exécution est momentanément indisponible.",
    );
  });

  it('l\'exécution refusée (non-Gold) renvoie vers l\'offre Gold (F-30, reformulé SF-39-08)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onError('forbidden');
      return Promise.resolve();
    });

    component.draft.set('Teste');
    component.send();

    expect(snackBar.open.calls.mostRecent().args[0]).toBe(
      "L'exécution est réservée à l'offre Gold.",
    );
  });

  it('le moteur nomme où le code s\'exécute (F-39 SF-39-08, D-L4-2)', () => {
    setup();

    component.engine.set('LOCAL_MACHINE');
    expect(component.localEngine()).toBeTrue();

    component.engine.set('HOSTED_SANDBOX');
    expect(component.localEngine()).toBeFalse();
  });
  // ---- F-30 SF-30-06 : réinitialiser la sandbox ----

  it('réinitialise la sandbox après confirmation (F-30)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    dialog.open.and.returnValue({ afterClosed: () => of(true) } as MatDialogRef<unknown, unknown>);
    service.resetAgentSession.and.returnValue(of(void 0));

    component.resetSandbox();

    expect(service.resetAgentSession).toHaveBeenCalledWith('w1');
    expect(snackBar.open.calls.mostRecent().args[0]).toBe('Sandbox réinitialisée.');
  });

  it('n\'appelle rien si le dialogue est fermé sans confirmer (F-30)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    dialog.open.and.returnValue({ afterClosed: () => of(false) } as MatDialogRef<unknown, unknown>);

    component.resetSandbox();

    expect(service.resetAgentSession).not.toHaveBeenCalled();
  });

  it('affiche un message lisible si la réinitialisation échoue (F-30)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    dialog.open.and.returnValue({ afterClosed: () => of(true) } as MatDialogRef<unknown, unknown>);
    service.resetAgentSession.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 500 })),
    );

    component.resetSandbox();

    expect(snackBar.open.calls.mostRecent().args[0]).toBe(
      "La sandbox n'a pas pu être réinitialisée. Veuillez réessayer.",
    );
  });

  it('traduit un 404 en « Projet introuvable. » (F-30)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    dialog.open.and.returnValue({ afterClosed: () => of(true) } as MatDialogRef<unknown, unknown>);
    service.resetAgentSession.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 404 })),
    );

    component.resetSandbox();

    expect(snackBar.open.calls.mostRecent().args[0]).toBe('Projet introuvable.');
  });

  it('refuse la réinitialisation pendant un envoi en cours (F-30)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    component.submitting.set(true);

    component.resetSandbox();

    expect(dialog.open).not.toHaveBeenCalled();
    expect(service.resetAgentSession).not.toHaveBeenCalled();
  });
  // ---- F-30 SF-30-05 : coût du tour (durée + tokens) ----

  it('affiche durée et tokens sur le tour terminé (F-30)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onDone({
        reply: 'Terminé.',
        changedFiles: [],
        inputTokens: 12_000,
        outputTokens: 400,
        activeSeconds: 30,
        interrupted: false,
      });
      return Promise.resolve();
    });

    component.draft.set('Teste');
    component.send();

    const last = component.messages()[component.messages().length - 1];
    expect(last.cost).toBeDefined();
    expect(last.cost!.tokens).toBe(12_400);
    // Les tokens affichés sont la somme entrée + sortie du tour, formatée en fr-FR.
    expect(component.costLabel(last.cost!)).toContain('tokens');
    expect(component.costLabel({ elapsedSeconds: 65, tokens: 12_400 })).toBe(
      `1:05 · ${(12_400).toLocaleString('fr-FR')} tokens`,
    );
  });

  it('n\'affiche aucun coût quand la consommation est inconnue (F-30)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      // Relevé best-effort manqué côté backend : zéro = inconnu, pas « 0 token ».
      handlers.onDone({
        reply: 'Terminé.',
        changedFiles: [],
        inputTokens: 0,
        outputTokens: 0,
        activeSeconds: 0,
        interrupted: false,
      });
      return Promise.resolve();
    });

    component.draft.set('Teste');
    component.send();

    const last = component.messages()[component.messages().length - 1];
    expect(last.cost).toBeUndefined();
    expect(last.content).toBe('Terminé.');
  });
  // ---- F-30 SF-30-07 : vue terminal immersive ----

  it('un projet ouvert est un terminal, quel que soit le moteur (F-39 SF-39-08, D1)', () => {
    setup();
    component.activeWorkspaceId.set('w1');

    for (const engine of ['HOSTED_SANDBOX', 'LOCAL_MACHINE'] as const) {
      component.engine.set(engine);
      fixture.detectChanges();

      // La vue terminal occupe l'écran : ni liste de projets, ni fil conversationnel.
      expect(fixture.nativeElement.querySelector('app-atelier-terminal')).not.toBeNull();
      expect(fixture.nativeElement.querySelector('.atelier-layout')).toBeNull();
    }
    // Ouvrir le terminal n'envoie rien : c'est un écran, pas un tour.
    expect(service.streamAgent).not.toHaveBeenCalled();
    expect(service.streamChat).not.toHaveBeenCalled();
  });

  it('quitter le terminal referme le projet et revient à la liste (F-39 SF-39-08)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.messages.set([
      { id: 'm1', role: 'USER', content: 'lance les tests', actions: [] },
    ]);
    fixture.detectChanges();

    component.leaveTerminal();
    fixture.detectChanges();

    // Il n'y a plus d'autre mode vers lequel basculer : quitter, c'est refermer.
    expect(component.activeWorkspaceId()).toBeNull();
    expect(fixture.nativeElement.querySelector('app-atelier-terminal')).toBeNull();
    expect(fixture.nativeElement.querySelector('.atelier-layout')).not.toBeNull();
  });

  it('sans projet sélectionné, la vue terminal ne s\'ouvre pas (F-30)', () => {
    setup();
    component.activeWorkspaceId.set(null);
    component.engine.set('HOSTED_SANDBOX');
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('app-atelier-terminal')).toBeNull();
  });
  it('credit_exhausted affiche un message qui n\'invite pas à réessayer (F-30 SF-30-08)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onError('credit_exhausted');
      return Promise.resolve();
    });

    component.draft.set('Teste');
    component.send();

    const message = snackBar.open.calls.mostRecent().args[0] as string;
    expect(message).toContain('crédit du fournisseur est épuisé');
    expect(message).not.toContain('réessayer');
  });
  // ---- F-30 SF-30-09 : persistance des tours Terminal ----

  it('restitue la transcription d\'un tour Terminal depuis l\'historique (F-30)', () => {
    const item = toThreadItem({
      id: 'm1',
      role: 'ASSISTANT',
      content: 'Tests verts.',
      createdAt: '2026-08-24T00:00:00Z',
      terminal: {
        blocks: [
          {
            tool: 'bash',
            command: 'npm test',
            toolUseId: 'tu_1',
            output: '12 passing',
            hasOutput: true,
            error: false,
          },
        ],
        omittedBlocks: 0,
        inputTokens: 1_000,
        outputTokens: 200,
        activeSeconds: 30,
      },
    });

    expect(item.terminal!.length).toBe(1);
    expect(item.terminal![0].command).toBe('npm test');
    expect(item.terminal![0].output).toBe('12 passing');
    expect(item.terminal![0].expanded).toBeFalse();
    expect(item.cost!.tokens).toBe(1_200);
  });

  it('restitue les suites proposées par l\'agent au rechargement (F-192 / SF-192-02)', () => {
    const nextSteps = [{ title: 'PR', why: 'Tests verts', label: 'LIVRER' as const, request: 'Ouvre la PR.' }];
    const item = toThreadItem({
      id: 'm1',
      role: 'ASSISTANT',
      content: 'Fait.',
      createdAt: '2026-10-11T00:00:00Z',
      terminal: { blocks: [], omittedBlocks: 0, inputTokens: 10, outputTokens: 2, activeSeconds: 1, nextSteps },
    });

    expect(item.nextSteps).toEqual(nextSteps);
  });

  it('un tour du mode Assistant reste sans transcription (non-régression F-30)', () => {
    const item = toThreadItem({
      id: 'm1',
      role: 'ASSISTANT',
      content: 'Fichier modifié.',
      createdAt: '2026-08-24T00:00:00Z',
    });

    expect(item.terminal).toBeUndefined();
    expect(item.cost).toBeUndefined();
    expect(item.content).toBe('Fichier modifié.');
  });

  it('une transcription illisible n\'empêche pas d\'afficher le tour (F-30)', () => {
    const item = toThreadItem({
      id: 'm1',
      role: 'ASSISTANT',
      content: 'Terminé.',
      createdAt: '2026-08-24T00:00:00Z',
      terminal: { blocks: null } as never,
    });

    expect(item.terminal).toBeUndefined();
    expect(item.content).toBe('Terminé.');
  });

  it('reporte les pièces jointes du message pour le rendu dans la bulle (F-169 / SF-169-03)', () => {
    const item = toThreadItem({
      id: 'm1',
      role: 'USER',
      content: 'décris l\'image',
      createdAt: '2026-09-30T00:00:00Z',
      files: [{ path: 'entrees/capture.png', size: 2411 }],
    });

    expect(item.files).toEqual([{ path: 'entrees/capture.png', size: 2411 }]);
  });

  it('un message sans pièce jointe ne porte pas de fichiers (F-169 / SF-169-03)', () => {
    const item = toThreadItem({
      id: 'm1',
      role: 'USER',
      content: 'bonjour',
      createdAt: '2026-09-30T00:00:00Z',
    });

    expect(item.files).toBeUndefined();
  });

  it('sans consommation connue, le tour restitué ne porte pas de coût (F-30)', () => {
    const item = toThreadItem({
      id: 'm1',
      role: 'ASSISTANT',
      content: 'Terminé.',
      createdAt: '2026-08-24T00:00:00Z',
      terminal: {
        blocks: [
          { tool: 'bash', command: 'ls', toolUseId: null, output: 'a', hasOutput: true, error: false },
        ],
        omittedBlocks: 0,
        inputTokens: 0,
        outputTokens: 0,
        activeSeconds: 0,
      },
    });

    expect(item.terminal!.length).toBe(1);
    expect(item.cost).toBeUndefined();
  });

  // ---- F-31 SF-31-02 : ouverture d'un projet sur un dépôt Git ----

  // L'OUVERTURE D'UN DÉPÔT A QUITTÉ CET ÉCRAN (F-72 / SF-72-04), et ses tests avec elle
  // (`postes.component.spec.ts`) : un dépôt n'a pas de machine, il vit sous le poste « Hébergé ».

  it("un projet d'archive n'est jamais présenté comme un dépôt", () => {
    setup();
    component.selectWorkspace(summary);

    expect(component.activeIsGit()).toBeFalse();
    expect(component.activeDetail()?.gitRepo).toBeNull();
  });

  // ---- F-31 SF-31-03 : un projet Git n'a de sens qu'en mode Terminal, en lecture seule ----

  it("aligne le mode sur Terminal à l'ouverture d'un projet Git", () => {
    setup();
    // Depuis F-72 / SF-72-04, un dépôt s'ouvre depuis la carte « Hébergé » et l'écran le reçoit
    // comme n'importe quel projet : c'est la SÉLECTION qui aligne le mode, et c'est ce qui compte.
    service.getWorkspace.and.returnValue(of(gitDetail));

    component.selectWorkspace({
      id: 'w2',
      name: 'hello',
      createdAt: '2026-08-25T00:00:00Z',
      source: 'GIT',
      gitRepo: 'octocat/hello',
    });

    expect(component.engine()).toBe('HOSTED_SANDBOX');
  });

  it("un projet Git en bac à sable tourne sur le bac à sable, sans rien refuser (SF-39-08)", () => {
    setup();
    service.getWorkspace.and.returnValue(of(gitDetail));
    component.selectWorkspace({
      id: 'w2',
      name: 'hello',
      createdAt: '2026-08-25T00:00:00Z',
      source: 'GIT',
      gitRepo: 'octocat/hello',
    });

    // Le moteur est lu, jamais choisi : il n'y a plus de mode indisponible à expliquer.
    expect(service.getEngine).toHaveBeenCalledWith('w2');
    expect(component.engine()).toBe('HOSTED_SANDBOX');
  });

  it("laisse le mode Assistant disponible sur un projet d'archive", () => {
    setup();
    component.selectWorkspace(summary);

    component.engine.set('LOCAL_MACHINE');

    expect(component.engine()).toBe('LOCAL_MACHINE');
  });

  it("expose le troncage d'arborescence d'un dépôt volumineux", () => {
    setup();
    service.getWorkspace.and.returnValue(of({ ...gitDetail, truncated: true }));
    component.selectWorkspace({
      id: 'w2',
      name: 'hello',
      createdAt: '2026-08-25T00:00:00Z',
      source: 'GIT',
      gitRepo: 'octocat/hello',
    });

    expect(component.activeDetail()?.truncated).toBeTrue();
  });

  // ---- F-31 SF-31-04 : publication sur une branche dédiée ----

  /** Ouvre un projet Git : c'est le préalable de toute publication. */
  function openGitProject(): void {
    service.getWorkspace.and.returnValue(of(gitDetail));
    component.selectWorkspace({
      id: 'w2',
      name: 'hello',
      createdAt: '2026-08-25T00:00:00Z',
      source: 'GIT',
      gitRepo: 'octocat/hello',
    });
  }

  it('publie sur la branche choisie et conserve le lien de pull request', () => {
    setup();
    openGitProject();
    dialog.open.and.returnValue({
      afterClosed: () => of({ branch: 'feat/atelier' }),
    } as MatDialogRef<unknown, unknown>);
    service.pushBranch.and.returnValue(
      of({
        branch: 'feat/atelier',
        pushed: true,
        compareUrl: 'https://github.com/octocat/hello/compare/x?expand=1',
        reply: 'Branche poussée.',
      }),
    );

    component.openPushDialog();

    expect(service.pushBranch).toHaveBeenCalledWith('w2', { branch: 'feat/atelier' });
    expect(component.pushResult()?.pushed).toBeTrue();
    expect(component.pushResult()?.compareUrl).toContain('/compare/');
    expect(component.publishing()).toBeFalse();
  });

  it("montre l'échec et sa cause quand rien n'a été publié", () => {
    setup();
    openGitProject();
    dialog.open.and.returnValue({
      afterClosed: () => of({ branch: 'feat/atelier' }),
    } as MatDialogRef<unknown, unknown>);
    service.pushBranch.and.returnValue(
      of({
        branch: 'feat/atelier',
        pushed: false,
        compareUrl: null,
        reply: 'permission denied',
      }),
    );

    component.openPushDialog();

    expect(component.pushResult()?.pushed).toBeFalse();
    expect(component.pushResult()?.compareUrl).toBeNull();
    expect(component.pushResult()?.reply).toContain('permission denied');
  });

  it("oriente vers une commande préalable quand aucune session n'est en cours", () => {
    setup();
    openGitProject();
    dialog.open.and.returnValue({
      afterClosed: () => of({ branch: 'feat/atelier' }),
    } as MatDialogRef<unknown, unknown>);
    service.pushBranch.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 409, error: { error: 'no_active_session' } })),
    );

    component.openPushDialog();

    expect(snackBar.open.calls.mostRecent().args[0]).toContain('Aucun travail en cours');
    expect(component.publishing()).toBeFalse();
  });

  it("ne publie pas un projet d'archive", () => {
    setup();
    component.selectWorkspace(summary);

    component.openPushDialog();

    expect(dialog.open).not.toHaveBeenCalled();
    expect(service.pushBranch).not.toHaveBeenCalled();
  });

  // ---- F-31 SF-31-05 : ouverture de la pull request ----

  /** Publie une branche : préalable de toute ouverture de pull request. */
  function publishBranch(): void {
    dialog.open.and.returnValue({
      afterClosed: () => of({ branch: 'feat/atelier' }),
    } as MatDialogRef<unknown, unknown>);
    service.pushBranch.and.returnValue(
      of({
        branch: 'feat/atelier',
        pushed: true,
        compareUrl: 'https://github.com/octocat/hello/compare/x?expand=1',
        reply: 'Branche poussée.',
      }),
    );
    component.openPushDialog();
  }

  it('ouvre la pull request de la branche publiée et en conserve l\'URL', () => {
    setup();
    openGitProject();
    publishBranch();
    service.createPullRequest.and.returnValue(
      of({
        branch: 'feat/atelier',
        created: true,
        url: 'https://github.com/octocat/hello/pull/7',
        number: 7,
        reply: 'Pull request créée.',
      }),
    );

    component.openPullRequest();

    // La branche envoyée est celle CONSTATÉE au push, jamais devinée côté client.
    expect(service.createPullRequest).toHaveBeenCalledWith('w2', { branch: 'feat/atelier' });
    expect(component.pullRequest()?.created).toBeTrue();
    expect(component.pullRequest()?.url).toContain('/pull/7');
    expect(component.openingPullRequest()).toBeFalse();
  });

  it("montre la cause quand aucune pull request n'a été ouverte", () => {
    setup();
    openGitProject();
    publishBranch();
    service.createPullRequest.and.returnValue(
      of({
        branch: 'feat/atelier',
        created: false,
        url: null,
        number: null,
        reply: "L'outil create_pull_request n'est pas disponible.",
      }),
    );

    component.openPullRequest();

    expect(component.pullRequest()?.created).toBeFalse();
    expect(component.pullRequest()?.url).toBeNull();
    expect(component.pullRequest()?.reply).toContain('create_pull_request');
  });

  it("n'ouvre aucune pull request tant que rien n'a été publié", () => {
    setup();
    openGitProject();

    component.openPullRequest();

    expect(service.createPullRequest).not.toHaveBeenCalled();
  });

  it("n'ouvre aucune pull request quand la publication a échoué", () => {
    setup();
    openGitProject();
    dialog.open.and.returnValue({
      afterClosed: () => of({ branch: 'feat/atelier' }),
    } as MatDialogRef<unknown, unknown>);
    service.pushBranch.and.returnValue(
      of({ branch: 'feat/atelier', pushed: false, compareUrl: null, reply: 'permission denied' }),
    );
    component.openPushDialog();

    component.openPullRequest();

    expect(service.createPullRequest).not.toHaveBeenCalled();
  });

  it('signale la cause quand le backend refuse la demande', () => {
    setup();
    openGitProject();
    publishBranch();
    service.createPullRequest.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 400, error: { error: 'git_token_missing' } })),
    );

    component.openPullRequest();

    expect(snackBar.open.calls.mostRecent().args[0]).toContain('Aucun jeton GitHub');
    expect(component.openingPullRequest()).toBeFalse();
  });

  it('une nouvelle publication efface la pull request de la précédente', () => {
    // Sinon le lien pointerait vers un travail qui n'est plus celui qu'on vient de pousser.
    setup();
    openGitProject();
    publishBranch();
    service.createPullRequest.and.returnValue(
      of({
        branch: 'feat/atelier',
        created: true,
        url: 'https://github.com/octocat/hello/pull/7',
        number: 7,
        reply: 'ok',
      }),
    );
    component.openPullRequest();
    expect(component.pullRequest()).not.toBeNull();

    publishBranch();

    expect(component.pullRequest()).toBeNull();
  });

  it("quitter le terminal referme un projet Git et oublie la dernière publication", () => {
    setup();
    openGitProject();

    component.leaveTerminal();

    expect(component.activeWorkspaceId()).toBeNull();
    expect(component.pushResult()).toBeNull();
  });

  it("quitter le terminal d'un projet d'archive le referme aussi (F-39 SF-39-08)", () => {
    setup();
    component.selectWorkspace(summary);

    component.leaveTerminal();

    // Même geste pour les deux sources : il n'existe plus de mode de repli.
    expect(component.activeWorkspaceId()).toBeNull();
  });
  // ---- F-39 / SF-39-08 : écran unique, moteur transparent ----

  it('lit le moteur auprès de la gateway à l\'ouverture d\'un projet (SF-39-08)', () => {
    setup();
    service.getEngine.and.returnValue(of({
      engine: 'LOCAL_MACHINE' as const, runnerConnected: true, runnerLastSeenAt: null,
      recommendRunner: false, recommendReason: null,
    }));

    component.selectWorkspace(summary);

    expect(service.getEngine).toHaveBeenCalledWith('w1');
    expect(component.engine()).toBe('LOCAL_MACHINE');
  });

  it('un relevé de moteur manqué n\'empêche pas d\'ouvrir le projet (SF-39-08)', () => {
    setup();
    service.getWorkspace.and.returnValue(of({ ...detail, executionTarget: 'RUNNER' as const }));
    service.getEngine.and.returnValue(throwError(() => new HttpErrorResponse({ status: 503 })));

    component.selectWorkspace(summary);

    // Repli sur la cible déjà connue : le projet s'ouvre, et il s'ouvre au bon endroit.
    expect(component.activeWorkspaceId()).toBe('w1');
    expect(component.engine()).toBe('LOCAL_MACHINE');
    fixture.destroy();
  });

  it('relit le moteur après une bascule de cible d\'exécution (SF-39-08)', () => {
    setup();
    component.selectWorkspace(summary);
    service.getEngine.calls.reset();
    service.getRunnerStatus.and.returnValue(of({ connected: false, lastSeenAt: null }));
    service.setExecutionTarget.and.returnValue(
      of({ ...detail, executionTarget: 'RUNNER' as const }));

    component.setExecutionTarget('RUNNER');

    // La cible décide du moteur : la changer sans relire laisserait l'écran sur l'ancien.
    expect(service.getEngine).toHaveBeenCalledWith('w1');
    // Le sondage d'état runner vient de démarrer : le laisser tourner ferait fuir un intervalle.
    fixture.destroy();
  });

  it('conserve la transcription d\'un tour de boucle maison dans le fil (acquis F-30 SF-30-02)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onAction({ type: 'bash', path: 'npm test' });
      handlers.onOutput?.('2 tests passés\n');
      handlers.onDone({ reply: 'Tout passe.', actions: [], messageId: 'm-1' });
      return Promise.resolve();
    });

    component.draft.set('lance les tests');
    component.send();

    const last = component.messages()[component.messages().length - 1];
    expect(last.terminal!.length).toBe(1);
    expect(last.terminal![0].command).toBe('npm test');
    expect(last.terminal![0].output).toBe('2 tests passés\n');
    // Rien ne défile plus : le tour terminé porte ce qui s'est passé.
    expect(component.execStreaming()).toBeNull();
  });

  it('n\'annonce aucun coût sur un tour de boucle maison (consommation non relevée)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onDone({ reply: 'ok', actions: [], messageId: 'm-1' });
      return Promise.resolve();
    });

    component.draft.set('vas-y');
    component.send();

    // Une durée sans tokens se lirait comme une mesure : mieux vaut ne rien dire (F-30 SF-30-05).
    expect(component.messages()[1].cost).toBeUndefined();
  });

  it('interrompt le bon moteur selon le tour en cours (SF-39-08)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('LOCAL_MACHINE');
    component.submitting.set(true);
    service.interruptChat.and.returnValue(of(void 0));

    component.interruptRun();

    expect(service.interruptChat).toHaveBeenCalledWith('w1', null);
    expect(service.interruptAgentSession).not.toHaveBeenCalled();
  });

  // ---- F-39 / SF-39-09 : le runner proposé au bon moment (D6) ----

  it('reprend la recommandation de runner rendue par la gateway (SF-39-09)', () => {
    setup();
    service.getEngine.and.returnValue(of({
      engine: 'HOSTED_SANDBOX' as const, runnerConnected: false, runnerLastSeenAt: null,
      recommendRunner: true, recommendReason: 'GIT' as const,
    }));

    component.selectWorkspace(summary);

    // L'écran ne devine jamais qu'un projet « mérite » le runner : il lit ce que la gateway calcule.
    expect(component.runnerHint()).toBe('GIT');
  });

  it('ne propose rien quand la gateway ne recommande pas (SF-39-09)', () => {
    setup();

    component.selectWorkspace(summary);

    expect(component.runnerHint()).toBeNull();
  });

  it('ne propose rien sur un relevé de moteur manqué (SF-39-09)', () => {
    setup();
    service.getEngine.and.returnValue(throwError(() => new HttpErrorResponse({ status: 503 })));

    component.selectWorkspace(summary);

    // Ne rien proposer vaut mieux que proposer au hasard.
    expect(component.runnerHint()).toBeNull();
  });

  it('une recommandation sans motif ne dit rien : le motif est le message (SF-39-09)', () => {
    setup();
    service.getEngine.and.returnValue(of({
      engine: 'HOSTED_SANDBOX' as const, runnerConnected: false, runnerLastSeenAt: null,
      recommendRunner: true, recommendReason: null,
    }));

    component.selectWorkspace(summary);

    expect(component.runnerHint()).toBeNull();
  });

  it('classée sans suite, la proposition ne revient pas sur ce projet (D-L4-7)', () => {
    setup();
    service.getEngine.and.returnValue(of({
      engine: 'HOSTED_SANDBOX' as const, runnerConnected: false, runnerLastSeenAt: null,
      recommendRunner: true, recommendReason: 'FILE_LIMIT' as const,
    }));
    component.selectWorkspace(summary);
    expect(component.runnerHint()).toBe('FILE_LIMIT');

    component.dismissRunnerHint();
    expect(component.runnerHint()).toBeNull();

    // Rouvrir le même projet ne la remonte pas : « plus tard » a été entendu.
    component.selectWorkspace(summary);
    expect(component.runnerHint()).toBeNull();
  });

  it('un autre projet qui rencontre la même limite la remontre (D-L4-7)', () => {
    setup();
    service.getEngine.and.returnValue(of({
      engine: 'HOSTED_SANDBOX' as const, runnerConnected: false, runnerLastSeenAt: null,
      recommendRunner: true, recommendReason: 'GIT' as const,
    }));
    component.selectWorkspace(summary);
    component.dismissRunnerHint();

    service.getWorkspace.and.returnValue(of(gitDetail));
    component.selectWorkspace({
      id: 'w2', name: 'hello', createdAt: '2026-08-25T00:00:00Z',
      source: 'GIT', gitRepo: 'octocat/hello',
    });

    // C'est le besoin qui déclenche la bande, pas un compteur de refus.
    expect(component.runnerHint()).toBe('GIT');
  });

  // ---- F-32 / SF-32-02 : interrompre un run en cours ----

  it('demande l\'interruption du run en cours, une seule fois malgré deux clics', () => {
    setup();
    service.interruptAgentSession.and.returnValue(of(void 0));
    component.activeWorkspaceId.set('w1');
    component.submitting.set(true);

    component.interruptRun();
    component.interruptRun();

    expect(service.interruptAgentSession).toHaveBeenCalledOnceWith('w1');
    expect(component.interrupting()).toBeTrue();
  });

  it('n\'interrompt rien hors exécution', () => {
    setup();
    component.activeWorkspaceId.set('w1');

    component.interruptRun();

    expect(service.interruptAgentSession).not.toHaveBeenCalled();
  });

  it('sur 409, explique qu\'il n\'y a rien à interrompre et rend la main', () => {
    setup();
    service.interruptAgentSession.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 409, error: { error: 'no_active_session' } })),
    );
    component.activeWorkspaceId.set('w1');
    component.submitting.set(true);

    component.interruptRun();

    expect(component.interrupting()).toBeFalse();
    expect(snackBar.open.calls.mostRecent().args[0] as string)
      .toContain('Aucune exécution en cours');
  });

  it('restitue la marque d\'interruption d\'un tour relu depuis l\'historique', () => {
    const item = toThreadItem({
      id: 'm1',
      role: 'ASSISTANT',
      content: 'Arrêté.',
      createdAt: '2026-08-25T00:00:00Z',
      terminal: {
        blocks: [
          { tool: 'bash', command: 'npm install', toolUseId: 'tu_1', output: '…', hasOutput: true, error: false },
        ],
        omittedBlocks: 0,
        inputTokens: 900,
        outputTokens: 100,
        activeSeconds: 42,
        interrupted: true,
      },
    });

    expect(item.interrupted).toBeTrue();
    expect(item.terminal!.length).toBe(1);
  });

  it('garde la marque d\'un tour interrompu avant la moindre commande', () => {
    // Sans blocs, la transcription est vide : la mention doit survivre quand même.
    const item = toThreadItem({
      id: 'm1',
      role: 'ASSISTANT',
      content: 'Arrêté.',
      createdAt: '2026-08-25T00:00:00Z',
      terminal: {
        blocks: [],
        omittedBlocks: 0,
        inputTokens: 0,
        outputTokens: 0,
        activeSeconds: 0,
        interrupted: true,
      },
    });

    expect(item.interrupted).toBeTrue();
    expect(item.terminal).toBeUndefined();
  });

  // ---- F-36 / SF-36-04 : plafond de dépense du run atteint ----

  it('marque le tour arrêté sur le plafond de dépense du run', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onDone({
        reply: 'J\'ai commencé…',
        changedFiles: [],
        inputTokens: 900,
        outputTokens: 100,
        activeSeconds: 42,
        interrupted: false,
        budgetReached: true,
      });
      return Promise.resolve();
    });

    component.draft.set('Teste');
    component.send();

    const last = component.messages()[component.messages().length - 1];
    // Le tour est conservé : il a eu lieu et il est facturé. L'écran le dit, il ne l'efface pas.
    expect(last.budgetReached).toBeTrue();
    expect(last.content).toBe('J\'ai commencé…');
    expect(last.interrupted).toBeFalse();
  });

  it('ne marque aucun plafond quand le flux ne le signale pas', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onDone({
        reply: 'Terminé.',
        changedFiles: [],
        inputTokens: 0,
        outputTokens: 0,
        activeSeconds: 0,
        interrupted: false,
      });
      return Promise.resolve();
    });

    component.draft.set('Teste');
    component.send();

    const last = component.messages()[component.messages().length - 1];
    expect(last.budgetReached).toBeFalse();
  });

  it('restitue la marque de plafond d\'un tour relu depuis l\'historique', () => {
    const item = toThreadItem({
      id: 'm1',
      role: 'ASSISTANT',
      content: 'J\'ai commencé…',
      createdAt: '2026-08-26T00:00:00Z',
      terminal: {
        blocks: [],
        omittedBlocks: 0,
        inputTokens: 900,
        outputTokens: 100,
        activeSeconds: 42,
        interrupted: false,
        budgetReached: true,
      },
    });

    expect(item.budgetReached).toBeTrue();
  });

  it('traite un historique écrit avant F-36 comme un tour sans plafond atteint', () => {
    const item = toThreadItem({
      id: 'm1',
      role: 'ASSISTANT',
      content: 'Terminé.',
      createdAt: '2026-08-20T00:00:00Z',
      terminal: {
        blocks: [],
        omittedBlocks: 0,
        inputTokens: 10,
        outputTokens: 5,
        activeSeconds: 1,
        interrupted: false,
      },
    });

    expect(item.budgetReached).toBeFalse();
  });

  // ---- F-39 / SF-39-15 : ce que coûte un message de la boucle maison, et son plafond ----

  it('affiche ce qu\'a coûté le tour de la boucle maison (acquis §4 n°6)', () => {
    // Jusqu'ici la boucle maison ne relevait aucune consommation : l'acquis « coût du tour affiché »
    // ne valait donc que pour le moteur hébergé, c'est-à-dire pas pour celui qui exécute réellement.
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onDone({
        reply: 'Terminé.',
        actions: [],
        messageId: 'm1',
        inputTokens: 40_000,
        outputTokens: 2_000,
        activeSeconds: 137,
        budgetReached: false,
      });
      return Promise.resolve();
    });

    component.draft.set('Fais un truc');
    component.send();

    const last = component.messages()[component.messages().length - 1];
    expect(last.cost).toEqual({ elapsedSeconds: 137, tokens: 42_000 });
    expect(last.budgetReached).toBeFalse();
  });

  it('ajoute le montant à la ligne de coût quand la passerelle l\'envoie (F-133 / SF-133-02)', () => {
    // Le montant n'arrive que pour l'administrateur : la passerelle décide, l'écran affiche.
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onDone({
        reply: 'Terminé.',
        actions: [],
        messageId: 'm1',
        inputTokens: 40_000,
        outputTokens: 2_000,
        activeSeconds: 137,
        budgetReached: false,
        costEur: '0,42 €',
      });
      return Promise.resolve();
    });

    component.draft.set('Fais un truc');
    component.send();

    const last = component.messages()[component.messages().length - 1];
    expect(last.cost).toEqual({ elapsedSeconds: 137, tokens: 42_000, amount: '0,42 €' });
    expect(component.costLabel(last.cost!)).toContain('0,42 €');
  });

  it('n\'ajoute aucun montant quand la passerelle n\'en envoie pas (F-133 / SF-133-02)', () => {
    // Le cas de tout utilisateur non administrateur : le champ est ABSENT, pas masqué. La ligne
    // reste exactement celle d'avant.
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onDone({
        reply: 'Terminé.',
        actions: [],
        messageId: 'm1',
        inputTokens: 10,
        outputTokens: 5,
        activeSeconds: 3,
        budgetReached: false,
      });
      return Promise.resolve();
    });

    component.draft.set('Fais un truc');
    component.send();

    const last = component.messages()[component.messages().length - 1];
    expect(last.cost).toEqual({ elapsedSeconds: 3, tokens: 15 });
    expect(component.costLabel(last.cost!)).not.toContain('€');
  });

  it('n\'affiche aucun coût quand la consommation n\'a pas été relevée', () => {
    // Un « 0 token » se lirait comme une mesure. Un backend antérieur n'émet pas ces champs.
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onDone({ reply: 'Terminé.', actions: [], messageId: 'm1' });
      return Promise.resolve();
    });

    component.draft.set('Fais un truc');
    component.send();

    const last = component.messages()[component.messages().length - 1];
    expect(last.cost).toBeUndefined();
    expect(last.budgetReached).toBeFalse();
  });

  it('marque le tour de la boucle maison arrêté sur le plafond de dépense', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onDone({
        reply: 'Ce message a atteint son plafond de consommation ; …',
        actions: [],
        messageId: 'm1',
        inputTokens: 1_400_000,
        outputTokens: 100_000,
        activeSeconds: 300,
        budgetReached: true,
      });
      return Promise.resolve();
    });

    component.draft.set('Refais tout le projet');
    component.send();

    const last = component.messages()[component.messages().length - 1];
    // Le tour est conservé : il a eu lieu et il est facturé. L'écran le dit, il ne l'efface pas.
    expect(last.budgetReached).toBeTrue();
    expect(last.cost?.tokens).toBe(1_500_000);
  });

  it('remplit la consommation de la ligne vivante pendant le tour', () => {
    // Acquis §4 n°5 : la ligne vivante affichait les étapes et la durée, jamais les tokens, sur la
    // boucle maison. Le flux ne les relayait tout simplement pas.
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onAction({ type: 'bash', path: 'npm test' });
      handlers.onProgress?.(12_500);
      handlers.onProgress?.(31_800);
      return Promise.resolve();
    });

    component.draft.set('Lance les tests');
    component.send();

    expect(component.execStreaming()?.tokens).toBe(31_800);
  });

  it('relit le coût d\'un tour sans transcription', () => {
    // La boucle maison relève sa consommation sans persister de blocs (D-L8-6) : un tour mesuré
    // perdait sa mesure au rechargement.
    const item = toThreadItem({
      id: 'm1',
      role: 'ASSISTANT',
      content: 'Terminé.',
      createdAt: '2026-09-06T00:00:00Z',
      terminal: {
        blocks: [],
        omittedBlocks: 0,
        inputTokens: 40_000,
        outputTokens: 2_000,
        activeSeconds: 137,
        interrupted: false,
        budgetReached: false,
      },
    });

    expect(item.cost).toEqual({ elapsedSeconds: 137, tokens: 42_000 });
    expect(item.terminal).toBeUndefined();
  });

  // ---- F-34 / SF-34-02 : instructions portées par le projet ----

  it('expose le chemin des instructions du projet quand il en porte', () => {
    setup();
    service.getWorkspace.and.returnValue(of({ ...detail, instructionsPath: 'CLAUDE.md' }));

    component.selectWorkspace(summary);

    expect(component.instructionsPath()).toBe('CLAUDE.md');
  });

  it("n'affiche aucune instruction quand le projet n'en porte pas", () => {
    setup();
    component.selectWorkspace(summary); // `detail` ne porte pas `instructionsPath`

    expect(component.instructionsPath()).toBeNull();
  });

  it("ouvre l'explorateur sur le fichier d'instructions", () => {
    setup();
    const router = TestBed.inject(Router);
    const navigate = spyOn(router, 'navigate');
    service.getWorkspace.and.returnValue(
      of({ ...detail, instructionsPath: '.atelier/instructions.md' }),
    );
    component.selectWorkspace(summary);

    component.openInstructions();

    // Depuis SF-39-18, le fichier d'instructions s'ouvre dans le MÊME panneau que l'explorateur :
    // changer de route détruirait le terminal, et avec lui le flux du tour en cours.
    expect(component.filesExplorerOpen()).toBeTrue();
    expect(component.filesExplorerPath()).toBe('.atelier/instructions.md');
    expect(navigate.calls.mostRecent().args[0]).toEqual([]);
  });

  it("ne navigue nulle part si le projet ne porte pas d'instructions", () => {
    setup();
    const router = TestBed.inject(Router);
    const navigate = spyOn(router, 'navigate');
    component.selectWorkspace(summary);

    component.openInstructions();

    expect(navigate).not.toHaveBeenCalled();
  });

  it('un tour mené à son terme n\'est jamais marqué comme interrompu (non-régression F-30)', () => {
    const item = toThreadItem({
      id: 'm1',
      role: 'ASSISTANT',
      content: 'Terminé.',
      createdAt: '2026-08-25T00:00:00Z',
      terminal: {
        blocks: [
          { tool: 'bash', command: 'ls', toolUseId: null, output: 'a', hasOutput: true, error: false },
        ],
        omittedBlocks: 0,
        inputTokens: 10,
        outputTokens: 5,
        activeSeconds: 1,
      },
    });

    expect(item.interrupted).toBeFalse();
  });

  // ---------------------------- F-33 / SF-33-03 : invite d'autorisation

  /** Lance un run qui pose une demande d'autorisation et ne se termine pas. */
  function runAwaitingConfirmation(): void {
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onAction({ tool: 'bash', detail: 'rm -rf build' });
      handlers.onConfirmRequest!({ toolUseId: 'sevt_1', tool: 'bash', detail: 'rm -rf build' });
      return Promise.resolve();
    });
    component.draft.set('nettoie le projet');
    component.send();
  }

  it("F-33 : une demande d'autorisation pose l'invite avec sa commande", () => {
    setup();
    runAwaitingConfirmation();

    const pending = component.pendingConfirmation();
    expect(pending).not.toBeNull();
    expect(pending!.toolUseId).toBe('sevt_1');
    expect(pending!.detail).toBe('rm -rf build');
    expect(pending!.answering).toBeFalse();
  });

  it('F-33 : Autoriser envoie allow et laisse la résolution retirer l\'invite', () => {
    setup();
    runAwaitingConfirmation();
    service.confirmToolUse.and.returnValue(of(void 0));

    component.answerConfirmation(true);

    expect(service.confirmToolUse).toHaveBeenCalledWith('w1', {
      toolUseId: 'sevt_1',
      decision: 'allow',
      reason: undefined,
    });
    // L'invite ne disparaît qu'à la résolution relayée par le flux : c'est elle qui prouve que la
    // décision est arrivée jusqu'à la session.
    expect(component.pendingConfirmation()).not.toBeNull();
  });

  it('F-33 : Refuser envoie deny avec le motif saisi', () => {
    setup();
    runAwaitingConfirmation();
    service.confirmToolUse.and.returnValue(of(void 0));

    component.startDenying();
    component.setConfirmationReason('  Ne touche pas au dossier build.  ');
    component.answerConfirmation(false);

    expect(service.confirmToolUse).toHaveBeenCalledWith('w1', {
      toolUseId: 'sevt_1',
      decision: 'deny',
      reason: 'Ne touche pas au dossier build.',
    });
  });

  it('F-33 : une seconde décision est ignorée pendant l\'envoi de la première', () => {
    setup();
    runAwaitingConfirmation();
    service.confirmToolUse.and.returnValue(of(void 0));

    component.answerConfirmation(true);
    component.answerConfirmation(false);

    expect(service.confirmToolUse).toHaveBeenCalledTimes(1);
  });

  it('F-33 : la résolution retire l\'invite, et un refus par expiration est annoncé', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onConfirmRequest!({ toolUseId: 'sevt_1', tool: 'bash', detail: 'rm -rf build' });
      handlers.onConfirmResolved!({ toolUseId: 'sevt_1', decision: 'timeout' });
      return Promise.resolve();
    });

    component.draft.set('nettoie');
    component.send();

    expect(component.pendingConfirmation()).toBeNull();
    // Reformulé en F-47 / SF-47-02 : « Commande refusée » se lisait comme un refus DU SYSTÈME.
    expect(snackBar.open).toHaveBeenCalledWith(
      "Personne n'a répondu à la demande d'autorisation dans le délai imparti : la commande n'a "
        + 'pas été exécutée.',
      'Fermer',
      { duration: 8000 },
    );
  });

  // ---------------------------- F-47 / SF-47-01 : l'invite est peinte, et rappelee

  it("F-47 : la pose de l'invite force un cycle de rendu (bac à sable)", () => {
    setup();
    const tickSpy = spyOn(TestBed.inject(ApplicationRef), 'tick');

    runAwaitingConfirmation();

    // Sans ce forçage, le gabarit n'est relu qu'au prochain événement du flux — or le flux se tait :
    // le serveur attend la décision. C'est exactement le défaut observé en production.
    expect(tickSpy).toHaveBeenCalled();
  });

  it('F-47 : la résolution force elle aussi un cycle de rendu', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    let captured!: Parameters<AtelierService['streamAgent']>[2];
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      captured = handlers;
      handlers.onConfirmRequest!({ toolUseId: 'sevt_1', tool: 'bash', detail: 'rm -rf build' });
      return Promise.resolve();
    });
    component.draft.set('nettoie');
    component.send();

    const tickSpy = spyOn(TestBed.inject(ApplicationRef), 'tick');
    captured.onConfirmResolved!({ toolUseId: 'sevt_1', decision: 'timeout' });

    expect(tickSpy).toHaveBeenCalled();
  });

  it("F-47 : un cycle de rendu déjà en cours ne fait pas échouer la pose de l'invite", () => {
    setup();
    spyOn(TestBed.inject(ApplicationRef), 'tick').and.throwError(
      'ApplicationRef.tick is called recursively');

    runAwaitingConfirmation();

    // Le forçage est un confort, pas une condition : l'invite reste posée quoi qu'il arrive.
    expect(component.pendingConfirmation()).not.toBeNull();
  });

  // ------------------- F-47 / SF-47-03 : la peinture, prouvée plutôt que supposée
  //
  // Les tests de SF-47-01 espionnent `ApplicationRef.tick` et vérifient qu'il a été APPELÉ ; aucun
  // ne vérifiait qu'une invite était PEINTE. Ceux qui suivent n'appellent volontairement aucun
  // `detectChanges()` : c'est le code de l'écran qui doit peindre, sans qu'aucun événement ne suive.
  //
  // La vue est rattachée à l'`ApplicationRef` comme elle l'est en production (bootstrap →
  // `router-outlet` → écran). Sans ce rattachement, `tick()` ne parcourt aucune vue et le test ne
  // prouverait rien : il passerait même avec le forçage retiré.
  function attachLikeProduction(): void {
    TestBed.inject(ApplicationRef).attachView(fixture.componentRef.hostView);
  }

  it("F-47 : l'invite est peinte sans qu'aucun événement du flux ne suive (bac à sable)", () => {
    setup();
    attachLikeProduction();

    runAwaitingConfirmation();

    // Aucun `fixture.detectChanges()` ici : c'est tout l'objet du test.
    expect(fixture.nativeElement.querySelector('.terminal-ask')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.atelier-ask-recall')).not.toBeNull();
  });

  it("F-47 : l'invite est peinte au plus tard à la macrotâche suivante", fakeAsync(() => {
    setup();
    // Vue NON rattachée : la passe synchrone ne parcourt aucune vue et ne peint rien — exactement
    // ce qui arrive quand `tick()` est refusé (cycle déjà en cours) ou n'a rien à repeindre.
    runAwaitingConfirmation();
    expect(fixture.nativeElement.querySelector('.terminal-ask')).toBeNull();

    TestBed.inject(ApplicationRef).attachView(fixture.componentRef.hostView);
    // La reprise programmée sur la macrotâche suivante, et elle seule : aucun événement du flux.
    tick();

    expect(fixture.nativeElement.querySelector('.terminal-ask')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.atelier-ask-recall')).not.toBeNull();
    fixture.destroy();
    flush();
  }));

  it("F-47 : le rappel persistant n'est dans le DOM que tant qu'une décision est attendue", () => {
    setup();
    expect(fixture.nativeElement.querySelector('.atelier-ask-recall')).toBeNull();

    runAwaitingConfirmation();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.atelier-ask-recall')).not.toBeNull();

    component.pendingConfirmation.set(null);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.atelier-ask-recall')).toBeNull();
  });

  it("F-47 : « Voir la demande » ferme le panneau superposé", fakeAsync(() => {
    setup();
    runAwaitingConfirmation();
    component.filesExplorerOpen.set(true);

    component.focusPendingConfirmation();
    tick();

    expect(component.filesExplorerOpen()).toBeFalse();
  }));

  // ---------------------------- F-47 / SF-47-02 : le temps restant, l'expiration dite

  it('F-47 : le temps restant est calculé depuis le délai annoncé, et décroît', fakeAsync(() => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onConfirmRequest!({
        toolUseId: 'sevt_1', tool: 'bash', detail: 'rm -rf build', timeoutMs: 120_000,
      });
      return Promise.resolve();
    });
    component.draft.set('nettoie');
    component.send();

    expect(component.confirmationCountdown()).toBe('Il reste 2 min pour répondre');

    tick(61_000);
    expect(component.confirmationCountdown()).toBe('Il reste 59 s pour répondre');

    // Le minuteur ne doit pas survivre au test : la décision le coupe, la destruction aussi.
    component.pendingConfirmation.set(null);
    tick(2_000);
    fixture.destroy();
    flush();
  }));

  it("F-47 : aucun compte à rebours quand la gateway n'annonce pas de délai", () => {
    setup();
    // Le bac à sable (F-33) ne porte pas de délai : le fournisseur le tient, pas la gateway.
    runAwaitingConfirmation();

    expect(component.pendingConfirmation()!.deadline).toBeNull();
    expect(component.confirmationCountdown()).toBeNull();
  });

  it('F-47 : le compte à rebours ne descend jamais sous zéro', fakeAsync(() => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onConfirmRequest!({
        toolUseId: 'sevt_1', tool: 'bash', detail: 'rm -rf build', timeoutMs: 3_000,
      });
      return Promise.resolve();
    });
    component.draft.set('nettoie');
    component.send();

    tick(10_000);

    expect(component.confirmationCountdown()).toBe('Le délai est écoulé');
    fixture.destroy();
    flush();
  }));

  it("F-47 : l'expiration est dite pour ce qu'elle est, pas comme un refus", fakeAsync(() => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onConfirmRequest!({
        toolUseId: 'sevt_1', tool: 'bash', detail: 'rm -rf build', timeoutMs: 120_000,
      });
      handlers.onConfirmResolved!({ toolUseId: 'sevt_1', decision: 'timeout' });
      return Promise.resolve();
    });
    component.draft.set('nettoie');
    component.send();

    const message = snackBar.open.calls.mostRecent().args[0] as string;
    expect(message).toContain("Personne n'a répondu");
    expect(message).toContain('dans les 2 minutes');
    // « Commande refusée » se lisait comme un refus DU SYSTÈME : c'est ce mot qui devait partir.
    expect(message).not.toContain('Commande refusée');
    // La décision arrête le compte à rebours : plus rien ne décompte dans le vide.
    expect(component.confirmationCountdown()).toBeNull();
    tick(2_000);
    fixture.destroy();
    flush();
  }));

  it("F-47 : sans délai connu, l'expiration se replie sur « dans le délai imparti »", () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onConfirmRequest!({ toolUseId: 'sevt_1', tool: 'bash', detail: 'rm -rf build' });
      handlers.onConfirmResolved!({ toolUseId: 'sevt_1', decision: 'timeout' });
      return Promise.resolve();
    });
    component.draft.set('nettoie');
    component.send();

    expect(snackBar.open.calls.mostRecent().args[0] as string)
      .toContain('dans le délai imparti');
  });

  it('F-47 : la durée annoncée est dite en clair', () => {
    expect(delayLabel(120_000)).toBe('dans les 2 minutes');
    expect(delayLabel(60_000)).toBe('dans la minute');
    expect(delayLabel(30_000)).toBe('dans les 30 secondes');
    expect(delayLabel(null)).toBe('dans le délai imparti');
    expect(delayLabel(0)).toBe('dans le délai imparti');
  });

  it('F-47 : « Voir la demande » sans terminal monté ne lève pas', fakeAsync(() => {
    setup();
    component.activeWorkspaceId.set(null);
    fixture.detectChanges();

    expect(() => {
      component.focusPendingConfirmation();
      tick();
    }).not.toThrow();
  }));

  it('F-33 : une réponse refusée par le serveur retire l\'invite avec un message lisible', () => {
    setup();
    runAwaitingConfirmation();
    service.confirmToolUse.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 409 })));

    component.answerConfirmation(true);

    expect(component.pendingConfirmation()).toBeNull();
    expect(snackBar.open).toHaveBeenCalledWith(
      "L'exécution n'attend plus de réponse.", 'Fermer', jasmine.anything());
  });

  it('F-33 : la fin du run retire une invite restée en attente', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onConfirmRequest!({ toolUseId: 'sevt_1', tool: 'bash', detail: 'ls' });
      handlers.onDone({
        reply: 'Terminé.',
        changedFiles: [],
        inputTokens: 0,
        outputTokens: 0,
        activeSeconds: 0,
        interrupted: false,
      });
      return Promise.resolve();
    });

    component.draft.set('liste les fichiers');
    component.send();

    expect(component.pendingConfirmation()).toBeNull();
  });

  it("F-33 : la bascule enregistre l'option et dit qu'elle ne vaut pas pour la sandbox en cours", () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.activeDetail.set(detail);
    service.setAskBeforeBash.and.returnValue(of({ enabled: true, appliesToCurrentSession: false }));

    component.toggleAskBeforeBash();

    expect(service.setAskBeforeBash).toHaveBeenCalledWith('w1', true);
    expect(component.askBeforeBash()).toBeTrue();
    expect(component.togglingConfirmation()).toBeFalse();
    expect(snackBar.open).toHaveBeenCalledWith(
      jasmine.stringMatching('Prend effet à la prochaine sandbox'), 'Fermer', { duration: 6000 });
  });

  it('F-33 : un projet sans l\'option ne pose aucune invite (non-régression)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onAction({ tool: 'bash', detail: 'npm test' });
      handlers.onDone({
        reply: 'Tests OK.',
        changedFiles: [],
        inputTokens: 0,
        outputTokens: 0,
        activeSeconds: 0,
        interrupted: false,
      });
      return Promise.resolve();
    });

    component.draft.set('lance les tests');
    component.send();

    expect(component.pendingConfirmation()).toBeNull();
    expect(service.confirmToolUse).not.toHaveBeenCalled();
  });
  // ---- F-28 SF-28-16 : nommer et renommer un projet ----

  it('renomme le projet actif et met la liste à jour (F-28)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    dialog.open.and.returnValue({
      afterClosed: () => of('  Refonte SCRM  '),
    } as MatDialogRef<unknown, unknown>);
    service.renameWorkspace.and.returnValue(of({ ...detail, name: 'Refonte SCRM' }));

    component.renameActiveWorkspace();

    // Le nom est élagué avant l'appel.
    expect(service.renameWorkspace).toHaveBeenCalledWith('w1', 'Refonte SCRM');
    expect(component.workspaces()[0].name).toBe('Refonte SCRM');
    expect(snackBar.open.calls.mostRecent().args[0]).toBe('Projet renommé.');
  });

  it('un dialogue annulé ne renomme rien (F-28)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    dialog.open.and.returnValue({
      afterClosed: () => of(undefined),
    } as MatDialogRef<unknown, unknown>);

    component.renameActiveWorkspace();

    expect(service.renameWorkspace).not.toHaveBeenCalled();
  });

  it('un nom vide ne renomme rien (F-28)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    dialog.open.and.returnValue({
      afterClosed: () => of('   '),
    } as MatDialogRef<unknown, unknown>);

    component.renameActiveWorkspace();

    expect(service.renameWorkspace).not.toHaveBeenCalled();
  });

  it('un échec de renommage affiche un message lisible (F-28)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    dialog.open.and.returnValue({
      afterClosed: () => of('Nouveau nom'),
    } as MatDialogRef<unknown, unknown>);
    service.renameWorkspace.and.returnValue(throwError(() => new HttpErrorResponse({ status: 404 })));

    component.renameActiveWorkspace();

    expect(snackBar.open.calls.mostRecent().args[0]).toBe('Projet introuvable.');
  });
  // ---- F-69 / SF-69-02 : supprimer un projet depuis la liste ----

  it('la liste offre un menu de suppression sur chaque projet (F-69)', () => {
    setup();
    component.workspaces.set([summary, { ...summary, id: 'w2', name: 'essai', hostName: null }]);
    fixture.detectChanges();

    const triggers = (fixture.nativeElement as HTMLElement)
      .querySelectorAll('.workspace-menu-trigger');

    // Tous les projets, y compris celui qui n'est rattaché à aucun poste : c'est justement
    // l'essai que le PO veut pouvoir balayer, et /forge ne le montre pas.
    expect(triggers.length).toBe(2);
  });

  // ---- F-74 / SF-74-02 : le terminal du poste se nomme, et n'est pas un projet ----

  it('marque le terminal du poste de son icône, et lui retire le geste de suppression', () => {
    setup();
    component.workspaces.set([
      summary,
      { ...summary, id: 'wt1', name: 'Terminal du poste', hostTerminal: true },
    ]);
    fixture.detectChanges();

    const root = fixture.nativeElement as HTMLElement;
    const icons = Array.from(root.querySelectorAll('.workspace-list mat-icon[matListItemIcon]'))
      .map((icon) => icon.textContent?.trim());

    expect(icons).toContain('terminal');
    // Il n'est pas un projet : le supprimer comme tel produirait une recréation silencieuse au
    // clic suivant. Il se supprime AVEC SON POSTE.
    expect(root.querySelectorAll('.workspace-menu-trigger').length).toBe(1);
  });

  it('ouvre le dialogue en lui passant le nom du projet et son poste (F-69)', () => {
    setup();
    dialog.open.and.returnValue({ afterClosed: () => of(false) } as MatDialogRef<unknown, unknown>);

    component.deleteWorkspace({ ...summary, name: 'essai', hostName: 'Poste CAGIP' });

    const data = dialog.open.calls.mostRecent().args[1]?.data as {
      projectName: string;
      hostName: string | null;
    };
    expect(data.projectName).toBe('essai');
    expect(data.hostName).toBe('Poste CAGIP');
  });

  it('un dialogue annulé ne supprime rien (F-69)', () => {
    setup();
    dialog.open.and.returnValue({ afterClosed: () => of(false) } as MatDialogRef<unknown, unknown>);

    component.deleteWorkspace(summary);

    expect(service.deleteWorkspace).not.toHaveBeenCalled();
    expect(component.workspaces().length).toBe(1);
  });

  it('supprime le projet confirmé et retire sa ligne (F-69)', () => {
    setup();
    dialog.open.and.returnValue({ afterClosed: () => of(true) } as MatDialogRef<unknown, unknown>);
    service.deleteWorkspace.and.returnValue(of(void 0));

    component.deleteWorkspace(summary);

    expect(service.deleteWorkspace).toHaveBeenCalledOnceWith('w1');
    expect(component.workspaces()).toEqual([]);
    // Le message répond à la question qui fait hésiter, une dernière fois.
    expect(snackBar.open.calls.mostRecent().args[0]).toContain('machine');
  });

  it('supprimer le projet OUVERT referme le terminal (F-69)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    dialog.open.and.returnValue({ afterClosed: () => of(true) } as MatDialogRef<unknown, unknown>);
    service.deleteWorkspace.and.returnValue(of(void 0));

    component.deleteWorkspace(summary);

    expect(component.activeWorkspaceId()).toBeNull();
  });

  it('un échec réseau laisse la liste intacte (F-69)', () => {
    // Une ligne qui disparaît sans que le serveur ait confirmé reviendrait au chargement suivant —
    // et le doute porterait alors sur ce qui a réellement été effacé.
    setup();
    dialog.open.and.returnValue({ afterClosed: () => of(true) } as MatDialogRef<unknown, unknown>);
    service.deleteWorkspace.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 500 })),
    );

    component.deleteWorkspace(summary);

    expect(component.workspaces().length).toBe(1);
    expect(snackBar.open.calls.mostRecent().args[0]).toContain("n'a pas pu être supprimé");
  });

  it('un 404 retire la ligne : l\'écran était en retard (F-69)', () => {
    setup();
    dialog.open.and.returnValue({ afterClosed: () => of(true) } as MatDialogRef<unknown, unknown>);
    service.deleteWorkspace.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 404 })),
    );

    component.deleteWorkspace(summary);

    expect(component.workspaces()).toEqual([]);
    expect(snackBar.open.calls.mostRecent().args[0]).toContain('déjà été supprimé');
  });


  // ---- F-37 SF-37-02 : modifications du tour dans le fil ----

  it('mode Terminal : les modifications du tour rejoignent le fil, repliées (F-37)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onDone({
        reply: "C'est fait.",
        changedFiles: ['src/main.ts'],
        inputTokens: 0,
        outputTokens: 0,
        activeSeconds: 0,
        interrupted: false,
        diffs: [
          {
            path: 'src/main.ts',
            added: false,
            diff: '@@ -1,1 +1,1 @@\n-un\n+deux',
            addedLines: 1,
            removedLines: 1,
            omittedLines: 0,
            unreadable: false,
          },
        ],
      });
      return Promise.resolve();
    });

    component.draft.set('Corrige');
    component.send();

    const last = component.messages()[component.messages().length - 1];
    expect(last.diffs!.length).toBe(1);
    expect(last.diffs![0].path).toBe('src/main.ts');
    expect(last.diffs![0].addedLines).toBe(1);
    expect(last.diffs![0].expanded).toBeFalse();
  });

  it('mode Terminal : un flux sans modifications laisse le tour tel qu\'avant F-37', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('HOSTED_SANDBOX');
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onDone({
        reply: 'Rien à changer.',
        changedFiles: [],
        inputTokens: 0,
        outputTokens: 0,
        activeSeconds: 0,
        interrupted: false,
      });
      return Promise.resolve();
    });

    component.draft.set('Regarde');
    component.send();

    const last = component.messages()[component.messages().length - 1];
    expect(last.diffs).toEqual([]);
  });

  it('restitue les modifications d\'un tour Terminal depuis l\'historique (F-37)', () => {
    const item = toThreadItem({
      id: 'm1',
      role: 'ASSISTANT',
      content: "C'est fait.",
      createdAt: '2026-08-26T00:00:00Z',
      terminal: {
        blocks: [],
        omittedBlocks: 0,
        inputTokens: 0,
        outputTokens: 0,
        activeSeconds: 0,
        diffs: [
          {
            path: 'src/main.ts',
            added: true,
            diff: '@@ -0,0 +1,1 @@\n+un',
            addedLines: 1,
            removedLines: 0,
            omittedLines: 0,
            unreadable: false,
          },
        ],
      },
    });

    expect(item.diffs!.length).toBe(1);
    expect(item.diffs![0].added).toBeTrue();
    expect(item.diffs![0].expanded).toBeFalse();
  });

  it('un tour d\'historique sans modifications reste sans section (non-régression F-37)', () => {
    const item = toThreadItem({
      id: 'm1',
      role: 'ASSISTANT',
      content: 'Tests verts.',
      createdAt: '2026-08-26T00:00:00Z',
      terminal: {
        blocks: [],
        omittedBlocks: 0,
        inputTokens: 0,
        outputTokens: 0,
        activeSeconds: 0,
      },
    });

    expect(item.diffs).toBeUndefined();
  });
  // --- Reprise du fil (F-39 / SF-39-04) ------------------------------------------------------

  it('ne propose aucun choix de reprise sur un projet actif', () => {
    setup();
    component.selectWorkspace({ ...summary, id: 'w-resume' });

    expect(service.getResume).toHaveBeenCalledWith('w-resume');
    expect(component.resumeChoice()).toBeFalse();
  });

  it('propose le choix de reprise sur un projet inactif', () => {
    setup();
    service.getResume.and.returnValue(
      of({
        turns: 6,
        lastMessageAt: '2026-08-01T10:00:00Z',
        threadStartedAt: null,
        prompt: 'IDLE' as const,
      }),
    );

    component.selectWorkspace({ ...summary, id: 'w-resume' });

    expect(component.resumeChoice()).toBeTrue();
    expect(component.resumeTurns()).toBe(6);
  });

  it('« reprendre le fil » ferme la proposition sans rien appeler', () => {
    setup();
    service.getResume.and.returnValue(
      of({ turns: 3, lastMessageAt: null, threadStartedAt: null, prompt: 'IDLE' as const }),
    );
    component.selectWorkspace({ ...summary, id: 'w-resume' });

    component.keepThread();

    expect(component.resumeChoice()).toBeFalse();
    expect(service.restartThread).not.toHaveBeenCalled();
  });

  it('« repartir à neuf » appelle le service, ferme la proposition et le dit', () => {
    setup();
    service.getResume.and.returnValue(
      of({ turns: 3, lastMessageAt: null, threadStartedAt: null, prompt: 'IDLE' as const }),
    );
    service.restartThread.and.returnValue(
      of({
        turns: 0,
        lastMessageAt: null,
        threadStartedAt: '2026-09-06T00:00:00Z',
        prompt: 'NONE' as const,
      }),
    );
    component.selectWorkspace({ ...summary, id: 'w-resume' });

    component.restartThread();

    expect(service.restartThread).toHaveBeenCalledWith('w-resume');
    expect(component.resumeChoice()).toBeFalse();
    expect(component.resumeTurns()).toBe(0);
    expect(snackBar.open).toHaveBeenCalled();
  });

  it('un état de reprise illisible ne bloque pas le travail', () => {
    setup();
    service.getResume.and.returnValue(throwError(() => new HttpErrorResponse({ status: 500 })));

    component.selectWorkspace({ ...summary, id: 'w-resume' });

    expect(component.resumeChoice()).toBeFalse();
  });
  // ------------------------------------------------- SF-38-16 : projet sur ma machine

  // « SUR MA MACHINE » A DISPARU DE CET ÉCRAN (F-72 / SF-72-04) : on ne part plus du projet. On
  // connecte un poste depuis l'accueil de la Forge, puis on lui ajoute des projets en cliquant les
  // dossiers de sa racine — le nom n'est demandé qu'une fois.

  it('shows the machine folder only once the runner has declared it', () => {
    setup();
    fixture.detectChanges();
    component.activeWorkspaceId.set('w1');
    // Projet d'archive : aucun dossier de machine à afficher.
    expect(component.localFolder()).toBeNull();

    component.workspaces.set([
      { ...summary, id: 'w1', source: 'LOCAL' },
    ]);
    // La racine est celle du POSTE (F-48 / SF-48-03) : elle vient de l'état du runner, pas du
    // projet — c'est une propriété de la machine, et elle n'existe qu'une fois un runner appairé.
    component.runnerStatus.set({ connected: true, lastSeenAt: null, rootName: 'dev' });
    expect(component.localFolder()).toBe('dev');

    // Projet local dont aucune machine ne s'est encore appairée : rien plutôt qu'un nom inventé.
    component.runnerStatus.set({ connected: false, lastSeenAt: null });
    expect(component.localFolder()).toBeNull();
  });

  // ------------------------------------------------- SF-39-13 : le plan de travail

  it('shows the plan sent during a turn and replaces it on update', () => {
    setup();
    const captured: { onPlan?: (steps: { title: string; status: string }[]) => void } = {};
    service.streamChat.and.callFake((_id: string, _msg: string, handlers: typeof captured) => {
      captured.onPlan = handlers.onPlan;
      return Promise.resolve();
    });
    component.activeWorkspaceId.set('w1');
    // Le plan n'existe que sur la boucle maison : c'est elle qui le pose (F-39 / SF-39-13).
    component.engine.set('LOCAL_MACHINE');
    component.draft.set('vas-y');
    component.send();

    captured.onPlan?.([{ title: 'Lire', status: 'active' }]);
    expect(component.execStreaming()?.plan).toEqual([{ title: 'Lire', status: 'active' }]);

    // Remplacement, jamais fusion : le dernier plan est celui qui vaut.
    captured.onPlan?.([
      { title: 'Lire', status: 'done' },
      { title: 'Écrire', status: 'active' },
    ]);
    expect(component.execStreaming()?.plan).toHaveSize(2);
    expect(component.execStreaming()?.plan?.[0].status).toBe('done');
  });

  // ------------------------------------------------- SF-39-18 : l'explorateur ne tue plus le tour

  it('opens the file explorer as an overlay, without navigating away from the terminal', () => {
    setup();
    component.activeWorkspaceId.set('w1');

    const navigate = spyOn(TestBed.inject(Router), 'navigate').and.resolveTo(true);

    component.openFileExplorer();

    // Le panneau s'ouvre, le terminal reste monté : c'est ce qui garde vivant le flux du tour.
    expect(component.filesExplorerOpen()).toBeTrue();
    // Aucune navigation de ROUTE : seul un paramètre de requête change.
    expect(navigate.calls.mostRecent().args[0]).toEqual([]);
    expect(
      (navigate.calls.mostRecent().args[1] as { queryParams: Record<string, unknown> })
        .queryParams['vue'],
    ).toBe('fichiers');
  });

  it('closes the overlay and clears the query parameter', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    const navigate = spyOn(TestBed.inject(Router), 'navigate').and.resolveTo(true);
    component.openFileExplorer();

    component.closeFileExplorer();

    expect(component.filesExplorerOpen()).toBeFalse();
    expect(
      (navigate.calls.mostRecent().args[1] as { queryParams: Record<string, unknown> })
        .queryParams['vue'],
    ).toBeNull();
  });

  it('opens a given file in the same overlay rather than on its own route', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    spyOn(TestBed.inject(Router), 'navigate').and.resolveTo(true);

    // Même panneau que l'explorateur : ouvrir un fichier — celui d'instructions compris — ne doit
    // pas non plus détruire le terminal (F-39 / SF-39-18).
    component.openFileExplorer('CLAUDE.md');

    expect(component.filesExplorerOpen()).toBeTrue();
    expect(component.filesExplorerPath()).toBe('CLAUDE.md');
  });

  // ------------------------------------------------- SF-38-20 : tout autoriser pour ce message

  it('sends the blanket approval only when asked for it', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    service.confirmChatToolUse.and.returnValue(of(void 0));
    component.pendingConfirmation.set({
      toolUseId: 'tu1',
      tool: 'bash',
      detail: 'npm install',
      reason: '',
      deadline: null,
      timeoutMs: null,
      denying: false,
      answering: false,
      source: 'LOCAL_MACHINE',
    });

    component.answerConfirmation(true, true);

    const decision = service.confirmChatToolUse.calls.mostRecent().args[1];
    expect(decision.decision).toBe('allow');
    expect(decision.allowAll).toBeTrue();
  });

  it('does not send the blanket approval on a plain authorisation', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    service.confirmChatToolUse.and.returnValue(of(void 0));
    component.pendingConfirmation.set({
      toolUseId: 'tu1',
      tool: 'bash',
      detail: 'npm install',
      reason: '',
      deadline: null,
      timeoutMs: null,
      denying: false,
      answering: false,
      source: 'LOCAL_MACHINE',
    });

    component.answerConfirmation(true);

    // Autoriser une commande n'autorise pas les suivantes : ce sont deux gestes distincts.
    expect(service.confirmChatToolUse.calls.mostRecent().args[1].allowAll).toBeUndefined();
  });

  // --------------------------------------- SF-121-02-FE : toujours autoriser cette commande

  /** Pose une invite en attente, telle que le flux la produit. */
  function pendAsk(allowAlwaysOffered = true): void {
    component.pendingConfirmation.set({
      toolUseId: 'tu1',
      tool: 'bash',
      detail: 'git push',
      reason: '',
      deadline: null,
      timeoutMs: null,
      denying: false,
      answering: false,
      source: 'LOCAL_MACHINE',
      allowAlwaysOffered,
    });
  }

  it('sends the persistent rule only when the user asked for it (F-121 / SF-121-02-FE)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    service.confirmChatToolUse.and.returnValue(of(void 0));
    pendAsk();

    component.answerConfirmation(true, false, true);

    const decision = service.confirmChatToolUse.calls.mostRecent().args[1];
    expect(decision.decision).toBe('allow');
    expect(decision.alwaysAllowCommand).toBeTrue();
    // La règle persistante n'est pas un blanket de tour : les deux gestes restent distincts.
    expect(decision.allowAll).toBeUndefined();
  });

  it('never sends the persistent rule on a plain authorisation (F-121 / SF-121-02-FE)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    service.confirmChatToolUse.and.returnValue(of(void 0));
    pendAsk();

    component.answerConfirmation(true);
    expect(service.confirmChatToolUse.calls.mostRecent().args[1].alwaysAllowCommand)
      .toBeUndefined();

    component.pendingConfirmation.update((c) => (c ? { ...c, answering: false } : c));
    component.answerConfirmation(true, true);
    expect(service.confirmChatToolUse.calls.mostRecent().args[1].alwaysAllowCommand)
      .toBeUndefined();
  });

  it('keeps the offer across a confirm_state replay of the SAME ask (F-121 / SF-121-02-FE)', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    pendAsk();

    // L'aparté `confirm_state` (SF-84-03) rejoue la MÊME demande, sans le drapeau : le bouton ne
    // doit pas disparaître sous les yeux de l'utilisateur.
    component['showConfirmation'](
      { toolUseId: 'tu1', tool: 'bash', detail: 'git push', timeoutMs: 20000 },
      'LOCAL_MACHINE',
    );
    expect(component.pendingConfirmation()?.allowAlwaysOffered).toBeTrue();

    // Une AUTRE demande sans drapeau, elle, ne l'hérite pas : repli sûr.
    component['showConfirmation'](
      { toolUseId: 'tu2', tool: 'bash', detail: 'rm -rf build' },
      'LOCAL_MACHINE',
    );
    expect(component.pendingConfirmation()?.allowAlwaysOffered).toBeFalse();
  });

  // ------------------------------------------------- SF-39-19 : parler pendant qu'il travaille

  it('deposits a steer instead of opening a second turn while one is running', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('LOCAL_MACHINE');
    service.steerChat.and.returnValue(of({ steerId: 's1', turnId: 't1' }));
    service.streamChat.and.returnValue(Promise.resolve());
    // Un tour est déjà en cours.
    component.submitting.set(true);
    component.draft.set('en fait, saute les tests');

    component.send();

    expect(service.steerChat).toHaveBeenCalledWith('w1', 'en fait, saute les tests', null, false);
    // Aucun second tour n'est ouvert : c'est une précision, pas une nouvelle demande.
    expect(service.streamChat).not.toHaveBeenCalled();
    // Et elle apparaît tout de suite dans le fil : l'utilisateur doit voir ce qu'il vient de dire.
    expect(component.messages().at(-1)?.content).toBe('en fait, saute les tests');
    expect(component.messages().at(-1)?.steer).toEqual({ steerId: 's1', status: 'pending' });
    expect(component.draft()).toBe('');
  });

  it('F-282 / SF-282-02 : une capture collée pendant un tour rejoint la précision, visible dans sa bulle', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('LOCAL_MACHINE');
    service.steerChat.and.returnValue(of({ steerId: 's1', turnId: 't1' }));
    component.submitting.set(true);
    component.depositNotices.set([
      { id: 'a', path: '.atelier/entrees/capture.png', sizeLabel: '100 Ko', depositId: 'dep-1', size: 102_993 },
    ]);
    component.draft.set('entre temps [Image #1 = .atelier/entrees/capture.png]');

    component.send();

    expect(service.streamChat).not.toHaveBeenCalled();
    const precisionItem = component.messages().at(-1);
    expect(precisionItem?.steer).toEqual({ steerId: 's1', status: 'pending' });
    expect(precisionItem?.files).toEqual([{ path: '.atelier/entrees/capture.png', size: 102_993, id: 'dep-1' }]);
    // Les puces partent avec la précision : le composer est vidé.
    expect(component.depositNotices()).toEqual([]);
  });

  it('F-282 / SF-282-02 : une précision sans pièce jointe ne porte pas de fichiers', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('LOCAL_MACHINE');
    service.steerChat.and.returnValue(of({ steerId: 's1', turnId: 't1' }));
    component.submitting.set(true);
    component.draft.set('et aussi le ticket');

    component.send();

    expect(component.messages().at(-1)?.files).toBeUndefined();
  });

  describe('un message pendant un tour devient une précision (F-84 / SF-84-06)', () => {
    let handlers: AtelierStreamHandlers;

    /** Un tour lancé depuis l'écran, dont on garde la main sur le flux. */
    function startTurn(content = 'corrige le bug'): void {
      setup();
      // Projet sur un poste : la boucle maison, seule à connaître la précision. Le rafraîchissement
      // de fin de tour relit le moteur — il doit rester le même.
      service.getEngine.and.returnValue(of({
        engine: 'LOCAL_MACHINE' as const, runnerConnected: true, runnerLastSeenAt: null,
        recommendRunner: false, recommendReason: null,
      }));
      component.activeWorkspaceId.set('w1');
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.and.callFake((_id, _message, h) => {
        handlers = h;
        h.onStarted?.({ turnId: 't1', startedAt: Date.now() });
        return new Promise<void>(() => undefined);
      });
      component.draft.set(content);
      component.send();
    }

    function precision(content: string): AtelierThreadItem | undefined {
      return component.messages().find((m) => m.steer && m.content === content);
    }

    it('shows the precision as pending, then taken into account at step N, without a duplicate', () => {
      startTurn();
      service.steerChat.and.returnValue(of({ steerId: 's1', turnId: 't1' }));
      component.draft.set('saute les tests');

      component.send();

      expect(service.streamChat).toHaveBeenCalledTimes(1);
      expect(precision('saute les tests')?.steer).toEqual({ steerId: 's1', status: 'pending' });

      handlers.onSteerQueued?.({ steerId: 's1', text: 'saute les tests' });
      expect(component.messages().filter((m) => m.content === 'saute les tests').length)
        .withContext('l’annonce du tour ne double pas la précision déjà affichée')
        .toBe(1);

      handlers.onSteerApplied?.({ steerId: 's1', step: 3 });
      expect(precision('saute les tests')?.steer).toEqual({ steerId: 's1', status: 'applied', step: 3 });
    });

    it('binds the announcement to the precision even when it arrives before the HTTP answer', () => {
      startTurn();
      const answer = new Subject<{ steerId: string; turnId: string }>();
      service.steerChat.and.returnValue(answer.asObservable());
      component.draft.set('ajoute un test');
      component.send();

      handlers.onSteerQueued?.({ steerId: 's7', text: 'ajoute un test' });
      answer.next({ steerId: 's7', turnId: 't1' });

      expect(component.messages().filter((m) => m.content === 'ajoute un test').length).toBe(1);
      expect(precision('ajoute un test')?.steer?.steerId).toBe('s7');
    });

    it('keeps the terminal in a turn when the precision opens a follow-up turn, and says so', () => {
      startTurn();
      service.steerChat.and.returnValue(of({ steerId: 's1', turnId: 't1' }));
      component.draft.set('et le changelog');
      component.send();

      handlers.onDone({ reply: 'Corrigé.', actions: [], messageId: 'm1', followUp: true });
      handlers.onSteerFollowUp?.({ steerId: 's1' });

      expect(component.submitting()).withContext('le tour de suite est en cours').toBeTrue();
      expect(component.execStreaming()).not.toBeNull();
      expect(component.messages().some((m) => m.role === 'ASSISTANT' && m.content === 'Corrigé.'))
        .toBeTrue();
      expect(precision('et le changelog')?.steer?.status).toBe('followup');

      handlers.onDone({ reply: 'Changelog à jour.', actions: [], messageId: 'm2', followUp: false });
      expect(component.submitting()).toBeFalse();
    });

    it('marks the precision as not taken into account when the turn stops', () => {
      startTurn();
      service.steerChat.and.returnValue(of({ steerId: 's1', turnId: 't1' }));
      component.draft.set('et déploie');
      component.send();

      handlers.onSteersDropped?.({ steerIds: ['s1'] });

      expect(precision('et déploie')?.steer?.status).toBe('dropped');
    });

    it('sends the precision as a new message once the turn ends when the gateway says no_live_turn', () => {
      startTurn();
      service.steerChat.and.returnValue(throwError(() => new HttpErrorResponse({
        status: 409, error: { error: 'no_live_turn', message: 'fini' },
      })));
      component.draft.set('et le changelog');
      component.send();
      expect(service.streamChat).toHaveBeenCalledTimes(1);

      handlers.onDone({ reply: 'Corrigé.', actions: [], messageId: 'm1' });

      expect(service.streamChat).toHaveBeenCalledTimes(2);
      expect(service.streamChat.calls.mostRecent().args[1]).toBe('et le changelog');
      expect(component.messages().filter((m) => m.content === 'et le changelog').length).toBe(1);
      expect(snackBar.open).not.toHaveBeenCalled();
    });

    it('turns a send into a precision when the gateway says a turn was already running', () => {
      setup();
      component.activeWorkspaceId.set('w1');
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.and.callFake((_id, _message, h) => {
        handlers = h;
        return new Promise<void>(() => undefined);
      });
      component.draft.set('lance les tests');
      component.send();

      handlers.onSteered?.({ steerId: 's9', turnId: 't0', startedAt: Date.now() - 60_000 });
      handlers.onStarted?.({ turnId: 't0', startedAt: Date.now() - 60_000 });
      handlers.onSteerQueued?.({ steerId: 's9', text: 'lance les tests' });

      const item = component.messages().find((m) => m.content === 'lance les tests');
      expect(item?.steer).toEqual({ steerId: 's9', status: 'pending' });
      expect(component.messages().filter((m) => m.content === 'lance les tests').length).toBe(1);
      expect(component.submitting()).toBeTrue();

      service.getHistory.calls.reset();
      handlers.onError('provider_error');
      expect(component.messages().some((m) => m.content === 'lance les tests'))
        .withContext('une précision acceptée a été persistée : une erreur du tour ne la retire pas')
        .toBeTrue();
    });

    it('reloads the thread at the end of a turn it joined by a send', () => {
      setup();
      component.activeWorkspaceId.set('w1');
      component.engine.set('LOCAL_MACHINE');
      service.streamChat.and.callFake((_id, _message, h) => {
        handlers = h;
        return new Promise<void>(() => undefined);
      });
      component.draft.set('lance les tests');
      component.send();
      handlers.onSteered?.({ steerId: 's9', turnId: 't0', startedAt: Date.now() });
      service.getHistory.calls.reset();

      handlers.onDone({ reply: 'Tests verts.', actions: [], messageId: 'm0' });

      expect(service.getHistory).toHaveBeenCalledWith('w1', null);
      expect(component.submitting()).toBeFalse();
    });
  });

  it('opens a normal turn when nothing is running', () => {
    setup();
    component.activeWorkspaceId.set('w1');
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.returnValue(Promise.resolve());
    component.draft.set('construis le projet');

    component.send();

    expect(service.streamChat).toHaveBeenCalled();
    expect(service.steerChat).not.toHaveBeenCalled();
  });
});


// ---- F-30 SF-30-10 : ouvrir un projet (et son terminal) depuis l'URL ----

describe('AtelierComponent — projet demandé par l\'URL (F-30 SF-30-10)', () => {
  let service: jasmine.SpyObj<AtelierService>;
  let snackBar: jasmine.SpyObj<MatSnackBar>;
  /** L'adresse qui change après l'ouverture (F-179 / F-199) : passation, « précédent », clic du Fil. */
  let params$: BehaviorSubject<ParamMap>;

  function setupWithUrl(id: string | null, mode: string | null, query: Record<string, string> = {}) {
    params$ = new BehaviorSubject<ParamMap>(convertToParamMap(id ? { id } : {}));
    service = jasmine.createSpyObj<AtelierService>('AtelierService', [
      'createWorkspace', 'listWorkspaces', 'getWorkspace',
      'getEngine', 'getFile', 'writeFile',
      'importLibrary', 'chat', 'streamChat', 'streamAgent', 'resetAgentSession', 'getHistory', 'getLanes', 'getResume', 'restartThread',
      'attachTurn',
      'getTurnState',
    ]);
    const apiKeyService = jasmine.createSpyObj<ApiKeyService>('ApiKeyService', ['getStatus']);
    snackBar = jasmine.createSpyObj<MatSnackBar>('MatSnackBar', ['open']);
    const dialog = jasmine.createSpyObj<MatDialog>('MatDialog', ['open']);

    const urlSummary: WorkspaceSummary = {
      id: 'w1', name: 'projet', createdAt: '2026-08-26T00:00:00Z', source: 'ARCHIVE', gitRepo: null,
    };
    const urlDetail: WorkspaceDetail = {
      id: 'w1', name: 'projet', fileCount: 0, files: [], createdAt: '2026-08-26T00:00:00Z',
      source: 'ARCHIVE', gitRepoUrl: null, gitRepo: null, gitBranch: null, truncated: false,
    };
    const urlStatus: ApiKeyStatus = {
      present: false, maskedKey: null, last4: null, provider: null, mode: 'HOSTED',
      validatedAt: null, createdAt: null,
    };
    service.listWorkspaces.and.returnValue(of([urlSummary]));
    service.getWorkspace.and.returnValue(of(urlDetail));
    service.getHistory.and.returnValue(of([]));
    // F-226 / SF-226-03 : les fils actifs sont relus à chaque fin de tour — aucun par défaut.
    service.getLanes.and.returnValue(of({ lanes: [] }));
    // F-84 / SF-84-02 : par défaut, aucun tour n'est en cours — se rebrancher ne trouve rien et
    // rend simplement de quoi se détacher.
    service.attachTurn.and.returnValue(new AbortController());
    service.getTurnState.and.returnValue(
      of({ live: false, turnId: null, cursor: 0, startedAt: null, pending: null }),
    );
    service.getEngine.and.returnValue(of({
      engine: 'HOSTED_SANDBOX' as const, runnerConnected: false, runnerLastSeenAt: null,
      recommendRunner: false, recommendReason: null,
    }));
    // SF-39-04 : par défaut, la reprise du fil ne demande rien.
    service.getResume.and.returnValue(
      of({ turns: 0, lastMessageAt: null, threadStartedAt: null, prompt: 'NONE' as const }),
    );
    apiKeyService.getStatus.and.returnValue(of(urlStatus));

    TestBed.resetTestingModule();
    TestBed.configureTestingModule({
      imports: [AtelierComponent],
      providers: [
        provideNoopAnimations(),
        // F-70 / SF-70-01 : l'écran prend une place au registre des terminaux vivants.
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AtelierService, useValue: service },
        { provide: ApiKeyService, useValue: apiKeyService },
        { provide: MatSnackBar, useValue: snackBar },
        { provide: MatDialog, useValue: dialog },
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: {
              paramMap: { get: (k: string) => (k === 'id' ? id : null) },
              queryParamMap: { get: (k: string) => (k === 'mode' ? mode : query[k] ?? null) },
            },
            // Panneau d'explorateur piloté par `?vue=` (F-39 / SF-39-18) : aucun ici.
            queryParamMap: of({ get: () => null } as unknown as ParamMap),
            paramMap: params$,
          },
        },
      ],
    });
    const fixture = TestBed.createComponent(AtelierComponent);
    fixture.detectChanges();
    return fixture;
  }

  it('sélectionne le projet nommé dans l\'URL et l\'ouvre dans le terminal', () => {
    const fixture = setupWithUrl('w1', null);

    expect(fixture.componentInstance.activeWorkspaceId()).toBe('w1');
    // F-39 / SF-39-08 : un projet ouvert EST un terminal, sans qu'aucun mode ne soit demandé.
    expect(fixture.nativeElement.querySelector('app-atelier-terminal')).not.toBeNull();
  });

  it('clic du Fil pendant un tour (F-199 / SF-199-02) : l\'adresse change, B s\'affiche, rien de A ne reste', () => {
    const fixture = setupWithUrl('w1', null);
    const component = fixture.componentInstance;
    const other: WorkspaceSummary = {
      id: 'w9', name: 'autre', createdAt: '2026-10-16T00:00:00Z', source: 'ARCHIVE', gitRepo: null,
      hostId: 'h-edenred', hostName: 'EDENRED',
    };
    component.workspaces.set([...component.workspaces(), other]);
    component.engine.set('LOCAL_MACHINE');
    service.streamChat.and.callFake(() => new Promise<void>(() => undefined));
    component.draft.set('lance les tests');
    component.send();
    expect(component.submitting()).toBeTrue();

    params$.next(convertToParamMap({ id: 'w9' }));
    fixture.detectChanges();

    expect(component.activeWorkspaceId()).toBe('w9');
    expect(component.submitting()).toBeFalse();
    expect(TestBed.inject(CurrentClientService).ref()).toBe('h-edenred');
  });

  it('F-245 / SF-245-03 : ?chantier=3&message=m4 (ligne-lien) met le chantier 3 au volet de gauche et vise la réponse', () => {
    const fixture = setupWithUrl('w1', null, { chantier: '3', message: 'm4' });
    const component = fixture.componentInstance;

    expect(component.activeWorkspaceId()).toBe('w1');
    expect(component.paneLayout().left).toBe(3);
    expect(component.chatLane()).toBe(3);
    // Le fil lu est celui du chantier 3.
    expect(service.getHistory).toHaveBeenCalledWith('w1', 3);
    expect(component.focusMessageId()).toBe('m4');
  });

  it('F-245 / SF-245-03 : un ?chantier= invalide est ignoré, le sujet s\'ouvre normalement', () => {
    const fixture = setupWithUrl('w1', null, { chantier: 'abc' });
    const component = fixture.componentInstance;

    expect(component.activeWorkspaceId()).toBe('w1');
    expect(component.chatLane()).toBeNull();
    expect(component.focusMessageId()).toBeNull();
  });

  it('accepte et ignore ?mode=terminal des liens antérieurs (F-30 SF-30-10)', () => {
    const fixture = setupWithUrl('w1', 'terminal');

    expect(fixture.componentInstance.activeWorkspaceId()).toBe('w1');
    expect(fixture.nativeElement.querySelector('app-atelier-terminal')).not.toBeNull();
  });

  it('un brouillon venu du Radar se dépose dans la saisie sans être envoyé, puis quitte l\'état (F-103)', () => {
    const before = history.state;
    history.replaceState({ ...(before ?? {}), radarDraft: 'Aide-moi à ajuster cette réponse.' }, '');
    try {
      const fixture = setupWithUrl('w1', null);

      expect(fixture.componentInstance.draft()).toBe('Aide-moi à ajuster cette réponse.');
      expect(service.streamAgent).not.toHaveBeenCalled();
      expect(service.chat).not.toHaveBeenCalled();
      expect((history.state as Record<string, unknown>)['radarDraft']).toBeUndefined();
    } finally {
      history.replaceState(before, '');
    }
  });

  it('sans identifiant, le comportement est inchangé (non-régression)', () => {
    const fixture = setupWithUrl(null, null);

    expect(fixture.componentInstance.activeWorkspaceId()).toBeNull();
    expect(fixture.nativeElement.querySelector('app-atelier-terminal')).toBeNull();
    expect(snackBar.open).not.toHaveBeenCalled();
  });

  it('un projet inconnu retombe sur l\'écran habituel avec un message', () => {
    const fixture = setupWithUrl('inconnu', 'terminal');
    // F-292 / SF-292-04 : le devenir est demandé d'abord ; un 404 = vraiment introuvable.
    TestBed.inject(HttpTestingController).expectOne('/api/workspaces/inconnu/devenir')
      .flush({ message: 'introuvable' }, { status: 404, statusText: 'Not Found' });

    expect(fixture.componentInstance.activeWorkspaceId()).toBeNull();
    expect(fixture.nativeElement.querySelector('app-atelier-terminal')).toBeNull();
    expect(snackBar.open.calls.mostRecent().args[0]).toBe('Projet introuvable.');
  });

  it('F-292 : un lien vers un sujet fusionné ouvre sa cible et le dit', () => {
    setupWithUrl('opera', 'terminal');
    const router = TestBed.inject(Router);
    spyOn(router, 'navigate').and.returnValue(Promise.resolve(true));
    TestBed.inject(HttpTestingController).expectOne('/api/workspaces/opera/devenir').flush({
      id: 'opera', name: 'pentest-opera', state: 'MERGED', archivedAt: '2026-12-09T10:00:00Z', restoreUntil: null,
      mergedIntoId: 'pentests', mergedIntoName: 'pentests',
    });

    expect(router.navigate).toHaveBeenCalledWith(['/atelier', 'pentests']);
    expect(snackBar.open.calls.mostRecent().args[0]).toContain('fusionné dans « pentests »');
  });

  it('F-292 : un lien vers un sujet à la corbeille le dit, avec [Restaurer]', () => {
    setupWithUrl('aemi', 'terminal');
    TestBed.inject(HttpTestingController).expectOne('/api/workspaces/aemi/devenir').flush({
      id: 'aemi', name: 'pentest-aemi', state: 'TRASHED', archivedAt: '2026-12-09T10:00:00Z',
      restoreUntil: '2027-01-08T10:00:00Z', mergedIntoId: null, mergedIntoName: null,
    });

    const args = snackBar.open.calls.mostRecent().args;
    expect(args[0]).toContain('« pentest-aemi » est à la corbeille');
    expect(args[1]).toBe('Restaurer');
  });

});


// ---- F-38 SF-38-06 : cible d'exécution, état du runner, écran d'appairage ----

describe('AtelierComponent — écrans runner (F-38 SF-38-06)', () => {
  let service: jasmine.SpyObj<AtelierService>;
  let snackBar: jasmine.SpyObj<MatSnackBar>;
  let dialog: jasmine.SpyObj<MatDialog>;
  let fixture: ComponentFixture<AtelierComponent>;
  let component: AtelierComponent;

  const runnerSummary: WorkspaceSummary = {
    id: 'w1', name: 'projet', createdAt: '2026-08-30T00:00:00Z', source: 'ARCHIVE', gitRepo: null,
  };
  const sandboxDetail: WorkspaceDetail = {
    id: 'w1', name: 'projet', fileCount: 1, files: ['src/main.ts'],
    createdAt: '2026-08-30T00:00:00Z', source: 'ARCHIVE', gitRepoUrl: null, gitRepo: null,
    gitBranch: null, truncated: false, executionTarget: 'SANDBOX',
  };
  const runnerDetail: WorkspaceDetail = { ...sandboxDetail, executionTarget: 'RUNNER' };
  const runnerGitDetail: WorkspaceDetail = {
    ...runnerDetail, source: 'GIT', gitRepoUrl: 'https://github.com/octocat/hello',
    gitRepo: 'octocat/hello', gitBranch: 'main',
  };

  function setup(detail: WorkspaceDetail = sandboxDetail): void {
    service = jasmine.createSpyObj<AtelierService>('AtelierService', [
      'createWorkspace', 'listWorkspaces', 'getWorkspace',
      'getEngine', 'getFile', 'writeFile',
      'importLibrary', 'chat', 'streamChat', 'streamAgent', 'resetAgentSession', 'getHistory', 'getLanes', 'getResume', 'restartThread',
      'setExecutionTarget', 'getRunnerStatus', 'createHostPairingCode', 'downloadRunnerJar',
      'attachTurn',
      'getTurnState',
    ]);
    const apiKeyService = jasmine.createSpyObj<ApiKeyService>('ApiKeyService', ['getStatus']);
    snackBar = jasmine.createSpyObj<MatSnackBar>('MatSnackBar', ['open']);
    dialog = jasmine.createSpyObj<MatDialog>('MatDialog', ['open']);

    const status: ApiKeyStatus = {
      present: false, maskedKey: null, last4: null, provider: null, mode: 'HOSTED',
      validatedAt: null, createdAt: null,
    };
    apiKeyService.getStatus.and.returnValue(of(status));
    service.listWorkspaces.and.returnValue(of([runnerSummary]));
    service.getWorkspace.and.returnValue(of(detail));
    service.getHistory.and.returnValue(of([]));
    // F-226 / SF-226-03 : les fils actifs sont relus à chaque fin de tour — aucun par défaut.
    service.getLanes.and.returnValue(of({ lanes: [] }));
    // F-84 / SF-84-02 : par défaut, aucun tour n'est en cours — se rebrancher ne trouve rien et
    // rend simplement de quoi se détacher.
    service.attachTurn.and.returnValue(new AbortController());
    service.getTurnState.and.returnValue(
      of({ live: false, turnId: null, cursor: 0, startedAt: null, pending: null }),
    );
    // Le moteur vient de la gateway (SF-39-07) : ici, il suit la cible du projet sous test.
    service.getEngine.and.returnValue(of({
      engine: detail.executionTarget === 'RUNNER'
        ? ('LOCAL_MACHINE' as const) : ('HOSTED_SANDBOX' as const),
      runnerConnected: true, runnerLastSeenAt: null,
      recommendRunner: false, recommendReason: null,
    }));
    // SF-39-04 : par défaut, la reprise du fil ne demande rien.
    service.getResume.and.returnValue(
      of({ turns: 0, lastMessageAt: null, threadStartedAt: null, prompt: 'NONE' as const }),
    );
    service.getRunnerStatus.and.returnValue(
      of({ connected: true, lastSeenAt: new Date().toISOString() }));

    TestBed.configureTestingModule({
      imports: [AtelierComponent],
      providers: [
        provideNoopAnimations(),
        // F-70 / SF-70-01 : l'écran prend une place au registre des terminaux vivants.
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AtelierService, useValue: service },
        { provide: ApiKeyService, useValue: apiKeyService },
        { provide: MatSnackBar, useValue: snackBar },
        { provide: MatDialog, useValue: dialog },
      ],
    });

    fixture = TestBed.createComponent(AtelierComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
    component.selectWorkspace(runnerSummary);
    fixture.detectChanges();
  }

  it('la cible par défaut est SANDBOX et aucun statut runner n\'est relevé', () => {
    setup();
    expect(component.executionTarget()).toBe('SANDBOX');
    expect(component.runnerTarget()).toBeFalse();
    expect(service.getRunnerStatus).not.toHaveBeenCalled();
    fixture.destroy();
  });

  it('bascule la cible vers RUNNER et relève aussitôt l\'état du runner', () => {
    setup();
    service.setExecutionTarget.and.returnValue(of(runnerDetail));

    component.setExecutionTarget('RUNNER');
    fixture.detectChanges();

    expect(service.setExecutionTarget).toHaveBeenCalledWith('w1', 'RUNNER');
    expect(component.executionTarget()).toBe('RUNNER');
    expect(service.getRunnerStatus).toHaveBeenCalledWith('w1');
    expect(component.runnerStatus()?.connected).toBeTrue();
    fixture.destroy();
  });

  it('laisse la cible inchangée quand le backend refuse la bascule', () => {
    setup();
    service.setExecutionTarget.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 500 })));

    component.setExecutionTarget('RUNNER');

    expect(component.executionTarget()).toBe('SANDBOX');
    expect(snackBar.open.calls.mostRecent().args[0])
      .toContain("La cible d'exécution n'a pas pu être changée");
    fixture.destroy();
  });

  it('signale un projet introuvable sur 404 de bascule', () => {
    setup();
    service.setExecutionTarget.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 404 })));

    component.setExecutionTarget('RUNNER');

    expect(snackBar.open.calls.mostRecent().args[0]).toBe('Projet introuvable.');
    fixture.destroy();
  });

  it('relève l\'état du runner à l\'ouverture d\'un projet en cible RUNNER', () => {
    setup(runnerDetail);
    expect(service.getRunnerStatus).toHaveBeenCalledWith('w1');
    expect(component.runnerStatusLabel()).toBe('Runner connecté');
    fixture.destroy();
  });

  it('n\'ouvre aucune snackbar quand le relevé d\'état échoue', () => {
    setup(runnerDetail);
    snackBar.open.calls.reset();
    service.getRunnerStatus.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 503 })));

    component.refreshRunnerStatus();

    expect(component.runnerStatus()).toBeNull();
    expect(component.runnerStatusLabel()).toBe('État du runner inconnu');
    expect(snackBar.open).not.toHaveBeenCalled();
    fixture.destroy();
  });

  // ------------------------------------------------ F-97 / SF-97-02 : le statut dit vrai

  it('un refus reçu ailleurs met l’en-tête hors ligne, sans nouveau relevé', () => {
    setup(runnerDetail);
    service.getRunnerStatus.and.returnValue(of({
      connected: true, lastSeenAt: new Date(Date.now() - 5_000).toISOString(), hostId: 'h1' }));
    component.refreshRunnerStatus();
    expect(component.displayedRunnerStatus()?.connected).toBeTrue();
    const calls = service.getRunnerStatus.calls.count();

    TestBed.inject(HostPresenceService).markOffline('h1', Date.now());

    expect(component.displayedRunnerStatus()?.connected).toBeFalse();
    expect(component.runnerStatusLabel()).toBe('Aucun runner connecté');
    expect(service.getRunnerStatus.calls.count()).toBe(calls);
    fixture.destroy();
  });

  it('le relevé du projet alimente l’état partagé que lit la Forge', () => {
    setup(runnerDetail);
    const seen = new Date(Date.now() - 5_000).toISOString();
    service.getRunnerStatus.and.returnValue(of({ connected: true, lastSeenAt: seen, hostId: 'h1' }));

    component.refreshRunnerStatus();

    expect(TestBed.inject(HostPresenceService).presence('h1'))
      .toEqual({ connected: true, lastSeenAt: seen, refusedAt: null });
    fixture.destroy();
  });

  it('annonce « aucun runner connecté » quand la passerelle ne voit personne', () => {
    setup(runnerDetail);
    service.getRunnerStatus.and.returnValue(of({ connected: false, lastSeenAt: null }));

    component.refreshRunnerStatus();

    expect(component.runnerStatusLabel()).toBe('Aucun runner connecté');
    fixture.destroy();
  });

  it('un projet en cible RUNNER tourne sur la machine de l\'utilisateur (F-39 SF-39-08)', () => {
    setup(runnerDetail);

    // Le moteur est lu auprès de la gateway, plus déduit de la source ni de la cible.
    expect(service.getEngine).toHaveBeenCalledWith('w1');
    expect(component.engine()).toBe('LOCAL_MACHINE');
    fixture.destroy();
  });

  it('un projet Git en cible RUNNER tourne aussi sur la machine (le dépôt y est cloné)', () => {
    setup(runnerGitDetail);

    expect(component.engine()).toBe('LOCAL_MACHINE');
    fixture.destroy();
  });

  it('n\'offre plus de connecter une machine depuis le terminal d\'un projet (D7)', () => {
    // F-82 / SF-82-05 : la connexion se fait PAR POSTE, depuis la Forge — une fois par machine.
    // Ce qui reste ici est un ÉTAT, pas un bouton d'action.
    setup(runnerDetail);

    expect(fixture.nativeElement.querySelector('.terminal-runner-pair')).toBeNull();
    expect(fixture.nativeElement.textContent as string).not.toContain('Connecter une machine');
    expect(fixture.nativeElement.querySelector('.terminal-host-state')).not.toBeNull();
    fixture.destroy();
  });

  it('tolère un type d\'action inconnu sans le déguiser en lecture', () => {
    setup();
    expect(component.stepLabel({ type: 'bash', path: 'npm test' })).toBe('npm test');
    expect(component.stepIcon('bash')).toBe('terminal');
    expect(component.stepIcon('inconnu')).toBe('bolt');
    expect(component.stepLabel({ type: 'inconnu' })).toBe('inconnu');
    // Les types connus gardent leur libellé historique.
    expect(component.stepLabel({ type: 'read', path: 'a.ts' })).toBe('Lecture de a.ts');
    expect(component.stepLabel({ type: 'list' })).toBe('Liste des fichiers');
    fixture.destroy();
  });
});

/**
 * Garde-fous d'exécution sur la machine connectée (F-38 / SF-38-08). Deux propriétés tiennent
 * l'écran : la décision part **au bon endroit** (mode Assistant ≠ session sandbox), et le
 * coupe-circuit ramène réellement le projet sur le sandbox hébergé.
 */
describe('AtelierComponent — garde-fous runner (F-38 / SF-38-08)', () => {
  let fixture: ComponentFixture<AtelierComponent>;
  let component: AtelierComponent;
  let service: jasmine.SpyObj<AtelierService>;
  let snackBar: jasmine.SpyObj<MatSnackBar>;
  let dialog: jasmine.SpyObj<MatDialog>;

  const summary: WorkspaceSummary = {
    id: 'w1', name: 'projet', createdAt: '2026-08-30T00:00:00Z', source: 'ARCHIVE', gitRepo: null,
  };
  const runnerDetail: WorkspaceDetail = {
    id: 'w1', name: 'projet', fileCount: 1, files: ['src/main.ts'],
    createdAt: '2026-08-30T00:00:00Z', source: 'ARCHIVE', gitRepoUrl: null, gitRepo: null,
    // Le projet vit sur un POSTE, dans un sous-dossier de sa racine (F-48 / SF-48-01).
    gitBranch: null, truncated: false, executionTarget: 'RUNNER', hostId: 'h1', projectPath: 'app',
  };

  function setup(): void {
    // Guide d'accueil (F-53) : sa mémoire vit dans `localStorage`, partagé par toute la suite. On
    // repart d'un guide neuf à chaque test, sinon l'avancement de l'un déciderait de l'écran d'un
    // autre.
    localStorage.removeItem('cg_atelier_guide');
    service = jasmine.createSpyObj<AtelierService>('AtelierService', [
      'createWorkspace', 'listWorkspaces', 'getWorkspace',
      'getEngine', 'getFile', 'writeFile',
      'importLibrary', 'chat', 'streamChat', 'streamAgent', 'resetAgentSession', 'getHistory', 'getLanes', 'getResume', 'restartThread',
      'setExecutionTarget', 'getRunnerStatus', 'createHostPairingCode', 'downloadRunnerJar',
      'confirmToolUse', 'confirmChatToolUse', 'killHost', 'getRunnerAudit', 'interruptChat',
      // F-82 / SF-82-05 : la confirmation du coupe-circuit NOMME les projets du poste, et le
      // terminal ne connaît que le sien — il les relève donc avant de la poser.
      'runnerHostsOverview',
      'attachTurn',
      'getTurnState',
    ]);
    const apiKeyService = jasmine.createSpyObj<ApiKeyService>('ApiKeyService', ['getStatus']);
    snackBar = jasmine.createSpyObj<MatSnackBar>('MatSnackBar', ['open']);
    dialog = jasmine.createSpyObj<MatDialog>('MatDialog', ['open']);

    apiKeyService.getStatus.and.returnValue(of({
      present: false, maskedKey: null, last4: null, provider: null, mode: 'HOSTED',
      validatedAt: null, createdAt: null,
    } as ApiKeyStatus));
    service.listWorkspaces.and.returnValue(of([summary]));
    service.getWorkspace.and.returnValue(of(runnerDetail));
    service.getHistory.and.returnValue(of([]));
    // F-226 / SF-226-03 : les fils actifs sont relus à chaque fin de tour — aucun par défaut.
    service.getLanes.and.returnValue(of({ lanes: [] }));
    // F-84 / SF-84-02 : par défaut, aucun tour n'est en cours — se rebrancher ne trouve rien et
    // rend simplement de quoi se détacher.
    service.attachTurn.and.returnValue(new AbortController());
    service.getTurnState.and.returnValue(
      of({ live: false, turnId: null, cursor: 0, startedAt: null, pending: null }),
    );
    // Projet en cible « ma machine » : la gateway rend donc la boucle maison (SF-39-07).
    service.getEngine.and.returnValue(of({
      engine: 'LOCAL_MACHINE' as const, runnerConnected: true, runnerLastSeenAt: null,
      recommendRunner: false, recommendReason: null,
    }));
    // SF-39-04 : par défaut, la reprise du fil ne demande rien.
    service.getResume.and.returnValue(
      of({ turns: 0, lastMessageAt: null, threadStartedAt: null, prompt: 'NONE' as const }),
    );
    service.getRunnerStatus.and.returnValue(of({ connected: true, lastSeenAt: null }));
    service.runnerHostsOverview.and.returnValue(of([{
      id: 'h1', name: 'EDENRED', connected: true, createdAt: '2026-08-30T00:00:00Z',
      activeProjects: 0, projects: [
        { id: 'w1', name: 'projet', executionTarget: 'RUNNER' as const, calls: 0, active: false },
        { id: 'w2', name: 'autre', executionTarget: 'SANDBOX' as const, calls: 0, active: false },
      ],
    } as RunnerHostOverview]));

    TestBed.configureTestingModule({
      imports: [AtelierComponent],
      providers: [
        provideNoopAnimations(),
        // F-70 / SF-70-01 : l'écran prend une place au registre des terminaux vivants.
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AtelierService, useValue: service },
        { provide: ApiKeyService, useValue: apiKeyService },
        { provide: MatSnackBar, useValue: snackBar },
        { provide: MatDialog, useValue: dialog },
      ],
    });

    fixture = TestBed.createComponent(AtelierComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
    component.selectWorkspace(summary);
    fixture.detectChanges();
  }

  /** Lance un tour Assistant qui s'arrête sur une demande d'autorisation. */
  function runAwaitingConfirmation(): void {
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onConfirmRequest!({ toolUseId: 'toolu_1', tool: 'bash', detail: 'npm test' });
      return Promise.resolve();
    });
    component.draft.set('lance les tests');
    component.send();
  }

  it("pose l'invite d'autorisation sur le tour de la boucle maison", () => {
    setup();
    runAwaitingConfirmation();

    const pending = component.pendingConfirmation();
    expect(pending).not.toBeNull();
    expect(pending!.source).toBe('LOCAL_MACHINE');
    expect(pending!.detail).toBe('npm test');
    fixture.destroy();
  });

  it('envoie la décision de la boucle maison sur /chat/confirm, pas sur la session sandbox', () => {
    setup();
    runAwaitingConfirmation();
    service.confirmChatToolUse.and.returnValue(of(void 0));

    component.answerConfirmation(true);

    expect(service.confirmChatToolUse).toHaveBeenCalledWith('w1', {
      toolUseId: 'toolu_1', decision: 'allow', reason: undefined,
    }, null);
    // Le mauvais endpoint laisserait la commande en attente jusqu'à son refus automatique.
    expect(service.confirmToolUse).not.toHaveBeenCalled();
    fixture.destroy();
  });

  it('relaie le motif du refus au modèle', () => {
    setup();
    runAwaitingConfirmation();
    service.confirmChatToolUse.and.returnValue(of(void 0));

    component.startDenying();
    component.setConfirmationReason('  pas maintenant  ');
    component.answerConfirmation(false);

    expect(service.confirmChatToolUse).toHaveBeenCalledWith('w1', {
      toolUseId: 'toolu_1', decision: 'deny', reason: 'pas maintenant',
    }, null);
    fixture.destroy();
  });

  it("annonce le refus automatique quand personne n'a répondu à temps", () => {
    setup();
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onConfirmRequest!({ toolUseId: 'toolu_1', tool: 'bash', detail: 'npm test' });
      handlers.onConfirmResolved!({ toolUseId: 'toolu_1', decision: 'timeout' });
      return Promise.resolve();
    });
    component.draft.set('lance');
    component.send();

    expect(component.pendingConfirmation()).toBeNull();
    expect(snackBar.open).toHaveBeenCalled();
    fixture.destroy();
  });

  it("F-47 : la pose de l'invite force un cycle de rendu (machine connectée)", () => {
    setup();
    const tickSpy = spyOn(TestBed.inject(ApplicationRef), 'tick');

    runAwaitingConfirmation();

    expect(tickSpy).toHaveBeenCalled();
    fixture.destroy();
  });

  // F-47 / SF-47-03 — le moteur de l'incident du 2026-09-08. Aucun `detectChanges()` : c'est le
  // code de l'écran qui doit peindre, et la vue est rattachée à l'`ApplicationRef` comme elle l'est
  // en production — sans quoi `tick()` ne parcourt aucune vue et le test ne prouverait rien.
  it("F-47 : l'invite est peinte sans qu'aucun événement du flux ne suive (machine connectée)", () => {
    setup();
    TestBed.inject(ApplicationRef).attachView(fixture.componentRef.hostView);

    runAwaitingConfirmation();

    expect(fixture.nativeElement.querySelector('.terminal-ask')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.atelier-ask-recall')).not.toBeNull();
    fixture.destroy();
  });

  it('le coupe-circuit coupe le POSTE et ramène le projet sur le sandbox hébergé', () => {
    // F-48 / SF-48-01 : on ne coupe pas un dossier, on coupe une machine. Le geste vise donc le
    // poste du projet, jamais le projet lui-même.
    setup();
    dialog.open.and.returnValue({ afterClosed: () => of(true) } as MatDialogRef<unknown>);
    service.killHost.and.returnValue(
      of({ revokedTokens: 2, disconnected: true, workspacesReturned: 1 }));

    component.killRunner();
    fixture.detectChanges();

    expect(service.killHost).toHaveBeenCalledWith('h1');
    expect(component.executionTarget()).toBe('SANDBOX');
    expect(component.runnerTarget()).toBeFalse();
    expect(snackBar.open).toHaveBeenCalled();
    fixture.destroy();
  });

  it('pose LA MÊME confirmation que la carte du poste, projets nommés (SF-82-05)', () => {
    // Le terminal promettait MOINS que ce que le geste fait : ni les projets ramenés au bac à
    // sable, ni le processus qui continue de tourner. Les deux endroits partagent désormais la
    // confirmation de SF-82-02 — un seul composant, une seule formulation.
    setup();
    dialog.open.and.returnValue({ afterClosed: () => of(false) } as MatDialogRef<unknown>);

    component.killRunner();

    expect(service.runnerHostsOverview).toHaveBeenCalled();
    expect(dialog.open.calls.mostRecent().args[0]).toBe(KillHostDialogComponent);
    const data = dialog.open.calls.mostRecent().args[1]?.data as KillHostDialogData;
    expect(data.hostName).toBe('EDENRED');
    // NOMMÉS, pas comptés — et le projet déjà au bac à sable est là lui aussi, pour être marqué.
    expect(data.projects?.map((project) => project.name)).toEqual(['projet', 'autre']);
    fixture.destroy();
  });

  it('relevé des projets en échec : liste INCONNUE, jamais « aucun projet »', () => {
    // Une lecture ratée ne doit pas rendre le coupe-circuit inatteignable — c'est la régression
    // que SF-82-02 vient de corriger — ni faire promettre qu'aucun projet ne changera de cible.
    setup();
    service.runnerHostsOverview.and.returnValue(throwError(() => new Error('réseau')));
    dialog.open.and.returnValue({ afterClosed: () => of(false) } as MatDialogRef<unknown>);

    component.killRunner();

    expect(dialog.open.calls.mostRecent().args[0]).toBe(KillHostDialogComponent);
    expect((dialog.open.calls.mostRecent().args[1]?.data as KillHostDialogData).projects).toBeNull();
    // Le verrou est relâché : le geste reste jouable.
    expect(component.killingRunner()).toBeFalse();
    fixture.destroy();
  });

  it('un coupe-circuit annulé ne coupe rien', () => {
    setup();
    dialog.open.and.returnValue({ afterClosed: () => of(false) } as MatDialogRef<unknown>);

    component.killRunner();

    expect(service.killHost).not.toHaveBeenCalled();
    expect(component.executionTarget()).toBe('RUNNER');
    fixture.destroy();
  });

  it("ouvre le journal d'activité sur le projet courant", () => {
    setup();
    dialog.open.and.returnValue({ afterClosed: () => of(undefined) } as MatDialogRef<unknown>);

    component.openRunnerAudit();

    expect(dialog.open).toHaveBeenCalled();
    expect(dialog.open.calls.mostRecent().args[1]?.data)
      .toEqual({ workspaceId: 'w1', workspaceName: 'projet' });
    fixture.destroy();
  });

});

/**
 * Guide d'accueil (F-53 / SF-53-01) : il mène au premier succès réel — créer un projet, connecter
 * son poste, voir une commande aboutir — et chaque étape se coche sur un **fait observé**, jamais
 * sur le clic qui l'a ouverte.
 */
describe("AtelierComponent — guide d'accueil (F-53 / SF-53-01)", () => {
  let fixture: ComponentFixture<AtelierComponent>;
  let component: AtelierComponent;
  let service: jasmine.SpyObj<AtelierService>;
  let dialog: jasmine.SpyObj<MatDialog>;

  const guideSummary: WorkspaceSummary = {
    id: 'w1', name: 'projet', createdAt: '2026-09-10T00:00:00Z', source: 'LOCAL', gitRepo: null,
  };
  const guideDetail: WorkspaceDetail = {
    id: 'w1', name: 'projet', fileCount: 0, files: [], createdAt: '2026-09-10T00:00:00Z',
    source: 'LOCAL', gitRepoUrl: null, gitRepo: null, gitBranch: null, truncated: false,
    executionTarget: 'RUNNER', hostId: 'h1', projectPath: 'app',
  };

  /** Monte l'écran : `projects` vide simule un compte neuf, `connected` un poste déjà appairé. */
  function setup(options: { projects?: WorkspaceSummary[]; connected?: boolean } = {}): void {
    localStorage.removeItem('cg_atelier_guide');
    const projects = options.projects ?? [guideSummary];
    service = jasmine.createSpyObj<AtelierService>('AtelierService', [
      'createWorkspace', 'createLocalWorkspace', 'listWorkspaces', 'getWorkspace',
      'getEngine', 'getFile', 'writeFile', 'importLibrary', 'chat', 'streamChat', 'streamAgent',
      'resetAgentSession', 'getHistory', 'getLanes', 'getResume', 'restartThread', 'setExecutionTarget',
      'getRunnerStatus', 'createHostPairingCode', 'downloadRunnerJar', 'killHost', 'getRunnerAudit',
      'attachTurn',
      'getTurnState',
    ]);
    const apiKeyService = jasmine.createSpyObj<ApiKeyService>('ApiKeyService', ['getStatus']);
    const snackBar = jasmine.createSpyObj<MatSnackBar>('MatSnackBar', ['open']);
    dialog = jasmine.createSpyObj<MatDialog>('MatDialog', ['open']);

    apiKeyService.getStatus.and.returnValue(of({
      present: false, maskedKey: null, last4: null, provider: null, mode: 'HOSTED',
      validatedAt: null, createdAt: null,
    } as ApiKeyStatus));
    service.listWorkspaces.and.returnValue(of(projects));
    service.getWorkspace.and.returnValue(of(guideDetail));
    service.getHistory.and.returnValue(of([]));
    // F-226 / SF-226-03 : les fils actifs sont relus à chaque fin de tour — aucun par défaut.
    service.getLanes.and.returnValue(of({ lanes: [] }));
    // F-84 / SF-84-02 : par défaut, aucun tour n'est en cours — se rebrancher ne trouve rien et
    // rend simplement de quoi se détacher.
    service.attachTurn.and.returnValue(new AbortController());
    service.getTurnState.and.returnValue(
      of({ live: false, turnId: null, cursor: 0, startedAt: null, pending: null }),
    );
    service.getEngine.and.returnValue(of({
      engine: 'LOCAL_MACHINE' as const, runnerConnected: options.connected === true,
      runnerLastSeenAt: null, recommendRunner: false, recommendReason: null,
    }));
    service.getResume.and.returnValue(
      of({ turns: 0, lastMessageAt: null, threadStartedAt: null, prompt: 'NONE' as const }),
    );
    service.getRunnerStatus.and.returnValue(
      of({ connected: options.connected === true, lastSeenAt: null }),
    );

    TestBed.configureTestingModule({
      imports: [AtelierComponent],
      providers: [
        provideNoopAnimations(),
        // F-70 / SF-70-01 : l'écran prend une place au registre des terminaux vivants.
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AtelierService, useValue: service },
        { provide: ApiKeyService, useValue: apiKeyService },
        { provide: MatSnackBar, useValue: snackBar },
        { provide: MatDialog, useValue: dialog },
      ],
    });

    fixture = TestBed.createComponent(AtelierComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  afterEach(() => localStorage.removeItem('cg_atelier_guide'));

  it('sur un compte sans projet, le guide est là et rien n\'est coché', () => {
    setup({ projects: [] });

    expect(component.guide.visible()).toBeTrue();
    expect(component.guide.steps()).toEqual({ project: false, host: false, command: false });
    expect(fixture.nativeElement.querySelector('app-atelier-guide')).not.toBeNull();
    expect(fixture.nativeElement.textContent as string).toContain('Vos premiers pas');
    fixture.destroy();
  });

  it("coche l'étape « projet » dès qu'un projet existe", () => {
    setup();

    expect(component.guide.steps().project).toBeTrue();
    expect(component.guide.steps().host).toBeFalse();
    fixture.destroy();
  });

  it("coche l'étape « poste » quand la gateway voit le runner connecté", () => {
    setup({ connected: true });
    component.selectWorkspace(guideSummary);
    fixture.detectChanges();

    expect(component.guide.steps().host).toBeTrue();
    fixture.destroy();
  });

  it("laisse l'étape « poste » ouverte tant que le runner n'est pas connecté", () => {
    setup();
    component.selectWorkspace(guideSummary);
    fixture.detectChanges();

    expect(component.guide.steps().host).toBeFalse();
    fixture.destroy();
  });

  it("coche l'étape « commande » quand un tour s'achève sur le poste", () => {
    setup({ connected: true });
    component.selectWorkspace(guideSummary);
    fixture.detectChanges();
    expect(component.engine()).toBe('LOCAL_MACHINE');
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onDone({ reply: 'Voilà.', actions: [], messageId: 'm-1' });
      return Promise.resolve();
    });

    component.draft.set('liste les fichiers');
    component.send();

    expect(component.guide.steps().command).toBeTrue();
    // Les trois étapes tombent : le guide conclut au lieu de disparaître.
    expect(component.guide.completed()).toBeTrue();
    expect(component.guide.visible()).toBeTrue();
    fixture.destroy();
  });

  it("ne coche pas l'étape « commande » sur un tour du bac à sable", () => {
    setup({ connected: true });
    component.selectWorkspace(guideSummary);
    // Le premier succès visé est un tour exécuté SUR LA MACHINE : le bac à sable ne le vaut pas.
    component.engine.set('HOSTED_SANDBOX');
    fixture.detectChanges();
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onDone({
        reply: 'Voilà.', changedFiles: [], inputTokens: 0, outputTokens: 0,
        activeSeconds: 0, interrupted: false,
      });
      return Promise.resolve();
    });

    component.draft.set('liste les fichiers');
    component.send();

    expect(component.guide.steps().command).toBeFalse();
    fixture.destroy();
  });

  it("s'efface sur abandon et ne revient pas", () => {
    setup();

    component.guide.dismiss();
    fixture.detectChanges();

    expect(component.guide.visible()).toBeFalse();
    expect(fixture.nativeElement.querySelector('app-atelier-guide')).toBeNull();
    fixture.destroy();
  });

  it("ne s'affiche pas quand l'accès à l'Atelier est refusé", () => {
    setup({ projects: [] });

    component.accessDenied.set(true);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('app-atelier-guide')).toBeNull();
    fixture.destroy();
  });

  it('relaie ses actions vers les parcours existants, sans rien réinventer', () => {
    setup();
    component.selectWorkspace(guideSummary);
    fixture.detectChanges();
    dialog.open.and.returnValue({ afterClosed: () => of(undefined) } as MatDialogRef<unknown>);
    const navigate = spyOn(TestBed.inject(Router), 'navigate');

    component.guideConnectHost();

    // F-82 / SF-82-05 (D7) : l'étape « poste » mène à la Forge, où l'on connecte une MACHINE. Le
    // guide ouvrait jusqu'ici la mise en service depuis le projet courant — le chemin même que D7
    // supprime. Il ne recopie toujours rien : il conduit là où le geste vit.
    expect(navigate).toHaveBeenCalledWith(['/forge']);
    expect(dialog.open).not.toHaveBeenCalled();
    fixture.destroy();
  });

  // --- Reprise et première commande (F-53 / SF-53-02) ---

  it("propose de rouvrir le guide seulement lorsqu'il est masqué", () => {
    setup({ projects: [] });

    // Guide visible : l'entrée de reprise n'aurait rien à ouvrir.
    expect(fixture.nativeElement.querySelector('.guide-reopen')).toBeNull();

    component.guide.dismiss();
    fixture.detectChanges();
    const reopen = fixture.nativeElement.querySelector('.guide-reopen') as HTMLButtonElement;
    expect(reopen).not.toBeNull();

    reopen.click();
    fixture.detectChanges();
    expect(component.guide.visible()).toBeTrue();
    expect(fixture.nativeElement.querySelector('app-atelier-guide')).not.toBeNull();
    fixture.destroy();
  });

  it('écrit la première demande dans la zone de saisie, sans rien envoyer', () => {
    setup({ connected: true });
    component.selectWorkspace(guideSummary);
    fixture.detectChanges();

    component.guideWriteCommand();

    expect(component.draft()).toBe('Liste les fichiers de ce projet.');
    expect(service.streamChat).not.toHaveBeenCalled();
    expect(component.submitting()).toBeFalse();
    fixture.destroy();
  });

  it("signale un tour en échec sur le poste, sans cocher l'étape", () => {
    setup({ connected: true });
    component.selectWorkspace(guideSummary);
    fixture.detectChanges();
    service.streamChat.and.callFake((_id, _message, handlers) => {
      handlers.onError('runner_unavailable');
      return Promise.resolve();
    });

    component.draft.set('liste les fichiers');
    component.send();

    expect(component.guide.turnFailed()).toBeTrue();
    expect(component.guide.steps().command).toBeFalse();
    fixture.destroy();
  });

  it("ne signale rien quand c'est un tour du bac à sable qui échoue", () => {
    setup({ connected: true });
    component.selectWorkspace(guideSummary);
    component.engine.set('HOSTED_SANDBOX');
    fixture.detectChanges();
    service.streamAgent.and.callFake((_id, _message, handlers) => {
      handlers.onError('agent_failed');
      return Promise.resolve();
    });

    component.draft.set('liste les fichiers');
    component.send();

    expect(component.guide.turnFailed()).toBeFalse();
    fixture.destroy();
  });
});

describe('AtelierComponent — rappel de journalisation (F-57 / SF-57-03)', () => {
  let fixture: ComponentFixture<AtelierComponent>;

  const summary: WorkspaceSummary = {
    id: 'w1', name: 'projet', createdAt: '2026-09-10T00:00:00Z', source: 'LOCAL', gitRepo: null,
  };

  /** Monte l'écran. `sinceMs` simule un rappel déjà acquitté il y a ce délai ; `null` = jamais. */
  function setup(sinceMs: number | null): void {
    localStorage.removeItem('cg_atelier_guide');
    if (sinceMs === null) {
      localStorage.removeItem('cg_workstation_notice');
    } else {
      localStorage.setItem('cg_workstation_notice', JSON.stringify({
        version: 1, intervalHours: 2, acknowledgedAt: Date.now() - sinceMs,
      }));
    }

    const service = jasmine.createSpyObj<AtelierService>('AtelierService', [
      'createWorkspace', 'createLocalWorkspace', 'listWorkspaces', 'getWorkspace',
      'getEngine', 'getFile', 'writeFile', 'importLibrary', 'chat', 'streamChat', 'streamAgent',
      'resetAgentSession', 'getHistory', 'getLanes', 'getResume', 'restartThread', 'setExecutionTarget',
      'getRunnerStatus', 'createHostPairingCode', 'downloadRunnerJar', 'killHost', 'getRunnerAudit',
      'attachTurn',
      'getTurnState',
    ]);
    const apiKeyService = jasmine.createSpyObj<ApiKeyService>('ApiKeyService', ['getStatus']);
    const snackBar = jasmine.createSpyObj<MatSnackBar>('MatSnackBar', ['open']);
    const dialog = jasmine.createSpyObj<MatDialog>('MatDialog', ['open']);

    apiKeyService.getStatus.and.returnValue(of({
      present: false, maskedKey: null, last4: null, provider: null, mode: 'HOSTED',
      validatedAt: null, createdAt: null,
    } as ApiKeyStatus));
    service.listWorkspaces.and.returnValue(of([summary]));
    service.getHistory.and.returnValue(of([]));
    // F-226 / SF-226-03 : les fils actifs sont relus à chaque fin de tour — aucun par défaut.
    service.getLanes.and.returnValue(of({ lanes: [] }));
    // F-84 / SF-84-02 : par défaut, aucun tour n'est en cours — se rebrancher ne trouve rien et
    // rend simplement de quoi se détacher.
    service.attachTurn.and.returnValue(new AbortController());
    service.getTurnState.and.returnValue(
      of({ live: false, turnId: null, cursor: 0, startedAt: null, pending: null }),
    );
    service.getEngine.and.returnValue(of({
      engine: 'LOCAL_MACHINE' as const, runnerConnected: false,
      runnerLastSeenAt: null, recommendRunner: false, recommendReason: null,
    }));
    service.getResume.and.returnValue(
      of({ turns: 0, lastMessageAt: null, threadStartedAt: null, prompt: 'NONE' as const }),
    );
    service.getRunnerStatus.and.returnValue(of({ connected: false, lastSeenAt: null }));

    TestBed.configureTestingModule({
      imports: [AtelierComponent],
      providers: [
        provideNoopAnimations(),
        // F-70 / SF-70-01 : l'écran prend une place au registre des terminaux vivants.
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AtelierService, useValue: service },
        { provide: ApiKeyService, useValue: apiKeyService },
        { provide: MatSnackBar, useValue: snackBar },
        { provide: MatDialog, useValue: dialog },
      ],
    });

    fixture = TestBed.createComponent(AtelierComponent);
    fixture.detectChanges();
  }

  afterEach(() => {
    fixture?.destroy();
    localStorage.removeItem('cg_workstation_notice');
    localStorage.removeItem('cg_atelier_guide');
  });

  it('affiche le rappel quand il est dû', () => {
    setup(null);

    expect(fixture.nativeElement.querySelector('app-workstation-notice')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.notice')).not.toBeNull();
    expect(fixture.nativeElement.textContent as string).toContain('vraisemblablement journalisées');
  });

  it("n'affiche rien quand le dernier rappel est récent", () => {
    setup(60 * 60 * 1000);

    // Le composant reste monté — c'est lui qui décide — mais le bandeau, lui, ne s'affiche pas.
    expect(fixture.nativeElement.querySelector('app-workstation-notice')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.notice')).toBeNull();
  });
});

// ---- F-107 / SF-107-07 : la Vigie ouvre le runner — le terminal Teams d'un compte sans la Forge ----

describe('AtelierComponent — terminal Teams sans la Forge (F-107 / SF-107-07)', () => {
  let service: jasmine.SpyObj<AtelierService>;
  let snackBar: jasmine.SpyObj<MatSnackBar>;

  const forbidden = () => throwError(() => new HttpErrorResponse({
    status: 403, error: { error: 'atelier_forbidden', message: 'Réservé.' },
  }));

  const teamsSummary: WorkspaceSummary = {
    id: 't1', name: 'Terminal Teams', createdAt: '2026-09-13T00:00:00Z', source: 'LOCAL', gitRepo: null,
    teamsTerminal: true, hostName: 'EDENRED',
  };
  const teamsDetail: WorkspaceDetail = {
    id: 't1', name: 'Terminal Teams', fileCount: 0, files: [], createdAt: '2026-09-13T00:00:00Z',
    source: 'LOCAL', gitRepoUrl: null, gitRepo: null, gitBranch: null, truncated: false,
    teamsTerminal: true,
  };

  function setup(id: string | null, vigieList: WorkspaceSummary[]) {
    service = jasmine.createSpyObj<AtelierService>('AtelierService', [
      'listWorkspaces', 'getWorkspace', 'getEngine', 'getHistory', 'getLanes', 'getResume', 'attachTurn',
      'getTurnState', 'teamsAccess', 'getRunnerStatus', 'streamChat', 'streamAgent',
    ]);
    const apiKeyService = jasmine.createSpyObj<ApiKeyService>('ApiKeyService', ['getStatus']);
    snackBar = jasmine.createSpyObj<MatSnackBar>('MatSnackBar', ['open']);
    service.listWorkspaces.and.callFake((space?: 'VIGIE') =>
      space === 'VIGIE' ? of(vigieList) : forbidden());
    service.getWorkspace.and.returnValue(of(teamsDetail));
    service.getHistory.and.returnValue(of([]));
    // F-226 / SF-226-03 : les fils actifs sont relus à chaque fin de tour — aucun par défaut.
    service.getLanes.and.returnValue(of({ lanes: [] }));
    service.attachTurn.and.returnValue(new AbortController());
    service.getTurnState.and.returnValue(
      of({ live: false, turnId: null, cursor: 0, startedAt: null, pending: null }));
    service.getEngine.and.returnValue(of({
      engine: 'LOCAL_MACHINE' as const, runnerConnected: false, runnerLastSeenAt: null,
      recommendRunner: false, recommendReason: null,
    }));
    service.getResume.and.returnValue(
      of({ turns: 0, lastMessageAt: null, threadStartedAt: null, prompt: 'NONE' as const }));
    service.teamsAccess.and.returnValue(of({ entitled: true }));
    service.getRunnerStatus.and.returnValue(of({ connected: false, lastSeenAt: null }));
    apiKeyService.getStatus.and.returnValue(of({
      present: false, maskedKey: null, last4: null, provider: null, mode: 'HOSTED',
      validatedAt: null, createdAt: null,
    } as ApiKeyStatus));

    TestBed.resetTestingModule();
    TestBed.configureTestingModule({
      imports: [AtelierComponent],
      providers: [
        provideNoopAnimations(),
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AtelierService, useValue: service },
        { provide: ApiKeyService, useValue: apiKeyService },
        { provide: MatSnackBar, useValue: snackBar },
        { provide: MatDialog, useValue: jasmine.createSpyObj<MatDialog>('MatDialog', ['open']) },
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: {
              paramMap: { get: (k: string) => (k === 'id' ? id : null) },
              queryParamMap: { get: () => null },
            },
            queryParamMap: of({ get: () => null } as unknown as ParamMap),
          },
        },
      ],
    });
    const fixture = TestBed.createComponent(AtelierComponent);
    fixture.detectChanges();
    return fixture;
  }

  it('relit la liste de la Vigie et ouvre le terminal Teams demandé', () => {
    const fixture = setup('t1', [teamsSummary]);

    expect(service.listWorkspaces).toHaveBeenCalledWith('VIGIE');
    expect(fixture.componentInstance.accessDenied()).toBeFalse();
    expect(fixture.componentInstance.activeWorkspaceId()).toBe('t1');
    expect(snackBar.open).not.toHaveBeenCalled();
  });

  it('un projet demandé sans la Forge présente la Forge, sans message d\'erreur', () => {
    const fixture = setup('w-projet', [teamsSummary]);

    expect(fixture.componentInstance.accessDenied()).toBeTrue();
    expect(fixture.componentInstance.activeWorkspaceId()).toBeNull();
    expect(snackBar.open).not.toHaveBeenCalled();
  });

  it('sans identifiant demandé, la liste de la Vigie n\'est pas relue (présentation Forge inchangée)', () => {
    const fixture = setup(null, [teamsSummary]);

    expect(service.listWorkspaces).not.toHaveBeenCalledWith('VIGIE');
    expect(fixture.componentInstance.accessDenied()).toBeTrue();
  });
});
