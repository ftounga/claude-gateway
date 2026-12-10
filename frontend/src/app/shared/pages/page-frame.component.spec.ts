import { TestBed } from '@angular/core/testing';

import { PAGE_SANDBOX, PageFrameComponent, SitePosition, isPageUrl, readSiteMessage } from './page-frame.component';

/** L'unique fabrique d'`iframe` de page (F-109 / SF-109-03, cadrage §3.1). */
describe('PageFrameComponent', () => {
  function render(url: string | null, thumbnail = false): HTMLElement {
    TestBed.configureTestingModule({ imports: [PageFrameComponent] });
    const fixture = TestBed.createComponent(PageFrameComponent);
    fixture.componentRef.setInput('url', url);
    fixture.componentRef.setInput('pageTitle', 'Maquette');
    fixture.componentRef.setInput('thumbnail', thumbnail);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  it('pose le bac à sable EXACT : scripts et fenêtres, et rien d\'autre', () => {
    const frame = render('/api/p/t1.abc.def/').querySelector('iframe');

    expect(frame).not.toBeNull();
    expect(frame!.getAttribute('sandbox')).toBe(PAGE_SANDBOX);
    expect(PAGE_SANDBOX).toBe('allow-scripts allow-popups');
    for (const forbidden of ['allow-same-origin', 'allow-forms', 'allow-top-navigation', 'allow-modals']) {
      expect(frame!.getAttribute('sandbox')).not.toContain(forbidden);
    }
    expect(frame!.getAttribute('referrerpolicy')).toBe('no-referrer');
    expect(frame!.getAttribute('src')).toBe('/api/p/t1.abc.def/');
    expect(frame!.getAttribute('title')).toBe('Page « Maquette »');
  });

  it("n'accorde sa confiance qu'aux adresses de lecture de la gateway", () => {
    expect(render('https://evil.example/page').querySelector('iframe')).toBeNull();
    expect(isPageUrl('javascript:alert(1)')).toBeFalse();
    expect(isPageUrl('/api/pages/1/content')).toBeFalse();
    expect(isPageUrl('/api/p/../me')).toBeFalse();
    expect(isPageUrl(null)).toBeFalse();
    expect(isPageUrl('/api/p/t1.a.b/')).toBeTrue();
  });

  it('la vignette est réduite et inerte', () => {
    const frame = render('/api/p/t1.abc.def/', true).querySelector('iframe')!;

    expect(frame.classList).toContain('page-frame--thumbnail');
    expect(frame.getAttribute('tabindex')).toBe('-1');
    expect(frame.getAttribute('aria-hidden')).toBe('true');
    expect(frame.getAttribute('loading')).toBe('lazy');
    expect(frame.getAttribute('sandbox')).toBe(PAGE_SANDBOX);
  });

  describe('hôte de site (F-291 / SF-291-03)', () => {
    it('readSiteMessage : seule la forme exacte du routeur passe', () => {
      expect(readSiteMessage({ cgSite: 'go', file: 'findings.html', hash: '#F-12' }))
        .toEqual({ kind: 'go', position: { file: 'findings.html', hash: '#F-12' } });
      expect(readSiteMessage({ cgSite: 'at', file: '', hash: '' }))
        .toEqual({ kind: 'at', position: { file: '', hash: '' } });
      expect(readSiteMessage({ cgSite: 'at', file: 'index.html', hash: '' })!.position.file).toBe('');
      for (const bad of [null, 'go', {}, { cgSite: 'host' }, { cgSite: 'go', file: '../me.html', hash: '' },
        { cgSite: 'go', file: 'a/b.html', hash: '' }, { cgSite: 'go', file: 'x.js', hash: '' },
        { cgSite: 'go', file: 'a.html', hash: '#..%2f' }, { cgSite: 'go', file: 'a.html', hash: 'nohash' },
        { cgSite: 'go', file: 42, hash: '' }]) {
        expect(readSiteMessage(bad)).withContext(JSON.stringify(bad)).toBeNull();
      }
    });

    function host(siteHost: boolean) {
      TestBed.configureTestingModule({ imports: [PageFrameComponent] });
      const fixture = TestBed.createComponent(PageFrameComponent);
      fixture.componentRef.setInput('url', '/api/p/t1.abc.def/');
      fixture.componentRef.setInput('siteHost', siteHost);
      fixture.detectChanges();
      const at: SitePosition[] = [];
      const go: SitePosition[] = [];
      fixture.componentInstance.siteAt.subscribe((p) => at.push(p));
      fixture.componentInstance.siteGo.subscribe((p) => go.push(p));
      const frame = (fixture.nativeElement as HTMLElement).querySelector('iframe')!;
      return { component: fixture.componentInstance, frame, at, go };
    }

    it('lit les messages de SON cadre ; ignore toute autre source', () => {
      const { component, frame, at, go } = host(true);

      component.onMessage(new MessageEvent('message', { data: { cgSite: 'go', file: 'policy.html', hash: '' }, source: window }));
      expect(go).toEqual([]);

      component.onMessage({ data: { cgSite: 'go', file: 'policy.html', hash: '#scope' }, source: frame.contentWindow } as MessageEvent);
      component.onMessage({ data: { cgSite: 'go', file: '../x.html', hash: '' }, source: frame.contentWindow } as MessageEvent);
      expect(go).toEqual([{ file: 'policy.html', hash: '#scope' }]);
      expect(at).toEqual([]);
    });

    it('sans siteHost : aucun message lu (vignette, panneau, page partagée inchangés)', () => {
      const { component, frame, go } = host(false);

      component.onMessage({ data: { cgSite: 'go', file: 'policy.html', hash: '' }, source: frame.contentWindow } as MessageEvent);
      expect(go).toEqual([]);
    });
  });
});
