import { DatePipe } from '@angular/common';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatPaginatorModule, PageEvent } from '@angular/material/paginator';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSnackBar } from '@angular/material/snack-bar';
import { ActivatedRoute } from '@angular/router';

import { ConfirmDialogComponent, ConfirmDialogData } from '../../chat/confirm-dialog/confirm-dialog.component';
import {
  GeneratedDocument,
  GeneratedDocumentKind,
  GeneratedDocumentVersion,
} from '../../core/models/generated-documents.models';
import { AtelierService } from '../../core/services/atelier.service';
import { ExportService } from '../../core/services/export.service';
import { GeneratedDocumentsService } from '../../core/services/generated-documents.service';

/** Cartes par page de la liste. */
export const SUBJECT_DOCUMENTS_PAGE_SIZE = 12;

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
 * **L'espace Documents d'un sujet** (F-281 / SF-281-02) : `/atelier/:id/documents`, ouvert dans un nouvel onglet
 * depuis le terminal (bouton *Documents*), comme la galerie Vidéos — le tour vit dans le flux du terminal. Une carte
 * par document : type, titre, origine (page d'un PDF, fichier déposé d'un Word/Excel), version, date ; *Aperçu*
 * (PDF), *Télécharger*, *Versions*, *Supprimer*.
 */
@Component({
  selector: 'app-subject-documents-page',
  imports: [DatePipe, MatButtonModule, MatIconModule, MatPaginatorModule, MatProgressSpinnerModule],
  template: `
    <section class="documents-page">
      <header class="documents-page__bar">
        <h1 class="documents-page__title">Documents</h1>
        @if (subjectName(); as name) {
          <span class="documents-page__subject">{{ name }}</span>
        }
      </header>
      @if (documents(); as list) {
        @if (list.length === 0) {
          <p class="documents-page__empty">
            Aucun document généré dans ce sujet. Les PDF imprimés et les fichiers Word ou Excel construits par l'agent
            apparaîtront ici.
          </p>
        } @else {
          <div class="documents-page__grid">
            @for (doc of visible(); track doc.id) {
              <article class="documents-page__card" [attr.data-document]="doc.id">
                <div class="documents-page__head">
                  <mat-icon class="documents-page__icon" [attr.data-kind]="doc.kind">{{ icon(doc.kind) }}</mat-icon>
                  <div class="documents-page__heading">
                    <h2 class="documents-page__name">{{ doc.title }}</h2>
                    <p class="documents-page__meta">
                      {{ kindLabel(doc.kind) }} · v{{ doc.currentVersion }} · {{ doc.updatedAt | date: 'dd/MM/yyyy HH:mm' }}
                      · {{ size(doc.sizeBytes) }}
                    </p>
                  </div>
                </div>
                <p class="documents-page__origin">
                  @if (doc.sourcePageId) {
                    Version {{ doc.currentVersion }} de la page
                    <a class="documents-page__page-link" [href]="'/pages/' + doc.sourcePageId" target="_blank"
                      rel="noopener">« {{ doc.title }} »</a>
                  } @else {
                    Déposé dans le projet : <code>{{ doc.fileName }}</code>
                  }
                </p>
                <div class="documents-page__actions">
                  @if (doc.kind === 'PDF') {
                    <button mat-button type="button" class="documents-page__preview"
                      (click)="preview(doc, doc.currentVersion)">
                      <mat-icon>visibility</mat-icon>Aperçu
                    </button>
                  }
                  <button mat-button type="button" class="documents-page__download"
                    (click)="download(doc, doc.currentVersion)">
                    <mat-icon>download</mat-icon>Télécharger
                  </button>
                  @if (doc.versionCount > 1) {
                    <button mat-button type="button" class="documents-page__versions-toggle" (click)="toggleVersions(doc)"
                      [attr.aria-expanded]="openedId() === doc.id">
                      <mat-icon>history</mat-icon>{{ doc.versionCount }} versions
                    </button>
                  }
                  <button mat-icon-button type="button" class="documents-page__delete"
                    [attr.aria-label]="'Supprimer ' + doc.title" (click)="remove(doc)">
                    <mat-icon>delete</mat-icon>
                  </button>
                </div>
                @if (openedId() === doc.id) {
                  <ul class="documents-page__versions">
                    @if (versions(); as all) {
                      @for (v of all; track v.version) {
                        <li class="documents-page__version">
                          <span>v{{ v.version }} · {{ v.createdAt | date: 'dd/MM/yyyy HH:mm' }} · {{ size(v.sizeBytes) }}</span>
                          <span>
                            @if (doc.kind === 'PDF') {
                              <button mat-icon-button type="button" [attr.aria-label]="'Aperçu v' + v.version"
                                (click)="preview(doc, v.version)"><mat-icon>visibility</mat-icon></button>
                            }
                            <button mat-icon-button type="button" class="documents-page__version-download"
                              [attr.aria-label]="'Télécharger v' + v.version"
                              (click)="download(doc, v.version)"><mat-icon>download</mat-icon></button>
                          </span>
                        </li>
                      }
                    } @else {
                      <li class="documents-page__version"><mat-spinner diameter="20"></mat-spinner></li>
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
        <p class="documents-page__error" role="alert">Documents indisponibles.</p>
      } @else {
        <div class="documents-page__loading"><mat-spinner diameter="28"></mat-spinner></div>
      }
    </section>
  `,
  styles: `
    .documents-page {
      max-width: 1200px;
      margin: 0 auto;
      padding: var(--cg-space-4) var(--cg-space-3);
      color: var(--cg-text-primary);
    }

    .documents-page__bar {
      display: flex;
      flex-wrap: wrap;
      align-items: baseline;
      gap: var(--cg-space-2);
      margin-bottom: var(--cg-space-4);
    }

    .documents-page__title {
      margin: 0;
      font-family: var(--cg-font-heading);
      font-size: 32px;
      font-weight: 700;
    }

    .documents-page__subject,
    .documents-page__meta,
    .documents-page__origin {
      font-size: 14px;
      color: var(--cg-text-secondary);
    }

    .documents-page__grid {
      display: grid;
      grid-template-columns: repeat(auto-fill, minmax(320px, 1fr));
      gap: var(--cg-space-3);
    }

    .documents-page__card {
      display: flex;
      flex-direction: column;
      gap: var(--cg-space-2);
      padding: var(--cg-space-3);
      border-radius: 8px;
      background: var(--cg-surface);
      box-shadow: 0 1px 3px rgba(0, 0, 0, 0.08);
    }

    .documents-page__head {
      display: flex;
      gap: var(--cg-space-2);
      align-items: flex-start;
    }

    .documents-page__icon {
      flex: none;
      color: var(--cg-text-secondary);
    }

    .documents-page__name {
      margin: 0;
      font-size: 16px;
      font-weight: 600;
      overflow-wrap: anywhere;
    }

    .documents-page__meta,
    .documents-page__origin {
      margin: var(--cg-space-1) 0 0;
      overflow-wrap: anywhere;
    }

    .documents-page__origin code {
      font-family: var(--cg-font-mono);
      font-size: 12px;
    }

    .documents-page__actions {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      gap: var(--cg-space-1);
      margin-top: auto;
    }

    .documents-page__delete {
      margin-left: auto;
    }

    .documents-page__versions {
      margin: 0;
      padding: var(--cg-space-2) 0 0;
      list-style: none;
      border-top: 1px solid var(--cg-divider);
    }

    .documents-page__version {
      display: flex;
      align-items: center;
      justify-content: space-between;
      font-size: 14px;
    }

    .documents-page__empty {
      color: var(--cg-text-secondary);
    }

    .documents-page__error {
      color: var(--cg-error);
    }
  `,
})
export class SubjectDocumentsPageComponent {
  private readonly route = inject(ActivatedRoute);
  private readonly atelier = inject(AtelierService);
  private readonly service = inject(GeneratedDocumentsService);
  private readonly files = inject(ExportService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);

  readonly pageSize = SUBJECT_DOCUMENTS_PAGE_SIZE;
  readonly workspaceId = signal<string | null>(null);
  readonly subjectName = signal<string | null>(null);
  readonly documents = signal<GeneratedDocument[] | null>(null);
  readonly failed = signal(false);
  readonly pageIndex = signal(0);
  readonly openedId = signal<string | null>(null);
  readonly versions = signal<GeneratedDocumentVersion[] | null>(null);
  readonly visible = computed(() => {
    const start = this.pageIndex() * this.pageSize;
    return (this.documents() ?? []).slice(start, start + this.pageSize);
  });

  constructor() {
    const params = this.route.paramMap.subscribe((map) => {
      const id = map.get('id');
      this.workspaceId.set(id);
      this.subjectName.set(null);
      if (id) {
        this.atelier.getWorkspace(id).subscribe({
          next: (workspace) => this.subjectName.set(workspace.name ?? null),
          error: () => this.subjectName.set(null),
        });
        this.load(id);
      }
    });
    inject(DestroyRef).onDestroy(() => params.unsubscribe());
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
  preview(doc: GeneratedDocument, version: number): void {
    const workspaceId = this.workspaceId();
    if (!workspaceId) {
      return;
    }
    const tab = window.open('', '_blank');
    this.service.file(workspaceId, doc.id, version, false).subscribe({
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

  download(doc: GeneratedDocument, version: number): void {
    const workspaceId = this.workspaceId();
    if (!workspaceId) {
      return;
    }
    this.service.file(workspaceId, doc.id, version, true).subscribe({
      next: (response) => this.files.triggerDownload(response, doc.fileName),
      error: () => this.fail('Fichier indisponible.'),
    });
  }

  toggleVersions(doc: GeneratedDocument): void {
    const workspaceId = this.workspaceId();
    if (this.openedId() === doc.id || !workspaceId) {
      this.openedId.set(null);
      return;
    }
    this.openedId.set(doc.id);
    this.versions.set(null);
    this.service.versions(workspaceId, doc.id).subscribe({
      next: (all) => this.versions.set(all),
      error: () => {
        this.openedId.set(null);
        this.fail('Versions indisponibles.');
      },
    });
  }

  remove(doc: GeneratedDocument): void {
    const workspaceId = this.workspaceId();
    if (!workspaceId) {
      return;
    }
    this.dialog
      .open<ConfirmDialogComponent, ConfirmDialogData, boolean>(ConfirmDialogComponent, {
        data: {
          title: 'Supprimer le document ?',
          message: `« ${doc.title} » et ses versions seront supprimés de l'espace Documents. Le fichier déposé dans le projet, lui, reste en place.`,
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
        this.service.remove(workspaceId, doc.id).subscribe({
          next: () => {
            this.documents.update((list) => (list ?? []).filter((item) => item.id !== doc.id));
            this.snackBar.open('Document supprimé.', 'Fermer', { duration: 4000, panelClass: 'snack-info' });
          },
          error: () => this.fail('Suppression impossible.'),
        });
      });
  }

  private load(workspaceId: string): void {
    this.documents.set(null);
    this.failed.set(false);
    this.pageIndex.set(0);
    this.service.list(workspaceId).subscribe({
      next: (list) => this.documents.set(list),
      error: () => this.failed.set(true),
    });
  }

  private fail(message: string): void {
    this.snackBar.open(message, 'Fermer', { duration: 8000, panelClass: 'snack-error' });
  }
}
