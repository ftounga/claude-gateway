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
  untracked,
  viewChild,
} from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';

import {
  TeamsDetectionItem,
  TeamsPreviewMessage,
  TeamsUiaCollectResult,
  TeamsUiaScope,
  TeamsUnreadGroup,
  TeamsUnreadList,
} from '../../core/services/teams-uia.service';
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
               : pending() ? 'Messages Teams du raccourci, en attente de validation'
               : confirming() ? 'Conversations Teams non lues, avant le relevé' : 'Aperçu de la conversation Teams'"
             [attr.aria-busy]="loading()" tabindex="-1" (keydown)="onKeydown($event)">
      @if (loading()) {
        <header class="tp__head">
          <span class="tp__avatar tp__avatar--ghost" aria-hidden="true"></span>
          <div class="tp__titles">
            <span class="tp__title" role="status">{{ loadingLabel() }}</span>
            @if (scope() !== 'screen') {
              <span class="tp__elapsed" aria-live="off">{{ elapsed() }} s{{ sweepEstimate() ? ' / ~' + sweepEstimate() + ' s' : '' }}</span>
            }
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
      <!-- F-299 / SF-299-02 — AVANT le relevé : les non lues trouvées et l'annonce (Teams au premier plan ~N s,
           conversations marquées lues). Rien n'a bougé dans Teams ; « Relever » (Entrée) lance le geste. -->
      @if (confirming()) {
        @if (unreadList(); as u) {
          <header class="tp__head">
            <span class="tp__avatar" aria-hidden="true"><mat-icon class="tp__avatar-icon">mark_chat_unread</mat-icon></span>
            <div class="tp__titles">
              <span class="tp__title">{{ u.conversations.length > 0
                ? 'Conversations non lues (' + u.conversations.length + ')' : 'Aucune conversation non lue dans Teams.' }}</span>
              <span class="tp__target">→ {{ subjectName() || 'ce sujet' }}</span>
            </div>
          </header>
          @if (u.conversations.length > 0) {
            <ul class="tp__lines tp__unread-list" aria-label="Conversations non lues trouvées">
              @for (c of u.conversations; track $index) {
                <li class="tp__line">
                  <span class="tp__line-author tp__unread-label" [title]="c.label">{{ c.label }}</span>
                  <span class="tp__line-time">{{ typeLabel(c.type) }}</span>
                  @if (c.mention) {
                    <span class="tp__mention" title="Vous y êtes mentionné">{{ '@' }}</span>
                  }
                </li>
              }
            </ul>
          }
          @if (u.announce) {
            <div class="tp__warn tp__announce" role="note">
              <mat-icon class="tp__warn-icon" aria-hidden="true">open_in_new</mat-icon>
              <span class="tp__warn-text">{{ u.announce }}</span>
            </div>
          }
          @if (u.notice) {
            <p class="tp__notice">{{ u.notice }}</p>
          }
          <footer class="tp__actions">
            <span class="tp__spacer"></span>
            <button mat-button type="button" class="tp__cancel" (click)="cancel.emit()">
              {{ canSweep(u) ? 'Annuler' : 'Fermer' }} <kbd>Échap</kbd>
            </button>
            @if (u.conversations.length > 0) {
              <button #confirmButton mat-flat-button type="button" class="tp__add tp__confirm" [disabled]="!canSweep(u)"
                      (click)="confirmUnread.emit()">
                Relever {{ u.conversations.length }} <kbd>Entrée</kbd>
              </button>
            }
          </footer>
        }
      }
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
        <!-- F-299 / SF-299-02 — le récapitulatif du relevé : une ligne par conversation, les échecs nommés. -->
        @if (p.unread; as u) {
          <div class="tp__history tp__unread">
            <ul class="tp__groups" aria-label="Conversations relevées">
              @for (g of u.groups; track $index) {
                <li class="tp__group" [class.tp__group--failed]="!g.ok">
                  <span class="tp__group-title" [title]="g.title">{{ g.title }}</span>
                  <span class="tp__group-type">{{ typeLabel(g.type) }}</span>
                  <span class="tp__group-detail">{{ groupSummary(g) }}</span>
                </li>
              }
            </ul>
            @if (u.trace) {
              <span class="tp__history-trace" [class.tp__history-trace--warn]="!u.restored">{{ u.trace }}</span>
            }
            @if (u.notice) {
              <span class="tp__history-stop">{{ u.notice }}</span>
            }
          </div>
        }
        @if (p.history; as h) {
          <div class="tp__history">
            <span class="tp__history-count">{{ summaryOf(p) }}</span>
            @if (h.stopLabel) {
              <span class="tp__history-stop">{{ h.stopLabel }}</span>
            }
            @if (h.trace) {
              <span class="tp__history-trace" [class.tp__history-trace--warn]="h.scrolled && !h.restored">{{ h.trace }}</span>
            }
            @if (h.notice) {
              <span class="tp__history-trace tp__history-trace--warn">{{ h.notice }}</span>
            }
          </div>
        }
        <!-- F-302 / SF-302-02 — les messages préparés reconnus dans la capture : marqués envoyés, ou proposés. -->
        @if (p.detection; as d) {
          <div class="tp__detect" role="status" aria-label="Messages préparés reconnus dans Teams">
            @for (item of d.detected; track detectKey(item)) {
              <div class="tp__detect-line tp__detect-line--done">
                <mat-icon class="tp__detect-icon" aria-hidden="true">check_circle</mat-icon>
                <span class="tp__detect-label">Envoyé détecté</span>
                <span class="tp__detect-text" [title]="item.excerpt">« {{ item.excerpt }} »</span>
                <span class="tp__detect-meta">{{ detectMeta(item) }}</span>
              </div>
            }
            @for (item of d.proposed; track detectKey(item)) {
              @if (markedProposals().has(detectKey(item))) {
                <div class="tp__detect-line tp__detect-line--done">
                  <mat-icon class="tp__detect-icon" aria-hidden="true">check_circle</mat-icon>
                  <span class="tp__detect-label">Marqué envoyé</span>
                  <span class="tp__detect-text" [title]="item.excerpt">« {{ item.excerpt }} »</span>
                  <span class="tp__detect-meta">{{ detectMeta(item) }}</span>
                </div>
              } @else {
                <div class="tp__detect-line">
                  <mat-icon class="tp__detect-icon tp__detect-icon--maybe" aria-hidden="true">help_outline</mat-icon>
                  <span class="tp__detect-label">Peut-être envoyé</span>
                  <span class="tp__detect-text" [title]="item.excerpt">« {{ item.excerpt }} »</span>
                  <span class="tp__detect-meta">{{ detectMeta(item) }}</span>
                  <button mat-button type="button" class="tp__detect-mark" [disabled]="markingProposal() !== null"
                          (click)="markProposed.emit(item)"
                          [attr.aria-label]="'Marquer envoyé : ' + item.excerpt">Marquer envoyé</button>
                </div>
              }
            }
          </div>
        }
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
          @if (folded(p)) {
            <ul class="tp__lines" aria-label="Messages qui partiront, une ligne chacun">
              @for (m of p.messages; track m.id; let i = $index) {
                @if (startsGroup(p.messages, i)) {
                  <li class="tp__line-group">{{ m.conversation }}</li>
                }
                <li class="tp__line">
                  <span class="tp__line-author">{{ m.mine ? 'Moi' : (m.author || 'Inconnu') }}</span>
                  <span class="tp__line-time">{{ m.time }}</span>
                  <span class="tp__line-text">{{ firstLine(m) }}</span>
                </li>
              }
            </ul>
            <button mat-button type="button" class="tp__unfold" (click)="expanded.set(true)">
              Tout déplier ({{ p.messages.length }})
            </button>
          } @else {
            <div class="tp__scroll">
              <app-teams-bubbles [messages]="p.messages" [title]="p.title"></app-teams-bubbles>
            </div>
          }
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
          @if (routable()) {
            <!-- F-300 / SF-300-03 — terminal du poste : ventiler le relevé vers les sujets. -->
            <button mat-button type="button" class="tp__all tp__route" [disabled]="busy()" (click)="route.emit()">
              <mat-icon>alt_route</mat-icon> Ventiler vers les sujets
            </button>
          }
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
  /** F-298 / SF-298-02 — la portée demandée : « à l'écran » garde le libellé de F-285, les autres remontent. */
  readonly scope = input<TeamsUiaScope | null>(null);
  /**
   * F-299 / SF-299-02 — « Toutes mes conversations non lues » : la liste lue AVANT le relevé (annonce, puis
   * « Relever ») ; gardée pendant le relevé pour son libellé et son estimation.
   */
  readonly unreadList = input<TeamsUnreadList | null>(null);

  /** F-302 / SF-302-02 — les propositions déjà marquées envoyées depuis l'aperçu (clé `messageId#rang`). */
  readonly markedProposals = input<ReadonlySet<string>>(new Set());
  /** F-302 / SF-302-02 — la proposition en cours de marquage, ou `null`. */
  readonly markingProposal = input<string | null>(null);

  readonly add = output<void>();
  readonly cancel = output<void>();
  readonly includeAll = output<void>();
  readonly openSubject = output<string>();
  readonly openCapture = output<TeamsCaptureRef>();
  /** F-299 — « Relever » : le geste part (Teams passe au premier plan). */
  readonly confirmUnread = output<void>();
  /** F-302 / SF-302-02 — « Marquer envoyé » sur un message seulement proposé (rien n'est marqué sans ce geste). */
  readonly markProposed = output<TeamsDetectionItem>();
  /** F-300 / SF-300-03 — « Ventiler vers les sujets » est proposé (relevé des non lues, terminal du poste). */
  readonly routable = input(false);
  readonly route = output<void>();

  private readonly root = viewChild<ElementRef<HTMLElement>>('root');
  private readonly addButton = viewChild('addButton', { read: ElementRef });
  private readonly confirmButton = viewChild('confirmButton', { read: ElementRef });
  private focusedFor: string | null = null;
  private focusedList: TeamsUnreadList | null = null;

  /** F-302 — la clé d'un message préparé (`messageId#rang`). */
  detectKey(item: TeamsDetectionItem): string {
    return TeamsPreviewComponent.detectKeyOf(item);
  }

  static detectKeyOf(item: { messageId: string; blockIndex: number }): string {
    return `${item.messageId}#${item.blockIndex}`;
  }

  /** F-302 — « à Monica · DUPONT Monica · Teams 14/12 14:05 · 92 % ». */
  detectMeta(item: TeamsDetectionItem): string {
    const parts: string[] = [];
    if (item.recipient) {
      parts.push('à ' + item.recipient);
    }
    if (item.conversation && item.conversation !== item.recipient) {
      parts.push(item.conversation);
    }
    if (item.teamsTime) {
      parts.push('Teams ' + item.teamsTime);
    }
    parts.push(item.score + ' %');
    return parts.join(' · ');
  }

  readonly initials = computed(() => initialsOf(this.preview()?.title));
  /** F-298 — secondes écoulées depuis le début de la lecture (la réponse du poste n'arrive qu'à la fin). */
  readonly elapsed = signal(0);
  /** F-298 — l'aperçu replié a été déplié (bulles). */
  readonly expanded = signal(false);
  private timer: ReturnType<typeof setInterval> | null = null;

  /** F-298 — au-delà de ce nombre de messages, l'aperçu montre une ligne par message. */
  static readonly FOLD_ABOVE = 5;

  readonly loadingLabel = computed(() => {
    const on = this.hostName() ? ' sur ' + this.hostName() : '';
    if (this.scope() === 'unread') {
      const list = this.unreadList();
      if (!list) {
        return `Recherche des conversations non lues${on}…`;
      }
      const n = list.conversations.length;
      return `Relève ${n} conversation${n > 1 ? 's' : ''} non lue${n > 1 ? 's' : ''}${on}… Teams est au premier plan`;
    }
    return this.scope() === 'screen' ? `Lecture de Teams${on}…` : `Remonte la conversation${on}…`;
  });
  /** F-299 — la liste des non lues attend « Relever » (rien n'est encore lu dans les conversations). */
  readonly confirming = computed(() => !this.loading() && !this.preview() && this.unreadList() !== null);
  /** F-299 — pendant le relevé : la durée annoncée, à côté des secondes écoulées. */
  readonly sweepEstimate = computed(() => this.scope() === 'unread' && this.loading()
    ? (this.unreadList()?.estimateSeconds || null) : null);
  readonly captures = computed<TeamsCaptureRef[]>(() =>
    (this.preview()?.deposits ?? []).map((d) => ({ id: d.id, path: d.path, size: d.size })));
  /** Les vignettes chargées (URL d'objet), par dépôt. */
  readonly thumbs = signal<Record<string, string>>({});
  private readonly urls: string[] = [];

  constructor() {
    // F-298 — un nouvel aperçu repart replié.
    effect(() => {
      this.preview()?.id;
      untracked(() => this.expanded.set(false));
    });
    // F-298 — le compteur de secondes vit le temps de la lecture.
    effect(() => {
      const loading = this.loading();
      untracked(() => (loading ? this.startTimer() : this.stopTimer()));
    });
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
    const list = this.unreadList();
    if (this.confirming() && list && this.focusedList !== list) {
      // F-299 : « Relever » prend le focus (Entrée), sinon l'aperçu (Échap ferme).
      this.focusedList = list;
      const confirm = this.confirmButton()?.nativeElement as HTMLButtonElement | undefined;
      if (confirm && !confirm.disabled) {
        confirm.focus();
      } else {
        this.root()?.nativeElement.focus();
      }
      return;
    }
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
    this.stopTimer();
    for (const url of this.urls) {
      URL.revokeObjectURL(url);
    }
  }

  /** F-298 — l'aperçu se replie (une ligne par message) au-delà de {@link FOLD_ABOVE} messages, sauf déplié. */
  folded(p: TeamsUiaCollectResult): boolean {
    return p.messages.length > TeamsPreviewComponent.FOLD_ABOVE && !this.expanded();
  }

  /** F-298 — « N messages récupérés, du JJ/MM HH:MM au JJ/MM HH:MM ». */
  summaryOf(p: TeamsUiaCollectResult): string {
    const h = p.history;
    if (!h) {
      return '';
    }
    const n = `${h.count} message${h.count > 1 ? 's' : ''} récupéré${h.count > 1 ? 's' : ''}`;
    const from = shortDate(h.fromIso);
    const to = shortDate(h.toIso);
    if (from && to && from !== to) {
      return `${n}, du ${from} au ${to}`;
    }
    return from ? `${n}, le ${from}` : n;
  }

  /** F-299 — le relevé peut partir : des non lues, une origine où revenir, et l'annonce faite. */
  canSweep(list: TeamsUnreadList): boolean {
    return list.originFound && list.conversations.length > 0 && !!list.announce;
  }

  /** F-299 — « personne », « groupe », « réunion ». */
  typeLabel(type: string): string {
    return type === 'person' ? 'personne' : type === 'group' ? 'groupe' : type === 'meeting' ? 'réunion' : '';
  }

  /** F-299 — « 3 messages, du 12/12 09:00 au 14/12 11:39 » ; l'échec, nommé. */
  groupSummary(g: TeamsUnreadGroup): string {
    if (!g.ok) {
      return `non relevée : ${g.error ?? 'relevé impossible'}`;
    }
    const n = `${g.count} message${g.count > 1 ? 's' : ''}`;
    const from = shortDate(g.fromIso);
    const to = shortDate(g.toIso);
    if (from && to && from !== to) {
      return `${n}, du ${from} au ${to}`;
    }
    return from ? `${n}, le ${from}` : n;
  }

  /** F-299 — un intertitre quand la conversation change (relevé des non lues). */
  startsGroup(messages: TeamsPreviewMessage[], i: number): boolean {
    const c = messages[i]?.conversation;
    return !!c && (i === 0 || messages[i - 1].conversation !== c);
  }

  /** F-298 — le début du texte, sur une ligne. */
  firstLine(m: TeamsPreviewMessage): string {
    const text = (m.text ?? '').replace(/\s+/g, ' ').trim();
    if (text) {
      return text;
    }
    return m.hasImage ? '(image)' : '';
  }

  private startTimer(): void {
    if (this.timer !== null) {
      return;
    }
    this.elapsed.set(0);
    this.timer = setInterval(() => this.elapsed.update((s) => s + 1), 1000);
  }

  private stopTimer(): void {
    if (this.timer !== null) {
      clearInterval(this.timer);
      this.timer = null;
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
      const list = this.unreadList();
      if (this.confirming() && list) {
        if (target && target.tagName === 'BUTTON' && !target.classList.contains('tp__confirm')) {
          return;
        }
        event.preventDefault();
        if (this.canSweep(list)) {
          this.confirmUnread.emit();
        }
        return;
      }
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

/** F-298 — « 2026-12-09T16:03 » ⇒ « 09/12 16:03 » ; `null` si illisible. */
export function shortDate(iso: string | null | undefined): string | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})/.exec(iso ?? '');
  return m ? `${m[3]}/${m[2]} ${m[4]}:${m[5]}` : null;
}
