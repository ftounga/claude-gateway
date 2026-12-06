import { Component, computed, input } from '@angular/core';
import { MatIconModule } from '@angular/material/icon';

import { TeamsCard } from '../../core/services/teams-uia.service';
import { TeamsBubblesComponent } from './teams-bubbles.component';
import { initialsOf } from './teams-view';

/**
 * **La carte Teams du fil** (F-285 / SF-285-02, D4 + D6) : ce qu'un message a envoyé de Teams — ou ce que l'agent a
 * lu —, en lecture seule. Les 3 derniers messages, « Voir les N messages » pour déplier. Pur rendu : l'agent a reçu
 * le texte du bloc, inchangé.
 */
@Component({
  selector: 'app-teams-card',
  imports: [MatIconModule, TeamsBubblesComponent],
  template: `
    @if (card(); as c) {
      <figure class="tc" [attr.aria-label]="label()">
        <figcaption class="tc__head">
          <span class="tc__avatar" aria-hidden="true">{{ initials() }}</span>
          <span class="tc__titles">
            <span class="tc__title" [title]="c.title">{{ c.title }}</span>
            <span class="tc__sub">
              <mat-icon class="tc__sub-icon" aria-hidden="true">forum</mat-icon>
              {{ origin() }} · {{ c.messages.length }} {{ c.messages.length > 1 ? 'messages' : 'message' }}
            </span>
          </span>
        </figcaption>
        <app-teams-bubbles [messages]="c.messages" [title]="c.title" [limit]="limit()"></app-teams-bubbles>
        @if (c.imageNotice) {
          <p class="tc__notice">{{ c.imageNotice }}</p>
        }
      </figure>
    }
  `,
  styleUrl: './teams-card.component.scss',
})
export class TeamsCardComponent {
  readonly card = input<TeamsCard | null>(null);
  /** Messages montrés avant de déplier. */
  readonly limit = input<number | null>(3);

  readonly initials = computed(() => initialsOf(this.card()?.title));

  readonly origin = computed(() => {
    switch (this.card()?.origin) {
      case 'AGENT':
        return 'Lu par l\'agent dans Teams';
      case 'RACCOURCI':
        return 'Envoyé par le raccourci';
      default:
        return 'Envoyé depuis Teams';
    }
  });

  readonly label = computed(() => `Conversation Teams « ${this.card()?.title ?? ''} » — ${this.origin()}`);
}
