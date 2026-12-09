import { Component, DestroyRef, inject, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { ActivatedRoute, Router, convertToParamMap } from '@angular/router';
import { Subscription, combineLatest, of } from 'rxjs';

import { PageSummary } from '../core/models/pages.models';
import { PagesService } from '../core/services/pages.service';
import { PagePdfDownloadService } from '../shared/pages/page-pdf-download.service';
import { PageFrameComponent, SitePosition, isSiteFile, isSiteHash } from '../shared/pages/page-frame.component';
import { PageShareDialogComponent, PageShareDialogData } from '../shared/pages/page-share-dialog.component';

/**
 * **Une page en plein écran** (F-109 / SF-109-03) — `/pages/:id`, sous la coquille authentifiée. Ouverte dans
 * un nouvel onglet depuis le terminal : le bandeau dit ce qu'on regarde, l'`iframe` prend le reste.
 */
@Component({
  selector: 'app-page-viewer',
  imports: [MatButtonModule, MatIconModule, MatProgressSpinnerModule, PageFrameComponent],
  template: `
    <section class="page-viewer">
      @if (summary(); as page) {
        <header class="page-viewer__bar">
          <mat-icon aria-hidden="true">web</mat-icon>
          <h1 class="page-viewer__title">{{ page.title }}</h1>
          <span class="page-viewer__meta">
            @if (version(); as shown) {
              Version {{ shown }} (précédente ; courante : {{ page.currentVersion }}) · privée
            } @else {
              Version {{ page.currentVersion }} · privée
            }
          </span>
          <span class="page-viewer__spacer"></span>
          <button mat-stroked-button type="button" class="page-viewer__share" (click)="share(page)">
            <mat-icon>share</mat-icon>
            Partager
          </button>
          <!-- F-184 / SF-184-03 : le PDF de la version AFFICHÉE. -->
          <button mat-stroked-button type="button" class="page-viewer__pdf" [disabled]="pdf.isBusy(page.id)"
            (click)="pdf.download(page.id, version())">
            <mat-icon>picture_as_pdf</mat-icon>
            PDF
          </button>
        </header>
        <!-- F-291 / SF-291-03 : l'écran héberge un site — navigation entre pages sœurs, adresse ?file=…#ancre. -->
        <app-page-frame class="page-viewer__frame" [url]="frameUrl()" [pageTitle]="page.title" [siteHost]="true"
          (siteAt)="onSiteAt($event)" (siteGo)="onSiteGo($event)"></app-page-frame>
      } @else if (notFound()) {
        <div class="page-viewer__missing">
          <h1>Cette page est introuvable</h1>
          <p>Elle a peut-être été supprimée, ou elle appartient à un autre compte.</p>
        </div>
      } @else {
        <div class="page-viewer__loading"><mat-spinner diameter="28"></mat-spinner></div>
      }
    </section>
  `,
  styles: `
    .page-viewer {
      display: flex;
      flex-direction: column;
      height: calc(100vh - 64px);
    }

    .page-viewer__bar {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      gap: var(--cg-space-2);
      padding: var(--cg-space-2) var(--cg-space-4);
      background: var(--cg-surface);
      border-bottom: 1px solid var(--cg-divider);

      mat-icon {
        color: var(--cg-text-secondary);
      }
    }

    .page-viewer__spacer {
      flex: 1;
    }

    .page-viewer__title {
      margin: 0;
      font-size: 20px;
      font-weight: 600;
    }

    .page-viewer__meta {
      font-size: 12px;
      color: var(--cg-text-secondary);
    }

    .page-viewer__frame {
      flex: 1;
      min-height: 0;
    }

    .page-viewer__missing,
    .page-viewer__loading {
      padding: var(--cg-space-4);
    }

    .page-viewer__missing p {
      color: var(--cg-text-secondary);
    }
  `,
})
export class PageViewerComponent {
  private readonly pages = inject(PagesService);
  readonly pdf = inject(PagePdfDownloadService);
  private readonly dialog = inject(MatDialog);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  readonly summary = signal<PageSummary | null>(null);
  readonly notFound = signal(false);
  /** L'adresse posée dans le cadre : l'entrée, ou une page sœur et son ancre (F-291). */
  readonly frameUrl = signal<string | null>(null);

  private loading: Subscription | null = null;
  /** La page (et la version) chargée ; un changement de l'une ou l'autre repart de zéro. */
  private loaded: { id: string; version: number | null } | null = null;
  /** Ce que montre le cadre (F-291) : une adresse qui y correspond déjà ne le recharge pas. */
  private shown: SitePosition | null = null;

  constructor() {
    const route = this.route;
    const destroyRef = inject(DestroyRef);
    const queryParams = route.queryParamMap ?? of(route.snapshot?.queryParamMap ?? convertToParamMap({}));
    const fragment = route.fragment ?? of(route.snapshot?.fragment ?? null);
    // `?version=N` (F-109 / SF-109-04) : une version précédente, ouverte depuis la liste des versions.
    // `?file=…#ancre` (F-291 / SF-291-03) : une page d'un site, et l'endroit où elle est ouverte.
    const params = combineLatest([route.paramMap, queryParams, fragment]).subscribe(([map, emittedQuery, emittedHash]) => {
      // Une navigation fait émettre la requête PUIS le fragment ; l'instantané, lui, porte déjà les deux. Le lire
      // évite d'ouvrir un état intermédiaire (nouvelle page, ancienne ancre).
      const query = route.snapshot?.queryParamMap ?? emittedQuery;
      const hash = route.snapshot ? route.snapshot.fragment ?? null : emittedHash;
      const version = Number(query.get('version') ?? '');
      const file = query.get('file') ?? '';
      const position: SitePosition = {
        file: isSiteFile(file) && file !== 'index.html' ? file : '',
        hash: hash && isSiteHash('#' + hash) ? '#' + hash : '',
      };
      this.open(map.get('id') ?? '', Number.isInteger(version) && version > 0 ? version : null, position);
    });
    destroyRef.onDestroy(() => {
      params.unsubscribe();
      this.loading?.unsubscribe();
    });
  }

  /** La version affichée, quand ce n'est pas la courante. */
  readonly version = signal<number | null>(null);

  /** Partager (F-109 / SF-109-05). */
  share(page: PageSummary): void {
    this.dialog.open<PageShareDialogComponent, PageShareDialogData>(PageShareDialogComponent, {
      data: { pageId: page.id, title: page.title }, width: '640px', maxWidth: '95vw',
    });
  }

  /** Le cadre montre une autre page ou une autre ancre : l'adresse le dit, sans recharger le cadre. */
  onSiteAt(position: SitePosition): void {
    this.shown = position;
    this.navigate(position, true);
  }

  /** Le cadre demande une autre page du site : l'adresse change (historique), le cadre suit avec un ticket frais. */
  onSiteGo(position: SitePosition): void {
    this.navigate(position, false);
  }

  private navigate(position: SitePosition, replaceUrl: boolean): void {
    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams: { file: position.file || null },
      queryParamsHandling: 'merge',
      fragment: position.hash ? position.hash.slice(1) : undefined,
      replaceUrl,
    });
  }

  private open(pageId: string, version: number | null, position: SitePosition): void {
    const samePage = this.loaded?.id === pageId && this.loaded?.version === version;
    if (samePage && this.shown?.file === position.file && this.shown?.hash === position.hash) {
      return;
    }
    this.loading?.unsubscribe();
    if (!samePage) {
      this.summary.set(null);
      this.frameUrl.set(null);
    }
    this.loaded = { id: pageId, version };
    this.shown = position;
    this.notFound.set(false);
    this.version.set(version);
    // Un ticket frais à chaque ouverture : une visite d'un site dure plus que les dix minutes d'un ticket.
    this.loading = this.pages.get(pageId, version).subscribe({
      next: (summary) => {
        this.summary.set(summary);
        this.frameUrl.set(summary.viewUrl + position.file + position.hash);
      },
      error: () => this.notFound.set(true),
    });
  }
}
