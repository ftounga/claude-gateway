import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

/** Ce que l'écran sait sans appeler le poste (F-283 / SF-283-02). */
export type TeamsUiaState = 'READY' | 'OFFLINE' | 'UPDATE_RUNNER' | 'NOT_WINDOWS';

export interface TeamsUiaAvailability {
  state: TeamsUiaState;
  message: string;
}

/** Verdict du bouton « Tester » : jamais le texte des messages. */
export interface TeamsUiaTestResult {
  readable: boolean;
  title: string | null;
  messageCount: number;
  durationMs: number;
  code: string | null;
  message: string;
}

/** Ce que rend le bouton « Teams » du sujet (F-283 / SF-283-03). `block` est nul si rien n'est nouveau. */
export interface TeamsUiaCollectResult {
  title: string;
  newCount: number;
  totalCount: number;
  block: string | null;
  deposits: { id: string; path: string; size: number; target: string }[];
  imageNotice: string | null;
}

/** Réglage du raccourci clavier Teams d'un poste (F-283 / SF-283-04). */
export interface TeamsHotkeySettings {
  enabled: boolean;
  combo: string;
  workspaceId: string | null;
  subjects: { id: string; name: string }[];
  supported: boolean;
  notice: string | null;
}

/** Lire la conversation Teams ouverte sur un poste, par l'accessibilité Windows (F-283). */
@Injectable({ providedIn: 'root' })
export class TeamsUiaService {
  private readonly http = inject(HttpClient);

  private base(hostId: string): string {
    return `/api/runner-hosts/${encodeURIComponent(hostId)}/teams-uia`;
  }

  availability(hostId: string): Observable<TeamsUiaAvailability> {
    return this.http.get<TeamsUiaAvailability>(this.base(hostId));
  }

  test(hostId: string): Observable<TeamsUiaTestResult> {
    return this.http.post<TeamsUiaTestResult>(`${this.base(hostId)}/test`, null);
  }

  /** Réglage du raccourci clavier du poste (F-283 / SF-283-04). */
  hotkey(hostId: string): Observable<TeamsHotkeySettings> {
    return this.http.get<TeamsHotkeySettings>(`${this.base(hostId)}/hotkey`);
  }

  saveHotkey(hostId: string, body: { enabled: boolean; combo: string; workspaceId: string | null }):
    Observable<TeamsHotkeySettings> {
    return this.http.put<TeamsHotkeySettings>(`${this.base(hostId)}/hotkey`, body);
  }

  /** État du bouton « Teams » d'un sujet (F-283 / SF-283-03) ; `NO_HOST` pour un sujet sans poste. */
  subjectState(workspaceId: string): Observable<{ state: TeamsUiaState | 'NO_HOST'; message: string }> {
    return this.http.get<{ state: TeamsUiaState | 'NO_HOST'; message: string }>(
      `/api/workspaces/${encodeURIComponent(workspaceId)}/teams-uia`);
  }

  /** Lit la conversation ouverte et rend les messages nouveaux pour ce sujet (`all` : tous). */
  collect(workspaceId: string, all = false): Observable<TeamsUiaCollectResult> {
    return this.http.post<TeamsUiaCollectResult>(
      `/api/workspaces/${encodeURIComponent(workspaceId)}/teams-uia/collect${all ? '?all=true' : ''}`, null);
  }
}
