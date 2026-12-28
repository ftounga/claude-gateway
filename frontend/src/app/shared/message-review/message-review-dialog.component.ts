import { Component, inject } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';

import { ReviewFinding, ReviewNature } from '../../core/models/message-reviews.models';

export interface MessageReviewDialogData {
  findings: ReviewFinding[];
  /** « Copier quand même »… ou `null` quand le geste est déjà fait : le dialogue informe seulement. */
  proceedLabel: string | null;
}

const TITLES: Record<ReviewNature, string> = {
  CONTREDIT: 'Une preuve dit autre chose',
  NON_SOUTENU: 'La mesure ne permet pas de l’affirmer',
  RESERVE_ABSENTE: 'Une réserve manque dans le message',
};

/**
 * **L'avertissement du relecteur** (F-313 / SF-313-02) : ce que dit le message, ce que dit la preuve. L'utilisateur
 * garde toujours la main. Se ferme avec `true` pour continuer.
 */
@Component({
  selector: 'app-message-review-dialog',
  imports: [MatButtonModule, MatDialogModule, MatIconModule],
  template: `
    <h2 mat-dialog-title>À vérifier avant d’envoyer</h2>
    <mat-dialog-content>
      @for (finding of data.findings; track $index) {
        <section class="review">
          <h3 class="review__title"><mat-icon aria-hidden="true">warning</mat-icon>{{ titleOf(finding) }}</h3>
          @if (finding.explication) {
            <p class="review__why">{{ finding.explication }}</p>
          }
          <dl class="review__quotes">
            <dt>Le message</dt>
            <dd>{{ finding.passage }}</dd>
            <dt>La preuve</dt>
            <dd>{{ finding.preuve }}</dd>
          </dl>
        </section>
      }
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      @if (data.proceedLabel; as label) {
        <button mat-button type="button" class="review__proceed" [mat-dialog-close]="true">{{ label }}</button>
        <button mat-flat-button color="primary" type="button" class="review__back" [mat-dialog-close]="false"
          cdkFocusInitial>Revenir au message</button>
      } @else {
        <button mat-flat-button color="primary" type="button" class="review__back" [mat-dialog-close]="false">Fermer</button>
      }
    </mat-dialog-actions>
  `,
  styles: `
    .review + .review { margin-top: var(--cg-space-4); padding-top: var(--cg-space-4); border-top: 1px solid var(--cg-divider); }
    .review__title { display: flex; align-items: center; gap: var(--cg-space-2); margin: 0; font-size: 14px; font-weight: 600; color: var(--cg-gold-ink); }
    .review__why { margin: var(--cg-space-1) 0 var(--cg-space-2); }
    .review__quotes { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: var(--cg-space-1) var(--cg-space-3); margin: 0; font-size: 13px; }
    .review__quotes dt { color: var(--cg-text-secondary); }
    .review__quotes dd { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; }
  `,
})
export class MessageReviewDialogComponent {
  readonly data = inject<MessageReviewDialogData>(MAT_DIALOG_DATA);

  titleOf(finding: ReviewFinding): string {
    return TITLES[finding.nature] ?? 'À vérifier';
  }
}
