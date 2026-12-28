import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed, discardPeriodicTasks, fakeAsync, tick } from '@angular/core/testing';

import { DecisionNoteView } from '../../core/models/decision-notes.models';
import { DecisionNotesFeed } from './decision-notes-feed';
import { TerminalDecisionNotesComponent } from './terminal-decision-notes.component';

function note(over: Partial<DecisionNoteView> = {}): DecisionNoteView {
  return {
    id: Math.random().toString(), messageId: 'm-1', subjectId: 's-1', subject: 'waf', kind: 'DECISION',
    text: 'Le blocage est activé.', oldValue: null, doubtful: false, status: 'ECRITE', reason: null,
    staleDeliverables: [], saidAt: '2026-12-22T20:12:00Z', ...over,
  };
}

/** F-311 / SF-311-04 — la ligne sous la réponse et sa relecture. */
describe('TerminalDecisionNotesComponent (F-311 / SF-311-04)', () => {
  function render(notes: DecisionNoteView[]): HTMLElement {
    const fixture = TestBed.createComponent(TerminalDecisionNotesComponent);
    fixture.componentRef.setInput('notes', notes);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  it('une note : ce qui a été noté, où, et ce que cela remplace', () => {
    const host = render([note({ oldValue: 'partiel', doubtful: true })]);
    expect(host.textContent).toContain(
      'Noté dans waf : Le blocage est activé. Remplace « partiel ». Sujet à confirmer.');
    expect(host.querySelector('button')).toBeNull();
  });

  it('plusieurs notes : une ligne à déplier, avec ce qui attend', () => {
    const host = render([note(), note({ subject: 'alarm4tech' }),
      note({ status: 'A_ECRIRE', reason: 'poste hors ligne' })]);
    expect(host.querySelector('summary')?.textContent)
      .toContain('2 notes rangées : waf, alarm4tech · 1 en attente (poste hors ligne)');
    expect(host.querySelectorAll('li').length).toBe(3);
  });

  it('déjà notée par l’agent : rien', () => {
    expect(render([note({ status: 'DEJA_NOTEE' })]).querySelector('p, details')).toBeNull();
  });

  it('non écrite : la raison est dite', () => {
    expect(render([note({ status: 'NON_ECRITE', reason: 'fiche trop volumineuse' })]).textContent)
      .toContain('Non noté dans waf (fiche trop volumineuse)');
  });

  it('sujet retiré : le nom vide de la passerelle ne laisse pas de trou, et la phrase est ponctuée', () => {
    expect(render([note({ subject: '', text: 'Échéance le 15', oldValue: 'le 10' })]).textContent)
      .toContain('Noté dans un sujet retiré : Échéance le 15. Remplace « le 10 ».');
    expect(render([note({ subject: '' }), note()]).querySelector('summary')?.textContent)
      .toContain('2 notes rangées : un sujet retiré, waf');
  });

  it('livrables contredits : nommés une seule fois', () => {
    const host = render([note({ staleDeliverables: ['a.html', 'a.pdf'] }), note({ staleDeliverables: ['a.html'] })]);
    expect(host.querySelector('.dn--check')?.textContent)
      .toContain("À vérifier : a.html, a.pdf portent encore l'ancienne valeur.");
  });
});

describe('DecisionNotesFeed (F-311 / SF-311-04)', () => {
  let feed: DecisionNotesFeed;
  let http: HttpTestingController;
  const url = (id: string) => `/api/workspaces/${id}/messages/decision-notes`;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [DecisionNotesFeed, provideHttpClient(), provideHttpClientTesting()],
    });
    feed = TestBed.inject(DecisionNotesFeed);
    http = TestBed.inject(HttpTestingController);
  });

  it('relit après la fin d’un tour, puis tant qu’une note attend et que l’onglet est visible', fakeAsync(() => {
    const hidden = spyOnProperty(document, 'hidden', 'get').and.returnValue(false);
    feed.open('w-1');
    http.expectOne(url('w-1')).flush([]);
    feed.turnEnded();
    tick(15_000);
    http.expectOne(url('w-1')).flush([note({ status: 'A_ECRIRE' })]);
    expect(feed.of('m-1').length).toBe(1);
    tick(285_000);
    http.match(url('w-1')).forEach((r) => r.flush([note({ status: 'A_ECRIRE' })]));
    hidden.and.returnValue(true);
    tick(DecisionNotesFeed.WAITING_MS);
    http.expectNone(url('w-1'));
    hidden.and.returnValue(false);
    tick(DecisionNotesFeed.WAITING_MS);
    http.expectOne(url('w-1')).flush([note()]);
    tick(DecisionNotesFeed.WAITING_MS * 2);
    http.expectNone(url('w-1'));
    discardPeriodicTasks();
  }));

  it('ignore la réponse du terminal quitté ; une lecture en échec ne dit rien', () => {
    feed.open('w-1');
    const late = http.expectOne(url('w-1'));
    feed.open('w-2');
    late.flush([note()]);
    expect(feed.of('m-1')).toEqual([]);
    http.expectOne(url('w-2')).flush('', { status: 500, statusText: 'KO' });
    expect(feed.of('m-1')).toEqual([]);
    feed.ngOnDestroy();
  });

  it('terminal refermé : plus aucune relecture, les lignes sont effacées', fakeAsync(() => {
    feed.open('w-1');
    http.expectOne(url('w-1')).flush([note({ status: 'A_ECRIRE' })]);
    feed.turnEnded();
    feed.open(null);
    tick(DecisionNotesFeed.WAITING_MS * 2);
    http.expectNone(url('w-1'));
    expect(feed.of('m-1')).toEqual([]);
  }));
});
