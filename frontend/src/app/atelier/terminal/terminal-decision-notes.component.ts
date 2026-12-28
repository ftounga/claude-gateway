import { Component, computed, input } from '@angular/core';
import { MatIconModule } from '@angular/material/icon';

import { DecisionNoteView } from '../../core/models/decision-notes.models';

/** Le sujet d'une note ; la passerelle rend un nom vide quand il n'existe plus. */
const subjectOf = (note: DecisionNoteView) => note.subject || 'un sujet retiré';

/** « Noté dans waf : le blocage est activé, remplace « partiel » ». */
export function noteLine(note: DecisionNoteView): string {
  const where = subjectOf(note);
  const text = /[.!?…]$/.test(note.text) ? note.text : `${note.text}.`;
  const reason = note.reason ? ` (${note.reason})` : '';
  const lead = note.status === 'ECRITE' ? `Noté dans ${where}`
    : note.status === 'A_ECRIRE' ? `À noter dans ${where}${reason}` : `Non noté dans ${where}${reason}`;
  return `${lead} : ${text}${note.oldValue ? ` Remplace « ${note.oldValue} ».` : ''}`
    + (note.doubtful ? ' Sujet à confirmer.' : '');
}

/** « 3 notes rangées : waf, alarm4tech · 1 en attente (poste hors ligne) ». */
export function notesSummary(notes: DecisionNoteView[]): string {
  const of = (status: DecisionNoteView['status']) => notes.filter((n) => n.status === status);
  const parts: string[] = [];
  const written = of('ECRITE');
  if (written.length) {
    const subjects = [...new Set(written.map(subjectOf))].join(', ');
    parts.push(`${written.length} note${written.length > 1 ? 's rangées' : ' rangée'} : ${subjects}`);
  }
  const waiting = of('A_ECRIRE');
  if (waiting.length) {
    const reason = waiting.find((n) => n.reason)?.reason;
    parts.push(`${waiting.length} en attente${reason ? ` (${reason})` : ''}`);
  }
  const refused = of('NON_ECRITE').length;
  if (refused) {
    parts.push(`${refused} non écrite${refused > 1 ? 's' : ''}`);
  }
  return parts.join(' · ');
}

/**
 * **Ce qui a été noté, et où** (F-311 / SF-311-04) : une ligne discrète sous la réponse. Aucun geste demandé ; ce que
 * l'agent avait déjà écrit lui-même ne s'affiche pas.
 */
@Component({
  selector: 'app-terminal-decision-notes',
  standalone: true,
  imports: [MatIconModule],
  template: `
    @if (shown().length === 1) {
      <p class="dn"><mat-icon aria-hidden="true">{{ icon() }}</mat-icon><span>{{ line(shown()[0]) }}</span></p>
    } @else if (shown().length > 1) {
      <details class="dn-more">
        <summary class="dn"><mat-icon aria-hidden="true">{{ icon() }}</mat-icon><span>{{ summary() }}</span></summary>
        <ul>
          @for (note of shown(); track note.id) {
            <li>{{ line(note) }}</li>
          }
        </ul>
      </details>
    }
    @if (stale(); as text) {
      <p class="dn dn--check"><mat-icon aria-hidden="true">rule</mat-icon><span>{{ text }}</span></p>
    }
  `,
  styles: `
    :host { display: block; font: 400 12px/1.5 'Inter', sans-serif; }
    .dn { display: flex; align-items: flex-start; gap: 8px; margin: 4px 0 0; opacity: .8; overflow-wrap: anywhere; }
    .dn--check { opacity: 1; }
    .dn span { min-width: 0; }
    .dn mat-icon { flex: none; width: 16px; height: 16px; font-size: 16px; line-height: 16px; }
    summary.dn { cursor: pointer; }
    summary.dn:focus-visible { outline: 2px solid var(--cg-accent); outline-offset: 2px; }
    ul { margin: 4px 0 0; padding-left: 40px; }
    li { margin: 4px 0; overflow-wrap: anywhere; }
  `,
})
export class TerminalDecisionNotesComponent {
  readonly notes = input.required<DecisionNoteView[]>();
  readonly shown = computed(() => this.notes().filter((n) => n.status !== 'DEJA_NOTEE'));
  readonly summary = computed(() => notesSummary(this.shown()));
  readonly icon = computed(() => (this.shown().every((n) => n.status === 'ECRITE') ? 'bookmark_added'
    : this.shown().some((n) => n.status === 'A_ECRIRE') ? 'schedule' : 'info'));
  readonly stale = computed(() => {
    const files = [...new Set(this.notes().flatMap((n) => n.staleDeliverables ?? []))];
    return files.length
      ? `À vérifier : ${files.join(', ')} ${files.length > 1 ? 'portent' : 'porte'} encore l'ancienne valeur.` : null;
  });
  readonly line = noteLine;
}
