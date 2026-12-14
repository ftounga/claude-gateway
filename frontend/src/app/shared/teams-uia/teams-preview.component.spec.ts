import { ComponentFixture, TestBed, discardPeriodicTasks, fakeAsync, tick } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideNoopAnimations } from '@angular/platform-browser/animations';

import { TeamsUiaCollectResult, TeamsUnreadList } from '../../core/services/teams-uia.service';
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
    fixture.componentRef.setInput('scope', 'screen');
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

  // ------------------------------------------------------------------ F-298 / SF-298-02

  it('pendant la remontée : « Remonte la conversation… » et un compteur de secondes', fakeAsync(() => {
    fixture.componentRef.setInput('hostName', 'EDENRED');
    fixture.componentRef.setInput('loading', true);
    fixture.detectChanges();
    expect(root().querySelector('.tp__title')?.textContent).toContain('Remonte la conversation sur EDENRED');
    tick(3000);
    fixture.detectChanges();
    expect(root().querySelector('.tp__elapsed')?.textContent).toContain('3 s');
    fixture.componentRef.setInput('loading', false);
    fixture.detectChanges();
    discardPeriodicTasks();
  }));

  it("à l'écran : le libellé de lecture de F-285, sans compteur", () => {
    fixture.componentRef.setInput('scope', 'screen');
    fixture.componentRef.setInput('loading', true);
    fixture.detectChanges();
    expect(root().querySelector('.tp__title')?.textContent).toContain('Lecture de Teams');
    expect(root().querySelector('.tp__elapsed')).toBeNull();
    fixture.componentRef.setInput('loading', false);
    fixture.detectChanges();
  });

  it("résumé : N messages, du … au …, raison d'arrêt et trace du défilement", () => {
    fixture.componentRef.setInput('preview', fakePreview({ history: {
      scope: 'last_read', count: 12, fromIso: '2026-12-09T16:03', toIso: '2026-12-14T11:39', scrolled: true,
      steps: 6, restored: true, stop: 'known', stopLabel: 'arrivé au dernier message déjà envoyé à ce sujet',
      trace: 'Teams a défilé vers le haut (6 pas) puis la vue a été remise en bas.', notice: null } }));
    fixture.detectChanges();
    expect(root().querySelector('.tp__history-count')?.textContent).toContain(
      '12 messages récupérés, du 09/12 16:03 au 14/12 11:39');
    expect(root().querySelector('.tp__history-stop')?.textContent).toContain('dernier message déjà envoyé');
    expect(root().querySelector('.tp__history-trace')?.textContent).toContain('remise en bas');
    expect(root().querySelector('.tp__history-trace--warn')).toBeNull();
  });

  it('vue non remise en bas, ou runner ancien : avertissement', () => {
    fixture.componentRef.setInput('preview', fakePreview({ history: {
      scope: 'last_read', count: 2, fromIso: null, toIso: null, scrolled: true, steps: 2, restored: false,
      stop: 'error', stopLabel: null, trace: "Teams a défilé ; la vue n'a pas pu être remise en bas.",
      notice: "Mettez à jour le runner de ce poste pour remonter l'historique." } }));
    fixture.detectChanges();
    expect(root().querySelectorAll('.tp__history-trace--warn').length).toBe(2);
    expect(root().querySelector('.tp__history-count')?.textContent).toContain('2 messages récupérés');
  });

  it('au-delà de 5 messages : une ligne par message, « Tout déplier » montre les bulles', () => {
    const messages = Array.from({ length: 7 }, (_, k) => ({ id: String(k), author: k % 2 ? null : 'Naïma K',
      mine: k % 2 === 1, timestamp: null, timestampIso: null, time: `09/12 10:0${k}`,
      text: `Ligne ${k}\n<b>suite</b>`, links: [], hasImage: false, fresh: true }));
    fixture.componentRef.setInput('preview', fakePreview({ messages, newCount: 7 }));
    fixture.detectChanges();
    const lines = root().querySelectorAll('.tp__line');
    expect(lines.length).toBe(7);
    expect(lines[0].querySelector('.tp__line-author')?.textContent).toContain('Naïma K');
    expect(lines[1].querySelector('.tp__line-author')?.textContent).toContain('Moi');
    expect(lines[0].querySelector('.tp__line-text')?.textContent).toBe('Ligne 0 <b>suite</b>');
    expect(root().querySelector('app-teams-bubbles')).toBeNull();
    (root().querySelector('.tp__unfold') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(root().querySelector('app-teams-bubbles')).not.toBeNull();
    expect(root().querySelector('.tp__line')).toBeNull();
  });

  // ------------------------------------------------------------------ F-299 / SF-299-02

  function unreadList(over: Partial<TeamsUnreadList> = {}): TeamsUnreadList {
    return {
      originTitle: 'Emma Martin',
      originFound: true,
      conversations: [{ label: 'Projet X', type: 'group', mention: true },
        { label: 'Point hebdo', type: 'meeting', mention: false }],
      estimateSeconds: 24,
      announce: 'Teams va passer au premier plan pendant ~24 s, puis reviendra sur « Emma Martin ». Les conversations'
        + ' relevées seront marquées lues dans Teams.',
      notice: '13 canaux non lus : les canaux ne sont pas relevés.',
      ...over,
    };
  }

  it('non lues : la liste et l\'annonce AVANT le relevé ; Relever (Entrée, focalisé) puis Échap', () => {
    const confirmed: string[] = [];
    fixture.componentInstance.confirmUnread.subscribe(() => confirmed.push('relever'));
    fixture.componentRef.setInput('scope', 'unread');
    fixture.componentRef.setInput('unreadList', unreadList());
    fixture.detectChanges();
    expect(root().querySelector('.tp__title')?.textContent).toContain('Conversations non lues (2)');
    const lines = root().querySelectorAll('.tp__unread-list .tp__line');
    expect(lines.length).toBe(2);
    expect(lines[0].textContent).toContain('Projet X');
    expect(lines[0].textContent).toContain('groupe');
    expect(lines[0].querySelector('.tp__mention')?.textContent).toBe('@');
    expect(lines[1].textContent).toContain('réunion');
    expect(root().querySelector('.tp__announce')?.textContent).toContain('premier plan pendant ~24 s');
    expect(root().querySelector('.tp__notice')?.textContent).toContain('13 canaux');
    const confirm = root().querySelector('.tp__confirm') as HTMLButtonElement;
    expect(confirm.textContent).toContain('Relever 2');
    expect(document.activeElement).toBe(confirm);
    confirm.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    root().querySelector('.tp')!.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    expect(confirmed).toEqual(['relever']);
    expect(emitted).toEqual(['cancel']);
  });

  it('non lues : aucune ⇒ Fermer seul ; origine introuvable ⇒ Relever désactivé', () => {
    fixture.componentRef.setInput('scope', 'unread');
    fixture.componentRef.setInput('unreadList', unreadList({ conversations: [], announce: null, notice: null }));
    fixture.detectChanges();
    expect(root().querySelector('.tp__title')?.textContent).toContain('Aucune conversation non lue');
    expect(root().querySelector('.tp__confirm')).toBeNull();
    expect(root().querySelector('.tp__cancel')?.textContent).toContain('Fermer');

    fixture.componentRef.setInput('unreadList', unreadList({ originFound: false, announce: null,
      notice: 'Ouvrez une conversation dans Teams' }));
    fixture.detectChanges();
    expect((root().querySelector('.tp__confirm') as HTMLButtonElement).disabled).toBeTrue();
    expect(root().querySelector('.tp__notice')?.textContent).toContain('Ouvrez une conversation');
  });

  it('non lues : recherche, puis relevé avec les secondes sur l\'estimation', fakeAsync(() => {
    fixture.componentRef.setInput('scope', 'unread');
    fixture.componentRef.setInput('loading', true);
    fixture.detectChanges();
    expect(root().textContent).toContain('Recherche des conversations non lues…');
    fixture.componentRef.setInput('unreadList', unreadList());
    fixture.detectChanges();
    tick(3000);
    fixture.detectChanges();
    expect(root().textContent).toContain('Relève 2 conversations non lues… Teams est au premier plan');
    expect(root().querySelector('.tp__elapsed')?.textContent).toContain('3 s / ~24 s');
    discardPeriodicTasks();
  }));

  it('non lues : récapitulatif par conversation, échec nommé, trace, intertitres repliés', () => {
    const msg = (id: string, conversation: string) => ({ id, author: 'Léa', mine: false, timestamp: null,
      timestampIso: null, time: '14/12 09:0' + id, text: 'texte ' + id, links: [], hasImage: false, fresh: true,
      conversation });
    fixture.componentRef.setInput('preview', fakePreview({
      title: 'Conversations non lues (2)', newCount: 6,
      messages: [msg('1', 'Projet X'), msg('2', 'Projet X'), msg('3', 'Projet X'), msg('4', 'Roster'),
        msg('5', 'Roster'), msg('6', 'Roster')],
      unread: { originTitle: 'Emma Martin', restored: false, durationMs: 42000,
        trace: 'Teams est passé au premier plan pendant 42 s mais n\'a pas pu revenir sur « Emma Martin »',
        notice: '1 conversation non lue masquée derrière « Voir plus »',
        groups: [
          { title: 'Projet X', type: 'group', mention: true, ok: true, error: null, count: 3, newCount: 3,
            fromIso: '2026-12-13T09:00', toIso: '2026-12-14T09:03', stopLabel: null },
          { title: 'Point hebdo', type: 'meeting', mention: false, ok: false,
            error: 'la conversation ne s\'est pas ouverte', count: 0, newCount: 0, fromIso: null, toIso: null,
            stopLabel: null },
          { title: 'Roster', type: 'group', mention: false, ok: true, error: null, count: 3, newCount: 3,
            fromIso: '2026-12-14T09:04', toIso: '2026-12-14T09:06', stopLabel: null },
        ] },
    }));
    fixture.detectChanges();
    const groups = root().querySelectorAll('.tp__group');
    expect(groups.length).toBe(3);
    expect(groups[0].textContent).toContain('3 messages, du 13/12 09:00 au 14/12 09:03');
    expect(groups[1].classList).toContain('tp__group--failed');
    expect(groups[1].textContent).toContain('non relevée : la conversation ne s\'est pas ouverte');
    expect(root().querySelector('.tp__unread .tp__history-trace--warn')?.textContent).toContain('pas pu revenir');
    expect(root().querySelector('.tp__unread')?.textContent).toContain('Voir plus');
    const headers = Array.from(root().querySelectorAll('.tp__line-group')).map((h) => h.textContent?.trim());
    expect(headers).toEqual(['Projet X', 'Roster']);
    (root().querySelector('.tp__unfold') as HTMLButtonElement).click();
    fixture.detectChanges();
    const bubbleHeaders = Array.from(root().querySelectorAll('.tb__group')).map((h) => h.textContent?.trim());
    expect(bubbleHeaders).toEqual(['Projet X', 'Roster']);
  });

  describe('F-302 / SF-302-02 — envoyés détectés', () => {
    const detected = { messageId: 'm1', blockIndex: 0, excerpt: 'Peux-tu valider la demande d’accès ?',
      recipient: 'Monica Dupont', score: 92, conversation: 'DUPONT Monica', teamsTime: '14/12 14:05' };
    const proposed = { messageId: 'm2', blockIndex: 1, excerpt: 'La recette est décalée à lundi.',
      recipient: null, score: 63, conversation: 'Projet Alpha | Général', teamsTime: '14/12 14:10' };

    it('montre les envoyés détectés et les propositions ; « Marquer envoyé » émet la proposition', () => {
      const marks: string[] = [];
      fixture.componentInstance.markProposed.subscribe((item) => marks.push(item.messageId));
      fixture.componentRef.setInput('preview', fakePreview({ detection: { detected: [detected], proposed: [proposed] } }));
      fixture.detectChanges();

      const lines = root().querySelectorAll('.tp__detect-line');
      expect(lines.length).toBe(2);
      expect(lines[0].textContent).toContain('Envoyé détecté');
      expect(lines[0].textContent).toContain('à Monica Dupont · DUPONT Monica · Teams 14/12 14:05 · 92 %');
      expect(lines[1].textContent).toContain('Peut-être envoyé');
      expect(lines[1].textContent).toContain('63 %');
      expect(lines[0].querySelector('.tp__detect-mark')).toBeNull();

      (lines[1].querySelector('.tp__detect-mark') as HTMLButtonElement).click();
      expect(marks).toEqual(['m2']);
    });

    it('une proposition marquée se lit « Marqué envoyé » ; pendant un marquage, le bouton est désactivé', () => {
      fixture.componentRef.setInput('preview', fakePreview({ detection: { detected: [], proposed: [proposed] } }));
      fixture.componentRef.setInput('markingProposal', 'm2#1');
      fixture.detectChanges();
      expect((root().querySelector('.tp__detect-mark') as HTMLButtonElement).disabled).toBeTrue();

      fixture.componentRef.setInput('markingProposal', null);
      fixture.componentRef.setInput('markedProposals', new Set(['m2#1']));
      fixture.detectChanges();
      expect(root().querySelector('.tp__detect-mark')).toBeNull();
      expect(root().querySelector('.tp__detect-line')?.textContent).toContain('Marqué envoyé');
    });

    it('sans détection : rien', () => {
      fixture.componentRef.setInput('preview', fakePreview({ detection: null }));
      fixture.detectChanges();
      expect(root().querySelector('.tp__detect')).toBeNull();
    });
  });
});
