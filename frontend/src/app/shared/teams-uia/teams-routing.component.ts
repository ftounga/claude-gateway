import { Component, OnDestroy, computed, effect, inject, input, output, signal, untracked } from '@angular/core';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCheckboxModule } from '@angular/material/checkbox';
import { MatIconModule } from '@angular/material/icon';
import { MatSelectModule } from '@angular/material/select';
import { MatSnackBar } from '@angular/material/snack-bar';

import {
  TeamsRoutingProcess,
  TeamsRoutingProposal,
  TeamsRoutingSettings,
  TeamsRoutingView,
  TeamsUiaService,
} from '../../core/services/teams-uia.service';
import { httpErrorMessage } from '../http-error.util';

/** La valeur « À ranger » du sélecteur (une chaîne : `mat-select` compare par égalité stricte). */
export const UNFILED = '__a_ranger__';

/**
 * **Ventiler Teams vers les sujets** (F-300 / SF-300-03) — dans le terminal du poste, après le relevé des non lues :
 * « conversation → sujet proposé (source, indice) → [changer] », « Valider la ventilation », puis où chaque
 * conversation a été déposée ; « Traiter » lance un agent par sujet (SF-300-04) et montre son état et le compte rendu.
 */
@Component({
  selector: 'app-teams-routing',
  imports: [RouterLink, MatButtonModule, MatCheckboxModule, MatIconModule, MatSelectModule],
  templateUrl: './teams-routing.component.html',
  styleUrls: ['./teams-preview.component.scss', './teams-routing.component.scss'],
})
export class TeamsRoutingComponent implements OnDestroy {
  private readonly teamsUia = inject(TeamsUiaService);
  private readonly snackBar = inject(MatSnackBar);

  /** Le terminal du poste. */
  readonly workspaceId = input.required<string>();
  /** Le relevé des non lues à ventiler. */
  readonly collectionId = input.required<string>();
  /** Fermé : `true` si quelque chose a été déposé (le relevé du terminal du poste peut être annulé). */
  readonly closed = output<boolean>();
  readonly openSubject = output<string>();

  readonly unfiled = UNFILED;
  readonly view = signal<TeamsRoutingView | null>(null);
  readonly settings = signal<TeamsRoutingSettings>({ direct: false, autoProcess: false });
  /** Le choix courant de chaque proposition (identifiant du sujet, ou {@link UNFILED}). */
  readonly choices = signal<Record<string, string>>({});
  readonly busy = signal(false);
  readonly process = signal<TeamsRoutingProcess | null>(null);
  private poll: ReturnType<typeof setInterval> | null = null;

  /** Les lignes à envoyer : non décidées, ou décidées autrement que le choix courant. */
  readonly pendingChoices = computed(() => {
    const v = this.view();
    if (!v) {
      return [];
    }
    return v.proposals
      .filter((p) => p.decision === null || this.currentOf(p) !== this.decidedOf(p))
      .map((p) => {
        const c = this.choices()[p.id];
        return { proposalId: p.id, workspaceId: c === UNFILED ? null : c };
      });
  });
  /** Quelque chose a été décidé : on est passé au résultat. */
  readonly decided = computed(() => (this.view()?.proposals ?? []).some((p) => p.decision !== null));
  /** Les sujets où une carte attend (pour « Traiter »). */
  readonly toProcess = computed(() => new Set((this.view()?.proposals ?? [])
    .filter((p) => p.deposited && p.finalSubject).map((p) => p.finalSubject!.id)).size);

  constructor() {
    effect(() => {
      const id = this.workspaceId();
      const collection = this.collectionId();
      untracked(() => this.load(id, collection));
    });
  }

  ngOnDestroy(): void {
    this.stopPoll();
  }

  private load(id: string, collection: string): void {
    this.busy.set(true);
    this.teamsUia.routingSettings(id).subscribe({
      next: (settings) => {
        this.settings.set(settings);
        const read = settings.direct ? this.teamsUia.directRouting(id, collection)
          : this.teamsUia.routing(id, collection);
        read.subscribe({
          next: (view) => this.show(view),
          error: (err: unknown) => this.fail(err, 'Les propositions de ventilation n’ont pas pu être lues.', true),
        });
      },
      error: (err: unknown) => this.fail(err, 'Les propositions de ventilation n’ont pas pu être lues.', true),
    });
  }

  private show(view: TeamsRoutingView): void {
    this.busy.set(false);
    this.view.set(view);
    const choices: Record<string, string> = {};
    for (const p of view.proposals) {
      choices[p.id] = this.decidedOf(p) ?? p.proposed?.id ?? UNFILED;
    }
    this.choices.set(choices);
  }

  private fail(err: unknown, fallback: string, close = false): void {
    this.busy.set(false);
    this.snackBar.open(httpErrorMessage(err, fallback), 'Fermer', { duration: 6000 });
    if (close) {
      this.closed.emit(false);
    }
  }

  /** Le choix courant d'une ligne. */
  currentOf(p: TeamsRoutingProposal): string {
    return this.choices()[p.id] ?? UNFILED;
  }

  /** Le choix déjà enregistré d'une ligne, `null` si elle n'est pas décidée. */
  decidedOf(p: TeamsRoutingProposal): string | null {
    return p.decision === null ? null : (p.finalSubject?.id ?? UNFILED);
  }

  choose(p: TeamsRoutingProposal, value: string): void {
    this.choices.update((c) => ({ ...c, [p.id]: value }));
  }

  sourceLabel(p: TeamsRoutingProposal): string {
    switch (p.source) {
      case 'MEMOIRE': return 'mémoire';
      case 'TICKETS': return 'tickets';
      case 'AGENT': return 'analyse';
      default: return 'aucune';
    }
  }

  /** Ce que la ligne est devenue, une fois décidée. */
  outcomeOf(p: TeamsRoutingProposal): string | null {
    if (p.decision === null) {
      return null;
    }
    if (!p.finalSubject) {
      return p.deposited ? 'à ranger : carte en attente ici' : 'à ranger';
    }
    return p.deposited ? `déposée dans « ${p.finalSubject.name} »` : `rien de nouveau pour « ${p.finalSubject.name} »`;
  }

  validate(): void {
    const choices = this.pendingChoices();
    if (choices.length === 0 || this.busy()) {
      return;
    }
    this.busy.set(true);
    this.teamsUia.decideRouting(this.workspaceId(), this.collectionId(), choices).subscribe({
      next: (view) => this.show(view),
      error: (err: unknown) => this.fail(err, 'La ventilation n’a pas pu être enregistrée.'),
    });
  }

  toggleDirect(direct: boolean): void {
    const next = { ...this.settings(), direct };
    this.teamsUia.saveRoutingSettings(this.workspaceId(), next).subscribe({
      next: (saved) => this.settings.set(saved),
      error: (err: unknown) => this.fail(err, 'Le réglage n’a pas pu être enregistré.'),
    });
  }

  startProcess(): void {
    if (this.busy()) {
      return;
    }
    this.busy.set(true);
    this.teamsUia.processRouting(this.workspaceId(), this.collectionId()).subscribe({
      next: (state) => {
        this.busy.set(false);
        this.process.set(state);
        this.startPoll();
      },
      error: (err: unknown) => this.fail(err, 'Le traitement n’a pas pu démarrer.'),
    });
  }

  private startPoll(): void {
    this.stopPoll();
    this.poll = setInterval(() => {
      this.teamsUia.routingProcess(this.workspaceId(), this.collectionId()).subscribe({
        next: (state) => {
          this.process.set(state);
          if (!state.running) {
            this.stopPoll();
          }
        },
        error: () => this.stopPoll(),
      });
    }, 3000);
  }

  private stopPoll(): void {
    if (this.poll !== null) {
      clearInterval(this.poll);
      this.poll = null;
    }
  }

  statusLabel(status: string): string {
    switch (status) {
      case 'EN_COURS': return 'en cours';
      case 'FAIT': return 'fait';
      case 'INCOMPLET': return 'incomplet';
      default: return 'en attente';
    }
  }

  close(): void {
    this.stopPoll();
    this.closed.emit(this.decided());
  }

  onKeydown(event: KeyboardEvent): void {
    if (event.key === 'Escape') {
      event.preventDefault();
      event.stopPropagation();
      this.close();
      return;
    }
    if (event.key === 'Enter' && !event.shiftKey && this.pendingChoices().length > 0
        && !(event.target instanceof HTMLElement && event.target.closest('mat-select'))) {
      event.preventDefault();
      this.validate();
    }
  }
}
