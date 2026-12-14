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
  /** F-299 — la conversation du message, dans un relevé des conversations non lues ; absent sinon. */
  conversation?: string | null;
}

/**
 * F-298 — jusqu'où remonter la conversation Teams : depuis le dernier envoi à ce sujet (défaut du clic), ce qui est à
 * l'écran (sans défilement), aujourd'hui, ou les 50 derniers messages.
 */
export type TeamsUiaScope = 'last_read' | 'screen' | 'today' | 'last50' | 'unread';

/** F-298 — les portées proposées par le menu ▾ du bouton, dans l'ordre. */
export const TEAMS_SCOPES: { scope: TeamsUiaScope; label: string }[] = [
  { scope: 'last_read', label: 'Depuis ma dernière lecture' },
  { scope: 'screen', label: "Ce qui est à l'écran" },
  { scope: 'today', label: "Aujourd'hui" },
  { scope: 'last50', label: 'Les 50 derniers' },
];

/**
 * F-298 / SF-298-01 — ce que la lecture a fait : messages récupérés et leur étendue, raison d'arrêt, effet visible
 * sur Teams (défilement puis retour en bas).
 */
export interface TeamsHistoryView {
  scope: TeamsUiaScope | string;
  count: number;
  fromIso: string | null;
  toIso: string | null;
  scrolled: boolean;
  steps: number;
  restored: boolean;
  stop: string | null;
  stopLabel: string | null;
  trace: string | null;
  notice: string | null;
}

/** F-299 — une conversation non lue de la liste ; `type` : `person`, `group` ou `meeting`. */
export interface TeamsUnreadEntry {
  label: string;
  type: string;
  mention: boolean;
}

/**
 * F-299 / SF-299-01 — les conversations non lues, lues SANS rien ouvrir dans Teams, et l'annonce de ce que le relevé
 * fera (Teams au premier plan ~N s, conversations marquées lues). `announce` est nul s'il n'y a rien à relever ou si
 * la conversation d'origine est introuvable (`notice` dit alors quoi faire).
 */
export interface TeamsUnreadList {
  originTitle: string;
  originFound: boolean;
  conversations: TeamsUnreadEntry[];
  estimateSeconds: number;
  announce: string | null;
  notice: string | null;
}

/** F-300 — un sujet de destination. */
export interface TeamsRoutingSubject {
  id: string;
  name: string;
}

/** F-300 / SF-300-01 — une proposition de ventilation. `proposed` nul = à ranger. */
export interface TeamsRoutingProposal {
  id: string;
  conversation: string;
  messageCount: number;
  proposed: TeamsRoutingSubject | null;
  source: 'MEMOIRE' | 'TICKETS' | 'AGENT' | 'AUCUNE';
  evidence: string | null;
  decision: 'VALIDE' | 'CORRIGE' | 'A_RANGER' | 'DIRECTE' | null;
  finalSubject: TeamsRoutingSubject | null;
  deposited: boolean;
}

/** F-300 — les propositions d'un relevé et les sujets entre lesquels choisir. */
export interface TeamsRoutingView {
  collectionId: string;
  proposals: TeamsRoutingProposal[];
  subjects: TeamsRoutingSubject[];
}

/** F-300 / SF-300-02 — le mode de ventilation du poste. */
export interface TeamsRoutingSettings {
  direct: boolean;
  autoProcess: boolean;
}

/** F-300 / SF-300-04 — l'état du traitement par sujet. */
export interface TeamsRoutingProcess {
  running: boolean;
  subjects: { name: string; workspaceId: string; status: 'EN_ATTENTE' | 'EN_COURS' | 'FAIT' | 'INCOMPLET';
    reason: string | null }[];
  costEur: number;
  report: string | null;
}

/** F-299 — une conversation du relevé : ce qui a été récupéré, ou l'échec, nommé. */
export interface TeamsUnreadGroup {
  title: string;
  type: string;
  mention: boolean;
  ok: boolean;
  error: string | null;
  count: number;
  newCount: number;
  fromIso: string | null;
  toIso: string | null;
  stopLabel: string | null;
}

/** F-299 — ce que le relevé a fait : les conversations, le retour à l'origine, ce qui n'a pas été relevé. */
export interface TeamsUnreadView {
  groups: TeamsUnreadGroup[];
  originTitle: string;
  restored: boolean;
  trace: string | null;
  notice: string | null;
  durationMs: number;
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
  /** F-298 — la remontée de l'historique ; absente pour une lecture de l'écran. */
  history?: TeamsHistoryView | null;
  /** F-299 — le relevé des conversations non lues ; absent pour une conversation seule. */
  unread?: TeamsUnreadView | null;
  /** F-302 — les messages préparés reconnus dans la capture (marqués) ou seulement proposés ; absent sinon. */
  detection?: TeamsDetection | null;
}

/** F-302 — un bloc ```message de la conversation reconnu dans la capture Teams. */
export interface TeamsDetectionItem {
  messageId: string;
  blockIndex: number;
  excerpt: string;
  recipient: string | null;
  /** Score du rapprochement, en %. */
  score: number;
  conversation: string | null;
  /** L'heure Teams du message « Moi » (« 14/12 14:05 »). */
  teamsTime: string | null;
}

/** F-302 — ce que la capture a reconnu : `detected` est déjà marqué envoyé, `proposed` attend un geste. */
export interface TeamsDetection {
  detected: TeamsDetectionItem[];
  proposed: TeamsDetectionItem[];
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
/** F-303 — une conversation à choisir quand le destinataire est ambigu ou introuvable. */
export interface TeamsDepositCandidate {
  label: string;
  type: string;
  aid: string;
}

/** F-303 — le dépôt d'un brouillon : `DEPOSITED` (à relire et envoyer dans Teams) ou `CHOOSE` (rien n'a bougé). */
export interface TeamsDepositResult {
  status: 'DEPOSITED' | 'CHOOSE';
  recipient: string;
  conversation: string | null;
  candidates: TeamsDepositCandidate[];
  mentions: { name: string; resolved: boolean; reason: string | null }[];
  message: string;
}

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
    Observable<{ state: TeamsUiaState | 'NO_HOST'; message: string; hostName?: string | null; deposit?: boolean }> {
    return this.http.get<{ state: TeamsUiaState | 'NO_HOST'; message: string; hostName?: string | null;
      deposit?: boolean }>(`/api/workspaces/${encodeURIComponent(workspaceId)}/teams-uia`);
  }

  /**
   * F-303 / SF-303-02 — « Déposer dans Teams » : le poste ouvre la conversation du destinataire et y dépose le
   * bloc en BROUILLON (jamais envoyé). `aid`/`label` : la conversation choisie après une réponse `CHOOSE`.
   */
  deposit(workspaceId: string, messageId: string, blockIndex: number,
    choice: { aid: string; label: string } | null = null): Observable<TeamsDepositResult> {
    return this.http.post<TeamsDepositResult>(`/api/workspaces/${encodeURIComponent(workspaceId)}/teams-uia/deposit`,
      { messageId, blockIndex, aid: choice?.aid ?? null, label: choice?.label ?? null });
  }

  /**
   * Lit la conversation ouverte et rend l'aperçu des messages nouveaux pour ce sujet (`all` : tous). Rien n'est
   * consommé. F-298 : `scope` dit jusqu'où remonter ; absent, le serveur remonte depuis le dernier envoi à ce sujet.
   */
  collect(workspaceId: string, all = false, scope: TeamsUiaScope | null = null): Observable<TeamsUiaCollectResult> {
    const params: string[] = [];
    if (all) {
      params.push('all=true');
    }
    if (scope) {
      params.push(`scope=${encodeURIComponent(scope)}`);
    }
    return this.http.post<TeamsUiaCollectResult>(
      `/api/workspaces/${encodeURIComponent(workspaceId)}/teams-uia/collect`
      + (params.length > 0 ? `?${params.join('&')}` : ''), null);
  }

  /**
   * F-299 / SF-299-01 — les conversations Teams non lues du poste du sujet, sans rien ouvrir, et l'annonce du relevé
   * (`collect(id, false, 'unread')`).
   */
  unreadList(workspaceId: string): Observable<TeamsUnreadList> {
    return this.http.get<TeamsUnreadList>(`/api/workspaces/${encodeURIComponent(workspaceId)}/teams-uia/unread`);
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

  /** F-300 / SF-300-01 — les propositions de ventilation d'un relevé des non lues (terminal du poste). */
  routing(workspaceId: string, collectionId: string): Observable<TeamsRoutingView> {
    return this.http.get<TeamsRoutingView>(this.routingBase(workspaceId) + `/${encodeURIComponent(collectionId)}`);
  }

  /** F-300 / SF-300-02 — valider / corriger / laisser à ranger (`workspaceId` nul) ; dépose les cartes. */
  decideRouting(workspaceId: string, collectionId: string,
      choices: { proposalId: string; workspaceId: string | null }[]): Observable<TeamsRoutingView> {
    return this.http.post<TeamsRoutingView>(
      this.routingBase(workspaceId) + `/${encodeURIComponent(collectionId)}/decide`, { choices });
  }

  /** F-300 / SF-300-02 — ventilation directe (mode direct du poste). */
  directRouting(workspaceId: string, collectionId: string): Observable<TeamsRoutingView> {
    return this.http.post<TeamsRoutingView>(
      this.routingBase(workspaceId) + `/${encodeURIComponent(collectionId)}/direct`, null);
  }

  routingSettings(workspaceId: string): Observable<TeamsRoutingSettings> {
    return this.http.get<TeamsRoutingSettings>(this.routingBase(workspaceId) + '/settings');
  }

  saveRoutingSettings(workspaceId: string, settings: TeamsRoutingSettings): Observable<TeamsRoutingSettings> {
    return this.http.put<TeamsRoutingSettings>(this.routingBase(workspaceId) + '/settings', settings);
  }

  /** F-300 / SF-300-04 — traiter les cartes déposées, un agent par sujet, en parallèle (asynchrone). */
  processRouting(workspaceId: string, collectionId: string): Observable<TeamsRoutingProcess> {
    return this.http.post<TeamsRoutingProcess>(
      this.routingBase(workspaceId) + `/${encodeURIComponent(collectionId)}/process`, null);
  }

  routingProcess(workspaceId: string, collectionId: string): Observable<TeamsRoutingProcess> {
    return this.http.get<TeamsRoutingProcess>(
      this.routingBase(workspaceId) + `/${encodeURIComponent(collectionId)}/process`);
  }

  private routingBase(workspaceId: string): string {
    return `/api/workspaces/${encodeURIComponent(workspaceId)}/teams-routing`;
  }
}
