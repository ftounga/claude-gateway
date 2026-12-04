import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

/** Statut d'une commande de la file du poste (F-284). */
export type HostCommandStatus =
  | 'EN_ATTENTE_APPROBATION'
  | 'EN_ATTENTE'
  | 'EN_COURS'
  | 'FAITE'
  | 'ECHEC'
  | 'EXPIREE'
  | 'ANNULEE'
  | 'REFUSEE';

/** Une commande de la file du poste, telle que l'API la rend (F-284 / SF-284-02). */
export interface HostCommand {
  id: string;
  hostId: string;
  projectId: string;
  origin: 'REST' | 'MCP' | 'ECRAN';
  clientLabel: string | null;
  command: string;
  shell: string | null;
  status: HostCommandStatus;
  notice: string | null;
  exitCode: number | null;
  durationMs: number | null;
  output: string | null;
  outputTruncated: boolean;
  errorCode: string | null;
  errorMessage: string | null;
  createdAt: string;
  expiresAt: string | null;
  startedAt: string | null;
  finishedAt: string | null;
}

/** La file de commandes du poste (F-284 / SF-284-04) : lire, approuver, refuser, annuler. */
@Injectable({ providedIn: 'root' })
export class HostCommandsService {
  private readonly http = inject(HttpClient);

  private base(hostId: string): string {
    return `/api/runner-hosts/${encodeURIComponent(hostId)}/commands`;
  }

  list(hostId: string): Observable<HostCommand[]> {
    return this.http.get<HostCommand[]>(this.base(hostId));
  }

  get(hostId: string, id: string): Observable<HostCommand> {
    return this.http.get<HostCommand>(`${this.base(hostId)}/${encodeURIComponent(id)}`);
  }

  approve(hostId: string, id: string): Observable<HostCommand> {
    return this.http.post<HostCommand>(`${this.base(hostId)}/${encodeURIComponent(id)}/approve`, null);
  }

  deny(hostId: string, id: string): Observable<HostCommand> {
    return this.http.post<HostCommand>(`${this.base(hostId)}/${encodeURIComponent(id)}/deny`, null);
  }

  cancel(hostId: string, id: string): Observable<HostCommand> {
    return this.http.post<HostCommand>(`${this.base(hostId)}/${encodeURIComponent(id)}/cancel`, null);
  }
}
