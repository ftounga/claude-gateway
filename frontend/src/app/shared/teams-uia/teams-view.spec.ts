import { TeamsCard } from '../../core/services/teams-uia.service';
import {
  authorOf,
  avatarTone,
  extraLinks,
  initialsOf,
  lastMessages,
  linkLabel,
  parseTeamsBlock,
  safeLink,
  withoutTeamsBlock,
} from './teams-view';

describe('teams-view (F-285 / SF-285-02)', () => {
  it('dit l\'auteur et ses initiales', () => {
    expect(authorOf({ author: 'Naïma Kherbouche', mine: false })).toBe('Naïma Kherbouche');
    expect(authorOf({ author: null, mine: true })).toBe('Moi');
    expect(authorOf({ author: '  ', mine: false })).toBe('Inconnu');
    expect(initialsOf('Naïma Kherbouche')).toBe('NK');
    expect(initialsOf('Projet Alpha | Général')).toBe('PG');
    expect(initialsOf('david')).toBe('DA');
    expect(initialsOf('')).toBe('?');
    expect(avatarTone('Naïma')).toBe(avatarTone('Naïma'));
    expect(avatarTone('Naïma')).toBeGreaterThanOrEqual(0);
    expect(avatarTone('Naïma')).toBeLessThan(4);
  });

  it('ne rend cliquables que les liens web (contenu tiers)', () => {
    expect(safeLink('https://exemple.fr/a')).toBe('https://exemple.fr/a');
    expect(safeLink('javascript:alert(1)')).toBeNull();
    expect(safeLink('data:text/html,<b>')).toBeNull();
    expect(safeLink('file:///c:/x')).toBeNull();
    expect(extraLinks({ text: 'voir https://a.fr/x', links: ['https://a.fr/x', 'https://b.fr/y', 'javascript:x',
      'https://b.fr/y'] })).toEqual(['https://b.fr/y']);
    expect(linkLabel('https://www.exemple.fr/chemin/')).toBe('exemple.fr/chemin');
  });

  it('retire le bloc et les marqueurs de ses captures, garde la saisie', () => {
    const card: TeamsCard = {
      id: 'c1', title: 'Naïma', newCount: 1, messages: [], block: 'Conversation Teams « Naïma » — 1 nouveau message\n— Naïma, 02/12 10:39 :\nSalut',
      deposits: ['.atelier/entrees/teams-capture.jpg'],
    };
    const content = `Regarde ça\n\n${card.block}\n[Image #1 = .atelier/entrees/teams-capture.jpg]`;
    expect(withoutTeamsBlock(content, card)).toBe('Regarde ça');
    expect(withoutTeamsBlock(card.block!, card)).toBe('');
    expect(withoutTeamsBlock('autre texte', card)).toBe('autre texte');
    expect(withoutTeamsBlock('texte', null)).toBe('texte');
  });

  it('relit le texte reçu par l\'agent en carte', () => {
    const card = parseTeamsBlock([
      'Conversation Teams « Projet Alpha » — 3 messages',
      '— Naïma Kherbouche, 02/12 10:39 :',
      'Le lot 4 est prêt.',
      'Deuxième ligne.',
      'Liens : https://exemple.fr/lot4',
      '— Moi, 02/12 10:41 :',
      'Merci !',
      '— Paul Martin :',
      'Regarde la capture',
      '[image dans le message]',
      '(2 message(s) plus ancien(s) visibles non rendus)',
    ].join('\n'));
    expect(card).not.toBeNull();
    expect(card!.title).toBe('Projet Alpha');
    expect(card!.origin).toBe('AGENT');
    expect(card!.messages.length).toBe(3);
    expect(card!.messages[0].author).toBe('Naïma Kherbouche');
    expect(card!.messages[0].time).toBe('02/12 10:39');
    expect(card!.messages[0].text).toBe('Le lot 4 est prêt.\nDeuxième ligne.');
    expect(card!.messages[0].links).toEqual(['https://exemple.fr/lot4']);
    expect(card!.messages[1].mine).toBeTrue();
    expect(card!.messages[2].time).toBeNull();
    expect(card!.messages[2].hasImage).toBeTrue();
    expect(card!.messages[2].text).toBe('Regarde la capture');
  });

  it('rend null pour un texte qui n\'a pas la forme du bloc', () => {
    expect(parseTeamsBlock('Teams n\'est pas ouvert sur ce poste.')).toBeNull();
    expect(parseTeamsBlock('Conversation Teams « X » — 0 message')).toBeNull();
    expect(parseTeamsBlock(null)).toBeNull();
  });

  it('garde les n derniers messages', () => {
    const m = (id: string) => ({ id, author: 'A', mine: false, timestamp: null, timestampIso: null, time: null,
      text: id, links: [], hasImage: false });
    expect(lastMessages([m('1'), m('2'), m('3'), m('4')], 3).map((x) => x.id)).toEqual(['2', '3', '4']);
    expect(lastMessages([m('1')], 3).length).toBe(1);
  });
});
