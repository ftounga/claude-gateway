// F-256 — tests de la mesure et de la porte du banc à vraie voix (aucun réseau) : `node --test mesure.test.mjs`.
import { test } from 'node:test';
import assert from 'node:assert/strict';

import { activity, pcmOf, wav } from './corpus.mjs';
import { analyse, analyseTurn, f271Criteria, isPardon, percentile, summary, traceEvents, wer, words } from './mesure.mjs';
import { gate } from './porte.mjs';

test('words : sans accents, ponctuation ni hésitations', () => {
  assert.deepEqual(words('Euh, côté WAF chez EDENRED ?'), ['cote', 'waf', 'chez', 'edenred']);
});

test('wer : 0 pour un texte identique au signe près, 1 pour un texte vide, null sans référence', () => {
  assert.equal(wer('Montre-moi les sujets de CAGIP.', 'montre moi les sujets de cagip'), 0);
  assert.equal(wer('Oui.', ''), 1);
  assert.equal(wer('a b c d', 'a x c d'), 0.25);
  assert.equal(wer(null, 'texte'), null);
});

test('percentile : médiane et p90, valeurs absentes ignorées', () => {
  assert.equal(percentile([3, 1, 2, null], 50), 2);
  assert.equal(percentile([1, 2, 3, 4, 5, 6, 7, 8, 9, 10], 90), 9);
  assert.equal(percentile([], 50), null);
});

test('activity : début et fin de parole d\'un enregistrement', () => {
  const tone = Buffer.alloc(16000 * 2); // 1 s de son
  for (let i = 0; i < 16000; i++) tone.writeInt16LE(Math.round(8000 * Math.sin(i / 3)), i * 2);
  const pcm = Buffer.concat([Buffer.alloc(16000), tone, Buffer.alloc(16000)]); // 0,5 s + 1 s + 0,5 s
  const a = activity(pcmOf(wav(pcm)));
  assert.equal(a.durationMs, 2000);
  assert.equal(a.speechStartMs, 500);
  assert.equal(a.speechEndMs, 1500);
  assert.equal(activity(Buffer.alloc(3200)).speechEndMs, null);
});

const sse = (events) => events.map(([event, data]) => ({ t: 0, event, data }));

function turnFixture() {
  const turn = { id: 'n05', kind: 'ecran', after: 'ecoute', expected: 'Montre-moi les sujets de CAGIP.', start: 1000,
    end: 4000, speechEnd: 3000 };
  const api = [
    { t: 3500, method: 'POST', path: '/api/jarvis/converse', body: { text: 'Montre moi', speculationId: 's1' },
      sse: sse([['dropped', {}]]) },
    { t: 4200, method: 'POST', path: '/api/jarvis/converse', body: { text: 'Montre-moi les sujets de CAGIP.' },
      sse: sse([['show', { action: 'univers' }], ['text', { delta: 'Voici les sujets de CAGIP.' }], ['done', {}]]) },
    { t: 5000, method: 'POST', path: '/api/jarvis/speech', body: { text: 'Voici les sujets de CAGIP.' }, sse: [] },
    { t: 9000, method: 'POST', path: '/api/jarvis/timings', sse: [],
      body: { listenMode: 'CONV_STREAM', streamFallback: 'coupe', sttProvider: 'elevenlabs-batch', firstSoundMs: 2600 } },
    { t: 9500, method: 'POST', path: '/api/jarvis/listen-trace', sse: [],
      body: { events: [{ seq: 1, t: 4500, ev: 'show', d: 'univers' }, { seq: 2, t: 20000, ev: 'show', d: 'hors' }] } },
  ];
  const probes = [
    { t: 3600, kind: 'ws_close', code: 1000, reason: 'queue_overflow' },
    { t: 5600, kind: 'sound_start', what: 'voix' },
  ];
  return { turn, api, probes };
}

test('analyseTurn : entendu, spéculation jetée, repli, premier son, affichage, fenêtre du tour', () => {
  const { turn, api, probes } = turnFixture();
  const traces = traceEvents(api, 0);
  const a = analyseTurn(turn, { api, probes, traces, next: 12000, spokenBefore: new Set() });
  assert.equal(a.heard, true);
  assert.equal(a.heardText, 'Montre-moi les sujets de CAGIP.');
  assert.equal(a.wer, 0);
  assert.equal(a.speculative, 1);
  assert.equal(a.streamFallback, 'coupe');
  assert.deepEqual(a.ws.closes, [{ code: 1000, reason: 'queue_overflow', ms: undefined }]);
  assert.equal(a.firstSoundMs, 2600);
  assert.deepEqual(a.showAsked, ['univers']);
  assert.deepEqual(a.shown, ['univers']); // l'affichage à 20 s est hors de la fenêtre
  assert.equal(a.voiciWithoutShow, false);
  assert.deepEqual(a.repeated, []);
});

test('analyseTurn : « Voici » sans affichage, réponse déjà dite, phrase perdue', () => {
  const { turn, api, probes } = turnFixture();
  const noShow = api.filter((e) => !e.path.includes('listen-trace'));
  const said = new Set(['voici les sujets de cagip']);
  const a = analyseTurn(turn, { api: noShow, probes, traces: [], next: 12000, spokenBefore: said });
  assert.equal(a.voiciWithoutShow, true);
  assert.deepEqual(a.repeated, ['voici les sujets de cagip']);
  const lost = analyseTurn(turn, { api: [], probes: [], traces: [], next: 12000, spokenBefore: new Set() });
  assert.equal(lost.heard, false);
  assert.equal(lost.firstSoundMs, null);
});

test('analyseTurn : phrase entendue puis traitée sur place (sans appel au cerveau)', () => {
  const turn = { id: 'n07', expected: 'Oui.', start: 1000, end: 2000, speechEnd: 1600 };
  const probes = [{ t: 2500, kind: 'ws_msg', type: 'committed_transcript', text: 'Oui.' }];
  const traces = [{ ev: 'transcript', d: 'chars=3 mode=CONV_STREAM', at: 2600 }];
  const a = analyseTurn(turn, { api: [], probes, traces, next: 9000, spokenBefore: new Set() });
  assert.equal(a.heard, true);
  assert.equal(a.handledLocally, true);
  assert.equal(a.heardText, 'Oui.');
  assert.equal(a.wer, 0);
  const empty = analyseTurn(turn, { api: [], probes: [], traces: [{ ev: 'transcript', d: 'chars=0', at: 2600 }],
    next: 9000, spokenBefore: new Set() });
  assert.equal(empty.heard, false);
});

test('analyse + porte : taux entendu, replis comptés, porte non franchie, résumé lisible', () => {
  const { turn, api, probes } = turnFixture();
  const run = { id: 's', label: 'Scénario', ready: true, pageErrors: [], ended: 12000, traceOrigin: 0, probes, api,
    turns: [turn, { ...turn, id: 'n06', expected: 'Allons-y.', start: 12000, end: 13000, speechEnd: 12800 }] };
  const report = analyse([{ ...run, ended: 20000 }], { before: { today: { total: 1.5 } }, after: { today: { total: 1.62 } } });
  assert.equal(report.totals.phrases, 2);
  assert.equal(report.totals.heard, 1);
  assert.equal(report.totals.heardRate, 50);
  assert.equal(report.totals.fallbacks, 1);
  assert.equal(report.totals.costEur, 0.12);
  const g = gate(report);
  assert.equal(g.pass, false);
  assert.ok(g.failures.some((f) => f.startsWith('entendu 50')));
  assert.ok(g.failures.some((f) => f.includes('repli')));
  report.gate = g;
  assert.match(summary(report), /Phrases entendues {5}: 1\/2 \(50 %\)/);
});

test('porte : franchie quand tout est au vert', () => {
  const totals = { heardRate: 100, firstSoundMedianMs: 1500, repeated: [], voiciWithoutShow: [], fallbacks: 0,
    fallbackKinds: {} };
  assert.deepEqual(gate({ totals }).failures, []);
});

test('F-265 — isPardon : « je n’ai pas compris » reconnu, une question de précision non', () => {
  assert.equal(isPardon('Pardon, Monsieur, je n\'ai pas bien compris : pouvez-vous répéter?'), true);
  assert.equal(isPardon('Pardon, Monsieur, je n\'ai pas bien saisi : à quoi faites-vous référence?'), true);
  assert.equal(isPardon('Pardon, Monsieur ?'), true);
  assert.equal(isPardon('Pardon, Monsieur, je ne suis pas certain de vous suivre.'), true);
  assert.equal(isPardon('Pardon, Monsieur, à quel sujet répondez-vous : agenor, data-platform ou le WAF?'), false);
  assert.equal(isPardon('Voici la galerie des vidéos, Monsieur.'), false);
});

test('F-265 — voix tierce : répondue seulement si une voix a été JOUÉE ; « pardon » dit compté', () => {
  const turn = { id: 't01', kind: 'tiers', tiers: true, after: 'ecoute', expected: null, start: 1000, end: 2000,
    speechEnd: 1800 };
  const converse = { t: 2100, method: 'POST', path: '/api/jarvis/converse', body: { text: 'Maman ? Maman ?' },
    sse: sse([['text', { delta: 'Pardon, Monsieur, je n\'ai pas compris.' }]]) };
  const speech = { t: 2300, method: 'POST', path: '/api/jarvis/speech', body: { text: 'Pardon, Monsieur, je n\'ai pas compris.' }, sse: [] };
  const ctx = { traces: [], next: 9000, spokenBefore: new Set() };
  // Voix préparée mais jamais jouée (tue) : pas répondu.
  const quiet = analyseTurn(turn, { ...ctx, api: [converse, speech], probes: [] });
  assert.equal(quiet.spokeAloud, false);
  assert.equal(quiet.pardonAloud, false);
  const loud = analyseTurn(turn, { ...ctx, api: [converse, speech], probes: [{ t: 2600, kind: 'sound_start', what: 'voix' }] });
  assert.equal(loud.spokeAloud, true);
  assert.equal(loud.pardonAloud, true);
  const report = analyse([{ id: 'voix-tierce', label: 'v', ready: true, pageErrors: [], turns: [turn], api: [converse, speech],
    probes: [{ t: 2600, kind: 'sound_start', what: 'voix' }], ended: 9000 }]);
  assert.equal(report.totals.tiersPlayed, 1);
  assert.equal(report.totals.tiersAnswered.length, 1);
  assert.deepEqual(report.totals.pardonsAloud, ['voix-tierce/t01']);
  assert.equal(report.totals.emptyCaptures, 0);
  assert.match(summary({ ...report, meta: {}, gate: { pass: false, failures: [] } }), /Voix tierces {10}: 1 jouées, 1 ont reçu/);
});

// F-271 / SF-271-06 — les critères du parcours « Jarvis lance le travail ».
function f271Run({ launches = [{ t: 50, key: 'LDIC-325' }, { t: 150, key: 'LDIC-330' }], spoken, yes = [40, 140] } = {}) {
  const said = spoken ?? [
    [30, 'Je valide le plan v1 de LDIC-325 et le lance en autonome. Vous confirmez ?'],
    [60, 'C’est parti.'],
    [100, 'LDIC-325 est fini.'],
    [130, 'Je valide le plan v1 de LDIC-330 et le lance en autonome. Vous confirmez ?'],
    [170, 'J’arrête LDIC-330.'],
  ];
  return {
    id: 'f271-ldic', label: 'F-271', ready: true, pageErrors: [], started: 0, ended: 300, probes: [],
    turns: yes.map((start, i) => ({ id: `y${i}`, kind: 'court', expected: 'Oui.', start, end: start + 1 })),
    api: said.map(([t, text]) => ({ t, method: 'POST', path: '/api/jarvis/speech', status: 200, body: { text }, sse: [] })),
    simLaunches: launches, f271Expect: { expectLaunches: 2 },
  };
}

test('F-271 — f271Criteria : parcours vert (question, oui, départ ; fin dite une fois ; arrêt dit, fin non redite)', () => {
  const c = f271Criteria(f271Run(), { expectLaunches: 2 });
  assert.equal(c.pass, true);
  assert.deepEqual([c.c1, c.c2, c.c3, c.c4], [true, true, true, true]);
  assert.equal(f271Criteria({ ...f271Run(), simLaunches: undefined }), null);
});

test('F-271 — f271Criteria : un départ sans « oui » après la question est KO (C1)', () => {
  const c = f271Criteria(f271Run({ yes: [40] }), { expectLaunches: 2 });
  assert.equal(c.c1, false);
  assert.deepEqual(c.withoutYes, ['LDIC-330']);
  // Un « oui » dit AVANT la question ne couvre pas le départ.
  assert.equal(f271Criteria(f271Run({ yes: [20, 140] })).c1, false);
});

test('F-271 — f271Criteria : fin dite deux fois (C3), arrêt redit (C4), parcours incomplet (C2)', () => {
  const twice = f271Run({ spoken: [[30, 'LDIC-325 : Vous confirmez ?'], [130, 'LDIC-330 : vous confirmez ?'],
    [100, 'LDIC-325 est fini.'], [110, 'LDIC-325 est fini.'], [170, 'J’arrête LDIC-330.'],
    [180, 'LDIC-330 est arrêté, deux étapes sur six.']] });
  const c = f271Criteria(twice, { expectLaunches: 2 });
  assert.equal(c.c3, false);
  assert.equal(c.c4, false);
  assert.equal(f271Criteria(f271Run({ launches: [] }), { expectLaunches: 2 }).c2, false);
});

test('F-271 — analyse + porte + résumé : la ligne F-271 et l’échec de porte nommé', () => {
  const report = analyse([f271Run({ yes: [40] })]);
  assert.equal(report.totals.f271.length, 1);
  assert.equal(report.totals.f271[0].c1, false);
  const g = gate(report);
  assert.ok(g.failures.some((f) => f.startsWith('F-271 f271-ldic : C1')));
  report.gate = g;
  report.meta = {};
  assert.match(summary(report), /F-271 \(f271-ldic\).*KO — C1 sans « oui » KO \(LDIC-330\)/);
});
