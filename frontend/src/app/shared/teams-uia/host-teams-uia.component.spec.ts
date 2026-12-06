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

  const hotkeyOff = {
    enabled: false, combo: 'Ctrl+Alt+T', workspaceId: null, subjects: [{ id: 'w1', name: 'ER1J' }],
    supported: true, notice: null,
  };

  /** L'état du poste, puis (hors poste non Windows) le réglage du raccourci (F-283 / SF-283-04). */
  function ready(state = 'READY', message = 'Prêt', hotkey: object = hotkeyOff): void {
    http.expectOne('/api/runner-hosts/h1/teams-uia').flush({ state, message });
    if (state !== 'NOT_WINDOWS') {
      http.expectOne('/api/runner-hosts/h1/teams-uia/hotkey').flush(hotkey);
    }
    fixture.detectChanges();
  }

  function button(): HTMLButtonElement | null {
    return (fixture.nativeElement as HTMLElement).querySelector('.teams-uia__test');
  }

  it('prêt : « à vérifier » puis Tester rend « oui » avec le titre et le nombre de messages', () => {
    ready();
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
    ready();
    button()!.click();
    http.expectOne('/api/runner-hosts/h1/teams-uia/test').flush({ readable: false, title: null, messageCount: 0,
      durationMs: 0, code: 'teams_closed', message: "Teams n'est pas ouvert sur ce poste." });
    fixture.detectChanges();
    expect(text()).toContain('Teams lisible : non');
    expect(text()).toContain("Teams n'est pas ouvert sur ce poste.");
  });

  it('runner ancien ou poste hors ligne : « non », la raison, pas de Tester', () => {
    ready('UPDATE_RUNNER', 'Mettez à jour le runner de ce poste.',
      { ...hotkeyOff, supported: false, notice: 'Mettez à jour le runner de ce poste pour utiliser le raccourci.' });
    expect(text()).toContain('Teams lisible : non');
    expect(text()).toContain('Mettez à jour le runner');
    expect(button()).toBeNull();
  });

  it('état illisible : rien ne s’affiche', () => {
    http.expectOne('/api/runner-hosts/h1/teams-uia').flush('x', { status: 500, statusText: 'KO' });
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).querySelector('.teams-uia')).toBeNull();
  });

  describe('raccourci clavier (F-283 / SF-283-04)', () => {
    it('désactivé par défaut ; l’activer choisit le premier sujet et enregistre', () => {
      ready();
      expect(text()).toContain('Raccourci Ctrl+Alt+T');
      fixture.componentInstance.toggle(true);
      const req = http.expectOne('/api/runner-hosts/h1/teams-uia/hotkey');
      expect(req.request.method).toBe('PUT');
      expect(req.request.body).toEqual({ enabled: true, combo: 'Ctrl+Alt+T', workspaceId: 'w1' });
      req.flush({ ...hotkeyOff, enabled: true, workspaceId: 'w1' });
      fixture.detectChanges();
      expect((fixture.nativeElement as HTMLElement).querySelector('.teams-hotkey select')).not.toBeNull();
    });

    // F-285 / SF-285-03 — « Envoyer sans confirmation », éteint par défaut.
    it('propose « Envoyer sans confirmation », éteint par défaut, et l’enregistre', () => {
      ready('READY', 'Prêt', { ...hotkeyOff, enabled: true, workspaceId: 'w1', sendWithoutConfirm: false });
      expect(text()).toContain('Envoyer sans confirmation');
      expect(text()).toContain('Chaque appui attend votre validation');
      fixture.componentInstance.save({ sendWithoutConfirm: true });
      const req = http.expectOne('/api/runner-hosts/h1/teams-uia/hotkey');
      expect(req.request.body).toEqual({ enabled: true, combo: 'Ctrl+Alt+T', workspaceId: 'w1',
        sendWithoutConfirm: true });
      req.flush({ ...hotkeyOff, enabled: true, workspaceId: 'w1', sendWithoutConfirm: true });
      fixture.detectChanges();
      expect(text()).toContain('Chaque appui part aussitôt');
    });

    it('poste non Windows : ni lecture du réglage ni interrupteur', () => {
      ready('NOT_WINDOWS', "Ce poste n'est pas sous Windows.");
      expect((fixture.nativeElement as HTMLElement).querySelector('.teams-hotkey')).toBeNull();
    });
  });
});
