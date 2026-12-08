import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { provideNoopAnimations } from '@angular/platform-browser/animations';
import { of } from 'rxjs';

import {
  ApprovedDevice,
  PrivateModeAdminStatus,
} from '../../core/models/approved-devices.models';
import { ApprovedDevicesService } from '../../core/services/approved-devices.service';
import { AuthService } from '../../core/services/auth.service';
import { ApprovedDevicesSettingsComponent } from './approved-devices-settings.component';

/** F-289 / SF-289-05 — l'écran Appareils approuvés et l'interrupteur du mode privé. */
describe('ApprovedDevicesSettingsComponent', () => {
  let fixture: ComponentFixture<ApprovedDevicesSettingsComponent>;
  let service: jasmine.SpyObj<ApprovedDevicesService>;
  let dialog: jasmine.SpyObj<MatDialog>;
  let dialogAnswer: unknown;
  let admin: boolean;

  const pc: ApprovedDevice = {
    id: 'd1', label: 'Chrome · Windows', userAgent: 'UA', origin: 'PREBADGE',
    createdAt: '2026-12-08T09:00:00Z', lastSeenAt: '2026-12-08T10:00:00Z', current: true,
  };
  const phone: ApprovedDevice = {
    id: 'd2', label: 'Chrome · Android', userAgent: 'UA2', origin: 'LINK',
    createdAt: '2026-12-07T09:00:00Z', lastSeenAt: '2026-12-07T10:00:00Z', current: false,
  };
  const inactiveAdmin: PrivateModeAdminStatus = {
    active: false, forcedOff: false, activatedAt: null, devices: [pc, phone], currentDeviceBadged: true,
    sightings: [{ label: 'Firefox · Linux', userAgent: 'UA3', lastSeenAt: '2026-12-08T08:00:00Z' }],
  };

  function create(): void {
    TestBed.configureTestingModule({
      imports: [ApprovedDevicesSettingsComponent],
      providers: [
        provideNoopAnimations(),
        { provide: ApprovedDevicesService, useValue: service },
        { provide: AuthService, useValue: { isAdmin: () => admin } },
        { provide: MatDialog, useValue: dialog },
        { provide: MatSnackBar, useValue: jasmine.createSpyObj<MatSnackBar>('MatSnackBar', ['open']) },
      ],
    });
    fixture = TestBed.createComponent(ApprovedDevicesSettingsComponent);
    fixture.detectChanges();
  }

  function el(): HTMLElement {
    return fixture.nativeElement as HTMLElement;
  }

  beforeEach(() => {
    admin = false;
    dialogAnswer = true;
    service = jasmine.createSpyObj<ApprovedDevicesService>('ApprovedDevicesService', [
      'list', 'rename', 'revoke', 'createLink', 'status', 'adminStatus', 'activate', 'deactivate',
    ]);
    service.list.and.returnValue(of([pc, phone]));
    service.status.and.returnValue(of({ active: false, forcedOff: false }));
    service.adminStatus.and.returnValue(of(inactiveAdmin));
    dialog = jasmine.createSpyObj<MatDialog>('MatDialog', ['open']);
    dialog.open.and.callFake(() => ({ afterClosed: () => of(dialogAnswer) }) as ReturnType<MatDialog['open']>);
  });

  it('liste les appareils : libellé, « cet appareil », origine et dernière visite', () => {
    create();

    const items = el().querySelectorAll('[data-testid="device-item"]');
    expect(items.length).toBe(2);
    expect(items[0].textContent).toContain('Chrome · Windows');
    expect(items[0].textContent).toContain('cet appareil');
    expect(items[0].textContent).toContain('Session existante');
    expect(items[0].textContent).toContain('08/12/2026');
    expect(items[1].textContent).not.toContain('cet appareil');
    expect(el().querySelector('[data-testid="private-mode-state"]')?.textContent).toContain('désactivé');
  });

  it('« Retirer » demande confirmation (MatDialog) puis retire l’appareil', () => {
    service.revoke.and.returnValue(of(undefined));
    create();

    (el().querySelectorAll('[data-testid="revoke"]')[1] as HTMLButtonElement).click();
    fixture.detectChanges();

    expect(dialog.open).toHaveBeenCalled();
    expect(service.revoke).toHaveBeenCalledWith('d2');
    expect(el().querySelectorAll('[data-testid="device-item"]').length).toBe(1);
  });

  it('« Retirer » annulé : rien n’est retiré', () => {
    dialogAnswer = false;
    create();

    (el().querySelectorAll('[data-testid="revoke"]')[1] as HTMLButtonElement).click();

    expect(service.revoke).not.toHaveBeenCalled();
  });

  it('« Ajouter un appareil » montre le lien à usage unique et son QR code', () => {
    service.createLink.and.returnValue(of({
      url: 'https://portal.example/api/devices/enroll/abc', expiresAt: '2026-12-08T10:10:00Z',
      qrSvg: '<svg xmlns="http://www.w3.org/2000/svg"></svg>',
    }));
    create();

    (el().querySelector('[data-testid="add-device"]') as HTMLButtonElement).click();
    fixture.detectChanges();

    const section = el().querySelector('[data-testid="enrollment-link"]');
    expect(section?.textContent).toContain('https://portal.example/api/devices/enroll/abc');
    expect(section?.querySelector('img')?.getAttribute('src')).toMatch(/^data:image\/svg\+xml;base64,/);
  });

  it('un compte non ADMIN ne voit pas l’interrupteur du mode privé', () => {
    create();

    expect(el().querySelector('[data-testid="private-mode-admin"]')).toBeNull();
    expect(service.adminStatus).not.toHaveBeenCalled();
  });

  it('ADMIN, mode désactivé : avertit des appareils vus sans badge avant d’activer', () => {
    admin = true;
    create();

    const warning = el().querySelector('[data-testid="sightings"]');
    expect(warning?.textContent).toContain('Firefox · Linux');
    expect(warning?.textContent).toContain('seraient coupés');
    expect(el().querySelector('[data-testid="activate"]')).not.toBeNull();
  });

  it('ADMIN, aucun appareil sans badge : le dit explicitement', () => {
    admin = true;
    service.adminStatus.and.returnValue(of({ ...inactiveAdmin, sightings: [] }));
    create();

    expect(el().querySelector('[data-testid="no-sightings"]')).not.toBeNull();
    expect(el().querySelector('[data-testid="sightings"]')).toBeNull();
  });

  it('ADMIN : l’activation confirmée affiche le code de secours une seule fois', () => {
    admin = true;
    service.activate.and.returnValue(of({
      recoveryCode: 'ABCDE-FGHJK-MNPQR-STVWX', recoveryUrl: 'https://portal.example/api/devices/recover/ABCDE-FGHJK-MNPQR-STVWX',
      deviceId: 'd1',
    }));
    create();

    (el().querySelector('[data-testid="activate"]') as HTMLButtonElement).click();
    fixture.detectChanges();

    expect(service.activate).toHaveBeenCalled();
    const recovery = el().querySelector('[data-testid="recovery-code"]');
    expect(recovery?.textContent).toContain('ABCDE-FGHJK-MNPQR-STVWX');
    expect(recovery?.textContent).toContain('une seule fois');

    const done = Array.from(recovery!.querySelectorAll('button')).find((b) => b.textContent?.includes("Je l'ai noté"));
    done!.click();
    fixture.detectChanges();
    expect(el().querySelector('[data-testid="recovery-code"]')).toBeNull();
  });

  it('ADMIN, mode actif : propose la désactivation', () => {
    admin = true;
    service.status.and.returnValue(of({ active: true, forcedOff: false }));
    service.adminStatus.and.returnValue(of({ ...inactiveAdmin, active: true, activatedAt: '2026-12-08T10:00:00Z' }));
    service.deactivate.and.returnValue(of({ active: false, forcedOff: false }));
    create();

    expect(el().querySelector('[data-testid="private-mode-state"]')?.textContent).toContain('actif');
    (el().querySelector('[data-testid="deactivate"]') as HTMLButtonElement).click();

    expect(service.deactivate).toHaveBeenCalled();
  });
});
