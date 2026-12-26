import { normalizeFactChecks } from './message-fact-check';

describe('normalizeFactChecks (F-304 / SF-304-03)', () => {
  it('lit le verdict de la passerelle', () => {
    expect(normalizeFactChecks({ blocks: [{
      index: 1, title: 'message n° 2',
      unverified: [{ kind: 'NOMBRE', label: 'nombre', text: '7 sites' }],
      verified: [{ kind: 'HEURE', label: 'heure', text: '14:00', source: 'lu par bash', at: 'x', atLabel: '18/12 10:32' }],
      alreadySent: { title: null, at: 'x', atLabel: '18/12 23:44' },
    }] })).toEqual([{
      index: 1,
      unverified: [{ label: 'nombre', text: '7 sites' }],
      verified: [{ text: '14:00', source: 'lu par bash', atLabel: '18/12 10:32' }],
      alreadySent: { title: null, atLabel: '18/12 23:44' },
    }]);
  });

  it('SF-312-04 — relance, constat et terminal du doublon ; état inconnu ignoré', () => {
    const [known, unknown] = normalizeFactChecks({ blocks: [
      { index: 0, followUp: { state: 'REPONDU', at: 'x', atLabel: '15/12 13:10', terminal: 'accès' },
        singleFinding: 'Le site est fermé.', alreadySent: { atLabel: '18/12 23:44', terminal: 'accès' } },
      { index: 1, followUp: { state: 'AUTRE' }, singleFinding: 3 },
    ] });
    expect(known.followUp).toEqual({ state: 'REPONDU', atLabel: '15/12 13:10', terminal: 'accès' });
    expect(known.singleFinding).toBe('Le site est fermé.');
    expect(known.alreadySent).toEqual({ title: null, atLabel: '18/12 23:44', terminal: 'accès' });
    expect(unknown).toEqual({ index: 1, unverified: [], verified: [], alreadySent: null });
  });

  it('absent ou mal formé : rien, jamais d’erreur', () => {
    for (const raw of [undefined, null, 'x', 3, [], {}, { blocks: 'x' }, { blocks: [null, 3, {}, { index: '1' }] }]) {
      expect(normalizeFactChecks(raw)).toEqual([]);
    }
    expect(normalizeFactChecks({ blocks: [{ index: 0, unverified: [{}, null], verified: 'x' }] }))
      .toEqual([{ index: 0, unverified: [], verified: [], alreadySent: null }]);
  });

  it('lit les totaux et leur relevé, sauf ceux donnés par l’utilisateur (F-314)', () => {
    const [block] = normalizeFactChecks({ blocks: [{ index: 0, counts: [
      { text: '14 sites', status: 'BACKED', detail: 'd', releve: { subject: 'sites ouverts', total: 14, criteria: 'code 200',
        command: './l.sh', atLabel: '23/12/2026 à 10:39', change: '+ 4 ajoutés', elements: ['a.fr', 3], moreElements: 12 } },
      { text: '9 comptes', status: 'MISSING', detail: 'aucun relevé' },
      { text: '5 tickets', status: 'SAID' }, {}, null,
    ] }] });

    expect(block.counts).toEqual([
      { text: '14 sites', backed: true, detail: 'd', releve: { subject: 'sites ouverts', criteria: 'code 200', command: './l.sh',
        atLabel: '23/12/2026 à 10:39', change: '+ 4 ajoutés', group: null, elements: ['a.fr'], moreElements: 12 } },
      { text: '9 comptes', backed: false, detail: 'aucun relevé', releve: null },
    ]);
  });
});
