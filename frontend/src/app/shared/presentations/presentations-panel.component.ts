import { DatePipe } from '@angular/common';
import { Component, effect, inject, input, signal, untracked } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatMenuModule } from '@angular/material/menu';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSnackBar } from '@angular/material/snack-bar';

import { ConfirmDialogComponent, ConfirmDialogData } from '../../chat/confirm-dialog/confirm-dialog.component';
import { Presentation, PresentationSpace } from '../../core/models/presentation.models';
import { ExportService } from '../../core/services/export.service';
import { PresentationService } from '../../core/services/presentation.service';
import { DeckViewerComponent } from './deck-viewer.component';

/**
 * **Les présentations d'un lieu** (F-129 / SF-129-02) : l'onglet Présentations du poste (Forge) et du
 * client (Vigie). Une carte par présentation — titre, description, taille, date — et les gestes
 * *Télécharger* (le vrai .pptx) et *Supprimer*. La visionneuse (aperçu par slides) vient en SF-129-03 ; le numéro
 * de version et la dernière version par défaut, en F-280.
 */
@Component({
  selector: 'app-presentations-panel',
  imports: [DatePipe, MatButtonModule, MatIconModule, MatMenuModule, MatProgressSpinnerModule,
    DeckViewerComponent],
  template: `
    @if (presentations(); as list) {
      @if (list.length === 0) {
        <p class="decks__empty">
          Aucune présentation ici. Demandez-en une à l'agent du terminal : « fais-en une présentation PowerPoint ».
        </p>
      } @else {
        <div class="decks__grid">
          @for (deck of list; track deck.id) {
            <article class="decks__card" [attr.data-deck]="deck.id">
              <button type="button" class="decks__open" (click)="open(deck)"
                [attr.aria-label]="'Ouvrir l\\'aperçu de ' + deck.title">
                <div class="decks__icon" aria-hidden="true"><mat-icon>slideshow</mat-icon></div>
                <div class="decks__body">
                  <h4 class="decks__title">{{ deck.title }}</h4>
                  @if (deck.description) {
                    <p class="decks__desc">{{ deck.description }}</p>
                  }
                  <p class="decks__meta">
                    Version {{ deck.currentVersion }} · modifiée le {{ deck.updatedAt | date: 'dd/MM/yyyy HH:mm' }}
                    · {{ sizeLabel(deck.pptxBytes) }}
                    @if (deck.slideCount) { · {{ deck.slideCount }} slides }
                    @else { · aperçu à venir }
                  </p>
                </div>
              </button>
              <button mat-icon-button type="button" class="decks__menu" [matMenuTriggerFor]="menu"
                [attr.aria-label]="'Actions sur la présentation ' + deck.title">
                <mat-icon>more_vert</mat-icon>
              </button>
              <mat-menu #menu="matMenu">
                <button mat-menu-item type="button" class="decks__view" (click)="open(deck)">
                  <mat-icon>visibility</mat-icon>Ouvrir l'aperçu
                </button>
                <button mat-menu-item type="button" class="decks__download" (click)="download(deck)">
                  <mat-icon>download</mat-icon>Télécharger le .pptx
                </button>
                <button mat-menu-item type="button" class="decks__delete" (click)="remove(deck)">
                  <mat-icon>delete</mat-icon>Supprimer
                </button>
              </mat-menu>
            </article>
          }
        </div>
      }
    } @else if (failed()) {
      <p class="decks__error" role="alert">Les présentations n'ont pas pu être lues.</p>
    } @else {
      <div class="decks__loading"><mat-spinner diameter="28"></mat-spinner></div>
    }

    @if (opened(); as deck) {
      <app-deck-viewer [presentationId]="deck.id" [title]="deck.title" [slideCount]="deck.slideCount"
        [version]="deck.currentVersion" (close)="closeViewer()"></app-deck-viewer>
    }
  `,
  styles: `
    .decks__grid {
      display: grid;
      grid-template-columns: repeat(auto-fill, minmax(280px, 1fr));
      gap: var(--cg-space-3);
    }

    .decks__card {
      position: relative;
      border-radius: 8px;
      background: var(--cg-surface);
      border: 1px solid var(--cg-divider);
      box-shadow: 0 1px 3px rgba(0, 0, 0, 0.08);
    }

    .decks__open {
      display: flex;
      align-items: flex-start;
      gap: var(--cg-space-3);
      width: 100%;
      padding: var(--cg-space-3) var(--cg-space-6) var(--cg-space-3) var(--cg-space-3);
      border: 0;
      border-radius: 8px;
      background: none;
      text-align: left;
      cursor: pointer;
      font: inherit;
      color: inherit;
    }

    .decks__open:hover { background: var(--cg-surface-2); }

    .decks__icon {
      display: grid;
      place-items: center;
      flex: none;
      width: 44px;
      height: 44px;
      border-radius: 8px;
      background: var(--cg-primary);
      color: #fff;
    }

    .decks__body {
      min-width: 0;
    }

    .decks__title {
      margin: 0;
      font-size: 16px;
      overflow-wrap: anywhere;
    }

    .decks__desc,
    .decks__meta {
      margin: var(--cg-space-1) 0 0;
      font-size: 12px;
      color: var(--cg-text-secondary);
    }

    .decks__menu {
      position: absolute;
      right: var(--cg-space-1);
      top: var(--cg-space-1);
    }

    .decks__empty,
    .decks__error {
      color: var(--cg-text-secondary);
    }

    .decks__error {
      color: var(--cg-error);
    }
  `,
})
export class PresentationsPanelComponent {
  private readonly service = inject(PresentationService);
  private readonly files = inject(ExportService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);

  readonly hostId = input.required<string>();
  readonly space = input.required<PresentationSpace>();

  readonly presentations = signal<Presentation[] | null>(null);
  readonly failed = signal(false);
  /** La présentation ouverte dans la visionneuse (overlay), ou `null`. */
  readonly opened = signal<Presentation | null>(null);

  constructor() {
    effect(() => {
      const hostId = this.hostId();
      const space = this.space();
      untracked(() => this.load(hostId, space));
    });
  }

  /** Une taille lisible : « 1,2 Mo », « 340 Ko ». */
  sizeLabel(bytes: number): string {
    if (bytes >= 1024 * 1024) {
      return `${(bytes / (1024 * 1024)).toFixed(1).replace('.', ',')} Mo`;
    }
    return `${Math.max(1, Math.round(bytes / 1024))} Ko`;
  }

  /**
   * Ouvre la visionneuse (overlay plein écran) sur la **dernière** version de cette présentation : la liste a pu
   * être lue avant une republication (F-280), la présentation est donc relue d'abord — la carte est mise à jour au
   * passage. Si la relecture échoue, la visionneuse s'ouvre sur ce que la carte savait.
   */
  open(deck: Presentation): void {
    this.service.get(deck.id).subscribe({
      next: (fresh) => {
        this.presentations.update((list) => (list ?? []).map((item) => (item.id === fresh.id ? fresh : item)));
        this.opened.set(fresh);
      },
      error: () => this.opened.set(deck),
    });
  }

  /** Ferme la visionneuse. */
  closeViewer(): void {
    this.opened.set(null);
  }

  download(deck: Presentation): void {
    this.service.download(deck.id, deck.currentVersion).subscribe({
      next: (response) => this.files.triggerDownload(response, `presentation-v${deck.currentVersion}.pptx`),
      error: () => this.fail("La présentation n'a pas pu être téléchargée."),
    });
  }

  remove(deck: Presentation): void {
    this.dialog
      .open<ConfirmDialogComponent, ConfirmDialogData, boolean>(ConfirmDialogComponent, {
        data: {
          title: 'Supprimer la présentation ?',
          message: `« ${deck.title} » et son fichier seront supprimés définitivement.`,
          confirmLabel: 'Supprimer',
        },
        width: '480px', maxWidth: '95vw',
      })
      .afterClosed()
      .subscribe((confirmed) => {
        if (confirmed !== true) {
          return;
        }
        this.service.delete(deck.id).subscribe({
          next: () => {
            this.presentations.update((list) => (list ?? []).filter((item) => item.id !== deck.id));
            this.snackBar.open('Présentation supprimée.', 'Fermer', { duration: 4000, panelClass: 'snack-info' });
          },
          error: () => this.fail("La présentation n'a pas pu être supprimée. Rien n'a été effacé."),
        });
      });
  }

  private load(hostId: string, space: PresentationSpace): void {
    this.presentations.set(null);
    this.failed.set(false);
    this.service.list(hostId, space).subscribe({
      next: (list) => this.presentations.set(list),
      error: () => this.failed.set(true),
    });
  }

  private fail(message: string): void {
    this.snackBar.open(message, 'Fermer', { duration: 8000, panelClass: 'snack-error' });
  }
}
