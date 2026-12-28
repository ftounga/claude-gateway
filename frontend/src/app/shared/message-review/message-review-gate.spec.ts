import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed, fakeAsync, tick } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { Subject, of } from 'rxjs';

import { MessageReviewState } from '../../core/models/message-reviews.models';
import { MessageReviewGate } from './message-review-gate';

describe('MessageReviewGate (F-313 / SF-313-02)', () => {
  const url = '/api/workspaces/w1/messages/reviews';
  let gate: MessageReviewGate;
  let http: HttpTestingController;
  let closed: Subject<boolean | undefined>;
  let open: jasmine.Spy;

  const review = (over: Partial<MessageReviewState> = {}): MessageReviewState => ({
    messageId: 'm1', blockIndex: 0, pending: false,
    findings: [{ nature: 'CONTREDIT', passage: '7 sites', preuve: '9 sites', explication: 'Neuf, pas sept.' }], ...over,
  });

  beforeEach(() => {
    closed = new Subject();
    open = jasmine.createSpy('open').and.returnValue({ afterClosed: () => closed });
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting(), { provide: MatDialog, useValue: { open } }],
    });
    gate = TestBed.inject(MessageReviewGate);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('en observation : le geste part tout de suite et rien n’est relu', fakeAsync(() => {
    gate.follow('w1');
    http.expectOne(url).flush({ active: false, reviews: [] });
    const proceed = jasmine.createSpy('proceed');
    gate.run('m1', 0, 'copy', proceed);
    expect(proceed).toHaveBeenCalledTimes(1);
    expect(open).not.toHaveBeenCalled();
    tick(60_000);
  }));

  it('un bloc signalé demande confirmation ; passer outre vaut pour les gestes suivants', fakeAsync(() => {
    gate.follow('w1');
    http.expectOne(url).flush({ active: true, reviews: [review()] });
    tick(MessageReviewGate.POLL_MS);
    http.expectOne(url).flush({ active: true, reviews: [review()] });

    const proceed = jasmine.createSpy('proceed');
    gate.run('m1', 0, 'deposit', proceed);
    expect(proceed).not.toHaveBeenCalled();
    expect(open.calls.mostRecent().args[1].data.proceedLabel).toBe('Déposer quand même');
    closed.next(true);
    expect(proceed).toHaveBeenCalledTimes(1);

    gate.run('m1', 0, 'mark', proceed);
    expect(proceed).toHaveBeenCalledTimes(2);
    expect(open).toHaveBeenCalledTimes(1);
    // Un autre bloc de la même réponse, sans constat, n'est pas retenu.
    gate.run('m1', 1, 'copy', proceed);
    expect(proceed).toHaveBeenCalledTimes(3);
  }));

  it('« Revenir au message » n’exécute rien et redemande au geste suivant', fakeAsync(() => {
    gate.follow('w1');
    http.expectOne(url).flush({ active: true, reviews: [review()] });
    tick(MessageReviewGate.POLL_MS);
    http.expectOne(url).flush({ active: true, reviews: [review()] });
    const proceed = jasmine.createSpy('proceed');
    gate.run('m1', 0, 'copy', proceed);
    closed.next(false);
    expect(proceed).not.toHaveBeenCalled();
    gate.run('m1', 0, 'copy', proceed);
    expect(open).toHaveBeenCalledTimes(2);
  }));

  it('un constat arrivé après le geste est dit, et les relectures s’arrêtent', fakeAsync(() => {
    const snack = spyOn(TestBed.inject(MatSnackBar), 'open').and.returnValue({ onAction: () => of(undefined) } as never);
    gate.follow('w1');
    http.expectOne(url).flush({ active: true, reviews: [review({ pending: true, findings: [] })] });
    const proceed = jasmine.createSpy('proceed');
    gate.run('m1', 0, 'copy', proceed);
    expect(proceed).toHaveBeenCalledTimes(1);

    tick(MessageReviewGate.POLL_MS);
    http.expectOne(url).flush({ active: true, reviews: [review()] });
    expect(snack).toHaveBeenCalledTimes(1);
    expect(open.calls.mostRecent().args[1].data.proceedLabel).toBeNull();
    tick(60_000);
  }));

  it('un geste fait avant que la relecture soit connue est rattrapé aussi', fakeAsync(() => {
    const snack = spyOn(TestBed.inject(MatSnackBar), 'open').and.returnValue({ onAction: () => of(undefined) } as never);
    gate.follow('w1');
    const proceed = jasmine.createSpy('proceed');
    gate.run('m1', 0, 'copy', proceed);
    expect(proceed).toHaveBeenCalledTimes(1);
    http.expectOne(url).flush({ active: true, reviews: [] });
    tick(MessageReviewGate.POLL_MS);
    http.expectOne(url).flush({ active: true, reviews: [review({ pending: true, findings: [] })] });
    expect(snack).not.toHaveBeenCalled();
    tick(MessageReviewGate.POLL_MS);
    http.expectOne(url).flush({ active: true, reviews: [review()] });
    expect(snack).toHaveBeenCalledTimes(1);
  }));

  it('l’attente est bornée à deux minutes', fakeAsync(() => {
    gate.follow('w1');
    let reads = 0;
    for (let i = 0; i <= MessageReviewGate.MAX_POLLS + 3; i++) {
      http.match(url).forEach((request) => {
        reads++;
        request.flush({ active: true, reviews: [review({ pending: true, findings: [] })] });
      });
      tick(MessageReviewGate.POLL_MS);
    }
    expect(reads).toBe(MessageReviewGate.MAX_POLLS + 1);
  }));

  it('deux terminaux ouverts côte à côte gardent chacun leur état', fakeAsync(() => {
    gate.follow('w1');
    http.expectOne(url).flush({ active: true, reviews: [review()] });
    gate.follow('w2');
    http.expectOne('/api/workspaces/w2/messages/reviews').flush({ active: false, reviews: [] });
    gate.run('m1', 0, 'copy', () => undefined);
    expect(open).toHaveBeenCalledTimes(1);
    tick(MessageReviewGate.POLL_MS);
    http.expectOne(url).flush({ active: true, reviews: [] });
  }));

  it('une lecture en panne ne retient aucun geste', () => {
    gate.follow('w1');
    http.expectOne(url).flush('x', { status: 500, statusText: 'Erreur' });
    const proceed = jasmine.createSpy('proceed');
    gate.run('m1', 0, 'mark', proceed);
    expect(proceed).toHaveBeenCalledTimes(1);
  });
});
