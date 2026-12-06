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
}
