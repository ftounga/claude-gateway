import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { of } from 'rxjs';

import { BackgroundProcess } from '../../core/models/background-process.models';
import { DISMISSED_KEY } from '../../core/services/background-process.service';
import { HostPresenceService } from '../../core/services/host-presence.service';
import { BackgroundProcessesComponent } from './background-processes.component';

const ago = (ms: number) => new Date(Date.now() - ms).toISOString();

function proc(id: string, over: Partial<BackgroundProcess> = {}): BackgroundProcess {
  return {
    id, hostId: 'h1', hostName: 'EDENRED', workspaceId: 'w1', workspaceName: 'Audit', name: `Travail ${id}`,
    source: 'FILE', state: 'RUNNING', step: 'Collecte IAM', done: 12, total: 48, unit: 'comptes', message: null,
    exitCode: null, tail: ['ok compte 11', 'ok compte 12'], startedAt: ago(12 * 60_000), lastSignalAt: ago(5_000),
    endedAt: null, ...over,
  };
}

describe('BackgroundProcessesComponent (F-293)', () => {
  let fixture: ComponentFixture<BackgroundProcessesComponent>;
  let http: HttpTestingController;
  /** Horloge maîtrisée : l'écran lit l'instant de la réponse, pas celui de sa construction. */
  const clock = signal(Date.now());
  /** Confirmation simulée du MatDialog (SF-308-05). */
  let confirmResult = true;
  const dialogOpen = jasmine.createSpy('dialog.open');
  const snackOpen = jasmine.createSpy('snackBar.open');

  function build(inputs: Record<string, unknown>): HTMLElement {
    TestBed.configureTestingModule({
      imports: [BackgroundProcessesComponent],
      providers: [
        provideHttpClient(), provideHttpClientTesting(),
        { provide: HostPresenceService, useValue: { now: clock, watchClock: () => () => undefined } },
        { provide: MatDialog, useValue: { open: dialogOpen } },
        { provide: MatSnackBar, useValue: { open: snackOpen } },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(BackgroundProcessesComponent);
    for (const [key, value] of Object.entries(inputs)) {
      fixture.componentRef.setInput(key, value);
    }
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  function answer(url: string, processes: BackgroundProcess[]): void {
    const at = Date.now();
    clock.set(at + 1_000); // une seconde après la réponse : aucune course à la milliseconde
    http.expectOne((r) => r.urlWithParams === url).flush({ now: new Date(at).toISOString(), processes });
    fixture.detectChanges();
  }

  beforeEach(() => {
    localStorage.removeItem(DISMISSED_KEY);
    clock.set(Date.now());
    confirmResult = true;
    dialogOpen.calls.reset();
    snackOpen.calls.reset();
    dialogOpen.and.callFake(() => ({ afterClosed: () => of(confirmResult) }));
  });

  afterEach(() => {
    fixture.destroy();
    http.verify();
    localStorage.removeItem(DISMISSED_KEY);
  });

  it('terminal : absent quand rien ne tourne', () => {
    const root = build({ hostId: 'h1', workspaceId: 'w1' });
    answer('/api/processes?hostId=h1', [proc('a', { state: 'DONE', endedAt: ago(2 * 3_600_000) })]);
    expect(root.querySelector('.bgp')).toBeNull();
    expect(root.hasAttribute('hidden')).toBeTrue();
  });

  it('terminal sans poste : aucun appel', () => {
    const root = build({ hostId: null });
    http.expectNone('/api/processes');
    expect(root.querySelector('.bgp')).toBeNull();
  });

  it('terminal : nom, état, barre, pourcentage, compte, fin estimée, étape ; sujet seulement s\'il diffère', () => {
    const root = build({ hostId: 'h1', workspaceId: 'w1' });
    answer('/api/processes?hostId=h1', [
      proc('a', { name: 'Audit AWS' }),
      proc('b', { workspaceId: 'w2', workspaceName: 'Migration', state: 'FAILED', exitCode: 2, endedAt: ago(60_000),
        message: 'lot 3 illisible' }),
    ]);
    const rows = root.querySelectorAll('.bgp__row');
    expect(rows.length).toBe(2);
    const first = rows[0] as HTMLElement;
    expect(first.dataset['tone']).toBe('running');
    expect(first.querySelector('.bgp__name')?.textContent).toContain('Audit AWS');
    expect(first.querySelector('.bgp__state')?.textContent).toContain('En cours');
    expect(first.querySelector('.bgp__pct')?.textContent).toContain('25 %');
    expect(first.querySelector('[role="progressbar"]')?.getAttribute('aria-valuenow')).toBe('25');
    expect(first.textContent).toContain('12/48 comptes');
    expect(first.textContent).toContain('fin dans ~36 min');
    expect(first.textContent).toContain('Collecte IAM');
    expect(first.textContent).not.toContain('sujet Audit');
    const second = rows[1] as HTMLElement;
    expect(second.textContent).toContain('Échec (code 2)');
    expect(second.textContent).toContain('lot 3 illisible');
    expect(second.textContent).toContain('sujet Migration');
    expect(root.querySelector('.bgp__count')?.textContent).toContain('1 en cours');
  });

  it('silencieux et sans total : barre indéterminée, « silencieux depuis »', () => {
    const root = build({ hostId: 'h1' });
    answer('/api/processes?hostId=h1', [proc('a', { done: null, total: null, lastSignalAt: ago(20 * 60_000) })]);
    const row = root.querySelector('.bgp__row') as HTMLElement;
    expect(row.dataset['tone']).toBe('silent');
    expect(row.textContent).toContain('Silencieux depuis 20 min');
    expect(row.querySelector('.bgp__bar--indeterminate')).not.toBeNull();
  });

  it('trois lignes puis « +N », et le clic déplie les dernières lignes', () => {
    const root = build({ hostId: 'h1' });
    answer('/api/processes?hostId=h1', ['a', 'b', 'c', 'd', 'e'].map((id) => proc(id)));
    expect(root.querySelectorAll('.bgp__row').length).toBe(3);
    const more = root.querySelector('.bgp__more') as HTMLButtonElement;
    expect(more.textContent).toContain('+ 2 autres');
    more.click();
    fixture.detectChanges();
    expect(root.querySelectorAll('.bgp__row').length).toBe(5);

    const line = root.querySelector('.bgp__line') as HTMLButtonElement;
    expect(line.getAttribute('aria-expanded')).toBe('false');
    line.click();
    fixture.detectChanges();
    expect(line.getAttribute('aria-expanded')).toBe('true');
    expect(root.querySelector('.bgp__tail pre')?.textContent).toContain('ok compte 12');
  });

  it('panneau : tous les postes, poste et sujet affichés, message d\'attente quand vide', () => {
    const root = build({ variant: 'panel', skin: 'light' });
    answer('/api/processes', []);
    expect(root.querySelector('.bgp__empty')).not.toBeNull();
    expect((root as HTMLElement).classList.contains('bg-processes--light')).toBeTrue();

    fixture.componentInstance.refresh();
    answer('/api/processes', [proc('a', { state: 'DONE', endedAt: ago(5 * 3_600_000) })]);
    const row = root.querySelector('.bgp__row') as HTMLElement;
    expect(row.textContent).toContain('EDENRED');
    expect(row.textContent).toContain('sujet Audit');
    expect(row.textContent).toContain('Terminé');
  });

  it('une réussite s\'efface seule après 2 min, sans nouvel appel ; un échec reste', () => {
    const root = build({ hostId: 'h1' });
    answer('/api/processes?hostId=h1', [
      proc('ok', { state: 'DONE', endedAt: ago(60_000) }), proc('ko', { state: 'FAILED', endedAt: ago(60_000) }),
    ]);
    expect(root.querySelectorAll('.bgp__row').length).toBe(2);
    clock.set(Date.now() + 2 * 60_000);
    fixture.detectChanges();
    const rows = root.querySelectorAll('.bgp__row');
    expect(rows.length).toBe(1);
    expect(rows[0].textContent).toContain('Travail ko');
  });

  it('la croix : sur les lignes finies seulement ; retire sans déplier, et c\'est retenu', () => {
    const list = [proc('run'), proc('ko', { state: 'FAILED', endedAt: ago(60_000) })];
    let root = build({ hostId: 'h1' });
    answer('/api/processes?hostId=h1', list);
    const buttons = root.querySelectorAll<HTMLButtonElement>('.bgp__dismiss');
    expect(buttons.length).toBe(1);
    expect(buttons[0].getAttribute('aria-label')).toBe('Retirer Travail ko du bandeau');
    buttons[0].click();
    fixture.detectChanges();
    expect(root.querySelectorAll('.bgp__row').length).toBe(1);
    expect(root.querySelector('.bgp__tail')).toBeNull();

    // Page rechargée : service neuf, même appareil.
    fixture.destroy();
    TestBed.resetTestingModule();
    root = build({ hostId: 'h1' });
    answer('/api/processes?hostId=h1', [list[1]]);
    expect(root.querySelector('.bgp')).toBeNull();

    // Relancé sous le même identifiant : un travail en cours n'est jamais masqué.
    fixture.componentInstance.refresh();
    answer('/api/processes?hostId=h1', [proc('ko')]);
    expect(root.querySelectorAll('.bgp__row').length).toBe(1);
  });

  it('panneau : un travail retiré du terminal y reste, sans croix', () => {
    localStorage.setItem(DISMISSED_KEY, '["ko"]');
    const root = build({ variant: 'panel' });
    answer('/api/processes', [proc('ko', { state: 'FAILED', endedAt: ago(5 * 3_600_000) })]);
    expect(root.querySelectorAll('.bgp__row').length).toBe(1);
    expect(root.querySelector('.bgp__dismiss')).toBeNull();
  });

  it('une gateway sans la route : rien ne casse', () => {
    const root = build({ hostId: 'h1' });
    http.expectOne('/api/processes?hostId=h1').flush('non', { status: 404, statusText: 'Not Found' });
    fixture.detectChanges();
    expect(root.querySelector('.bgp')).toBeNull();
  });

  // SF-308-05 — bouton « Tout arrêter »
  it('« Tout arrêter » : présent si une tâche tourne, absent sinon', () => {
    let root = build({ hostId: 'h1', workspaceId: 'w1' });
    answer('/api/processes?hostId=h1', [proc('a')]);
    expect(root.querySelector('.bgp__stop-all')).not.toBeNull();

    // Aucune tâche en cours (une réussite récente montrée) : pas de bouton.
    fixture.destroy();
    TestBed.resetTestingModule();
    root = build({ hostId: 'h1', workspaceId: 'w1' });
    answer('/api/processes?hostId=h1', [proc('a', { state: 'DONE', endedAt: ago(30_000) })]);
    expect(root.querySelector('.bgp__row')).not.toBeNull();
    expect(root.querySelector('.bgp__stop-all')).toBeNull();
  });

  it('« Tout arrêter » annulé : rien n\'est appelé', () => {
    confirmResult = false;
    const root = build({ hostId: 'h1', workspaceId: 'w1' });
    answer('/api/processes?hostId=h1', [proc('a')]);
    (root.querySelector('.bgp__stop-all') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(dialogOpen).toHaveBeenCalled();
    http.expectNone((r) => r.method === 'POST');
    expect(snackOpen).not.toHaveBeenCalled();
  });

  it('« Tout arrêter » confirmé : POST sur le sujet, snack-bar, puis relecture', () => {
    const root = build({ hostId: 'h1', workspaceId: 'w1' });
    answer('/api/processes?hostId=h1', [proc('a')]);
    (root.querySelector('.bgp__stop-all') as HTMLButtonElement).click();
    fixture.detectChanges();

    const post = http.expectOne((r) => r.method === 'POST'
      && r.urlWithParams === '/api/processes/stop-all?workspaceId=w1');
    post.flush({ ok: true, message: '2 commande(s) de fond arrêtée(s).' });
    fixture.detectChanges();

    expect(snackOpen).toHaveBeenCalledWith('2 commande(s) de fond arrêtée(s).', 'OK', { duration: 6000 });
    // La relecture déclenchée par refresh() repasse par la gateway.
    answer('/api/processes?hostId=h1', []);
  });
});
