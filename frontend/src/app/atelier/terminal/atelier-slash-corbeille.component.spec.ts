import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideNoopAnimations } from '@angular/platform-browser/animations';
import { provideRouter } from '@angular/router';

import { AtelierSlashCorbeilleComponent } from './atelier-slash-corbeille.component';

/** **`/corbeille`** (F-292 / SF-292-04) : la corbeille du poste et les historiques repris, sans tour modèle. */
describe('Le panneau /corbeille (F-292 / SF-292-04)', () => {
  let http: HttpTestingController;

  function render(hostId: string | null, workspaceId: string | null) {
    TestBed.configureTestingModule({
      imports: [AtelierSlashCorbeilleComponent],
      providers: [provideNoopAnimations(), provideHttpClient(), provideHttpClientTesting(), provideRouter([])],
    });
    http = TestBed.inject(HttpTestingController);
    const fixture = TestBed.createComponent(AtelierSlashCorbeilleComponent);
    fixture.componentRef.setInput('hostId', hostId);
    fixture.componentRef.setInput('workspaceId', workspaceId);
    fixture.detectChanges();
    return fixture;
  }

  afterEach(() => http.verify());

  it('liste la corbeille du poste et les historiques repris du sujet', () => {
    const fixture = render('h1', 'w1');
    http.expectOne('/api/workspaces/w1/historiques-repris')
      .flush([{ id: 'o', name: 'pentest-opera', projectPath: 'pentest-opera', archivedAt: '2026-12-09T10:00:00Z', restoreUntil: null }]);
    http.expectOne((r) => r.url === '/api/workspaces/corbeille' && r.params.get('hostId') === 'h1')
      .flush([{ id: 'a', name: 'pentest-aemi', projectPath: 'pentest-aemi', archivedAt: '2026-12-09T10:00:00Z', restoreUntil: '2027-01-08T10:00:00Z' }]);
    fixture.detectChanges();

    const text: string = fixture.nativeElement.textContent;
    expect(text).toContain('Historiques repris dans ce sujet');
    expect(text).toContain('pentest-opera');
    expect(text).toContain('pentest-aemi');
    expect(text).toContain('restaurable jusqu\'au 08/01/2027');
  });

  it('[Restaurer] restaure, le dit et prévient le parent', () => {
    const fixture = render('h1', null);
    let changed = 0;
    fixture.componentInstance.changed.subscribe(() => changed++);
    http.expectOne((r) => r.url === '/api/workspaces/corbeille')
      .flush([{ id: 'a', name: 'pentest-aemi', projectPath: 'pentest-aemi', archivedAt: null, restoreUntil: null }]);
    fixture.detectChanges();

    (fixture.nativeElement.querySelector('button[aria-label="Restaurer le sujet pentest-aemi"]') as HTMLButtonElement).click();
    http.expectOne('/api/workspaces/a/restaurer').flush({ id: 'a', name: 'pentest-aemi', state: 'LIVE' });
    fixture.detectChanges();

    expect(changed).toBe(1);
    expect(fixture.nativeElement.textContent).toContain('« pentest-aemi » est restauré');
    expect(fixture.nativeElement.textContent).toContain('La corbeille est vide');
  });

  it('un refus (dossier repris) est dit, sans rien retirer', () => {
    const fixture = render('h1', null);
    http.expectOne((r) => r.url === '/api/workspaces/corbeille')
      .flush([{ id: 'a', name: 'pentest-aemi', projectPath: 'pentest-aemi', archivedAt: null, restoreUntil: null }]);
    fixture.detectChanges();
    (fixture.nativeElement.querySelector('button[aria-label="Restaurer le sujet pentest-aemi"]') as HTMLButtonElement).click();
    http.expectOne('/api/workspaces/a/restaurer')
      .flush({ message: 'Le dossier est repris par « pentests ».' }, { status: 409, statusText: 'Conflict' });
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('Le dossier est repris');
    expect(fixture.nativeElement.textContent).toContain('pentest-aemi');
  });
});
