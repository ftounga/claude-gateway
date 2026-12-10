import { ChangeDetectionStrategy, Component, EventEmitter, Input, Output } from '@angular/core';
import { MatIconModule } from '@angular/material/icon';
import { MatTooltipModule } from '@angular/material/tooltip';

/**
 * **Le bouton « changer de sujet »** de l'en-tête du terminal (F-294 / SF-294-02), juste après le fil d'Ariane.
 * Une icône (l'en-tête est au palier « icônes seules » sous 1680 px, F-200) et, quand des sujets du poste attendent
 * un geste, leur nombre écrit. Encre `currentColor` : lisible sur la barre navy du terminal comme sur la peau
 * Teams claire, sans couleur propre. Cible tactile de 40 px (48 px sous 820 px).
 */
@Component({
  selector: 'app-subject-switch-button',
  standalone: true,
  imports: [MatIconModule, MatTooltipModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <button type="button" class="ssb" aria-haspopup="dialog" [attr.aria-label]="ariaLabel()"
            [matTooltip]="tooltip()" (click)="opened.emit()">
      <mat-icon aria-hidden="true">unfold_more</mat-icon>
      @if (waiting > 0) {
        <span class="ssb__count">{{ waiting }}</span>
      }
    </button>
  `,
  styles: `
    :host { display: inline-flex; flex: none; }
    .ssb {
      display: inline-flex; align-items: center; justify-content: center; gap: 4px;
      min-width: 40px; height: 40px; padding: 0 8px; border: 1px solid transparent; border-radius: 8px;
      background: transparent; color: inherit; cursor: pointer; font: 600 12px/16px Inter, system-ui, sans-serif;
    }
    .ssb:hover { border-color: currentColor; }
    .ssb:focus-visible { outline: 2px solid var(--cg-accent, #E07B39); outline-offset: 2px; }
    .ssb mat-icon { font-size: 20px; width: 20px; height: 20px; }
    /* « À vous » (charte §12 : la pastille « En attente », libellé écrit dans le nom accessible et l'infobulle). */
    .ssb__count {
      min-width: 20px; padding: 0 4px; border-radius: 12px; line-height: 20px;
      background: #FFF8E1; color: var(--cg-text-primary, #0F172A); box-shadow: inset 0 0 0 1px #F9A825;
    }
    @media (max-width: 819px) { .ssb { min-width: 48px; height: 48px; } }
  `,
})
export class SubjectSwitchButtonComponent {
  /** Sujets du poste qui attendent une autorisation ou une réponse (hors sujet affiché). */
  @Input() waiting = 0;
  @Output() opened = new EventEmitter<void>();

  ariaLabel(): string {
    const base = 'Changer de sujet (Ctrl+K)';
    if (this.waiting <= 0) {
      return base;
    }
    return `${base} — ${this.waiting} ${this.waiting === 1 ? 'sujet attend' : 'sujets attendent'} votre réponse`;
  }

  tooltip(): string {
    return this.waiting > 0 ? `${this.ariaLabel()}` : 'Changer de sujet — Ctrl+K · Alt+1…3';
  }
}
