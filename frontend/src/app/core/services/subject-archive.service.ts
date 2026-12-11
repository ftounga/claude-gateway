import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

/** Le devenir d'un sujet (F-292 / SF-292-04). */
export interface SubjectFate {
  id: string;
  name: string;
  state: 'LIVE' | 'TRASHED' | 'MERGED';
  archivedAt: string | null;
  restoreUntil: string | null;
  mergedIntoId: string | null;
  mergedIntoName: string | null;
}

/** Un sujet rangé : à la corbeille, ou historique repris par une fusion. */
export interface ArchivedSubject {
  id: string;
  name: string;
  projectPath: string | null;
  archivedAt: string | null;
  restoreUntil: string | null;
}

/**
 * **Les sujets rangés** (F-292 / SF-292-04) : devenir d'un sujet, corbeille d'un poste, restauration, historiques
 * repris. Aucun identifiant de compte : la gateway part du JWT (`requireOwned`, isolation `user_id`). Supprimer et
 * fusionner se demandent à l'agent, au terminal du poste.
 */
@Injectable({ providedIn: 'root' })
export class SubjectArchiveService {
  private readonly http = inject(HttpClient);

  fate(workspaceId: string): Observable<SubjectFate> {
    return this.http.get<SubjectFate>(`/api/workspaces/${workspaceId}/devenir`);
  }

  trash(hostId: string): Observable<ArchivedSubject[]> {
    return this.http.get<ArchivedSubject[]>('/api/workspaces/corbeille', { params: { hostId } });
  }

  restore(workspaceId: string): Observable<SubjectFate> {
    return this.http.post<SubjectFate>(`/api/workspaces/${workspaceId}/restaurer`, {});
  }

  merged(workspaceId: string): Observable<ArchivedSubject[]> {
    return this.http.get<ArchivedSubject[]>(`/api/workspaces/${workspaceId}/historiques-repris`);
  }
}

/** « 12/01/2027 » — une date du jour, sans heure. */
export function frenchDay(iso: string | null): string {
  if (!iso) {
    return '—';
  }
  const d = new Date(iso);
  return Number.isNaN(d.getTime()) ? '—'
    : `${String(d.getDate()).padStart(2, '0')}/${String(d.getMonth() + 1).padStart(2, '0')}/${d.getFullYear()}`;
}
