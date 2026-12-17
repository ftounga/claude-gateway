import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import { BackgroundProcessService, DISMISSED_KEY, DISMISSED_MAX } from './background-process.service';

describe('BackgroundProcessService — travaux retirés du bandeau (SF-293-05)', () => {
  function fresh(): BackgroundProcessService {
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    return TestBed.inject(BackgroundProcessService);
  }

  beforeEach(() => localStorage.removeItem(DISMISSED_KEY));
  afterEach(() => localStorage.removeItem(DISMISSED_KEY));

  it('retient les travaux retirés sur l\'appareil, sans doublon', () => {
    const service = fresh();
    service.dismiss('a');
    service.dismiss('b');
    service.dismiss('a');
    expect(service.dismissed()).toEqual(['b', 'a']);
    expect(fresh().dismissed()).toEqual(['b', 'a']);
  });

  it('garde ceux qu\'un autre onglet a retirés entre-temps', () => {
    const service = fresh();
    localStorage.setItem(DISMISSED_KEY, '["autre"]');
    service.dismiss('a');
    expect(service.dismissed()).toEqual(['autre', 'a']);
  });

  it('borne la liste : les plus anciens sont oubliés', () => {
    localStorage.setItem(DISMISSED_KEY, JSON.stringify(Array.from({ length: DISMISSED_MAX }, (_, i) => `p${i}`)));
    const service = fresh();
    service.dismiss('neuf');
    expect(service.dismissed().length).toBe(DISMISSED_MAX);
    expect(service.dismissed()).not.toContain('p0');
    expect(service.dismissed()).toContain('neuf');
  });

  it('stockage altéré ou en panne : rien ne casse, le retrait vaut pour la session', () => {
    localStorage.setItem(DISMISSED_KEY, '{abîmé');
    expect(fresh().dismissed()).toEqual([]);
    localStorage.setItem(DISMISSED_KEY, '["a", 3, null]');
    const service = fresh();
    expect(service.dismissed()).toEqual(['a']);
    spyOn(Storage.prototype, 'setItem').and.throwError('plein');
    service.dismiss('b');
    expect(service.dismissed()).toEqual(['a', 'b']);
  });
});
