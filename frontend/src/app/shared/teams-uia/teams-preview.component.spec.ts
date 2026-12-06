import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideNoopAnimations } from '@angular/platform-browser/animations';

import { TeamsUiaCollectResult } from '../../core/services/teams-uia.service';
import { TeamsPreviewComponent } from './teams-preview.component';

/** Données fictives uniquement. */
export function fakePreview(over: Partial<TeamsUiaCollectResult> = {}): TeamsUiaCollectResult {
  return {
    id: 'c1',
    title: 'Projet Alpha | Général',
    newCount: 2,
    totalCount: 5,
    block: 'Conversation Teams « Projet Alpha | Général » — 2 nouveaux messages',
    deposits: [],
    imageNotice: null,
    messages: [
      { id: '1', author: 'Naïma Kherbouche', mine: false, timestamp: 'mercredi 2 décembre 2026 10:39',
        timestampIso: '2026-12-02T10:39', time: '02/12 10:39', text: 'Le lot 4 est prêt <b>à relire</b>.',
        links: ['https://exemple.fr/lot4', 'javascript:alert(1)'], hasImage: true, fresh: true },
      { id: '2', author: null, mine: true, timestamp: null, timestampIso: null, time: '02/12 10:41',
        text: 'Je regarde.', links: [], hasImage: false, fresh: true },
    ],
    usualSubject: null,
    includeAll: false,
    ...over,
  };
}

describe('TeamsPreviewComponent (F-285 / SF-285-02)', () => {
  let fixture: ComponentFixture<TeamsPreviewComponent>;
  let http: HttpTestingController;
  const emitted: string[] = [];

  beforeEach(() => {
    emitted.length = 0;
    TestBed.configureTestingModule({
      imports: [TeamsPreviewComponent],
      providers: [provideHttpClient(), provideHttpClientTesting(), provideNoopAnimations()],
    });
    fixture = TestBed.createComponent(TeamsPreviewComponent);
    http = TestBed.inject(HttpTestingController);
    fixture.componentInstance.add.subscribe(() => emitted.push('add'));
    fixture.componentInstance.cancel.subscribe(() => emitted.push('cancel'));
    fixture.componentInstance.includeAll.subscribe(() => emitted.push('all'));
    fixture.componentInstance.openSubject.subscribe((id) => emitted.push(`open:${id}`));
    fixture.componentRef.setInput('subjectName', 'Lot 4');
  });

  afterEach(() => {
    http.verify();
    fixture.destroy();
  });

  function root(): HTMLElement {
    return fixture.nativeElement as HTMLElement;
  }

  it('montre la lecture en cours : le poste, le sujet visé et des bulles fantômes', () => {
    fixture.componentRef.setInput('loading', true);
    fixture.componentRef.setInput('hostName', 'PORTABLE-01');
    fixture.detectChanges();
    expect(root().textContent).toContain('Lecture de Teams sur PORTABLE-01…');
    expect(root().textContent).toContain('→ Lot 4');
    expect(root().querySelectorAll('.tp__ghost').length).toBe(3);
    expect(root().querySelector('.tp__add')).toBeNull();
  });

  it('montre les bulles : les autres à gauche, les miennes à droite, badge et sujet visé', () => {
    fixture.componentRef.setInput('preview', fakePreview());
    fixture.detectChanges();
    const rows = root().querySelectorAll('.tb__row');
    expect(rows.length).toBe(2);
    expect(rows[0].classList).not.toContain('tb__row--mine');
    expect(rows[0].querySelector('.tb__avatar')?.textContent?.trim()).toBe('NK');
    expect(rows[1].classList).toContain('tb__row--mine');
    expect(rows[1].textContent).toContain('Moi');
    expect(root().querySelector('.tp__badge')?.textContent).toContain('2 nouveaux');
    expect(root().querySelector('.tp__title')?.textContent).toContain('Projet Alpha | Général');
    expect(root().textContent).toContain('Image dans le message');
  });

  it('échappe le texte Teams et ne rend cliquables que les liens web', () => {
    fixture.componentRef.setInput('preview', fakePreview());
    fixture.detectChanges();
    const text = root().querySelector('.tb__text') as HTMLElement;
    expect(text.textContent).toContain('<b>à relire</b>');
    expect(text.querySelector('b')).toBeNull();
    const links = Array.from(root().querySelectorAll('a.tb__link')) as HTMLAnchorElement[];
    expect(links.length).toBe(1);
    expect(links[0].getAttribute('href')).toBe('https://exemple.fr/lot4');
    expect(links[0].getAttribute('rel')).toBe('noopener noreferrer');
  });

  it('Entrée ajoute (Ajouter est focalisé), Échap annule', () => {
    fixture.componentRef.setInput('preview', fakePreview());
    fixture.detectChanges();
    const add = root().querySelector('.tp__add') as HTMLButtonElement;
    expect(document.activeElement).toBe(add);
    add.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    root().querySelector('.tp')!.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    expect(emitted).toEqual(['add', 'cancel']);
  });

  it('propose « Tout inclure » quand des messages visibles ne sont pas sélectionnés', () => {
    fixture.componentRef.setInput('preview', fakePreview());
    fixture.detectChanges();
    (root().querySelector('.tp__all') as HTMLButtonElement).click();
    expect(emitted).toEqual(['all']);
    fixture.componentRef.setInput('preview', fakePreview({ includeAll: true, newCount: 5 }));
    fixture.detectChanges();
    expect(root().querySelector('.tp__all')).toBeNull();
  });

  it('dit quand rien n\'est nouveau, Ajouter grisé', () => {
    fixture.componentRef.setInput('preview', fakePreview({ newCount: 0, block: null, messages: [] }));
    fixture.detectChanges();
    expect(root().textContent).toContain('Aucun nouveau message dans « Projet Alpha | Général »');
    expect((root().querySelector('.tp__add') as HTMLButtonElement).disabled).toBeTrue();
    root().querySelector('.tp')!.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    expect(emitted).toEqual([]);
  });

  it('avertit quand la conversation part d\'habitude dans un autre sujet', () => {
    fixture.componentRef.setInput('preview', fakePreview({ usualSubject: { id: 'w2', name: 'Facturation' } }));
    fixture.detectChanges();
    const warn = root().querySelector('.tp__warn') as HTMLElement;
    expect(warn.getAttribute('role')).toBe('alert');
    expect(warn.textContent).toContain('Cette conversation part d\'habitude dans « Facturation »');
    (warn.querySelector('.tp__warn-open') as HTMLButtonElement).click();
    expect(emitted).toEqual(['open:w2']);
  });

  // F-285 / SF-285-03 — la carte du raccourci en attente : Valider / Écarter, sans voler le focus.
  it('carte en attente : dit le raccourci, Valider (Entrée) et Écarter (Échap), sans prendre le focus', () => {
    const input = document.createElement('input');
    document.body.appendChild(input);
    input.focus();
    fixture.componentRef.setInput('pending', true);
    fixture.componentRef.setInput('preview', fakePreview());
    fixture.detectChanges();
    expect(document.activeElement).toBe(input);
    expect(root().textContent).toContain('Raccourci, en attente de validation');
    expect(root().querySelector('.tp__add')?.textContent).toContain('Valider');
    expect(root().querySelector('.tp__cancel')?.textContent).toContain('Écarter');
    expect(root().querySelector('.tp__all')).toBeNull();
    root().querySelector('.tp')!.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    root().querySelector('.tp')!.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    expect(emitted).toEqual(['add', 'cancel']);
    input.remove();
  });

  it('charge la vignette de la capture jointe', () => {
    fixture.componentRef.setInput('workspaceId', 'w1');
    fixture.componentRef.setInput('preview', fakePreview({
      deposits: [{ id: 'd1', path: '.atelier/entrees/teams-capture.jpg', size: 10, target: 'RUNNER' }],
    }));
    fixture.detectChanges();
    http.expectOne('/api/workspaces/w1/deposits/d1/content').flush(new Blob(['x'], { type: 'image/jpeg' }));
    fixture.detectChanges();
    expect(root().querySelector('.tp__capture img')).not.toBeNull();
  });
});
