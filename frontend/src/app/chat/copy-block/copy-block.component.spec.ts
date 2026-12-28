import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MatSnackBar } from '@angular/material/snack-bar';
import { provideNoopAnimations } from '@angular/platform-browser/animations';

import { CopyBlockComponent } from './copy-block.component';
import { CopyBlock } from '../../shared/copy-block.model';

function block(overrides: Partial<CopyBlock> = {}): CopyBlock {
  return { type: 'code', language: 'typescript', title: 'Code (typescript)', content: 'const a = 1;', ...overrides };
}

describe('CopyBlockComponent', () => {
  let fixture: ComponentFixture<CopyBlockComponent>;
  let component: CopyBlockComponent;
  let snackBar: MatSnackBar;

  // navigator.clipboard est souvent porté par le prototype : on remplace la propriété propre le
  // temps du test puis on la restaure (spyOnProperty échoue faute de descripteur `get`).
  let clipboardOwnDescriptor: PropertyDescriptor | undefined | null = null;

  function stubClipboard(value: unknown): void {
    if (clipboardOwnDescriptor === null) {
      clipboardOwnDescriptor = Object.getOwnPropertyDescriptor(navigator, 'clipboard');
    }
    Object.defineProperty(navigator, 'clipboard', { value, configurable: true });
  }

  afterEach(() => {
    if (clipboardOwnDescriptor === null) {
      return;
    }
    if (clipboardOwnDescriptor) {
      Object.defineProperty(navigator, 'clipboard', clipboardOwnDescriptor);
    } else {
      delete (navigator as unknown as { clipboard?: unknown }).clipboard;
    }
    clipboardOwnDescriptor = null;
  });

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [CopyBlockComponent],
      providers: [provideNoopAnimations()],
    }).compileComponents();

    fixture = TestBed.createComponent(CopyBlockComponent);
    component = fixture.componentInstance;
    snackBar = TestBed.inject(MatSnackBar);
    fixture.componentRef.setInput('block', block());
    fixture.detectChanges();
  });

  it('rend le libellé et le contenu brut du bloc', () => {
    const host: HTMLElement = fixture.nativeElement;
    expect(host.querySelector('.copy-block-title')?.textContent).toContain('Code (typescript)');
    expect(host.querySelector('.copy-block-content')?.textContent).toContain('const a = 1;');
  });

  it('copie le contenu brut dans le presse-papiers et notifie', async () => {
    const writeText = jasmine.createSpy('writeText').and.returnValue(Promise.resolve());
    stubClipboard({ writeText });
    const snackSpy = spyOn(snackBar, 'open');

    component.copy();
    await Promise.resolve();

    expect(writeText).toHaveBeenCalledWith('const a = 1;');
    expect(snackSpy).toHaveBeenCalled();
  });

  it('affiche une erreur douce si le presse-papiers est indisponible (pas d’exception)', () => {
    stubClipboard(undefined);
    const snackSpy = spyOn(snackBar, 'open');

    expect(() => component.copy()).not.toThrow();
    expect(snackSpy).toHaveBeenCalledWith(
      'Copie impossible dans ce contexte.',
      'Fermer',
      jasmine.objectContaining({ duration: 3000 }),
    );
  });

  it('mappe chaque type sur son icône', () => {
    expect(component.iconFor('code')).toBe('code');
    expect(component.iconFor('doc')).toBe('description');
    expect(component.iconFor('mail')).toBe('mail_outline');
    expect(component.iconFor('message')).toBe('chat_bubble_outline');
  });

  // ------------------------------------------- F-203 / SF-203-02 : encart message

  const mail = block({
    type: 'mail',
    language: 'mail',
    title: 'E-mail',
    content: 'Objet : Point projet\n\nBonjour **Alice**,\n\n- un\n- deux',
  });

  it('présente l’objet à part et ne le mêle pas au corps', () => {
    fixture.componentRef.setInput('block', mail);
    fixture.detectChanges();
    const host: HTMLElement = fixture.nativeElement;

    expect(host.querySelector('.copy-block-subject-text')?.textContent).toContain('Point projet');
    expect(host.querySelector('.copy-block-rich')?.textContent).not.toContain('Objet');
    expect(host.querySelector('.copy-block-rich strong')?.textContent).toBe('Alice');
  });

  it('copie le corps en HTML propre (sans class/style/id) + texte brut, et affiche « Copié »', async () => {
    fixture.componentRef.setInput('block', mail);
    fixture.detectChanges();
    let written: ClipboardItem | null = null;
    const write = jasmine.createSpy('write').and.callFake((items: ClipboardItem[]) => {
      written = items[0];
      return Promise.resolve();
    });
    stubClipboard({ write, writeText: jasmine.createSpy('writeText') });
    spyOn(snackBar, 'open');

    component.copy();
    await Promise.resolve();
    await Promise.resolve();
    fixture.detectChanges();

    expect(write).toHaveBeenCalled();
    const item = written as unknown as ClipboardItem;
    const html = await (await item.getType('text/html')).text();
    const plain = await (await item.getType('text/plain')).text();
    expect(html).toContain('<strong>Alice</strong>');
    expect(html).toContain('<li>');
    expect(html).not.toMatch(/\s(class|style|id)=/);
    expect(html).not.toContain('Objet');
    expect(plain).toBe('Bonjour **Alice**,\n\n- un\n- deux');
    expect(component.copied()).toBeTrue();
    expect((fixture.nativeElement as HTMLElement).querySelector('.copy-button')?.textContent).toContain('Copié');
  });

  it('se replie sur le texte brut du corps si la copie riche est refusée', async () => {
    fixture.componentRef.setInput('block', mail);
    fixture.detectChanges();
    const writeText = jasmine.createSpy('writeText').and.returnValue(Promise.resolve());
    stubClipboard({ write: () => Promise.reject(new Error('refusé')), writeText });
    spyOn(snackBar, 'open');

    component.copy();
    await new Promise((resolve) => setTimeout(resolve));

    expect(writeText).toHaveBeenCalledWith('Bonjour **Alice**,\n\n- un\n- deux');
  });

  it('copie l’objet seul en texte brut', async () => {
    fixture.componentRef.setInput('block', mail);
    fixture.detectChanges();
    const writeText = jasmine.createSpy('writeText').and.returnValue(Promise.resolve());
    stubClipboard({ writeText });
    spyOn(snackBar, 'open');

    component.copySubject();
    await Promise.resolve();

    expect(writeText).toHaveBeenCalledWith('Point projet');
  });

  it('un bloc de code n’a jamais d’objet extrait', () => {
    fixture.componentRef.setInput('block', block({ content: 'Objet : x\ncode' }));
    fixture.detectChanges();
    expect(component.parts().subject).toBeNull();
    expect((fixture.nativeElement as HTMLElement).querySelector('.copy-block-subject')).toBeNull();
  });

  it('porte la peau sombre sur l’hôte quand tone = dark', () => {
    fixture.componentRef.setInput('tone', 'dark');
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).classList).toContain('copy-block-host--dark');
  });

  describe('« Marquer envoyé » (F-211 / SF-211-02)', () => {
    const mail = block({ type: 'mail', language: 'mail', title: 'E-mail', content: 'À : Zahi\nObjet : Accès\n\nBonjour' });

    function host(): HTMLElement {
      return fixture.nativeElement as HTMLElement;
    }

    it('sans `sendable`, aucun bouton (rendu F-203 inchangé)', () => {
      fixture.componentRef.setInput('block', mail);
      fixture.detectChanges();
      expect(host().querySelector('.copy-block-mark-sent')).toBeNull();
      expect(host().querySelector('.copy-block-sent')).toBeNull();
    });

    it('un bloc de code ne se marque jamais envoyé', () => {
      fixture.componentRef.setInput('sendable', true);
      fixture.detectChanges();
      expect(host().querySelector('.copy-block-mark-sent')).toBeNull();
    });

    it('montre « Marquer envoyé » et émet au clic', () => {
      fixture.componentRef.setInput('block', mail);
      fixture.componentRef.setInput('sendable', true);
      fixture.detectChanges();
      const emitted = jasmine.createSpy('markSent');
      component.markSent.subscribe(emitted);
      const button = host().querySelector<HTMLButtonElement>('.copy-block-mark-sent');
      expect(button?.textContent).toContain('Marquer envoyé');
      button?.click();
      expect(emitted).toHaveBeenCalled();
    });

    it('envoyé : « Envoyé · jj/MM HH:mm » et « Annuler » qui émet', () => {
      fixture.componentRef.setInput('block', mail);
      fixture.componentRef.setInput('sendable', true);
      fixture.componentRef.setInput('sentAt', new Date(2026, 9, 24, 17, 42).toISOString());
      fixture.detectChanges();
      expect(host().querySelector('.copy-block-sent')?.textContent).toContain('Envoyé · 24/10 17:42');
      expect(host().querySelector('.copy-block-mark-sent')).toBeNull();
      const cancelled = jasmine.createSpy('cancelSent');
      component.cancelSent.subscribe(cancelled);
      host().querySelector<HTMLButtonElement>('.copy-block-sent-cancel')?.click();
      expect(cancelled).toHaveBeenCalled();
    });

    it('F-302 : un envoi reconnu dans une capture Teams se lit « Envoyé (vu dans Teams) », « Annuler » compris', () => {
      fixture.componentRef.setInput('block', mail);
      fixture.componentRef.setInput('sendable', true);
      fixture.componentRef.setInput('sentAt', new Date(2026, 11, 14, 14, 5).toISOString());
      fixture.componentRef.setInput('sentDetected', true);
      fixture.detectChanges();
      expect(host().querySelector('.copy-block-sent')?.textContent).toContain('Envoyé (vu dans Teams) · 14/12 14:05');
      expect(host().querySelector('.copy-block-sent-cancel')).not.toBeNull();
    });

    it('lecture seule : l’état se lit, sans bouton ni « Annuler »', () => {
      fixture.componentRef.setInput('block', mail);
      fixture.componentRef.setInput('sendable', true);
      fixture.componentRef.setInput('sendReadOnly', true);
      fixture.detectChanges();
      expect(host().querySelector('.copy-block-mark-sent')).toBeNull();
      fixture.componentRef.setInput('sentAt', new Date().toISOString());
      fixture.detectChanges();
      expect(host().querySelector('.copy-block-sent')).not.toBeNull();
      expect(host().querySelector('.copy-block-sent-cancel')).toBeNull();
    });

    it('pendant l’appel, le bouton est désactivé', () => {
      fixture.componentRef.setInput('block', mail);
      fixture.componentRef.setInput('sendable', true);
      fixture.componentRef.setInput('sendBusy', true);
      fixture.detectChanges();
      expect(host().querySelector<HTMLButtonElement>('.copy-block-mark-sent')?.disabled).toBeTrue();
    });

    it('« À : » est présenté à part et n’est pas dans le corps', () => {
      fixture.componentRef.setInput('block', mail);
      fixture.detectChanges();
      expect(host().querySelector('.copy-block-recipient .copy-block-subject-text')?.textContent).toContain('Zahi');
      expect(component.parts().body).toBe('Bonjour');
      expect(host().querySelector('.copy-block-rich')?.textContent).not.toContain('Zahi');
    });
  });

  describe('« Déposer dans Teams » (F-303 / SF-303-02)', () => {
    const host = () => fixture.nativeElement as HTMLElement;
    const teams = block({ type: 'message', language: 'message', title: 'Message', content: 'À : Monica\n\nBonjour' });
    const mail = block({ type: 'mail', language: 'mail', title: 'E-mail', content: 'À : Zahi\nObjet : Accès\n\nBonjour' });

    it('seulement sur un message, quand le poste le sait, hors lecture seule ; le clic émet', () => {
      fixture.componentRef.setInput('block', teams);
      fixture.detectChanges();
      expect(host().querySelector('.copy-block-deposit')).toBeNull();

      fixture.componentRef.setInput('depositable', true);
      fixture.detectChanges();
      const emitted = jasmine.createSpy('deposit');
      component.deposit.subscribe(emitted);
      host().querySelector<HTMLButtonElement>('.copy-block-deposit')?.click();
      expect(emitted).toHaveBeenCalled();

      fixture.componentRef.setInput('depositBusy', true);
      fixture.detectChanges();
      expect(host().querySelector<HTMLButtonElement>('.copy-block-deposit')?.disabled).toBeTrue();

      fixture.componentRef.setInput('sendReadOnly', true);
      fixture.detectChanges();
      expect(host().querySelector('.copy-block-deposit')).toBeNull();

      fixture.componentRef.setInput('sendReadOnly', false);
      fixture.componentRef.setInput('block', mail);
      fixture.detectChanges();
      expect(host().querySelector('.copy-block-deposit')).toBeNull();
    });
  });

  describe('Contrôle des faits (F-304 / SF-304-03)', () => {
    const host = () => fixture.nativeElement as HTMLElement;
    const teams = block({ type: 'message', language: 'message', title: 'Message', content: 'À : Paul\n\nBonjour' });
    const clean = { index: 0, unverified: [], verified: [], alreadySent: null };

    function show(factCheck: unknown): void {
      fixture.componentRef.setInput('block', teams);
      fixture.componentRef.setInput('factCheck', factCheck);
      fixture.detectChanges();
    }

    it('faits non relus : le bandeau « Non vérifié » les nomme', () => {
      show({ ...clean, unverified: [{ label: 'nombre', text: '7 sites' }, { label: 'heure', text: '14:00' }] });
      expect(host().querySelector('.copy-block-unverified-facts')?.textContent)
        .toContain('Non vérifié : nombre « 7 sites », heure « 14:00 »');
      expect(host().querySelector('.copy-block-already-sent')).toBeNull();
    });

    it('total adossé : son relevé se déplie, avec critères, écart, commande et éléments (F-314)', () => {
      show({ ...clean, counts: [{ text: '14 sites', backed: true, detail: null, releve: {
        subject: 'sites ouverts', criteria: 'code 200', command: './l.sh', atLabel: '23/12/2026 à 10:39',
        change: '+ 4 ajoutés (a.fr)', group: null, elements: ['a.fr', 'b.fr'], moreElements: 12 } }] });
      const count = host().querySelector('.copy-block-count') as HTMLDetailsElement;
      expect(count.open).toBeFalse();
      expect(count.querySelector('summary')?.textContent).toBe('14 sites : relevé du 23/12/2026 à 10:39');
      for (const part of ['sites ouverts', 'code 200', '+ 4 ajoutés (a.fr)', './l.sh', 'a.fr, b.fr et 12 autres']) {
        expect(count.textContent).toContain(part);
      }
      expect(host().querySelector('.copy-block-unverified')).toBeNull();
    });

    it('total sans relevé : averti avec sa raison, la copie reste possible (F-314)', () => {
      show({ ...clean, counts: [{ text: '9 comptes', backed: false, detail: '« 9 comptes » — aucun relevé ne porte ce total', releve: null }] });
      expect(host().querySelector('.copy-block-unbacked-count')?.textContent)
        .toBe('Total sans relevé : « 9 comptes » — aucun relevé ne porte ce total');
      expect(host().querySelector('.copy-block-count')).toBeNull();
      expect((host().querySelector('.copy-button') as HTMLButtonElement).disabled).toBeFalse();
    });

    it('doublon : « Déjà envoyé », avec ou sans date', () => {
      show({ ...clean, alreadySent: { title: 'à Paul', atLabel: '18/12 23:44' } });
      expect(host().querySelector('.copy-block-already-sent')?.textContent).toContain('Déjà envoyé le 18/12 23:44 (à Paul)');
      show({ ...clean, alreadySent: { title: null, atLabel: null } });
      expect(host().querySelector('.copy-block-already-sent')?.textContent).toContain('Déjà envoyé');
    });

    it('valeurs retrouvées : une présence dans les sources, jamais une garantie', () => {
      show({ ...clean, verified: [
        { text: '14:00', source: 'lu par bash', atLabel: '18/12 10:32' },
        { text: '68', source: 'dit par vous', atLabel: null },
      ] });
      expect(host().querySelector('.copy-block-unverified')).toBeNull();
      const mention = host().querySelector('.copy-block-verified span');
      expect(mention?.textContent).toContain('2 valeurs retrouvées dans les sources');
      expect(host().querySelector('.copy-block-verified')?.textContent).not.toContain('relu');
      expect(mention?.getAttribute('aria-label')).toContain('Présence contrôlée, pas l’exactitude.');
      expect(mention?.getAttribute('aria-label')).toContain('14:00 — lu par bash, 18/12 10:32');
    });

    it('SF-312-04 — relance : déjà répondu, ou réponse non vérifiée', () => {
      show({ ...clean, followUp: { state: 'REPONDU', atLabel: '15/12 13:10', terminal: 'accès' } });
      expect(host().querySelector('.copy-block-replied')?.textContent)
        .toContain('A déjà répondu le 15/12 13:10 (terminal « accès »)');
      expect(host().querySelector('.copy-block-reply-unchecked')).toBeNull();
      show({ ...clean, followUp: { state: 'NON_LU', atLabel: null, terminal: null } });
      expect(host().querySelector('.copy-block-reply-unchecked')?.textContent)
        .toContain('Relance : réponse éventuelle non vérifiée');
      expect(host().querySelector('.copy-block-replied')).toBeNull();
    });

    it('SF-312-04 — constat à confirmer et terminal d’un doublon', () => {
      show({ ...clean, singleFinding: 'Le site est fermé.' });
      expect(host().querySelector('.copy-block-single-finding')?.textContent)
        .toContain('Constat à confirmer : « Le site est fermé. »');
      show({ ...clean, alreadySent: { title: 'à Paul', atLabel: '18/12 23:44', terminal: 'accès' } });
      expect(host().querySelector('.copy-block-already-sent')?.textContent)
        .toContain('Déjà envoyé le 18/12 23:44 (à Paul), terminal « accès »');
      expect(host().querySelector('.copy-block-single-finding')).toBeNull();
    });

    it('sans verdict : rien', () => {
      show(null);
      expect(host().querySelector('.copy-block-unverified, .copy-block-verified')).toBeNull();
    });
  });

  describe('« Copier » emporte les captures jointes (F-212 / SF-212-05)', () => {
    const message = block({ type: 'message', language: 'message', title: 'Message', content: 'Objet : Fini\n\nC’est **en ligne**.' });
    const png = () => Promise.resolve(new Blob(['png'], { type: 'image/png' }));
    const host = () => fixture.nativeElement as HTMLElement;

    function withImages(images: { alt: string; width: number | null; load: () => Promise<Blob> }[]): void {
      fixture.componentRef.setInput('block', message);
      fixture.componentRef.setInput('images', images);
      fixture.detectChanges();
    }

    function stubWrite(): ClipboardItem[] {
      const written: ClipboardItem[] = [];
      stubClipboard({
        write: (items: ClipboardItem[]) => { written.push(...items); return Promise.resolve(); },
        writeText: jasmine.createSpy('writeText').and.returnValue(Promise.resolve()),
      });
      return written;
    }

    it('une seule entrée text/html (corps + images data:) et text/plain, sans image/png ; « Message et 2 captures copiés. »', async () => {
      withImages([{ alt: 'Capture 1', width: 800, load: png }, { alt: 'Capture 2', width: null, load: png }]);
      const written = stubWrite();
      const open = spyOn(snackBar, 'open');
      expect(host().querySelector('.copy-button')?.getAttribute('aria-label')).toBe('Copier le message et ses 2 captures');

      (host().querySelector('.copy-button') as HTMLButtonElement).click();
      await fixture.whenStable();
      await new Promise((resolve) => setTimeout(resolve));

      expect(written.length).toBe(1);
      expect([...written[0].types].sort()).toEqual(['text/html', 'text/plain']);
      const html = await (await written[0].getType('text/html')).text();
      const plain = await (await written[0].getType('text/plain')).text();
      expect(html).toContain('<strong>en ligne</strong>');
      expect(html).not.toContain('Objet');
      expect((html.match(/<img src="data:image\/png;base64,/g) ?? []).length).toBe(2);
      expect(html).toContain('width="800" alt="Capture 1"');
      expect(html).not.toMatch(/génér|generated/i);
      expect(plain).toBe('C’est **en ligne**.');
      expect(open).toHaveBeenCalledWith('Message et 2 captures copiés.', 'Fermer', jasmine.anything());
      expect(component.copied()).toBeTrue();
    });

    it('une image introuvable est omise et signalée', async () => {
      withImages([{ alt: 'Capture 1', width: null, load: png }, { alt: 'Capture 2', width: null, load: () => Promise.reject(new Error('404')) }]);
      const written = stubWrite();
      const open = spyOn(snackBar, 'open');

      component.copy();
      await new Promise((resolve) => setTimeout(resolve, 10));

      const html = await (await written[0].getType('text/html')).text();
      expect((html.match(/<img /g) ?? []).length).toBe(1);
      expect(open).toHaveBeenCalledWith('Message et 1 capture copiés (1 indisponible).', 'Fermer', jasmine.anything());
    });

    it('« Texte seul » copie le message sans les images', async () => {
      withImages([{ alt: 'Capture 1', width: null, load: png }]);
      const written = stubWrite();
      expect(host().querySelector('.copy-button')?.getAttribute('aria-label')).toBe('Copier le message et sa capture');

      (host().querySelector('.copy-text-only-button') as HTMLButtonElement).click();
      await new Promise((resolve) => setTimeout(resolve));

      const html = await (await written[0].getType('text/html')).text();
      expect(html).toContain('<strong>en ligne</strong>');
      expect(html).not.toContain('<img');
    });

    it('copie avec images refusée par le navigateur : repli sur le texte, signalé', async () => {
      withImages([{ alt: 'Capture 1', width: null, load: png }]);
      const writeText = jasmine.createSpy('writeText').and.returnValue(Promise.resolve());
      stubClipboard({ write: () => Promise.reject(new Error('refusé')), writeText });
      const open = spyOn(snackBar, 'open');

      component.copy();
      await new Promise((resolve) => setTimeout(resolve, 10));

      expect(writeText).toHaveBeenCalledWith('C’est **en ligne**.');
      expect(open).toHaveBeenCalledWith('Texte copié ; les captures n’ont pas pu l’être : copiez chaque image.', 'Fermer', jasmine.anything());
    });

    it('sans image, un bloc de code ou un encart garde « Copier le bloc » et aucun « Texte seul »', () => {
      fixture.componentRef.setInput('block', message);
      fixture.detectChanges();
      expect(host().querySelector('.copy-button')?.getAttribute('aria-label')).toBe('Copier le bloc');
      expect(host().querySelector('.copy-text-only-button')).toBeNull();
      fixture.componentRef.setInput('block', block());
      fixture.componentRef.setInput('images', [{ alt: 'Capture 1', width: null, load: png }]);
      fixture.detectChanges();
      expect(host().querySelector('.copy-text-only-button')).toBeNull();
    });
  });
});
