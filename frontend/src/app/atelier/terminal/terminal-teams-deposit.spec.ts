import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { NoopAnimationsModule } from '@angular/platform-browser/animations';
import { provideRouter } from '@angular/router';

import { AtelierTerminalComponent } from './atelier-terminal.component';

/**
 * **Déposer dans Teams** (F-303 / SF-303-02) : le bouton sur un bloc ```message quand le poste le sait, le message
 * « relisez et appuyez sur Entrée dans Teams », et la liste à choisir quand le destinataire est ambigu.
 */
describe('AtelierTerminalComponent — déposer un message dans Teams (F-303 / SF-303-02)', () => {
  let fixture: ComponentFixture<AtelierTerminalComponent>;
  let component: AtelierTerminalComponent;
  let http: HttpTestingController;

  const workspaceId = 'w-1';
  const messageId = '11111111-2222-3333-4444-555555555555';
  const reply = [
    '```mail',
    'À : Zahi',
    'Objet : Compte forge',
    '',
    'Bonjour Zahi',
    '```',
    '',
    '```message',
    'À : Monica Dupont',
    '',
    'Bonjour Monica, peux-tu valider ?',
    '```',
  ].join('\n');
  const depositUrl = `/api/workspaces/${workspaceId}/teams-uia/deposit`;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [AtelierTerminalComponent, NoopAnimationsModule],
      providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])],
    }).compileComponents();
    fixture = TestBed.createComponent(AtelierTerminalComponent);
    component = fixture.componentInstance;
    http = TestBed.inject(HttpTestingController);
    component.projectName = 'mon-projet';
  });

  function host(): HTMLElement {
    return fixture.nativeElement as HTMLElement;
  }

  function open(deposit: boolean): void {
    component.projectId = workspaceId;
    component.teamsDeposit = deposit;
    component.messages = [{ id: messageId, role: 'ASSISTANT', content: reply, actions: [] }];
    fixture.detectChanges();
    http.match(`/api/workspaces/${workspaceId}/messages/sends`).forEach((req) => req.flush([]));
    fixture.detectChanges();
  }

  function encarts(): HTMLElement[] {
    return Array.from(host().querySelectorAll<HTMLElement>('app-copy-block.terminal-message-block'));
  }

  it('sans la capacité du poste, aucun bouton ; avec, seulement sur le bloc message (pas le mail)', () => {
    open(false);
    expect(host().querySelector('.copy-block-deposit')).toBeNull();

    component.teamsDeposit = true;
    fixture.componentRef.changeDetectorRef.markForCheck();
    fixture.detectChanges();
    expect(encarts()[0].querySelector('.copy-block-deposit')).toBeNull();
    expect(encarts()[1].querySelector('.copy-block-deposit')?.textContent).toContain('Déposer dans Teams');
  });

  it('déposé : la phrase « relisez et appuyez sur Entrée dans Teams » et la mention non résolue', () => {
    open(true);
    encarts()[1].querySelector<HTMLButtonElement>('.copy-block-deposit')?.click();
    const post = http.expectOne(depositUrl);
    expect(post.request.body).toEqual({ messageId, blockIndex: 1, aid: null, label: null });
    fixture.detectChanges();
    expect(encarts()[1].querySelector('.copy-block-deposit')?.textContent).toContain('Dépôt…');
    post.flush({ status: 'DEPOSITED', recipient: 'Monica Dupont', conversation: 'DUPONT Monica', candidates: [],
      mentions: [{ name: 'Monica Dupont', resolved: false, reason: 'absente' }],
      message: 'Déposé dans la conversation « DUPONT Monica » : relisez et appuyez sur Entrée dans Teams.'
        + ' @Monica Dupont non résolue, à ajouter à la main.' });
    fixture.detectChanges();
    const text = host().querySelector('.terminal-deposit')?.textContent ?? '';
    expect(text).toContain('relisez et appuyez sur Entrée dans Teams');
    expect(text).toContain('@Monica Dupont non résolue, à ajouter à la main');
  });

  it('ambigu : la liste est proposée, et le choix redépose dans CETTE conversation', () => {
    open(true);
    encarts()[1].querySelector<HTMLButtonElement>('.copy-block-deposit')?.click();
    http.expectOne(depositUrl).flush({ status: 'CHOOSE', recipient: 'Monica Dupont', conversation: null,
      candidates: [{ label: 'DUPONT Monica', type: 'person', aid: 'p1' },
        { label: 'DUPONT Monica (RH)', type: 'person', aid: 'p2' }],
      mentions: [], message: 'Plusieurs conversations correspondent à « Monica Dupont » : choisissez-la.' });
    fixture.detectChanges();
    const choices = host().querySelectorAll<HTMLButtonElement>('.terminal-deposit__choice');
    expect(choices.length).toBe(2);
    choices[1].click();
    const again = http.expectOne(depositUrl);
    expect(again.request.body).toEqual({ messageId, blockIndex: 1, aid: 'p2', label: 'DUPONT Monica (RH)' });
  });
});
