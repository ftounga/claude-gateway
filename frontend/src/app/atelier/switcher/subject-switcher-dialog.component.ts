import {
  AfterViewInit, ChangeDetectionStrategy, Component, ElementRef, Signal, ViewChild, computed, inject, signal,
} from '@angular/core';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';

import { WorkspaceSummary } from '../../core/models/atelier.models';
import { RecentSubject } from '../../core/services/recent-subjects.service';
import { HostBadgeComponent } from '../../shared/host-badge/host-badge.component';
import {
  SWITCH_SECTION_LABELS, SubjectSignal, SubjectSwitchRow, SubjectSwitchSection, buildSwitchList, stateLabel,
} from './subject-switcher';

/** Ce que l'écran du terminal confie au sélecteur. Les signaux arrivent après l'ouverture : c'est un `Signal`. */
export interface SubjectSwitcherData {
  workspaces: readonly WorkspaceSummary[];
  currentId: string | null;
  currentHostId: string | null;
  recents: readonly RecentSubject[];
  signals: Signal<Map<string, SubjectSignal>>;
  /** Horloge injectable (tests). */
  now?: () => number;
}

interface SwitchGroup {
  section: SubjectSwitchSection;
  label: string;
  rows: { row: SubjectSwitchRow; index: number }[];
}

/**
 * **Le sélecteur de sujets** (F-294 / SF-294-02) — Ctrl/⌘+K ou le bouton de l'en-tête. Recherche floue au clavier,
 * récents en tête (le précédent présélectionné : Ctrl+K puis Entrée = retour au sujet d'avant), puis ce poste et
 * les autres. Chaque ligne écrit son état — « À vous », « Tourne », « Nouveau » — jamais la couleur seule.
 * Combobox ARIA : le champ garde le focus, la ligne active est annoncée par `aria-activedescendant`.
 * Sur téléphone, le panneau occupe l'écran et chaque ligne fait 56 px.
 */
@Component({
  selector: 'app-subject-switcher-dialog',
  standalone: true,
  imports: [MatIconModule, HostBadgeComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="sw">
      <div class="sw__head">
        <mat-icon class="sw__head-icon" aria-hidden="true">swap_horiz</mat-icon>
        <input #search class="sw__search" type="text" role="combobox" autocomplete="off" spellcheck="false"
               placeholder="Aller au sujet…" aria-label="Rechercher un sujet" aria-autocomplete="list"
               aria-controls="sw-list" aria-expanded="true"
               [attr.aria-activedescendant]="activeRowId()"
               [value]="query()" (input)="onQuery($event)" (keydown)="onKeydown($event)">
        <button type="button" class="sw__close" aria-label="Fermer le sélecteur" (click)="close()">
          <mat-icon aria-hidden="true">close</mat-icon>
        </button>
      </div>
      <div id="sw-list" class="sw__list" role="listbox" aria-label="Sujets">
        @for (group of groups(); track group.section) {
          <div class="sw__group" role="group" [attr.aria-label]="group.label">
            <div class="sw__section" aria-hidden="true">{{ group.label }}</div>
            @for (item of group.rows; track item.row.id) {
              <div class="sw__row" role="option" [id]="'sw-opt-' + item.index"
                   [class.sw__row--active]="item.index === active()"
                   [attr.aria-selected]="item.index === active()"
                   [attr.aria-label]="ariaOf(item.row)"
                   (click)="pick(item.row)" (mousemove)="active.set(item.index)">
                <mat-icon class="sw__icon" aria-hidden="true">{{ item.row.icon }}</mat-icon>
                <span class="sw__name">{{ item.row.name }}</span>
                @if (item.row.hostName) {
                  <app-host-badge class="sw__host" [name]="item.row.hostName" size="sm"></app-host-badge>
                }
                <span class="sw__spacer"></span>
                @if (label(item.row); as state) {
                  <span [class]="'sw__state sw__state--' + item.row.state">
                    <span class="sw__dot" [class.sw__dot--pulse]="item.row.state === 'running'" aria-hidden="true"></span>
                    {{ state }}
                  </span>
                }
                @if (item.row.activityLabel) {
                  <span class="sw__when">{{ item.row.activityLabel }}</span>
                }
                @if (item.row.shortcut) {
                  <kbd class="sw__kbd">Alt+{{ item.row.shortcut }}</kbd>
                }
              </div>
            }
          </div>
        } @empty {
          <p class="sw__empty" role="status">Aucun sujet ne correspond à « {{ query() }} ».</p>
        }
      </div>
      <div class="sw__foot" aria-hidden="true">
        <span><kbd>↑</kbd><kbd>↓</kbd> choisir</span>
        <span><kbd>Entrée</kbd> ouvrir</span>
        <span><kbd>Alt+1…3</kbd> récents</span>
        <span><kbd>Échap</kbd> fermer</span>
      </div>
    </div>
  `,
  styles: `
    :host { display: block; }
    .sw {
      display: flex; flex-direction: column; max-height: min(560px, 80vh);
      background: var(--cg-surface, #FFFFFF); color: var(--cg-text-primary, #0F172A);
      font-family: Inter, system-ui, sans-serif;
    }
    .sw__head {
      display: flex; align-items: center; gap: 8px; padding: 12px 12px 12px 16px;
      border-bottom: 1px solid var(--cg-divider, #E2E8F0);
    }
    .sw__head-icon { color: var(--cg-accent, #E07B39); }
    .sw__search {
      flex: 1; min-width: 0; border: 0; outline: none; background: transparent;
      font: 500 16px/24px Inter, system-ui, sans-serif; color: var(--cg-text-primary, #0F172A);
    }
    .sw__search::placeholder { color: var(--cg-text-secondary, #64748B); }
    .sw__close {
      display: inline-flex; align-items: center; justify-content: center; width: 40px; height: 40px;
      border: 0; border-radius: 8px; background: transparent; color: var(--cg-text-secondary, #64748B); cursor: pointer;
    }
    .sw__close:hover { background: var(--cg-bg, #F5F6FA); }
    .sw__close:focus-visible { outline: 2px solid var(--cg-accent, #E07B39); outline-offset: 2px; }
    .sw__list { overflow-y: auto; padding: 4px 8px 8px; }
    .sw__section {
      padding: 12px 8px 4px; font: 600 12px/16px Inter, system-ui, sans-serif; letter-spacing: 0.04em;
      text-transform: uppercase; color: var(--cg-text-secondary, #64748B);
    }
    .sw__row {
      display: flex; align-items: center; gap: 8px; min-height: 44px; padding: 4px 8px;
      border-radius: 8px; cursor: pointer; border-left: 3px solid transparent;
    }
    .sw__row--active {
      background: var(--cg-bg, #F5F6FA); border-left-color: var(--cg-accent, #E07B39);
    }
    .sw__icon { flex: none; font-size: 20px; width: 20px; height: 20px; color: var(--cg-text-secondary, #64748B); }
    .sw__row--active .sw__icon { color: var(--cg-accent, #E07B39); }
    .sw__name {
      min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
      font: 500 14px/20px Inter, system-ui, sans-serif;
    }
    .sw__host { flex: none; }
    .sw__spacer { flex: 1; }
    .sw__when { flex: none; font: 400 12px/16px Inter, system-ui, sans-serif; color: var(--cg-text-secondary, #64748B); }
    .sw__state {
      flex: none; display: inline-flex; align-items: center; gap: 4px; padding: 0 8px; border-radius: 12px;
      font: 600 12px/20px Inter, system-ui, sans-serif;
    }
    /* Charte §5 / §12 : fonds des pastilles de statut (« En attente », « Actif », « Inactif ») ; le libellé est
       TOUJOURS écrit, en encre principale (AA ≥ 4,5:1 sur les trois fonds) ; la couleur de statut n'entre que par le
       point et le liseré. */
    .sw__state { color: var(--cg-text-primary, #0F172A); }
    .sw__state--waiting { background: #FFF8E1; box-shadow: inset 0 0 0 1px #F9A825; }
    .sw__state--running { background: #E8F5E9; }
    .sw__state--new { background: #F5F5F5; }
    .sw__dot { width: 8px; height: 8px; border-radius: 50%; background: #64748B; }
    .sw__state--waiting .sw__dot { background: #F9A825; }
    .sw__state--running .sw__dot { background: #16A34A; }
    .sw__state--new .sw__dot { background: var(--cg-accent, #E07B39); }
    .sw__dot--pulse { animation: sw-pulse 2s ease-in-out infinite; }
    @keyframes sw-pulse { 50% { opacity: 0.35; } }
    @media (prefers-reduced-motion: reduce) { .sw__dot--pulse { animation: none; } }
    .sw__kbd, .sw__foot kbd {
      flex: none; padding: 0 4px; border: 1px solid var(--cg-divider, #E2E8F0); border-radius: 4px;
      font: 500 12px/20px 'JetBrains Mono', monospace; color: var(--cg-text-secondary, #64748B);
      background: var(--cg-surface, #FFFFFF);
    }
    .sw__foot {
      display: flex; flex-wrap: wrap; gap: 16px; padding: 8px 16px; border-top: 1px solid var(--cg-divider, #E2E8F0);
      font: 400 12px/20px Inter, system-ui, sans-serif; color: var(--cg-text-secondary, #64748B);
    }
    .sw__foot kbd { margin-right: 4px; }
    .sw__empty { margin: 0; padding: 24px 8px; text-align: center; color: var(--cg-text-secondary, #64748B); }
    @media (max-width: 819px) {
      .sw { max-height: none; height: 100%; }
      .sw__list { flex: 1; }
      .sw__row { min-height: 56px; }
      .sw__kbd, .sw__foot, .sw__when { display: none; }
    }
  `,
})
export class SubjectSwitcherDialogComponent implements AfterViewInit {
  private readonly data = inject<SubjectSwitcherData>(MAT_DIALOG_DATA);
  private readonly ref = inject(MatDialogRef<SubjectSwitcherDialogComponent, string>);
  private readonly now = this.data.now ?? (() => Date.now());

  @ViewChild('search') private searchRef?: ElementRef<HTMLInputElement>;

  readonly query = signal('');
  readonly active = signal(0);

  readonly rows = computed(() => buildSwitchList({
    workspaces: this.data.workspaces,
    currentId: this.data.currentId,
    currentHostId: this.data.currentHostId,
    recents: this.data.recents,
    signals: this.data.signals(),
    query: this.query(),
    now: this.now(),
  }));

  readonly groups = computed<SwitchGroup[]>(() => {
    const groups: SwitchGroup[] = [];
    this.rows().forEach((row, index) => {
      let group = groups[groups.length - 1];
      if (!group || group.section !== row.section) {
        group = { section: row.section, label: SWITCH_SECTION_LABELS[row.section], rows: [] };
        groups.push(group);
      }
      group.rows.push({ row, index });
    });
    return groups;
  });

  readonly activeRowId = computed(() => (this.rows().length > 0 ? `sw-opt-${this.active()}` : null));

  ngAfterViewInit(): void {
    queueMicrotask(() => this.searchRef?.nativeElement.focus());
  }

  onQuery(event: Event): void {
    this.query.set((event.target as HTMLInputElement).value);
    this.active.set(0);
  }

  onKeydown(event: KeyboardEvent): void {
    const count = this.rows().length;
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      if (count > 0) {
        const step = event.key === 'ArrowDown' ? 1 : -1;
        this.active.set((this.active() + step + count) % count);
        this.scrollActiveIntoView();
      }
      return;
    }
    if (event.key === 'Enter') {
      event.preventDefault();
      const row = this.rows()[this.active()];
      if (row) {
        this.pick(row);
      }
      return;
    }
    if (event.altKey && /^Digit[1-9]$/.test(event.code)) {
      const n = Number(event.code.slice(5));
      const row = this.rows().find((r) => r.shortcut === n);
      if (row) {
        event.preventDefault();
        this.pick(row);
      }
    }
  }

  pick(row: SubjectSwitchRow): void {
    this.ref.close(row.id);
  }

  close(): void {
    this.ref.close();
  }

  label(row: SubjectSwitchRow): string | null {
    return stateLabel(row.state);
  }

  ariaOf(row: SubjectSwitchRow): string {
    return [row.name, row.hostName, stateLabel(row.state), row.activityLabel,
      row.shortcut ? `Alt+${row.shortcut}` : null].filter(Boolean).join(', ');
  }

  private scrollActiveIntoView(): void {
    queueMicrotask(() => {
      const el = typeof document !== 'undefined' ? document.getElementById(`sw-opt-${this.active()}`) : null;
      el?.scrollIntoView?.({ block: 'nearest' });
    });
  }
}
