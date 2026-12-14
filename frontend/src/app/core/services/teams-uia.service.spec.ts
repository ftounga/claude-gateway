import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';

import { TeamsUiaService } from './teams-uia.service';

/** F-299 / SF-299-02 — la liste des non lues, puis le relevé. */
describe('TeamsUiaService (F-299)', () => {
  let service: TeamsUiaService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    service = TestBed.inject(TeamsUiaService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('liste les non lues sans rien ouvrir (GET), puis relève avec la portée unread', () => {
    service.unreadList('w 1').subscribe();
    const list = http.expectOne('/api/workspaces/w%201/teams-uia/unread');
    expect(list.request.method).toBe('GET');
    list.flush({ originTitle: 'Emma', originFound: true, conversations: [], estimateSeconds: 0, announce: null,
      notice: null });

    service.collect('w1', false, 'unread').subscribe();
    const collect = http.expectOne('/api/workspaces/w1/teams-uia/collect?scope=unread');
    expect(collect.request.method).toBe('POST');
    collect.flush({});
  });
});
