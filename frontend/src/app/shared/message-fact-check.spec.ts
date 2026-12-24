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

  it('absent ou mal formé : rien, jamais d’erreur', () => {
    for (const raw of [undefined, null, 'x', 3, [], {}, { blocks: 'x' }, { blocks: [null, 3, {}, { index: '1' }] }]) {
      expect(normalizeFactChecks(raw)).toEqual([]);
    }
    expect(normalizeFactChecks({ blocks: [{ index: 0, unverified: [{}, null], verified: 'x' }] }))
      .toEqual([{ index: 0, unverified: [], verified: [], alreadySent: null }]);
  });
});
