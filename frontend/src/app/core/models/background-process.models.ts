/**
 * Travaux de fond des postes (F-293 / SF-293-04) : ce que rend `GET /api/processes`, et les calculs d'affichage —
 * faits ICI, à l'instant de l'écran (une durée calculée au serveur vieillit dans le navigateur). Fonctions pures.
 */

export type BackgroundProcessState = 'RUNNING' | 'DONE' | 'FAILED' | 'KILLED' | 'LOST';

export interface BackgroundProcess {
  id: string;
  hostId: string;
  hostName: string | null;
  workspaceId: string | null;
  workspaceName: string | null;
  name: string;
  source: 'FILE' | 'BACKGROUND';
  state: BackgroundProcessState;
  step: string | null;
  done: number | null;
  total: number | null;
  unit: string | null;
  message: string | null;
  exitCode: number | null;
  tail: string[];
  startedAt: string;
  lastSignalAt: string | null;
  endedAt: string | null;
}

export interface BackgroundProcessesResponse {
  now: string;
  processes: BackgroundProcess[];
}

/** Réponse de « Tout arrêter » (F-308 / SF-308-05) : issue et message lisible. */
export interface StopAllResponse {
  ok: boolean;
  message: string;
}

/** Un process en cours muet depuis ce délai est dit « silencieux ». */
export const SILENT_AFTER_MS = 5 * 60_000;
/** Un travail réussi s'efface vite du terminal : il n'y a plus rien à y faire (SF-293-05). */
export const DONE_SHOWN_MS = 2 * 60_000;
/** Un échec, un arrêt ou une perte de vue reste montré plus longtemps : il ne doit pas passer inaperçu. */
export const RECENT_END_MS = 30 * 60_000;

/** Ton visuel d'un état : la couleur n'est jamais seule, le mot l'accompagne toujours. */
export type ProcessTone = 'running' | 'silent' | 'done' | 'failed' | 'stopped';

export function isSilent(p: BackgroundProcess, now: number): boolean {
  if (p.state !== 'RUNNING') {
    return false;
  }
  const last = Date.parse(p.lastSignalAt ?? p.startedAt);
  return Number.isFinite(last) && now - last > SILENT_AFTER_MS;
}

export function processTone(p: BackgroundProcess, now: number): ProcessTone {
  switch (p.state) {
    case 'RUNNING':
      return isSilent(p, now) ? 'silent' : 'running';
    case 'DONE':
      return 'done';
    case 'FAILED':
    case 'LOST':
      return 'failed';
    default:
      return 'stopped';
  }
}

export function stateLabel(p: BackgroundProcess, now: number): string {
  switch (p.state) {
    case 'RUNNING': {
      if (isSilent(p, now)) {
        return `Silencieux depuis ${duration(now - Date.parse(p.lastSignalAt ?? p.startedAt))}`;
      }
      return 'En cours';
    }
    case 'DONE':
      return 'Terminé';
    case 'FAILED':
      return p.exitCode !== null ? `Échec (code ${p.exitCode})` : 'Échec';
    case 'KILLED':
      return 'Arrêté';
    default:
      return 'Perdu de vue';
  }
}

/** Pourcentage entier 0–100, ou `null` sans total. */
export function percent(p: BackgroundProcess): number | null {
  if (p.done === null || p.total === null || p.total <= 0) {
    return p.unit === '%' && p.done !== null ? Math.max(0, Math.min(100, Math.round(p.done))) : null;
  }
  return Math.max(0, Math.min(100, Math.round((p.done * 100) / p.total)));
}

/** « 12/48 comptes », « 12 comptes », ou `null`. */
export function countLabel(p: BackgroundProcess): string | null {
  if (p.done === null || p.unit === '%') {
    return null;
  }
  const unit = p.unit ? ` ${p.unit}` : '';
  return p.total !== null && p.total > 0 ? `${num(p.done)}/${num(p.total)}${unit}` : `${num(p.done)}${unit}`;
}

/** « 4,2 comptes/min » quand on a avancé ; `null` sinon. */
export function rateLabel(p: BackgroundProcess, now: number): string | null {
  if (p.state !== 'RUNNING' || p.done === null || p.done <= 0 || p.unit === '%') {
    return null;
  }
  const minutes = (now - Date.parse(p.startedAt)) / 60_000;
  if (!(minutes > 0.25)) {
    return null;
  }
  const perMin = p.done / minutes;
  const value = perMin >= 10 ? Math.round(perMin).toString() : perMin.toFixed(1).replace('.', ',');
  return `${value} ${p.unit ?? 'él.'}/min`;
}

/** « fin dans ~14 min » quand un total est connu et qu'on a avancé. */
export function etaLabel(p: BackgroundProcess, now: number): string | null {
  if (p.state !== 'RUNNING' || p.done === null || p.total === null || p.total <= 0
      || p.done <= 0 || p.done >= p.total) {
    return null;
  }
  const elapsed = now - Date.parse(p.startedAt);
  if (!(elapsed > 15_000)) {
    return null;
  }
  const remaining = ((p.total - p.done) * elapsed) / p.done;
  return `fin dans ~${duration(remaining)}`;
}

/** Durée écoulée (jusqu'à la fin si fini). */
export function elapsedLabel(p: BackgroundProcess, now: number): string {
  const end = p.endedAt ? Date.parse(p.endedAt) : now;
  return duration(end - Date.parse(p.startedAt));
}

/** Montré dans le terminal : en cours, réussi depuis moins de 2 min, ou mal fini depuis moins de 30 min. */
export function isShownInTerminal(p: BackgroundProcess, now: number): boolean {
  if (p.state === 'RUNNING') {
    return true;
  }
  const end = Date.parse(p.endedAt ?? p.lastSignalAt ?? p.startedAt);
  return Number.isFinite(end) && now - end < (p.state === 'DONE' ? DONE_SHOWN_MS : RECENT_END_MS);
}

/** « 45 s », « 12 min », « 2 h 05 », « 3 j ». */
export function duration(ms: number): string {
  const s = Math.max(0, Math.floor(ms / 1000));
  if (s < 60) {
    return `${s} s`;
  }
  if (s < 3600) {
    return `${Math.floor(s / 60)} min`;
  }
  if (s < 86_400) {
    return `${Math.floor(s / 3600)} h ${String(Math.floor((s % 3600) / 60)).padStart(2, '0')}`;
  }
  return `${Math.floor(s / 86_400)} j`;
}

function num(value: number): string {
  return Number.isInteger(value) ? value.toString() : value.toFixed(1).replace('.', ',');
}
