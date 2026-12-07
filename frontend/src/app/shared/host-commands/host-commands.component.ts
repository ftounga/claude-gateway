import { DatePipe } from '@angular/common';
import { Component, OnInit, computed, inject, input, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatSnackBar } from '@angular/material/snack-bar';
import { HttpErrorResponse } from '@angular/common/http';

import { ConfirmDialogComponent, ConfirmDialogData } from '../../chat/confirm-dialog/confirm-dialog.component';
import { HostCommand, HostCommandStatus, HostCommandsService } from '../../core/services/host-commands.service';

/** Libellés des statuts, en clair. */
export const HOST_COMMAND_STATUS_LABELS: Record<HostCommandStatus, string> = {
  EN_ATTENTE_APPROBATION: 'À approuver',
  EN_ATTENTE: 'En file',
  EN_COURS: 'En cours',
  FAITE: 'Faite',
  ECHEC: 'Échec',
  EXPIREE: 'Expirée',
  ANNULEE: 'Annulée',
  REFUSEE: 'Refusée',
};

let nextListId = 0;

/**
 * **Les commandes du poste** (F-284 / SF-284-04) : la file de commandes déposées par l'API, un script ou une IA
 * connectée, dans la carte du poste, lue à l'ouverture (sans minuterie). Les commandes à approuver d'abord — *Approuver* (confirmé par MatDialog),
 * *Refuser* —, puis les dernières avec leur statut, leur code de sortie et leur sortie à la demande. Rien ne
 * s'affiche tant que le poste n'a reçu aucune commande. L'approbation est un geste humain : aucune IA ne l'a.
 */
@Component({
  selector: 'app-host-commands',
  imports: [DatePipe, MatButtonModule, MatIconModule],
  template: `
    @if (commands().length > 0) {
      <section class="host-commands" aria-label="Commandes du poste">
        <!-- SF-284-05 : replié par défaut, même quand une commande attend une approbation (choix PO) ;
             l'en-tête garde le compte et le badge « N à approuver ». -->
        <div class="host-commands__head">
          <h4 class="host-commands__title">
            <button type="button" class="host-commands__toggle" [attr.aria-expanded]="expanded()"
              [attr.aria-controls]="listId" (click)="toggle()">
              <mat-icon class="host-commands__chevron" aria-hidden="true">{{ expanded() ? 'expand_more' : 'chevron_right' }}</mat-icon>
              <mat-icon aria-hidden="true">terminal</mat-icon>
              <span>Commandes du poste</span>
              <span class="host-commands__count">({{ commands().length }})</span>
              @if (pending().length > 0) {
                <span class="host-commands__badge">{{ pending().length }} à approuver</span>
              }
            </button>
          </h4>
          <button mat-icon-button type="button" class="host-commands__refresh" aria-label="Actualiser les commandes"
            (click)="reload()"><mat-icon>refresh</mat-icon></button>
        </div>
        @if (expanded()) {
        <ul class="host-commands__list" [id]="listId">
          @for (c of ordered(); track c.id) {
            <li class="host-commands__item" [attr.data-command]="c.id" [attr.data-status]="c.status">
              <div class="host-commands__line">
                <span class="host-commands__status" [class]="'host-commands__status host-commands__status--' + tone(c)">
                  {{ label(c.status) }}
                </span>
                <code class="host-commands__cmd" [attr.title]="c.command">{{ c.command }}</code>
              </div>
              <p class="host-commands__meta">
                {{ c.origin }}@if (c.clientLabel) { · {{ c.clientLabel }} }
                @if (c.shell) { · {{ c.shell }} }
                · {{ c.createdAt | date: 'dd/MM HH:mm' }}
                @if (c.exitCode !== null && c.exitCode !== undefined) { · code {{ c.exitCode }} }
                @if (c.durationMs !== null && c.durationMs !== undefined) { · {{ c.durationMs }} ms }
              </p>
              @if (c.notice) {
                <p class="host-commands__notice">{{ c.notice }}</p>
              }
              @if (c.errorMessage) {
                <p class="host-commands__error">{{ c.errorMessage }}</p>
              }
              <div class="host-commands__actions">
                @if (c.status === 'EN_ATTENTE_APPROBATION') {
                  <button mat-flat-button color="primary" type="button" class="host-commands__approve"
                    [disabled]="busy() === c.id" (click)="approve(c)">Approuver</button>
                  <button mat-stroked-button type="button" class="host-commands__deny"
                    [disabled]="busy() === c.id" (click)="deny(c)">Refuser</button>
                }
                @if (c.status === 'EN_ATTENTE') {
                  <button mat-stroked-button type="button" class="host-commands__cancel"
                    [disabled]="busy() === c.id" (click)="cancel(c)">Annuler</button>
                }
                @if (c.status === 'FAITE' || c.status === 'ECHEC') {
                  <button mat-button type="button" class="host-commands__output-toggle" (click)="toggleOutput(c)">
                    {{ openId() === c.id ? 'Masquer la sortie' : 'Voir la sortie' }}
                  </button>
                }
              </div>
              @if (openId() === c.id) {
                <pre class="host-commands__output">{{ output() ?? 'Lecture…' }}</pre>
              }
            </li>
          }
        </ul>
        }
      </section>
    }
  `,
  styles: `
    .host-commands {
      margin-top: var(--cg-space-3);
      padding: var(--cg-space-3);
      border: 1px solid var(--cg-divider);
      border-radius: 8px;
      background: var(--cg-surface);
    }
    .host-commands__head {
      display: flex;
      align-items: center;
      gap: var(--cg-space-2);
    }
    .host-commands__title {
      flex: 1;
      min-width: 0;
      margin: 0;
      font-size: 14px;
    }
    .host-commands__toggle {
      display: flex;
      align-items: center;
      gap: var(--cg-space-2);
      width: 100%;
      min-height: 40px;
      padding: 0;
      border: none;
      background: none;
      font: inherit;
      text-align: left;
      color: var(--cg-text-primary);
      cursor: pointer;
    }
    .host-commands__toggle:focus-visible {
      outline: 2px solid var(--cg-orange);
      outline-offset: 2px;
      border-radius: 4px;
    }
    .host-commands__count {
      font-weight: 400;
      color: var(--cg-text-secondary);
    }
    .host-commands__badge {
      padding: 0 var(--cg-space-2);
      border-radius: 12px;
      background: var(--cg-accent);
      color: var(--cg-primary);
      font-size: 12px;
    }
    .host-commands__list {
      margin: var(--cg-space-2) 0 0;
      padding: 0;
      list-style: none;
      display: flex;
      flex-direction: column;
      gap: var(--cg-space-2);
    }
    .host-commands__item {
      padding-bottom: var(--cg-space-2);
      border-bottom: 1px solid var(--cg-divider);
    }
    .host-commands__line {
      display: flex;
      align-items: baseline;
      gap: var(--cg-space-2);
      min-width: 0;
    }
    .host-commands__status {
      flex: none;
      padding: 0 var(--cg-space-2);
      border-radius: 4px;
      font-size: 12px;
      background: var(--cg-surface-2);
      color: var(--cg-text-secondary);
    }
    .host-commands__status--ok { color: var(--cg-success); }
    .host-commands__status--ko { color: var(--cg-error); }
    .host-commands__status--wait { color: var(--cg-primary); background: var(--cg-cream); }
    .host-commands__cmd {
      font-family: var(--cg-font-mono);
      font-size: 12px;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }
    .host-commands__meta,
    .host-commands__notice,
    .host-commands__error {
      margin: var(--cg-space-1) 0 0;
      font-size: 12px;
      color: var(--cg-text-secondary);
    }
    .host-commands__error { color: var(--cg-error); }
    .host-commands__actions {
      display: flex;
      gap: var(--cg-space-2);
      margin-top: var(--cg-space-1);
    }
    .host-commands__output {
      max-height: 320px;
      overflow: auto;
      margin: var(--cg-space-2) 0 0;
      padding: var(--cg-space-2);
      border-radius: 4px;
      background: var(--cg-surface-2);
      font-family: var(--cg-font-mono);
      font-size: 12px;
      white-space: pre-wrap;
      overflow-wrap: anywhere;
    }
  `,
})
export class HostCommandsComponent implements OnInit {
  readonly hostId = input.required<string>();

  private readonly service = inject(HostCommandsService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);

  readonly commands = signal<HostCommand[]>([]);
  readonly busy = signal<string | null>(null);
  readonly openId = signal<string | null>(null);
  readonly output = signal<string | null>(null);
  /** SF-284-05 : replié par défaut, y compris s'il reste des commandes à approuver (le badge le signale). */
  readonly expanded = signal(false);
  readonly listId = `host-commands-list-${++nextListId}`;

  readonly pending = computed(() => this.commands().filter((c) => c.status === 'EN_ATTENTE_APPROBATION'));
  /** Les commandes à approuver d'abord, puis l'ordre de l'API (les plus récentes en tête). */
  readonly ordered = computed(() => [
    ...this.pending(),
    ...this.commands().filter((c) => c.status !== 'EN_ATTENTE_APPROBATION'),
  ]);

  ngOnInit(): void {
    // Pas de minuterie : la liste se lit à l'ouverture de la carte, après chaque geste et sur « Actualiser ».
    this.reload();
  }

  reload(): void {
    this.service.list(this.hostId()).subscribe({
      next: (list) => this.commands.set(list),
      error: () => {
        // La carte du poste ne doit pas se casser pour une liste illisible : elle reste telle quelle.
      },
    });
  }

  toggle(): void {
    this.expanded.update((open) => !open);
  }

  label(status: HostCommandStatus): string {
    return HOST_COMMAND_STATUS_LABELS[status] ?? status;
  }

  tone(c: HostCommand): 'ok' | 'ko' | 'wait' | 'neutral' {
    if (c.status === 'FAITE') {
      return c.exitCode === 0 ? 'ok' : 'ko';
    }
    if (c.status === 'ECHEC' || c.status === 'REFUSEE') {
      return 'ko';
    }
    if (c.status === 'EN_ATTENTE_APPROBATION' || c.status === 'EN_ATTENTE' || c.status === 'EN_COURS') {
      return 'wait';
    }
    return 'neutral';
  }

  approve(c: HostCommand): void {
    this.dialog
      .open<ConfirmDialogComponent, ConfirmDialogData, boolean>(ConfirmDialogComponent, {
        data: {
          title: 'Exécuter cette commande sur le poste ?',
          message: `Demandée par ${c.clientLabel ?? c.origin}${c.shell ? ' (' + c.shell + ')' : ''} : ${c.command}`,
          confirmLabel: 'Approuver',
        },
        width: '520px',
        maxWidth: '95vw',
      })
      .afterClosed()
      .subscribe((ok) => {
        if (ok) {
          this.act(c, this.service.approve(this.hostId(), c.id), 'Commande approuvée : elle part au poste.');
        }
      });
  }

  deny(c: HostCommand): void {
    this.act(c, this.service.deny(this.hostId(), c.id), 'Commande refusée.');
  }

  cancel(c: HostCommand): void {
    this.act(c, this.service.cancel(this.hostId(), c.id), 'Commande annulée.');
  }

  toggleOutput(c: HostCommand): void {
    if (this.openId() === c.id) {
      this.openId.set(null);
      return;
    }
    this.openId.set(c.id);
    this.output.set(null);
    this.service.get(this.hostId(), c.id).subscribe({
      next: (full) => this.output.set(full.output && full.output.length > 0 ? full.output : '(aucune sortie)'),
      error: () => this.output.set('La sortie n\'a pas pu être lue.'),
    });
  }

  private act(c: HostCommand, call: ReturnType<HostCommandsService['approve']>, done: string): void {
    this.busy.set(c.id);
    call.subscribe({
      next: () => {
        this.busy.set(null);
        this.snackBar.open(done, 'Fermer', { duration: 4000 });
        this.reload();
      },
      error: (err: HttpErrorResponse) => {
        this.busy.set(null);
        this.snackBar.open(err.error?.message ?? 'Action impossible.', 'Fermer', { duration: 5000 });
        this.reload();
      },
    });
  }
}
