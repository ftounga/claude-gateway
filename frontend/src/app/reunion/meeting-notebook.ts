import { RADAR_DRAFT_MAX_CHARS } from '../shared/radar-draft';

/** Une question posée en séance et la réponse reçue. */
export interface Exchange {
  question: string;
  answer: string;
  found: boolean;
  askedAt: string;
  notices: string[];
  /** « paiement · fiche du 21/12 à 07:31 ». */
  origin: string;
  costEur: number | null;
}

/**
 * **Le carnet d'UNE réunion** (F-306 / SF-306-03, cadrage D11) : sujet, notes, questions posées. Il reste sur
 * l'appareil, rangé par compte, jusqu'à ce que l'utilisateur commence une nouvelle réunion.
 */
export interface MeetingNotebook {
  subjectId: string | null;
  notes: string;
  exchanges: Exchange[];
  startedAt: string | null;
}

/** Longueur maximale des notes : au-delà, le brouillon ne tiendrait plus dans la saisie du terminal. */
export const MAX_NOTES_CHARS = 20_000;

export const EMPTY_NOTEBOOK: MeetingNotebook = { subjectId: null, notes: '', exchanges: [], startedAt: null };

function storageKey(userId: string): string {
  return `cg-reunion:${userId}`;
}

/** Le carnet rangé pour ce compte ; un carnet illisible ou d'une autre forme rend un carnet vide. */
export function readNotebook(userId: string, storage: Storage): MeetingNotebook {
  try {
    const raw = JSON.parse(storage.getItem(storageKey(userId)) ?? 'null') as Partial<MeetingNotebook> | null;
    if (!raw || typeof raw !== 'object') {
      return EMPTY_NOTEBOOK;
    }
    return {
      subjectId: typeof raw.subjectId === 'string' ? raw.subjectId : null,
      notes: typeof raw.notes === 'string' ? raw.notes : '',
      exchanges: Array.isArray(raw.exchanges)
        ? raw.exchanges.filter((e) => typeof e?.question === 'string' && typeof e?.answer === 'string'
          && Array.isArray(e?.notices))
        : [],
      startedAt: typeof raw.startedAt === 'string' ? raw.startedAt : null,
    };
  } catch {
    return EMPTY_NOTEBOOK;
  }
}

/** Range le carnet ; `false` si l'appareil refuse (mémoire pleine, navigation privée) : l'écran doit le dire. */
export function writeNotebook(userId: string, notebook: MeetingNotebook, storage: Storage): boolean {
  try {
    storage.setItem(storageKey(userId), JSON.stringify(notebook));
    return true;
  } catch {
    return false;
  }
}

/**
 * **Le brouillon du compte rendu**, déposé dans le terminal du sujet sans être envoyé. Les notes y sont toujours
 * entières ; si tout ne tient pas, ce sont les questions les plus anciennes qui sortent, et le texte le dit.
 */
export function reportDraft(subjectName: string, notebook: MeetingNotebook, now: Date): string {
  const day = (notebook.startedAt ? new Date(notebook.startedAt) : now).toLocaleDateString('fr-FR');
  const head = `Rédige le compte rendu de ma réunion du ${day} sur « ${subjectName} », à partir de mes notes et des `
    + 'questions posées en séance ci-dessous. Mes notes font foi. Les réponses lues en séance viennent de la fiche du '
    + 'sujet : revérifie-les avant de les reprendre, et n’invente rien.\n\n'
    + `## Mes notes\n${notebook.notes.trim() || '(aucune note)'}\n`;
  const blocks = notebook.exchanges.map((e) => `- Q : ${e.question}\n  R lue : ${e.answer.replace(/\n+/g, '\n    ')}`
    + (e.origin ? `\n  Source : ${e.origin}` : '')
    + (e.notices.length ? `\n  À vérifier : ${e.notices.join(' ')}` : ''));
  if (!blocks.length) {
    return head.trimEnd();
  }
  const title = '\n## Questions posées en séance\n';
  let kept = blocks;
  const text = () => {
    const dropped = blocks.length - kept.length;
    return head + title + (dropped ? `(${dropped} question(s) plus ancienne(s) non reprise(s), faute de place)\n` : '')
      + kept.join('\n');
  };
  while (kept.length && text().length > RADAR_DRAFT_MAX_CHARS) {
    kept = kept.slice(1);
  }
  return text().trimEnd();
}
