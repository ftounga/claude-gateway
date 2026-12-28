import { TestBed } from '@angular/core/testing';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';

import { MessageReviewDialogComponent, MessageReviewDialogData } from './message-review-dialog.component';

describe('MessageReviewDialogComponent (F-313 / SF-313-02)', () => {
  function render(data: MessageReviewDialogData): HTMLElement {
    TestBed.configureTestingModule({
      imports: [MessageReviewDialogComponent],
      providers: [{ provide: MAT_DIALOG_DATA, useValue: data }, { provide: MatDialogRef, useValue: { close: () => undefined } }],
    });
    const fixture = TestBed.createComponent(MessageReviewDialogComponent);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  const finding = { nature: 'NON_SOUTENU' as const, passage: 'aucun serveur', preuve: 'filtre : prod', explication: 'Seule la prod a été lue.' };

  it('montre le message, la preuve et l’explication, et propose de passer outre', () => {
    const host = render({ findings: [finding], proceedLabel: 'Copier quand même' });
    expect(host.textContent).toContain('La mesure ne permet pas de l’affirmer');
    expect(host.textContent).toContain('aucun serveur');
    expect(host.textContent).toContain('filtre : prod');
    expect(host.textContent).toContain('Seule la prod a été lue.');
    expect(host.querySelector('.review__proceed')?.textContent).toContain('Copier quand même');
    expect(host.querySelector('.review__back')?.textContent).toContain('Revenir au message');
  });

  it('après le geste, informe seulement', () => {
    const host = render({ findings: [finding], proceedLabel: null });
    expect(host.querySelector('.review__proceed')).toBeNull();
    expect(host.querySelector('.review__back')?.textContent).toContain('Fermer');
  });
});
