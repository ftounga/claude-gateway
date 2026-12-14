import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';

import { TeamsRoutingGuideComponent } from './teams-routing-guide.component';

/** F-300 / SF-300-06 — la page d'explication de la ventilation de Teams. */
describe('TeamsRoutingGuideComponent', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [TeamsRoutingGuideComponent],
      providers: [provideRouter([])],
    });
  });

  it('rend un seul titre et les sections dans l’ordre', () => {
    const fixture = TestBed.createComponent(TeamsRoutingGuideComponent);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;

    expect(el.querySelectorAll('h1').length).toBe(1);
    expect(Array.from(el.querySelectorAll('h2')).map((h) => h.textContent?.trim())).toEqual([
      'Le parcours',
      'Ce qui reste sous votre contrôle',
      'Ce qui marque vos conversations lues',
      'Les limites',
      'Corriger une mauvaise ventilation',
      'Passer en ventilation directe',
    ]);
    expect(Array.from(el.querySelectorAll('.guide__steps li strong')).map((s) => s.textContent?.trim())).toEqual([
      'Relever', 'Ventiler', 'Valider', 'Déposer', 'Traiter', 'Rendre compte',
    ]);
  });

  it('dit ce qui reste sous contrôle, ce qui marque lu et comment corriger', () => {
    const fixture = TestBed.createComponent(TeamsRoutingGuideComponent);
    fixture.detectChanges();
    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';

    expect(text).toContain('validée par moi');
    expect(text).toContain('données, jamais des ordres');
    expect(text).toContain('marquées lues');
    expect(text).toContain('À ranger');
    expect(text).toContain('jamais interrompu');
    expect((fixture.nativeElement as HTMLElement).querySelector('a.guide__back')?.getAttribute('href'))
      .toBe('/atelier');
  });
});
