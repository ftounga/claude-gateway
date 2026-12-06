import { DatePipe } from '@angular/common';
import { Component, computed, effect, inject, input, signal, untracked } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatPaginatorModule, PageEvent } from '@angular/material/paginator';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSnackBar } from '@angular/material/snack-bar';

import { ConfirmDialogComponent, ConfirmDialogData } from '../../chat/confirm-dialog/confirm-dialog.component';
import {
  GeneratedDocumentKind,
  GeneratedDocumentSpace,
  GeneratedDocumentVersion,
  HostGeneratedDocument,
} from '../../core/models/generated-documents.models';
import { ExportService } from '../../core/services/export.service';
import { GeneratedDocumentsService } from '../../core/services/generated-documents.service';

/** Cartes par page de la liste (même pas que l'onglet Pages). */
export const GENERATED_DOCUMENTS_PAGE_SIZE = 12;

/** Durée de vie de l'adresse locale d'un aperçu (ms) : le temps que le nouvel onglet la charge. */
const PREVIEW_URL_TTL_MS = 60_000;

const KIND_LABELS: Record<GeneratedDocumentKind, string> = { PDF: 'PDF', DOCX: 'Word', XLSX: 'Excel' };
const KIND_ICONS: Record<GeneratedDocumentKind, string> = {
  PDF: 'picture_as_pdf',
  DOCX: 'description',
  XLSX: 'table_chart',
};

/** Taille lisible : « 312 Ko », « 2,4 Mo ». */
export function documentSize(bytes: number): string {
  if (bytes < 1024 * 1024) {
    return `${Math.max(1, Math.round(bytes / 1024))} Ko`;
  }
  return `${(bytes / (1024 * 1024)).toFixed(1).replace('.', ',')} Mo`;
}

/**
 * **L'onglet Documents d'un lieu** (F-281 / SF-281-03) : l'onglet du poste (Forge) et du client (Vigie), au même
 * niveau que Pages et Présentations — décision PO du 2026-12-06, qui remplace le bouton *Documents* du terminal.
 * Les PDF, Word et Excel générés dans **tous** les sujets du lieu, une carte par document : type, titre, sujet,
 * origine (page d'un PDF, fichier déposé d'un Word/Excel), version, date ; *Aperçu* (PDF), *Télécharger*,
 * *Versions*, *Supprimer*. Versions, fichier et suppression passent par le sujet de la carte.
 */
@Component({
  selector: 'app-generated-documents-panel',
  imports: [DatePipe, MatButtonModule, MatIconModule, MatPaginatorModule, MatProgressSpinnerModule],
  template: `
    @if (documents(); as list) {
      @if (list.length === 0) {
        <p class="gen-docs__empty">
          Aucun document généré ici. Les PDF imprimés depuis une page et les fichiers Word ou Excel construits par
          l'agent du terminal apparaîtront dans cet onglet.
        </p>
      } @else {
        <div class="gen-docs__grid">
          @for (doc of visible(); track doc.id) {
            <article class="gen-docs__card" [attr.data-document]="doc.id">
              <div class="gen-docs__head">
                <div class="gen-docs__icon" aria-hidden="true" [attr.data-kind]="doc.kind">
                  <mat-icon>{{ icon(doc.kind) }}</mat-icon>
                </div>
                <div class="gen-docs__heading">
                  <h4 class="gen-docs__name">{{ doc.title }}</h4>
                  <p class="gen-docs__meta">
                    {{ kindLabel(doc.kind) }} · v{{ doc.currentVersion }} · {{ doc.updatedAt | date: 'dd/MM/yyyy HH:mm' }}
                    · {{ size(doc.sizeBytes) }}
                  </p>
                </div>
              </div>
              <p class="gen-docs__subject">
                <mat-icon aria-hidden="true">forum</mat-icon>
                <span>Sujet : {{ doc.workspaceName || 'sans nom' }}</span>
              </p>
              <p class="gen-docs__origin">
                @if (doc.sourcePageId) {
                  Version {{ doc.currentVersion }} de la page
                  <a class="gen-docs__page-link" [href]="'/pages/' + doc.sourcePageId" target="_blank"
                    rel="noopener">« {{ doc.title }} »</a>
                } @else {
                  Déposé dans le projet : <code>{{ doc.fileName }}</code>
                }
              </p>
              <div class="gen-docs__actions">
                @if (doc.kind === 'PDF') {
                  <button mat-button type="button" class="gen-docs__preview" (click)="preview(doc, doc.currentVersion)">
                    <mat-icon>visibility</mat-icon>Aperçu
                  </button>
                }
                <button mat-button type="button" class="gen-docs__download" (click)="download(doc, doc.currentVersion)">
                  <mat-icon>download</mat-icon>Télécharger
                </button>
                @if (doc.versionCount > 1) {
                  <button mat-button type="button" class="gen-docs__versions-toggle" (click)="toggleVersions(doc)"
                    [attr.aria-expanded]="openedId() === doc.id">
                    <mat-icon>history</mat-icon>{{ doc.versionCount }} versions
                  </button>
                }
                <button mat-icon-button type="button" class="gen-docs__delete"
                  [attr.aria-label]="'Supprimer ' + doc.title" (click)="remove(doc)">
                  <mat-icon>delete</mat-icon>
                </button>
              </div>
              @if (openedId() === doc.id) {
                <ul class="gen-docs__versions">
                  @if (versions(); as all) {
                    @for (v of all; track v.version) {
                      <li class="gen-docs__version">
                        <span>v{{ v.version }} · {{ v.createdAt | date: 'dd/MM/yyyy HH:mm' }} · {{ size(v.sizeBytes) }}</span>
                        <span>
                          @if (doc.kind === 'PDF') {
                            <button mat-icon-button type="button" [attr.aria-label]="'Aperçu v' + v.version"
                              (click)="preview(doc, v.version)"><mat-icon>visibility</mat-icon></button>
                          }
                          <button mat-icon-button type="button" class="gen-docs__version-download"
                            [attr.aria-label]="'Télécharger v' + v.version"
                            (click)="download(doc, v.version)"><mat-icon>download</mat-icon></button>
                        </span>
                      </li>
                    }
                  } @else {
                    <li class="gen-docs__version"><mat-spinner diameter="20"></mat-spinner></li>
                  }
                </ul>
              }
            </article>
          }
        </div>
        @if (list.length > pageSize) {
          <mat-paginator [length]="list.length" [pageSize]="pageSize" [pageIndex]="pageIndex()" [hidePageSize]="true"
            (page)="onPage($event)"></mat-paginator>
        }
      }
    } @else if (failed()) {
      <p class="gen-docs__error" role="alert">Les documents n'ont pas pu être lus.</p>
    } @else {
      <div class="gen-docs__loading"><mat-spinner diameter="28"></mat-spinner></div>
    }
  `,
  styles: `
    .gen-docs__grid {
      display: grid;
      grid-template-columns: repeat(auto-fill, minmax(280px, 1fr));
      gap: var(--cg-space-3);
    }

    .gen-docs__card {
      display: flex;
      flex-direction: column;
      gap: var(--cg-space-2);
      min-width: 0;
      padding: var(--cg-space-3);
      border-radius: 8px;
      background: var(--cg-surface);
      border: 1px solid var(--cg-divider);
      box-shadow: 0 1px 3px rgba(0, 0, 0, 0.08);
    }

    .gen-docs__head {
      display: flex;
      gap: var(--cg-space-3);
      align-items: flex-start;
    }

    .gen-docs__icon {
      display: grid;
      place-items: center;
      flex: none;
      width: 44px;
      height: 44px;
      border-radius: 8px;
      background: var(--cg-primary);
      color: #fff;
    }

    .gen-docs__heading {
      min-width: 0;
    }

    .gen-docs__name {
      margin: 0;
      font-size: 16px;
      overflow-wrap: anywhere;
    }

    .gen-docs__meta,
    .gen-docs__subject,
    .gen-docs__origin {
      margin: 0;
      font-size: 12px;
      color: var(--cg-text-secondary);
      overflow-wrap: anywhere;
    }

    .gen-docs__meta {
      margin-top: var(--cg-space-1);
    }

    .gen-docs__subject {
      display: flex;
      align-items: center;
      gap: var(--cg-space-1);
    }

    .gen-docs__subject mat-icon {
      flex: none;
      width: 16px;
      height: 16px;
      font-size: 16px;
    }

    .gen-docs__origin code {
      font-family: var(--cg-font-mono);
      font-size: 12px;
    }

    .gen-docs__actions {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      gap: var(--cg-space-1);
      margin-top: auto;
    }

    .gen-docs__delete {
      margin-left: auto;
    }

    .gen-docs__versions {
      margin: 0;
      padding: var(--cg-space-2) 0 0;
      list-style: none;
      border-top: 1px solid var(--cg-divider);
    }

    .gen-docs__version {
      display: flex;
      align-items: center;
      justify-content: space-between;
      font-size: 14px;
    }

    .gen-docs__empty {
      color: var(--cg-text-secondary);
    }

    .gen-docs__error {
      color: var(--cg-error);
    }

    .gen-docs__loading {
      display: flex;
      justify-content: center;
      padding: var(--cg-space-4);
    }
  `,
})
export class GeneratedDocumentsPanelComponent {
  private readonly service = inject(GeneratedDocumentsService);
  private readonly files = inject(ExportService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);

  readonly hostId = input.required<string>();
  readonly space = input.required<GeneratedDocumentSpace>();

  readonly pageSize = GENERATED_DOCUMENTS_PAGE_SIZE;
  readonly documents = signal<HostGeneratedDocument[] | null>(null);
  readonly failed = signal(false);
  readonly pageIndex = signal(0);
  readonly openedId = signal<string | null>(null);
  readonly versions = signal<GeneratedDocumentVersion[] | null>(null);
  readonly visible = computed(() => {
    const start = this.pageIndex() * this.pageSize;
    return (this.documents() ?? []).slice(start, start + this.pageSize);
  });

  constructor() {
    effect(() => {
      const hostId = this.hostId();
      const space = this.space();
      untracked(() => this.load(hostId, space));
    });
  }

  icon(kind: GeneratedDocumentKind): string {
    return KIND_ICONS[kind] ?? 'description';
  }

  kindLabel(kind: GeneratedDocumentKind): string {
    return KIND_LABELS[kind] ?? kind;
  }

  size(bytes: number): string {
    return documentSize(bytes);
  }

  onPage(event: PageEvent): void {
    this.pageIndex.set(event.pageIndex);
  }

  /** Aperçu d'un PDF : l'onglet est ouvert AVANT l'appel (sinon le bloqueur de fenêtres le refuse). */
  preview(doc: HostGeneratedDocument, version: number): void {
    const tab = window.open('', '_blank');
    this.service.file(doc.workspaceId, doc.id, version, false).subscribe({
      next: (response) => {
        if (!response.body || !tab) {
          tab?.close();
          this.fail('Fichier indisponible.');
          return;
        }
        const url = URL.createObjectURL(response.body);
        tab.location.href = url;
        setTimeout(() => URL.revokeObjectURL(url), PREVIEW_URL_TTL_MS);
      },
      error: () => {
        tab?.close();
        this.fail('Fichier indisponible.');
      },
    });
  }

  download(doc: HostGeneratedDocument, version: number): void {
    this.service.file(doc.workspaceId, doc.id, version, true).subscribe({
      next: (response) => this.files.triggerDownload(response, doc.fileName),
      error: () => this.fail('Fichier indisponible.'),
    });
  }

  toggleVersions(doc: HostGeneratedDocument): void {
    if (this.openedId() === doc.id) {
      this.openedId.set(null);
      return;
    }
    this.openedId.set(doc.id);
    this.versions.set(null);
    this.service.versions(doc.workspaceId, doc.id).subscribe({
      next: (all) => this.versions.set(all),
      error: () => {
        this.openedId.set(null);
        this.fail('Versions indisponibles.');
      },
    });
  }

  remove(doc: HostGeneratedDocument): void {
    this.dialog
      .open<ConfirmDialogComponent, ConfirmDialogData, boolean>(ConfirmDialogComponent, {
        data: {
          title: 'Supprimer le document ?',
          message: `« ${doc.title} » et ses versions seront supprimés de l'onglet Documents. Le fichier déposé dans le projet, lui, reste en place.`,
          confirmLabel: 'Supprimer',
        },
        width: '480px',
        maxWidth: '95vw',
      })
      .afterClosed()
      .subscribe((confirmed) => {
        if (confirmed !== true) {
          return;
        }
        this.service.remove(doc.workspaceId, doc.id).subscribe({
          next: () => {
            this.documents.update((list) => (list ?? []).filter((item) => item.id !== doc.id));
            this.snackBar.open('Document supprimé.', 'Fermer', { duration: 4000, panelClass: 'snack-info' });
          },
          error: () => this.fail('Suppression impossible.'),
        });
      });
  }

  private load(hostId: string, space: GeneratedDocumentSpace): void {
    this.documents.set(null);
    this.failed.set(false);
    this.pageIndex.set(0);
    this.openedId.set(null);
    this.service.listForHost(hostId, space).subscribe({
      next: (list) => this.documents.set(list),
      error: () => this.failed.set(true),
    });
  }

  private fail(message: string): void {
    this.snackBar.open(message, 'Fermer', { duration: 8000, panelClass: 'snack-error' });
  }
}
