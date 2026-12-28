import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';

import { MessageReviewState, MessageReviews } from '../../core/models/message-reviews.models';
import { MessageReviewDialogComponent, MessageReviewDialogData } from './message-review-dialog.component';

/** Un geste d'envoi, et le libellé qui permet de passer outre. */
export type SendGesture = 'copy' | 'mark' | 'deposit';

const PROCEED: Record<SendGesture, string> = {
  copy: 'Copier quand même',
  mark: 'Marquer envoyé quand même',
  deposit: 'Déposer quand même',
};

/**
 * **La garde des gestes d'envoi** (F-313 / SF-313-02), partagée par toutes les surfaces qui copient, marquent ou
 * déposent un message. En observation, ou sans constat, le geste part tout de suite. Une panne de lecture ne retient
 * jamais un geste.
 */
@Injectable({ providedIn: 'root' })
export class MessageReviewGate {
  /** Entre deux lectures tant qu'une relecture est en cours. */
  static readonly POLL_MS = 5_000;
  /** Deux minutes : au-delà, on n'attend plus. */
  static readonly MAX_POLLS = 24;

  private readonly http = inject(HttpClient);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);

  /** Par terminal : plusieurs peuvent être ouverts côte à côte. */
  private readonly states = new Map<string, Map<string, MessageReviewState>>();
  private readonly timers = new Map<string, ReturnType<typeof setTimeout>>();
  private readonly watches = new Map<string, number>();
  private readonly overridden = new Set<string>();
  /** Les gestes faits pendant la relecture, ou avant de la savoir lancée : un constat tardif est dit. */
  private readonly actedEarly = new Set<string>();

  /** Lit l'état du terminal, puis le relit tant qu'une relecture est en cours (deux minutes au plus). */
  follow(workspaceId: string): void {
    clearTimeout(this.timers.get(workspaceId));
    this.timers.delete(workspaceId);
    const watch = (this.watches.get(workspaceId) ?? 0) + 1;
    this.watches.set(workspaceId, watch);
    this.read(workspaceId, watch, 0);
  }

  /** Exécute `proceed`, après confirmation si le relecteur a signalé ce bloc. */
  run(messageId: string, blockIndex: number, gesture: SendGesture, proceed: () => void): void {
    const key = `${messageId}#${blockIndex}`;
    const state = this.stateOf(key);
    if (!state || state.findings.length === 0 || this.overridden.has(key)) {
      if (!state || state.pending) {
        this.actedEarly.add(key);
      }
      proceed();
      return;
    }
    this.open(state, PROCEED[gesture]).afterClosed().subscribe((goOn) => {
      if (goOn === true) {
        this.overridden.add(key);
        proceed();
      }
    });
  }

  private read(workspaceId: string, watch: number, count: number): void {
    this.http.get<MessageReviews>(`/api/workspaces/${workspaceId}/messages/reviews`).subscribe({
      next: (answer) => {
        if (watch !== this.watches.get(workspaceId)) {
          return;
        }
        const reviews = answer?.active ? (answer.reviews ?? []) : [];
        this.states.set(workspaceId,
          new Map(reviews.map((review) => [`${review.messageId}#${review.blockIndex}`, review])));
        this.tellLateFindings(answer?.active === true && count === 0);
        // La première lecture peut précéder l'inscription de la relecture : une seconde suit toujours.
        const goOn = answer?.active && (count === 0 || reviews.some((review) => review.pending));
        if (goOn && count < MessageReviewGate.MAX_POLLS) {
          this.timers.set(workspaceId,
            setTimeout(() => this.read(workspaceId, watch, count + 1), MessageReviewGate.POLL_MS));
        }
      },
      error: () => {
        // Sans l'état, les gestes restent ceux d'avant : le relecteur ne retient jamais un message.
      },
    });
  }

  /** `mayComeLater` : une relecture encore inconnue peut apparaître à la lecture suivante. */
  private tellLateFindings(mayComeLater: boolean): void {
    for (const key of [...this.actedEarly]) {
      const state = this.stateOf(key);
      if (state?.pending || (!state && mayComeLater)) {
        continue;
      }
      this.actedEarly.delete(key);
      if (state && state.findings.length > 0) {
        this.snackBar.open('Le relecteur signale un problème dans un message déjà utilisé.', 'Voir', { duration: 15_000 })
          .onAction().subscribe(() => this.open(state, null));
      }
    }
  }

  private open(state: MessageReviewState, proceedLabel: string | null) {
    return this.dialog.open<MessageReviewDialogComponent, MessageReviewDialogData, boolean>(
      MessageReviewDialogComponent, { data: { findings: state.findings, proceedLabel }, width: '560px', maxWidth: '95vw' });
  }

  private stateOf(key: string): MessageReviewState | undefined {
    for (const states of this.states.values()) {
      const state = states.get(key);
      if (state) {
        return state;
      }
    }
    return undefined;
  }
}
