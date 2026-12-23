import { Component, DestroyRef, computed, effect, inject, input, signal, untracked } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatSnackBar } from '@angular/material/snack-bar';

import { ConfirmDialogComponent, ConfirmDialogData } from '../../chat/confirm-dialog/confirm-dialog.component';
import {
  BackgroundProcess, ProcessTone, countLabel, elapsedLabel, etaLabel, isShownInTerminal, percent, processTone,
  rateLabel, stateLabel,
} from '../../core/models/background-process.models';
import { BackgroundProcessService, ProcessWatch } from '../../core/services/background-process.service';
import { HostPresenceService } from '../../core/services/host-presence.service';

/** Ce qu'une ligne affiche, calculé à l'instant de l'écran. */
interface ProcessRow {
  process: BackgroundProcess;
  tone: ProcessTone;
  icon: string;
  state: string;
  percent: number | null;
  count: string | null;
  rate: string | null;
  eta: string | null;
  elapsed: string;
  where: string | null;
  /** Fini, dans le terminal : une croix le retire. */
  dismissible: boolean;
}

/** Lignes montrées d'emblée dans le terminal ; le reste derrière « +N ». */
export const TERMINAL_MAX_ROWS = 3;

const ICONS: Record<ProcessTone, string> = {
  running: 'autorenew',
  silent: 'hourglass_empty',
  done: 'check_circle',
  failed: 'error',
  stopped: 'stop_circle',
};

/**
 * **Les travaux de fond, d'un coup d'œil** (F-293 / SF-293-04) — DESIGN_SYSTEM.md §26.
 *
 * <p>`variant="terminal"` : la bande au-dessus du fil du terminal — travaux du poste en cours, réussis
 * depuis 2 min ou mal finis depuis 30 min, chacun retirable d'une croix une fois fini (SF-293-05) ; 3 lignes puis
 * « +N », absente quand il n'y a rien. `variant="panel"` : « Voir travailler », tous les
 * postes, tous les sujets, 24 h.</p>
 *
 * <p>Chaque ligne : état en mot ET en couleur, barre et pourcentage (ou une barre indéterminée sans total),
 * compte, débit, fin estimée, étape, durée, « silencieux depuis N min » ; le clic déplie les dernières lignes.
 * L'horloge est celle de {@link HostPresenceService} (aucune minuterie de plus) ; le relevé ralentit au repos et
 * s'arrête onglet caché.</p>
 */
@Component({
  selector: 'app-background-processes',
  imports: [MatIconModule, MatButtonModule],
  host: {
    '[class.bg-processes--light]': "skin() === 'light'",
    '[class.bg-processes--panel]': "variant() === 'panel'",
    '[attr.hidden]': 'rows().length === 0 && variant() === "terminal" ? "" : null',
  },
  template: `
    @if (rows().length > 0 || variant() === 'panel') {
      <section class="bgp" [attr.aria-label]="title()">
        <header class="bgp__head">
          <mat-icon class="bgp__head-icon" aria-hidden="true">pending_actions</mat-icon>
          <h2 class="bgp__title">{{ title() }}</h2>
          @if (runningCount() > 0) {
            <span class="bgp__count">{{ runningCount() }} en cours</span>
          }
          @if (variant() === 'terminal' && runningCount() > 0) {
            <button mat-stroked-button color="warn" type="button" class="bgp__stop-all"
                    [disabled]="stopping()" (click)="confirmStopAll()">
              <mat-icon aria-hidden="true">stop_circle</mat-icon>
              Tout arrêter
            </button>
          }
        </header>
        @if (rows().length === 0) {
          <p class="bgp__empty">
            Aucun travail de fond suivi depuis 24 h. Un script long qui publie sa progression, ou une commande lancée
            en arrière-plan par l'agent, apparaît ici.
          </p>
        }
        <ul class="bgp__list" role="list">
          @for (row of visibleRows(); track row.process.id) {
            <li class="bgp__row" [attr.data-tone]="row.tone">
              <button type="button" class="bgp__line" [attr.aria-expanded]="isOpen(row.process.id)"
                      [attr.aria-controls]="'bgp-tail-' + row.process.id" (click)="toggle(row.process.id)">
                <mat-icon class="bgp__icon" [class.bgp__icon--spin]="row.tone === 'running'"
                          aria-hidden="true">{{ row.icon }}</mat-icon>
                <span class="bgp__main">
                  <span class="bgp__top">
                    <span class="bgp__name">{{ row.process.name }}</span>
                    <span class="bgp__state">{{ row.state }}</span>
                    @if (row.percent !== null) {
                      <span class="bgp__pct">{{ row.percent }} %</span>
                    }
                  </span>
                  @if (row.process.state === 'RUNNING' || row.percent !== null) {
                    <span class="bgp__bar" role="progressbar" [attr.aria-label]="'Avancement de ' + row.process.name"
                          aria-valuemin="0" aria-valuemax="100"
                          [attr.aria-valuenow]="row.percent"
                          [class.bgp__bar--indeterminate]="row.percent === null">
                      <span class="bgp__fill" [style.width.%]="row.percent ?? 100"></span>
                    </span>
                  }
                  <span class="bgp__meta">
                    @if (row.count) { <span>{{ row.count }}</span> }
                    @if (row.rate) { <span>{{ row.rate }}</span> }
                    @if (row.eta) { <span>{{ row.eta }}</span> }
                    <span>{{ row.process.endedAt ? 'a duré' : 'depuis' }} {{ row.elapsed }}</span>
                    @if (row.where) { <span>{{ row.where }}</span> }
                  </span>
                  @if (row.process.step || row.process.message) {
                    <span class="bgp__step">{{ row.process.message && row.process.state !== 'RUNNING'
                        ? row.process.message : (row.process.step ?? row.process.message) }}</span>
                  }
                </span>
                <mat-icon class="bgp__chevron" aria-hidden="true">
                  {{ isOpen(row.process.id) ? 'expand_less' : 'expand_more' }}
                </mat-icon>
              </button>
              @if (row.dismissible) {
                <button type="button" class="bgp__dismiss" [attr.aria-label]="'Retirer ' + row.process.name + ' du bandeau'"
                        title="Retirer du bandeau" (click)="dismiss(row.process.id)">
                  <mat-icon aria-hidden="true">close</mat-icon>
                </button>
              }
              @if (isOpen(row.process.id)) {
                <div class="bgp__tail" [id]="'bgp-tail-' + row.process.id">
                  @if (row.process.tail.length) {
                    <pre>{{ row.process.tail.join('\n') }}</pre>
                  } @else {
                    <p>Aucune ligne de journal remontée.</p>
                  }
                </div>
              }
            </li>
          }
        </ul>
        @if (hiddenCount() > 0) {
          <button type="button" class="bgp__more" (click)="showAll.set(true)">
            + {{ hiddenCount() }} autre{{ hiddenCount() > 1 ? 's' : '' }}
          </button>
        }
      </section>
    }
  `,
  styleUrl: './background-processes.component.scss',
})
export class BackgroundProcessesComponent {
  private readonly service = inject(BackgroundProcessService);
  private readonly presence = inject(HostPresenceService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);

  /** « Tout arrêter » en cours : le bouton est désactivé le temps de l'appel. */
  readonly stopping = signal(false);

  /** Poste observé ; `null` en panneau = tous les postes. En terminal, `null` = rien à montrer. */
  readonly hostId = input<string | null>(null);
  /** Sujet courant : ses travaux ne répètent pas son nom. */
  readonly workspaceId = input<string | null>(null);
  readonly variant = input<'terminal' | 'panel'>('terminal');
  /** `dark` = terminal sombre (§21) ; `light` = papier (Voir travailler). La peau Teams est reprise d'office. */
  readonly skin = input<'dark' | 'light'>('dark');
  /** Compteur qui fait relire tout de suite (fin de tour : l'agent vient peut-être de lancer un travail). */
  readonly refreshKey = input(0);

  readonly showAll = signal(false);
  private readonly open = signal<ReadonlySet<string>>(new Set());
  private readonly watch = signal<ProcessWatch | null>(null);

  private readonly now = computed(() => this.presence.now() + (this.watch()?.clockOffset() ?? 0));

  readonly rows = computed<ProcessRow[]>(() => {
    const now = this.now();
    const terminal = this.variant() === 'terminal';
    const current = this.workspaceId();
    const dismissed = new Set(this.service.dismissed());
    return (this.watch()?.processes() ?? [])
      .filter((p) => !terminal
        || (isShownInTerminal(p, now) && (p.state === 'RUNNING' || !dismissed.has(p.id))))
      .map((p) => {
        const tone = processTone(p, now);
        return {
          process: p,
          tone,
          icon: ICONS[tone],
          state: stateLabel(p, now),
          percent: percent(p),
          count: countLabel(p),
          rate: rateLabel(p, now),
          eta: etaLabel(p, now),
          elapsed: elapsedLabel(p, now),
          where: this.where(p, terminal, current),
          dismissible: terminal && p.state !== 'RUNNING',
        };
      });
  });

  readonly visibleRows = computed(() =>
    this.variant() === 'terminal' && !this.showAll() ? this.rows().slice(0, TERMINAL_MAX_ROWS) : this.rows());
  readonly hiddenCount = computed(() => this.rows().length - this.visibleRows().length);
  readonly runningCount = computed(() => this.rows().filter((r) => r.process.state === 'RUNNING').length);
  readonly title = computed(() => this.variant() === 'panel' ? 'Travaux de fond des postes' : 'Travaux de fond');

  constructor() {
    const release = this.presence.watchClock();
    effect((onCleanup) => {
      const hostId = this.hostId();
      const panel = this.variant() === 'panel';
      if (!hostId && !panel) {
        untracked(() => this.watch.set(null));
        return;
      }
      const watch = untracked(() => this.service.watch(hostId));
      untracked(() => this.watch.set(watch));
      onCleanup(() => watch.stop());
    });
    let firstKey = true;
    effect(() => {
      this.refreshKey();
      if (firstKey) {
        firstKey = false;
        return;
      }
      untracked(() => this.refresh());
    });
    inject(DestroyRef).onDestroy(() => {
      release();
      this.watch()?.stop();
    });
  }

  isOpen(id: string): boolean {
    return this.open().has(id);
  }

  toggle(id: string): void {
    const next = new Set(this.open());
    if (!next.delete(id)) {
      next.add(id);
    }
    this.open.set(next);
  }

  /** Retire une ligne finie du bandeau ; « Voir travailler » la garde. */
  dismiss(id: string): void {
    this.service.dismiss(id);
  }

  /** Relit tout de suite (fin de tour : un travail vient peut-être d'être lancé). */
  refresh(): void {
    this.watch()?.refresh();
  }

  /**
   * « Tout arrêter » (F-308 / SF-308-05) : confirmation destructive, puis arrêt de toutes les commandes de fond
   * du sujet, retour en snack-bar et relecture. Sans effet s'il n'y a pas de sujet ou si un arrêt est déjà en cours.
   */
  confirmStopAll(): void {
    const workspaceId = this.workspaceId();
    if (!workspaceId || this.stopping()) {
      return;
    }
    const data: ConfirmDialogData = {
      title: 'Tout arrêter',
      message: 'Arrêter toutes les commandes de fond en cours ? Les processus et leurs enfants seront arrêtés ; '
        + 'ce qui tourne sera perdu.',
      confirmLabel: 'Tout arrêter',
    };
    this.dialog.open(ConfirmDialogComponent, { data, width: '420px' }).afterClosed().subscribe((ok) => {
      if (ok !== true) {
        return;
      }
      this.stopping.set(true);
      this.service.stopAll(workspaceId).subscribe({
        next: (response) => {
          this.stopping.set(false);
          this.snackBar.open(response.message, 'OK', { duration: 6000 });
          this.refresh();
        },
        error: () => {
          this.stopping.set(false);
          this.snackBar.open("Impossible d'arrêter les commandes de fond pour le moment.", 'OK', { duration: 6000 });
        },
      });
    });
  }

  private where(p: BackgroundProcess, terminal: boolean, current: string | null): string | null {
    const parts: string[] = [];
    if (!terminal && p.hostName) {
      parts.push(p.hostName);
    }
    if (p.workspaceName && p.workspaceId !== current) {
      parts.push(`sujet ${p.workspaceName}`);
    }
    return parts.length ? parts.join(' · ') : null;
  }
}
