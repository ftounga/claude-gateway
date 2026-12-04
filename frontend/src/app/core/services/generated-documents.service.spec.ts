import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import { GeneratedDocumentsService } from './generated-documents.service';

/** F-281 / SF-281-02 — les appels de l'espace Documents, sous le sujet, sans identifiant de compte. */
describe('GeneratedDocumentsService', () => {
  let service: GeneratedDocumentsService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    service = TestBed.inject(GeneratedDocumentsService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('liste, versions, suppression', () => {
    service.list('w1').subscribe();
    http.expectOne({ method: 'GET', url: '/api/workspaces/w1/documents' }).flush([]);
    service.versions('w1', 'd1').subscribe();
    http.expectOne({ method: 'GET', url: '/api/workspaces/w1/documents/d1/versions' }).flush([]);
    service.remove('w1', 'd1').subscribe();
    http.expectOne({ method: 'DELETE', url: '/api/workspaces/w1/documents/d1' }).flush(null);
  });

  it('le fichier en blob : en ligne par défaut, en pièce jointe avec download', () => {
    service.file('w1', 'd1', 3, false).subscribe();
    const inline = http.expectOne((r) => r.url === '/api/workspaces/w1/documents/d1/versions/3/file');
    expect(inline.request.responseType).toBe('blob');
    expect(inline.request.params.has('download')).toBeFalse();
    inline.flush(new Blob(['x']));

    service.file('w1', 'd1', 3, true).subscribe();
    const attached = http.expectOne((r) => r.url === '/api/workspaces/w1/documents/d1/versions/3/file');
    expect(attached.request.params.get('download')).toBe('true');
    attached.flush(new Blob(['x']));
  });
});
