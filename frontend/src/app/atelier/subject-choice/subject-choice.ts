/**
 * **Les sujets à suivre** (F-301 / SF-301-03) — types et fonctions pures du sélecteur ouvert au clic d'une routine qui
 * déclare `sujets:`.
 */

/** Un sujet proposé (`GET /api/workspaces/{id}/skills/subjects`, SF-301-02). Montants `null` hors administrateur. */
export interface SubjectChoiceItem {
  name: string;
  /** Le terminal de lancement : suivi par l'agrégation elle-même, toujours coché. */
  launch: boolean;
  estimatedEur: number | null;
  measuredPasses: number;
}

export interface SubjectChoiceView {
  skill: string | null;
  trigger: string;
  subjects: SubjectChoiceItem[];
  aggregationEur: number | null;
  defaultPassEur: number | null;
}

/** La dernière sélection : les sujets cochés et ceux qui étaient proposés (pour cocher un sujet apparu depuis). */
export interface LastSubjectChoice {
  chosen: string[];
  known: string[];
}

/** Ce que le dialogue reçoit. */
export interface SubjectChoiceDialogData {
  view: SubjectChoiceView;
  /** La dernière sélection, ou `null` s'il n'y a pas de dernière fois. */
  last: LastSubjectChoice | null;
}

const KEY_PREFIX = 'cg.subjectChoice.';

/** La clé de la dernière sélection : propre au terminal et au déclencheur. */
export function lastChoiceKey(workspaceId: string, trigger: string): string {
  return `${KEY_PREFIX}${workspaceId}.${trigger.trim().toLowerCase()}`;
}

function isStringArray(value: unknown): value is string[] {
  return Array.isArray(value) && value.every((v) => typeof v === 'string');
}

/** La dernière sélection gardée, ou `null` (absente ou illisible). */
export function readLastChoice(storage: Storage | null, workspaceId: string, trigger: string): LastSubjectChoice | null {
  try {
    const raw = storage?.getItem(lastChoiceKey(workspaceId, trigger));
    if (!raw) {
      return null;
    }
    const parsed = JSON.parse(raw) as { chosen?: unknown; known?: unknown } | null;
    return parsed && isStringArray(parsed.chosen) && isStringArray(parsed.known)
      ? { chosen: parsed.chosen, known: parsed.known }
      : null;
  } catch {
    return null;
  }
}

/** Garde la sélection pour la prochaine fois ; jamais d'exception (stockage plein ou interdit). */
export function writeLastChoice(storage: Storage | null, workspaceId: string, trigger: string,
    last: LastSubjectChoice): void {
  try {
    storage?.setItem(lastChoiceKey(workspaceId, trigger), JSON.stringify(last));
  } catch {
    // stockage indisponible : la prochaine fois, tous les sujets seront cochés
  }
}

function same(a: string, b: string): boolean {
  return a.trim().toLowerCase() === b.trim().toLowerCase();
}

/**
 * Les cases cochées à l'ouverture : la dernière sélection (un sujet apparu depuis est coché), sinon tous. Le sujet de
 * lancement est toujours coché.
 */
export function initialChoice(view: SubjectChoiceView, last: LastSubjectChoice | null): Set<string> {
  if (!last) {
    return new Set(view.subjects.map((s) => s.name));
  }
  return new Set(view.subjects
    .filter((s) => s.launch || last.chosen.some((l) => same(l, s.name)) || !last.known.some((k) => same(k, s.name)))
    .map((s) => s.name));
}

/** Coût estimé du suivi pour les sujets cochés (euros), ou `null` sans montants. */
export function estimatedTotal(view: SubjectChoiceView, chosen: Set<string>): number | null {
  if (view.aggregationEur === null) {
    return null;
  }
  let total = view.aggregationEur;
  for (const subject of view.subjects) {
    if (!subject.launch && chosen.has(subject.name)) {
      total += subject.estimatedEur ?? view.defaultPassEur ?? 0;
    }
  }
  return Math.round(total * 100) / 100;
}

/** Nombre de passages lancés (sujets cochés hors lancement). */
export function passCount(view: SubjectChoiceView, chosen: Set<string>): number {
  return view.subjects.filter((s) => !s.launch && chosen.has(s.name)).length;
}

/** La sélection à envoyer : `null` si tout est coché (tous suivis, comme sans sélecteur). */
export function selectionToSend(view: SubjectChoiceView, chosen: Set<string>): string[] | null {
  const picked = view.subjects.filter((s) => s.launch || chosen.has(s.name)).map((s) => s.name);
  return picked.length === view.subjects.length ? null : picked;
}

/** « 7,40 € » — format français, deux décimales. */
export function euros(amount: number): string {
  return `${amount.toFixed(2).replace('.', ',')} €`;
}
