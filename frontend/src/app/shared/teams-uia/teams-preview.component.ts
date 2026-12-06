import { HttpClient } from '@angular/common/http';
import {
  AfterViewChecked,
  Component,
  ElementRef,
  OnDestroy,
  computed,
  effect,
  inject,
  input,
  output,
  signal,
  viewChild,
} from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';

import { TeamsUiaCollectResult } from '../../core/services/teams-uia.service';
import { depositContentUrl } from '../../atelier/terminal/deposit-preview';
import { TeamsBubblesComponent } from './teams-bubbles.component';
import { initialsOf } from './teams-view';

/** Une capture jointe, telle que l'aperçu la propose à l'ouverture (aperçu F-228). */
export interface TeamsCaptureRef {
  id: string;
  path: string;
  size: number;
}

/**
 * **L'aperçu Teams du composer** (F-285 / SF-285-02, D1 + D3) : ce qui va partir, avant tout envoi.
 *
 * <p>Pendant la lecture (~3 s), « Lecture de Teams sur *poste*… » et des bulles fantômes. Prêt : l'en-tête (avatar,
 * titre, → sujet, badge), l'avertissement « part d'habitude dans *Y* » s'il y a lieu, les bulles, la vignette de la
 * capture, et trois gestes : **Ajouter** (Entrée, focalisé), **Annuler** (Échap), **Tout inclure**.</p>
 */
@Component({
  selector: 'app-teams-preview',
  imports: [MatButtonModule, MatIconModule, TeamsBubblesComponent],
  template: `
    <section #root class="tp" [class.tp--loading]="loading()" [class.tp--pending]="pending()" role="dialog"
             aria-modal="false"
             [attr.aria-label]="loading() ? 'Lecture de la conversation Teams'
               : pending() ? 'Messages Teams du raccourci, en attente de validation' : 'Aperçu de la conversation Teams'"
             [attr.aria-busy]="loading()" tabindex="-1" (keydown)="onKeydown($event)">
      @if (loading()) {
        <header class="tp__head">
          <span class="tp__avatar tp__avatar--ghost" aria-hidden="true"></span>
          <div class="tp__titles">
            <span class="tp__title" role="status">Lecture de Teams{{ hostName() ? ' sur ' + hostName() : '' }}…</span>
            <span class="tp__target">→ {{ subjectName() || 'ce sujet' }}</span>
          </div>
          <button mat-button type="button" class="tp__cancel" (click)="cancel.emit()">Annuler</button>
        </header>
        <div class="tp__ghosts" aria-hidden="true">
          <span class="tp__ghost tp__ghost--1"></span>
          <span class="tp__ghost tp__ghost--2"></span>
          <span class="tp__ghost tp__ghost--3"></span>
        </div>
      } @else {
      @if (preview(); as p) {
        <header class="tp__head">
          <span class="tp__avatar" aria-hidden="true">{{ initials() }}</span>
          <div class="tp__titles">
            <span class="tp__title" [title]="p.title">{{ p.title }}</span>
            <span class="tp__target">→ {{ subjectName() || 'ce sujet' }}@if (pending()) {
              <span class="tp__pending"> · Raccourci, en attente de validation</span>}</span>
          </div>
          @if (p.newCount > 0) {
            <span class="tp__badge">{{ p.newCount }} {{ p.includeAll ? (p.newCount > 1 ? 'messages' : 'message')
              : (p.newCount > 1 ? 'nouveaux' : 'nouveau') }}</span>
          }
        </header>
        @if (p.usualSubject; as usual) {
          <div class="tp__warn" role="alert">
            <mat-icon class="tp__warn-icon" aria-hidden="true">warning_amber</mat-icon>
            <span class="tp__warn-text">Cette conversation part d'habitude dans « {{ usual.name }} »</span>
            <button mat-button type="button" class="tp__warn-open" (click)="openSubject.emit(usual.id)">
              Ouvrir {{ usual.name }}
            </button>
          </div>
        }
        @if (p.messages.length > 0) {
          <div class="tp__scroll">
            <app-teams-bubbles [messages]="p.messages" [title]="p.title"></app-teams-bubbles>
          </div>
        } @else {
          <p class="tp__empty">Aucun nouveau message dans « {{ p.title }} ».
            @if (p.totalCount > 0) { {{ p.totalCount }} {{ p.totalCount > 1 ? 'messages visibles ont' : 'message visible a' }}
              déjà été envoyé{{ p.totalCount > 1 ? 's' : '' }} à ce sujet. }
          </p>
        }
        @if (captures().length > 0) {
          <div class="tp__captures">
            @for (c of captures(); track c.id) {
              <button type="button" class="tp__capture" (click)="openCapture.emit(c)"
                      [attr.aria-label]="'Voir la capture de la fenêtre Teams jointe'">
                @if (thumbs()[c.id]; as src) {
                  <img class="tp__thumb" [src]="src" alt="" />
                } @else {
                  <mat-icon class="tp__thumb-icon" aria-hidden="true">image</mat-icon>
                }
                <span class="tp__capture-label">Capture jointe</span>
              </button>
            }
          </div>
        }
        @if (p.imageNotice) {
          <p class="tp__notice">{{ p.imageNotice }}</p>
        }
        <footer class="tp__actions">
          @if (!pending() && !p.includeAll && p.totalCount > p.newCount) {
            <button mat-button type="button" class="tp__all" [disabled]="busy()" (click)="includeAll.emit()">
              Tout inclure ({{ p.totalCount }})
            </button>
          }
          <span class="tp__spacer"></span>
          <button mat-button type="button" class="tp__cancel" (click)="cancel.emit()">
            {{ pending() ? 'Écarter' : 'Annuler' }} <kbd>Échap</kbd>
          </button>
          <button #addButton mat-flat-button type="button" class="tp__add" [disabled]="p.newCount === 0 || busy()"
                  (click)="add.emit()">
            {{ pending() ? 'Valider' : 'Ajouter' }} <kbd>Entrée</kbd>
          </button>
        </footer>
      }
      }
    </section>
  `,
  styleUrl: './teams-preview.component.scss',
})
export class TeamsPreviewComponent implements AfterViewChecked, OnDestroy {
  private readonly http = inject(HttpClient);

  /** L'aperçu ; `null` tant que la lecture n'est pas revenue. */
  readonly preview = input<TeamsUiaCollectResult | null>(null);
  readonly loading = input(false);
  /** Une action (« Tout inclure ») est en cours. */
  readonly busy = input(false);
  readonly hostName = input<string | null>(null);
  readonly subjectName = input<string | null>(null);
  /** Le sujet, pour la vignette de la capture (contenu du dépôt, F-228). */
  readonly workspaceId = input<string | null>(null);
  /**
   * F-285 / SF-285-03 — une carte du raccourci **en attente de validation** : « Valider » (Entrée) envoie,
   * « Écarter » (Échap) annule ; elle ne prend pas le focus d'elle-même (elle peut arriver pendant la saisie).
   */
  readonly pending = input(false);

  readonly add = output<void>();
  readonly cancel = output<void>();
  readonly includeAll = output<void>();
  readonly openSubject = output<string>();
  readonly openCapture = output<TeamsCaptureRef>();

  private readonly root = viewChild<ElementRef<HTMLElement>>('root');
  private readonly addButton = viewChild('addButton', { read: ElementRef });
  private focusedFor: string | null = null;

  readonly initials = computed(() => initialsOf(this.preview()?.title));
  readonly captures = computed<TeamsCaptureRef[]>(() =>
    (this.preview()?.deposits ?? []).map((d) => ({ id: d.id, path: d.path, size: d.size })));
  /** Les vignettes chargées (URL d'objet), par dépôt. */
  readonly thumbs = signal<Record<string, string>>({});
  private readonly urls: string[] = [];

  constructor() {
    effect(() => {
      const workspaceId = this.workspaceId();
      for (const c of this.captures()) {
        if (!workspaceId || this.thumbs()[c.id] !== undefined || !/\.(jpe?g|png|webp|gif)$/i.test(c.path)) {
          continue;
        }
        this.thumbs.update((t) => ({ ...t, [c.id]: '' }));
        this.http.get(depositContentUrl(workspaceId, c.id), { responseType: 'blob' }).subscribe({
          next: (blob) => {
            const url = URL.createObjectURL(blob);
            this.urls.push(url);
            this.thumbs.update((t) => ({ ...t, [c.id]: url }));
          },
          error: () => undefined,
        });
      }
    });
  }

  /** Le bouton « Ajouter » prend le focus quand l'aperçu arrive : Entrée ajoute, Échap annule. */
  ngAfterViewChecked(): void {
    const p = this.preview();
    if (this.loading() || !p || this.focusedFor === p.id || this.pending()) {
      return;
    }
    this.focusedFor = p.id;
    const button = this.addButton()?.nativeElement as HTMLButtonElement | undefined;
    if (button && !button.disabled) {
      button.focus();
    } else {
      this.root()?.nativeElement.focus();
    }
  }

  ngOnDestroy(): void {
    for (const url of this.urls) {
      URL.revokeObjectURL(url);
    }
  }

  onKeydown(event: KeyboardEvent): void {
    if (event.key === 'Escape') {
      event.preventDefault();
      event.stopPropagation();
      this.cancel.emit();
      return;
    }
    if (event.key === 'Enter' && !event.shiftKey && !this.loading()) {
      const target = event.target as HTMLElement | null;
      // Un bouton focalisé (Annuler, Tout inclure, Ouvrir…) garde son propre geste.
      if (target && target.tagName === 'BUTTON' && !target.classList.contains('tp__add')) {
        return;
      }
      if (target && target.tagName === 'A') {
        return;
      }
      event.preventDefault();
      const p = this.preview();
      if (p && p.newCount > 0 && !this.busy()) {
        this.add.emit();
      }
    }
  }
}
