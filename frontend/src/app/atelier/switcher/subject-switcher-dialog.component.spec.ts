import { ComponentFixture, TestBed } from '@angular/core/testing';
import { signal } from '@angular/core';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';

import { WorkspaceSummary } from '../../core/models/atelier.models';
import { SubjectSignal } from './subject-switcher';
import { SubjectSwitcherData, SubjectSwitcherDialogComponent } from './subject-switcher-dialog.component';
import { SubjectSwitchButtonComponent } from './subject-switch-button.component';

/** F-294 / SF-294-02 — le panneau de bascule : clavier, souris, indicateurs écrits. */
describe('SubjectSwitcherDialogComponent (F-294 / SF-294-02)', () => {
  const NOW = Date.UTC(2026, 11, 9, 12, 0, 0);
  const ws = (id: string, name: string): WorkspaceSummary =>
    ({ id, name, createdAt: '2026-12-01T00:00:00Z', source: 'LOCAL', gitRepo: null, hostId: 'h1', hostName: 'EDENRED' });
  const signals = signal(new Map<string, SubjectSignal>());
  let fixture: ComponentFixture<SubjectSwitcherDialogComponent>;
  let ref: jasmine.SpyObj<MatDialogRef<SubjectSwitcherDialogComponent, string>>;
  let el: HTMLElement;

  beforeEach(() => {
    ref = jasmine.createSpyObj('MatDialogRef', ['close']);
    signals.set(new Map());
    const data: SubjectSwitcherData = {
      workspaces: [ws('cur', 'audit-aws'), ws('a', 'tickets-jira'), ws('b', 'pipeline-ci'), ws('c', 'docs')],
      currentId: 'cur', currentHostId: 'h1',
      recents: [{ id: 'b', openedAt: NOW, seenAt: NOW - 60_000 }, { id: 'a', openedAt: NOW, seenAt: NOW }],
      signals, now: () => NOW,
    };
    TestBed.configureTestingModule({
      imports: [SubjectSwitcherDialogComponent],
      providers: [{ provide: MAT_DIALOG_DATA, useValue: data }, { provide: MatDialogRef, useValue: ref }],
    });
    fixture = TestBed.createComponent(SubjectSwitcherDialogComponent);
    fixture.detectChanges();
    el = fixture.nativeElement;
  });

  const input = () => el.querySelector('input.sw__search') as HTMLInputElement;
  const key = (k: string, init: KeyboardEventInit = {}) => {
    input().dispatchEvent(new KeyboardEvent('keydown', { key: k, bubbles: true, cancelable: true, ...init }));
    fixture.detectChanges();
  };
  const names = () => Array.from(el.querySelectorAll('.sw__name')).map((n) => n.textContent?.trim());

  it('liste les récents d\'abord, le précédent présélectionné : Entrée y retourne', () => {
    expect(names()).toEqual(['pipeline-ci', 'tickets-jira', 'docs']);
    expect(el.querySelector('.sw__section')?.textContent).toContain('Récents');
    expect(input().getAttribute('aria-activedescendant')).toBe('sw-opt-0');

    key('Enter');

    expect(ref.close).toHaveBeenCalledWith('b');
  });

  it('flèches puis Entrée ; la flèche haute boucle sur la dernière ligne', () => {
    key('ArrowDown');
    expect(el.querySelector('.sw__row--active .sw__name')?.textContent?.trim()).toBe('tickets-jira');
    key('ArrowUp');
    key('ArrowUp');
    expect(input().getAttribute('aria-activedescendant')).toBe('sw-opt-2');
    key('Enter');
    expect(ref.close).toHaveBeenCalledWith('c');
  });

  it('Alt+2 ouvre le deuxième récent', () => {
    key('2', { altKey: true, code: 'Digit2' });
    expect(ref.close).toHaveBeenCalledWith('a');
  });

  it('la recherche filtre en flou ; aucun résultat le dit', () => {
    input().value = 'tkj';
    input().dispatchEvent(new Event('input'));
    fixture.detectChanges();
    expect(names()).toEqual(['tickets-jira']);
    expect(el.querySelector('.sw__section')?.textContent).toContain('Résultats');

    input().value = 'zzz';
    input().dispatchEvent(new Event('input'));
    fixture.detectChanges();
    expect(el.querySelector('.sw__empty')?.textContent).toContain('Aucun sujet');
  });

  it('les états sont écrits : « Tourne », « À vous », « Nouveau »', () => {
    signals.set(new Map([
      ['a', { running: true, waiting: false, lastActivityAt: NOW }],
      ['b', { running: false, waiting: false, lastActivityAt: NOW }],
      ['c', { running: false, waiting: true, lastActivityAt: null }],
    ]));
    fixture.detectChanges();
    const states = Array.from(el.querySelectorAll('.sw__state')).map((s) => s.textContent?.trim());
    expect(states).toEqual(['Nouveau', 'Tourne', 'À vous']);
    expect(el.querySelector('[role="option"]')?.getAttribute('aria-label')).toContain('Nouveau');
  });

  it('un clic ouvre le sujet ; la croix ferme sans rien ouvrir', () => {
    (el.querySelectorAll('[role="option"]')[2] as HTMLElement).click();
    expect(ref.close).toHaveBeenCalledWith('c');
    ref.close.calls.reset();
    (el.querySelector('.sw__close') as HTMLElement).click();
    expect(ref.close).toHaveBeenCalledWith();
  });
});

describe('SubjectSwitchButtonComponent (F-294 / SF-294-02)', () => {
  it('dit le raccourci, et le nombre de sujets qui attendent', () => {
    const fixture = TestBed.configureTestingModule({ imports: [SubjectSwitchButtonComponent] })
      .createComponent(SubjectSwitchButtonComponent);
    fixture.detectChanges();
    const button = fixture.nativeElement.querySelector('button') as HTMLButtonElement;
    expect(button.getAttribute('aria-label')).toBe('Changer de sujet (Ctrl+K)');
    expect(fixture.nativeElement.querySelector('.ssb__count')).toBeNull();

    fixture.componentRef.setInput('waiting', 2);
    fixture.detectChanges();
    expect(button.getAttribute('aria-label')).toContain('2 sujets attendent votre réponse');
    expect(fixture.nativeElement.querySelector('.ssb__count').textContent.trim()).toBe('2');

    let opened = 0;
    fixture.componentInstance.opened.subscribe(() => opened++);
    button.click();
    expect(opened).toBe(1);
  });
});
