import { HostProjectSummary, RunnerHostOverview, WorkspaceSummary } from '../../core/models/atelier.models';
import { FilTask } from '../../core/models/terminal-fil.models';
import { RecentSubject } from '../../core/services/recent-subjects.service';

/**
 * **Le sélecteur de sujets** (F-294 / SF-294-02), en fonctions pures : qui est listé, dans quel ordre, avec quel
 * état. Mesuré en prod : 48 % des bascules vont au sujet précédent, 74 % à l'un des trois derniers — d'où les
 * récents en tête, le précédent présélectionné, et Alt+1…3.
 */

/** Ce que la ligne d'un sujet dit, par priorité : il attend un geste, il tourne, il a bougé depuis mon passage. */
export type SubjectSwitchState = 'waiting' | 'running' | 'new' | null;

export type SubjectSwitchSection = 'recent' | 'host' | 'other' | 'result';

export const SWITCH_SECTION_LABELS: Record<SubjectSwitchSection, string> = {
  recent: 'Récents',
  host: 'Ce poste',
  other: 'Autres postes',
  result: 'Résultats',
};

/** Les récents affichés (hors sujet courant) ; les trois premiers ont un raccourci Alt+1…3. */
export const SWITCH_RECENTS_SHOWN = 5;
export const SWITCH_SHORTCUTS = 3;

/** Ce que l'écran sait de l'activité d'un sujet. */
export interface SubjectSignal {
  running: boolean;
  waiting: boolean;
  /** Dernière activité connue (ms epoch), ou `null`. */
  lastActivityAt: number | null;
}

export interface SubjectSwitchRow {
  id: string;
  name: string;
  hostName: string | null;
  section: SubjectSwitchSection;
  state: SubjectSwitchState;
  /** « il y a 5 min », « hier »… ou `null`. */
  activityLabel: string | null;
  /** 1, 2 ou 3 pour Alt+1…3 ; `null` sinon. */
  shortcut: number | null;
  icon: string;
}

/** Les signaux par sujet : le fil des tâches du poste (précis, 5 s) prime sur la vue d'ensemble (2 min). */
export function subjectSignals(
  overview: readonly RunnerHostOverview[] | null,
  tasks: readonly FilTask[] | null,
): Map<string, SubjectSignal> {
  const map = new Map<string, SubjectSignal>();
  const get = (id: string): SubjectSignal => {
    let s = map.get(id);
    if (!s) {
      s = { running: false, waiting: false, lastActivityAt: null };
      map.set(id, s);
    }
    return s;
  };
  for (const host of overview ?? []) {
    for (const project of host.projects ?? []) {
      const s = get(project.id);
      s.running = s.running || project.active === true || previewRuns(project);
      s.waiting = s.waiting || project.terminalPreview?.activity === 'AWAITING_APPROVAL';
      s.lastActivityAt = latest(s.lastActivityAt, toMs(project.lastActivityAt));
    }
  }
  for (const task of tasks ?? []) {
    const s = get(task.workspaceId);
    if (task.state === 'running') {
      s.running = true;
    } else if (task.state === 'waiting') {
      s.waiting = true;
    }
    s.lastActivityAt = latest(s.lastActivityAt, task.endedAt ?? task.startedAt);
  }
  return map;
}

function previewRuns(project: HostProjectSummary): boolean {
  const activity = project.terminalPreview?.activity;
  return activity === 'RUNNING' || activity === 'THINKING';
}

function toMs(value: string | null | undefined): number | null {
  if (!value) {
    return null;
  }
  const ms = new Date(value).getTime();
  return Number.isFinite(ms) ? ms : null;
}

function latest(a: number | null, b: number | null): number | null {
  if (a === null) {
    return b;
  }
  return b === null ? a : Math.max(a, b);
}

/** L'état d'une ligne : à vous › tourne › nouveau (activité après mon dernier passage) › rien. */
export function switchState(signal: SubjectSignal | undefined, lastSeen: number | null): SubjectSwitchState {
  if (!signal) {
    return null;
  }
  if (signal.waiting) {
    return 'waiting';
  }
  if (signal.running) {
    return 'running';
  }
  if (lastSeen !== null && signal.lastActivityAt !== null && signal.lastActivityAt > lastSeen) {
    return 'new';
  }
  return null;
}

/** « à l'instant », « il y a 12 min », « il y a 3 h », « hier », « il y a 4 j ». */
export function activityLabel(at: number | null, now: number): string | null {
  if (at === null) {
    return null;
  }
  const minutes = Math.floor(Math.max(0, now - at) / 60_000);
  if (minutes < 1) {
    return 'à l’instant';
  }
  if (minutes < 60) {
    return `il y a ${minutes} min`;
  }
  const hours = Math.floor(minutes / 60);
  if (hours < 24) {
    return `il y a ${hours} h`;
  }
  const days = Math.floor(hours / 24);
  return days === 1 ? 'hier' : `il y a ${days} j`;
}

/** Minuscules, sans accents ni ponctuation superflue. */
export function normalize(text: string): string {
  return text.normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase();
}

/**
 * Score flou : chaque lettre de la requête doit apparaître dans l'ordre (sous-séquence). Bonus pour les lettres
 * contiguës, un début de mot et un début de nom ; `null` si la requête ne correspond pas. Plus haut = meilleur.
 */
export function fuzzyScore(query: string, text: string): number | null {
  const q = normalize(query).replace(/\s+/g, '');
  if (q.length === 0) {
    return 0;
  }
  const t = normalize(text);
  let score = 0;
  let from = 0;
  let previous = -2;
  for (const ch of q) {
    const at = t.indexOf(ch, from);
    if (at < 0) {
      return null;
    }
    score += 1;
    if (at === previous + 1) {
      score += 3;
    }
    if (at === 0) {
      score += 4;
    } else if (/[\s\-_./·]/.test(t[at - 1])) {
      score += 2;
    }
    score -= Math.min(at - from, 5) * 0.1;
    previous = at;
    from = at + 1;
  }
  return score;
}

function iconOf(w: WorkspaceSummary): string {
  if (w.jarvisThread) {
    return 'record_voice_over';
  }
  if (w.teamsTerminal) {
    return 'groups';
  }
  if (w.hostTerminal) {
    return 'terminal';
  }
  return w.source === 'GIT' ? 'hub' : 'folder';
}

export interface SwitchListInput {
  workspaces: readonly WorkspaceSummary[];
  currentId: string | null;
  currentHostId: string | null;
  recents: readonly RecentSubject[];
  signals: Map<string, SubjectSignal>;
  query: string;
  now: number;
}

/**
 * La liste du sélecteur. Sans requête : Récents (≤ 5, hors sujet courant, Alt+1…3), Ce poste, Autres postes —
 * chaque groupe trié par activité, ce qui attend en tête des deux derniers. Avec une requête : un seul groupe trié
 * par score flou (nom, puis nom du poste), les récents départageant les ex aequo.
 */
export function buildSwitchList(input: SwitchListInput): SubjectSwitchRow[] {
  const byId = new Map(input.workspaces.map((w) => [w.id, w]));
  const lastSeen = new Map(input.recents.map((r) => [r.id, r.seenAt]));
  const recentRank = new Map(input.recents.map((r, i) => [r.id, i]));
  const candidates = input.workspaces.filter((w) => w.id !== input.currentId);

  const row = (w: WorkspaceSummary, section: SubjectSwitchSection, shortcut: number | null): SubjectSwitchRow => {
    const signal = input.signals.get(w.id);
    return {
      id: w.id,
      name: w.name,
      hostName: w.hostName ?? null,
      section,
      state: switchState(signal, lastSeen.get(w.id) ?? null),
      activityLabel: activityLabel(signal?.lastActivityAt ?? null, input.now),
      shortcut,
      icon: iconOf(w),
    };
  };

  const query = input.query.trim();
  if (query.length > 0) {
    return candidates
      .map((w) => {
        const onName = fuzzyScore(query, w.name);
        const onHost = w.hostName ? fuzzyScore(query, w.hostName) : null;
        const score = onName !== null ? onName + 1 : onHost;
        return { w, score };
      })
      .filter((x): x is { w: WorkspaceSummary; score: number } => x.score !== null)
      .sort((a, b) => b.score - a.score
        || (recentRank.get(a.w.id) ?? 99) - (recentRank.get(b.w.id) ?? 99)
        || a.w.name.localeCompare(b.w.name, 'fr'))
      .map((x) => row(x.w, 'result', null));
  }

  const recentRows: SubjectSwitchRow[] = [];
  for (const r of input.recents) {
    const w = byId.get(r.id);
    if (!w || w.id === input.currentId) {
      continue;
    }
    if (recentRows.length >= SWITCH_RECENTS_SHOWN) {
      break;
    }
    const shortcut = recentRows.length < SWITCH_SHORTCUTS ? recentRows.length + 1 : null;
    recentRows.push(row(w, 'recent', shortcut));
  }
  const taken = new Set(recentRows.map((r) => r.id));
  const rest = candidates.filter((w) => !taken.has(w.id));
  const attention = (w: WorkspaceSummary): number => {
    const s = input.signals.get(w.id);
    return s?.waiting ? 0 : s?.running ? 1 : 2;
  };
  const sortRest = (a: WorkspaceSummary, b: WorkspaceSummary): number =>
    attention(a) - attention(b)
    || (input.signals.get(b.id)?.lastActivityAt ?? 0) - (input.signals.get(a.id)?.lastActivityAt ?? 0)
    || a.name.localeCompare(b.name, 'fr');
  const sameHost = (w: WorkspaceSummary): boolean =>
    input.currentHostId !== null && (w.hostId ?? null) === input.currentHostId;
  const hostRows = rest.filter(sameHost).sort(sortRest).map((w) => row(w, 'host', null));
  const otherRows = rest.filter((w) => !sameHost(w)).sort(sortRest).map((w) => row(w, 'other', null));
  return [...recentRows, ...hostRows, ...otherRows];
}

/** Les sujets des raccourcis Alt+1…3, dans l'ordre (hors sujet courant, existants). */
export function shortcutTargets(
  recents: readonly RecentSubject[],
  workspaces: readonly WorkspaceSummary[],
  currentId: string | null,
): string[] {
  const known = new Set(workspaces.map((w) => w.id));
  return recents.map((r) => r.id).filter((id) => id !== currentId && known.has(id)).slice(0, SWITCH_SHORTCUTS);
}

/** Le libellé écrit d'un état (jamais la couleur seule, charte §12). */
export function stateLabel(state: SubjectSwitchState): string | null {
  switch (state) {
    case 'waiting':
      return 'À vous';
    case 'running':
      return 'Tourne';
    case 'new':
      return 'Nouveau';
    default:
      return null;
  }
}
