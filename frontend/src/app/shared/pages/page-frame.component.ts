import { Component, ElementRef, computed, inject, input, output, viewChild } from '@angular/core';
import { DomSanitizer, SafeResourceUrl } from '@angular/platform-browser';

/**
 * Le seul bac à sable admis pour une page (cadrage F-109 §3.1) : scripts et fenêtres, **rien d'autre** —
 * jamais `allow-same-origin`, `allow-forms` ni `allow-top-navigation`. Exporté pour que les tests le lisent
 * au même endroit que le gabarit.
 */
export const PAGE_SANDBOX = 'allow-scripts allow-popups';

/** Préfixe des adresses de lecture : un ticket ou un lien de partage de la gateway, et rien d'autre. */
export const PAGE_URL_PREFIX = '/api/p/';

/** Vrai si l'adresse est une adresse de lecture de page de la gateway. */
export function isPageUrl(url: string | null | undefined): boolean {
  return !!url && url.startsWith(PAGE_URL_PREFIX) && !url.includes('..');
}

/** Une position dans un site (F-291) : la page sœur affichée (`''` = l'entrée) et son ancre (`''` ou `#…`). */
export interface SitePosition {
  file: string;
  hash: string;
}

const SITE_FILE = /^[A-Za-z0-9][A-Za-z0-9._-]*\.html$/;
const SITE_HASH = /^#[^\s"'<>\\]{0,255}$/;

/** Vrai si `file` désigne une page d'un site (`''` = l'entrée). */
export function isSiteFile(file: string): boolean {
  return file === '' || (file.length <= 100 && SITE_FILE.test(file));
}

/** Vrai si `hash` est une ancre sûre à poser dans une adresse de lecture (`''` ou `#…`). */
export function isSiteHash(hash: string): boolean {
  return hash === '' || (SITE_HASH.test(hash) && !hash.includes('..'));
}

/**
 * Lit un message du routeur d'un site (F-291 / SF-291-01, `PageSiteRouter`) : `{cgSite:'at'|'go', file, hash}`.
 * Tout ce qui n'a pas exactement cette forme est ignoré (`null`) — le cadre exécute du code écrit par un modèle.
 */
export function readSiteMessage(data: unknown): { kind: 'at' | 'go'; position: SitePosition } | null {
  if (!data || typeof data !== 'object') {
    return null;
  }
  const message = data as { cgSite?: unknown; file?: unknown; hash?: unknown };
  if (message.cgSite !== 'at' && message.cgSite !== 'go') {
    return null;
  }
  const file = typeof message.file === 'string' ? message.file : null;
  const hash = typeof message.hash === 'string' ? message.hash : '';
  if (file === null || !isSiteFile(file) || !isSiteHash(hash)) {
    return null;
  }
  return { kind: message.cgSite, position: { file: file === 'index.html' ? '' : file, hash } };
}

/**
 * **L'`iframe` d'une page** (F-109 / SF-109-03, décision D1) — l'unique fabrique : la vignette, le panneau,
 * le plein écran et la page partagée l'emploient, pour que la politique d'écran ne dérive nulle part.
 *
 * <p>La page est servie par la gateway avec `Content-Security-Policy: sandbox` (origine opaque, aucune sortie
 * réseau) ; l'`iframe` ajoute son propre bac à sable, identique. Une adresse qui n'est pas une adresse de
 * lecture de la gateway n'est **jamais** posée.</p>
 */
@Component({
  selector: 'app-page-frame',
  template: `
    @if (safeUrl(); as url) {
      <iframe
        #frame
        class="page-frame"
        [class.page-frame--thumbnail]="thumbnail()"
        [src]="url"
        sandbox="allow-scripts allow-popups"
        referrerpolicy="no-referrer"
        [attr.loading]="thumbnail() ? 'lazy' : null"
        [attr.tabindex]="thumbnail() ? -1 : null"
        [attr.aria-hidden]="thumbnail() ? 'true' : null"
        [title]="label()"
      ></iframe>
    }
  `,
  host: { '(window:message)': 'onMessage($event)' },
  styles: `
    :host {
      display: block;
      position: relative;
      overflow: hidden;
      background: var(--cg-surface);
    }

    .page-frame {
      display: block;
      width: 100%;
      height: 100%;
      border: 0;
    }

    /* Vignette : la page rendue à 1280 × 800, réduite au quart, inerte. */
    .page-frame--thumbnail {
      width: 1280px;
      height: 800px;
      transform: scale(0.25);
      transform-origin: 0 0;
      pointer-events: none;
    }
  `,
})
export class PageFrameComponent {
  private readonly sanitizer = inject(DomSanitizer);

  /** Adresse de lecture (`/api/p/…`). */
  readonly url = input<string | null>(null);
  /** Titre de la page, pour le `title` accessible de l'`iframe`. */
  readonly pageTitle = input<string>('');
  /** Vignette réduite et inerte, ou page pleine. */
  readonly thumbnail = input(false);

  readonly label = computed(() => (this.thumbnail() ? 'Aperçu de la page ' : 'Page ') + `« ${this.pageTitle()} »`);

  readonly safeUrl = computed<SafeResourceUrl | null>(() => {
    const url = this.url();
    // La confiance n'est accordée qu'aux adresses de lecture de la gateway : c'est le seul endroit du
    // produit qui contourne l'assainissement d'Angular pour une iframe, et il ne le fait que pour elles.
    return isPageUrl(url) ? this.sanitizer.bypassSecurityTrustResourceUrl(url as string) : null;
  });

  /**
   * Hôte d'un site (F-291 / SF-291-03) : l'écran prend en charge la navigation entre les pages sœurs. Faux par
   * défaut : la vignette, le panneau et la page partagée laissent le navigateur naviguer seul dans le cadre.
   */
  readonly siteHost = input(false);
  /** La page affichée dans le cadre a changé (chargement, ancre). */
  readonly siteAt = output<SitePosition>();
  /** Le cadre demande d'ouvrir une autre page du site. */
  readonly siteGo = output<SitePosition>();

  private readonly frame = viewChild<ElementRef<HTMLIFrameElement>>('frame');

  /** Un message reçu par la fenêtre : seul celui de NOTRE cadre, bien formé, est lu. */
  onMessage(event: MessageEvent): void {
    const target = this.frame()?.nativeElement.contentWindow;
    if (!this.siteHost() || !target || event.source !== target) {
      return;
    }
    const message = readSiteMessage(event.data);
    if (!message) {
      return;
    }
    if (message.kind === 'at') {
      // Le cadre est en origine opaque : '*' est la seule cible possible, et rien de sensible ne part.
      target.postMessage({ cgSite: 'host' }, '*');
      this.siteAt.emit(message.position);
    } else {
      this.siteGo.emit(message.position);
    }
  }
}
