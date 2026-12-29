import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, timeout } from 'rxjs';

/** La dernière fiche d'un sujet, sans son contenu. */
export interface BriefStamp {
  id: string;
  producedAt: string;
  ofToday: boolean;
  chars: number;
}

/** La dernière préparation d'une fiche (un statut de routine), son coût en euros. */
export interface BriefRun {
  status: 'RUNNING' | 'DONE' | 'INCOMPLETE' | 'FAILED' | 'INTERRUPTED' | 'MISSED_OFFLINE' | 'SKIPPED_BUDGET';
  startedAt: string | null;
  finishedAt: string | null;
  costEur: number | null;
}

/** Un sujet possible du mode réunion. */
export interface MeetingSubject {
  workspaceId: string;
  name: string;
  hostId: string;
  routineId: string | null;
  scheduled: boolean;
  runTime: string | null;
  lastBrief: BriefStamp | null;
  lastRun: BriefRun | null;
}

/** Une fiche, à lire. */
export interface MeetingBrief {
  id: string;
  workspaceId: string;
  subjectName: string;
  producedAt: string;
  ofToday: boolean;
  content: string;
}

/** Le résultat de « Préparer maintenant » pour un sujet. */
export interface PrepareResult {
  workspaceId: string;
  subjectName: string;
  started: boolean;
  code: string | null;
  message: string | null;
}

/** D'où vient une réponse : la fiche, le repli STATE.md, ou rien. */
export interface AnswerSource {
  workspaceId: string;
  subjectName: string;
  kind: 'FICHE' | 'STATE' | 'AUCUNE';
  at: string | null;
  ofToday: boolean;
}

/** Une réponse en réunion. `notices` : ce qui l'affaiblit, à lire avant d'affirmer. */
export interface MeetingAnswer {
  answer: string;
  found: boolean;
  askedAt: string;
  sources: AnswerSource[];
  notices: string[];
  costEur: number | null;
  durationMs: number;
}

/** L'attente maximale d'une réponse : au-delà des 20 s du serveur, c'est le réseau qui ne répond plus. */
const ASK_TIMEOUT_MS = 30_000;

/** **Le mode réunion** (F-306) : fiches du matin et réponse écrite en réunion. */
@Injectable({ providedIn: 'root' })
export class ReunionService {
  private readonly http = inject(HttpClient);

  subjects(): Observable<MeetingSubject[]> {
    return this.http.get<MeetingSubject[]>('/api/reunion/subjects');
  }

  briefs(): Observable<MeetingBrief[]> {
    return this.http.get<MeetingBrief[]>('/api/reunion/briefs');
  }

  /** Les sujets donnés sont programmés chaque matin de semaine ; les autres passent en pause. */
  schedule(workspaceIds: string[], runTime: string): Observable<MeetingSubject[]> {
    return this.http.put<MeetingSubject[]>('/api/reunion/schedule', { workspaceIds, runTime });
  }

  prepare(workspaceIds: string[]): Observable<PrepareResult[]> {
    return this.http.post<PrepareResult[]>('/api/reunion/briefs/prepare', { workspaceIds });
  }

  /** Sans sujet : toutes les fiches. */
  ask(question: string, workspaceId: string | null): Observable<MeetingAnswer> {
    return this.http
      .post<MeetingAnswer>('/api/reunion/ask', { question, workspaceIds: workspaceId ? [workspaceId] : [] })
      .pipe(timeout(ASK_TIMEOUT_MS));
  }
}
