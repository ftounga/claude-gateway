import { HttpErrorResponse, HttpHeaders, HttpResponse } from '@angular/common/http';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { provideNoopAnimations } from '@angular/platform-browser/animations';
import { of, throwError } from 'rxjs';

import { GeneratedDocumentSpace, HostGeneratedDocument } from '../../core/models/generated-documents.models';
import { ExportService } from '../../core/services/export.service';
import { GeneratedDocumentsService } from '../../core/services/generated-documents.service';
import {
  GENERATED_DOCUMENTS_PAGE_SIZE,
  GeneratedDocumentsPanelComponent,
  documentSize,
} from './generated-documents-panel.component';

/** F-281 / SF-281-03 — l'onglet Documents d'un poste (Forge) ou d'un client (Vigie). */
describe('GeneratedDocumentsPanelComponent', () => {
  let fixture: ComponentFixture<GeneratedDocumentsPanelComponent>;
  let service: jasmine.SpyObj<GeneratedDocumentsService>;
  let files: jasmine.SpyObj<ExportService>;
  let dialog: jasmine.SpyObj<MatDialog>;
  let snackBar: jasmine.SpyObj<MatSnackBar>;
  let dialogAnswer: unknown;

  const pdf = (id = 'd1'): HostGeneratedDocument => ({
    id, kind: 'PDF', title: "Note d'archi", fileName: 'note-d-archi.pdf', sourcePageId: 'p1', currentVersion: 4,
    versionCount: 2, sizeBytes: 300 * 1024, createdAt: '2026-12-01T10:00:00Z', updatedAt: '2026-12-02T10:00:00Z',
    workspaceId: 'w1', workspaceName: 'secrets-azure-devops',
  });
  const docx: HostGeneratedDocument = {
    id: 'd2', kind: 'DOCX', title: 'Compte rendu', fileName: 'livrables/compte-rendu.docx', sourcePageId: null,
    currentVersion: 1, versionCount: 1, sizeBytes: 2048, createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-01T10:00:00Z', workspaceId: 'w2', workspaceName: 'migration-azure',
  };
  const blob = (): HttpResponse<Blob> =>
    new HttpResponse({ body: new Blob(['%PDF']), headers: new HttpHeaders(), status: 200 });

  function build(list: HostGeneratedDocument[] | 'error' = [pdf(), docx],
    space: GeneratedDocumentSpace = 'FORGE'): HTMLElement {
    service = jasmine.createSpyObj<GeneratedDocumentsService>('GeneratedDocumentsService',
      ['listForHost', 'versions', 'file', 'remove']);
    service.listForHost.and.returnValue(
      list === 'error' ? throwError(() => new HttpErrorResponse({ status: 500 })) : of(list));
    service.file.and.returnValue(of(blob()));
    service.remove.and.returnValue(of(undefined));
    service.versions.and.returnValue(of([
      { version: 4, sizeBytes: 1024, createdAt: '2026-12-02T10:00:00Z' },
      { version: 3, sizeBytes: 1024, createdAt: '2026-12-01T10:00:00Z' },
    ]));
    files = jasmine.createSpyObj<ExportService>('ExportService', ['triggerDownload']);
    dialog = jasmine.createSpyObj<MatDialog>('MatDialog', ['open']);
    dialog.open.and.callFake((() => ({ afterClosed: () => of(dialogAnswer) })) as never);
    snackBar = jasmine.createSpyObj<MatSnackBar>('MatSnackBar', ['open']);
    TestBed.configureTestingModule({
      imports: [GeneratedDocumentsPanelComponent],
      providers: [
        provideNoopAnimations(),
        { provide: GeneratedDocumentsService, useValue: service },
        { provide: ExportService, useValue: files },
        { provide: MatDialog, useValue: dialog },
        { provide: MatSnackBar, useValue: snackBar },
      ],
    });
    fixture = TestBed.createComponent(GeneratedDocumentsPanelComponent);
    fixture.componentRef.setInput('hostId', 'h1');
    fixture.componentRef.setInput('space', space);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  afterEach(() => TestBed.resetTestingModule());

  it('lit les documents du poste dans son espace : une carte par document, avec son sujet et son origine', () => {
    const root = build();

    expect(service.listForHost).toHaveBeenCalledOnceWith('h1', 'FORGE');
    const cards = root.querySelectorAll('.gen-docs__card');
    expect(cards.length).toBe(2);
    expect(cards[0].textContent).toContain("Note d'archi");
    expect(cards[0].textContent).toContain('PDF · v4');
    expect(cards[0].textContent).toContain('Sujet : secrets-azure-devops');
    expect(cards[0].textContent).toContain('Version 4 de la page');
    expect(cards[0].querySelector('.gen-docs__page-link')!.getAttribute('href')).toBe('/pages/p1');
    expect(cards[1].textContent).toContain('Word · v1');
    expect(cards[1].textContent).toContain('Sujet : migration-azure');
    expect(cards[1].textContent).toContain('livrables/compte-rendu.docx');
  });

  it('dans la Vigie, lit l’espace VIGIE', () => {
    build([], 'VIGIE');
    expect(service.listForHost).toHaveBeenCalledOnceWith('h1', 'VIGIE');
  });

  it("l'aperçu n'est proposé qu'au PDF ; Télécharger à tous", () => {
    const root = build();
    const cards = root.querySelectorAll('.gen-docs__card');
    expect(cards[0].querySelector('.gen-docs__preview')).not.toBeNull();
    expect(cards[1].querySelector('.gen-docs__preview')).toBeNull();
    expect(cards[1].querySelector('.gen-docs__download')).not.toBeNull();
  });

  it('Télécharger demande la pièce jointe de la version courante, sous le sujet du document', () => {
    const root = build();
    const cards = root.querySelectorAll('.gen-docs__card');
    (cards[1].querySelector('.gen-docs__download') as HTMLButtonElement).click();

    expect(service.file).toHaveBeenCalledOnceWith('w2', 'd2', 1, true);
    expect(files.triggerDownload).toHaveBeenCalledTimes(1);
  });

  it("Aperçu ouvre l'onglet AVANT l'appel, puis y charge le fichier en ligne", () => {
    const tab = { location: { href: '' }, close: jasmine.createSpy('close') };
    spyOn(window, 'open').and.returnValue(tab as never);
    const root = build();
    (root.querySelector('.gen-docs__preview') as HTMLButtonElement).click();

    expect(window.open).toHaveBeenCalledWith('', '_blank');
    expect(service.file).toHaveBeenCalledOnceWith('w1', 'd1', 4, false);
    expect(tab.location.href).toMatch(/^blob:/);
  });

  it('un fichier indisponible le dit', () => {
    const root = build();
    service.file.and.returnValue(throwError(() => new HttpErrorResponse({ status: 404 })));
    (root.querySelector('.gen-docs__download') as HTMLButtonElement).click();
    expect(snackBar.open).toHaveBeenCalledWith('Fichier indisponible.', 'Fermer', jasmine.any(Object));
  });

  it('les versions antérieures se déplient et se téléchargent', () => {
    const root = build();
    (root.querySelector('.gen-docs__versions-toggle') as HTMLButtonElement).click();
    fixture.detectChanges();

    expect(service.versions).toHaveBeenCalledOnceWith('w1', 'd1');
    const rows = root.querySelectorAll('.gen-docs__version');
    expect(rows.length).toBe(2);
    (rows[1].querySelector('.gen-docs__version-download') as HTMLButtonElement).click();
    expect(service.file).toHaveBeenCalledWith('w1', 'd1', 3, true);
  });

  it('supprimer demande confirmation : annulé, rien ; confirmé, la carte disparaît', () => {
    const root = build();
    dialogAnswer = false;
    (root.querySelector('.gen-docs__delete') as HTMLButtonElement).click();
    expect(service.remove).not.toHaveBeenCalled();

    dialogAnswer = true;
    (root.querySelector('.gen-docs__delete') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(service.remove).toHaveBeenCalledOnceWith('w1', 'd1');
    expect(root.querySelectorAll('.gen-docs__card').length).toBe(1);
  });

  it('vide : dit ce qui apparaîtra ici ; illisible : le dit', () => {
    expect(build([]).textContent).toContain('Aucun document généré ici');
    TestBed.resetTestingModule();
    expect(build('error').textContent).toContain("Les documents n'ont pas pu être lus");
  });

  it('pagine au-delà de douze documents', () => {
    const many = Array.from({ length: GENERATED_DOCUMENTS_PAGE_SIZE + 1 }, (_, i) => pdf(`d${i}`));
    const root = build(many);
    expect(root.querySelectorAll('.gen-docs__card').length).toBe(GENERATED_DOCUMENTS_PAGE_SIZE);
    expect(root.querySelector('mat-paginator')).not.toBeNull();
  });

  it('taille lisible', () => {
    expect(documentSize(2048)).toBe('2 Ko');
    expect(documentSize(2.5 * 1024 * 1024)).toBe('2,5 Mo');
  });
});
