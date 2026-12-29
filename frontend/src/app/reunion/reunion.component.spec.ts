import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed, discardPeriodicTasks, fakeAsync, tick } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { provideNoopAnimations } from '@angular/platform-browser/animations';
import { Router, provideRouter } from '@angular/router';
import { of } from 'rxjs';

import { AuthService } from '../core/services/auth.service';
import { MeetingAnswer, MeetingBrief, MeetingSubject } from '../core/services/reunion.service';
import { RADAR_DRAFT_STATE } from '../shared/radar-draft';
import { POLL_MS, ReunionComponent } from './reunion.component';

/** F-306 / SF-306-03 — l'écran du mode réunion. */
describe('ReunionComponent', () => {
  let fixture: ComponentFixture<ReunionComponent>;
  let http: HttpTestingController;
  let snackBar: jasmine.SpyObj<MatSnackBar>;
  let dialog: jasmine.SpyObj<MatDialog>;

  const subject = (id: string, change: Partial<MeetingSubject> = {}): MeetingSubject => ({
    workspaceId: id, name: `sujet-${id}`, hostId: 'h', routineId: null, scheduled: false, runTime: null, lastBrief: null,
    lastRun: null, ...change,
  });
  const brief = (id: string, content = '## État\n- livré (18/12, Jira)'): MeetingBrief => ({
    id: `b-${id}`, workspaceId: id, subjectName: `sujet-${id}`, producedAt: '2026-12-21T06:31:00Z', ofToday: true, content,
  });
  const stamp = (ofToday: boolean) => ({ id: 'b', producedAt: '2026-12-21T06:31:00Z', ofToday, chars: 10 });
  const answer = (change: Partial<MeetingAnswer> = {}): MeetingAnswer => ({
    answer: 'Livré (fait du 18/12).', found: true, askedAt: '2026-12-21T09:00:00Z',
    sources: [{ workspaceId: 'a', subjectName: 'sujet-a', kind: 'FICHE', at: '2026-12-21T06:31:00Z', ofToday: true }],
    notices: [], costEur: 0.005, durationMs: 1200, ...change,
  });

  beforeEach(() => {
    localStorage.clear();
    snackBar = jasmine.createSpyObj<MatSnackBar>('MatSnackBar', ['open']);
    dialog = jasmine.createSpyObj<MatDialog>('MatDialog', ['open']);
    TestBed.configureTestingModule({
      imports: [ReunionComponent],
      providers: [
        provideHttpClient(), provideHttpClientTesting(), provideRouter([]), provideNoopAnimations(),
        { provide: AuthService, useValue: { userId: () => 'alice' } },
        { provide: MatSnackBar, useValue: snackBar },
      ],
    }).overrideProvider(MatDialog, { useValue: dialog });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());
  afterAll(() => localStorage.clear());

  function flushLists(subjects: MeetingSubject[], briefs: MeetingBrief[]): void {
    http.expectOne('/api/reunion/subjects').flush(subjects);
    http.expectOne('/api/reunion/briefs').flush(briefs);
    fixture.detectChanges();
  }

  function open(subjects: MeetingSubject[] = [subject('a')], briefs: MeetingBrief[] = []): ReunionComponent {
    fixture = TestBed.createComponent(ReunionComponent);
    fixture.detectChanges();
    flushLists(subjects, briefs);
    return fixture.componentInstance;
  }

  const text = (): string => (fixture.nativeElement as HTMLElement).textContent ?? '';
  const button = (selector: string): HTMLButtonElement =>
    (fixture.nativeElement as HTMLElement).querySelector(selector) as HTMLButtonElement;

  function ask(c: ReunionComponent, question: string): void {
    c.question.set(question);
    c.ask();
    fixture.detectChanges();
  }

  it('pose la question sur le sujet choisi et montre la réponse, sa source et son coût en euros', () => {
    const c = open([subject('a')], [brief('a')]);
    c.chooseSubject('a');
    ask(c, ' Où en est-on ? ');
    const request = http.expectOne('/api/reunion/ask');
    expect(request.request.body).toEqual({ question: 'Où en est-on ?', workspaceIds: ['a'] });
    expect(text()).toContain('Où en est-on ?');
    request.flush(answer());
    fixture.detectChanges();
    expect(text()).toContain('Livré (fait du 18/12).');
    expect(text()).toContain('sujet-a · fiche du 21/12');
    expect(text()).toContain('moins de 0,01 €');
    expect(text()).not.toContain('$');
  });

  it('dit que la question porte sur toutes les fiches tant qu’aucun sujet n’est choisi', async () => {
    const c = open([subject('a')], [brief('a')]);
    await fixture.whenStable();
    fixture.detectChanges();
    expect(button('.bar__subject').textContent).toContain('Toutes les fiches');
    ask(c, 'Quoi de neuf ?');
    const request = http.expectOne('/api/reunion/ask');
    expect(request.request.body.workspaceIds).toEqual([]);
    request.flush(answer());
  });

  it('montre les réserves de la réponse et distingue « Pas dans la fiche »', () => {
    const c = open([subject('a')], [brief('a')]);
    ask(c, 'Budget ?');
    http.expectOne('/api/reunion/ask').flush(answer({
      answer: 'Pas dans la fiche.', found: false, notices: ['« sujet-a » : fiche du 18/12/2026 à 07:31, pas d’aujourd’hui.'],
    }));
    fixture.detectChanges();
    expect(button('.answer--missing')).not.toBeNull();
    expect((fixture.nativeElement as HTMLElement).querySelector('.answer .notice')!.textContent).toContain('pas d’aujourd’hui');
  });

  it('la dernière réponse est en haut, et le carnet survit à un rechargement', () => {
    const c = open([subject('a')], [brief('a')]);
    ask(c, 'Une ?');
    http.expectOne('/api/reunion/ask').flush(answer());
    ask(c, 'Deux ?');
    http.expectOne('/api/reunion/ask').flush(answer({ askedAt: '2026-12-21T09:01:00Z' }));
    expect(c.answers().map((e) => e.question)).toEqual(['Deux ?', 'Une ?']);
    fixture.destroy();
    expect(open().answers().map((e) => e.question)).toEqual(['Deux ?', 'Une ?']);
  });

  it('rend la question à la saisie quand la réponse échoue, avec le motif du serveur', () => {
    const c = open([subject('a')], [brief('a')]);
    ask(c, 'Et le budget ?');
    http.expectOne('/api/reunion/ask').flush(
      { error: 'reunion_timeout', message: 'Pas de réponse à temps. Ouvrez la fiche, ou réessayez.' },
      { status: 504, statusText: 'Gateway Timeout' });
    fixture.detectChanges();
    expect(c.question()).toBe('Et le budget ?');
    expect(text()).toContain('Pas de réponse à temps.');
    expect(c.notebook().exchanges).toEqual([]);
  });

  it('n’envoie ni question vide ni deuxième question pendant la première', () => {
    const c = open();
    ask(c, '   ');
    ask(c, 'Une ?');
    ask(c, 'Deux ?');
    http.expectOne('/api/reunion/ask').flush(answer());
    expect(c.question()).toBe('Deux ?');
  });

  it('ne programme rien d’office : cases décochées, bouton éteint', () => {
    const c = open([subject('a'), subject('b')]);
    c.tab.set('fiches');
    fixture.detectChanges();
    expect(c.checked().size).toBe(0);
    expect(button('.schedule__save').disabled).toBeTrue();
    expect(button('.schedule__prepare').disabled).toBeTrue();
  });

  it('programme les sujets cochés à l’heure choisie', () => {
    const c = open([subject('a', { scheduled: true, runTime: '08:00' }), subject('b')]);
    c.tab.set('fiches');
    expect(c.runTime()).toBe('08:00');
    expect(c.scheduleDirty()).toBeFalse();
    c.toggle(c.subjects()[1], true);
    fixture.detectChanges();
    button('.schedule__save').click();
    const request = http.expectOne('/api/reunion/schedule');
    expect(request.request.method).toBe('PUT');
    expect(request.request.body).toEqual({ workspaceIds: ['a', 'b'], runTime: '08:00' });
    request.flush([subject('a', { scheduled: true, runTime: '08:00' }), subject('b', { scheduled: true, runTime: '08:00' })]);
    expect(c.scheduleDirty()).toBeFalse();
    expect(snackBar.open.calls.mostRecent().args[0]).toContain('2 fiche(s) chaque matin de semaine à 08:00');
  });

  it('dit le refus d’une préparation, sujet par sujet', () => {
    const c = open();
    c.prepare(['a']);
    http.expectOne('/api/reunion/briefs/prepare').flush([{
      workspaceId: 'a', subjectName: 'sujet-a', started: false, code: 'routine_host_offline', message: 'Le poste est hors ligne.',
    }]);
    flushLists([subject('a')], []);
    expect(snackBar.open.calls.mostRecent().args[0]).toBe('sujet-a : Le poste est hors ligne.');
  });

  it('relit l’état pendant une préparation, sans défaire les cases en cours, puis s’arrête', fakeAsync(() => {
    // La page du lanceur de tests peut être réellement masquée : la visibilité est fixée ici.
    const visibility = spyOnProperty(document, 'visibilityState', 'get').and.returnValue('hidden');
    const running = { status: 'RUNNING' as const, startedAt: '2026-12-21T09:00:00Z', finishedAt: null, costEur: null };
    const c = open([subject('a', { lastRun: running })]);
    c.toggle(c.subjects()[0], true);
    tick(POLL_MS);
    http.expectNone('/api/reunion/subjects'); // page masquée : rien n'est demandé
    visibility.and.returnValue('visible');
    tick(POLL_MS);
    flushLists([subject('a', { lastBrief: stamp(true) })], [brief('a')]);
    expect(c.checked().has('a')).toBeTrue();
    expect(c.briefs().length).toBe(1);
    tick(POLL_MS);
    http.expectNone('/api/reunion/subjects');
    discardPeriodicTasks();
  }));

  it('signale une fiche ancienne et une préparation terminée sans fiche', () => {
    const c = open([subject('a', {
      lastBrief: stamp(false),
      lastRun: { status: 'DONE', startedAt: '2026-12-22T06:30:00Z', finishedAt: '2026-12-22T06:33:00Z', costEur: 1.2 },
    })], [brief('a')]);
    c.tab.set('fiches');
    fixture.detectChanges();
    expect(text()).toContain('pas d’aujourd’hui');
    expect(text()).toContain('terminée sans fiche');
  });

  it('lit une fiche en Markdown, sans exécuter ce qu’elle contient', () => {
    const c = open([subject('a', { lastBrief: stamp(true) })],
      [brief('a', '## État\n- livré\n<img src="x" onerror="window.pirate=1"><script>window.pirate=1</script>')]);
    c.tab.set('fiches');
    c.toggleBrief(c.subjects()[0]);
    fixture.detectChanges();
    const rendered = (fixture.nativeElement as HTMLElement).querySelector('.brief')!;
    expect(rendered.querySelector('h2')!.textContent).toBe('État');
    expect(rendered.querySelector('script')).toBeNull();
    expect(rendered.innerHTML).not.toContain('onerror');
  });

  it('dépose le compte rendu en brouillon dans le terminal du sujet, sans effacer le carnet', () => {
    const c = open();
    const navigate = spyOn(TestBed.inject(Router), 'navigate').and.resolveTo(true);
    c.tab.set('notes');
    c.setNotes('- bascule validée');
    fixture.detectChanges();
    expect(button('.notes__report').disabled).withContext('aucun sujet choisi').toBeTrue();
    c.chooseSubject('a');
    fixture.detectChanges();
    button('.notes__report').click();
    const [commands, extras] = navigate.calls.mostRecent().args;
    expect(commands).toEqual(['/atelier', 'a']);
    expect(extras!.state![RADAR_DRAFT_STATE]).toContain('- bascule validée');
    expect(c.notebook().notes).toBe('- bascule validée');
  });

  it('n’efface le carnet qu’après confirmation, et garde le sujet', () => {
    const c = open();
    c.chooseSubject('a');
    c.setNotes('à garder');
    dialog.open.and.returnValue({ afterClosed: () => of(false) } as never);
    c.newMeeting();
    expect(c.notebook().notes).toBe('à garder');
    dialog.open.and.returnValue({ afterClosed: () => of(true) } as never);
    c.newMeeting();
    expect(c.notebook().notes).toBe('');
    expect(c.notebook().subjectId).toBe('a');
  });

  it('prévient quand l’appareil ne garde plus les notes', () => {
    const c = open();
    spyOn(Storage.prototype, 'setItem').and.throwError('plein');
    c.setNotes('x');
    fixture.detectChanges();
    expect(text()).toContain('ne garde plus vos notes');
  });

  it('explique un refus de droit et permet de réessayer', () => {
    fixture = TestBed.createComponent(ReunionComponent);
    fixture.detectChanges();
    http.expectOne('/api/reunion/briefs');
    http.expectOne('/api/reunion/subjects').flush(null, { status: 403, statusText: 'Forbidden' });
    fixture.detectChanges();
    expect(text()).toContain('droit d’Atelier');
  });
});
