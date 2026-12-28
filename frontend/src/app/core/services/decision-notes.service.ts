import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { DecisionNoteView } from '../models/decision-notes.models';

/** Les décisions relevées dans les échanges d'un terminal (F-311 / SF-311-04). Lecture seule. */
@Injectable({ providedIn: 'root' })
export class DecisionNotesService {
  private readonly http = inject(HttpClient);

  list(workspaceId: string): Observable<DecisionNoteView[]> {
    return this.http.get<DecisionNoteView[]>(`/api/workspaces/${workspaceId}/messages/decision-notes`);
  }
}
