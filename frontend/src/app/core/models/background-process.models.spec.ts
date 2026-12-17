import {
  BackgroundProcess, countLabel, duration, elapsedLabel, etaLabel, isShownInTerminal, percent, processTone,
  rateLabel, stateLabel,
} from './background-process.models';

const NOW = Date.parse('2026-12-09T10:00:00Z');
const ago = (ms: number) => new Date(NOW - ms).toISOString();

function proc(over: Partial<BackgroundProcess> = {}): BackgroundProcess {
  return {
    id: 'p1', hostId: 'h1', hostName: 'EDENRED', workspaceId: 'w1', workspaceName: 'Audit', name: 'Audit AWS',
    source: 'FILE', state: 'RUNNING', step: 'Collecte IAM', done: 12, total: 48, unit: 'comptes', message: null,
    exitCode: null, tail: [], startedAt: ago(12 * 60_000), lastSignalAt: ago(5_000), endedAt: null,
    ...over,
  };
}

describe('background-process.models (F-293)', () => {
  it('pourcentage, compte, débit et fin estimée d\'un travail qui avance', () => {
    const p = proc();
    expect(percent(p)).toBe(25);
    expect(countLabel(p)).toBe('12/48 comptes');
    expect(rateLabel(p, NOW)).toBe('1,0 comptes/min');
    expect(etaLabel(p, NOW)).toBe('fin dans ~36 min');
    expect(elapsedLabel(p, NOW)).toBe('12 min');
    expect(stateLabel(p, NOW)).toBe('En cours');
    expect(processTone(p, NOW)).toBe('running');
  });

  it('sans total : ni pourcentage ni fin estimée ; unité % lue comme un pourcentage', () => {
    expect(percent(proc({ total: null }))).toBeNull();
    expect(etaLabel(proc({ total: null }), NOW)).toBeNull();
    expect(countLabel(proc({ total: null }))).toBe('12 comptes');
    expect(percent(proc({ done: 42, total: null, unit: '%' }))).toBe(42);
    expect(countLabel(proc({ done: 42, total: null, unit: '%' }))).toBeNull();
    expect(percent(proc({ done: null, total: null }))).toBeNull();
  });

  it('silencieux au-delà de 5 min sans signe', () => {
    const p = proc({ lastSignalAt: ago(40 * 60_000) });
    expect(processTone(p, NOW)).toBe('silent');
    expect(stateLabel(p, NOW)).toBe('Silencieux depuis 40 min');
  });

  it('états de fin, dits en mots', () => {
    expect(stateLabel(proc({ state: 'DONE', endedAt: ago(0) }), NOW)).toBe('Terminé');
    expect(stateLabel(proc({ state: 'FAILED', exitCode: 2 }), NOW)).toBe('Échec (code 2)');
    expect(stateLabel(proc({ state: 'KILLED' }), NOW)).toBe('Arrêté');
    expect(stateLabel(proc({ state: 'LOST' }), NOW)).toBe('Perdu de vue');
    expect(processTone(proc({ state: 'LOST' }), NOW)).toBe('failed');
    expect(rateLabel(proc({ state: 'DONE' }), NOW)).toBeNull();
    expect(elapsedLabel(proc({ state: 'DONE', endedAt: ago(2 * 60_000) }), NOW)).toBe('10 min');
  });

  it('le terminal montre ce qui tourne, une réussite 2 min, un problème 30 min (SF-293-05)', () => {
    expect(isShownInTerminal(proc({ lastSignalAt: ago(3 * 3_600_000) }), NOW)).toBeTrue();
    expect(isShownInTerminal(proc({ state: 'DONE', endedAt: ago(60_000) }), NOW)).toBeTrue();
    expect(isShownInTerminal(proc({ state: 'DONE', endedAt: ago(3 * 60_000) }), NOW)).toBeFalse();
    for (const state of ['FAILED', 'KILLED', 'LOST'] as const) {
      expect(isShownInTerminal(proc({ state, endedAt: ago(10 * 60_000) }), NOW)).withContext(state).toBeTrue();
      expect(isShownInTerminal(proc({ state, endedAt: ago(45 * 60_000) }), NOW)).withContext(state).toBeFalse();
    }
  });

  it('durées lisibles', () => {
    expect(duration(45_000)).toBe('45 s');
    expect(duration(12 * 60_000)).toBe('12 min');
    expect(duration(125 * 60_000)).toBe('2 h 05');
    expect(duration(3 * 86_400_000)).toBe('3 j');
    expect(duration(-5)).toBe('0 s');
  });
});
