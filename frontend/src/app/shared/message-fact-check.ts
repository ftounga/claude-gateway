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
  /** Les totaux du bloc et leur relevé daté (F-314) ; absent d'une réponse antérieure. */
  counts?: MessageCount[];
}

/** **Un total d'un message** (F-314 / SF-314-03) : adossé à un relevé compté par la passerelle, ou non. */
export interface MessageCount {
  text: string;
  /** Vrai si le dernier relevé donne ce total ; faux si l'encart doit avertir. */
  backed: boolean;
  /** La raison, quand le total n'est pas adossé. */
  detail: string | null;
  releve: {
    subject: string;
    criteria: string;
    command: string;
    atLabel: string | null;
    /** L'écart en clair avec le relevé précédent. */
    change: string | null;
    group: string | null;
    elements: string[];
    moreElements: number;
  } | null;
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

/** Les totaux à montrer : ceux que l'utilisateur a donnés lui-même (`SAID`) n'appellent aucune mention. */
function counts(raw: unknown): MessageCount[] {
  return records(raw)
    .filter((count) => text(count['text']) && text(count['status']) && count['status'] !== 'SAID')
    .map((count) => {
      const releve = record(count['releve']);
      return {
        text: count['text'] as string,
        backed: count['status'] === 'BACKED',
        detail: text(count['detail']),
        releve: releve
          ? {
              subject: text(releve['subject']) ?? '',
              criteria: text(releve['criteria']) ?? '',
              command: text(releve['command']) ?? '',
              atLabel: text(releve['atLabel']),
              change: text(releve['change']),
              group: text(releve['group']),
              elements: Array.isArray(releve['elements']) ? releve['elements'].filter((e) => typeof e === 'string') : [],
              moreElements: typeof releve['moreElements'] === 'number' ? releve['moreElements'] : 0,
            }
          : null,
      };
    });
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
      const totals = counts(block['counts']);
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
        ...(totals.length > 0 ? { counts: totals } : {}),
      };
    });
}
