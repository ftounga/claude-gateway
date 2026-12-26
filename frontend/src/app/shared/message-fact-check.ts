/**
 * **Le contrôle des faits d'une réponse** (F-304), tel que la passerelle le range dans le relevé du tour
 * (`terminal.factCheck`) et l'émet à la fin du flux : par bloc message/mail, les faits non relus, les faits relus
 * avec leur source, et le message déjà envoyé que le bloc repropose.
 */
export interface MessageFactCheck {
  /** Rang du bloc parmi les blocs mail/message de la réponse (même repère que « Marquer envoyé »). */
  index: number;
  unverified: { label: string; text: string }[];
  verified: { text: string; source: string; atLabel: string | null }[];
  alreadySent: { title: string | null; atLabel: string | null; terminal?: string } | null;
  /** F-312 / SF-312-02 — relance dont la réponse est arrivée, ou n'a pas été cherchée. */
  followUp?: { state: 'REPONDU' | 'NON_LU'; atLabel: string | null; terminal: string | null };
  /** F-312 / SF-312-03 — la phrase qui conclut sans seconde voie ni témoin. */
  singleFinding?: string;
}

function record(value: unknown): Record<string, unknown> | null {
  return typeof value === 'object' && value !== null && !Array.isArray(value) ? (value as Record<string, unknown>) : null;
}

function text(value: unknown): string | null {
  return typeof value === 'string' && value.trim().length > 0 ? value : null;
}

function records(value: unknown): Record<string, unknown>[] {
  return Array.isArray(value) ? value.map(record).filter((r) => r !== null) : [];
}

/** Lecture tolérante : ce qui est absent ou mal formé est ignoré, jamais d'erreur. */
export function normalizeFactChecks(raw: unknown): MessageFactCheck[] {
  return records(record(raw)?.['blocks'])
    .filter((block) => typeof block['index'] === 'number')
    .map((block) => {
      const sent = record(block['alreadySent']);
      const sentTerminal = text(sent?.['terminal']);
      const followUp = record(block['followUp']);
      const state = followUp?.['state'];
      const singleFinding = text(block['singleFinding']);
      return {
        index: block['index'] as number,
        unverified: records(block['unverified'])
          .filter((fact) => text(fact['text']))
          .map((fact) => ({ label: text(fact['label']) ?? 'fait', text: fact['text'] as string })),
        verified: records(block['verified'])
          .filter((fact) => text(fact['text']))
          .map((fact) => ({
            text: fact['text'] as string,
            source: text(fact['source']) ?? 'présent dans l’échange',
            atLabel: text(fact['atLabel']),
          })),
        alreadySent: sent
          ? {
              title: text(sent['title']),
              atLabel: text(sent['atLabel']),
              ...(sentTerminal ? { terminal: sentTerminal } : {}),
            }
          : null,
        ...(followUp && (state === 'REPONDU' || state === 'NON_LU')
          ? { followUp: { state, atLabel: text(followUp['atLabel']), terminal: text(followUp['terminal']) } }
          : {}),
        ...(singleFinding ? { singleFinding } : {}),
      };
    });
}
