import { ComponentFixture, TestBed } from '@angular/core/testing';
import { HttpErrorResponse, provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { provideNoopAnimations } from '@angular/platform-browser/animations';
import { of, throwError } from 'rxjs';

import { AdminComponent } from './admin.component';
import { AdminService } from './admin.service';
import { AdminUser } from './admin.models';
import { AuthService } from '../core/services/auth.service';
import { AccessCodeAdminService } from './access-code-admin.service';
import { GovernanceAdminService } from './governance-admin.service';
import { AdminCostService } from './cost/admin-cost.service';
import { AdminBilansService } from './bilans/admin-bilans.service';
import { AdminDiagnosticService } from './diagnostic/admin-diagnostic.service';
import { AdminUsageService } from './admin-usage.service';
import { AppRequestService } from '../core/services/app-request.service';
import { AdminJarvisVoiceService } from './jarvis-voice/admin-jarvis-voice.service';
import { AdminJarvisReplayService } from './jarvis-replay/admin-jarvis-replay.service';

describe('AdminComponent', () => {
  let fixture: ComponentFixture<AdminComponent>;
  let adminSpy: jasmine.SpyObj<AdminService>;

  const users: AdminUser[] = [
    {
      id: '1',
      email: 'a@example.com',
      role: 'ADMIN',
      createdAt: '2026-07-01T00:00:00Z',
      planCode: 'PRO',
      subscriptionStatus: 'ACTIVE',
      currentPeriodEnd: null,
      totalTokens: 1234,
    },
    {
      id: '2',
      email: 'b@example.com',
      role: 'USER',
      createdAt: '2026-07-01T00:00:00Z',
      planCode: null,
      subscriptionStatus: null,
      currentPeriodEnd: null,
      totalTokens: 0,
    },
  ];

  beforeEach(async () => {
    adminSpy = jasmine.createSpyObj<AdminService>('AdminService', ['getUsers']);
    adminSpy.getUsers.and.returnValue(of(users));

    // La section Gouvernance (F-51 / SF-51-06) vit désormais dans cet écran : on la neutralise ici,
    // elle a son propre spec. Ce test-ci porte sur la liste des utilisateurs, et rien d'autre.
    const governanceSpy = jasmine.createSpyObj<GovernanceAdminService>('GovernanceAdminService', [
      'list',
      'controls',
    ]);
    governanceSpy.list.and.returnValue(of([]));
    governanceSpy.controls.and.returnValue(of([]));

    // Même chose pour la section Codes d'accès (F-62 / SF-62-03) : elle a son propre spec.
    const accessCodeSpy = jasmine.createSpyObj<AccessCodeAdminService>('AccessCodeAdminService', [
      'list',
      'issue',
      'trials',
    ]);
    accessCodeSpy.list.and.returnValue(of([]));
    accessCodeSpy.trials.and.returnValue(of([]));

    // Et pour la section Consommation (F-61 / SF-61-05), qui a elle aussi son propre spec.
    const usageSpy = jasmine.createSpyObj<AdminUsageService>('AdminUsageService', ['getUsage']);
    usageSpy.getUsage.and.returnValue(
      of({
        currency: 'EUR',
        from: '2025-10-01',
        to: '2026-09-01',
        inputTokens: 0,
        outputTokens: 0,
        totalTokens: 0,
        estimatedCost: 0,
        users: [],
      }),
    );

    // Et pour la section Coût réel (F-133 / SF-133-07), qui a elle aussi son propre spec.
    const costSpy = jasmine.createSpyObj<AdminCostService>('AdminCostService', [
      'summary', 'alerts', 'setDefaultBudget', 'setHostBudget', 'clearHostBudget', 'reconciliation',
      'providers',
    ]);
    // F-279 / SF-279-04 : les jauges Anthropic/Bedrock lisent les deux pots ; refusées ici (403),
    // la carte reste masquée — comme dans admin-cost.component.spec.
    costSpy.providers.and.returnValue(throwError(() => new HttpErrorResponse({ status: 403 })));
    // F-224 / SF-224-04 : la carte « Facture Anthropic » se lit avec la section du coût.
    costSpy.reconciliation.and.returnValue(of({
      configured: false, setupHint: null, lastFetchedAt: null, billedTotalUsd: 0, calculatedTotalUsd: 0, days: [],
    }));
    costSpy.summary.and.returnValue(
      of({
        period: 'week' as const,
        from: '2026-09-14',
        to: '2026-09-20',
        spentEur: 0,
        budgetEur: null,
        percent: null,
        clients: [],
      }),
    );
    costSpy.alerts.and.returnValue(of([]));

    const bilansSpy = jasmine.createSpyObj<AdminBilansService>('AdminBilansService',
      ['list', 'open', 'produce']);
    bilansSpy.list.and.returnValue(of([]));
    // F-156 / SF-156-05 : le diagnostic ne se lance qu'À LA DEMANDE — le double n'a donc rien à
    // renvoyer à l'ouverture de la page.
    const diagnosticSpy = jasmine.createSpyObj<AdminDiagnosticService>('AdminDiagnosticService',
      ['run']);

    // F-205 / SF-205-02 : la section Besoins, doublée elle aussi (elle a son propre spec).
    const besoinsSpy = jasmine.createSpyObj<AppRequestService>('AppRequestService', ['list']);
    besoinsSpy.list.and.returnValue(of([]));

    await TestBed.configureTestingModule({
      imports: [AdminComponent],
      providers: [
        provideNoopAnimations(),
        { provide: AdminService, useValue: adminSpy },
        { provide: GovernanceAdminService, useValue: governanceSpy },
        { provide: AccessCodeAdminService, useValue: accessCodeSpy },
        { provide: AdminUsageService, useValue: usageSpy },
        { provide: AdminCostService, useValue: costSpy },
        // F-155 / SF-155-04 : la section Bilans est un enfant de plus dans cette page. Comme les
        // autres, son service est doublé — sinon il réclamerait un HttpClient que ce test n'a pas.
        { provide: AdminBilansService, useValue: bilansSpy },
        { provide: AdminDiagnosticService, useValue: diagnosticSpy },
        { provide: AppRequestService, useValue: besoinsSpy },
        { provide: AdminJarvisVoiceService, useValue: jasmine.createSpyObj<AdminJarvisVoiceService>(
          'AdminJarvisVoiceService', { audition: of({ phrases: [], candidates: [], chosen: null }) }) },
        // F-255 / SF-255-03 — le rejeu des séances Jarvis : service doublé, aucune séance.
        { provide: AdminJarvisReplayService, useValue: jasmine.createSpyObj<AdminJarvisReplayService>(
          'AdminJarvisReplayService', { sessions: of([]) }) },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(AdminComponent);
    fixture.detectChanges();
  });

  it('charge et affiche les utilisateurs', () => {
    expect(adminSpy.getUsers).toHaveBeenCalled();
    expect(fixture.componentInstance.dataSource.data.length).toBe(2);
    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toContain('a@example.com');
    expect(text).toContain('ADMIN');
  });

  it('F-255 / SF-255-03 — porte la section du rejeu des séances Jarvis', () => {
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('app-admin-jarvis-replay')).not.toBeNull();
    expect(host.textContent).toContain('Rejeu des séances Jarvis');
  });

  // F-159 / SF-159-06 — responsive téléphone : la table à 6 colonnes doit défiler dans son propre
  // conteneur .table-scroll (Lot 0) sous 819 px, jamais élargir la page.
  it('enveloppe la table des comptes dans un conteneur .table-scroll', () => {
    const host = fixture.nativeElement as HTMLElement;
    const table = host.querySelector('table[mat-table]');
    expect(table).not.toBeNull();
    const wrap = table!.closest('.table-scroll');
    expect(wrap).not.toBeNull();
  });
});

describe('AuthService.isAdmin', () => {
  function tokenWithRole(role: string): string {
    return `header.${btoa(JSON.stringify({ role }))}.sig`;
  }

  it('détecte le rôle ADMIN depuis le claim du JWT', () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const auth = TestBed.inject(AuthService);

    auth.storeToken(tokenWithRole('ADMIN'));
    expect(auth.isAdmin()).toBeTrue();

    auth.storeToken(tokenWithRole('USER'));
    expect(auth.isAdmin()).toBeFalse();

    auth.clearToken();
  });
});
