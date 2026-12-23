import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, Signal, inject, signal } from '@angular/core';

import { BackgroundProcess, BackgroundProcessesResponse, StopAllResponse } from '../models/background-process.models';

/** Relevé tant qu'un travail tourne : l'avancement bouge à vue d'œil, sans marteler la gateway. */
export const PROCESSES_ACTIVE_POLL_MS = 10_000;
/** Relevé au repos (rien ne tourne) : assez pour voir apparaître un travail lancé ailleurs. */
export const PROCESSES_IDLE_POLL_MS = 60_000;

/** Travaux finis retirés du bandeau, sur cet appareil (des identifiants seulement). */
export const DISMISSED_KEY = 'cg.processes.dismissed';
/** Au-delà, les plus anciens sont oubliés : le serveur ne rend de toute façon que 24 h de travaux finis. */
export const DISMISSED_MAX = 200;

/** Ce qu'un écran observe : la liste, l'écart d'horloge avec la gateway, et de quoi s'arrêter. */
export interface ProcessWatch {
  readonly processes: Signal<BackgroundProcess[]>;
  /** Heure de la gateway moins heure du navigateur (ms) : corrige une horloge de poste décalée. */
  readonly clockOffset: Signal<number>;
  /** Relit tout de suite (geste, fin de tour). */
  refresh(): void;
  stop(): void;
}

/**
 * **Les travaux de fond des postes** (F-293 / SF-293-04) — `GET /api/processes`.
 *
 * <p>Pas de minuterie gourmande : un seul relevé en vol, 10 s tant qu'un travail tourne, 60 s sinon, **rien quand
 * l'onglet est caché** (relu dès qu'il revient). Chaque écran ouvre sa veille et la referme en partant.</p>
 */
@Injectable({ providedIn: 'root' })
export class BackgroundProcessService {
  private readonly http = inject(HttpClient);

  private readonly dismissedIds = signal<readonly string[]>(readDismissed());
  /** Travaux finis que l'utilisateur a retirés du bandeau (SF-293-05) ; « Voir travailler » les montre toujours. */
  readonly dismissed = this.dismissedIds.asReadonly();

  /** Retire un travail fini du bandeau, ici et dans les autres terminaux de cet appareil. */
  dismiss(id: string): void {
    // Relu d'abord : un autre onglet a pu en retirer d'autres entre-temps.
    const known = [...new Set([...readDismissed(), ...this.dismissedIds()])].filter((other) => other !== id);
    const next = [...known, id].slice(-DISMISSED_MAX);
    this.dismissedIds.set(next);
    try {
      localStorage.setItem(DISMISSED_KEY, JSON.stringify(next));
    } catch {
      // Stockage indisponible : retiré pour cette session seulement.
    }
  }

  list(hostId?: string | null, workspaceId?: string | null) {
    let params = new HttpParams();
    if (hostId) {
      params = params.set('hostId', hostId);
    }
    if (workspaceId) {
      params = params.set('workspaceId', workspaceId);
    }
    return this.http.get<BackgroundProcessesResponse>('/api/processes', { params });
  }

  /**
   * « Tout arrêter » (F-308 / SF-308-05) : arrête toutes les commandes de fond du terminal du sujet.
   * `POST /api/processes/stop-all`. Rend l'issue et un message lisible à montrer en snack-bar.
   */
  stopAll(workspaceId: string) {
    const params = new HttpParams().set('workspaceId', workspaceId);
    return this.http.post<StopAllResponse>('/api/processes/stop-all', null, { params });
  }

  /** Observe les travaux d'un poste (`hostId`) ou de tous (`null`). */
  watch(hostId: string | null): ProcessWatch {
    const processes = signal<BackgroundProcess[]>([]);
    const clockOffset = signal(0);
    let timer: ReturnType<typeof setTimeout> | null = null;
    let inFlight = false;
    let stopped = false;

    const hidden = () => typeof document !== 'undefined' && document.visibilityState === 'hidden';
    const schedule = () => {
      if (stopped) {
        return;
      }
      if (timer !== null) {
        clearTimeout(timer);
      }
      const delay = processes().some((p) => p.state === 'RUNNING') ? PROCESSES_ACTIVE_POLL_MS : PROCESSES_IDLE_POLL_MS;
      timer = outsideZones(() => setTimeout(() => {
        timer = null;
        if (hidden()) {
          return; // repris par visibilitychange
        }
        load();
      }, delay));
    };
    const load = () => {
      if (stopped || inFlight) {
        return;
      }
      inFlight = true;
      this.list(hostId).subscribe({
        next: (response) => {
          inFlight = false;
          const server = Date.parse(response.now);
          if (Number.isFinite(server)) {
            clockOffset.set(server - Date.now());
          }
          processes.set(response.processes ?? []);
          schedule();
        },
        error: () => {
          inFlight = false; // absent (gateway ancienne, accès refusé) : on garde ce qu'on sait, on réessaie
          schedule();
        },
      });
    };
    const onVisible = () => {
      if (!hidden()) {
        load();
      }
    };
    if (typeof document !== 'undefined') {
      document.addEventListener('visibilitychange', onVisible);
    }
    load();

    return {
      processes: processes.asReadonly(),
      clockOffset: clockOffset.asReadonly(),
      refresh: load,
      stop: () => {
        stopped = true;
        if (timer !== null) {
          clearTimeout(timer);
          timer = null;
        }
        if (typeof document !== 'undefined') {
          document.removeEventListener('visibilitychange', onVisible);
        }
      },
    };
  }
}

function readDismissed(): string[] {
  try {
    const parsed: unknown = JSON.parse(localStorage.getItem(DISMISSED_KEY) ?? '[]');
    return Array.isArray(parsed) ? parsed.filter((id): id is string => typeof id === 'string') : [];
  } catch {
    return [];
  }
}

/** Exécute `fn` dans la zone racine quand zone.js est chargé : la minuterie ne réveille pas Angular pour rien. */
function outsideZones<T>(fn: () => T): T {
  const root = (globalThis as { Zone?: { root?: { run<R>(body: () => R): R } } }).Zone?.root;
  return root ? root.run(fn) : fn();
}
