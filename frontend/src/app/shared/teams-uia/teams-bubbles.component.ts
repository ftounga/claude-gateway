import { Component, computed, input, signal } from '@angular/core';
import { MatIconModule } from '@angular/material/icon';

import { TeamsPreviewMessage } from '../../core/services/teams-uia.service';
import { authorOf, avatarTone, extraLinks, initialsOf, lastMessages, linkLabel } from './teams-view';

/**
 * **Les bulles d'une conversation Teams** (F-285 / SF-285-02), façon Teams : les autres à gauche avec leur avatar à
 * initiales, les miennes à droite ; auteur et heure discrets ; texte exact ; liens web ; mention d'image.
 *
 * <p>Contenu tiers : tout passe par l'interpolation (jamais `innerHTML`) ; seuls les liens `http(s)` sont des
 * ancres. `limit` montre les derniers messages et propose « Voir les N messages ».</p>
 */
@Component({
  selector: 'app-teams-bubbles',
  imports: [MatIconModule],
  template: `
    @if (hiddenCount() > 0) {
      <button type="button" class="tb__more" (click)="expanded.set(true)">
        <mat-icon aria-hidden="true">unfold_more</mat-icon>
        Voir les {{ messages().length }} messages
      </button>
    }
    <ol class="tb" [attr.aria-label]="'Messages de la conversation ' + (title() || 'Teams')">
      @for (m of shown(); track m.id + '-' + $index; let i = $index) {
        @if (startsGroup(i)) {
          <li class="tb__group">{{ m.conversation }}</li>
        }
        <li class="tb__row" [class.tb__row--mine]="m.mine" [class.tb__row--follow]="follows(i)">
          @if (!m.mine) {
            @if (follows(i)) {
              <span class="tb__avatar tb__avatar--spacer" aria-hidden="true"></span>
            } @else {
              <span class="tb__avatar" [attr.data-tone]="tone(m)" aria-hidden="true">{{ initials(m) }}</span>
            }
          }
          <div class="tb__bubble">
            @if (!follows(i)) {
              <div class="tb__meta">
                <span class="tb__author">{{ author(m) }}</span>
                @if (m.time) {
                  <time class="tb__time" [attr.datetime]="m.timestampIso" [attr.title]="m.timestamp">{{ m.time }}</time>
                }
              </div>
            }
            @if (m.text) {
              <p class="tb__text">{{ m.text }}</p>
            }
            @if (links(m).length > 0) {
              <ul class="tb__links" aria-label="Liens du message">
                @for (link of links(m); track link) {
                  <li>
                    <a class="tb__link" [href]="link" target="_blank" rel="noopener noreferrer" [title]="link">
                      <mat-icon aria-hidden="true">link</mat-icon>{{ label(link) }}
                    </a>
                  </li>
                }
              </ul>
            }
            @if (m.hasImage) {
              <span class="tb__image"><mat-icon aria-hidden="true">image</mat-icon>Image dans le message</span>
            }
          </div>
        </li>
      }
    </ol>
  `,
  styleUrl: './teams-bubbles.component.scss',
})
export class TeamsBubblesComponent {
  readonly messages = input<TeamsPreviewMessage[]>([]);
  readonly title = input<string | null>(null);
  /** Nombre de derniers messages montrés tant que l'utilisateur n'a pas déplié ; `null` = tous. */
  readonly limit = input<number | null>(null);

  readonly expanded = signal(false);

  readonly shown = computed(() => {
    const limit = this.limit();
    return limit === null || this.expanded() ? this.messages() : lastMessages(this.messages(), limit);
  });

  readonly hiddenCount = computed(() => this.messages().length - this.shown().length);

  author(m: TeamsPreviewMessage): string {
    return authorOf(m);
  }

  initials(m: TeamsPreviewMessage): string {
    return initialsOf(authorOf(m));
  }

  tone(m: TeamsPreviewMessage): number {
    return avatarTone(authorOf(m));
  }

  links(m: TeamsPreviewMessage): string[] {
    return extraLinks(m);
  }

  label(link: string): string {
    return linkLabel(link);
  }

  /** F-299 — un intertitre quand la conversation change (relevé des conversations non lues). */
  startsGroup(i: number): boolean {
    const list = this.shown();
    const c = list[i]?.conversation;
    return !!c && (i === 0 || list[i - 1].conversation !== c);
  }

  /** Même auteur que la bulle précédente, à la même heure : on regroupe (pas d'avatar ni d'en-tête répétés). */
  follows(i: number): boolean {
    if (i === 0 || this.startsGroup(i)) {
      return false;
    }
    const list = this.shown();
    const prev = list[i - 1];
    const cur = list[i];
    return prev.mine === cur.mine && authorOf(prev) === authorOf(cur) && prev.time === cur.time;
  }
}
