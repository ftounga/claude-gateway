import { Component, OnInit, computed, inject, input, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatSnackBar } from '@angular/material/snack-bar';

import { TeamsUiaAvailability, TeamsUiaService, TeamsUiaTestResult } from '../../core/services/teams-uia.service';

/**
 * **« Teams lisible : oui / non »** dans la carte du poste (F-283 / SF-283-02). L'état se lit sans appeler le
 * poste (runner à jour, Windows, en ligne) ; **Tester** fait une vraie lecture de la conversation ouverte et
 * n'en rend que le verdict (titre, nombre de messages, durée). Rien en arrière-plan.
 */
@Component({
  selector: 'app-host-teams-uia',
  imports: [MatButtonModule, MatIconModule],
  template: `
    @if (availability(); as a) {
      <section class="teams-uia" aria-label="Lecture de Teams par l'accessibilité Windows" [attr.data-state]="a.state">
        <span class="teams-uia__dot" [class]="'teams-uia__dot teams-uia__dot--' + tone()" aria-hidden="true"></span>
        <span class="teams-uia__label">Teams lisible : <strong>{{ verdict() }}</strong></span>
        <span class="teams-uia__reason">{{ reason() }}</span>
        @if (a.state === 'READY') {
          <button mat-stroked-button type="button" class="teams-uia__test" [disabled]="testing()" (click)="test()">
            {{ testing() ? 'Lecture…' : 'Tester' }}
          </button>
        }
      </section>
    }
  `,
  styles: `
    /* Bloc vide tant que l'état n'est pas lu : la carte du poste ne bouge pas d'un pixel. */
    :host { display: block; }
    :host:empty { display: none; }
    .teams-uia {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      gap: var(--cg-space-2);
      margin-top: var(--cg-space-2);
      font-size: 12px;
      color: var(--cg-text-secondary);
    }
    .teams-uia__dot {
      width: 8px;
      height: 8px;
      border-radius: 50%;
      background: var(--cg-text-secondary);
    }
    .teams-uia__dot--ok { background: var(--cg-success); }
    .teams-uia__dot--ko { background: var(--cg-error); }
    .teams-uia__label { color: var(--cg-text-primary); }
    .teams-uia__test { margin-left: auto; }
  `,
})
export class HostTeamsUiaComponent implements OnInit {
  readonly hostId = input.required<string>();

  private readonly service = inject(TeamsUiaService);
  private readonly snackBar = inject(MatSnackBar);

  readonly availability = signal<TeamsUiaAvailability | null>(null);
  readonly result = signal<TeamsUiaTestResult | null>(null);
  readonly testing = signal(false);

  /** oui / non / à vérifier : « oui » seulement après une lecture réussie. */
  readonly verdict = computed(() => {
    const a = this.availability();
    const r = this.result();
    if (!a || a.state !== 'READY') return 'non';
    if (!r) return 'à vérifier';
    return r.readable ? 'oui' : 'non';
  });

  readonly tone = computed(() => {
    const v = this.verdict();
    return v === 'oui' ? 'ok' : v === 'non' ? 'ko' : 'idle';
  });

  readonly reason = computed(() => {
    const r = this.result();
    if (r && this.availability()?.state === 'READY') {
      return r.readable
        ? `« ${r.title} », ${r.messageCount} message(s) lu(s) en ${(r.durationMs / 1000).toFixed(1).replace('.', ',')} s`
        : r.message;
    }
    return this.availability()?.message ?? '';
  });

  ngOnInit(): void {
    this.service.availability(this.hostId()).subscribe({
      next: (a) => this.availability.set(a),
      error: () => this.availability.set(null),
    });
  }

  test(): void {
    this.testing.set(true);
    this.service.test(this.hostId()).subscribe({
      next: (r) => {
        this.testing.set(false);
        this.result.set(r);
        this.snackBar.open(r.message, 'OK', { duration: 5000 });
      },
      error: () => {
        this.testing.set(false);
        this.snackBar.open("Le test de lecture de Teams n'a pas abouti.", 'OK', { duration: 5000 });
      },
    });
  }
}
