import { TeamsCard, TeamsPreviewMessage, TeamsUiaCollectResult } from '../../core/services/teams-uia.service';

/**
 * **Lire une conversation Teams à l'écran** (F-285 / SF-285-02) — fonctions pures, testées seules.
 *
 * <p>Le texte d'un message Teams est un **contenu tiers** : il n'est jamais interprété comme du HTML (le gabarit
 * l'interpole), et un lien n'est rendu cliquable que s'il est `http(s)`.</p>
 */

/** Le nom de l'outil de l'agent qui lit la conversation Teams ouverte (F-283 / SF-283-05). */
export const TEAMS_READ_TOOL = 'teams_conversation_ouverte';

/** L'auteur affiché : « Moi » pour mes messages, sinon le nom, sinon « Inconnu ». */
export function authorOf(message: Pick<TeamsPreviewMessage, 'author' | 'mine'>): string {
  if (message.mine) {
    return 'Moi';
  }
  const author = (message.author ?? '').trim();
  return author.length > 0 ? author : 'Inconnu';
}

/** Deux initiales (« Naïma Kherbouche » → « NK », « david » → « DA », « » → « ? »). */
export function initialsOf(name: string | null | undefined): string {
  const words = (name ?? '').replace(/[^\p{L}\p{N}\s'-]/gu, ' ').trim().split(/\s+/).filter((w) => w.length > 0);
  if (words.length === 0) {
    return '?';
  }
  if (words.length === 1) {
    return words[0].slice(0, 2).toLocaleUpperCase('fr-FR');
  }
  return (words[0][0] + words[words.length - 1][0]).toLocaleUpperCase('fr-FR');
}

/**
 * Un ton d'avatar stable par auteur (0 à 3), pour distinguer les interlocuteurs d'un groupe sans couleur nouvelle :
 * les quatre tons sont des mélanges des jetons de la surface (voir le SCSS).
 */
export function avatarTone(name: string | null | undefined): number {
  let hash = 0;
  for (const ch of name ?? '') {
    hash = (hash * 31 + ch.charCodeAt(0)) | 0;
  }
  return Math.abs(hash) % 4;
}

/** Seuls les liens web sont cliquables (contenu tiers : ni `javascript:`, ni `data:`, ni `file:`). */
export function safeLink(link: string | null | undefined): string | null {
  const value = (link ?? '').trim();
  return /^https?:\/\/[^\s]+$/i.test(value) ? value : null;
}

/** Les liens à montrer sous la bulle : ceux absents du texte, web seulement, sans doublon. */
export function extraLinks(message: Pick<TeamsPreviewMessage, 'links' | 'text'>): string[] {
  const text = message.text ?? '';
  const out: string[] = [];
  for (const link of message.links ?? []) {
    const safe = safeLink(link);
    if (safe && !text.includes(safe) && !out.includes(safe)) {
      out.push(safe);
    }
  }
  return out;
}

/** Un libellé court d'un lien (`https://www.exemple.fr/a/b` → `exemple.fr/a/b`). */
export function linkLabel(link: string): string {
  const label = link.replace(/^https?:\/\/(www\.)?/i, '').replace(/\/$/, '');
  return label.length > 48 ? `${label.slice(0, 47)}…` : label;
}

/** La carte d'un aperçu (ce qui partira), pour la bulle du message dans le fil. */
export function cardOf(result: TeamsUiaCollectResult): TeamsCard {
  return {
    id: result.id,
    title: result.title,
    origin: result.origin ?? 'SUJET',
    newCount: result.newCount,
    includeAll: result.includeAll,
    messages: result.messages ?? [],
    block: result.block,
    deposits: (result.deposits ?? []).map((d) => d.path),
    imageNotice: result.imageNotice,
  };
}

/**
 * Le texte de l'utilisateur, **sans** le bloc Teams que la carte remplace (ni les marqueurs des captures de la
 * carte, posés juste après) : la carte n'est qu'un rendu, le message envoyé à l'agent reste entier (D4).
 */
export function withoutTeamsBlock(content: string, card: TeamsCard | null | undefined): string {
  if (!card?.block || !content) {
    return content;
  }
  const at = content.indexOf(card.block);
  if (at < 0) {
    return content;
  }
  let after = content.slice(at + card.block.length);
  // Les marqueurs des captures de la carte suivent le bloc : « \n[Image #1 = chemin] … ».
  for (const path of card.deposits ?? []) {
    const marker = new RegExp(`^\\s*\\[(?:Image|Vidéo|Fichier) #\\d+ = ${escapeRegExp(path)}\\]`);
    after = after.replace(marker, '');
  }
  return (content.slice(0, at) + after).trim();
}

function escapeRegExp(value: string): string {
  return value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

const HEADER = /^Conversation Teams « (.*) » — (\d+) (?:nouveaux? )?messages?(?: \((\d+) plus ancien\(s\) omis\))?$/;
const AUTHOR = /^— (.+?)(?:, ([^,]+?))? :$/;
/** Les notes que la gateway ajoute sous le bloc (messages plus anciens non rendus, image non jointe). */
const NOTE = /^\((?:\d+ message\(s\) plus ancien\(s\) visibles non rendus|Image non jointe : .*)\)$/;

/**
 * **Relire le texte qu'a reçu l'agent** (outil `teams_conversation_ouverte`, D6) en carte, pour le fil. Le format est
 * celui de `TeamsUiaBlockFormatter` (F-283) : titre, puis `— Auteur, 02/12 10:39 :`, le texte, `Liens : …`,
 * `[image dans le message]`. Rend `null` si le texte n'a pas cette forme (le fil garde alors le texte brut).
 */
export function parseTeamsBlock(text: string | null | undefined): TeamsCard | null {
  if (!text) {
    return null;
  }
  const lines = text.replace(/\r\n/g, '\n').split('\n');
  const header = HEADER.exec(lines[0] ?? '');
  if (!header) {
    return null;
  }
  const messages: TeamsPreviewMessage[] = [];
  let current: TeamsPreviewMessage | null = null;
  let body: string[] = [];
  const flush = () => {
    if (current) {
      current.text = body.join('\n').replace(/\n+$/, '');
      messages.push(current);
    }
  };
  for (const line of lines.slice(1)) {
    const author = AUTHOR.exec(line);
    if (author) {
      flush();
      const name = author[1];
      current = {
        id: `m${messages.length + 1}`, author: name === 'Moi' ? null : name, mine: name === 'Moi',
        timestamp: author[2] ?? null, timestampIso: null, time: author[2] ?? null, text: '', links: [],
        hasImage: false,
      };
      body = [];
      continue;
    }
    if (!current) {
      continue; // « (n message(s) plus ancien(s) visibles non rendus) » et autres notes
    }
    if (NOTE.test(line)) {
      continue; // notes de la gateway, pas du contenu Teams
    }
    if (line.startsWith('Liens : ')) {
      current.links = line.slice('Liens : '.length).split(' ').filter((l) => l.length > 0);
    } else if (line === '[image dans le message]') {
      current.hasImage = true;
    } else {
      body.push(line);
    }
  }
  flush();
  if (messages.length === 0) {
    return null;
  }
  return {
    id: null, title: header[1], origin: 'AGENT', newCount: messages.length, includeAll: true, messages,
    block: text, deposits: [], imageNotice: null,
  };
}

/** Les `n` derniers messages (la carte du fil en montre 3, « voir les N » déplie). */
export function lastMessages(messages: TeamsPreviewMessage[], n: number): TeamsPreviewMessage[] {
  return messages.length > n ? messages.slice(messages.length - n) : messages;
}
