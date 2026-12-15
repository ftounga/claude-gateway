// F-256 — BANC À VRAIE VOIX de Jarvis : la vraie page /jarvis (build de développement) dans Chrome sans tête, contre la
// PASSERELLE LOCALE et les VRAIS fournisseurs (passerelle.sh), à qui l'on fait ENTENDRE des enregistrements (micro
// virtuel, micro.js). Rien n'est simulé côté Jarvis : détection de voix, flux ElevenLabs et repli batch, cerveau
// rapide, voix, affichage.
//
//   node banc.mjs --dist <dist>/browser --token <fichier du jeton> [--scenarios a,b] [--out <dossier>]
//                 [--gateway http://localhost:18256] [--corpus <dossier>] [--deps <dossier de puppeteer-core>]
//                 [--boucle legacy|stream] [--voix-service http://localhost:18257]
//
// F-257 / SF-257-06 — `--boucle stream` : la page est réglée sur la conversation en flux (`cg.jarvis.loop`) et le
// WebSocket `/voice/…` est relayé vers le service `jarvis-voice` local (`--voix-service`), comme l'ingress en prod.
//
// Sortie (hors dépôt) : `rapport.json` (tour par tour, et les sondes brutes) + `resume.txt` ; code 1 si la porte
// (`porte.mjs`) n'est pas franchie. UNE seule session de transcription à la fois (compte ElevenLabs partagé avec la
// prod) : les scénarios passent l'un après l'autre.
import { createServer } from 'node:http';
import { connect as tcpConnect } from 'node:net';
import { createRequire } from 'node:module';
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { homedir } from 'node:os';
import { dirname, extname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { pcmOf, wav } from './corpus.mjs';
import { analyse, summary } from './mesure.mjs';
import { gate } from './porte.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const args = Object.fromEntries(process.argv.slice(2).reduce((acc, a, i, all) => {
  if (a.startsWith('--')) acc.push([a.slice(2), all[i + 1]?.startsWith('--') ? 'true' : all[i + 1]]);
  return acc;
}, []));
const DIST = args.dist;
const GATEWAY = args.gateway ?? 'http://localhost:18256';
const CORPUS = args.corpus ?? join(homedir(), '.local/share/claude-gateway/jarvis-voice-corpus');
const OUT = args.out ?? join(homedir(), '.local/share/claude-gateway/banc-jarvis-voix', new Date().toISOString().replace(/[:.]/g, '-'));
const DEPS = args.deps ?? join(homedir(), '.local/share/claude-gateway/banc-jarvis-voix-deps');
const PORT = Number(args.port ?? 4356);
const VIEW = args.vue === '3d' ? '3d' : '2d';
// F-257 / SF-257-06 — la boucle mesurée : l'ancienne (défaut) ou la conversation en flux (service jarvis-voice).
const LOOP = args.boucle === 'stream' ? 'stream' : 'legacy';
const VOICE_SERVICE = new URL(args['voix-service'] ?? 'http://localhost:18257');
const TOKEN = (await readFile(args.token, 'utf8')).trim();
const puppeteer = createRequire(join(DEPS, 'package.json'))('puppeteer-core');

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const spec = JSON.parse(await readFile(join(HERE, 'phrases.json'), 'utf8'));
const index = JSON.parse(await readFile(join(CORPUS, 'index.json'), 'utf8'));
const MICRO = await readFile(join(HERE, 'micro.js'), 'utf8');

// ---------------------------------------------------------------------------------------------------------------
// Serveur du banc : la page (dist), l'audio du corpus (`/__banc/audio?f=`), et /api relayé vers la passerelle locale,
// en gardant ce qui sert à la mesure (corps des requêtes Jarvis, événements SSE du cerveau rapide).
// ---------------------------------------------------------------------------------------------------------------
const TYPES = { '.js': 'text/javascript', '.css': 'text/css', '.html': 'text/html', '.svg': 'image/svg+xml',
  '.png': 'image/png', '.woff2': 'font/woff2', '.json': 'application/json', '.ico': 'image/x-icon',
  '.webmanifest': 'application/manifest+json', '.wav': 'audio/wav', '.mp3': 'audio/mpeg', '.wasm': 'application/wasm',
  '.onnx': 'application/octet-stream', '.mjs': 'text/javascript' };
const api = [];
const allowedAudio = new Set([...Object.values(index.synthetic), ...Object.values(index.captures)].map((e) => e.file));

const KEEP_BODY = /^\/api\/jarvis\/(converse|timings|listen-trace|speech|utterance|transcri|works)|^\/api\/atelier\/.*(messages|send|stream)|^\/api\/workspaces\/[^/]+\/chat\/stream/;

// F-270 — LE POSTE SIMULÉ : un sujet sans poste créé pour un scénario (`poste`), dont le tour Opus est JOUÉ par le banc
// (durée et réponse scriptées) : on mesure l'écoute et le dialogue PENDANT qu'un travail tourne en fond, sans poste réel
// ni vraie course. Le cerveau rapide, la voix, l'écoute et la passerelle restent réels.
const simulated = new Map();
/** Les tours simulés : début, fin, message, réponse (pour savoir si une phrase a été dite pendant un travail). */
let simTurns = [];

function simReply(message, config = {}) {
  if (config.script === 'f271') {
    return f271Reply(message, config);
  }
  const m = (message ?? '').toLowerCase();
  if (/^\W*(oui|ok|vas-y|vas y|je confirme)\b/.test(m)) {
    return { line: 'C’est fait : le pipeline de dev de facturation est relancé, il est vert.', confirm: false };
  }
  if (/\b(lance|relance|déploie|deploie)\b/.test(m)) {
    return { line: 'Je relance le pipeline de dev de facturation, trois étapes. Vous confirmez ?', confirm: true };
  }
  return { line: 'Quatre tickets du sprint 9 vous sont assignés sur facturation, dont LDIC-325.', confirm: false };
}

// F-271 / SF-271-06 — LE PARCOURS « JARVIS LANCE LE TRAVAIL », joué par le poste simulé (`poste.script: "f271"`) :
// tickets (S1), plan posé (S3), « valide et lance » ⇒ « … Vous confirmez ? » (S4), « oui » ⇒ « C'est parti. » et une
// COURSE SIMULÉE (S4-S5), « où en est » (S5). Aucun poste, aucune vraie course, aucune MR ni Jira (cadrage §8).
/** Les courses simulées du passage, par clé de ticket. */
const simCourses = new Map();
/** Les départs de course simulée (critère C1 : jamais sans « oui »). */
let simLaunches = [];
const F271_STEPS = ['SNS', 'IAM', 'Terraform', 'Lambda', 'Test dev', 'MR'];

function ticketOf(message) {
  const k = /\bldic[\s-]*(\d{2,4})\b/i.exec(message ?? '');
  return k ? `LDIC-${k[1]}` : null;
}

function f271Reply(message, config) {
  const m = (message ?? '').toLowerCase();
  const key = ticketOf(message) ?? config.lastKey ?? 'LDIC-325';
  if (/^\W*(oui|ok|vas-y|vas y|je confirme)\b/.test(m)) {
    const pending = config.pendingLaunch;
    config.pendingLaunch = null;
    if (pending) {
      return { line: `C’est parti pour ${pending}.`, confirm: false, launch: pending };
    }
    return { line: 'Il n’y a rien à confirmer en ce moment.', confirm: false };
  }
  config.lastKey = key;
  if (/\b(lance|lancer|lances)\b/.test(m)) {
    config.pendingLaunch = key;
    return { line: `Je valide le plan v1 de ${key} et le lance en autonome jusqu’à la MR, six étapes. Vous confirmez ?`,
      confirm: true };
  }
  if (/\b(plan|prends|prend)\b/.test(m)) {
    return { line: `Plan prêt pour ${key} : six étapes, de la création du topic SNS au test en dev ; une étape externe, `
      + 'la MR.', confirm: false };
  }
  if (/(où en est|ou en est|\bavance)/.test(m)) {
    const c = simCourses.get(key);
    return { line: c ? `${key} : ${c.done()} étapes sur six.` : `${key} n’est pas lancé.`, confirm: false };
  }
  return { line: 'Quatre tickets du sprint 9 sont à vous sur facturation : LDIC-325 et LDIC-330 sont prêts, LDIC-331 '
    + 'attend une réponse d’Adam.', confirm: false };
}

/** Programme une course simulée de six étapes sur `courseMs` ; elle finit DONE, sauf arrêt. */
function startSimCourse(key, subjectId, config) {
  const start = Date.now();
  const total = config.courseMs ?? 60_000;
  const course = {
    key, subjectId, chantier: simCourses.size + 1, start, stoppedAt: null,
    done() {
      const end = this.stoppedAt ?? Date.now();
      return Math.min(6, Math.floor(((end - start) / total) * 6));
    },
  };
  simCourses.set(key, course);
  return course;
}

/** La course simulée telle que `GET /api/jarvis/works` la rend (forme de la passerelle, SF-271-04/05). */
function simCourseWork(c, subjectName) {
  const done = c.done();
  const status = c.stoppedAt ? 'STOPPED' : done >= 6 ? 'DONE' : 'RUNNING';
  const live = status === 'RUNNING';
  return {
    id: `course:sim-${c.key}`, origin: 'COURSE', subjectId: c.subjectId, subjectName, chantier: c.chantier,
    name: c.key, label: `${c.key} — topic SNS`, phase: live ? 'EXECUTING' : status === 'DONE' ? 'DONE' : 'CANCELLED',
    since: new Date(c.start).toISOString(), endedAt: live ? null : new Date().toISOString(),
    course: { stepsDone: done, stepsTotal: 6, status, reason: null, byUser: false },
    steps: F271_STEPS.map((name, i) => ({ name, state: i < done ? 'DONE' : i === done && live ? 'CURRENT' : 'TODO' })),
  };
}

/**
 * F-271 / SF-271-06 — `GET /api/jarvis/works` : la réponse de la passerelle, plus les courses simulées du passage ;
 * `POST …/journey/autonomy/stop` sur le sujet simulé : la course nommée par son chantier passe STOPPED.
 */
async function worksWithSimCourses(req, res, path) {
  const entry = { t: Date.now(), method: req.method, path, status: null, ms: null, sse: [] };
  api.push(entry);
  const url = new URL(path, GATEWAY);
  const headers = { ...req.headers, host: url.host };
  delete headers['accept-encoding'];
  delete headers.origin;
  delete headers.referer;
  try {
    const r = await fetch(url, { headers });
    const body = r.ok ? await r.json() : { works: [] };
    for (const c of simCourses.values()) {
      body.works = [simCourseWork(c, 'facturation'), ...(body.works ?? [])];
    }
    entry.status = 200;
    entry.response = body;
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify(body));
  } catch (e) {
    entry.status = 0;
    res.writeHead(502);
    res.end();
  }
  entry.ms = Date.now() - entry.t;
}

function stopSimCourse(req, res, path, chantier) {
  const entry = { t: Date.now(), method: req.method, path, status: 200, ms: 0, sse: [], sim: true };
  api.push(entry);
  for (const c of simCourses.values()) {
    if (!c.stoppedAt && (chantier === null || c.chantier === chantier)) {
      c.stoppedAt = Date.now();
      entry.stopped = c.key;
    }
  }
  res.writeHead(200, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify({ status: 'STOPPED' }));
}

function simulate(req, res, path, config) {
  const chunks = [];
  req.on('data', (c) => chunks.push(c));
  req.on('end', () => {
    let body = null;
    try { body = JSON.parse(Buffer.concat(chunks).toString('utf8')); } catch { /* corps illisible */ }
    const entry = { t: Date.now(), method: req.method, path, status: 200, ms: null, sse: [], body, sim: true };
    api.push(entry);
    const reply = simReply(body?.message, config);
    const turn = { start: Date.now(), end: null, message: body?.message ?? '', reply: reply.line };
    if (reply.launch) {
      // F-271 / SF-271-06 — le « oui » à une question de lancement programme la course simulée.
      simLaunches.push({ t: Date.now(), key: reply.launch, message: body?.message ?? '' });
      startSimCourse(reply.launch, config.subjectId, config);
    }
    simTurns.push(turn);
    res.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-cache' });
    const send = (event, data) => {
      res.write(`event: ${event}\ndata: ${JSON.stringify(data)}\n\n`);
      entry.sse.push({ t: Date.now(), event, data });
    };
    send('started', { at: new Date().toISOString() });
    const duration = /^\W*oui\b/i.test(body?.message ?? '') ? config.tourMs * 1.5 : config.tourMs;
    setTimeout(() => send('text', { text: `🎙 Je m’en occupe.\n` }), 800);
    setTimeout(() => {
      const text = `🎙 ${reply.line}`;
      send('text', { text });
      send('done', { reply: text, actions: [], messageId: `sim-${turn.start}` });
      turn.end = Date.now();
      entry.ms = turn.end - entry.t;
      res.end();
    }, duration);
    res.on('close', () => { turn.end ??= Date.now(); });
  });
}

function relay(req, res, path) {
  const chunks = [];
  req.on('data', (c) => chunks.push(c));
  req.on('end', () => {
    const body = Buffer.concat(chunks);
    const entry = { t: Date.now(), method: req.method, path, status: null, ms: null, sse: [] };
    if (KEEP_BODY.test(path) && body.length && /json/.test(req.headers['content-type'] ?? '')) {
      try { entry.body = JSON.parse(body.toString('utf8')); } catch { /* corps illisible : ignoré */ }
    }
    api.push(entry);
    const url = new URL(path, GATEWAY);
    const headers = { ...req.headers, host: url.host };
    delete headers['accept-encoding'];
    // Même origine que la passerelle (comme derrière l'ingress de la prod) : sinon CORS refuse les POST (403).
    delete headers.origin;
    delete headers.referer;
    const upstream = fetch(url, { method: req.method, headers, body: ['GET', 'HEAD'].includes(req.method) ? undefined : body,
      redirect: 'manual' });
    upstream.then(async (r) => {
      entry.status = r.status;
      const out = {};
      r.headers.forEach((v, k) => { if (!['content-encoding', 'content-length', 'transfer-encoding'].includes(k)) out[k] = v; });
      res.writeHead(r.status, out);
      if (!r.body) {
        entry.ms = Date.now() - entry.t;
        return res.end();
      }
      const sse = /event-stream/.test(r.headers.get('content-type') ?? '');
      // F-270 — le texte retranscrit d'un énoncé (réponse JSON de /utterance) : la phrase gardée pendant la réflexion
      // n'a pas d'autre trace côté banc.
      const keepResponse = /^\/api\/jarvis\/utterance/.test(path) && /json/.test(r.headers.get('content-type') ?? '');
      const raw = [];
      let buffer = '';
      const decoder = new TextDecoder();
      for await (const chunk of r.body) {
        res.write(chunk);
        if (keepResponse) raw.push(Buffer.from(chunk));
        if (sse) {
          buffer += decoder.decode(chunk, { stream: true });
          let sep;
          while ((sep = buffer.indexOf('\n\n')) >= 0) {
            const block = buffer.slice(0, sep);
            buffer = buffer.slice(sep + 2);
            const name = /^event:\s*(.*)$/m.exec(block)?.[1]?.trim() ?? 'message';
            const data = /^data:\s*(.*)$/m.exec(block)?.[1] ?? '';
            let parsed = data;
            try { parsed = JSON.parse(data); } catch { /* texte brut */ }
            entry.sse.push({ t: Date.now(), event: name, data: parsed });
          }
        }
      }
      entry.ms = Date.now() - entry.t;
      if (keepResponse) {
        try { entry.response = JSON.parse(Buffer.concat(raw).toString('utf8')); } catch { /* illisible */ }
      }
      res.end();
    }).catch((e) => {
      entry.status = 0;
      entry.error = String(e?.message ?? e).slice(0, 120);
      if (!res.headersSent) res.writeHead(502);
      res.end();
    });
  });
}

const server = createServer(async (req, res) => {
  const url = new URL(req.url, 'http://x');
  const path = decodeURIComponent(url.pathname);
  const sim = /^\/api\/workspaces\/([^/]+)\/chat\/stream$/.exec(path);
  if (sim && simulated.has(sim[1]) && req.method === 'POST') {
    return simulate(req, res, req.url, simulated.get(sim[1]));
  }
  // F-271 / SF-271-06 — les courses simulées : vues dans les travaux, arrêtées par « arrête LDIC-330 ».
  const stop = /^\/api\/workspaces\/([^/]+)\/journey\/autonomy\/stop$/.exec(path);
  if (stop && simulated.has(stop[1]) && req.method === 'POST') {
    const chantier = url.searchParams.get('chantier');
    return stopSimCourse(req, res, req.url, chantier ? Number(chantier) : null);
  }
  if (path === '/api/jarvis/works' && req.method === 'GET' && simCourses.size) {
    return worksWithSimCourses(req, res, req.url);
  }
  if (path.startsWith('/api/')) {
    return relay(req, res, req.url);
  }
  if (path === '/__banc/audio') {
    const file = url.searchParams.get('f');
    if (!allowedAudio.has(file)) {
      res.writeHead(404);
      return res.end();
    }
    res.writeHead(200, { 'Content-Type': 'audio/wav' });
    return res.end(await readFile(file));
  }
  let file = join(DIST, path);
  if (!existsSync(file) || path === '/' || !extname(path)) {
    file = join(DIST, 'index.html');
  }
  try {
    const data = await readFile(file);
    res.writeHead(200, { 'Content-Type': TYPES[extname(file)] ?? 'application/octet-stream' });
    res.end(data);
  } catch {
    res.writeHead(404);
    res.end();
  }
});
// F-257 / SF-257-06 — le WebSocket de la conversation en flux, relayé octet pour octet vers jarvis-voice (le ticket
// voyage dans le premier message, jamais dans l'URL : rien à garder ici).
server.on('upgrade', (req, socket, head) => {
  if (!req.url.startsWith('/voice/')) {
    socket.destroy();
    return;
  }
  const upstream = tcpConnect(Number(VOICE_SERVICE.port), VOICE_SERVICE.hostname, () => {
    const lines = [`${req.method} ${req.url} HTTP/1.1`];
    for (let i = 0; i < req.rawHeaders.length; i += 2) {
      const name = req.rawHeaders[i];
      lines.push(`${name}: ${/^host$/i.test(name) ? VOICE_SERVICE.host : req.rawHeaders[i + 1]}`);
    }
    upstream.write(lines.join('\r\n') + '\r\n\r\n');
    if (head?.length) upstream.write(head);
    upstream.pipe(socket);
    socket.pipe(upstream);
  });
  upstream.on('error', () => socket.destroy());
  socket.on('error', () => upstream.destroy());
});
await new Promise((r) => server.listen(PORT, r));
await mkdir(OUT, { recursive: true });

async function gatewayCosts() {
  try {
    const r = await fetch(`${GATEWAY}/api/jarvis/costs`, { headers: { Authorization: `Bearer ${TOKEN}` } });
    return r.ok ? await r.json() : null;
  } catch {
    return null;
  }
}

// ---------------------------------------------------------------------------------------------------------------
// Un scénario : une page neuve, la conversation mains libres démarrée seule (SF-233-12), puis les phrases jouées
// dans le micro quand Jarvis écoute (ou à l'instant prévu pour un enchaînement ou une coupure).
// ---------------------------------------------------------------------------------------------------------------
const component = () => window.ng.getComponent(document.querySelector('app-jarvis'));

/** Origine (ms epoch) du journal d'écoute de chaque page ouverte (`pageId`) : ses `t` y sont relatifs. */
let traceOrigins = {};

async function pageState(page) {
  try {
    const s = await page.evaluate((c) => {
      try {
        const cmp = (0, eval)(c)();
        const b = window.__banc;
        const last = [...b.events].reverse().find((e) => e.kind === 'sound_start' || e.kind === 'sound_end');
        return { state: cmp.state(), sounding: last?.kind === 'sound_start', lastSound: last?.t ?? 0,
          now: performance.timeOrigin + performance.now(), tracePage: cmp.trace.pageId,
          traceOrigin: Math.round(performance.timeOrigin + cmp.trace.started) };
      } catch (e) {
        return { state: null, error: String(e).slice(0, 80) };
      }
    }, component.toString());
    if (s.tracePage) traceOrigins[s.tracePage] = s.traceOrigin;
    return s;
  } catch (e) {
    // La page se recharge (contexte détruit) : on réessaie au tour de boucle suivant.
    return { state: null, error: String(e?.message ?? e).slice(0, 80) };
  }
}

/** Joue une phrase ; `null` si la page s'est rechargée pendant ce temps. */
async function say(page, url, id, gain = 1) {
  try {
    return await page.evaluate((u, i, g) => window.__banc.play(u, g, i), url, id, gain);
  } catch {
    return null;
  }
}

/** Attend que Jarvis écoute et se taise depuis `quietMs` (ou expire). */
async function waitListening(page, timeoutMs, quietMs = 1200) {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    const s = await pageState(page);
    if (s.state === 'ecoute' && !s.sounding && s.now - s.lastSound > quietMs) {
      return true;
    }
    await sleep(200);
  }
  return false;
}

/** Attend que Jarvis quitte l'écoute (réflexion, parole) — la phrase est prise — ou expire. */
async function waitLeaving(page, timeoutMs) {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    const s = await pageState(page);
    if (s.state && s.state !== 'ecoute') {
      return true;
    }
    await sleep(150);
  }
  return false;
}

/** Attend le début de la voix de Jarvis (pour une coupure). */
async function waitVoice(page, since, timeoutMs) {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    const t = probes.find((e) => e.kind === 'sound_start' && e.what === 'voix' && e.t > since)?.t ?? null;
    if (t) return t;
    await sleep(100);
  }
  return null;
}

/** Les sondes de la page, reçues au fil de l'eau (survivent à un rechargement). */
let probes = [];

function recordings(scenario) {
  if (scenario.captures) {
    // Les captures à texte d'abord, les vides ensuite : sept captures presque muettes à la suite font 60 s sans parole,
    // et la conversation s'arrête d'elle-même (SF-233-11) — la phrase suivante ne serait plus écoutée.
    // F-265 / SF-265-01 — les captures d'une voix tierce sont jouées par leur scénario (`voix-tierce`), pas ici.
    return Object.entries(index.captures).filter(([, e]) => !e.tiers)
      .sort((a, b) => Number(!a[1].expected) - Number(!b[1].expected) || a[1].at.localeCompare(b[1].at))
      .map(([id, e]) => ({ step: { say: id }, id, ...e }));
  }
  return scenario.steps.map((step) => {
    // F-265 / SF-265-01 — une étape peut jouer une vraie capture (`capture`) ou une phrase d'une autre voix (`voice`).
    if (step.capture) {
      const c = index.captures[step.capture];
      if (!c) throw new Error(`capture absente du corpus : ${step.capture}`);
      return { step, id: step.capture.slice(0, 8), ...c };
    }
    const voice = step.voice ?? scenario.voice;
    const e = index.synthetic[`${voice}/${step.say}`];
    if (!e) throw new Error(`phrase absente du corpus : ${voice}/${step.say} (lancer corpus.mjs)`);
    return { step, id: step.say, ...e };
  });
}

/** Témoin : la phrase dans un fichier lu par le micro factice de Chrome (12 s de silence avant, 25 s après). */
async function temoinFile(scenario) {
  const e = index.synthetic[`${scenario.voice}/${scenario.chromeMic}`];
  const pcm = pcmOf(await readFile(e.file));
  const file = join(OUT, `temoin-${scenario.chromeMic}.wav`);
  await writeFile(file, wav(Buffer.concat([Buffer.alloc(16000 * 2 * 12), pcm, Buffer.alloc(16000 * 2 * 25)])));
  return { file, entry: e };
}

/** La configuration du poste simulé d'un scénario : durée du tour, script (F-271), durée d'une course simulée. */
function simConfig(poste, subjectId) {
  return { tourMs: poste.tourMs ?? 15_000, script: poste.script ?? null, courseMs: poste.courseMs ?? 60_000, subjectId };
}

/** F-270 — le sujet sans poste du scénario (`poste`), créé pour lui et supprimé après ; son tour est simulé. */
async function openSimulatedSubject(poste) {
  const headers = { Authorization: `Bearer ${TOKEN}`, 'Content-Type': 'application/json' };
  const r = await fetch(`${GATEWAY}/api/workspaces/local`, { method: 'POST', headers,
    body: JSON.stringify({ name: poste.nom }) });
  if (!r.ok) throw new Error(`sujet simulé non créé : ${r.status}`);
  const id = (await r.json()).id;
  simulated.set(id, simConfig(poste, id));
  return id;
}

async function closeSimulatedSubject(id) {
  simulated.delete(id);
  await fetch(`${GATEWAY}/api/workspaces/${id}`, { method: 'DELETE',
    headers: { Authorization: `Bearer ${TOKEN}` } }).catch(() => undefined);
}

async function runScenario(scenario) {
  const simSubject = scenario.poste ? simSubjects.get(scenario.id) ?? null : null;
  if (simSubject) simulated.set(simSubject, simConfig(scenario.poste, simSubject));
  simTurns = [];
  simCourses.clear();
  simLaunches = [];
  const temoin = scenario.chromeMic ? await temoinFile(scenario) : null;
  const browser = await puppeteer.launch({ executablePath: '/usr/bin/google-chrome', headless: true,
    args: [...(temoin ? [`--use-file-for-fake-audio-capture=${temoin.file}%noloop`] : []), '--no-sandbox', '--window-size=1366,768', '--use-fake-ui-for-media-stream', '--use-fake-device-for-media-stream',
      '--autoplay-policy=no-user-gesture-required', '--use-angle=swiftshader', '--enable-unsafe-swiftshader',
      '--ignore-gpu-blocklist'] });
  const page = await browser.newPage();
  const pageErrors = [];
  probes = [];
  traceOrigins = {};
  page.on('pageerror', (e) => pageErrors.push(String(e.message).slice(0, 160)));
  await page.exposeFunction('__bancLog', (event) => { probes.push(event); });
  // Un rechargement de la page en plein scénario est un fait mesuré (la conversation repart de zéro).
  page.on('framenavigated', (frame) => {
    if (frame === page.mainFrame()) probes.push({ t: Date.now(), kind: 'page_navigated', url: frame.url().slice(0, 120) });
  });
  await page.setViewport({ width: 1366, height: 768 });
  // Vue 2D par défaut : sans GPU, la 3D en rendu logiciel (swiftshader) occupe le fil principal et gonfle toutes les
  // latences de plusieurs secondes — un biais du banc, pas de Jarvis. `--vue 3d` pour mesurer la 3D quand même.
  await page.evaluateOnNewDocument((token, view, loop) => {
    localStorage.setItem('cg_token', token);
    if (view === '2d') localStorage.setItem('cg.jarvis.view', '2d');
    localStorage.setItem('cg.jarvis.loop', loop);
  }, TOKEN, VIEW, LOOP);
  if (scenario.voile === false) {
    // F-271 / SF-271-06 — un scénario long (> 2 min sans souris) passerait sous le voile discret (F-259, actif par
    // défaut) : ses captures montreraient la page neutre au lieu de la scène.
    await page.evaluateOnNewDocument(() => localStorage.setItem('cg.veil.v2', JSON.stringify({ enabled: false })));
  }
  if (temoin) {
    await page.evaluateOnNewDocument(() => { window.__bancChromeMic = true; });
  }
  await page.evaluateOnNewDocument(MICRO);
  const apiFrom = api.length;
  const started = Date.now();
  await page.goto(`http://localhost:${PORT}/jarvis`, { waitUntil: 'load' });
  if (scenario.echo) {
    await page.evaluate((g) => { window.__banc.echo = g; }, scenario.echo).catch(() => undefined);
  }
  const ready = await waitListening(page, 45_000, 1500);
  if (scenario.noise) {
    await page.evaluate((g) => window.__banc.background(g), scenario.noise).catch(() => undefined);
  }
  const turns = [];
  if (temoin) {
    // Le fichier part à l'ouverture du micro : la phrase commence 12 s après le premier `getUserMedia`.
    const opened = probes.find((e) => e.kind === 'mic_get')?.t ?? null;
    const start = (opened ?? Date.now()) + 12_000;
    turns.push({ id: scenario.chromeMic, kind: 'temoin', expected: temoin.entry.expected, show: false, after: 'ecoute',
      start, end: start + temoin.entry.durationMs, speechEnd: start + temoin.entry.speechEndMs,
      activeMs: temoin.entry.activeMs });
    await sleep(Math.max(0, start - Date.now()) + 25_000);
  }
  const list = temoin ? [] : recordings(scenario);
  for (const [i, rec] of list.entries()) {
    const after = rec.step.after;
    const stepFrom = Date.now();
    if (rec.step.pauseMs) await sleep(rec.step.pauseMs);
    if (rec.step.waitSaid) {
      // F-270 — attendre que Jarvis ait DIT une phrase (« Vous confirmez ? ») avant de répondre.
      const said = new RegExp(rec.step.waitSaid, 'i');
      const end = Date.now() + (rec.step.waitMs ?? 60_000);
      while (Date.now() < end && !api.some((e) => e.t >= stepFrom - 30_000 && /\/api\/jarvis\/speech/.test(e.path)
          && said.test(e.body?.text ?? ''))) {
        await sleep(200);
      }
    }
    if (after === 'voix') {
      // Coupure : la phrase part `gapMs` après le début de la voix de Jarvis (réponse au tour précédent).
      await waitVoice(page, turns.at(-1)?.end ?? 0, 20_000);
      await sleep(rec.step.gapMs ?? 1500);
    } else if (after === 'fin') {
      await sleep(rec.step.gapMs ?? 800); // enchaînement : sans attendre la réponse
    } else {
      const ok = await waitListening(page, rec.step.waitMs ?? 40_000);
      if (!ok) turns.push({ id: rec.id, note: 'jarvis_n_ecoutait_pas' });
    }
    // F-270 — combien de temps la phrase a attendu que Jarvis écoute, et si un travail tournait en fond à ce moment.
    const waitedMs = Date.now() - stepFrom;
    if (rec.step.shot) {
      // F-271 / SF-271-06 — une capture de l'écran AVANT la phrase (ex. pendant une course : constellation, halo).
      await page.screenshot({ path: join(OUT, `${rec.step.shot}.png`) }).catch(() => undefined);
    }
    const url = `/__banc/audio?f=${encodeURIComponent(rec.file)}`;
    const played = await say(page, url, rec.id, rec.step.gain ?? 1);
    if (!played) {
      turns.push({ id: rec.id, note: 'page_rechargee' });
      continue;
    }
    turns.push({ id: rec.id, kind: rec.kind, expected: rec.expected, stream: rec.stream ?? null, show: !!rec.show,
      tiers: !!rec.tiers,
      after: after ?? 'ecoute', start: played.start, end: played.end,
      speechEnd: rec.speechEndMs === null ? null : played.start + rec.speechEndMs, activeMs: rec.activeMs,
      tag: rec.step.tag ?? null, expectRelation: rec.step.relation ?? null, waitedMs: scenario.poste ? waitedMs - (rec.step.pauseMs ?? 0) : null,
      workRunning: scenario.poste ? simTurns.some((w) => w.start <= played.start && (w.end === null || w.end > played.start))
        : null });
    // Le tour doit pouvoir commencer : on attend que Jarvis QUITTE l'écoute (il a pris la phrase), au plus 8 s ; sinon
    // la phrase suivante partirait pendant que celle-ci est encore en fin de tour.
    if (list[i + 1]?.step.after !== 'fin') {
      await waitLeaving(page, 8_000);
    }
  }
  // La dernière réponse, puis le journal d'écoute envoyé (sortie de page).
  await waitListening(page, 40_000);
  await sleep(1500);
  await pageState(page);
  await page.evaluate((c) => { try { (0, eval)(c)().trace.flush(); } catch { /* best-effort */ } }, component.toString())
    .catch(() => undefined);
  await sleep(800);
  const screen = await page.evaluate((c) => {
    try {
      const cmp = (0, eval)(c)();
      return { state: cmp.state(), notice: cmp.notice?.() ?? null };
    } catch {
      return null;
    }
  }, component.toString()).catch(() => null);
  await page.screenshot({ path: join(OUT, `${scenario.id}.png`) }).catch(() => undefined);
  await browser.close();
  return { id: scenario.id, label: scenario.label ?? scenario.id, ready, started, ended: Date.now(), turns,
    probes, api: api.slice(apiFrom), pageErrors, screen, traceOrigins: { ...traceOrigins },
    simTurns: simSubject ? simTurns.map((w) => ({ ...w })) : undefined,
    // F-271 / SF-271-06 — les départs de course simulée et les questions de lancement du poste simulé.
    simLaunches: scenario.poste?.script ? simLaunches.map((l) => ({ ...l })) : undefined,
    f271Expect: scenario.f271 ?? undefined };
}

const only = args.scenarios?.split(',');
const scenarios = spec.scenarios.filter((s) => !only || only.includes(s.id));
// Mise en température (la prod est chaude) : un échange et une phrase de voix, hors mesure.
async function warmUp() {
  const headers = { Authorization: `Bearer ${TOKEN}`, 'Content-Type': 'application/json' };
  try {
    const r = await fetch(`${GATEWAY}/api/jarvis/converse`, { method: 'POST', headers,
      body: JSON.stringify({ text: 'Bonjour Jarvis.' }) });
    await r.text();
    const s = await fetch(`${GATEWAY}/api/jarvis/speech`, { method: 'POST', headers, body: JSON.stringify({ text: 'Bonjour.' }) });
    await s.arrayBuffer();
  } catch {
    // la mesure dira ce qui ne marche pas
  }
}
// F-270 — les sujets simulés sont créés AVANT la mise en température : l'univers que lit le cerveau rapide est mis en
// cache 30 s ; créé juste avant le scénario, le sujet n'y serait pas encore.
const simSubjects = new Map();
// Un seul sujet par nom : deux sujets homonymes rendraient la cible ambiguë (le cerveau rapide demanderait lequel).
const byName = new Map();
for (const scenario of scenarios.filter((s) => s.poste)) {
  if (!byName.has(scenario.poste.nom)) byName.set(scenario.poste.nom, await openSimulatedSubject(scenario.poste));
  simSubjects.set(scenario.id, byName.get(scenario.poste.nom));
}
if (simSubjects.size) await sleep(31_000);
await warmUp();
const before = await gatewayCosts();
const runs = [];
for (const scenario of scenarios) {
  process.stderr.write(`scénario ${scenario.id}…\n`);
  runs.push(await runScenario(scenario));
}
for (const id of byName.values()) await closeSimulatedSubject(id);
const afterCosts = await gatewayCosts();
const report = analyse(runs, { before, after: afterCosts });
report.meta = { at: new Date().toISOString(), gateway: GATEWAY, dist: DIST, view: VIEW, scenarios: scenarios.map((s) => s.id),
  commit: process.env.BANC_COMMIT ?? null, loop: LOOP, voice: process.env.APP_JARVIS_VOICE_PROVIDER ?? null };
report.gate = gate(report);
await writeFile(join(OUT, 'rapport.json'), JSON.stringify({ ...report, runs }, null, 2));
const text = summary(report);
await writeFile(join(OUT, 'resume.txt'), text);
console.log(text);
console.log(`\nrapport : ${join(OUT, 'rapport.json')}`);
server.close();
process.exit(report.gate.pass ? 0 : 1);
