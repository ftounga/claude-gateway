import { Component, OnInit, computed, inject, input, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatSlideToggleModule } from '@angular/material/slide-toggle';
import { FormsModule } from '@angular/forms';
import { httpErrorMessage } from '../http-error.util';

import { TeamsHotkeySettings, TeamsUiaAvailability, TeamsUiaService, TeamsUiaTestResult } from '../../core/services/teams-uia.service';

/**
 * **« Teams lisible : oui / non »** dans la carte du poste (F-283 / SF-283-02). L'état se lit sans appeler le
 * poste (runner à jour, Windows, en ligne) ; **Tester** fait une vraie lecture de la conversation ouverte et
 * n'en rend que le verdict (titre, nombre de messages, durée). Rien en arrière-plan.
 */
@Component({
  selector: 'app-host-teams-uia',
  imports: [MatButtonModule, MatIconModule, MatSlideToggleModule, FormsModule],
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
    <!-- F-283 / SF-283-04 — Raccourci clavier global du poste : désactivé par défaut. -->
    @if (hotkey(); as h) {
      <section class="teams-hotkey" aria-label="Raccourci clavier Teams du poste">
        <mat-slide-toggle class="teams-hotkey__toggle" [checked]="h.enabled" [disabled]="!h.supported || saving()"
                          (change)="toggle($event.checked)">
          Raccourci {{ h.combo }} : envoyer la conversation Teams ouverte
        </mat-slide-toggle>
        <!-- F-285 / SF-285-03 (D5) : par défaut, l'appui attend une validation (bulle du poste, carte du sujet). -->
        @if (h.supported && h.enabled) {
          <mat-slide-toggle class="teams-hotkey__direct" [checked]="!!h.sendWithoutConfirm" [disabled]="saving()"
                            (change)="save({ sendWithoutConfirm: $event.checked })">
            Envoyer sans confirmation
          </mat-slide-toggle>
          <span class="teams-hotkey__hint">
            {{ h.sendWithoutConfirm
              ? 'Chaque appui part aussitôt à l’agent.'
              : 'Chaque appui attend votre validation : bulle sur ce poste, carte dans le sujet, notification.' }}
          </span>
        }
        @if (h.supported && h.enabled) {
          <div class="teams-hotkey__row">
            <label class="teams-hotkey__field">
              <span>Sujet</span>
              <select [ngModel]="h.workspaceId" (ngModelChange)="save({ workspaceId: $event })" [disabled]="saving()"
                      aria-label="Sujet qui reçoit la conversation">
                @for (s of h.subjects; track s.id) {
                  <option [ngValue]="s.id">{{ s.name }}</option>
                }
              </select>
            </label>
            <label class="teams-hotkey__field">
              <span>Combinaison</span>
              <input type="text" [ngModel]="h.combo" (change)="save({ combo: $any($event.target).value })"
                     [disabled]="saving()" maxlength="32" aria-label="Combinaison du raccourci" />
            </label>
          </div>
        }
        @if (h.notice) {
          <span class="teams-hotkey__notice">{{ h.notice }}</span>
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
    .teams-hotkey {
      display: flex;
      flex-direction: column;
      gap: var(--cg-space-2);
      margin-top: var(--cg-space-2);
      font-size: 12px;
      color: var(--cg-text-secondary);
    }
    .teams-hotkey__row { display: flex; flex-wrap: wrap; gap: var(--cg-space-3); }
    .teams-hotkey__hint { font-size: 12px; color: var(--cg-text-secondary); }
    .teams-hotkey__field { display: flex; align-items: center; gap: var(--cg-space-2); }
    .teams-hotkey__field select,
    .teams-hotkey__field input {
      font: inherit;
      color: var(--cg-text-primary);
      background: transparent;
      border: 1px solid var(--cg-divider);
      border-radius: 6px;
      padding: 2px 6px;
    }
    .teams-hotkey__field input { width: 9em; }
  `,
})
export class HostTeamsUiaComponent implements OnInit {
  readonly hostId = input.required<string>();

  private readonly service = inject(TeamsUiaService);
  private readonly snackBar = inject(MatSnackBar);

  readonly availability = signal<TeamsUiaAvailability | null>(null);
  readonly result = signal<TeamsUiaTestResult | null>(null);
  readonly testing = signal(false);
  readonly hotkey = signal<TeamsHotkeySettings | null>(null);
  readonly saving = signal(false);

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
      next: (a) => {
        this.availability.set(a);
        if (a.state !== 'NOT_WINDOWS') {
          this.loadHotkey();
        }
      },
      error: () => this.availability.set(null),
    });
  }

  private loadHotkey(): void {
    this.service.hotkey(this.hostId()).subscribe({
      next: (h) => this.hotkey.set(h),
      error: () => this.hotkey.set(null),
    });
  }

  /** Activer choisit d'office le premier sujet du poste s'il n'y en a pas encore. */
  toggle(enabled: boolean): void {
    const h = this.hotkey();
    if (!h) return;
    const workspaceId = enabled ? (h.workspaceId ?? h.subjects[0]?.id ?? null) : h.workspaceId;
    if (enabled && !workspaceId) {
      this.snackBar.open("Ce poste n'a aucun sujet : créez-en un avant d'activer le raccourci.", 'OK', { duration: 5000 });
      this.hotkey.set({ ...h });
      return;
    }
    this.save({ enabled, workspaceId });
  }

  save(change: Partial<{ enabled: boolean; combo: string; workspaceId: string | null;
      sendWithoutConfirm: boolean }>): void {
    const h = this.hotkey();
    if (!h) return;
    const body = {
      enabled: h.enabled, combo: h.combo, workspaceId: h.workspaceId,
      // F-285 / SF-285-03 : renvoyé tel quel s'il est connu (un ancien serveur ne le donne pas).
      ...(h.sendWithoutConfirm !== undefined ? { sendWithoutConfirm: h.sendWithoutConfirm } : {}),
      ...change,
    };
    this.saving.set(true);
    this.service.saveHotkey(this.hostId(), body).subscribe({
      next: (saved) => {
        this.saving.set(false);
        this.hotkey.set(saved);
        if (saved.notice) {
          this.snackBar.open(saved.notice, 'OK', { duration: 6000 });
        }
      },
      error: (err: unknown) => {
        this.saving.set(false);
        this.hotkey.set({ ...h });
        this.snackBar.open(httpErrorMessage(err, "Le raccourci n'a pas pu être enregistré."), 'OK', { duration: 6000 });
      },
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
