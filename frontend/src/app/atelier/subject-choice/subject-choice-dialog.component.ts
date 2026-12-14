import { Component, computed, inject, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatCheckboxModule } from '@angular/material/checkbox';
import { MAT_DIALOG_DATA, MatDialogModule, MatDialogRef } from '@angular/material/dialog';

import {
  SubjectChoiceDialogData,
  estimatedTotal,
  euros,
  initialChoice,
  passCount,
} from './subject-choice';

/**
 * **Les sujets à suivre** (F-301 / SF-301-03) : ouvert au clic d'une routine qui déclare `sujets:`. Rend la liste des
 * sujets cochés (sujet de lancement compris), ou `null` si le PO annule. Le dialogue n'envoie rien lui-même.
 */
@Component({
  selector: 'app-subject-choice-dialog',
  imports: [MatDialogModule, MatButtonModule, MatCheckboxModule],
  template: `
    <h2 mat-dialog-title>Sujets à suivre</h2>
    <mat-dialog-content>
      <p class="subject-choice__lead">
        « {{ data.view.trigger }} » lance un passage par sujet coché, puis une agrégation.
      </p>
      <div class="subject-choice__shortcuts">
        <button mat-stroked-button type="button" class="subject-choice__all" (click)="all()">Tous</button>
        <button mat-stroked-button type="button" class="subject-choice__last" [disabled]="!data.last"
          (click)="likeLastTime()">Comme la dernière fois</button>
      </div>
      <ul class="subject-choice__list">
        @for (subject of data.view.subjects; track subject.name) {
          <li class="subject-choice__item">
            <mat-checkbox
              [checked]="subject.launch || chosen().has(subject.name)"
              [disabled]="subject.launch"
              (change)="toggle(subject.name, $event.checked)"
            >
              {{ subject.name }}
              @if (subject.launch) {
                <span class="subject-choice__note">suivi par l'agrégation</span>
              }
            </mat-checkbox>
            @if (!subject.launch && subject.estimatedEur !== null) {
              <span class="subject-choice__cost">≈ {{ eur(subject.estimatedEur) }}</span>
            }
          </li>
        }
      </ul>
      @if (total() !== null) {
        <p class="subject-choice__total" role="status">
          Coût estimé : <strong>≈ {{ eur(total()!) }}</strong>
          ({{ passes() }} passage{{ passes() > 1 ? 's' : '' }} + agrégation, d'après les derniers suivis)
        </p>
      }
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button type="button" (click)="cancel()">Annuler</button>
      <button mat-flat-button color="primary" type="button" class="subject-choice__launch"
        [disabled]="passes() === 0" (click)="launch()">
        Lancer le suivi ({{ passes() }} sujet{{ passes() > 1 ? 's' : '' }})
      </button>
    </mat-dialog-actions>
  `,
  styles: `
    .subject-choice__lead {
      margin: 0 0 12px;
      color: var(--cg-text-secondary);
    }
    .subject-choice__shortcuts {
      display: flex;
      gap: 8px;
      margin-bottom: 8px;
    }
    .subject-choice__list {
      list-style: none;
      margin: 0;
      padding: 0;
      min-width: 320px;
    }
    .subject-choice__item {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 16px;
    }
    .subject-choice__note {
      margin-left: 8px;
      font-size: 12px;
      color: var(--cg-text-secondary);
    }
    .subject-choice__cost {
      font-family: 'JetBrains Mono', monospace;
      font-size: 12px;
      color: var(--cg-text-secondary);
    }
    .subject-choice__total {
      margin: 12px 0 0;
    }
  `,
})
export class SubjectChoiceDialogComponent {
  private readonly dialogRef = inject(MatDialogRef<SubjectChoiceDialogComponent, string[] | null>);
  readonly data = inject<SubjectChoiceDialogData>(MAT_DIALOG_DATA);

  readonly chosen = signal<Set<string>>(initialChoice(this.data.view, this.data.last));
  readonly total = computed(() => estimatedTotal(this.data.view, this.chosen()));
  readonly passes = computed(() => passCount(this.data.view, this.chosen()));

  eur(amount: number): string {
    return euros(amount);
  }

  toggle(name: string, checked: boolean): void {
    const next = new Set(this.chosen());
    if (checked) {
      next.add(name);
    } else {
      next.delete(name);
    }
    this.chosen.set(next);
  }

  all(): void {
    this.chosen.set(new Set(this.data.view.subjects.map((s) => s.name)));
  }

  likeLastTime(): void {
    this.chosen.set(initialChoice(this.data.view, this.data.last));
  }

  cancel(): void {
    this.dialogRef.close(null);
  }

  launch(): void {
    this.dialogRef.close(this.data.view.subjects
      .filter((s) => s.launch || this.chosen().has(s.name))
      .map((s) => s.name));
  }
}
