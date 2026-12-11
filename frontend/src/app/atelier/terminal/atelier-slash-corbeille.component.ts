import { HttpErrorResponse } from '@angular/common/http';
import { Component, effect, inject, input, output, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { Router } from '@angular/router';

import { ArchivedSubject, SubjectArchiveService, frenchDay } from '../../core/services/subject-archive.service';

/**
 * **`/corbeille` — les sujets rangés** (F-292 / SF-292-04) : un panneau du fil, **aucun tour modèle**. La corbeille
 * du poste (sujets supprimés, restaurables 30 jours) avec [Restaurer] ; et, pour le sujet affiché, ses historiques
 * repris (sujets fusionnés dedans), en lecture. Supprimer et fusionner se demandent à l'agent, au terminal du poste —
 * avec confirmation.
 */
@Component({
  selector: 'app-atelier-slash-corbeille',
  imports: [MatButtonModule, MatIconModule],
  template: `
    @if (loading()) {
      <p class="corbeille__hint">Chargement…</p>
    } @else {
      @if (merged().length > 0) {
        <h4 class="corbeille__title">Historiques repris dans ce sujet</h4>
        <ul class="corbeille__list">
          @for (s of merged(); track s.id) {
            <li class="corbeille__item">
              <span class="corbeille__name">{{ s.name }}</span>
              <span class="corbeille__line">fusionné le {{ day(s.archivedAt) }} · sa conversation se retrouve par /rappel</span>
            </li>
          }
        </ul>
      }
      <h4 class="corbeille__title">Corbeille du poste</h4>
      @if (trash().length === 0) {
        <p class="corbeille__hint">
          La corbeille est vide. Pour supprimer un sujet, demandez-le à l'agent au terminal du poste : il partira ici,
          restaurable 30 jours. Son dossier sur le poste n'est jamais supprimé.
        </p>
      } @else {
        <ul class="corbeille__list">
          @for (s of trash(); track s.id) {
            <li class="corbeille__item">
              <span class="corbeille__name">{{ s.name }}</span>
              <span class="corbeille__line">dossier « {{ s.projectPath }} » · restaurable jusqu'au {{ day(s.restoreUntil) }}</span>
              <div class="corbeille__gestures">
                <button mat-stroked-button type="button" class="corbeille__secondary" [disabled]="busy()"
                        [attr.aria-label]="'Restaurer le sujet ' + s.name" (click)="restore(s)">
                  <mat-icon aria-hidden="true">restore_from_trash</mat-icon> Restaurer
                </button>
              </div>
            </li>
          }
        </ul>
      }
    }
    @if (notice()) {
      <p class="corbeille__notice" role="status">{{ notice() }}
        @if (restoredId(); as id) {
          <button mat-button type="button" class="corbeille__secondary" (click)="open(id)">Ouvrir</button>
        }
      </p>
    }
    @if (failure()) {
      <p class="corbeille__error" role="alert">{{ failure() }}</p>
    }
  `,
  styles: `
    :host { display: block; font-family: var(--cg-font-body); }
    .corbeille__title { margin: var(--cg-space-2) 0 0; font-size: 13px; font-weight: 600; }
    .corbeille__hint, .corbeille__line, .corbeille__error, .corbeille__notice { margin: var(--cg-space-1) 0 0; font-size: 13px; overflow-wrap: anywhere; }
    .corbeille__hint, .corbeille__line { opacity: 0.85; }
    .corbeille__list { list-style: none; margin: 0; padding: 0; }
    .corbeille__item { display: flex; flex-direction: column; padding: var(--cg-space-2) 0; border-bottom: 1px solid var(--cg-divider); }
    .corbeille__item:last-child { border-bottom: none; }
    .corbeille__name { font-weight: 600; overflow-wrap: anywhere; }
    .corbeille__error { color: var(--cg-orange-2); }
    .corbeille__gestures { display: flex; flex-wrap: wrap; gap: var(--cg-space-2); margin-top: var(--cg-space-1); }
    .corbeille__gestures button, .corbeille__notice button { min-height: 44px; }
    .corbeille__secondary { --mdc-text-button-label-text-color: inherit; color: inherit; }
  `,
})
export class AtelierSlashCorbeilleComponent {
  private readonly service = inject(SubjectArchiveService);
  private readonly router = inject(Router);

  /** Le poste dont on lit la corbeille. */
  readonly hostId = input<string | null>(null);
  /** Le sujet affiché, dont on montre les historiques repris. */
  readonly workspaceId = input<string | null>(null);
  /** Un sujet a été restauré : la liste des sujets se relit. */
  readonly changed = output<void>();

  readonly trash = signal<ArchivedSubject[]>([]);
  readonly merged = signal<ArchivedSubject[]>([]);
  readonly loading = signal(true);
  readonly busy = signal(false);
  readonly notice = signal<string | null>(null);
  readonly restoredId = signal<string | null>(null);
  readonly failure = signal<string | null>(null);

  constructor() {
    effect(() => this.load(this.hostId(), this.workspaceId()));
  }

  private load(hostId: string | null, workspaceId: string | null): void {
    this.loading.set(true);
    if (workspaceId) {
      this.service.merged(workspaceId).subscribe({
        next: (list) => this.merged.set(list),
        error: () => this.merged.set([]),
      });
    }
    if (!hostId) {
      this.trash.set([]);
      this.loading.set(false);
      return;
    }
    this.service.trash(hostId).subscribe({
      next: (list) => {
        this.trash.set(list);
        this.loading.set(false);
      },
      error: () => {
        this.trash.set([]);
        this.loading.set(false);
        this.failure.set('La corbeille n’a pas pu être lue. Réessayez dans un instant.');
      },
    });
  }

  day(iso: string | null): string {
    return frenchDay(iso);
  }

  restore(subject: ArchivedSubject): void {
    this.busy.set(true);
    this.failure.set(null);
    this.notice.set(null);
    this.restoredId.set(null);
    this.service.restore(subject.id).subscribe({
      next: () => {
        this.busy.set(false);
        this.notice.set(`« ${subject.name} » est restauré : il revient dans la liste des sujets.`);
        this.restoredId.set(subject.id);
        this.trash.set(this.trash().filter((s) => s.id !== subject.id));
        this.changed.emit();
      },
      error: (error: HttpErrorResponse) => {
        this.busy.set(false);
        this.failure.set(error?.error?.message ?? 'La restauration a échoué. Réessayez dans un instant.');
      },
    });
  }

  open(id: string): void {
    void this.router.navigate(['/atelier', id]);
  }
}
