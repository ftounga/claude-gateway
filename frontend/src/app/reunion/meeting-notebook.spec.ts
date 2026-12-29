import { RADAR_DRAFT_MAX_CHARS, RADAR_DRAFT_STATE, radarDraftFrom } from '../shared/radar-draft';
import { EMPTY_NOTEBOOK, Exchange, MAX_NOTES_CHARS, readNotebook, reportDraft, writeNotebook } from './meeting-notebook';

/** F-306 / SF-306-03 — le carnet d'une réunion et le brouillon de son compte rendu. */
describe('meeting-notebook', () => {
  const exchange = (question: string, answer = 'Livré (fait du 18/12).'): Exchange => ({
    question, answer, found: true, askedAt: '2026-12-21T09:00:00Z', notices: [], origin: 'paiement · fiche du 21/12 à 07:31',
    costEur: 0.005,
  });

  beforeEach(() => localStorage.clear());
  afterAll(() => localStorage.clear());

  it('garde un carnet par compte sur l’appareil', () => {
    writeNotebook('alice', { ...EMPTY_NOTEBOOK, notes: 'décision', exchanges: [exchange('Où en est-on ?')] }, localStorage);
    expect(readNotebook('alice', localStorage).notes).toBe('décision');
    expect(readNotebook('alice', localStorage).exchanges.length).toBe(1);
    expect(readNotebook('bob', localStorage)).toEqual(EMPTY_NOTEBOOK);
  });

  it('rend un carnet vide si le rangement est illisible, et dit quand il échoue', () => {
    localStorage.setItem('cg-reunion:alice', '{cassé');
    expect(readNotebook('alice', localStorage)).toEqual(EMPTY_NOTEBOOK);
    localStorage.setItem('cg-reunion:alice', '{"notes":3,"exchanges":[{"question":1}]}');
    expect(readNotebook('alice', localStorage)).toEqual(EMPTY_NOTEBOOK);
    const full = { setItem: () => { throw new Error('plein'); } } as unknown as Storage;
    expect(writeNotebook('alice', EMPTY_NOTEBOOK, full)).toBeFalse();
  });

  it('écrit le brouillon : date de la réunion, notes, questions, sources et réserves', () => {
    const draft = reportDraft('paiement', {
      subjectId: 'w1', notes: '- bascule validée', startedAt: '2026-12-21T09:00:00Z',
      exchanges: [{ ...exchange('Combien ?', '42 (fait du 17/12).\nReste 18.'), notices: ['Réponse sans date.'] }],
    }, new Date('2026-12-22T10:00:00Z'));
    expect(draft).toContain('du 21/12/2026 sur « paiement »');
    expect(draft).toContain('## Mes notes\n- bascule validée');
    expect(draft).toContain('- Q : Combien ?\n  R lue : 42 (fait du 17/12).\n    Reste 18.');
    expect(draft).toContain('Source : paiement · fiche du 21/12 à 07:31');
    expect(draft).toContain('À vérifier : Réponse sans date.');
  });

  it('tient toujours dans la saisie du terminal : notes entières, questions anciennes retirées et annoncées', () => {
    const notes = 'n'.repeat(MAX_NOTES_CHARS);
    const exchanges = Array.from({ length: 80 }, (_, i) => exchange(`question ${i}`, 'r'.repeat(400)));
    const draft = reportDraft('paiement', { subjectId: 'w1', notes, exchanges, startedAt: null }, new Date());
    expect(draft.length).toBeLessThanOrEqual(RADAR_DRAFT_MAX_CHARS);
    expect(draft).toContain(notes);
    expect(draft).toContain('question 79');
    expect(draft).not.toContain('question 0\n');
    expect(draft).toMatch(/\d+ question\(s\) plus ancienne\(s\) non reprise\(s\)/);
    expect(radarDraftFrom({ [RADAR_DRAFT_STATE]: draft })).toBe(draft);
  });
});
