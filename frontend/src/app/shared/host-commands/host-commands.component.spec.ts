import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideNoopAnimations } from '@angular/platform-browser/animations';
import { MatDialog } from '@angular/material/dialog';
import { of } from 'rxjs';

import { HostCommandsComponent } from './host-commands.component';
import { HostCommand } from '../../core/services/host-commands.service';

function command(partial: Partial<HostCommand>): HostCommand {
  return {
    id: 'c1', hostId: 'h1', projectId: 'p1', origin: 'MCP', clientLabel: 'Claude Code', command: 'Get-Date',
    shell: 'powershell', status: 'FAITE', notice: null, exitCode: 0, durationMs: 12, output: null,
    outputTruncated: false, errorCode: null, errorMessage: null, createdAt: '2026-12-04T10:00:00Z',
    expiresAt: null, startedAt: null, finishedAt: null, ...partial,
  };
}

describe('HostCommandsComponent (F-284 / SF-284-04)', () => {
  let fixture: ComponentFixture<HostCommandsComponent>;
  let http: HttpTestingController;
  let dialogResult = true;

  beforeEach(() => {
    dialogResult = true;
    TestBed.configureTestingModule({
      imports: [HostCommandsComponent],
      providers: [
        provideHttpClient(), provideHttpClientTesting(), provideNoopAnimations(),
        { provide: MatDialog, useValue: { open: () => ({ afterClosed: () => of(dialogResult) }) } },
      ],
    });
    fixture = TestBed.createComponent(HostCommandsComponent);
    fixture.componentRef.setInput('hostId', 'h1');
    http = TestBed.inject(HttpTestingController);
    fixture.detectChanges();
  });

  afterEach(() => fixture.destroy());

  function flushList(list: HostCommand[]): void {
    http.expectOne('/api/runner-hosts/h1/commands').flush(list);
    fixture.detectChanges();
  }

  it('n\'affiche rien tant que le poste n\'a reçu aucune commande', () => {
    flushList([]);
    expect(fixture.nativeElement.querySelector('.host-commands')).toBeNull();
  });

  it('montre les commandes à approuver en premier, avec leur compte', () => {
    flushList([command({ id: 'done' }), command({ id: 'wait', status: 'EN_ATTENTE_APPROBATION', exitCode: null })]);
    const items = fixture.nativeElement.querySelectorAll('.host-commands__item');
    expect(items[0].getAttribute('data-command')).toBe('wait');
    expect(fixture.nativeElement.querySelector('.host-commands__badge').textContent).toContain('1 à approuver');
    expect(items[0].querySelector('.host-commands__approve')).not.toBeNull();
    expect(items[1].querySelector('.host-commands__approve')).toBeNull();
  });

  it('approuve après confirmation, puis relit la liste', () => {
    flushList([command({ id: 'wait', status: 'EN_ATTENTE_APPROBATION' })]);
    fixture.nativeElement.querySelector('.host-commands__approve').click();
    const req = http.expectOne('/api/runner-hosts/h1/commands/wait/approve');
    expect(req.request.method).toBe('POST');
    req.flush(command({ id: 'wait', status: 'EN_ATTENTE' }));
    http.expectOne('/api/runner-hosts/h1/commands').flush([]);
  });

  it('n\'approuve rien si la confirmation est annulée', () => {
    dialogResult = false;
    flushList([command({ id: 'wait', status: 'EN_ATTENTE_APPROBATION' })]);
    fixture.nativeElement.querySelector('.host-commands__approve').click();
    http.expectNone('/api/runner-hosts/h1/commands/wait/approve');
  });

  it('refuse et annule par leurs routes', () => {
    flushList([
      command({ id: 'a', status: 'EN_ATTENTE_APPROBATION' }),
      command({ id: 'b', status: 'EN_ATTENTE', notice: 'Mettez à jour le runner de ce poste.' }),
    ]);
    expect(fixture.nativeElement.textContent).toContain('Mettez à jour le runner');
    fixture.nativeElement.querySelector('.host-commands__deny').click();
    http.expectOne('/api/runner-hosts/h1/commands/a/deny').flush(command({ id: 'a', status: 'REFUSEE' }));
    http.expectOne('/api/runner-hosts/h1/commands').flush([command({ id: 'b', status: 'EN_ATTENTE' })]);
    fixture.detectChanges();
    fixture.nativeElement.querySelector('.host-commands__cancel').click();
    http.expectOne('/api/runner-hosts/h1/commands/b/cancel').flush(command({ id: 'b', status: 'ANNULEE' }));
    http.expectOne('/api/runner-hosts/h1/commands').flush([]);
  });

  it('relit la liste sur « Actualiser »', () => {
    flushList([command({ id: 'done' })]);
    fixture.nativeElement.querySelector('.host-commands__refresh').click();
    http.expectOne('/api/runner-hosts/h1/commands').flush([]);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.host-commands')).toBeNull();
  });

  it('montre la sortie à la demande', () => {
    flushList([command({ id: 'done' })]);
    fixture.nativeElement.querySelector('.host-commands__output-toggle').click();
    http.expectOne('/api/runner-hosts/h1/commands/done').flush(command({ id: 'done', output: 'lundi 4 décembre' }));
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.host-commands__output').textContent).toContain('lundi 4 décembre');
  });
});
