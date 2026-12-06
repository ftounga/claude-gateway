import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideNoopAnimations } from '@angular/platform-browser/animations';

import { HostTeamsUiaComponent } from './host-teams-uia.component';

describe('HostTeamsUiaComponent (F-283 / SF-283-02)', () => {
  let fixture: ComponentFixture<HostTeamsUiaComponent>;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [HostTeamsUiaComponent],
      providers: [provideHttpClient(), provideHttpClientTesting(), provideNoopAnimations()],
    });
    fixture = TestBed.createComponent(HostTeamsUiaComponent);
    fixture.componentRef.setInput('hostId', 'h1');
    http = TestBed.inject(HttpTestingController);
    fixture.detectChanges();
  });

  afterEach(() => {
    http.verify();
    fixture.destroy();
  });

  function text(): string {
    return (fixture.nativeElement as HTMLElement).textContent ?? '';
  }

  function button(): HTMLButtonElement | null {
    return (fixture.nativeElement as HTMLElement).querySelector('.teams-uia__test');
  }

  it('prêt : « à vérifier » puis Tester rend « oui » avec le titre et le nombre de messages', () => {
    http.expectOne('/api/runner-hosts/h1/teams-uia').flush({ state: 'READY', message: 'Prêt' });
    fixture.detectChanges();
    expect(text()).toContain('Teams lisible : à vérifier');

    button()!.click();
    const req = http.expectOne('/api/runner-hosts/h1/teams-uia/test');
    expect(req.request.method).toBe('POST');
    req.flush({ readable: true, title: 'David Martin', messageCount: 12, durationMs: 1900, code: null,
      message: 'Teams est lisible' });
    fixture.detectChanges();
    expect(text()).toContain('Teams lisible : oui');
    expect(text()).toContain('« David Martin », 12 message(s) lu(s) en 1,9 s');
  });

  it('Teams fermé : « non » et la raison', () => {
    http.expectOne('/api/runner-hosts/h1/teams-uia').flush({ state: 'READY', message: 'Prêt' });
    fixture.detectChanges();
    button()!.click();
    http.expectOne('/api/runner-hosts/h1/teams-uia/test').flush({ readable: false, title: null, messageCount: 0,
      durationMs: 0, code: 'teams_closed', message: "Teams n'est pas ouvert sur ce poste." });
    fixture.detectChanges();
    expect(text()).toContain('Teams lisible : non');
    expect(text()).toContain("Teams n'est pas ouvert sur ce poste.");
  });

  it('runner ancien ou poste hors ligne : « non », la raison, pas de Tester', () => {
    http.expectOne('/api/runner-hosts/h1/teams-uia')
      .flush({ state: 'UPDATE_RUNNER', message: 'Mettez à jour le runner de ce poste.' });
    fixture.detectChanges();
    expect(text()).toContain('Teams lisible : non');
    expect(text()).toContain('Mettez à jour le runner');
    expect(button()).toBeNull();
  });

  it('état illisible : rien ne s’affiche', () => {
    http.expectOne('/api/runner-hosts/h1/teams-uia').flush('x', { status: 500, statusText: 'KO' });
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).querySelector('.teams-uia')).toBeNull();
  });
});
