import { Injectable, computed, inject, signal } from '@angular/core';

import { AuthService } from './auth.service';

/**
 * **Les sujets récents et les brouillons par sujet** (F-294 / SF-294-01).
 *
 * <p>Mesuré en prod (14 jours) : 74 % des bascules visent l'un des trois sujets ouverts juste avant, 48 % le
 * précédent. L'écran retient donc, PAR COMPTE et sur l'appareil, l'ordre dans lequel on a ouvert ses sujets et
 * l'instant du dernier passage (base de l'indicateur « Nouveau » du sélecteur, SF-294-02).</p>
 *
 * <p>Le brouillon de saisie appartient à son sujet : basculer de A vers B ne l'emporte plus. Il vit dans le
 * stockage de SESSION de l'onglet (un texte peut être sensible ; un rechargement le garde, fermer l'onglet l'oublie),
 * l'ordre des récents dans le stockage local (des identifiants seulement).</p>
 *
 * <p>Cloisonnement : toutes les clés portent l'identifiant du compte (`sub` du JWT). Ce n'est qu'un rangement
 * d'affichage — l'accès réel aux sujets reste filtré par le serveur, et {@link recents} ne rend que des sujets
 * présents dans la liste qu'il a servie. Un stockage indisponible ou altéré ne casse jamais l'écran.</p>
 */

/** Un sujet ouvert récemment : quand il a été ouvert, quand on l'a vu pour la dernière fois (ms epoch). */
export interface RecentSubject {
  id: string;
  openedAt: number;
  seenAt: number;
}

/** Au plus douze sujets retenus : au-delà, le sélecteur cherche dans la liste complète. */
export const RECENT_SUBJECTS_MAX = 12;
/** Un brouillon plus long n'est gardé qu'en mémoire (le stockage de session reste petit). */
export const DRAFT_STORED_MAX = 20_000;

const RECENT_PREFIX = 'cg.subjects.recent.';
const DRAFT_PREFIX = 'cg.subjects.draft.';

@Injectable({ providedIn: 'root' })
export class RecentSubjectsService {
  private readonly auth = inject(AuthService);

  /** Incrémenté à chaque écriture : rend {@link entries} réactif. */
  private readonly version = signal(0);
  /** Brouillons de la session, en mémoire — la vérité ; le stockage n'en est que la copie. */
  private readonly drafts = new Map<string, string>();

  /** Les récents du compte courant, du plus récemment ouvert au plus ancien (non filtrés). */
  readonly entries = computed<RecentSubject[]>(() => {
    this.version();
    const user = this.auth.userId();
    return user ? readRecents(user) : [];
  });

  /** Ouvre un sujet : il passe en tête, vu maintenant. */
  visit(id: string, now = Date.now()): void {
    const user = this.auth.userId();
    if (!user || !id) {
      return;
    }
    const rest = readRecents(user).filter((entry) => entry.id !== id);
    writeRecents(user, [{ id, openedAt: now, seenAt: now }, ...rest].slice(0, RECENT_SUBJECTS_MAX));
    this.version.update((v) => v + 1);
  }

  /** Quitte un sujet : son dernier passage est maintenant, sans changer l'ordre. */
  leave(id: string, now = Date.now()): void {
    const user = this.auth.userId();
    if (!user || !id) {
      return;
    }
    const list = readRecents(user);
    const entry = list.find((e) => e.id === id);
    if (!entry) {
      return;
    }
    entry.seenAt = now;
    writeRecents(user, list);
    this.version.update((v) => v + 1);
  }

  /**
   * Les récents qui existent encore : seulement les sujets de `known` (la liste servie par le serveur, déjà
   * filtrée par compte). Un sujet supprimé, fusionné ou étranger n'apparaît jamais.
   */
  recents(known: readonly { id: string }[]): RecentSubject[] {
    const ids = new Set(known.map((w) => w.id));
    return this.entries().filter((entry) => ids.has(entry.id));
  }

  /** L'instant du dernier passage sur ce sujet, ou `null` s'il n'a jamais été ouvert ici. */
  lastSeen(id: string): number | null {
    return this.entries().find((entry) => entry.id === id)?.seenAt ?? null;
  }

  /** Range le brouillon d'un sujet ; un brouillon vide est retiré. */
  saveDraft(id: string | null, text: string | null | undefined): void {
    const user = this.auth.userId();
    if (!id) {
      return;
    }
    const value = text ?? '';
    const key = `${user ?? ''}|${id}`;
    if (value.trim().length === 0) {
      this.drafts.delete(key);
    } else {
      this.drafts.set(key, value);
    }
    if (user) {
      writeDraft(user, id, value);
    }
  }

  /** Le brouillon rangé de ce sujet (mémoire, puis stockage de session), ou la chaîne vide. */
  draftOf(id: string): string {
    const user = this.auth.userId();
    const memory = this.drafts.get(`${user ?? ''}|${id}`);
    if (memory !== undefined) {
      return memory;
    }
    return user ? readDraft(user, id) : '';
  }
}

// ------------------------------------------------------------------ stockage, jamais d'exception

function readRecents(user: string): RecentSubject[] {
  try {
    const raw = localStorage.getItem(RECENT_PREFIX + user);
    if (!raw) {
      return [];
    }
    const parsed: unknown = JSON.parse(raw);
    if (!Array.isArray(parsed)) {
      return [];
    }
    const seen = new Set<string>();
    const list: RecentSubject[] = [];
    for (const item of parsed) {
      const e = item as Partial<RecentSubject> | null;
      if (e && typeof e.id === 'string' && e.id && !seen.has(e.id)
          && Number.isFinite(e.openedAt) && Number.isFinite(e.seenAt)) {
        seen.add(e.id);
        list.push({ id: e.id, openedAt: e.openedAt as number, seenAt: e.seenAt as number });
      }
    }
    return list.slice(0, RECENT_SUBJECTS_MAX);
  } catch {
    return [];
  }
}

function writeRecents(user: string, list: RecentSubject[]): void {
  try {
    localStorage.setItem(RECENT_PREFIX + user, JSON.stringify(list));
  } catch {
    // Stockage indisponible (navigation privée, quota) : les récents ne sont simplement pas retenus.
  }
}

function readDraft(user: string, id: string): string {
  try {
    return sessionStorage.getItem(`${DRAFT_PREFIX}${user}.${id}`) ?? '';
  } catch {
    return '';
  }
}

function writeDraft(user: string, id: string, value: string): void {
  try {
    const key = `${DRAFT_PREFIX}${user}.${id}`;
    if (value.trim().length === 0 || value.length > DRAFT_STORED_MAX) {
      sessionStorage.removeItem(key);
    } else {
      sessionStorage.setItem(key, value);
    }
  } catch {
    // Stockage indisponible : le brouillon reste en mémoire pour la session.
  }
}
