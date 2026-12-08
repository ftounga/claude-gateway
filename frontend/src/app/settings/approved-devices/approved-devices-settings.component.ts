import { DatePipe } from '@angular/common';
import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSnackBar } from '@angular/material/snack-bar';
import { DomSanitizer, SafeUrl } from '@angular/platform-browser';

import { ConfirmDialogComponent, ConfirmDialogData } from '../../chat/confirm-dialog/confirm-dialog.component';
import {
  ApprovedDevice,
  DEVICE_ORIGIN_LABELS,
  EnrollmentLink,
  PrivateModeActivation,
  PrivateModeAdminStatus,
  PrivateModeStatus,
} from '../../core/models/approved-devices.models';
import { ApprovedDevicesService } from '../../core/services/approved-devices.service';
import { AuthService } from '../../core/services/auth.service';
import { RenameDeviceDialogComponent } from './rename-device-dialog.component';

/**
 * **Paramètres › Appareils approuvés** (F-289 / SF-289-05) : la liste des navigateurs qui portent un badge
 * d'appareil, l'ajout d'un nouvel appareil (lien à usage unique de 10 min + QR code), le retrait — et, pour l'ADMIN,
 * l'interrupteur « Mode privé » : avant d'activer, l'écran montre les appareils déjà badgés et AVERTIT des appareils
 * vus récemment sans badge ; à l'activation, le code de secours s'affiche une seule fois.
 */
@Component({
  selector: 'app-approved-devices-settings',
  imports: [DatePipe, MatButtonModule, MatCardModule, MatIconModule, MatProgressSpinnerModule],
  template: `
    <mat-card class="devices">
      <div class="devices__header">
        <h2 class="devices__title">Appareils approuvés</h2>
        @if (status(); as s) {
          <span class="devices__state" [class.devices__state--on]="s.active"
                data-testid="private-mode-state">
            <mat-icon aria-hidden="true">{{ s.active ? 'lock' : 'lock_open' }}</mat-icon>
            Mode privé {{ s.active ? 'actif' : 'désactivé' }}
          </span>
        }
      </div>
      <p class="devices__text">
        Chaque navigateur où vous êtes connecté reçoit automatiquement un badge d'appareil. Quand le mode privé est
        actif, un navigateur sans badge ne voit plus rien du portail : une page « 404 Not Found » anonyme.
      </p>
      @if (status()?.forcedOff) {
        <p class="devices__warning" data-testid="forced-off">
          Le mode privé est coupé depuis le cluster (APP_PRIVATE_MODE_FORCE_OFF) : il ne s'applique pas.
        </p>
      }

      @if (loading()) {
        <mat-spinner diameter="24" aria-label="Chargement des appareils"></mat-spinner>
      } @else {
        <ul class="devices__list" aria-label="Appareils approuvés">
          @for (device of devices(); track device.id) {
            <li class="devices__item" data-testid="device-item">
              <mat-icon class="devices__icon" aria-hidden="true">{{ iconFor(device) }}</mat-icon>
              <div class="devices__info">
                <span class="devices__label">
                  {{ device.label }}
                  @if (device.current) {
                    <span class="devices__current">cet appareil</span>
                  }
                </span>
                <span class="devices__meta">
                  Ajouté le {{ device.createdAt | date: 'dd/MM/yyyy' }} · {{ originLabel(device) }} ·
                  dernière visite {{ device.lastSeenAt | date: 'dd/MM/yyyy HH:mm' }}
                </span>
              </div>
              <button mat-icon-button type="button" (click)="rename(device)"
                      [attr.aria-label]="'Renommer ' + device.label">
                <mat-icon>edit</mat-icon>
              </button>
              <button mat-button color="warn" type="button" (click)="revoke(device)" data-testid="revoke">
                Retirer
              </button>
            </li>
          } @empty {
            <li class="devices__empty">Aucun appareil approuvé pour l'instant.</li>
          }
        </ul>
      }

      <div class="devices__actions">
        <button mat-stroked-button color="primary" type="button" (click)="addDevice()" [disabled]="busy()"
                data-testid="add-device">
          <mat-icon>add</mat-icon> Ajouter un appareil
        </button>
      </div>

      @if (link(); as l) {
        <section class="devices__link" aria-label="Lien d'ajout d'un appareil" data-testid="enrollment-link">
          <img class="devices__qr" [src]="qrUrl()" alt="QR code du lien d'ajout" width="168" height="168" />
          <div class="devices__link-text">
            <p>
              Ouvrez ce lien sur le nouvel appareil (ou scannez le QR code), puis touchez « Approuver cet appareil ».
              Valable une seule fois, jusqu'à {{ l.expiresAt | date: 'HH:mm' }}.
            </p>
            <code class="devices__url">{{ l.url }}</code>
            <button mat-button color="primary" type="button" (click)="copy(l.url, 'Lien copié.')">
              <mat-icon>content_copy</mat-icon> Copier le lien
            </button>
          </div>
        </section>
      }

      @if (isAdmin()) {
        <section class="devices__admin" aria-label="Mode privé" data-testid="private-mode-admin">
          <h3 class="devices__subtitle">Mode privé</h3>
          @if (activation(); as a) {
            <div class="devices__recovery" role="alert" data-testid="recovery-code">
              <p><strong>Code de secours — affiché une seule fois.</strong> Notez-le hors du portail : il approuve
                n'importe quel appareil si tous les vôtres étaient perdus.</p>
              <code class="devices__code">{{ a.recoveryCode }}</code>
              <code class="devices__url">{{ a.recoveryUrl }}</code>
              <div class="devices__recovery-actions">
                <button mat-button color="primary" type="button" (click)="copy(a.recoveryUrl, 'Lien de secours copié.')">
                  <mat-icon>content_copy</mat-icon> Copier le lien de secours
                </button>
                <button mat-flat-button color="primary" type="button" (click)="activation.set(null)">
                  Je l'ai noté
                </button>
              </div>
            </div>
          }
          @if (adminStatus(); as admin) {
            @if (!admin.active) {
              @if (admin.sightings.length > 0) {
                <div class="devices__warning-box" role="alert" data-testid="sightings">
                  <p><strong>Appareils vus récemment sans badge — ils seraient coupés :</strong></p>
                  <ul>
                    @for (s of admin.sightings; track $index) {
                      <li>{{ s.label }} — vu le {{ s.lastSeenAt | date: 'dd/MM/yyyy HH:mm' }}</li>
                    }
                  </ul>
                  <p class="devices__hint">Ouvrez le portail sur chacun d'eux (connecté) avant d'activer : il recevra
                    son badge automatiquement.</p>
                </div>
              } @else {
                <p class="devices__ok" data-testid="no-sightings">
                  <mat-icon aria-hidden="true">check_circle</mat-icon>
                  Aucun appareil vu sans badge ces 14 derniers jours.
                </p>
              }
              <p class="devices__text">
                Activer le mode privé : {{ admin.devices.length }} appareil(s) badgé(s) ci-dessus garderont l'accès. Cet
                appareil reçoit son badge dans le même geste, et un code de secours s'affiche une seule fois.
              </p>
              <button mat-flat-button color="primary" type="button" (click)="activate()"
                      [disabled]="busy() || admin.forcedOff" data-testid="activate">
                Activer le mode privé
              </button>
            } @else {
              <p class="devices__text">
                Actif depuis le {{ admin.activatedAt | date: 'dd/MM/yyyy HH:mm' }}. Un navigateur sans badge ne voit
                qu'une page 404 anonyme ; les postes (runners) ne sont pas concernés.
              </p>
              <button mat-stroked-button color="warn" type="button" (click)="deactivate()" [disabled]="busy()"
                      data-testid="deactivate">
                Désactiver le mode privé
              </button>
            }
          }
        </section>
      }
    </mat-card>
  `,
  styles: `
    .devices {
      margin-bottom: var(--cg-space-4);
      padding: var(--cg-space-4);
    }
    .devices__header {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: var(--cg-space-3);
      margin-bottom: var(--cg-space-3);
    }
    .devices__title {
      margin: 0;
    }
    .devices__subtitle {
      margin: 0 0 var(--cg-space-3);
      font-size: 16px;
    }
    .devices__state {
      display: inline-flex;
      align-items: center;
      gap: var(--cg-space-1);
      font-size: 13px;
      font-weight: 600;
      color: var(--cg-text-secondary);
    }
    .devices__state--on {
      color: var(--cg-accent);
    }
    .devices__state mat-icon {
      font-size: 18px;
      width: 18px;
      height: 18px;
    }
    .devices__text {
      color: var(--cg-text-secondary);
      font-size: 14px;
      margin: 0 0 var(--cg-space-3);
    }
    .devices__warning {
      color: var(--cg-error);
      font-size: 14px;
      margin: 0 0 var(--cg-space-3);
    }
    .devices__list {
      list-style: none;
      margin: 0 0 var(--cg-space-3);
      padding: 0;
    }
    .devices__item {
      display: flex;
      align-items: center;
      gap: var(--cg-space-3);
      padding: var(--cg-space-2) 0;
      border-bottom: 1px solid var(--cg-divider);
    }
    .devices__icon {
      color: var(--cg-text-secondary);
    }
    .devices__info {
      display: flex;
      flex: 1;
      flex-direction: column;
      min-width: 0;
    }
    .devices__label {
      font-weight: 600;
    }
    .devices__current {
      margin-left: var(--cg-space-2);
      padding: 0 var(--cg-space-2);
      border-radius: 8px;
      background: var(--cg-accent);
      color: var(--cg-surface);
      font-size: 12px;
      font-weight: 600;
    }
    .devices__meta {
      color: var(--cg-text-secondary);
      font-size: 13px;
    }
    .devices__empty {
      color: var(--cg-text-secondary);
      font-size: 14px;
      padding: var(--cg-space-2) 0;
    }
    .devices__actions {
      margin-bottom: var(--cg-space-3);
    }
    .devices__link,
    .devices__recovery,
    .devices__warning-box {
      display: flex;
      flex-wrap: wrap;
      gap: var(--cg-space-4);
      align-items: flex-start;
      padding: var(--cg-space-4);
      margin-bottom: var(--cg-space-3);
      border: 1px solid var(--cg-divider);
      border-radius: 8px;
      background: var(--cg-bg);
    }
    .devices__recovery,
    .devices__warning-box {
      flex-direction: column;
      gap: var(--cg-space-2);
    }
    .devices__warning-box {
      border-color: var(--cg-error);
    }
    .devices__warning-box p,
    .devices__recovery p,
    .devices__link p {
      margin: 0;
      font-size: 14px;
    }
    .devices__warning-box ul {
      margin: 0;
      padding-left: var(--cg-space-4);
    }
    .devices__hint {
      color: var(--cg-text-secondary);
    }
    .devices__qr {
      background: var(--cg-surface);
      border: 1px solid var(--cg-divider);
      border-radius: 8px;
      padding: var(--cg-space-2);
    }
    .devices__link-text {
      display: flex;
      flex: 1;
      flex-direction: column;
      gap: var(--cg-space-2);
      min-width: 240px;
    }
    .devices__url,
    .devices__code {
      font-family: 'JetBrains Mono', monospace;
      font-size: 13px;
      word-break: break-all;
    }
    .devices__code {
      font-size: 20px;
      font-weight: 600;
      letter-spacing: 2px;
    }
    .devices__recovery-actions {
      display: flex;
      flex-wrap: wrap;
      gap: var(--cg-space-2);
    }
    .devices__ok {
      display: flex;
      align-items: center;
      gap: var(--cg-space-2);
      color: var(--cg-success);
      font-size: 14px;
      margin: 0 0 var(--cg-space-3);
    }
    .devices__admin {
      margin-top: var(--cg-space-4);
      padding-top: var(--cg-space-4);
      border-top: 1px solid var(--cg-divider);
    }
  `,
})
export class ApprovedDevicesSettingsComponent implements OnInit {
  private readonly service = inject(ApprovedDevicesService);
  private readonly auth = inject(AuthService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly sanitizer = inject(DomSanitizer);

  readonly devices = signal<ApprovedDevice[]>([]);
  readonly status = signal<PrivateModeStatus | null>(null);
  readonly adminStatus = signal<PrivateModeAdminStatus | null>(null);
  readonly link = signal<EnrollmentLink | null>(null);
  readonly activation = signal<PrivateModeActivation | null>(null);
  readonly loading = signal(true);
  readonly busy = signal(false);
  readonly isAdmin = computed(() => this.auth.isAdmin());
  /** Le QR code SVG du backend, affiché en image (un SVG en `<img>` n'exécute rien). */
  readonly qrUrl = computed<SafeUrl | null>(() => {
    const l = this.link();
    return l
      ? this.sanitizer.bypassSecurityTrustUrl('data:image/svg+xml;base64,' + btoa(l.qrSvg))
      : null;
  });

  ngOnInit(): void {
    this.reload();
  }

  reload(): void {
    this.service.list().subscribe({
      next: (devices) => {
        this.devices.set(devices);
        this.loading.set(false);
      },
      error: () => this.loading.set(false),
    });
    this.service.status().subscribe({ next: (s) => this.status.set(s), error: () => undefined });
    if (this.isAdmin()) {
      this.service.adminStatus().subscribe({ next: (s) => this.adminStatus.set(s), error: () => undefined });
    }
  }

  originLabel(device: ApprovedDevice): string {
    return DEVICE_ORIGIN_LABELS[device.origin] ?? device.origin;
  }

  iconFor(device: ApprovedDevice): string {
    const label = device.label.toLowerCase();
    return label.includes('android') || label.includes('ios') || label.includes('compagnon')
      ? 'smartphone'
      : 'computer';
  }

  addDevice(): void {
    this.busy.set(true);
    this.service.createLink().subscribe({
      next: (link) => {
        this.link.set(link);
        this.busy.set(false);
      },
      error: () => {
        this.busy.set(false);
        this.snackBar.open("Impossible de créer le lien d'ajout.", 'Fermer', { duration: 5000 });
      },
    });
  }

  rename(device: ApprovedDevice): void {
    this.dialog
      .open<RenameDeviceDialogComponent, { label: string }, string | null>(RenameDeviceDialogComponent, {
        data: { label: device.label },
        width: '420px',
        maxWidth: '95vw',
      })
      .afterClosed()
      .subscribe((label) => {
        if (!label || label === device.label) {
          return;
        }
        this.service.rename(device.id, label).subscribe({
          next: (updated) => this.devices.update((list) => list.map((d) => (d.id === updated.id ? updated : d))),
          error: () => this.snackBar.open('Renommage impossible.', 'Fermer', { duration: 5000 }),
        });
      });
  }

  revoke(device: ApprovedDevice): void {
    const active = this.status()?.active ?? false;
    const message = device.current
      ? active
        ? "C'est l'appareil que vous utilisez : le mode privé étant actif, il sera coupé immédiatement."
        : "C'est l'appareil que vous utilisez. Tant que le mode privé est désactivé, il retrouvera un badge à la prochaine connexion."
      : `« ${device.label} » perd son badge immédiatement.` +
        (active ? ' Il ne verra plus que la page 404.' : ' Déconnectez-le aussi : sinon il retrouvera un badge à la prochaine visite.');
    this.dialog
      .open<ConfirmDialogComponent, ConfirmDialogData, boolean>(ConfirmDialogComponent, {
        data: { title: 'Retirer cet appareil ?', message, confirmLabel: 'Retirer' },
        width: '480px',
        maxWidth: '95vw',
      })
      .afterClosed()
      .subscribe((ok) => {
        if (!ok) {
          return;
        }
        this.service.revoke(device.id).subscribe({
          next: () => {
            this.devices.update((list) => list.filter((d) => d.id !== device.id));
            this.snackBar.open('Appareil retiré.', 'Fermer', { duration: 4000 });
          },
          error: () => this.snackBar.open('Retrait impossible.', 'Fermer', { duration: 5000 }),
        });
      });
  }

  activate(): void {
    const admin = this.adminStatus();
    const warnings = admin?.sightings.length ?? 0;
    this.dialog
      .open<ConfirmDialogComponent, ConfirmDialogData, boolean>(ConfirmDialogComponent, {
        data: {
          title: 'Activer le mode privé ?',
          message:
            `Seuls les ${admin?.devices.length ?? 0} appareil(s) badgé(s) et celui-ci garderont l'accès.` +
            (warnings > 0 ? ` ${warnings} appareil(s) vu(s) sans badge seront coupés.` : '') +
            ' Le code de secours va s’afficher une seule fois.',
          confirmLabel: 'Activer',
        },
        width: '520px',
        maxWidth: '95vw',
      })
      .afterClosed()
      .subscribe((ok) => {
        if (!ok) {
          return;
        }
        this.busy.set(true);
        this.service.activate().subscribe({
          next: (activation) => {
            this.activation.set(activation);
            this.busy.set(false);
            this.reload();
          },
          error: () => {
            this.busy.set(false);
            this.snackBar.open("Activation impossible : le mode reste désactivé.", 'Fermer', { duration: 6000 });
          },
        });
      });
  }

  deactivate(): void {
    this.dialog
      .open<ConfirmDialogComponent, ConfirmDialogData, boolean>(ConfirmDialogComponent, {
        data: {
          title: 'Désactiver le mode privé ?',
          message: 'Le portail redevient visible de tous ; le code de secours actuel est annulé.',
          confirmLabel: 'Désactiver',
        },
        width: '480px',
        maxWidth: '95vw',
      })
      .afterClosed()
      .subscribe((ok) => {
        if (!ok) {
          return;
        }
        this.busy.set(true);
        this.service.deactivate().subscribe({
          next: () => {
            this.busy.set(false);
            this.activation.set(null);
            this.reload();
          },
          error: () => {
            this.busy.set(false);
            this.snackBar.open('Désactivation impossible.', 'Fermer', { duration: 6000 });
          },
        });
      });
  }

  copy(text: string, done: string): void {
    const clipboard = typeof navigator === 'undefined' ? undefined : navigator.clipboard;
    if (!clipboard) {
      this.snackBar.open('Copie impossible ici : sélectionnez le texte.', 'Fermer', { duration: 5000 });
      return;
    }
    clipboard.writeText(text).then(
      () => this.snackBar.open(done, 'Fermer', { duration: 3000 }),
      () => this.snackBar.open('Copie impossible ici : sélectionnez le texte.', 'Fermer', { duration: 5000 }),
    );
  }
}
