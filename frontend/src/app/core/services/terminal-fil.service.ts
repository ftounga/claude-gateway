import { HttpClient } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { Observable, tap } from 'rxjs';

import { PosteTurns } from '../models/terminal-fil.models';

/**
 * **Le fil des tâches** (F-191 / SF-191-02) : les tours en cours — et finis depuis moins de dix
 * minutes — de tout le poste du terminal. Lecture seule, aucun appel modèle ; la gateway part du JWT
 * et ne rend que ce que le compte possède.
 */
@Injectable({ providedIn: 'root' })
export class TerminalFilService {
  private readonly http = inject(HttpClient);

  /**
   * La dernière lecture servie (F-294 / SF-294-02) : le sélecteur de sujets y lit « Tourne » / « À vous » des sujets
   * du poste sans interroger la gateway une seconde fois — la bande relit déjà toutes les 5 s.
   */
  readonly latest = signal<PosteTurns | null>(null);

  turns(workspaceId: string): Observable<PosteTurns> {
    return this.http.get<PosteTurns>(`/api/workspaces/${workspaceId}/fil`)
      .pipe(tap((turns) => this.latest.set(turns)));
  }
}
