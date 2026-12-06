import { ComponentFixture, TestBed } from '@angular/core/testing';

import { TeamsCard, TeamsPreviewMessage } from '../../core/services/teams-uia.service';
import { TeamsCardComponent } from './teams-card.component';

const message = (id: string, author: string | null, mine = false): TeamsPreviewMessage => ({
  id, author, mine, timestamp: null, timestampIso: null, time: `02/12 10:3${id}`, text: `Message ${id}`, links: [],
  hasImage: false,
});

describe('TeamsCardComponent (F-285 / SF-285-02)', () => {
  let fixture: ComponentFixture<TeamsCardComponent>;

  beforeEach(() => {
    TestBed.configureTestingModule({ imports: [TeamsCardComponent] });
    fixture = TestBed.createComponent(TeamsCardComponent);
  });

  function root(): HTMLElement {
    return fixture.nativeElement as HTMLElement;
  }

  it('montre les 3 derniers messages puis déplie « Voir les N messages »', () => {
    const card: TeamsCard = {
      id: 'c1', title: 'Naïma Kherbouche', origin: 'SUJET', newCount: 5, block: 'x',
      messages: [message('1', 'Naïma Kherbouche'), message('2', null, true), message('3', 'Naïma Kherbouche'),
        message('4', 'Naïma Kherbouche'), message('5', null, true)],
    };
    fixture.componentRef.setInput('card', card);
    fixture.detectChanges();
    expect(root().querySelectorAll('.tb__row').length).toBe(3);
    expect(root().textContent).toContain('Envoyé depuis Teams · 5 messages');
    const more = root().querySelector('.tb__more') as HTMLButtonElement;
    expect(more.textContent).toContain('Voir les 5 messages');
    more.click();
    fixture.detectChanges();
    expect(root().querySelectorAll('.tb__row').length).toBe(5);
    expect(root().querySelector('.tb__more')).toBeNull();
  });

  it('dit la lecture faite par l\'agent', () => {
    fixture.componentRef.setInput('card', {
      id: null, title: 'Projet Alpha', origin: 'AGENT', newCount: 1, block: 'x', messages: [message('1', 'Paul')],
    } as TeamsCard);
    fixture.detectChanges();
    expect(root().textContent).toContain('Lu par l\'agent dans Teams · 1 message');
    expect(root().querySelector('figure')?.getAttribute('aria-label')).toContain('Projet Alpha');
  });
});
