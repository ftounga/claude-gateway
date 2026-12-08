import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';

import { AuthService } from './auth.service';
import { DeviceBadgeService } from './device-badge.service';

/** F-289 / SF-289-05 — le pré-badgeage silencieux. */
describe('DeviceBadgeService', () => {
  let token: ReturnType<typeof signal<string | null>>;
  let http: HttpTestingController;
  let service: DeviceBadgeService;
  let router: jasmine.SpyObj<Router>;

  beforeEach(() => {
    token = signal<string | null>(null);
    router = jasmine.createSpyObj<Router>('Router', ['navigate']);
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: AuthService, useValue: { token: () => token() } },
        { provide: Router, useValue: router },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    service = TestBed.inject(DeviceBadgeService);
  });

  afterEach(() => http.verify());

  it('ne demande AUCUN badge sans session (visiteur anonyme)', () => {
    service.start();
    TestBed.flushEffects();

    http.expectNone('/api/devices/badge');
  });

  it('demande le badge dès qu’une session existe, avec son jeton, une seule fois par jeton', () => {
    service.start();
    token.set('jwt-1');
    TestBed.flushEffects();

    const req = http.expectOne('/api/devices/badge');
    expect(req.request.method).toBe('POST');
    expect(req.request.headers.get('Authorization')).toBe('Bearer jwt-1');
    req.flush({ deviceId: 'd1', created: true });

    service.ensure('jwt-1');
    http.expectNone('/api/devices/badge');
  });

  it('redemande le badge après une nouvelle connexion (nouveau jeton)', () => {
    service.start();
    token.set('jwt-1');
    TestBed.flushEffects();
    http.expectOne('/api/devices/badge').flush({});

    token.set('jwt-2');
    TestBed.flushEffects();

    const req = http.expectOne('/api/devices/badge');
    expect(req.request.headers.get('Authorization')).toBe('Bearer jwt-2');
    req.flush({});
  });

  it('reste silencieux sur un refus : aucune redirection vers /login, nouvel essai possible', () => {
    service.ensure('perime');
    http.expectOne('/api/devices/badge').flush({}, { status: 401, statusText: 'Unauthorized' });

    expect(router.navigate).not.toHaveBeenCalled();
    service.ensure('perime');
    http.expectOne('/api/devices/badge').flush({});
  });
});
