import { HttpClient } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { Observable } from 'rxjs';

import { ClosedChantier, JourneyMode, JourneyPlanVersion, SubjectJourney } from '../models/journey.models';

/**
 * **Le parcours du sujet d'un terminal** (F-176). Aucun appel ne porte d'identifiant de compte : la
 * gateway part du JWT et rend 404 sur le terminal d'autrui.
 */
@Injectable({ providedIn: 'root' })
export class JourneyService {
  private readonly http = inject(HttpClient);

  /**
   * **Le parcours a changé pendant un tour** (F-208 / SF-208-02) : l'événement SSE `journey` incrémente ce
   * compteur ; le terminal qui tourne relit son parcours. Aucun contenu ne transite par lui.
   */
  readonly liveChanges = signal(0);

  /** Signale un changement du parcours reçu du flux du tour (F-208). */
  markChanged(): void {
    this.liveChanges.update((n) => n + 1);
  }

  /** Les versions du plan du chantier N, avec ce qui a changé (F-208 / SF-208-02). */
  versions(workspaceId: string, number: number): Observable<JourneyPlanVersion[]> {
    return this.http.get<JourneyPlanVersion[]>(`/api/workspaces/${workspaceId}/journey/chantiers/${number}/versions`);
  }

  /** Le mode et la phase du sujet ; Libre s'il n'a jamais été décidé. */
  get(workspaceId: string, chantier: number | null = null): Observable<SubjectJourney> {
    // F-221 / SF-221-03 : `chantier` = la vue du fil de ce chantier (volet du split), focus persisté intact.
    return this.http.get<SubjectJourney>(`/api/workspaces/${workspaceId}/journey`
      + (chantier ? `?chantier=${encodeURIComponent(String(chantier))}` : ''));
  }

  /**
   * Le menu du terminal : Libre ou Guidé (SF-176-01). `title` titre le chantier qui s'ouvre
   * (SF-176-11, facultatif).
   */
  setMode(workspaceId: string, mode: JourneyMode, title?: string): Observable<SubjectJourney> {
    return this.http.put<SubjectJourney>(`/api/workspaces/${workspaceId}/journey/mode`,
      title ? { mode, title } : { mode });
  }

  /** Les chantiers clos du sujet, le plus récent d'abord (SF-176-11). */
  chantiers(workspaceId: string): Observable<ClosedChantier[]> {
    return this.http.get<ClosedChantier[]>(`/api/workspaces/${workspaceId}/journey/chantiers`);
  }

  /** [Passer en guidé] (SF-176-02). */
  acceptGuided(workspaceId: string): Observable<SubjectJourney> {
    return this.http.post<SubjectJourney>(`/api/workspaces/${workspaceId}/journey/guided-proposal/accept`, {});
  }

  /** [Valider le plan] (SF-176-03) : un clic valide le plan entier, à la version vue. */
  validatePlan(workspaceId: string, version: number, chantier: number | null = null): Observable<SubjectJourney> {
    return this.http.post<SubjectJourney>(`/api/workspaces/${workspaceId}/journey/`
      + (chantier ? `chantiers/${chantier}/` : '') + 'plan/validate', { version });
  }

  /** [Planifier] (SF-176-05) : le diagnostic est accepté, le sujet passe en Plan. */
  confirmDiagnosis(workspaceId: string, chantier: number | null = null): Observable<SubjectJourney> {
    return this.http.post<SubjectJourney>(`/api/workspaces/${workspaceId}/journey/`
      + (chantier ? `chantiers/${chantier}/` : '') + 'diagnosis/confirm', {});
  }

  /** [Continuer l'investigation] (SF-176-05). */
  dismissDiagnosis(workspaceId: string, chantier: number | null = null): Observable<SubjectJourney> {
    return this.http.post<SubjectJourney>(`/api/workspaces/${workspaceId}/journey/`
      + (chantier ? `chantiers/${chantier}/` : '') + 'diagnosis/dismiss', {});
  }

  /** [Clore le sujet] (SF-176-05). */
  close(workspaceId: string, chantier: number | null = null): Observable<SubjectJourney> {
    return this.http.post<SubjectJourney>(`/api/workspaces/${workspaceId}/journey/`
      + (chantier ? `chantiers/${chantier}/` : '') + 'close', {});
  }

  /** [Pas encore] — la clôture proposée est écartée (SF-176-05). */
  dismissClose(workspaceId: string, chantier: number | null = null): Observable<SubjectJourney> {
    return this.http.post<SubjectJourney>(`/api/workspaces/${workspaceId}/journey/`
      + (chantier ? `chantiers/${chantier}/` : '') + 'close/dismiss', {});
  }

  /** [Basculer sur le chantier N] (F-206) : le chantier ouvert `number` passe au focus. */
  focus(workspaceId: string, number: number): Observable<SubjectJourney> {
    return this.http.post<SubjectJourney>(`/api/workspaces/${workspaceId}/journey/chantiers/${number}/focus`, {});
  }

  /** [Clore] le chantier ouvert `number` (F-206) — le focus ne bouge que si c'était lui (F-220). */
  /** [Rouvrir] un chantier fermé automatiquement : il revient dans sa phase d'avant, au focus (F-295 / SF-295-02). */
  reopenChantier(workspaceId: string, number: number): Observable<SubjectJourney> {
    return this.http.post<SubjectJourney>(`/api/workspaces/${workspaceId}/journey/chantiers/${number}/reopen`, {});
  }

  closeChantier(workspaceId: string, number: number): Observable<SubjectJourney> {
    return this.http.post<SubjectJourney>(`/api/workspaces/${workspaceId}/journey/chantiers/${number}/close`, {});
  }

  /** Ouvre un chantier de plus, à côté des autres ; il prend le focus (F-206). */
  openChantier(workspaceId: string, title?: string): Observable<SubjectJourney> {
    return this.http.post<SubjectJourney>(`/api/workspaces/${workspaceId}/journey/chantiers`,
      title ? { title } : {});
  }

  /** [Rester libre] (SF-176-02) : la proposition ne revient pas sur ce sujet. */
  declineGuided(workspaceId: string): Observable<SubjectJourney> {
    return this.http.post<SubjectJourney>(`/api/workspaces/${workspaceId}/journey/guided-proposal/decline`, {});
  }
}
