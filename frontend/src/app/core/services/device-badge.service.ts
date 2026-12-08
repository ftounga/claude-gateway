import { HttpBackend, HttpClient, HttpHeaders } from '@angular/common/http';
import { Injectable, Injector, effect, inject, untracked } from '@angular/core';

import { AuthService } from './auth.service';

/**
 * **Le pré-badgeage silencieux** (F-289 / SF-289-05). Dès qu'une session existe — au chargement de l'application,
 * après une connexion, dans la WebView du compagnon quand le pont natif livre sa session —, l'application demande au
 * backend de poser (ou reconduire, un an glissant) le badge d'appareil de ce navigateur : `POST /api/devices/badge`.
 *
 * Pourquoi : la session vit en `localStorage` et part en en-tête ; la première requête HTML n'en porte aucune. Si le
 * badge n'était pas posé AVANT l'activation du mode privé, la page statique répondrait 404 avant que le JavaScript
 * puisse présenter la session. Le badge est un cookie `HttpOnly` : aucun script ne le lit, le navigateur le renvoie.
 *
 * Silencieux : l'appel contourne les intercepteurs (un jeton périmé ne doit pas renvoyer une page publique vers
 * `/login`) ; un échec est ignoré et retenté au prochain jeton. Sans session : aucun appel, donc aucun badge.
 */
@Injectable({ providedIn: 'root' })
export class DeviceBadgeService {
  private readonly auth = inject(AuthService);
  private readonly injector = inject(Injector);
  /** Client SANS intercepteurs : ni redirection `/login` sur 401, ni renouvellement de session. */
  private readonly http = new HttpClient(inject(HttpBackend));
  private lastToken: string | null = null;
  private started = false;

  /** Branche le pré-badgeage sur la session (appelé une fois, à l'initialisation de l'application). */
  start(): void {
    if (this.started) {
      return;
    }
    this.started = true;
    effect(
      () => {
        const token = this.auth.token();
        untracked(() => this.ensure(token));
      },
      { injector: this.injector },
    );
  }

  /** Demande le badge pour ce jeton, une fois par jeton. */
  ensure(token: string | null): void {
    if (!token || token === this.lastToken) {
      return;
    }
    this.lastToken = token;
    this.http
      .post('/api/devices/badge', {}, { headers: new HttpHeaders({ Authorization: `Bearer ${token}` }) })
      .subscribe({
        error: () => {
          // Silencieux : le prochain jeton (ou le prochain chargement) retentera.
          if (this.lastToken === token) {
            this.lastToken = null;
          }
        },
      });
  }
}
