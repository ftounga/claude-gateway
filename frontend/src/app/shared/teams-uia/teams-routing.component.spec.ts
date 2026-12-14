import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideNoopAnimations } from '@angular/platform-browser/animations';
import { provideRouter } from '@angular/router';

import { TeamsRoutingView } from '../../core/services/teams-uia.service';
import { TeamsRoutingComponent, UNFILED } from './teams-routing.component';

const BASE = '/api/workspaces/central/teams-routing';

/** Données fictives uniquement. */
function fakeView(over: Partial<TeamsRoutingView> = {}): TeamsRoutingView {
  return {
    collectionId: 'r1',
    subjects: [{ id: 'waf', name: 'Projet WAF' }, { id: 'vuln', name: 'Vulnérabilités' }],
    proposals: [
      { id: 'p1', conversation: 'Équipe WAF', messageCount: 3, proposed: { id: 'waf', name: 'Projet WAF' },
        source: 'TICKETS', evidence: 'cite WAF-12, déjà dans « Projet WAF »', decision: null, finalSubject: null,
        deposited: false },
      { id: 'p2', conversation: 'Café', messageCount: 1, proposed: null, source: 'AUCUNE', evidence: null,
        decision: null, finalSubject: null, deposited: false },
    ],
    ...over,
  };
}

describe('TeamsRoutingComponent (F-300 / SF-300-03)', () => {
  let fixture: ComponentFixture<TeamsRoutingComponent>;
  let http: HttpTestingController;
  let closed: boolean[];

  function open(direct = false, view: TeamsRoutingView = fakeView()): void {
    fixture = TestBed.createComponent(TeamsRoutingComponent);
    fixture.componentRef.setInput('workspaceId', 'central');
    fixture.componentRef.setInput('collectionId', 'r1');
    closed = [];
    fixture.componentInstance.closed.subscribe((v) => closed.push(v));
    fixture.detectChanges();
    http.expectOne(BASE + '/settings').flush({ direct, autoProcess: false });
    if (direct) {
      const req = http.expectOne(BASE + '/r1/direct');
      expect(req.request.method).toBe('POST');
      req.flush(view);
    } else {
      http.expectOne(BASE + '/r1').flush(view);
    }
    fixture.detectChanges();
  }

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [TeamsRoutingComponent],
      providers: [provideHttpClient(), provideHttpClientTesting(), provideNoopAnimations(), provideRouter([])],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('montre chaque conversation, son sujet proposé et l’indice, et le lien vers l’explication', () => {
    open();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelectorAll('.tr__row').length).toBe(2);
    expect(el.textContent).toContain('cite WAF-12');
    expect(el.textContent).toContain('aucune');
    expect(el.querySelector('a.tr__help')?.getAttribute('href')).toBe('/aide/ventiler-teams');
    expect(fixture.componentInstance.currentOf(fixture.componentInstance.view()!.proposals[1])).toBe(UNFILED);
  });

  it('« Valider la ventilation » envoie les choix, corrections et « à ranger » compris', () => {
    open();
    const c = fixture.componentInstance;
    c.choose(c.view()!.proposals[1], 'vuln');
    c.validate();
    const req = http.expectOne(BASE + '/r1/decide');
    expect(req.request.body).toEqual({ choices: [
      { proposalId: 'p1', workspaceId: 'waf' }, { proposalId: 'p2', workspaceId: 'vuln' }] });
    req.flush(fakeView({ proposals: fakeView().proposals.map((p) => ({ ...p, decision: 'VALIDE',
      finalSubject: p.id === 'p1' ? { id: 'waf', name: 'Projet WAF' } : { id: 'vuln', name: 'Vulnérabilités' },
      deposited: true })) }));
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('déposée dans « Projet WAF »');
    expect(c.pendingChoices().length).toBe(0);
    expect(fixture.nativeElement.querySelector('.tr__process-start')?.textContent).toContain('Traiter 2 sujets');
  });

  it('en mode direct, la ventilation est faite à l’ouverture et l’écran montre le résultat', () => {
    open(true, fakeView({ proposals: [{ ...fakeView().proposals[0], decision: 'DIRECTE',
      finalSubject: { id: 'waf', name: 'Projet WAF' }, deposited: true }] }));
    expect(fixture.nativeElement.textContent).toContain('(directe)');
    expect(fixture.componentInstance.decided()).toBeTrue();
  });

  it('la case « Ventiler directement » enregistre le réglage', () => {
    open();
    fixture.componentInstance.toggleDirect(true);
    const req = http.expectOne(BASE + '/settings');
    expect(req.request.method).toBe('PUT');
    expect(req.request.body).toEqual({ direct: true, autoProcess: false });
    req.flush({ direct: true, autoProcess: false });
    expect(fixture.componentInstance.settings().direct).toBeTrue();
  });

  it('« Traiter » lance le traitement et montre l’état par sujet', () => {
    open(false, fakeView({ proposals: [{ ...fakeView().proposals[0], decision: 'VALIDE',
      finalSubject: { id: 'waf', name: 'Projet WAF' }, deposited: true }] }));
    fixture.componentInstance.startProcess();
    http.expectOne(BASE + '/r1/process').flush({ running: false, costEur: 0.4, report: 'Compte rendu',
      subjects: [{ name: 'Projet WAF', workspaceId: 'waf', status: 'INCOMPLET', reason: 'sujet occupé' }] });
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.textContent).toContain('incomplet');
    expect(el.textContent).toContain('sujet occupé');
    expect(el.textContent).toContain('Compte rendu');
    fixture.componentInstance.ngOnDestroy();
  });

  it('Échap ferme ; « déposé » n’est vrai qu’après une décision', () => {
    open();
    fixture.componentInstance.onKeydown(new KeyboardEvent('keydown', { key: 'Escape' }));
    expect(closed).toEqual([false]);
  });
});
