import { TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { By } from '@angular/platform-browser';
import { ActivatedRoute, Router, convertToParamMap } from '@angular/router';
import { BehaviorSubject, of, throwError } from 'rxjs';

import { PagesService } from '../core/services/pages.service';
import { PageFrameComponent } from '../shared/pages/page-frame.component';
import { PagePdfDownloadService } from '../shared/pages/page-pdf-download.service';
import { PageViewerComponent } from './page-viewer.component';

/** Une page en plein écran (F-109 / SF-109-03). */
describe('PageViewerComponent', () => {
  function render(pages: jasmine.SpyObj<PagesService>): HTMLElement {
    TestBed.configureTestingModule({
      imports: [PageViewerComponent],
      providers: [
        { provide: PagePdfDownloadService, useValue: jasmine.createSpyObj<PagePdfDownloadService>('PagePdfDownloadService', { download: undefined, isBusy: false }) },
        { provide: PagesService, useValue: pages },
        { provide: ActivatedRoute, useValue: { paramMap: of(convertToParamMap({ id: 'p-1' })) } },
      ],
    });
    const fixture = TestBed.createComponent(PageViewerComponent);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  it('affiche la page, son titre et sa version, dans le bac à sable', () => {
    const pages = jasmine.createSpyObj<PagesService>('PagesService', ['get']);
    pages.get.and.returnValue(of({
      id: 'p-1', title: 'Maquette', description: null, space: 'FORGE', hostId: null, workspaceId: null,
      currentVersion: 3, createdAt: '', updatedAt: '', viewUrl: '/api/p/t1.a.b/',
    }));
    const root = render(pages);

    expect(pages.get).toHaveBeenCalledWith('p-1', null);
    expect(root.textContent).toContain('Maquette');
    expect(root.textContent).toContain('Version 3');
    expect(root.querySelector('iframe')!.getAttribute('sandbox')).toBe('allow-scripts allow-popups');
  });

  it('?version=N : la version précédente, dite comme telle', () => {
    const pages = jasmine.createSpyObj<PagesService>('PagesService', ['get']);
    pages.get.and.returnValue(of({
      id: 'p-1', title: 'Maquette', description: null, space: 'FORGE', hostId: null, workspaceId: null,
      currentVersion: 3, createdAt: '', updatedAt: '', viewUrl: '/api/p/t1.a.b/',
    }));
    TestBed.configureTestingModule({
      imports: [PageViewerComponent],
      providers: [
        { provide: PagePdfDownloadService, useValue: jasmine.createSpyObj<PagePdfDownloadService>('PagePdfDownloadService', { download: undefined, isBusy: false }) },
        { provide: PagesService, useValue: pages },
        { provide: ActivatedRoute, useValue: {
          paramMap: of(convertToParamMap({ id: 'p-1' })),
          snapshot: { queryParamMap: convertToParamMap({ version: '2' }) },
        } },
      ],
    });
    const fixture = TestBed.createComponent(PageViewerComponent);
    fixture.detectChanges();

    expect(pages.get).toHaveBeenCalledWith('p-1', 2);
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Version 2 (précédente ; courante : 3)');
  });

  it('une page introuvable le dit', () => {
    const pages = jasmine.createSpyObj<PagesService>('PagesService', ['get']);
    pages.get.and.returnValue(throwError(() => new HttpErrorResponse({ status: 404 })));
    const root = render(pages);

    expect(root.textContent).toContain('Cette page est introuvable');
    expect(root.querySelector('iframe')).toBeNull();
  });

  it('PDF : télécharge la version AFFICHÉE (F-184 / SF-184-03)', () => {
    const pages = jasmine.createSpyObj<PagesService>('PagesService', ['get']);
    pages.get.and.returnValue(of({
      id: 'p-1', title: 'Maquette', description: null, space: 'FORGE', hostId: null, workspaceId: null,
      currentVersion: 3, createdAt: '', updatedAt: '', viewUrl: '/api/p/t1.a.b/',
    }));
    const pdf = jasmine.createSpyObj<PagePdfDownloadService>('PagePdfDownloadService', ['download', 'isBusy']);
    pdf.isBusy.and.returnValue(false);
    TestBed.configureTestingModule({
      imports: [PageViewerComponent],
      providers: [
        { provide: PagesService, useValue: pages },
        { provide: PagePdfDownloadService, useValue: pdf },
        { provide: ActivatedRoute, useValue: {
          paramMap: of(convertToParamMap({ id: 'p-1' })),
          snapshot: { queryParamMap: convertToParamMap({ version: '2' }) },
        } },
      ],
    });
    const fixture = TestBed.createComponent(PageViewerComponent);
    fixture.detectChanges();

    (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>('.page-viewer__pdf')!.click();

    expect(pdf.download).toHaveBeenCalledOnceWith('p-1', 2);
  });

  describe('un site (F-291 / SF-291-03)', () => {
    const summary = (ticket: string) => ({
      id: 'p-1', title: 'Audit', description: null, space: 'FORGE' as const, hostId: null, workspaceId: null,
      currentVersion: 2, createdAt: '', updatedAt: '', viewUrl: `/api/p/${ticket}/`,
    });

    function site(query: Record<string, string>, fragment: string | null) {
      const pages = jasmine.createSpyObj<PagesService>('PagesService', ['get']);
      let n = 0;
      pages.get.and.callFake(() => of(summary(`t1.a.${++n}`)));
      const router = jasmine.createSpyObj<Router>('Router', ['navigate']);
      router.navigate.and.resolveTo(true);
      // Comme le vrai routeur : l'instantané porte la requête ET le fragment avant que les flux n'émettent.
      const state = { queryParamMap: convertToParamMap(query), fragment };
      const queryParamMap = new BehaviorSubject(state.queryParamMap);
      const fragments = new BehaviorSubject<string | null>(fragment);
      TestBed.configureTestingModule({
        imports: [PageViewerComponent],
        providers: [
          { provide: PagePdfDownloadService, useValue: jasmine.createSpyObj<PagePdfDownloadService>('PagePdfDownloadService', { download: undefined, isBusy: false }) },
          { provide: PagesService, useValue: pages },
          { provide: Router, useValue: router },
          { provide: ActivatedRoute, useValue: {
            paramMap: of(convertToParamMap({ id: 'p-1' })), queryParamMap, fragment: fragments,
            get snapshot() { return state; },
          } },
        ],
      });
      const fixture = TestBed.createComponent(PageViewerComponent);
      fixture.detectChanges();
      /** Le routeur applique une adresse. */
      const apply = (next: Record<string, string>, nextFragment: string | null) => {
        state.queryParamMap = convertToParamMap(next);
        state.fragment = nextFragment;
        queryParamMap.next(state.queryParamMap);
        fragments.next(nextFragment);
        fixture.detectChanges();
      };
      return { fixture, pages, router, apply };
    }

    function frameSrc(fixture: { nativeElement: unknown }): string | null {
      return (fixture.nativeElement as HTMLElement).querySelector('iframe')!.getAttribute('src');
    }

    it('CA1 — ?file=findings.html#F-12 ouvre la page sœur et son ancre dans le cadre', () => {
      const { fixture } = site({ file: 'findings.html' }, 'F-12');

      expect(frameSrc(fixture)).toBe('/api/p/t1.a.1/findings.html#F-12');
    });

    it("?file= ou ancre invalides : l'entrée, sans ancre", () => {
      const { fixture } = site({ file: '../secret.html' }, 'x..y');

      expect(frameSrc(fixture)).toBe('/api/p/t1.a.1/');
    });

    it("CA2 — go : l'adresse change (historique) puis le cadre suit avec un ticket frais", () => {
      const { fixture, pages, router, apply } = site({}, null);

      fixture.componentInstance.onSiteGo({ file: 'policy.html', hash: '#scope' });
      expect(router.navigate).toHaveBeenCalledWith([], jasmine.objectContaining({
        queryParams: { file: 'policy.html' }, queryParamsHandling: 'merge', fragment: 'scope', replaceUrl: false,
      }));
      apply({ file: 'policy.html' }, 'scope');

      expect(pages.get).toHaveBeenCalledTimes(2);
      expect(frameSrc(fixture)).toBe('/api/p/t1.a.2/policy.html#scope');

      // Retour arrière : l'adresse redevient l'entrée, le cadre suit (ticket frais).
      apply({}, null);
      expect(frameSrc(fixture)).toBe('/api/p/t1.a.3/');
    });

    it("CA3 — at : l'adresse suit le cadre en replaceUrl, sans recharger ni rappeler l'API", () => {
      const { fixture, pages, router, apply } = site({}, null);

      fixture.componentInstance.onSiteAt({ file: 'findings.html', hash: '#F-3' });
      expect(router.navigate).toHaveBeenCalledWith([], jasmine.objectContaining({
        queryParams: { file: 'findings.html' }, fragment: 'F-3', replaceUrl: true,
      }));
      apply({ file: 'findings.html' }, 'F-3');

      expect(pages.get).toHaveBeenCalledTimes(1);
      expect(frameSrc(fixture)).toBe('/api/p/t1.a.1/');
    });

    it("le cadre de l'écran est hôte de site ; le bac à sable ne change pas", () => {
      const { fixture } = site({}, null);
      const frame = fixture.debugElement.query(By.directive(PageFrameComponent)).componentInstance as PageFrameComponent;

      expect(frame.siteHost()).toBeTrue();
      expect((fixture.nativeElement as HTMLElement).querySelector('iframe')!.getAttribute('sandbox'))
        .toBe('allow-scripts allow-popups');
    });
  });
});
