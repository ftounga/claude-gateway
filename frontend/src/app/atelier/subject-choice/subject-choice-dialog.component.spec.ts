import { TestBed } from '@angular/core/testing';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';
import { provideNoopAnimations } from '@angular/platform-browser/animations';

import { SubjectChoiceDialogComponent } from './subject-choice-dialog.component';
import {
  SubjectChoiceDialogData,
  SubjectChoiceView,
  estimatedTotal,
  euros,
  initialChoice,
  readLastChoice,
  selectionToSend,
  writeLastChoice,
} from './subject-choice';

function view(amounts = true): SubjectChoiceView {
  return {
    skill: 'suivi-hebdo', trigger: 'suivi du jour',
    aggregationEur: amounts ? 2.7 : null, defaultPassEur: amounts ? 1.1 : null,
    subjects: [
      { name: 'alarm4tech', launch: false, estimatedEur: amounts ? 1.3 : null, measuredPasses: 2 },
      { name: 'vulnman', launch: false, estimatedEur: null, measuredPasses: 0 },
      { name: 'waf', launch: false, estimatedEur: amounts ? 1 : null, measuredPasses: 1 },
      { name: 'reporting-securite', launch: true, estimatedEur: null, measuredPasses: 0 },
    ],
  };
}

describe('subject-choice (F-301 / SF-301-03)', () => {
  it('la toute première fois, tous les sujets sont cochés', () => {
    expect([...initialChoice(view(), null)].sort()).toEqual(['alarm4tech', 'reporting-securite', 'vulnman', 'waf']);
  });

  it('ensuite, la dernière sélection ; un sujet apparu depuis est coché ; le lancement toujours', () => {
    const chosen = initialChoice(view(), { chosen: ['alarm4tech'], known: ['alarm4tech', 'vulnman', 'reporting-securite'] });
    expect([...chosen].sort()).toEqual(['alarm4tech', 'reporting-securite', 'waf']);
  });

  it('le total = agrégation + chaque passage coché (estimation par défaut sans mesure)', () => {
    expect(estimatedTotal(view(), new Set(['alarm4tech', 'vulnman']))).toBe(5.1);
    expect(estimatedTotal(view(false), new Set(['alarm4tech']))).toBeNull();
    expect(euros(5.1)).toBe('5,10 €');
  });

  it('tout coché : rien à envoyer (tous suivis) ; sinon les cochés et le lancement', () => {
    expect(selectionToSend(view(), new Set(['alarm4tech', 'vulnman', 'waf']))).toBeNull();
    expect(selectionToSend(view(), new Set(['waf']))).toEqual(['waf', 'reporting-securite']);
  });

  it('la dernière sélection se garde par terminal et déclencheur ; illisible = absente', () => {
    localStorage.removeItem('cg.subjectChoice.w9.suivi du jour');
    expect(readLastChoice(localStorage, 'w9', 'Suivi du jour')).toBeNull();
    writeLastChoice(localStorage, 'w9', 'Suivi du jour', { chosen: ['waf'], known: ['waf', 'vulnman'] });
    expect(readLastChoice(localStorage, 'w9', 'suivi du jour')).toEqual({ chosen: ['waf'], known: ['waf', 'vulnman'] });
    localStorage.setItem('cg.subjectChoice.w9.suivi du jour', '{oops');
    expect(readLastChoice(localStorage, 'w9', 'suivi du jour')).toBeNull();
    localStorage.removeItem('cg.subjectChoice.w9.suivi du jour');
  });
});

describe('SubjectChoiceDialogComponent (F-301 / SF-301-03)', () => {
  let close: jasmine.Spy;

  function create(data: SubjectChoiceDialogData): SubjectChoiceDialogComponent {
    close = jasmine.createSpy('close');
    TestBed.configureTestingModule({
      imports: [SubjectChoiceDialogComponent],
      providers: [
        provideNoopAnimations(),
        { provide: MAT_DIALOG_DATA, useValue: data },
        { provide: MatDialogRef, useValue: { close } },
      ],
    });
    const fixture = TestBed.createComponent(SubjectChoiceDialogComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  it('part de la dernière sélection, « Tous » coche tout, « Comme la dernière fois » la remet', () => {
    const c = create({ view: view(), last: { chosen: ['waf'], known: ['alarm4tech', 'vulnman', 'waf'] } });
    expect(c.passes()).toBe(1);
    expect(c.total()).toBe(3.7);
    c.all();
    expect(c.passes()).toBe(3);
    c.likeLastTime();
    expect([...c.chosen()].sort()).toEqual(['reporting-securite', 'waf']);
  });

  it('« Lancer » rend les cochés, lancement compris ; « Annuler » rend null', () => {
    const c = create({ view: view(), last: null });
    c.toggle('vulnman', false);
    c.toggle('waf', false);
    c.launch();
    expect(close).toHaveBeenCalledWith(['alarm4tech', 'reporting-securite']);
    c.cancel();
    expect(close).toHaveBeenCalledWith(null);
  });
});
