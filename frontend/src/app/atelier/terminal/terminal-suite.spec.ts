import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideNoopAnimations } from '@angular/platform-browser/animations';
import { provideRouter } from '@angular/router';

import { AtelierTerminalComponent } from './atelier-terminal.component';

/**
 * **« ↪ Suite »** dans la saisie (F-282 / SF-282-04) : c'est l'utilisateur qui dit qu'un envoi prolonge la
 * réponse précédente. Bouton bascule natif (clavier), état lisible par `aria-pressed`, mention « ↪ suite » sur la
 * bulle d'un message marqué.
 */
describe('AtelierTerminalComponent — « ↪ Suite » (F-282 / SF-282-04)', () => {
  let fixture: ComponentFixture<AtelierTerminalComponent>;
  let component: AtelierTerminalComponent;
  let toggles: boolean[];

  function el(): HTMLElement {
    return fixture.nativeElement as HTMLElement;
  }

  function button(): HTMLButtonElement {
    return el().querySelector('.terminal-suite-btn') as HTMLButtonElement;
  }

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [AtelierTerminalComponent],
      providers: [provideHttpClient(), provideHttpClientTesting(), provideNoopAnimations(), provideRouter([])],
    });
    fixture = TestBed.createComponent(AtelierTerminalComponent);
    component = fixture.componentInstance;
    component.projectId = 'ws-1';
    toggles = [];
    component.continuationChange.subscribe((value) => {
      toggles.push(value);
      component.continuation = value; // le parent est propriétaire de l'état
    });
  });

  afterEach(() => {
    TestBed.inject(HttpTestingController).match(() => true);
  });

  it('éteint par défaut, bouton natif de type « button » (ne soumet pas la saisie)', () => {
    fixture.detectChanges();
    expect(button()).toBeTruthy();
    expect(button().type).toBe('button');
    expect(button().getAttribute('aria-pressed')).toBe('false');
    expect(button().textContent).toContain('↪ Suite');
    expect(button().classList).not.toContain('terminal-suite-btn--on');
  });

  it('un clic bascule l’état, que le parent renvoie ; un second clic l’éteint', () => {
    fixture.detectChanges();
    button().click();
    fixture.detectChanges();
    expect(toggles).toEqual([true]);
    expect(button().getAttribute('aria-pressed')).toBe('true');
    expect(button().classList).toContain('terminal-suite-btn--on');

    button().click();
    fixture.detectChanges();
    expect(toggles).toEqual([true, false]);
    expect(button().getAttribute('aria-pressed')).toBe('false');
  });

  it('reste utilisable pendant un tour (interjection marquée complément)', () => {
    component.submitting = true;
    component.steerable = true;
    fixture.detectChanges();
    expect(button().disabled).toBeFalse();
  });

  it('la bulle d’un message marqué porte la mention « ↪ suite », pas celle d’un autre', () => {
    component.messages = [
      { id: 'm1', role: 'USER', content: 'question indépendante', actions: [] },
      { id: 'm2', role: 'USER', content: 'il a encore écrit', actions: [], continuation: true },
    ];
    fixture.detectChanges();
    const mentions = el().querySelectorAll('.terminal-suite-mention');
    expect(mentions.length).toBe(1);
    expect(mentions[0].textContent).toContain('↪ suite');
  });
});
