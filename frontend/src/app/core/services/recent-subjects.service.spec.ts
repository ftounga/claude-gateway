import { TestBed } from '@angular/core/testing';
import { signal } from '@angular/core';

import { AuthService } from './auth.service';
import { RECENT_SUBJECTS_MAX, RecentSubjectsService } from './recent-subjects.service';

/** F-294 / SF-294-01 — récents par compte, brouillons par sujet. */
describe('RecentSubjectsService (F-294 / SF-294-01)', () => {
  const user = signal<string | null>('u-A');
  let service: RecentSubjectsService;

  function clearStorage(): void {
    for (const store of [localStorage, sessionStorage]) {
      Object.keys(store).filter((k) => k.startsWith('cg.subjects.')).forEach((k) => store.removeItem(k));
    }
  }

  beforeEach(() => {
    clearStorage();
    user.set('u-A');
    TestBed.configureTestingModule({
      providers: [{ provide: AuthService, useValue: { userId: user } }],
    });
    service = TestBed.inject(RecentSubjectsService);
  });

  afterEach(() => clearStorage());

  const ids = () => service.entries().map((e) => e.id);
  const all = (...list: string[]) => list.map((id) => ({ id }));

  it('ordre d\'usage : le dernier ouvert en tête, sans doublon', () => {
    service.visit('a', 1);
    service.visit('b', 2);
    service.visit('c', 3);
    service.visit('a', 4);

    expect(ids()).toEqual(['a', 'c', 'b']);
  });

  it('borné à douze sujets', () => {
    for (let i = 0; i < RECENT_SUBJECTS_MAX + 3; i++) {
      service.visit(`s${i}`, i);
    }
    expect(service.entries().length).toBe(RECENT_SUBJECTS_MAX);
    expect(ids()[0]).toBe(`s${RECENT_SUBJECTS_MAX + 2}`);
  });

  it('quitter un sujet note le dernier passage sans changer l\'ordre', () => {
    service.visit('a', 1);
    service.visit('b', 2);
    service.leave('a', 50);

    expect(ids()).toEqual(['b', 'a']);
    expect(service.lastSeen('a')).toBe(50);
    expect(service.lastSeen('inconnu')).toBeNull();
  });

  it('filtre par la liste servie : un sujet supprimé, fusionné ou étranger n\'apparaît pas', () => {
    service.visit('a', 1);
    service.visit('supprime', 2);
    service.visit('b', 3);

    expect(service.recents(all('a', 'b')).map((e) => e.id)).toEqual(['b', 'a']);
  });

  it('isolation par compte : le compte B ne voit ni les récents ni les brouillons du compte A', () => {
    service.visit('a', 1);
    service.saveDraft('a', 'secret de A');

    user.set('u-B');
    expect(service.entries()).toEqual([]);
    expect(service.draftOf('a')).toBe('');

    user.set('u-A');
    expect(ids()).toEqual(['a']);
    expect(service.draftOf('a')).toBe('secret de A');
  });

  it('brouillons : rangés par sujet, vidés = retirés, relus depuis le stockage de session', () => {
    service.saveDraft('a', 'pour A');
    service.saveDraft('b', 'pour B');
    service.saveDraft('b', '   ');

    expect(service.draftOf('a')).toBe('pour A');
    expect(service.draftOf('b')).toBe('');
    expect(sessionStorage.getItem('cg.subjects.draft.u-A.a')).toBe('pour A');
    expect(sessionStorage.getItem('cg.subjects.draft.u-A.b')).toBeNull();

    // Un service neuf (rechargement de l'onglet) relit le stockage de session.
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({ providers: [{ provide: AuthService, useValue: { userId: user } }] });
    expect(TestBed.inject(RecentSubjectsService).draftOf('a')).toBe('pour A');
  });

  it('contenu altéré : ignoré, jamais d\'exception', () => {
    localStorage.setItem('cg.subjects.recent.u-A', '{pas du json');
    expect(service.entries()).toEqual([]);
    localStorage.setItem('cg.subjects.recent.u-A', JSON.stringify([{ id: 'a', openedAt: 1, seenAt: 1 }, { id: 3 }, null]));
    service.visit('b', 2);
    expect(ids()).toEqual(['b', 'a']);
  });

  it('stockage indisponible : rien ne casse, le brouillon reste en mémoire', () => {
    spyOn(Storage.prototype, 'setItem').and.throwError('quota');
    spyOn(Storage.prototype, 'getItem').and.throwError('denied');

    expect(() => service.visit('a', 1)).not.toThrow();
    expect(service.entries()).toEqual([]);
    service.saveDraft('a', 'en mémoire');
    expect(service.draftOf('a')).toBe('en mémoire');
  });

  it('sans compte connu : rien n\'est écrit', () => {
    user.set(null);
    service.visit('a', 1);
    expect(service.entries()).toEqual([]);
    expect(Object.keys(localStorage).some((k) => k.startsWith('cg.subjects.recent.'))).toBeFalse();
  });
});
