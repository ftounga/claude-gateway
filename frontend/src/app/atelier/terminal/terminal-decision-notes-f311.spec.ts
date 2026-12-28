import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { NoopAnimationsModule } from '@angular/platform-browser/animations';
import { provideRouter } from '@angular/router';

import { AtelierTerminalComponent } from './atelier-terminal.component';

/** F-311 / SF-311-04 — la ligne se pose sous la réponse qui clôt l'échange, et sous elle seule. */
describe('AtelierTerminalComponent — ce qui a été noté (F-311 / SF-311-04)', () => {
  let fixture: ComponentFixture<AtelierTerminalComponent>;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [AtelierTerminalComponent, NoopAnimationsModule],
      providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])],
    }).compileComponents();
    fixture = TestBed.createComponent(AtelierTerminalComponent);
  });

  it('pose la ligne sous la bonne réponse, sans geste à faire', () => {
    const component = fixture.componentInstance;
    component.projectName = 'pilotage';
    component.projectId = 'w-1';
    component.messages = [
      { id: 'm-1', role: 'ASSISTANT', content: 'Première.', actions: [] },
      { id: 'm-2', role: 'ASSISTANT', content: 'Seconde.', actions: [] },
    ];
    fixture.detectChanges();
    TestBed.inject(HttpTestingController).match('/api/workspaces/w-1/messages/decision-notes').forEach((req) =>
      req.flush([{
        id: 'n-1', messageId: 'm-1', subjectId: 's-1', subject: 'facturation', kind: 'DECISION',
        text: 'Le blocage est activé.', oldValue: null, doubtful: false, status: 'ECRITE', reason: null,
        staleDeliverables: [], saidAt: '2026-11-03T10:00:00Z',
      }]));
    fixture.detectChanges();

    const lines = (fixture.nativeElement as HTMLElement).querySelectorAll('app-terminal-decision-notes');
    expect(lines.length).toBe(1);
    expect(lines[0].textContent).toContain('Noté dans facturation : Le blocage est activé.');
    expect(lines[0].compareDocumentPosition(textNode('Seconde.')) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(lines[0].querySelector('button')).toBeNull();
  });

  function textNode(text: string): Node {
    const walker = document.createTreeWalker(fixture.nativeElement as HTMLElement, NodeFilter.SHOW_TEXT);
    while (walker.nextNode()) {
      if (walker.currentNode.textContent?.includes(text)) {
        return walker.currentNode;
      }
    }
    throw new Error(`« ${text} » introuvable`);
  }
});
