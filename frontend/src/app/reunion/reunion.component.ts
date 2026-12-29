import { DatePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit, computed, effect, inject, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatButtonToggleModule } from '@angular/material/button-toggle';
import { MatCardModule } from '@angular/material/card';
import { MatCheckboxModule } from '@angular/material/checkbox';
import { MatDialog } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatSelectModule } from '@angular/material/select';
import { MatSnackBar } from '@angular/material/snack-bar';
import { Router, RouterLink } from '@angular/router';
import { TimeoutError, forkJoin } from 'rxjs';

import { ConfirmDialogComponent, ConfirmDialogData } from '../chat/confirm-dialog/confirm-dialog.component';
import { AuthService } from '../core/services/auth.service';
import {
  AnswerSource, BriefRun, MeetingBrief, MeetingSubject, ReunionService,
} from '../core/services/reunion.service';
import { formatEuros } from '../shared/euros';
import { httpErrorMessage } from '../shared/http-error.util';
import { MarkdownPipe } from '../shared/markdown.pipe';
import { RADAR_DRAFT_STATE } from '../shared/radar-draft';
import {
  EMPTY_NOTEBOOK, Exchange, MAX_NOTES_CHARS, MeetingNotebook, readNotebook, reportDraft, writeNotebook,
} from './meeting-notebook';

type Tab = 'repondre' | 'fiches' | 'notes';

/** L'heure proposée tant que rien n'est programmé. */
export const DEFAULT_RUN_TIME = '07:30';
/** Pendant une préparation, l'état des sujets est relu à ce rythme. */
export const POLL_MS = 15_000;

/**
 * **Le mode réunion** (F-306 / SF-306-03) : plein écran, conçu pour 390 px. **Répondre** : une question, une réponse
 * courte et datée. **Fiches** : les sujets du matin, à cocher, préparer et lire. **Notes** : le carnet de la réunion,
 * gardé sur l'appareil, puis déposé en brouillon dans le terminal du sujet. Aucun son, aucun micro.
 */
@Component({
  selector: 'app-reunion',
  imports: [
    DatePipe, MarkdownPipe, MatButtonModule, MatButtonToggleModule, MatCardModule, MatCheckboxModule, MatFormFieldModule,
    MatIconModule, MatInputModule, MatProgressBarModule, MatSelectModule, RouterLink,
  ],
  templateUrl: './reunion.component.html',
  styleUrl: './reunion.component.scss',
})
export class ReunionComponent implements OnInit {
  private readonly service = inject(ReunionService);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly snackBar = inject(MatSnackBar);
  private readonly dialog = inject(MatDialog);

  readonly maxNotes = MAX_NOTES_CHARS;

  readonly tab = signal<Tab>('repondre');
  readonly loading = signal(true);
  readonly loadError = signal<string | null>(null);
  readonly subjects = signal<MeetingSubject[]>([]);
  readonly briefs = signal<MeetingBrief[]>([]);

  readonly checked = signal<ReadonlySet<string>>(new Set());
  readonly runTime = signal(DEFAULT_RUN_TIME);
  readonly saving = signal(false);
  readonly opened = signal<string | null>(null);

  readonly question = signal('');
  /** La question en route, affichée pendant l'attente. */
  readonly asking = signal<string | null>(null);
  readonly askError = signal<string | null>(null);

  readonly notebook = signal<MeetingNotebook>(EMPTY_NOTEBOOK);
  readonly storageFailed = signal(false);

  /** Le sujet de la réunion, s'il existe encore. */
  readonly subject = computed(() => this.subjects().find((s) => s.workspaceId === this.notebook().subjectId) ?? null);
  /** Les plus récentes d'abord : la dernière réponse reste juste sous la saisie, clavier ouvert. */
  readonly answers = computed(() => [...this.notebook().exchanges].reverse());
  readonly preparing = computed(() => this.subjects().some((s) => s.lastRun?.status === 'RUNNING'));
  readonly scheduledCount = computed(() => this.subjects().filter((s) => s.scheduled).length);
  /** Les cases ou l'heure diffèrent de ce qui est programmé. */
  readonly scheduleDirty = computed(() => {
    const checked = this.checked();
    return this.subjects().some((s) => s.scheduled !== checked.has(s.workspaceId)
      || (s.scheduled && s.runTime !== this.runTime()));
  });
  readonly notebookEmpty = computed(() => !this.notebook().notes.trim() && !this.notebook().exchanges.length);

  constructor() {
    // Une minuterie seulement pendant une préparation : le reste du temps, l'écran ne demande rien.
    effect((onCleanup) => {
      if (!this.preparing()) {
        return;
      }
      const timer = setInterval(() => {
        if (document.visibilityState !== 'hidden') {
          this.refresh();
        }
      }, POLL_MS);
      onCleanup(() => clearInterval(timer));
    });
  }

  ngOnInit(): void {
    this.notebook.set(readNotebook(this.userId(), localStorage));
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.loadError.set(null);
    forkJoin({ subjects: this.service.subjects(), briefs: this.service.briefs() }).subscribe({
      next: ({ subjects, briefs }) => {
        this.briefs.set(briefs);
        this.adoptSchedule(subjects);
        this.loading.set(false);
      },
      error: (err: unknown) => {
        this.loadError.set(err instanceof HttpErrorResponse && err.status === 403
          ? 'Le mode réunion s’ouvre avec le droit d’Atelier.'
          : httpErrorMessage(err, 'Les fiches n’ont pas pu être lues.'));
        this.loading.set(false);
      },
    });
  }

  /** Relecture silencieuse pendant une préparation : les cases en cours de modification ne bougent pas. */
  private refresh(): void {
    forkJoin({ subjects: this.service.subjects(), briefs: this.service.briefs() }).subscribe({
      next: ({ subjects, briefs }) => {
        this.subjects.set(subjects);
        this.briefs.set(briefs);
      },
      error: () => undefined, // la prochaine relecture réessaiera
    });
  }

  private adoptSchedule(subjects: MeetingSubject[]): void {
    this.subjects.set(subjects);
    const scheduled = subjects.filter((s) => s.scheduled);
    this.checked.set(new Set(scheduled.map((s) => s.workspaceId)));
    this.runTime.set(scheduled[0]?.runTime ?? DEFAULT_RUN_TIME);
  }

  // --- Fiches ---------------------------------------------------------------------------------------------------

  toggle(subject: MeetingSubject, on: boolean): void {
    const next = new Set(this.checked());
    if (on) {
      next.add(subject.workspaceId);
    } else {
      next.delete(subject.workspaceId);
    }
    this.checked.set(next);
  }

  saveSchedule(): void {
    this.saving.set(true);
    this.service.schedule([...this.checked()], this.runTime() || DEFAULT_RUN_TIME).subscribe({
      next: (subjects) => {
        this.adoptSchedule(subjects);
        this.saving.set(false);
        const count = this.scheduledCount();
        this.say(count ? `${count} fiche(s) chaque matin de semaine à ${this.runTime()}.` : 'Plus aucune fiche programmée.',
          'snack-success');
      },
      error: (err: unknown) => {
        this.saving.set(false);
        this.say(httpErrorMessage(err, 'La programmation n’a pas été enregistrée.'), 'snack-error');
      },
    });
  }

  prepare(ids: string[]): void {
    if (!ids.length || this.saving()) {
      return;
    }
    this.saving.set(true);
    this.service.prepare(ids).subscribe({
      next: (results) => {
        this.saving.set(false);
        const refused = results.filter((r) => !r.started);
        if (refused.length) {
          this.say(refused.map((r) => `${r.subjectName} : ${r.message}`).join(' '), 'snack-error', 8000);
        } else {
          this.say('Préparation lancée. Comptez quelques minutes.', 'snack-info');
        }
        this.refresh();
      },
      error: (err: unknown) => {
        this.saving.set(false);
        this.say(httpErrorMessage(err, 'La préparation n’a pas démarré.'), 'snack-error');
      },
    });
  }

  prepareChecked(): void {
    this.prepare([...this.checked()]);
  }

  briefOf(subject: MeetingSubject): MeetingBrief | null {
    return this.briefs().find((b) => b.workspaceId === subject.workspaceId) ?? null;
  }

  toggleBrief(subject: MeetingSubject): void {
    this.opened.set(this.opened() === subject.workspaceId ? null : subject.workspaceId);
  }

  /** Ce que la dernière préparation a de notable ; vide quand la fiche suffit. */
  runLabel(subject: MeetingSubject): string {
    const run = subject.lastRun;
    if (!run) {
      return '';
    }
    const labels: Record<BriefRun['status'], string> = {
      RUNNING: 'Préparation en cours…',
      DONE: this.briefMissing(subject, run) ? 'Dernière préparation terminée sans fiche : ouvrez le terminal du sujet.' : '',
      INCOMPLETE: 'Dernière préparation incomplète (plafond atteint).',
      FAILED: 'Dernière préparation en échec.',
      INTERRUPTED: 'Dernière préparation interrompue.',
      MISSED_OFFLINE: 'Poste hors ligne à l’heure dite : la fiche partira à son retour.',
      SKIPPED_BUDGET: 'Budget du mois atteint : fiche non préparée.',
    };
    return labels[run.status] ?? '';
  }

  private briefMissing(subject: MeetingSubject, run: BriefRun): boolean {
    return !subject.lastBrief
      || (!!run.startedAt && new Date(subject.lastBrief.producedAt) < new Date(run.startedAt));
  }

  // --- Répondre -------------------------------------------------------------------------------------------------

  chooseSubject(id: string | null): void {
    this.update({ subjectId: id });
  }

  onKey(event: KeyboardEvent): void {
    if (event.key === 'Enter' && (event.ctrlKey || event.metaKey)) {
      event.preventDefault();
      this.ask();
    }
  }

  ask(): void {
    const question = this.question().trim();
    if (!question || this.asking() !== null) {
      return;
    }
    this.asking.set(question);
    this.askError.set(null);
    this.question.set('');
    this.service.ask(question, this.subject()?.workspaceId ?? null).subscribe({
      next: (answer) => {
        this.asking.set(null);
        const exchange: Exchange = {
          question,
          answer: answer.answer,
          found: answer.found,
          askedAt: answer.askedAt,
          notices: answer.notices,
          origin: answer.sources.map((s) => this.sourceLabel(s)).join(' ; '),
          costEur: answer.costEur,
        };
        this.update({ exchanges: [...this.notebook().exchanges, exchange] });
      },
      error: (err: unknown) => {
        this.asking.set(null);
        // La question revient dans la saisie, sauf si une autre y est déjà en cours d'écriture.
        if (!this.question().trim()) {
          this.question.set(question);
        }
        this.askError.set(err instanceof TimeoutError
          ? 'Pas de réponse : le réseau est lent. Ouvrez la fiche, ou réessayez.'
          : httpErrorMessage(err, 'Pas de réponse. Ouvrez la fiche, ou réessayez.'));
      },
    });
  }

  private sourceLabel(source: AnswerSource): string {
    if (source.kind === 'AUCUNE' || !source.at) {
      return `${source.subjectName} · rien à lire`;
    }
    const at = new Date(source.at);
    const when = `${at.toLocaleDateString('fr-FR', { day: '2-digit', month: '2-digit' })} à `
      + at.toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' });
    return `${source.subjectName} · ${source.kind === 'FICHE' ? 'fiche du' : 'STATE.md lu le'} ${when}`;
  }

  /** Une réponse coûte souvent moins d'un centime : le dire plutôt qu'écrire « 0,00 € ». */
  cost(amount: number | null): string {
    if (amount === null) {
      return '';
    }
    return amount > 0 && amount < 0.01 ? 'moins de 0,01 €' : formatEuros(amount);
  }

  // --- Notes ----------------------------------------------------------------------------------------------------

  setNotes(notes: string): void {
    this.update({ notes });
  }

  /** Le carnet part en brouillon dans le terminal du sujet, **sans être envoyé** ; il reste ici tant qu'on n'efface pas. */
  prepareReport(): void {
    const subject = this.subject();
    if (!subject || this.notebookEmpty()) {
      return;
    }
    void this.router.navigate(['/atelier', subject.workspaceId], {
      state: { [RADAR_DRAFT_STATE]: reportDraft(subject.name, this.notebook(), new Date()) },
    });
  }

  newMeeting(): void {
    const data: ConfirmDialogData = {
      title: 'Nouvelle réunion ?',
      message: 'Les notes et les questions de cette réunion seront effacées de cet appareil.',
      confirmLabel: 'Effacer',
    };
    this.dialog.open(ConfirmDialogComponent, { data }).afterClosed().subscribe((confirmed) => {
      if (confirmed) {
        this.store({ ...EMPTY_NOTEBOOK, subjectId: this.notebook().subjectId });
        this.askError.set(null);
      }
    });
  }

  private update(change: Partial<MeetingNotebook>): void {
    const next = { ...this.notebook(), ...change };
    if (!next.startedAt && (next.notes.trim() || next.exchanges.length)) {
      next.startedAt = new Date().toISOString();
    }
    this.store(next);
  }

  private store(next: MeetingNotebook): void {
    this.notebook.set(next);
    this.storageFailed.set(!writeNotebook(this.userId(), next, localStorage));
  }

  private userId(): string {
    return this.auth.userId() ?? 'anonyme';
  }

  private say(message: string, panelClass: string, duration = 4000): void {
    this.snackBar.open(message, 'Fermer', { duration, panelClass });
  }
}
