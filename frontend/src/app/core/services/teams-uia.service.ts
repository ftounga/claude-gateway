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

/**
 * Un message Teams tel que l'aperçu et la carte le montrent (F-285 / SF-285-01). **Contenu tiers** : toujours rendu
 * en texte (interpolation Angular), jamais en HTML.
 */
export interface TeamsPreviewMessage {
  id: string;
  author: string | null;
  mine: boolean;
  timestamp: string | null;
  timestampIso: string | null;
  /** L'heure courte (« 02/12 10:39 »), celle du bloc envoyé à l'agent. */
  time: string | null;
  text: string | null;
  links: string[];
  hasImage: boolean;
  /** Pas encore envoyé à ce sujet. */
  fresh?: boolean;
}

/** Le sujet où la conversation part d'habitude, quand ce n'est pas le sujet courant (F-285, D3). */
export interface TeamsUsualSubject {
  id: string;
  name: string;
}

/**
 * Ce que rend le bouton « Teams » du sujet (F-283 / SF-283-03), devenu un **aperçu** (F-285 / SF-285-01) : rien n'est
 * consommé avant l'envoi. `block` est nul si rien n'est sélectionné ; `messages` = ceux qui partiront.
 */
export interface TeamsUiaCollectResult {
  id: string;
  title: string;
  newCount: number;
  totalCount: number;
  block: string | null;
  deposits: { id: string; path: string; size: number; target: string }[];
  imageNotice: string | null;
  messages: TeamsPreviewMessage[];
  usualSubject: TeamsUsualSubject | null;
  includeAll: boolean;
  status?: 'PREVIEW' | 'PENDING' | 'SENT' | 'CANCELLED';
  origin?: 'SUJET' | 'RACCOURCI';
  createdAt?: string | null;
}

/** La carte Teams d'un message du fil (F-285 / SF-285-01) : ce que le message a envoyé, en lecture seule. */
export interface TeamsCard {
  id: string | null;
  title: string;
  origin?: 'SUJET' | 'RACCOURCI' | string | null;
  newCount: number;
  includeAll?: boolean;
  messages: TeamsPreviewMessage[];
  /** Le texte reçu par l'agent (format F-283) ; l'écran le remplace par la carte. */
  block: string | null;
  deposits?: string[];
  imageNotice?: string | null;
}

/** Réglage du raccourci clavier Teams d'un poste (F-283 / SF-283-04). */
export interface TeamsHotkeySettings {
  enabled: boolean;
  combo: string;
  workspaceId: string | null;
  subjects: { id: string; name: string }[];
  supported: boolean;
  notice: string | null;
  /** F-285 / SF-285-03 : allumé, l'appui envoie directement ; éteint (défaut), il dépose une carte à valider. */
  sendWithoutConfirm?: boolean;
}

/** Réponse à la validation d'une carte du raccourci (F-285 / SF-285-03). */
export interface TeamsValidateResult {
  sent: boolean;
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

  /** Réglage du raccourci clavier du poste (F-283 / SF-283-04). */
  hotkey(hostId: string): Observable<TeamsHotkeySettings> {
    return this.http.get<TeamsHotkeySettings>(`${this.base(hostId)}/hotkey`);
  }

  saveHotkey(hostId: string, body: { enabled: boolean; combo: string; workspaceId: string | null;
      sendWithoutConfirm?: boolean }):
    Observable<TeamsHotkeySettings> {
    return this.http.put<TeamsHotkeySettings>(`${this.base(hostId)}/hotkey`, body);
  }

  /**
   * État du bouton « Teams » d'un sujet (F-283 / SF-283-03) ; `NO_HOST` pour un sujet sans poste. `hostName`
   * (F-285 / SF-285-01) : le poste lu (« Lecture de Teams sur … »).
   */
  subjectState(workspaceId: string):
    Observable<{ state: TeamsUiaState | 'NO_HOST'; message: string; hostName?: string | null }> {
    return this.http.get<{ state: TeamsUiaState | 'NO_HOST'; message: string; hostName?: string | null }>(
      `/api/workspaces/${encodeURIComponent(workspaceId)}/teams-uia`);
  }

  /** Lit la conversation ouverte et rend l'aperçu des messages nouveaux pour ce sujet (`all` : tous). Rien n'est consommé. */
  collect(workspaceId: string, all = false): Observable<TeamsUiaCollectResult> {
    return this.http.post<TeamsUiaCollectResult>(
      `/api/workspaces/${encodeURIComponent(workspaceId)}/teams-uia/collect${all ? '?all=true' : ''}`, null);
  }

  /** « Tout inclure » (F-285 / SF-285-01) : tous les messages visibles, sans relire Teams. */
  includeAll(workspaceId: string, collectionId: string): Observable<TeamsUiaCollectResult> {
    return this.http.post<TeamsUiaCollectResult>(`/api/workspaces/${encodeURIComponent(workspaceId)}`
      + `/teams-uia/collections/${encodeURIComponent(collectionId)}/include-all`, null);
  }

  /** Les cartes du raccourci en attente de validation dans ce sujet (F-285 / SF-285-03). */
  pending(workspaceId: string): Observable<TeamsUiaCollectResult[]> {
    return this.http.get<TeamsUiaCollectResult[]>(
      `/api/workspaces/${encodeURIComponent(workspaceId)}/teams-uia/pending`);
  }

  /** Valide une carte du raccourci : le tour (ou la précision) part, carte rattachée (F-285 / SF-285-03). */
  validate(workspaceId: string, collectionId: string): Observable<TeamsValidateResult> {
    return this.http.post<TeamsValidateResult>(`/api/workspaces/${encodeURIComponent(workspaceId)}`
      + `/teams-uia/collections/${encodeURIComponent(collectionId)}/validate`, null);
  }

  /** Annule un aperçu (F-285 / SF-285-01) : rien n'est consommé. */
  cancel(workspaceId: string, collectionId: string): Observable<void> {
    return this.http.delete<void>(`/api/workspaces/${encodeURIComponent(workspaceId)}`
      + `/teams-uia/collections/${encodeURIComponent(collectionId)}`);
  }
}
