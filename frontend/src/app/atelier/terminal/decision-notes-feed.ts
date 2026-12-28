import { Injectable, OnDestroy, inject, signal } from '@angular/core';

import { DecisionNoteView } from '../../core/models/decision-notes.models';
import { DecisionNotesService } from '../../core/services/decision-notes.service';

/**
 * **Les décisions relevées du terminal ouvert** (F-311 / SF-311-04), par réponse. Le relevé et l'écriture se font
 * après le tour : on relit quelques fois après sa fin, puis de loin en loin tant qu'une note attend.
 */
@Injectable()
export class DecisionNotesFeed implements OnDestroy {
  static readonly AFTER_TURN_MS = [15_000, 45_000, 120_000, 300_000];
  static readonly WAITING_MS = 300_000;

  private readonly service = inject(DecisionNotesService);
  private readonly byMessage = signal<Record<string, DecisionNoteView[]>>({});
  private workspaceId: string | null = null;
  private timers: ReturnType<typeof setTimeout>[] = [];
  private waitingTimer?: ReturnType<typeof setTimeout>;

  of(messageId: string): DecisionNoteView[] {
    return this.byMessage()[messageId] ?? [];
  }

  open(workspaceId: string | null): void {
    this.stop();
    this.workspaceId = workspaceId;
    this.byMessage.set({});
    this.refresh();
  }

  turnEnded(): void {
    this.stop();
    this.timers = DecisionNotesFeed.AFTER_TURN_MS.map((ms) => setTimeout(() => this.refresh(), ms));
  }

  ngOnDestroy(): void {
    this.stop();
    this.workspaceId = null;
  }

  private refresh(): void {
    const workspaceId = this.workspaceId;
    if (!workspaceId) {
      return;
    }
    this.service.list(workspaceId).subscribe({
      next: (notes) => {
        if (this.workspaceId !== workspaceId) {
          return;
        }
        const next: Record<string, DecisionNoteView[]> = {};
        for (const note of notes ?? []) {
          (next[note.messageId] ??= []).push(note);
        }
        this.byMessage.set(next);
        this.watchWaiting((notes ?? []).some((n) => n.status === 'A_ECRIRE'));
      },
      // Une ligne d'information : sans réponse, l'écran garde ce qu'il sait.
      error: () => this.watchWaiting(Object.values(this.byMessage()).flat().some((n) => n.status === 'A_ECRIRE')),
    });
  }

  private watchWaiting(waiting: boolean): void {
    clearTimeout(this.waitingTimer);
    this.waitingTimer = waiting
      ? setTimeout(() => (document.hidden ? this.watchWaiting(true) : this.refresh()), DecisionNotesFeed.WAITING_MS)
      : undefined;
  }

  private stop(): void {
    this.timers.forEach(clearTimeout);
    this.timers = [];
    clearTimeout(this.waitingTimer);
    this.waitingTimer = undefined;
  }
}
