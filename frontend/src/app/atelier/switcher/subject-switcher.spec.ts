import { RunnerHostOverview, WorkspaceSummary } from '../../core/models/atelier.models';
import { FilTask } from '../../core/models/terminal-fil.models';
import {
  activityLabel, buildSwitchList, fuzzyScore, shortcutTargets, stateLabel, subjectSignals, switchState,
} from './subject-switcher';

/** F-294 / SF-294-02 — le sélecteur de sujets, en fonctions pures. */
describe('subject-switcher (F-294 / SF-294-02)', () => {
  const NOW = Date.UTC(2026, 11, 9, 12, 0, 0);
  const ws = (id: string, name: string, hostId: string | null = 'h1', hostName: string | null = 'EDENRED'):
    WorkspaceSummary => ({ id, name, createdAt: '2026-12-01T00:00:00Z', source: 'LOCAL', gitRepo: null, hostId, hostName });
  const recent = (id: string, seenAt = NOW - 3_600_000) => ({ id, openedAt: seenAt, seenAt });
  const task = (workspaceId: string, state: FilTask['state'], startedAt = NOW - 60_000): FilTask => ({
    turnId: `t-${workspaceId}`, workspaceId, workspaceName: workspaceId, root: false, here: false, state,
    waiting: state === 'waiting' ? 'question' : null, demand: null, startedAt, endedAt: null,
    planDone: 0, planTotal: 0, planStep: null, tool: null, subagents: [],
  });

  const workspaces = [
    ws('cur', 'audit-aws'),
    ws('a', 'tickets-jira'),
    ws('b', 'pipeline-ci'),
    ws('c', 'docs-archi'),
    ws('d', 'terraform-vpc'),
    ws('x', 'portail-perso', 'h2', 'MAISON'),
  ];

  describe('ordre et sections', () => {
    it('récents en tête (hors sujet courant), avec Alt+1…3 ; puis ce poste ; puis les autres postes', () => {
      const rows = buildSwitchList({
        workspaces, currentId: 'cur', currentHostId: 'h1',
        recents: [recent('cur'), recent('b'), recent('x'), recent('a')],
        signals: new Map(), query: '', now: NOW,
      });

      expect(rows.map((r) => [r.id, r.section, r.shortcut])).toEqual([
        ['b', 'recent', 1], ['x', 'recent', 2], ['a', 'recent', 3],
        ['c', 'host', null], ['d', 'host', null],
      ]);
      expect(rows.some((r) => r.id === 'cur')).toBeFalse();
    });

    it('au plus cinq récents ; un récent disparu (supprimé, fusionné) est écarté', () => {
      const many = [ws('cur', 'c0'), ...['1', '2', '3', '4', '5', '6'].map((n) => ws(n, `s${n}`))];
      const rows = buildSwitchList({
        workspaces: many, currentId: 'cur', currentHostId: 'h1',
        recents: ['gone', '1', '2', '3', '4', '5', '6'].map((id) => recent(id)),
        signals: new Map(), query: '', now: NOW,
      });
      expect(rows.filter((r) => r.section === 'recent').map((r) => r.id)).toEqual(['1', '2', '3', '4', '5']);
      expect(rows.find((r) => r.id === '6')?.section).toBe('host');
    });

    it('hors récents : ce qui attend, puis ce qui tourne, puis le plus récemment actif', () => {
      const signals = subjectSignals(null, [task('d', 'waiting'), task('c', 'running')]);
      const rows = buildSwitchList({
        workspaces, currentId: 'cur', currentHostId: 'h1', recents: [], signals, query: '', now: NOW,
      });
      expect(rows.filter((r) => r.section === 'host').map((r) => r.id)).toEqual(['d', 'c', 'b', 'a']);
      expect(rows.filter((r) => r.section === 'other').map((r) => r.id)).toEqual(['x']);
    });
  });

  describe('indicateurs', () => {
    it('le fil des tâches dit « Tourne » et « À vous » ; la vue d\'ensemble couvre les autres postes', () => {
      const overview = [{
        id: 'h2', name: 'MAISON', connected: true, createdAt: null, activeProjects: 1,
        projects: [{ id: 'x', name: 'portail-perso', calls: 3, active: false, lastActivityAt: new Date(NOW - 120_000).toISOString(),
          terminalPreview: { activity: 'AWAITING_APPROVAL', lines: [] } }],
      }] as unknown as RunnerHostOverview[];
      const signals = subjectSignals(overview, [task('a', 'running'), task('b', 'waiting')]);

      expect(signals.get('a')?.running).toBeTrue();
      expect(signals.get('b')?.waiting).toBeTrue();
      expect(signals.get('x')?.waiting).toBeTrue();
      expect(signals.get('x')?.lastActivityAt).toBe(NOW - 120_000);
    });

    it('« Nouveau » seulement si l\'activité est postérieure à mon dernier passage ; l\'attente prime', () => {
      expect(switchState({ running: false, waiting: false, lastActivityAt: NOW }, NOW - 1000)).toBe('new');
      expect(switchState({ running: false, waiting: false, lastActivityAt: NOW - 5000 }, NOW - 1000)).toBeNull();
      expect(switchState({ running: false, waiting: false, lastActivityAt: NOW }, null)).toBeNull();
      expect(switchState({ running: true, waiting: true, lastActivityAt: NOW }, null)).toBe('waiting');
      expect(switchState({ running: true, waiting: false, lastActivityAt: null }, null)).toBe('running');
      expect(switchState(undefined, null)).toBeNull();
    });

    it('le libellé est toujours écrit', () => {
      expect(stateLabel('waiting')).toBe('À vous');
      expect(stateLabel('running')).toBe('Tourne');
      expect(stateLabel('new')).toBe('Nouveau');
      expect(stateLabel(null)).toBeNull();
    });

    it('heure lisible de la dernière activité', () => {
      expect(activityLabel(null, NOW)).toBeNull();
      expect(activityLabel(NOW - 10_000, NOW)).toBe('à l’instant');
      expect(activityLabel(NOW - 12 * 60_000, NOW)).toBe('il y a 12 min');
      expect(activityLabel(NOW - 3 * 3_600_000, NOW)).toBe('il y a 3 h');
      expect(activityLabel(NOW - 30 * 3_600_000, NOW)).toBe('hier');
      expect(activityLabel(NOW - 4 * 86_400_000, NOW)).toBe('il y a 4 j');
    });
  });

  describe('recherche floue', () => {
    it('sous-séquence sans accents ni casse ; début de nom et lettres contiguës mieux classés', () => {
      expect(fuzzyScore('tjr', 'tickets-jira')).not.toBeNull();
      expect(fuzzyScore('ÉDEN', 'edenred')).not.toBeNull();
      expect(fuzzyScore('zz', 'tickets-jira')).toBeNull();
      expect(fuzzyScore('pip', 'pipeline-ci')!).toBeGreaterThan(fuzzyScore('pip', 'portail-perso-ip')!);
    });

    it('une requête rend un seul groupe « Résultats », trié par score, nom du poste compris', () => {
      const rows = buildSwitchList({
        workspaces, currentId: 'cur', currentHostId: 'h1', recents: [], signals: new Map(), query: 'ter', now: NOW,
      });
      expect(rows[0].id).toBe('d');
      expect(rows.every((r) => r.section === 'result' && r.shortcut === null)).toBeTrue();

      const byHost = buildSwitchList({
        workspaces, currentId: 'cur', currentHostId: 'h1', recents: [], signals: new Map(), query: 'maison', now: NOW,
      });
      expect(byHost.map((r) => r.id)).toEqual(['x']);
    });

    it('aucun résultat : liste vide', () => {
      expect(buildSwitchList({
        workspaces, currentId: 'cur', currentHostId: 'h1', recents: [], signals: new Map(), query: 'qqqq', now: NOW,
      })).toEqual([]);
    });
  });

  it('cibles d\'Alt+1…3 : les trois récents existants, hors sujet courant', () => {
    expect(shortcutTargets([recent('cur'), recent('gone'), recent('a'), recent('b'), recent('c'), recent('d')],
      workspaces, 'cur')).toEqual(['a', 'b', 'c']);
  });
});
