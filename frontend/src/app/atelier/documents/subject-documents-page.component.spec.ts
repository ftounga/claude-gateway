import { HttpErrorResponse, HttpHeaders, HttpResponse } from '@angular/common/http';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { provideNoopAnimations } from '@angular/platform-browser/animations';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { of, throwError } from 'rxjs';

import { WorkspaceDetail } from '../../core/models/atelier.models';
import { GeneratedDocument } from '../../core/models/generated-documents.models';
import { AtelierService } from '../../core/services/atelier.service';
import { ExportService } from '../../core/services/export.service';
import { GeneratedDocumentsService } from '../../core/services/generated-documents.service';
import {
  SUBJECT_DOCUMENTS_PAGE_SIZE,
  SubjectDocumentsPageComponent,
  documentSize,
} from './subject-documents-page.component';

/** F-281 / SF-281-02 — l'espace Documents d'un sujet. */
describe('SubjectDocumentsPageComponent', () => {
  let fixture: ComponentFixture<SubjectDocumentsPageComponent>;
  let service: jasmine.SpyObj<GeneratedDocumentsService>;
  let files: jasmine.SpyObj<ExportService>;
  let dialog: jasmine.SpyObj<MatDialog>;
  let snackBar: jasmine.SpyObj<MatSnackBar>;
  let dialogAnswer: unknown;

  const pdf = (id = 'd1'): GeneratedDocument => ({
    id, kind: 'PDF', title: "Note d'archi", fileName: 'note-d-archi.pdf', sourcePageId: 'p1', currentVersion: 4,
    versionCount: 2, sizeBytes: 300 * 1024, createdAt: '2026-12-01T10:00:00Z', updatedAt: '2026-12-02T10:00:00Z',
  });
  const docx: GeneratedDocument = {
    id: 'd2', kind: 'DOCX', title: 'Compte rendu', fileName: 'livrables/compte-rendu.docx', sourcePageId: null,
    currentVersion: 1, versionCount: 1, sizeBytes: 2048, createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-01T10:00:00Z',
  };
  const blob = (): HttpResponse<Blob> =>
    new HttpResponse({ body: new Blob(['%PDF']), headers: new HttpHeaders(), status: 200 });

  function build(list: GeneratedDocument[] | 'error' = [pdf(), docx]): HTMLElement {
    service = jasmine.createSpyObj<GeneratedDocumentsService>('GeneratedDocumentsService',
      ['list', 'versions', 'file', 'remove']);
    service.list.and.returnValue(list === 'error' ? throwError(() => new HttpErrorResponse({ status: 500 })) : of(list));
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
    const atelier = jasmine.createSpyObj<AtelierService>('AtelierService', ['getWorkspace']);
    atelier.getWorkspace.and.returnValue(of({ name: 'secrets-azure-devops' } as unknown as WorkspaceDetail));
    TestBed.configureTestingModule({
      imports: [SubjectDocumentsPageComponent],
      providers: [
        provideNoopAnimations(),
        { provide: ActivatedRoute, useValue: { paramMap: of(convertToParamMap({ id: 'w1' })) } },
        { provide: AtelierService, useValue: atelier },
        { provide: GeneratedDocumentsService, useValue: service },
        { provide: ExportService, useValue: files },
        { provide: MatDialog, useValue: dialog },
        { provide: MatSnackBar, useValue: snackBar },
      ],
    });
    fixture = TestBed.createComponent(SubjectDocumentsPageComponent);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  afterEach(() => TestBed.resetTestingModule());

  it('une carte par document : type, titre, version, origine (page du PDF, fichier déposé du Word)', () => {
    const root = build();

    expect(service.list).toHaveBeenCalledOnceWith('w1');
    expect(root.textContent).toContain('secrets-azure-devops');
    const cards = root.querySelectorAll('.documents-page__card');
    expect(cards.length).toBe(2);
    expect(cards[0].textContent).toContain("Note d'archi");
    expect(cards[0].textContent).toContain('PDF · v4');
    expect(cards[0].textContent).toContain('Version 4 de la page');
    expect(cards[0].querySelector('.documents-page__page-link')!.getAttribute('href')).toBe('/pages/p1');
    expect(cards[1].textContent).toContain('Word · v1');
    expect(cards[1].textContent).toContain('livrables/compte-rendu.docx');
  });

  it("l'aperçu n'est proposé qu'au PDF ; Télécharger à tous", () => {
    const root = build();
    const cards = root.querySelectorAll('.documents-page__card');
    expect(cards[0].querySelector('.documents-page__preview')).not.toBeNull();
    expect(cards[1].querySelector('.documents-page__preview')).toBeNull();
    expect(cards[1].querySelector('.documents-page__download')).not.toBeNull();
  });

  it('Télécharger demande la pièce jointe de la version courante', () => {
    const root = build();
    (root.querySelector('.documents-page__card .documents-page__download') as HTMLButtonElement).click();

    expect(service.file).toHaveBeenCalledOnceWith('w1', 'd1', 4, true);
    expect(files.triggerDownload).toHaveBeenCalledTimes(1);
  });

  it("Aperçu ouvre l'onglet AVANT l'appel, puis y charge le fichier en ligne", () => {
    const tab = { location: { href: '' }, close: jasmine.createSpy('close') };
    spyOn(window, 'open').and.returnValue(tab as never);
    const root = build();
    (root.querySelector('.documents-page__preview') as HTMLButtonElement).click();

    expect(window.open).toHaveBeenCalledWith('', '_blank');
    expect(service.file).toHaveBeenCalledOnceWith('w1', 'd1', 4, false);
    expect(tab.location.href).toMatch(/^blob:/);
  });

  it('les versions antérieures se déplient et se téléchargent', () => {
    const root = build();
    (root.querySelector('.documents-page__versions-toggle') as HTMLButtonElement).click();
    fixture.detectChanges();

    expect(service.versions).toHaveBeenCalledOnceWith('w1', 'd1');
    const rows = root.querySelectorAll('.documents-page__version');
    expect(rows.length).toBe(2);
    (rows[1].querySelector('.documents-page__version-download') as HTMLButtonElement).click();
    expect(service.file).toHaveBeenCalledWith('w1', 'd1', 3, true);
  });

  it('supprimer demande confirmation : annulé, rien ; confirmé, la carte disparaît', () => {
    const root = build();
    dialogAnswer = false;
    (root.querySelector('.documents-page__delete') as HTMLButtonElement).click();
    expect(service.remove).not.toHaveBeenCalled();

    dialogAnswer = true;
    (root.querySelector('.documents-page__delete') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(service.remove).toHaveBeenCalledOnceWith('w1', 'd1');
    expect(root.querySelectorAll('.documents-page__card').length).toBe(1);
  });

  it('vide : dit ce qui apparaîtra ici ; illisible : le dit', () => {
    expect(build([]).textContent).toContain('Aucun document généré dans ce sujet');
    TestBed.resetTestingModule();
    expect(build('error').textContent).toContain('Documents indisponibles');
  });

  it('pagine au-delà de douze documents', () => {
    const many = Array.from({ length: SUBJECT_DOCUMENTS_PAGE_SIZE + 1 }, (_, i) => pdf(`d${i}`));
    const root = build(many);
    expect(root.querySelectorAll('.documents-page__card').length).toBe(SUBJECT_DOCUMENTS_PAGE_SIZE);
    expect(root.querySelector('mat-paginator')).not.toBeNull();
  });

  it('taille lisible', () => {
    expect(documentSize(2048)).toBe('2 Ko');
    expect(documentSize(2.5 * 1024 * 1024)).toBe('2,5 Mo');
  });
});
