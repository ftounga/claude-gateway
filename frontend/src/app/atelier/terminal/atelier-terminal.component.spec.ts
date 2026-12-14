import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';
import {
  ComponentFixture,
  TestBed,
  discardPeriodicTasks,
  fakeAsync,
  tick,
} from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { MatTooltip } from '@angular/material/tooltip';
import { By } from '@angular/platform-browser';
import { NoopAnimationsModule } from '@angular/platform-browser/animations';
import { provideRouter } from '@angular/router';

import { AtelierTerminalComponent } from './atelier-terminal.component';
import { HostPresenceService } from '../../core/services/host-presence.service';
import { AtelierThreadItem } from '../atelier.types';
import { AtelierTerminalBlock } from '../../core/models/atelier.models';
import { AtelierFileDiffView } from './terminal-diff';
import { findPanelCommand } from './slash-panel-commands';
import { PushActivationService } from '../../core/services/push-activation.service';

/**
 * Vue terminal immersive (F-30 SF-30-07) : composant de présentation. On vérifie le rendu des lignes
 * (`>` demande, `$` commande, sortie, coût) et les événements émis — aucun appel réseau n'est en jeu.
 */
describe('AtelierTerminalComponent', () => {
  let fixture: ComponentFixture<AtelierTerminalComponent>;
  let component: AtelierTerminalComponent;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [AtelierTerminalComponent, NoopAnimationsModule],
      // Depuis F-68 / SF-68-01, la barre du terminal est un fil d'Ariane : ses niveaux sont des
      // liens, et un `routerLink` a besoin d'un routeur pour calculer son `href`.
      providers: [
        // F-133 / SF-133-15 : la barre de budget de la semaine vit dans la barre du terminal
        // et lit `/api/admin/cost/summary`. Sans droit de lecture, elle ne montre rien —
        // c'est l'état par défaut de ces tests.
        provideHttpClient(),
        provideHttpClientTesting(),provideRouter([])],
    }).compileComponents();
    fixture = TestBed.createComponent(AtelierTerminalComponent);
    component = fixture.componentInstance;
    component.projectName = 'mon-projet';
  });

  function text(): string {
    return (fixture.nativeElement as HTMLElement).textContent ?? '';
  }

  it('affiche le nom du projet et une invite d\'accueil quand rien n\'a encore été exécuté', () => {
    fixture.detectChanges();

    expect(text()).toContain('mon-projet');
    expect(fixture.nativeElement.querySelector('.terminal-hint')).not.toBeNull();
  });

  // ------------------------------------------------ appartenance (F-49 / SF-49-03)

  it('dit chez QUEL client on travaille : la pastille du poste et son nom écrit', () => {
    component.hostName = 'Poste CAGIP';
    fixture.detectChanges();
    const badge = fixture.nativeElement.querySelector('.forge-crumb--host') as HTMLElement;

    expect(badge).not.toBeNull();
    expect(badge.querySelector('.host-badge__mark')?.textContent?.trim()).toBe('PC');
    expect(badge.querySelector('.host-badge__name')?.textContent?.trim()).toBe('Poste CAGIP');
  });

  it('pose le poste sur SA propre surface — la barre est navy, l\'encre du poste ne l\'est pas', () => {
    component.hostName = 'Poste CAGIP';
    fixture.detectChanges();
    const chip = fixture.nativeElement.querySelector('.host-badge--chip') as HTMLElement;

    expect(chip).not.toBeNull();
    expect(chip.style.background).not.toBe('');
  });

  it('n\'affiche aucun poste quand le projet n\'est rattaché à aucune machine', () => {
    component.hostName = null;
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.forge-crumb--host')).toBeNull();
    expect(text()).toContain('mon-projet');
  });

  // ------------------------------------------------ état de mission (F-60 / SF-60-02)

  it('dit OÙ EN EST la mission quand elle n\'avance pas, avec son libellé écrit', () => {
    component.hostName = 'Poste CAGIP';
    component.hostMission = 'CLOSED';
    fixture.detectChanges();
    const badge = fixture.nativeElement.querySelector('.forge-crumb__mission') as HTMLElement;

    expect(badge).not.toBeNull();
    expect(badge.textContent).toContain('Clôturé');
    // Deux registres côte à côte, aucun ne mange l'autre : l'identité du poste reste entière.
    expect(fixture.nativeElement.querySelector('.host-badge__name')?.textContent?.trim())
      .toBe('Poste CAGIP');
  });

  it('ne met rien en tête de barre quand la mission est simplement en cours', () => {
    component.hostName = 'Poste CAGIP';
    component.hostMission = null;
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.forge-crumb__mission')).toBeNull();
    expect(fixture.nativeElement.querySelector('.forge-crumb--host')).not.toBeNull();
  });

  // ------------------------------------------------ fil d'Ariane (F-68 / SF-68-01)

  it('dit où l\'on est ET chez qui : « Forge › poste › projet », chaque niveau cliquable', () => {
    component.hostName = 'Poste CAGIP';
    component.hostId = 'h1';
    component.projectId = 'w1';
    fixture.detectChanges();
    const trail: HTMLAnchorElement[] = Array.from(
      fixture.nativeElement.querySelectorAll('.forge-crumb'),
    );

    expect(trail.length).toBe(3);
    expect(trail[0].getAttribute('href')).toBe('/forge');
    // « Chez qui » ramène à la carte de ce client sur l'accueil de la Forge.
    expect(trail[1].getAttribute('href')).toBe('/forge/h1');
    expect(trail[2].getAttribute('href')).toBe('/atelier/w1');
    expect(trail[2].getAttribute('aria-current')).toBe('page');
    expect(trail[2].textContent?.trim()).toBe('mon-projet');
  });

  it('un terminal Teams ramène à son client dans la Vigie (F-106 / SF-106-03)', () => {
    component.hostName = 'Poste CAGIP';
    component.hostId = 'h1';
    component.projectId = 'wtt1';
    component.projectName = 'Terminal Teams';
    component.teamsTerminal = true;
    fixture.detectChanges();
    const trail: HTMLAnchorElement[] = Array.from(
      fixture.nativeElement.querySelectorAll('.forge-crumb'),
    );

    expect(trail[0].textContent?.trim()).toBe('Vigie');
    expect(trail[0].getAttribute('href')).toBe('/vigie');
    expect(trail[1].getAttribute('href')).toBe('/vigie/h1?onglet=conversations');
  });

  it('omet le niveau du poste quand le projet n\'est rattaché à aucune machine', () => {
    component.hostName = null;
    component.projectId = 'w1';
    fixture.detectChanges();
    const trail: HTMLAnchorElement[] = Array.from(
      fixture.nativeElement.querySelectorAll('.forge-crumb'),
    );

    // « Forge › mon-projet » : jamais « aucun poste », qui se lirait comme un défaut.
    expect(trail.length).toBe(2);
    expect(trail[1].textContent?.trim()).toBe('mon-projet');
  });

  it('garde le fil utilisable quand l\'identifiant du poste n\'est pas encore connu', () => {
    component.hostName = 'Poste CAGIP';
    component.hostId = null;
    fixture.detectChanges();
    const host = fixture.nativeElement.querySelector('.forge-crumb--host') as HTMLAnchorElement;

    expect(host.getAttribute('href')).toBe('/forge');
  });

  it('rend la demande en ligne d\'invite et les commandes avec leur sortie', () => {
    const turn: AtelierThreadItem[] = [
      { id: 'u1', role: 'USER', content: 'lance les tests', actions: [] },
      {
        id: 'a1',
        role: 'ASSISTANT',
        content: 'Tests verts.',
        actions: [],
        terminal: [
          {
            tool: 'bash',
            command: 'npm test',
            toolUseId: 'tu_1',
            threadId: null,
            output: '12 passing',
            hasOutput: true,
            error: false,
            expanded: false,
          },
        ],
        cost: { elapsedSeconds: 65, tokens: 12_400 },
      },
    ];
    component.messages = turn;
    fixture.detectChanges();

    const prompt = fixture.nativeElement.querySelector('.terminal-prompt-line');
    expect(prompt.textContent).toContain('lance les tests');
    const command = fixture.nativeElement.querySelector('.terminal-command');
    expect(command.textContent).toContain('npm test');
    expect(fixture.nativeElement.querySelector('.terminal-output').textContent).toContain('12 passing');
    expect(fixture.nativeElement.querySelector('.terminal-cost').textContent).toContain('1:05');
  });

  it('rend les pièces jointes DANS la bulle du message qui défile (F-169 / SF-169-03)', () => {
    component.messages = [
      {
        id: 'u1', role: 'USER', content: 'décris l\'image', actions: [],
        files: [{ path: 'entrees/capture.png', size: 2411 }],
      },
    ];
    fixture.detectChanges();

    // La puce vit DANS la bulle de la question (donc dans `.terminal-scrollback`, elle défile).
    const bubble = fixture.nativeElement.querySelector('.terminal-question') as HTMLElement;
    const chip = bubble.querySelector('.terminal-attachment--in-bubble') as HTMLElement;
    expect(chip).not.toBeNull();
    expect(chip.querySelector('.terminal-attachment__name')?.textContent?.trim()).toBe('capture.png');
    expect(chip.querySelector('.terminal-attachment__size')?.textContent?.trim()).not.toBe('');
    // Lecture, pas composition : aucune croix de suppression dans la bulle.
    expect(chip.querySelector('.terminal-attachment__remove')).toBeNull();
  });

  // F-285 / SF-285-02 (D4) — la carte Teams remplace le bloc texte dans la bulle ; la saisie reste.
  it('rend la carte Teams du message à la place du bloc texte (F-285 / SF-285-02)', () => {
    const block = 'Conversation Teams « Naïma Kherbouche » — 1 nouveau message\n— Naïma Kherbouche, 02/12 10:39 :\nLe lot 4';
    component.messages = [{
      id: 'u1', role: 'USER', content: `relis ça\n\n${block}`, actions: [],
      teams: { id: 'c1', title: 'Naïma Kherbouche', origin: 'SUJET', newCount: 1, block, messages: [
        { id: 'm1', author: 'Naïma Kherbouche', mine: false, timestamp: null, timestampIso: null, time: '02/12 10:39',
          text: 'Le lot 4', links: [], hasImage: false }] },
    }];
    fixture.detectChanges();

    const bubble = fixture.nativeElement.querySelector('.terminal-question') as HTMLElement;
    expect(bubble.querySelector('.terminal-request')?.textContent?.trim()).toBe('relis ça');
    const card = bubble.querySelector('app-teams-card') as HTMLElement;
    expect(card).not.toBeNull();
    expect(card.querySelector('.tb__text')?.textContent).toBe('Le lot 4');
    expect(bubble.textContent).not.toContain('Conversation Teams «');
  });

  // F-285 / SF-285-02 (D6) — ce que l'agent a lu dans Teams, en carte ; le texte reçu reste dépliable.
  it('rend en carte la lecture de Teams par l\'agent (F-285 / SF-285-02)', () => {
    component.messages = [{
      id: 'a1', role: 'ASSISTANT', content: 'Lu.', actions: [],
      terminal: [{
        tool: 'teams_conversation_ouverte', command: undefined, toolUseId: 'tu_1', threadId: null,
        output: 'Conversation Teams « Projet Alpha » — 1 message\n— Paul Martin, 02/12 10:39 :\nOn livre jeudi ?',
        hasOutput: true, error: false, expanded: false,
      }],
    }];
    fixture.detectChanges();

    const card = fixture.nativeElement.querySelector('.terminal-block app-teams-card') as HTMLElement;
    expect(card).not.toBeNull();
    expect(card.textContent).toContain('Lu par l\'agent dans Teams');
    expect(card.querySelector('.tb__text')?.textContent).toBe('On livre jeudi ?');
    expect(fixture.nativeElement.querySelector('.terminal-block .terminal-output')).toBeNull();
    (fixture.nativeElement.querySelector('.terminal-block .terminal-toggle') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.terminal-block .terminal-output')).not.toBeNull();
  });

  it('ne rend aucune pièce jointe dans la bulle d\'un message sans fichier (F-169 / SF-169-03)', () => {
    component.messages = [{ id: 'u1', role: 'USER', content: 'bonjour', actions: [] }];
    fixture.detectChanges();

    const bubble = fixture.nativeElement.querySelector('.terminal-question') as HTMLElement;
    expect(bubble.querySelector('.terminal-attachment--in-bubble')).toBeNull();
  });

  it('marque en erreur le bloc d\'une commande en échec', () => {
    component.messages = [
      {
        id: 'a1',
        role: 'ASSISTANT',
        content: '',
        actions: [],
        terminal: [
          {
            tool: 'bash',
            command: 'npm run build',
            toolUseId: null,
            threadId: null,
            output: 'command not found',
            hasOutput: true,
            error: true,
            expanded: false,
          },
        ],
      },
    ];
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.terminal-block.failed')).not.toBeNull();
  });

  it('n\'affiche aucun coût quand le tour n\'en porte pas', () => {
    component.messages = [
      { id: 'a1', role: 'ASSISTANT', content: 'Fait.', actions: [], terminal: [] },
    ];
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.terminal-cost')).toBeNull();
  });

  // ------------------------------------------------ réponse essentielle mise en avant (F-126 / SF-126-01)

  it('met en avant l\'essentiel balisé et rend le détail dessous', () => {
    component.messages = [
      {
        id: 'a1',
        role: 'ASSISTANT',
        content: '<<essentiel>>\nNon — la sandbox ne valide pas.\n<</essentiel>>\nLes quatre divergences mesurées : sqs-trigger absent, etc.',
        actions: [],
      },
    ];
    fixture.detectChanges();

    const essential = fixture.nativeElement.querySelector('.terminal-essential') as HTMLElement;
    const detail = fixture.nativeElement.querySelector('.terminal-detail') as HTMLElement;
    expect(essential).not.toBeNull();
    expect(detail).not.toBeNull();
    expect(essential.querySelector('.terminal-essential-label')?.textContent?.trim()).toBe("L'essentiel");
    expect(essential.textContent).toContain('Non — la sandbox ne valide pas.');
    expect(detail.textContent).toContain('Les quatre divergences');
    // Le marqueur brut n'apparaît jamais dans le DOM rendu.
    expect(text()).not.toContain('<<essentiel>>');
    expect(text()).not.toContain('<</essentiel>>');
  });

  it('rend normalement un message SANS marqueur (repli gracieux, aucune régression)', () => {
    component.messages = [
      { id: 'a1', role: 'ASSISTANT', content: 'Une réponse tout à fait normale.', actions: [] },
    ];
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.terminal-essential')).toBeNull();
    const agent = fixture.nativeElement.querySelector('.terminal-agent') as HTMLElement;
    expect(agent).not.toBeNull();
    expect(agent.textContent).toContain('Une réponse tout à fait normale.');
  });

  it('n\'affecte pas le strip du marqueur fin-de-tour (F-125) et le combine avec l\'essentiel', () => {
    component.messages = [
      {
        id: 'a1',
        role: 'ASSISTANT',
        content: '<<essentiel>>\nOui.\n<</essentiel>>\nDétail.\n\n<!-- fin-de-tour: promotion=aucune; dette=0 -->',
        actions: [],
      },
    ];
    fixture.detectChanges();

    // L'essentiel est mis en avant, le marqueur fin-de-tour est strippé, aucun marqueur brut visible.
    expect(fixture.nativeElement.querySelector('.terminal-essential')).not.toBeNull();
    expect(text()).toContain('Oui.');
    expect(text()).toContain('Détail.');
    expect(text()).not.toContain('fin-de-tour');
    expect(text()).not.toContain('<<essentiel>>');
  });

  // ------------------------------------------------ questions repérables + navigateur (F-126 / SF-126-02)

  it('rend une question de l\'utilisateur repérable : badge Q1, libellé et ancre', () => {
    component.messages = [
      { id: 'u1', role: 'USER', content: 'La sandbox valide-t-elle ?', actions: [] },
    ];
    fixture.detectChanges();

    const q = fixture.nativeElement.querySelector('.terminal-question') as HTMLElement;
    expect(q).not.toBeNull();
    expect(q.getAttribute('id')).toBe('terminal-q-1');
    expect(q.querySelector('.terminal-qbadge')?.textContent?.trim()).toBe('Q1');
    expect(q.querySelector('.terminal-qmeta')?.textContent?.trim()).toBe('Votre question');
    expect(q.textContent).toContain('La sandbox valide-t-elle ?');
  });

  it('numérote les questions successives et pose leurs ancres', () => {
    component.messages = [
      { id: 'u1', role: 'USER', content: 'Première ?', actions: [] },
      { id: 'a1', role: 'ASSISTANT', content: 'Oui.', actions: [] },
      { id: 'u2', role: 'USER', content: 'Deuxième ?', actions: [] },
    ];
    fixture.detectChanges();

    const questions = fixture.nativeElement.querySelectorAll('.terminal-question');
    expect(questions.length).toBe(2);
    expect(questions[0].getAttribute('id')).toBe('terminal-q-1');
    expect(questions[1].getAttribute('id')).toBe('terminal-q-2');
    expect(questions[1].querySelector('.terminal-qbadge')?.textContent?.trim()).toBe('Q2');
  });

  it('affiche un rail « Vos questions » listant chaque question, en terminal interactif', () => {
    component.readOnly = false;
    component.messages = [
      { id: 'u1', role: 'USER', content: 'Première ?', actions: [] },
      { id: 'u2', role: 'USER', content: 'Deuxième ?', actions: [] },
    ];
    fixture.detectChanges();

    const rail = fixture.nativeElement.querySelector('.terminal-qrail') as HTMLElement;
    expect(rail).not.toBeNull();
    const items = rail.querySelectorAll('.terminal-qrail__item');
    expect(items.length).toBe(2);
    expect(items[0].textContent).toContain('Première ?');
    expect((items[0].querySelector('.terminal-qrail__n') as HTMLElement).textContent?.trim()).toBe('1');
    expect(fixture.nativeElement.querySelector('.terminal-scrollback--railed')).not.toBeNull();
  });

  it('ne montre aucun rail en lecture seule (une tuile montre le flux, rien d\'autre)', () => {
    component.readOnly = true;
    component.messages = [
      { id: 'u1', role: 'USER', content: 'Première ?', actions: [] },
    ];
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.terminal-qrail')).toBeNull();
    expect(fixture.nativeElement.querySelector('.terminal-scrollback--railed')).toBeNull();
    // La question reste stylée même en lecture seule.
    expect(fixture.nativeElement.querySelector('.terminal-question')).not.toBeNull();
  });

  it('ne montre aucun rail quand aucune question n\'a été posée', () => {
    component.readOnly = false;
    component.messages = [
      { id: 'a1', role: 'ASSISTANT', content: 'Bonjour.', actions: [] },
    ];
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.terminal-qrail')).toBeNull();
    expect(fixture.nativeElement.querySelector('.terminal-scrollback--railed')).toBeNull();
  });

  it('saute à la question quand on clique dans le rail (ancre + scroll)', () => {
    component.readOnly = false;
    component.messages = [
      { id: 'u1', role: 'USER', content: 'Première ?', actions: [] },
      { id: 'u2', role: 'USER', content: 'Deuxième ?', actions: [] },
    ];
    fixture.detectChanges();

    const target = fixture.nativeElement.querySelector('#terminal-q-2') as HTMLElement;
    const spy = spyOn(target, 'scrollIntoView');
    const secondItem = fixture.nativeElement.querySelectorAll('.terminal-qrail__item')[1] as HTMLButtonElement;
    secondItem.click();

    expect(spy).toHaveBeenCalled();
  });

  // --- Bas du fil dégagé des boutons flottants (F-158 / SF-158-21) ---
  //
  // Garde-fou INDÉPENDANT DU VIEWPORT (patron SF-158-09/19) : on inspecte la CSSOM et non `matchMedia`,
  // de sorte que le test tient quelle que soit la taille de la fenêtre Karma. On récupère la règle
  // `.terminal-scrollback` (le conteneur qui défile, PAS `--railed`) SOUS `@media (max-width:819px)` et on
  // lit sa réserve basse, calibrée sur l'ancrage RÉEL des FAB (SF-158-19/20 : ancrage 112 px + hauteur
  // 48 px + jour + encoche). NB : Chrome replie les littéraux `112px + 48px` en `160px` dans la CSSOM —
  // on assemble donc sur les jetons signifiants (160 px replié, `--cg-space-3`, `safe-area`), pas sur la
  // chaîne calc() brute.

  /** La déclaration de style de `.terminal-scrollback` (base, pas `--railed`) sous <= 819 px, ou null. */
  function mobileScrollbackStyle(): CSSStyleDeclaration | null {
    fixture.detectChanges();
    for (const sheet of Array.from(document.styleSheets)) {
      let rules: CSSRuleList;
      try {
        rules = sheet.cssRules;
      } catch {
        continue;
      }
      for (const rule of Array.from(rules)) {
        if (!(rule instanceof CSSMediaRule) || !/max-width:\s*819px/.test(rule.media.mediaText)) {
          continue;
        }
        for (const inner of Array.from(rule.cssRules)) {
          // `.terminal-scrollback[_ngcontent-…]` : le crochet écarte `.terminal-scrollback--railed`
          // et le sélecteur descendant `… .terminal-qrail`.
          if (inner instanceof CSSStyleRule && /\.terminal-scrollback\[/.test(inner.selectorText)) {
            return inner.style;
          }
        }
      }
    }
    return null;
  }

  it('sous 819 px, le fil réserve en bas la clairance des boutons flottants (112 px + 48 px + jour + safe-area)', () => {
    const style = mobileScrollbackStyle();
    expect(style).not.toBeNull();

    // La dernière portion du fil / du rail « Vos questions » défile AU-DESSUS de la bande des FAB, jamais
    // masquée : réserve = ancrage FAB (112) + hauteur FAB (48) [= 160 replié par Chrome] + jour
    // (`--cg-space-3`) + encoche (`safe-area-inset-bottom`, pour SUIVRE la remontée des FAB).
    const pad = style!.getPropertyValue('padding-bottom');
    expect(pad).toContain('160px');
    expect(pad).toContain('var(--cg-space-3)');
    expect(pad).toContain('env(safe-area-inset-bottom)');

    // Le même dégagement s'applique aux sauts d'ancre du rail (clic « Vos questions »).
    const scrollPad = style!.getPropertyValue('scroll-padding-bottom');
    expect(scrollPad).toContain('160px');
    expect(scrollPad).toContain('var(--cg-space-3)');
    expect(scrollPad).toContain('env(safe-area-inset-bottom)');
  });

  it('rend le tour en cours au fil de l\'eau', () => {
    component.streaming = {
      tokens: null,
      status: 'running',
      blocks: [
        {
          tool: 'bash',
          command: 'npm install',
          toolUseId: 'tu_1',
          threadId: null,
          output: '',
          hasOutput: false,
          error: false,
          expanded: false,
        },
      ],
      text: 'Installation en cours.',
    };
    component.submitting = true;
    component.elapsedLabel = '0:12';
    fixture.detectChanges();

    expect(text()).toContain('npm install');
    expect(text()).toContain('Installation en cours.');
    expect(text()).toContain('0:12');
  });

  it('émet quit, resetSandbox et openFiles depuis la barre d\'en-tête', () => {
    const emitted: string[] = [];
    component.quit.subscribe(() => emitted.push('quit'));
    component.resetSandbox.subscribe(() => emitted.push('reset'));
    component.openFiles.subscribe(() => emitted.push('files'));
    fixture.detectChanges();

    const buttons: HTMLButtonElement[] = Array.from(
      fixture.nativeElement.querySelectorAll('.terminal-bar-actions button'),
    );
    buttons.forEach((b) => b.click());

    expect(emitted).toEqual(['files', 'reset', 'quit']);
  });

  // ------------------------------------------------ nouveau départ visible (F-117 / SF-117-03)

  it('émet restart depuis l\'action « Nouveau départ » de l\'en-tête', () => {
    let restarted = 0;
    component.restart.subscribe(() => (restarted += 1));
    fixture.detectChanges();

    const button = fixture.nativeElement.querySelector('.terminal-restart') as HTMLButtonElement;
    expect(button).not.toBeNull();
    button.click();

    expect(restarted).toBe(1);
  });

  // -------------------------------------------- compacter maintenant (F-162 / SF-162-04)

  it('émet compactNow depuis l\'action « Compacter maintenant », distincte de « Nouveau départ »', () => {
    let compacted = 0;
    let restarted = 0;
    component.compactNow.subscribe(() => (compacted += 1));
    component.restart.subscribe(() => (restarted += 1));
    fixture.detectChanges();

    const compact = fixture.nativeElement.querySelector('.terminal-compact') as HTMLButtonElement;
    const restart = fixture.nativeElement.querySelector('.terminal-restart') as HTMLButtonElement;
    expect(compact).not.toBeNull();
    expect(restart).not.toBeNull();
    expect(compact).not.toBe(restart); // deux gestes distincts

    compact.click();
    expect(compacted).toBe(1);
    expect(restarted).toBe(0); // « Compacter » ne déclenche jamais « Nouveau départ »
  });

  // ---------------------------- F-245 / SF-245-03 : la ligne-lien du fil Jarvis

  it('rend une ligne-lien comme une ligne cliquable qui ouvre le chantier à la réponse', () => {
    component.messages = [{
      id: 'l1', role: 'LINK', actions: [],
      content: '↗ Helios · chantier 3 — « relancer le déploiement » · fait\n🎙 Le déploiement est relancé.',
      link: { workspaceId: 'w-helios', chantier: 3, messageId: 'm4', status: 'FAIT' },
    }];
    fixture.detectChanges();

    const line = fixture.nativeElement.querySelector('a.terminal-link-line') as HTMLAnchorElement;
    expect(line).not.toBeNull();
    expect(line.getAttribute('href')).toBe('/atelier/w-helios?chantier=3&message=m4');
    expect(line.textContent).toContain('↗ Helios · chantier 3 — « relancer le déploiement » · fait — 🎙 Le déploiement');
    expect(line.getAttribute('data-status')).toBe('FAIT');
    // Une ligne, pas une bulle de question.
    expect(fixture.nativeElement.querySelector('.terminal-question')).toBeNull();
  });

  it('une ligne-lien en cours, sans chantier ni réponse, ouvre le sujet seul', () => {
    component.messages = [{
      id: 'l2', role: 'LINK', actions: [], content: '↗ Doc archi — « relire » · en cours',
      link: { workspaceId: 'w-doc', chantier: null, messageId: null, status: 'EN_COURS' },
    }];
    fixture.detectChanges();

    const line = fixture.nativeElement.querySelector('a.terminal-link-line') as HTMLAnchorElement;
    expect(line.getAttribute('href')).toBe('/atelier/w-doc');
  });

  it('une réponse porte l\'ancre vers laquelle une ligne-lien fait défiler', () => {
    component.messages = [{ id: 'm4', role: 'ASSISTANT', actions: [], content: 'Relancé.' }];
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[data-message-id="m4"]')).not.toBeNull();
  });

  it('affiche la barre de compaction pendant une compaction manuelle', () => {
    component.compactingNow = true;
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.terminal-compaction-bar')).not.toBeNull();
  });

  it('affiche le marqueur « Conversation compactée · N » au succès d\'une compaction manuelle', () => {
    component.compactingNow = false;
    component.compactionMarker = { kind: 'compaction', label: 'Conversation compactée · 5 tours résumés' };
    fixture.detectChanges();

    const marker = fixture.nativeElement.querySelector('.terminal-flux-marker') as HTMLElement;
    expect(marker).not.toBeNull();
    expect(marker.textContent).toContain('Conversation compactée · 5 tours résumés');
  });

  // ---------------------------- F-117 / SF-117-10 : plus de bandeau « conversation longue » (40 tours)

  it('n\'affiche plus aucun bandeau « conversation longue », même sur un fil très long', () => {
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.terminal-compaction-hint')).toBeNull();
    expect(fixture.nativeElement.textContent).not.toContain('Cette conversation est longue');
  });

  it('« Nouveau départ » se présente comme le geste pour repartir à blanc et changer de sujet', () => {
    fixture.detectChanges();
    const restart = fixture.debugElement.query(By.css('.terminal-restart'));
    expect(restart).not.toBeNull();
    expect(restart.injector.get(MatTooltip).message).toContain('Repartir à blanc pour changer de sujet');
    expect(fixture.nativeElement.querySelector('.terminal-compact')).not.toBeNull();
  });

  it('n\'émet pas send sur une saisie vide, ni pendant un envoi', () => {
    let sent = 0;
    component.send.subscribe(() => (sent += 1));

    component.draft = '   ';
    component.submit();
    expect(sent).toBe(0);

    component.draft = 'lance les tests';
    component.submitting = true;
    component.submit();
    expect(sent).toBe(0);

    component.submitting = false;
    component.submit();
    expect(sent).toBe(1);
  });

  it('F-204 : sans bannière, la demande de notifications se greffe sur l\'envoi, pas sur une saisie vide', () => {
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('app-terminal-push-invite')).toBeNull();
    const push = TestBed.inject(PushActivationService);
    const ask = spyOn(push, 'askOnceOnGesture');

    component.draft = '   ';
    component.submit();
    expect(ask).not.toHaveBeenCalled();

    component.draft = 'lance les tests';
    component.submit();
    expect(ask).toHaveBeenCalledTimes(1);
  });

  // ------------------------------------ F-121 / SF-121-23 : slash-commands dans le composer

  it('ouvre un menu de slash-commands quand la saisie commence par « / »', () => {
    component.draft = '/';
    fixture.detectChanges();

    const menu = fixture.nativeElement.querySelector('.slash-menu');
    expect(menu).not.toBeNull();
    expect(menu.querySelectorAll('.slash-menu__item').length).toBeGreaterThan(0);
  });

  it('ne montre aucun menu pour une saisie ordinaire', () => {
    component.draft = 'lance les tests';
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.slash-menu')).toBeNull();
  });

  it('à l\'envoi, expanse une slash-command connue en son prompt imposé puis émet send', () => {
    const drafts: string[] = [];
    let sent = 0;
    component.draftChange.subscribe((value) => drafts.push(value));
    component.send.subscribe(() => (sent += 1));

    component.draft = '/revue';
    component.submit();

    expect(drafts.length).toBe(1);
    expect(drafts[0]).toContain('Passe en revue les modifications');
    expect(drafts[0]).not.toBe('/revue');
    expect(sent).toBe(1);
  });

  it('à l\'envoi, un texte sans « / » part inchangé (le parseur ne réécrit pas le brouillon)', () => {
    const drafts: string[] = [];
    let sent = 0;
    component.draftChange.subscribe((value) => drafts.push(value));
    component.send.subscribe(() => (sent += 1));

    component.draft = 'lance les tests';
    component.submit();

    expect(drafts).toEqual([]);
    expect(sent).toBe(1);
  });

  // ------------------------------------ F-165 / SF-165-01 : commandes slash vue/action (aucun tour)

  it('taper « / » propose aussi la commande vue/action /aide dans le menu', () => {
    component.draft = '/';
    fixture.detectChanges();

    const titles = Array.from(
      fixture.nativeElement.querySelectorAll('.slash-menu__name'),
    ).map((n) => (n as HTMLElement).textContent?.trim());
    expect(titles).toContain('/aide');
  });

  it('dispatcher /aide n\'émet AUCUN send, vide le brouillon et rend un panneau dans le fil', () => {
    const drafts: string[] = [];
    let sent = 0;
    component.draftChange.subscribe((value) => drafts.push(value));
    component.send.subscribe(() => (sent += 1));

    component.draft = '/aide';
    component.submit();
    fixture.detectChanges();

    // La garantie fondatrice : une vue ne coûte aucun tour.
    expect(sent).toBe(0);
    // Le brouillon est consommé (vidé).
    expect(drafts).toContain('');
    // Un panneau apparaît dans le fil, avec le corps /aide.
    expect(component.slashPanels().length).toBe(1);
    expect(fixture.nativeElement.querySelector('app-atelier-slash-panel')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('app-atelier-slash-help')).not.toBeNull();
  });

  it('fermer un panneau le retire du fil', () => {
    component.draft = '/aide';
    component.submit();
    fixture.detectChanges();
    expect(component.slashPanels().length).toBe(1);

    component.dismissPanel(component.slashPanels()[0]);
    fixture.detectChanges();

    expect(component.slashPanels().length).toBe(0);
    expect(fixture.nativeElement.querySelector('app-atelier-slash-panel')).toBeNull();
  });

  // ------------------------------------ F-165 / SF-165-02 : /cout (vue économie du fil, aucun tour)

  it('taper « / » propose aussi la commande vue /cout dans le menu', () => {
    component.draft = '/';
    fixture.detectChanges();

    const titles = Array.from(
      fixture.nativeElement.querySelectorAll('.slash-menu__name'),
    ).map((n) => (n as HTMLElement).textContent?.trim());
    expect(titles).toContain('/cout');
  });

  it('dispatcher /cout n\'émet AUCUN send et lit l\'économie du fil via un GET de lecture', () => {
    const http = TestBed.inject(HttpTestingController);
    let sent = 0;
    component.send.subscribe(() => (sent += 1));
    component.projectId = 'w1';

    component.draft = '/cout';
    component.submit();
    fixture.detectChanges();

    // La garantie fondatrice : une vue ne coûte aucun tour.
    expect(sent).toBe(0);
    expect(component.slashPanels().length).toBe(1);
    expect(component.slashPanels()[0].panelKind).toBe('cost');
    expect(component.slashPanels()[0].costState).toBe('loading');

    // Une VUE interroge un endpoint REST de LECTURE (jamais la boucle modèle).
    const req = http.expectOne('/api/workspaces/w1/chat/cost-summary');
    expect(req.request.method).toBe('GET');
    req.flush({
      currency: 'EUR', cumulativeEur: 0.46, lastTurnEur: 0.46, turnCount: 1,
      breakdown: {
        writeEur: 0.08, writePercent: 49, readEur: 0.04, readPercent: 24,
        outputEur: 0.05, outputPercent: 27,
      },
      hotCachePercent: 90, contextTokens: 100000, contextPages: 200,
      liveTurns: 3, foldedTurns: 5, trendEur: [0.46],
    });
    fixture.detectChanges();

    expect(component.slashPanels()[0].costState).toBe('ready');
    expect(fixture.nativeElement.querySelector('app-atelier-slash-cost')).not.toBeNull();
  });

  it('/cout sans projet connu bascule en échec, sans aucun tour ni appel', () => {
    const http = TestBed.inject(HttpTestingController);
    let sent = 0;
    component.send.subscribe(() => (sent += 1));
    component.projectId = null;

    component.draft = '/cout';
    component.submit();
    fixture.detectChanges();

    expect(sent).toBe(0);
    expect(component.slashPanels()[0].costState).toBe('error');
    http.expectNone('/api/workspaces/null/chat/cost-summary');
  });

  // ------------------------------------ F-165 / SF-165-03 : /contexte (vue état mémoire, aucun tour)

  it('taper « / » propose aussi la commande vue /contexte dans le menu', () => {
    component.draft = '/';
    fixture.detectChanges();

    const titles = Array.from(
      fixture.nativeElement.querySelectorAll('.slash-menu__name'),
    ).map((n) => (n as HTMLElement).textContent?.trim());
    expect(titles).toContain('/contexte');
  });

  it('dispatcher /contexte n\'émet AUCUN send et lit l\'état mémoire via un GET de lecture', () => {
    const http = TestBed.inject(HttpTestingController);
    let sent = 0;
    component.send.subscribe(() => (sent += 1));
    component.projectId = 'w1';

    component.draft = '/contexte';
    component.submit();
    fixture.detectChanges();

    // La garantie fondatrice : une vue ne coûte aucun tour.
    expect(sent).toBe(0);
    expect(component.slashPanels().length).toBe(1);
    expect(component.slashPanels()[0].panelKind).toBe('context');
    expect(component.slashPanels()[0].contextState).toBe('loading');

    // Une VUE interroge un endpoint REST de LECTURE (jamais la boucle modèle).
    const req = http.expectOne('/api/workspaces/w1/chat/context-summary');
    expect(req.request.method).toBe('GET');
    req.flush({
      contextTokens: 60000, contextPages: 120, liveTurns: 3, foldedTurns: 5,
      hasAnchoredSummary: true, compactionEnabled: true, triggerTokens: 120000,
      triggerPages: 240, fillPercent: 50, keepRecentTurns: 6, recallSemantic: true,
    });
    fixture.detectChanges();

    expect(component.slashPanels()[0].contextState).toBe('ready');
    expect(fixture.nativeElement.querySelector('app-atelier-slash-contexte')).not.toBeNull();
  });

  // ------------------------------------ F-117 / SF-117-09 : voir la passation (lecture, aucun tour)

  it('« Voir la passation » ouvre le panneau de la passation sans toucher au brouillon ni lancer de tour', () => {
    const http = TestBed.inject(HttpTestingController);
    let sent = 0;
    let draftChanged = 0;
    component.send.subscribe(() => (sent += 1));
    component.draftChange.subscribe(() => (draftChanged += 1));
    component.projectId = 'w1';

    component.openHandoffPanel();
    fixture.detectChanges();

    expect(sent).toBe(0);
    expect(draftChanged).toBe(0);
    expect(component.slashPanels()[0].panelKind).toBe('handoff');
    const req = http.expectOne('/api/workspaces/w1/chat/handoff');
    expect(req.request.method).toBe('GET');
    req.flush({ summary: '## Objectif\nx', length: 13 });
    fixture.detectChanges();

    expect(component.slashPanels()[0].handoffState).toBe('ready');
    expect(fixture.nativeElement.querySelector('app-atelier-slash-passation')).not.toBeNull();
  });

  it('sans résumé, le panneau de la passation dit qu\'il n\'y en a pas encore', () => {
    const http = TestBed.inject(HttpTestingController);
    component.projectId = 'w1';

    component.draft = '/passation';
    component.submit();
    http.expectOne('/api/workspaces/w1/chat/handoff').flush({ summary: null, length: 0 });

    expect(component.slashPanels()[0].handoffState).toBe('none');
  });

  it('le marqueur de compaction propose « Voir la passation »', () => {
    component.compactionMarker = { kind: 'compaction', label: 'Conversation compactée · 4 tours résumés' };
    fixture.detectChanges();

    const link = fixture.nativeElement.querySelector('.terminal-flux-marker-link') as HTMLButtonElement;
    expect(link?.textContent).toContain('Voir la passation');
  });

  it('/contexte sans projet connu bascule en échec, sans aucun tour ni appel', () => {
    const http = TestBed.inject(HttpTestingController);
    let sent = 0;
    component.send.subscribe(() => (sent += 1));
    component.projectId = null;

    component.draft = '/contexte';
    component.submit();
    fixture.detectChanges();

    expect(sent).toBe(0);
    expect(component.slashPanels()[0].contextState).toBe('error');
    http.expectNone('/api/workspaces/null/chat/context-summary');
  });

  // ------------------------------------ F-165 / SF-165-04 : /quota + /budget (vues, aucun tour)

  it('taper « / » propose aussi /quota et /budget dans le menu', () => {
    component.draft = '/';
    fixture.detectChanges();

    const titles = Array.from(
      fixture.nativeElement.querySelectorAll('.slash-menu__name'),
    ).map((n) => (n as HTMLElement).textContent?.trim());
    expect(titles).toEqual(jasmine.arrayContaining(['/quota', '/budget']));
  });

  it('dispatcher /quota n\'émet AUCUN send et lit la conso du plan via GET /api/usage', () => {
    const http = TestBed.inject(HttpTestingController);
    let sent = 0;
    component.send.subscribe(() => (sent += 1));

    component.draft = '/quota';
    component.submit();
    fixture.detectChanges();

    expect(sent).toBe(0);
    expect(component.slashPanels()[0].panelKind).toBe('quota');
    expect(component.slashPanels()[0].quotaState).toBe('loading');

    const req = http.expectOne('/api/usage');
    expect(req.request.method).toBe('GET');
    req.flush({
      usedTokens: 800000, quotaTokens: 1000000, remainingTokens: 200000,
      periodStart: '2026-09-01', periodEnd: '2026-10-01',
    });
    fixture.detectChanges();

    expect(component.slashPanels()[0].quotaState).toBe('ready');
    expect(fixture.nativeElement.querySelector('app-atelier-slash-quota')).not.toBeNull();
  });

  it('/quota sans réseau bascule en échec, sans aucun tour', () => {
    const http = TestBed.inject(HttpTestingController);
    let sent = 0;
    component.send.subscribe(() => (sent += 1));

    component.draft = '/quota';
    component.submit();
    fixture.detectChanges();

    http.expectOne('/api/usage').error(new ProgressEvent('error'));
    fixture.detectChanges();

    expect(sent).toBe(0);
    expect(component.slashPanels()[0].quotaState).toBe('error');
  });

  it('dispatcher /budget n\'émet AUCUN send et rend le corps budget (dégradé sans budget lisible)', () => {
    const http = TestBed.inject(HttpTestingController);
    let sent = 0;
    component.send.subscribe(() => (sent += 1));

    component.draft = '/budget';
    component.submit();
    fixture.detectChanges();

    expect(sent).toBe(0);
    expect(component.slashPanels()[0].panelKind).toBe('budget');
    expect(fixture.nativeElement.querySelector('app-atelier-slash-budget')).not.toBeNull();

    // Le corps réutilise le service partagé, qui lit une fois /api/admin/cost/summary. Sans droit,
    // la lecture échoue et le budget dégrade (aucun budget d'autrui exposé).
    const budgetReads = http.match((r) => r.url === '/api/admin/cost/summary');
    budgetReads.forEach((r) => r.flush({ clients: [] } as unknown as object));
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.budget-note')).not.toBeNull();
  });

  // ------------------------------------ F-165 / SF-165-05 : /poste + /sujet (vues, aucun tour)

  it('taper « / » propose aussi /poste et /sujet dans le menu', () => {
    component.draft = '/';
    fixture.detectChanges();
    const titles = Array.from(
      fixture.nativeElement.querySelectorAll('.slash-menu__name'),
    ).map((n) => (n as HTMLElement).textContent?.trim());
    expect(titles).toEqual(jasmine.arrayContaining(['/poste', '/sujet']));
  });

  it('dispatcher /poste avec un poste lit /api/runner-hosts et rend la bonne ligne, sans send', () => {
    const http = TestBed.inject(HttpTestingController);
    let sent = 0;
    component.send.subscribe(() => (sent += 1));
    component.hostId = 'h1';

    component.draft = '/poste';
    component.submit();
    fixture.detectChanges();

    expect(sent).toBe(0);
    expect(component.slashPanels()[0].panelKind).toBe('poste');
    expect(component.slashPanels()[0].posteState).toBe('loading');

    const req = http.expectOne('/api/runner-hosts');
    expect(req.request.method).toBe('GET');
    req.flush([
      { id: 'other', name: 'Autre', connected: false, createdAt: '2026-01-01' },
      { id: 'h1', name: 'Poste ACME', os: 'Linux', shell: 'posix', rootName: 'dev',
        connected: true, lastSeenAt: new Date().toISOString(), createdAt: '2026-01-01' },
    ]);
    fixture.detectChanges();

    expect(component.slashPanels()[0].posteState).toBe('ready');
    expect(component.slashPanels()[0].poste?.name).toBe('Poste ACME');
    expect(fixture.nativeElement.querySelector('app-atelier-slash-poste')).not.toBeNull();

    // Les lectures annexes déclenchées par l'affectation de hostId (budget, coûts projet) sont hors sujet.
    http.match((r) => r.url.startsWith('/api/admin/cost')).forEach((r) => r.flush({ clients: [] }));
  });

  it('/poste sans poste (hostId absent) affiche « pas de poste » sans aucun appel ni tour', () => {
    const http = TestBed.inject(HttpTestingController);
    let sent = 0;
    component.send.subscribe(() => (sent += 1));
    component.hostId = null;

    component.draft = '/poste';
    component.submit();
    fixture.detectChanges();

    expect(sent).toBe(0);
    expect(component.slashPanels()[0].posteState).toBe('none');
    http.expectNone('/api/runner-hosts');
  });

  it('dispatcher /sujet lit /resume et rend la carte du projet, sans send', () => {
    const http = TestBed.inject(HttpTestingController);
    let sent = 0;
    component.send.subscribe(() => (sent += 1));
    component.projectId = 'w1';

    component.draft = '/sujet';
    component.submit();
    fixture.detectChanges();

    expect(sent).toBe(0);
    expect(component.slashPanels()[0].panelKind).toBe('sujet');

    const req = http.expectOne('/api/workspaces/w1/chat/resume');
    expect(req.request.method).toBe('GET');
    req.flush({ turns: 5, lastMessageAt: null, threadStartedAt: null, prompt: 'NONE',
      mode: 'ACT', plan: [] });
    fixture.detectChanges();

    expect(component.slashPanels()[0].sujetState).toBe('ready');
    expect(component.slashPanels()[0].sujet?.turns).toBe(5);
    expect(fixture.nativeElement.querySelector('app-atelier-slash-sujet')).not.toBeNull();
  });

  it('/sujet sans projet connu bascule en échec, sans appel ni tour', () => {
    const http = TestBed.inject(HttpTestingController);
    let sent = 0;
    component.send.subscribe(() => (sent += 1));
    component.projectId = null;

    component.draft = '/sujet';
    component.submit();
    fixture.detectChanges();

    expect(sent).toBe(0);
    expect(component.slashPanels()[0].sujetState).toBe('error');
    http.expectNone('/api/workspaces/null/chat/resume');
  });

  // ------------------------------------ F-165 / SF-165-06 : actions /compacter /nouveau /rappel

  it('dispatcher /compacter ÉMET la sortie existante compactNow, jamais send', () => {
    let sent = 0;
    let compact = 0;
    component.send.subscribe(() => (sent += 1));
    component.compactNow.subscribe(() => (compact += 1));

    component.draft = '/compacter';
    component.submit();
    fixture.detectChanges();

    expect(sent).toBe(0);
    expect(compact).toBe(1);
    expect(component.slashPanels()[0].panelKind).toBe('compact');
    expect(fixture.nativeElement.querySelector('app-atelier-slash-action')).not.toBeNull();
  });

  it('dispatcher /nouveau ÉMET la sortie existante restart, jamais send', () => {
    let sent = 0;
    let restarted = 0;
    component.send.subscribe(() => (sent += 1));
    component.restart.subscribe(() => (restarted += 1));

    component.draft = '/nouveau';
    component.submit();
    fixture.detectChanges();

    expect(sent).toBe(0);
    expect(restarted).toBe(1);
    expect(component.slashPanels()[0].panelKind).toBe('restart');
  });

  it('dispatcher /rappel <terme> n\'émet AUCUN send et cherche via GET /recall', () => {
    const http = TestBed.inject(HttpTestingController);
    let sent = 0;
    component.send.subscribe(() => (sent += 1));
    component.projectId = 'w1';

    component.draft = '/rappel vpc';
    component.submit();
    fixture.detectChanges();

    expect(sent).toBe(0);
    expect(component.slashPanels()[0].panelKind).toBe('recall');
    expect(component.slashPanels()[0].recallState).toBe('loading');

    const req = http.expectOne((r) => r.url === '/api/workspaces/w1/chat/recall');
    expect(req.request.method).toBe('GET');
    expect(req.request.params.get('q')).toBe('vpc');
    req.flush({ query: 'vpc', semantic: false,
      extracts: [{ role: 'user', excerpt: 'Le VPC…', createdAt: '2026-09-30T10:00:00Z' }] });
    fixture.detectChanges();

    expect(component.slashPanels()[0].recallState).toBe('ready');
    expect(fixture.nativeElement.querySelector('app-atelier-slash-recall')).not.toBeNull();
  });

  it('/rappel sans terme affiche l\'invite, sans aucun appel ni tour', () => {
    const http = TestBed.inject(HttpTestingController);
    let sent = 0;
    component.send.subscribe(() => (sent += 1));
    component.projectId = 'w1';

    component.draft = '/rappel';
    component.submit();
    fixture.detectChanges();

    expect(sent).toBe(0);
    expect(component.slashPanels()[0].recallState).toBe('empty');
    http.expectNone((r) => r.url === '/api/workspaces/w1/chat/recall');
  });

  it('une vue reste dispatchable même au plafond de terminaux vivants (elle ne coûte rien)', () => {
    let sent = 0;
    component.send.subscribe(() => (sent += 1));
    component.liveLimitReached = true;

    component.draft = '/aide';
    component.submit();

    expect(sent).toBe(0);
    expect(component.slashPanels().length).toBe(1);
  });

  // ------------------------------------ F-84 / SF-84-06 : un message pendant un tour est une précision

  it('pendant un tour de la boucle maison, le champ reste actif et le bouton dit « Préciser »', () => {
    let sent = 0;
    component.send.subscribe(() => (sent += 1));
    component.steerable = true;
    component.submitting = true;
    component.draft = 'en fait, saute les tests';
    fixture.detectChanges();

    const button = fixture.nativeElement.querySelector(
      '.terminal-input button[type="submit"]',
    ) as HTMLButtonElement;
    const field = fixture.nativeElement.querySelector('.terminal-field') as HTMLInputElement;
    expect(button.textContent?.trim()).toBe('Préciser');
    expect(button.disabled).toBe(false);
    expect(field.disabled).toBe(false);

    component.submit();
    expect(sent).withContext('la précision part : ce n’est pas un second tour, c’est au parent d’en décider')
      .toBe(1);
  });

  it('hors tour, le bouton dit « Envoyer »', () => {
    component.steerable = true;
    component.submitting = false;
    fixture.detectChanges();

    const button = fixture.nativeElement.querySelector(
      '.terminal-input button[type="submit"]',
    ) as HTMLButtonElement;
    expect(button.textContent?.trim()).toBe('Envoyer');
  });

  it('dit où en est chaque précision : en attente, prise en compte, tour de suite, non prise en compte', () => {
    const precision = (id: string, content: string, steer: AtelierThreadItem['steer']): AtelierThreadItem =>
      ({ id, role: 'USER', content, actions: [], steer });
    component.messages = [
      precision('p1', 'une', { steerId: 's1', status: 'pending' }),
      precision('p2', 'deux', { steerId: 's2', status: 'applied', step: 3 }),
      precision('p3', 'trois', { steerId: 's3', status: 'followup' }),
      precision('p4', 'quatre', { steerId: 's4', status: 'dropped' }),
    ];
    fixture.detectChanges();

    const states = Array.from(
      fixture.nativeElement.querySelectorAll('.terminal-steer-state') as NodeListOf<HTMLElement>,
    ).map((el) => el.textContent?.trim());
    expect(states).toEqual([
      'ajouté à l’analyse en cours — lu dès la fin de l’outil en cours',
      'ajouté à l’analyse en cours · lu à l’étape 3',
      'ouvre un tour de suite',
      'non prise en compte — tour arrêté',
    ]);
  });

  it('replie une sortie longue et la déplie à la demande', () => {
    const block = {
      tool: 'bash',
      command: 'npm install',
      toolUseId: null,
      threadId: null,
      output: Array.from({ length: 30 }, (_, i) => `ligne ${i + 1}`).join('\n'),
      hasOutput: true,
      error: false,
      expanded: false,
    };
    component.messages = [
      { id: 'a1', role: 'ASSISTANT', content: '', actions: [], terminal: [block] },
    ];
    fixture.detectChanges();

    expect(component.hiddenLineCount(block)).toBe(10);
    expect(component.visibleOutput(block).split('\n').length).toBe(20);

    component.toggleBlock(block);

    expect(component.visibleOutput(block)).toBe(block.output);
  });
  // ---- F-32 / SF-32-02 : interrompre un run en cours ----

  it('n\'affiche le bouton Interrompre que pendant une exécution', () => {
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.terminal-interrupt')).toBeNull();

    component.submitting = true;
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.terminal-interrupt')).not.toBeNull();
  });

  it('émet la demande d\'interruption au clic', () => {
    component.submitting = true;
    fixture.detectChanges();
    let emitted = 0;
    component.interrupt.subscribe(() => (emitted += 1));

    fixture.nativeElement.querySelector('.terminal-interrupt').click();

    expect(emitted).toBe(1);
  });

  it('rend le bouton inerte et annonce l\'attente tant que la demande est en vol', () => {
    // L'arrêt vient à une frontière sûre : annoncer un arrêt immédiat serait faux.
    component.submitting = true;
    component.interrupting = true;
    fixture.detectChanges();

    const button = fixture.nativeElement.querySelector('.terminal-interrupt') as HTMLButtonElement;
    expect(button.disabled).toBeTrue();
    expect(button.textContent).toContain('Interruption');
  });

  it('marque « Exécution interrompue » le tour arrêté, sans le retirer du fil', () => {
    component.messages = [
      {
        id: 'a1',
        role: 'ASSISTANT',
        content: 'Arrêté.',
        actions: [],
        terminal: [
          {
            tool: 'bash',
            command: 'npm install',
            toolUseId: 'tu_1',
            threadId: null,
            output: 'installing…',
            hasOutput: true,
            error: false,
            expanded: false,
          },
        ],
        cost: { elapsedSeconds: 42, tokens: 1_000 },
        interrupted: true,
      },
    ];
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.terminal-interrupted').textContent)
      .toContain('Exécution interrompue');
    // Le tour reste entier : il a réellement eu lieu et il est facturé.
    expect(fixture.nativeElement.querySelector('.terminal-command').textContent).toContain('npm install');
    expect(fixture.nativeElement.querySelector('.terminal-cost')).not.toBeNull();
  });

  it('n\'affiche aucune mention d\'interruption sur un tour mené à son terme', () => {
    component.messages = [
      { id: 'a1', role: 'ASSISTANT', content: 'Terminé.', actions: [] },
    ];
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.terminal-interrupted')).toBeNull();
  });

  // ---- F-36 / SF-36-04 + F-39 / SF-39-15 : plafond de dépense du message atteint ----

  it('annonce le plafond de dépense du message, sans parler du quota mensuel', () => {
    component.messages = [
      {
        id: 'a1',
        role: 'ASSISTANT',
        content: 'J\'ai commencé…',
        actions: [],
        cost: { elapsedSeconds: 42, tokens: 1_000 },
        budgetReached: true,
      },
    ];
    fixture.detectChanges();

    const banner = fixture.nativeElement.querySelector('.terminal-budget') as HTMLElement;
    expect(banner).not.toBeNull();
    // Le vocabulaire suit l'écran unique (SF-39-08) : « run » nommait le tour du moteur hébergé,
    // le plafond porte désormais sur LE MESSAGE, quel que soit le moteur.
    expect(banner.textContent).toContain('Plafond de dépense de ce message');
    // Ce n'est pas le quota mensuel : dire l'un pour l'autre enverrait l'utilisateur au mauvais geste.
    expect(banner.textContent).not.toContain('quota');
    // Le tour reste entier : réponse et coût conservés.
    expect(fixture.nativeElement.querySelector('.terminal-cost')).not.toBeNull();
  });

  it('dit comment reprendre selon le moteur, sans inventer de sandbox sur la machine', () => {
    // F-39 / SF-39-15 : le texte de F-36 promettait de reprendre « dans la même sandbox ». Sur la
    // machine de l'utilisateur il n'y en a pas, et l'y envoyer chercher une explication serait un
    // faux repère.
    component.messages = [
      { id: 'a1', role: 'ASSISTANT', content: 'J\'ai commencé…', actions: [], budgetReached: true },
    ];

    component.engine = 'HOSTED_SANDBOX';
    fixture.detectChanges();
    let hint = fixture.nativeElement.querySelector('.terminal-budget-hint') as HTMLElement;
    expect(hint.textContent).toContain('sandbox');

    component.engine = 'LOCAL_MACHINE';
    fixture.detectChanges();
    hint = fixture.nativeElement.querySelector('.terminal-budget-hint') as HTMLElement;
    expect(hint.textContent).toContain('votre machine');
    expect(hint.textContent).not.toContain('sandbox');
    // Ce qui vaut des deux côtés ne bouge pas : le travail est conservé, relancer débloque.
    expect(hint.textContent).toContain('conservé');
  });

  it('propose le rachat de tokens et émet l\'ouverture de la facturation', () => {
    component.messages = [
      { id: 'a1', role: 'ASSISTANT', content: 'J\'ai commencé…', actions: [], budgetReached: true },
    ];
    fixture.detectChanges();
    const emitted: boolean[] = [];
    component.openBilling.subscribe(() => emitted.push(true));

    const action = fixture.nativeElement.querySelector('.terminal-budget-action') as HTMLButtonElement;
    action.click();

    expect(emitted.length).toBe(1);
  });

  it('n\'affiche aucune mention de plafond sur un tour mené à son terme', () => {
    component.messages = [
      { id: 'a1', role: 'ASSISTANT', content: 'Terminé.', actions: [] },
    ];
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.terminal-budget')).toBeNull();
  });

  // ---- F-34 / SF-34-02 : instructions portées par le projet ----

  it('annonce le fichier d\'instructions du projet et émet son ouverture', () => {
    component.instructionsPath = 'CLAUDE.md';
    fixture.detectChanges();

    const button = fixture.nativeElement.querySelector('.terminal-instructions') as HTMLButtonElement;
    expect(button).not.toBeNull();
    expect(button.textContent).toContain('CLAUDE.md');

    let opened = false;
    component.openInstructions.subscribe(() => (opened = true));
    button.click();

    expect(opened).toBeTrue();
  });

  it('n\'affiche rien quand le projet ne porte pas d\'instructions', () => {
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.terminal-instructions')).toBeNull();
  });

  // ---- F-33 / SF-33-03 : invite d'autorisation ----

  it("affiche la commande soumise à autorisation et émet la décision", () => {
    component.pendingConfirmation = {
      toolUseId: 'sevt_1',
      source: 'HOSTED_SANDBOX',
      tool: 'bash',
      detail: 'rm -rf build',
      answering: false,
      denying: false,
      reason: '',
      deadline: null,
      timeoutMs: null,
    };
    fixture.detectChanges();

    const ask = fixture.nativeElement.querySelector('.terminal-ask') as HTMLElement;
    expect(ask).not.toBeNull();
    expect(ask.textContent).toContain('rm -rf build');

    let decision: boolean | undefined;
    component.confirmDecision.subscribe((allow: boolean) => (decision = allow));
    (ask.querySelector('.terminal-ask-allow') as HTMLButtonElement).click();

    expect(decision).toBeTrue();
  });

  it("n'affiche aucune invite tant qu'aucune autorisation n'est demandée", () => {
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.terminal-ask')).toBeNull();
  });

  it("propose le champ de motif au refus, puis émet le refus", () => {
    component.pendingConfirmation = {
      toolUseId: 'sevt_1',
      source: 'HOSTED_SANDBOX',
      tool: 'bash',
      detail: 'rm -rf build',
      answering: false,
      denying: true,
      reason: '',
      deadline: null,
      timeoutMs: null,
    };
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.terminal-ask-reason')).not.toBeNull();

    let decision: boolean | undefined;
    component.confirmDecision.subscribe((allow: boolean) => (decision = allow));
    const buttons = Array.from(
      fixture.nativeElement.querySelectorAll('.terminal-ask-actions button'),
    ) as HTMLButtonElement[];
    buttons[buttons.length - 1].click();

    expect(decision).toBeFalse();
  });

  it("laisse les actions inertes pendant l'envoi d'une décision", () => {
    component.pendingConfirmation = {
      toolUseId: 'sevt_1',
      source: 'HOSTED_SANDBOX',
      tool: 'bash',
      detail: 'ls',
      answering: true,
      denying: false,
      reason: '',
      deadline: null,
      timeoutMs: null,
    };
    fixture.detectChanges();

    const buttons = Array.from(
      fixture.nativeElement.querySelectorAll('.terminal-ask-actions button'),
    ) as HTMLButtonElement[];
    expect(buttons.every((b) => b.disabled)).toBeTrue();
  });

  // ---- F-73 / SF-73-03 : ce que l'écran dit au moment d'autoriser ----

  /** Invite en attente, telle qu'elle arrive quand la porte est armée. */
  function asking(): void {
    component.pendingConfirmation = {
      toolUseId: 'sevt_1',
      source: 'LOCAL_MACHINE',
      tool: 'bash',
      detail: 'cat .env',
      answering: false,
      denying: false,
      reason: '',
      deadline: null,
      timeoutMs: null,
    };
  }

  it("dit la portée de ce qu'on autorise quand la commande part sur la machine", () => {
    asking();
    component.executionTarget = 'RUNNER';
    fixture.detectChanges();

    const scope = fixture.nativeElement.querySelector('.terminal-ask-scope') as HTMLElement;
    expect(scope).not.toBeNull();
    // Le confinement est retiré (F-73 / SF-73-01) : ce que l'utilisateur lit ici est la seule
    // chose qui reste entre lui et une fuite de secret client.
    expect(scope.textContent).toContain('avec les droits de votre compte');
    expect(scope.textContent).toContain("n'est pas limité au dossier du projet");
  });

  it("place la portée dans l'invite, avant les boutons", () => {
    asking();
    component.executionTarget = 'RUNNER';
    fixture.detectChanges();

    const ask = fixture.nativeElement.querySelector('.terminal-ask') as HTMLElement;
    // Dans le role="alertdialog" : lue par un lecteur d'écran à l'annonce de l'invite.
    expect(ask.getAttribute('role')).toBe('alertdialog');
    const scope = ask.querySelector('.terminal-ask-scope') as HTMLElement;
    const actions = ask.querySelector('.terminal-ask-actions') as HTMLElement;
    expect(scope).not.toBeNull();
    expect(scope.compareDocumentPosition(actions) & Node.DOCUMENT_POSITION_FOLLOWING)
      .toBeTruthy();
  });

  it("ne dit rien de la machine quand le projet s'exécute dans le bac à sable", () => {
    asking();
    component.executionTarget = 'SANDBOX';
    fixture.detectChanges();

    // Le bac à sable est jetable et ne touche pas la machine : y écrire la même phrase serait faux.
    expect(fixture.nativeElement.querySelector('.terminal-ask-scope')).toBeNull();
  });

  it("n'affiche aucune mention de portée sans invite en attente", () => {
    component.executionTarget = 'RUNNER';
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.terminal-ask-scope')).toBeNull();
  });

  it("garde la mention d'élévation après celle de portée", () => {
    asking();
    component.executionTarget = 'RUNNER';
    component.runnerElevated = true;
    fixture.detectChanges();

    const ask = fixture.nativeElement.querySelector('.terminal-ask') as HTMLElement;
    const scope = ask.querySelector('.terminal-ask-scope') as HTMLElement;
    const elevated = ask.querySelector('.terminal-ask-elevated') as HTMLElement;
    expect(elevated).not.toBeNull();
    // La portée d'abord (elle vaut toujours), les droits ensuite (ils varient).
    expect(scope.compareDocumentPosition(elevated) & Node.DOCUMENT_POSITION_FOLLOWING)
      .toBeTruthy();
  });

  it("dit l'état de l'option de validation et émet sa bascule", () => {
    component.askBeforeBash = true;
    fixture.detectChanges();

    const guard = fixture.nativeElement.querySelector('.terminal-guard') as HTMLButtonElement;
    expect(guard.textContent).toContain('Validation activée');

    let toggled = false;
    component.toggleAskBeforeBash.subscribe(() => (toggled = true));
    guard.click();

    expect(toggled).toBeTrue();
  });

  // ---- F-31 SF-31-05 : pull request dans le bandeau de publication ----

  /** Publication réussie : le seul état où l'ouverture d'une pull request a un sens. */
  function pushed(): void {
    component.pushResult = {
      branch: 'feat/atelier',
      pushed: true,
      compareUrl: 'https://github.com/octocat/hello/compare/x?expand=1',
      reply: 'Branche poussée.',
    };
  }

  it('propose de créer la pull request après une publication réussie et émet la demande', () => {
    pushed();
    fixture.detectChanges();

    const button = Array.from(
      fixture.nativeElement.querySelectorAll('.terminal-push button'),
    ).find((b) => (b as HTMLElement).textContent?.includes('Créer la pull request')) as
      | HTMLButtonElement
      | undefined;
    expect(button).toBeDefined();

    let asked = false;
    component.openPullRequest.subscribe(() => (asked = true));
    button!.click();

    expect(asked).toBeTrue();
  });

  it("affiche l'URL de la pull request une fois ouverte, à la place du bouton", () => {
    pushed();
    component.pullRequest = {
      branch: 'feat/atelier',
      created: true,
      url: 'https://github.com/octocat/hello/pull/7',
      number: 7,
      reply: 'ok',
    };
    fixture.detectChanges();

    const link = fixture.nativeElement.querySelector('.terminal-push a') as HTMLAnchorElement;
    expect(link.href).toContain('/pull/7');
    expect(text()).toContain('Pull request #7');
    expect(text()).not.toContain('Créer la pull request');
  });

  it("ne prétend rien quand aucune pull request n'a été ouverte, et garde le repli GitHub", () => {
    pushed();
    component.pullRequest = {
      branch: 'feat/atelier',
      created: false,
      url: null,
      number: null,
      reply: 'permission denied',
    };
    fixture.detectChanges();

    expect(text()).toContain("Aucune pull request n'a été ouverte");
    expect(text()).toContain('permission denied');
    expect(text()).toContain('Ouvrir sur GitHub');
  });

  it('rend le bouton inerte pendant que la demande est en vol', () => {
    pushed();
    component.openingPullRequest = true;
    fixture.detectChanges();

    const button = Array.from(
      fixture.nativeElement.querySelectorAll('.terminal-push button'),
    ).find((b) => (b as HTMLElement).textContent?.includes('Créer la pull request')) as
      | HTMLButtonElement
      | undefined;
    expect(button!.disabled).toBeTrue();
  });

  it("n'offre aucune pull request quand rien n'a été publié", () => {
    component.pushResult = {
      branch: 'feat/atelier',
      pushed: false,
      compareUrl: null,
      reply: 'rien à commiter',
    };
    fixture.detectChanges();

    expect(text()).not.toContain('Créer la pull request');
  });

  // ---- F-35 / SF-35-03 : sous-tâches visibles dans la vue terminal ----

  it("marque les commandes venant d'une sous-tâche, jamais celles du travail principal", () => {
    component.messages = [
      {
        id: 'a1',
        role: 'ASSISTANT',
        content: '',
        actions: [],
        terminal: [
          {
            tool: 'bash',
            command: 'npm test',
            toolUseId: 'tu_1',
            threadId: 'thr_main',
            output: '',
            hasOutput: false,
            error: false,
            expanded: false,
          },
          {
            tool: 'bash',
            command: 'grep -r TODO',
            toolUseId: 'tu_2',
            threadId: 'thr_sub',
            output: '',
            hasOutput: false,
            error: false,
            expanded: false,
          },
        ],
      },
    ];
    fixture.detectChanges();

    const badges = Array.from(
      fixture.nativeElement.querySelectorAll('.terminal-subtask'),
    ) as HTMLElement[];
    expect(badges.length).toBe(1);
    expect(badges[0].textContent).toContain('sous-tâche 1');
  });

  it("n'affiche aucun badge pour un run séquentiel (non-régression F-30)", () => {
    component.messages = [
      {
        id: 'a1',
        role: 'ASSISTANT',
        content: '',
        actions: [],
        terminal: [
          {
            tool: 'bash',
            command: 'npm test',
            toolUseId: 'tu_1',
            threadId: null,
            output: '12 passing',
            hasOutput: true,
            error: false,
            expanded: false,
          },
        ],
      },
    ];
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelectorAll('.terminal-subtask').length).toBe(0);
  });

  it('marque aussi les sous-tâches du tour en cours', () => {
    component.streaming = {
      tokens: null,
      status: 'running',
      blocks: [
        {
          tool: 'bash',
          command: 'npm test',
          toolUseId: 'tu_1',
          threadId: 'thr_main',
          output: '',
          hasOutput: false,
          error: false,
          expanded: false,
        },
        {
          tool: 'bash',
          command: 'grep -r TODO',
          toolUseId: 'tu_2',
          threadId: 'thr_sub',
          output: '',
          hasOutput: false,
          error: false,
          expanded: false,
        },
      ],
      text: '',
    };
    fixture.detectChanges();

    expect(text()).toContain('sous-tâche 1');
  });

  // ---- F-150 / SF-150-06 : sous-agents en action (explorations parallèles + `task`) ----

  it('regroupe plusieurs explorations parallèles en un bloc « N sous-agents » (transcription relue)', () => {
    component.messages = [
      {
        id: 'a1',
        role: 'ASSISTANT',
        content: '',
        actions: [],
        terminal: [
          {
            tool: 'explore',
            command: 'où est AppConfig ?',
            toolUseId: 'tu_1',
            threadId: null,
            output: '',
            hasOutput: false,
            error: false,
            expanded: false,
          },
          {
            tool: 'explore',
            command: 'qui appelle login ?',
            toolUseId: 'tu_2',
            threadId: null,
            output: '',
            hasOutput: false,
            error: false,
            expanded: false,
          },
        ],
      },
    ];
    fixture.detectChanges();

    const groups = fixture.nativeElement.querySelectorAll('.terminal-subagents');
    expect(groups.length).toBe(1);
    const groupText = (groups[0] as HTMLElement).textContent ?? '';
    expect(groupText).toContain('2 sous-agents (exploration)');
    expect(groupText).toContain('où est AppConfig ?');
    expect(groupText).toContain('qui appelle login ?');
    // Transcription relue : le tour est fini, donc « terminé ».
    expect(groupText).toContain('terminé');
  });

  it('montre les explorations parallèles « en cours » pendant le tour vivant', () => {
    component.streaming = {
      tokens: null,
      status: 'running',
      blocks: [
        {
          tool: 'explore',
          command: 'exploration « où est AppConfig ? »',
          toolUseId: 'tu_1',
          threadId: null,
          output: '',
          hasOutput: false,
          error: false,
          expanded: false,
        },
        {
          tool: 'explore',
          command: 'exploration « qui appelle login ? »',
          toolUseId: 'tu_2',
          threadId: null,
          output: '',
          hasOutput: false,
          error: false,
          expanded: false,
        },
      ],
      text: '',
    };
    fixture.detectChanges();

    const group = fixture.nativeElement.querySelector('.terminal-subagents') as HTMLElement;
    expect(group).not.toBeNull();
    const groupText = group.textContent ?? '';
    expect(groupText).toContain('2 sous-agents (exploration)');
    // L'habillage « exploration « … » » est retiré : on ne garde que la question.
    expect(groupText).toContain('où est AppConfig ?');
    expect(groupText).not.toContain('exploration «');
    expect(groupText).toContain('en cours');
  });

  it("ne regroupe pas une exploration isolée : le rendu ligne est préservé", () => {
    component.messages = [
      {
        id: 'a1',
        role: 'ASSISTANT',
        content: '',
        actions: [],
        terminal: [
          {
            tool: 'explore',
            command: 'où est AppConfig ?',
            toolUseId: 'tu_1',
            threadId: null,
            output: '',
            hasOutput: false,
            error: false,
            expanded: false,
          },
        ],
      },
    ];
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelectorAll('.terminal-subagents').length).toBe(0);
    expect(text()).toContain('où est AppConfig ?');
  });

  it('donne au sous-agent `task` un rendu dédié : badge + synthèse (branche/diff)', () => {
    component.messages = [
      {
        id: 'a1',
        role: 'ASSISTANT',
        content: '',
        actions: [],
        terminal: [
          {
            tool: 'task',
            command: 'range les imports de main.ts',
            toolUseId: 'tu_1',
            threadId: null,
            output:
              'Sous-tâche accomplie : imports rangés.\n'
              + 'Branche : atelier/task/wt1\n a.txt | 1 +\n'
              + 'Reprends-la explicitement (merge/cherry-pick).',
            hasOutput: true,
            error: false,
            expanded: false,
          },
        ],
      },
    ];
    fixture.detectChanges();

    const badge = fixture.nativeElement.querySelector('.terminal-subagent-badge') as HTMLElement;
    expect(badge).not.toBeNull();
    expect(badge.textContent).toContain('sous-agent · task');
    const block = fixture.nativeElement.querySelector('.terminal-block--subagent') as HTMLElement;
    expect(block).not.toBeNull();
    const blockText = block.textContent ?? '';
    expect(blockText).toContain('range les imports de main.ts');
    expect(blockText).toContain('atelier/task/wt1');
    expect(blockText).toContain('a.txt | 1 +');
  });

  // ---- F-37 SF-37-02 : modifications du tour, repliées par fichier ----

  /** Tour assistant portant les modifications données. */
  function turnWithDiffs(diffs: AtelierFileDiffView[]): AtelierThreadItem[] {
    return [
      { id: 'u1', role: 'USER', content: 'corrige le bug', actions: [] },
      { id: 'a1', role: 'ASSISTANT', content: 'C\'est fait.', actions: [], diffs },
    ];
  }

  const diffView = (over: Partial<AtelierFileDiffView> = {}): AtelierFileDiffView => ({
    path: 'src/app.ts',
    added: false,
    diff: '@@ -1,2 +1,2 @@\n un\n-deux\n+DEUX',
    addedLines: 1,
    removedLines: 1,
    omittedLines: 0,
    unreadable: false,
    expanded: false,
    ...over,
  });

  it('liste une ligne par fichier modifié, repliée : le diff ne noie pas le fil (F-37)', () => {
    component.messages = turnWithDiffs([
      diffView(),
      diffView({ path: 'src/nouveau.ts', added: true, addedLines: 4, removedLines: 0 }),
    ]);
    fixture.detectChanges();

    const heads = fixture.nativeElement.querySelectorAll('.terminal-diff-head');
    expect(heads.length).toBe(2);
    expect(text()).toContain('Modifications');
    expect(text()).toContain('src/app.ts');
    expect(text()).toContain('+1 −1');
    // Un fichier créé se dit : sans cela, sa création n'apparaîtrait nulle part.
    expect(text()).toContain('nouveau');
    // Replié : aucune ligne de diff rendue tant qu'on n'a rien déplié.
    expect(fixture.nativeElement.querySelectorAll('.terminal-diff-line').length).toBe(0);
  });

  it('déplie le diff d\'un seul fichier, les autres restent repliés (F-37)', () => {
    const first = diffView();
    const second = diffView({ path: 'src/autre.ts' });
    component.messages = turnWithDiffs([first, second]);
    fixture.detectChanges();

    fixture.nativeElement.querySelectorAll('.terminal-diff-head')[0].click();
    fixture.detectChanges();

    expect(first.expanded).toBeTrue();
    expect(second.expanded).toBeFalse();
    const lines = fixture.nativeElement.querySelectorAll('.terminal-diff-line');
    expect(lines.length).toBe(4);
    expect(lines[2].classList).toContain('is-remove');
    expect(lines[3].classList).toContain('is-add');
    expect(lines[0].classList).toContain('is-hunk');
  });

  it('replie de nouveau au second clic (F-37)', () => {
    const only = diffView();
    component.messages = turnWithDiffs([only]);
    fixture.detectChanges();

    const head = fixture.nativeElement.querySelector('.terminal-diff-head');
    head.click();
    fixture.detectChanges();
    head.click();
    fixture.detectChanges();

    expect(only.expanded).toBeFalse();
    expect(fixture.nativeElement.querySelectorAll('.terminal-diff-line').length).toBe(0);
  });

  it('dit le volume omis quand le backend a borné le diff (F-37)', () => {
    component.messages = turnWithDiffs([diffView({ expanded: true, omittedLines: 120 })]);
    fixture.detectChanges();

    expect(text()).toContain('120 lignes omises');
  });

  it('dit « fichier binaire ou illisible » plutôt que d\'afficher un diff vide (F-37)', () => {
    component.messages = turnWithDiffs([
      diffView({ expanded: true, unreadable: true, diff: '', addedLines: 0, removedLines: 0 }),
    ]);
    fixture.detectChanges();

    expect(text()).toContain('fichier binaire ou illisible');
    expect(fixture.nativeElement.querySelectorAll('.terminal-diff-line').length).toBe(0);
  });

  it('n\'affiche aucune section quand le tour n\'a rien modifié (F-37)', () => {
    component.messages = [
      { id: 'u1', role: 'USER', content: 'bonjour', actions: [] },
      { id: 'a1', role: 'ASSISTANT', content: 'Bonjour.', actions: [] },
    ];
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.terminal-diffs')).toBeNull();
    expect(text()).not.toContain('Modifications');
  });
  /**
   * SF-30-12 — le modèle répond en Markdown ; le terminal l'interpolait brut, si bien que les ** et
   * les ## s'affichaient tels quels. Le rendu passe par le pipe partagé (marked + DOMPurify).
   */
  describe('rendu Markdown du commentaire de l\'agent (SF-30-12)', () => {
    function agentTurn(content: string): AtelierThreadItem[] {
      return [
        { id: 'u1', role: 'USER', content: 'décris le projet', actions: [] },
        { id: 'a1', role: 'ASSISTANT', content, actions: [] },
      ];
    }

    function agentBlock(): HTMLElement {
      const el = (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>('.terminal-agent');
      expect(el).withContext('bloc du commentaire de l\'agent introuvable').not.toBeNull();
      return el as HTMLElement;
    }

    it('met en forme le gras, le code et les titres au lieu d\'afficher les marqueurs', () => {
      component.messages = agentTurn('## Vue d\'ensemble\n\nC\'est **important** et `scrm` est un mot.');
      fixture.detectChanges();

      const block = agentBlock();
      expect(block.querySelector('h2')?.textContent).toContain('Vue d\'ensemble');
      expect(block.querySelector('strong')?.textContent).toBe('important');
      expect(block.querySelector('code')?.textContent).toBe('scrm');
      // Les marqueurs eux-mêmes ont disparu du texte rendu.
      expect(block.textContent).not.toContain('**');
      expect(block.textContent).not.toContain('##');
    });

    it('rend les listes et les blocs de code', () => {
      component.messages = agentTurn('- un\n- deux\n\n```\nnpm test\n```');
      fixture.detectChanges();

      const block = agentBlock();
      expect(block.querySelectorAll('li').length).toBe(2);
      expect(block.querySelector('pre code')?.textContent).toContain('npm test');
    });

    it('rend aussi le texte du tour en cours, au fil de l\'eau', () => {
      component.streaming = {
        status: 'running',
        blocks: [],
        text: 'Je lance **le build**.',
        tokens: null,
      };
      fixture.detectChanges();

      expect(agentBlock().querySelector('strong')?.textContent).toBe('le build');
    });

    it('neutralise le HTML dangereux : le contenu vient d\'un LLM', () => {
      component.messages = agentTurn('Voici <script>alert(1)</script> et <img src=x onerror="alert(2)">');
      fixture.detectChanges();

      const block = agentBlock();
      expect(block.querySelector('script')).toBeNull();
      expect(block.querySelector('img')?.hasAttribute('onerror')).toBeFalse();
    });

    it('ouvre les liens dans un nouvel onglet, sans fuite d\'opener', () => {
      component.messages = agentTurn('voir [le dépôt](https://github.com/ftounga/scrm)');
      fixture.detectChanges();

      const link = agentBlock().querySelector('a');
      expect(link?.getAttribute('target')).toBe('_blank');
      expect(link?.getAttribute('rel')).toBe('noopener noreferrer');
    });

    it('n\'affiche aucun bloc quand le commentaire est vide', () => {
      component.messages = agentTurn('');
      fixture.detectChanges();

      expect((fixture.nativeElement as HTMLElement).querySelector('.terminal-agent')?.textContent ?? '')
        .toBe('');
    });
  });
  /**
   * SF-30-13 — la ligne vivante. Le spinner de la barre du haut est hors du champ de vision pendant
   * qu'on lit défiler les commandes : entre deux étapes longues, rien ne bougeait là où l'œil est.
   */
  describe('ligne vivante pendant un tour (SF-30-13)', () => {
    function live(over: Partial<AtelierTerminalComponent['streaming'] & object> = {}) {
      component.streaming = {
        status: 'running',
        blocks: [],
        text: '',
        tokens: null,
        ...over,
      } as AtelierTerminalComponent['streaming'];
      fixture.detectChanges();
    }

    function lineText(): string {
      return (fixture.nativeElement as HTMLElement)
        .querySelector('.terminal-live')?.textContent?.replace(/\s+/g, ' ')
        .trim() ?? '';
    }

    function block(over: Record<string, unknown>) {
      return {
        tool: 'bash',
        command: '',
        toolUseId: 't1',
        threadId: null,
        output: '',
        hasOutput: false,
        error: false,
        expanded: false,
        ...over,
      } as unknown as AtelierTerminalBlock;
    }

    it('est absente tant qu\'aucun tour n\'est en cours', () => {
      component.messages = [{ id: 'a1', role: 'ASSISTANT', content: 'fini', actions: [] }];
      fixture.detectChanges();

      expect((fixture.nativeElement as HTMLElement).querySelector('.terminal-live')).toBeNull();
    });

    it('annonce le démarrage avant la première action', () => {
      live();

      expect(lineText()).toContain('démarrage…');
    });

    it('dit que la demande est prise en main avant la première étape (F-84 / SF-84-04)', () => {
      live({ accepted: true } as never);

      expect(lineText()).toContain('demande reçue — Claude réfléchit…');
      expect(lineText()).not.toContain('démarrage…');
    });

    it('montre la commande en cours et compte les étapes', () => {
      live({
        blocks: [
          block({ command: 'npm install', hasOutput: true, output: 'ok' }),
          block({ command: 'npm test', toolUseId: 't2' }),
        ],
      });

      const line = lineText();
      // La dernière action SANS sortie est celle qui tourne.
      expect(line).toContain('npm test');
      expect(line).not.toContain('npm install');
      expect(line).toContain('2 étapes');
    });

    it('accorde le singulier sur une seule étape', () => {
      live({ blocks: [block({ command: 'npm test' })] });

      expect(lineText()).toContain('1 étape');
    });

    it('affiche les tokens dès qu\'un relevé est arrivé', () => {
      live({ blocks: [block({ command: 'npm test' })], tokens: 12345 });

      // Séparateur de milliers français : le chiffre se lit d'un coup d'œil.
      expect(lineText()).toContain('12 345 tokens');
    });

    it('omet les tokens tant qu\'aucun relevé n\'est arrivé', () => {
      live({ blocks: [block({ command: 'npm test' })] });

      // Un « 0 token » se lirait comme une mesure, alors que c'est une absence de mesure.
      expect(lineText()).not.toContain('tokens');
      expect((fixture.nativeElement as HTMLElement).querySelector('.terminal-live-tokens')).toBeNull();
    });

    it('porte le chrono et un rôle accessible', () => {
      component.elapsedLabel = '1:07';
      live();

      const line = (fixture.nativeElement as HTMLElement).querySelector('.terminal-live');
      expect(line?.getAttribute('role')).toBe('status');
      expect(line?.getAttribute('aria-live')).toBe('polite');
      expect(lineText()).toContain('1:07');
    });

    it('n\'anime le spinner que pendant un tour', fakeAsync(() => {
      live();
      const first = component.spinnerFrame;

      component.streamingActive = true;
      tick(400);
      const spinning = component.spinnerFrame;
      expect(spinning).not.toBe(first);

      // Tour terminé : l'animation s'arrête et l'image revient à son état de repos.
      component.streamingActive = false;
      const atRest = component.spinnerFrame;
      tick(400);
      // Une animation qui tourne dans le vide consomme du rendu et ment sur l'état du système.
      expect(component.spinnerFrame).toBe(atRest);
      expect(component.spinnerFrame).toBe(first);

      discardPeriodicTasks();
    }));
  });

  // ---- F-39 / SF-39-08 : moteur affiché, réglages runner portés dans l'écran unique ----

  describe('moteur et cible d\'exécution (F-39 SF-39-08)', () => {

    it('dit « bac à sable hébergé » quand le tour part chez le fournisseur', () => {
      component.engine = 'HOSTED_SANDBOX';
      fixture.detectChanges();

      expect(component.engineLabel()).toBe('bac à sable hébergé');
      expect(component.engineIcon()).toBe('cloud');
      expect(text()).toContain('bac à sable hébergé');
      // Les mots « Assistant » et « Terminal » désignaient un moteur : ils ont disparu (D1).
      expect(text()).not.toContain('Assistant');
    });

    it('dit « ma machine » et l\'état du runner quand le tour part sur la machine', () => {
      component.engine = 'LOCAL_MACHINE';

      component.runnerStatus = { connected: true, lastSeenAt: null };
      expect(component.engineLabel()).toBe('ma machine — en ligne');

      component.runnerStatus = { connected: false, lastSeenAt: null };
      expect(component.engineLabel()).toBe('ma machine — jamais connecté');

      // « État inconnu » se dit, il ne se devine pas.
      component.runnerStatus = null;
      expect(component.engineLabel()).toBe('ma machine — état inconnu');
      expect(component.engineIcon()).toBe('dns');
    });

    it('date l’état de la machine au lieu de l’affirmer (F-97 / SF-97-02)', () => {
      component.engine = 'LOCAL_MACHINE';
      const presence = TestBed.inject(HostPresenceService);
      const at = presence.now();

      component.runnerStatus = { connected: true, lastSeenAt: new Date(at - 12_000).toISOString() };
      expect(component.engineLabel()).toBe('ma machine — en ligne · vu il y a 12 s');

      // L'horloge avance : le libellé suit, sans aucun appel.
      presence.now.set(at + 60_000);
      expect(component.engineLabel()).toBe('ma machine — en ligne · vu il y a 1 min');

      component.runnerStatus = { connected: false, lastSeenAt: new Date(at - 18 * 60_000).toISOString() };
      presence.now.set(at);
      expect(component.engineLabel()).toBe('ma machine — hors ligne · vu il y a 18 min');
    });

    it('ne propose pas « Réinitialiser » sur la machine de l\'utilisateur (D-L4-6)', () => {
      component.engine = 'LOCAL_MACHINE';
      fixture.detectChanges();
      // Le geste recrée un environnement hébergé : ici il n'y a rien à recréer.
      expect(text()).not.toContain('Réinitialiser');

      component.engine = 'HOSTED_SANDBOX';
      fixture.detectChanges();
      expect(text()).toContain('Réinitialiser');
    });

    it('porte le réglage de cible d\'exécution dans l\'écran unique (D-L4-4)', () => {
      fixture.detectChanges();

      expect(fixture.nativeElement.querySelector('.terminal-target-toggle')).not.toBeNull();
      expect(text()).toContain("Où s'exécutent les outils");
    });

    it('ne montre les gestes runner qu\'en cible « ma machine »', () => {
      component.executionTarget = 'SANDBOX';
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('.terminal-host-state')).toBeNull();
      expect(fixture.nativeElement.querySelector('.terminal-runner-kill')).toBeNull();

      component.executionTarget = 'RUNNER';
      fixture.detectChanges();

      // Journal d'audit et coupe-circuit restent atteignables : sans quoi l'écran unique ferait
      // régresser les acquis F-38 (§4 du cadrage). L'appairage, lui, a quitté le terminal d'un
      // projet (F-82 / SF-82-05, D7) : l'état du poste a pris sa place, et il dit quoi faire.
      expect(fixture.nativeElement.querySelector('.terminal-runner-pair')).toBeNull();
      expect(fixture.nativeElement.querySelector('.terminal-host-state')).not.toBeNull();
      expect(fixture.nativeElement.querySelector('.terminal-runner-audit')).not.toBeNull();
      expect(fixture.nativeElement.querySelector('.terminal-runner-kill')).not.toBeNull();
      expect(fixture.nativeElement.querySelector('.terminal-runner-refresh')).not.toBeNull();
    });

    it('émet la bascule de cible plutôt que de l\'appliquer lui-même', () => {
      const emitted: string[] = [];
      component.executionTargetChange.subscribe((t) => emitted.push(t));
      fixture.detectChanges();

      component.executionTargetChange.emit('RUNNER');

      // Composant de présentation : la cible qui fait foi est celle que le backend confirme.
      expect(emitted).toEqual(['RUNNER']);
      expect(component.executionTarget).toBe('SANDBOX');
    });
  });

  // ---- F-39 / SF-39-09 : le runner proposé au moment où le bac à sable devient la limite ----

  describe('proposition du runner (F-39 SF-39-09, D6)', () => {

    it('dit ce qu\'on gagne sur un projet Git, pas ce qu\'il faut installer (D-L4-9)', () => {
      component.runnerHint = 'GIT';
      fixture.detectChanges();

      const hint: HTMLElement = fixture.nativeElement.querySelector('.terminal-hint-runner');
      expect(hint).not.toBeNull();
      expect(hint.textContent).toContain('clone local');
      // « Installez le runner » décrirait une corvée : la bande décrit un bénéfice.
      expect(hint.textContent).not.toContain('Installez');
    });

    it('dit ce que le bac à sable ne montre pas quand le projet le dépasse', () => {
      component.runnerHint = 'FILE_LIMIT';
      fixture.detectChanges();

      const hint: HTMLElement = fixture.nativeElement.querySelector('.terminal-hint-runner');
      expect(hint.textContent).toContain("qu'une partie des fichiers");
    });

    it('ne propose rien sans motif : le motif est le message', () => {
      component.runnerHint = null;
      fixture.detectChanges();

      expect(fixture.nativeElement.querySelector('.terminal-hint-runner')).toBeNull();
      expect(component.runnerHintText()).toBeNull();
    });

    it('reste muet sur un motif inconnu d\'une version future', () => {
      // Un libellé manquant ne doit casser ni l'écran, ni produire une bande vide.
      component.runnerHint = 'CE_QUI_VIENDRA' as never;
      fixture.detectChanges();

      expect(component.runnerHintText()).toBeNull();
      expect(fixture.nativeElement.querySelector('.terminal-hint-runner')).toBeNull();
    });

    it('mène à la Forge, où l\'on connecte une MACHINE (F-82 / SF-82-05)', () => {
      // La proposition n'ouvre plus la mise en service depuis le terminal d'un projet : on
      // connecte un poste, une fois, et ses projets viennent ensuite de sa carte.
      component.runnerHint = 'GIT';
      fixture.detectChanges();

      const cta: HTMLAnchorElement =
        fixture.nativeElement.querySelector('.terminal-hint-runner-pair');
      expect(cta.tagName).toBe('A');
      expect(cta.getAttribute('href')).toBe('/forge');
      expect(cta.textContent).toContain('Connecter un poste');
    });

    it('« Plus tard » remonte au parent, qui décide de la suite', () => {
      const emitted: number[] = [];
      component.dismissRunnerHint.subscribe(() => emitted.push(1));
      component.runnerHint = 'GIT';
      fixture.detectChanges();

      const later: HTMLButtonElement = Array.from(
        fixture.nativeElement.querySelectorAll('.terminal-hint-runner button'),
      ).find((b) => (b as HTMLElement).textContent!.includes('Plus tard')) as HTMLButtonElement;
      later.click();

      expect(emitted.length).toBe(1);
    });
  });
  // ---------------------------- F-47 / SF-47-01 : ramener l'invite dans le champ de vision

  describe("rappel d'une autorisation en attente (F-47 / SF-47-01)", () => {
    it("fait défiler l'invite quand une décision est attendue", () => {
      component.pendingConfirmation = {
        toolUseId: 'tu_1',
        tool: 'bash',
        detail: 'npm test',
        source: 'LOCAL_MACHINE',
        answering: false,
        denying: false,
        reason: '',
        deadline: null,
        timeoutMs: null,
      };
      fixture.detectChanges();
      const ask: HTMLElement = fixture.nativeElement.querySelector('.terminal-ask');
      const scrollSpy = spyOn(ask, 'scrollIntoView');

      component.revealPendingAsk();

      expect(scrollSpy).toHaveBeenCalled();
    });

    it('affiche le temps restant quand la gateway l\'a annoncé (F-47 / SF-47-02)', () => {
      component.pendingConfirmation = {
        toolUseId: 'tu_1',
        tool: 'bash',
        detail: 'npm test',
        source: 'LOCAL_MACHINE',
        answering: false,
        denying: false,
        reason: '',
        deadline: null,
        timeoutMs: null,
      };
      component.confirmationCountdown = 'Il reste 1 min 47 s pour répondre';
      fixture.detectChanges();

      expect(text()).toContain('Il reste 1 min 47 s pour répondre');
    });

    it("n'affiche aucun temps restant quand aucun délai n'est connu", () => {
      component.pendingConfirmation = {
        toolUseId: 'tu_1',
        tool: 'bash',
        detail: 'npm test',
        source: 'HOSTED_SANDBOX',
        answering: false,
        denying: false,
        reason: '',
        deadline: null,
        timeoutMs: null,
      };
      component.confirmationCountdown = null;
      fixture.detectChanges();

      // Le bac à sable ne porte pas de délai : rien n'est affiché plutôt qu'un chiffre inventé.
      expect(fixture.nativeElement.querySelector('.terminal-ask-countdown')).toBeNull();
    });

    it("ne lève pas quand aucune invite n'est posée", () => {
      fixture.detectChanges();

      // Le rappel et l'invite peuvent disparaître entre le clic et son traitement.
      expect(() => component.revealPendingAsk()).not.toThrow();
    });
  });

  // ------------------------------------------------ signe de vie et plafond (F-70 / SF-70-02)

  describe('terminaux vivants', () => {
    it('affiche une pastille ET le mot « connecté » quand le terminal vit', () => {
      component.live = true;
      fixture.detectChanges();

      const badge = fixture.nativeElement.querySelector('app-live-badge');
      expect(badge).not.toBeNull();
      expect(badge.textContent.trim()).toBe('connecté');
    });

    it("n'affiche rien quand le terminal ne tient aucune place", () => {
      component.live = false;
      fixture.detectChanges();

      expect(fixture.nativeElement.querySelector('app-live-badge')).toBeNull();
    });

    it('refuse le cinquième AVEC la phrase du PO et ce que cela engage', () => {
      component.liveLimitReached = true;
      fixture.detectChanges();

      expect(text()).toContain(
        'Quatre terminaux actifs au maximum, fermez-en un pour en ouvrir un autre.',
      );
      expect(text()).toContain('quatre consommations simultanées');
      expect(text()).toContain('garde-fou de dépense');
    });

    it("ferme l'envoi sous le refus — un plafond qui n'arrête rien n'est pas un plafond", fakeAsync(() => {
      component.liveLimitReached = true;
      component.draft = 'lance les tests';
      fixture.detectChanges();
      // `ngModel` applique l'état désactivé dans une micro-tâche : sans l'attendre, on lirait
      // l'état d'avant et le test passerait pour de mauvaises raisons.
      tick();
      fixture.detectChanges();

      const field = fixture.nativeElement.querySelector('.terminal-field') as HTMLInputElement;
      const submit = fixture.nativeElement.querySelector(
        '.terminal-input button[type="submit"]',
      ) as HTMLButtonElement;
      expect(field.disabled).toBe(true);
      expect(submit.disabled).toBe(true);

      const sent = jasmine.createSpy('send');
      component.send.subscribe(sent);
      component.submit();
      expect(sent).not.toHaveBeenCalled();
    }));

    it("nomme les terminaux à fermer : sans cela, « fermez-en un » ne dit pas lequel", () => {
      component.liveLimitReached = true;
      component.liveTerminals = [
        {
          workspaceId: 'w1',
          workspaceName: 'web',
          hostId: 'h1',
          hostName: 'CAGIP',
          openedAt: '2026-09-12T09:00:00Z',
        },
      ];
      fixture.detectChanges();

      expect(text()).toContain('web — chez CAGIP');
    });

    it("ne bloque rien tant que le plafond n'a pas refusé", () => {
      component.liveLimitReached = false;
      component.draft = 'lance les tests';
      fixture.detectChanges();

      const sent = jasmine.createSpy('send');
      component.send.subscribe(sent);
      component.submit();
      expect(sent).toHaveBeenCalled();
      expect(fixture.nativeElement.querySelector('.terminal-live-limit')).toBeNull();
    });
  });

  // ------------------------------------------- état du poste (F-82 / SF-82-05, décision D7)

  describe('état du poste, à la place du bouton « Connecter une machine »', () => {
    beforeEach(() => {
      component.executionTarget = 'RUNNER';
      component.hostName = 'EDENRED';
      component.hostId = 'h1';
    });

    it("ne porte plus aucun geste d'ouverture de la mise en service", () => {
      fixture.detectChanges();

      expect(fixture.nativeElement.querySelector('.terminal-runner-pair')).toBeNull();
      expect(text()).not.toContain('Connecter une machine');
    });

    it('dit QUI, DANS QUEL ÉTAT, et mène à la carte du poste', () => {
      component.runnerStatus = { connected: true, paired: true, lastSeenAt: null };
      fixture.detectChanges();

      expect(text()).toContain('Ce projet vit sur EDENRED');
      expect(text()).toContain('poste connecté');
      const link: HTMLAnchorElement =
        fixture.nativeElement.querySelector('.terminal-host-state-link');
      expect(link.getAttribute('href')).toBe('/forge/h1');
      // Un poste connecté n'a rien à reprendre : aucune commande ne s'affiche.
      expect(fixture.nativeElement.querySelector('.terminal-host-state-command')).toBeNull();
    });

    it('un poste appairé mais ÉTEINT propose la reprise, sans code', () => {
      // Le cas courant — une machine qu'on rallume, un Ctrl-C de la veille (SF-82-04).
      component.runnerStatus = {
        connected: false, paired: true, lastSeenAt: null, rootName: 'dev',
      };
      fixture.detectChanges();

      expect(text()).toContain('poste non connecté');
      expect(text()).toContain("aucun code n'est nécessaire");
      expect(text()).toContain('java -jar claude-runner.jar');
      // La racine déclarée est NOMMÉE : elle dit d'où relancer.
      expect(text()).toContain('dev');
    });

    it("un poste sans jeton utilisable n'affiche AUCUNE commande de reprise", () => {
      // Jamais appairé, ou coupé par le coupe-circuit : seule sa carte peut le remettre en
      // service, et une commande de relance y échouerait.
      component.runnerStatus = { connected: false, paired: false, lastSeenAt: null };
      fixture.detectChanges();

      expect(text()).toContain('poste non connecté');
      expect(fixture.nativeElement.querySelector('.terminal-host-state-command')).toBeNull();
      expect(fixture.nativeElement.querySelector('.terminal-host-state-link')).not.toBeNull();
    });

    it("une gateway qui ne connaît pas `paired` ne propose pas de reprise", () => {
      // Champ additif (SF-82-04) : son absence se lit comme `false`, donc le parcours complet.
      component.runnerStatus = { connected: false, lastSeenAt: null };
      fixture.detectChanges();

      expect(component.resumeAvailable()).toBeFalse();
      expect(fixture.nativeElement.querySelector('.terminal-host-state-command')).toBeNull();
    });

    it('un état jamais relevé se dit inconnu, il ne se devine pas', () => {
      component.runnerStatus = null;
      fixture.detectChanges();

      expect(text()).toContain('état inconnu');
    });

    it("un projet SANS poste n'a ni reprise, ni lien vers une carte qui n'existe pas", () => {
      // Le poste virtuel « Hébergé » (F-71) n'est pas une machine : il n'a ni runner à relancer,
      // ni carte de poste à montrer. L'état le DIT.
      component.hostName = null;
      component.hostId = null;
      component.runnerStatus = null;
      fixture.detectChanges();

      expect(text()).toContain("n'est rattaché à aucun poste");
      expect(fixture.nativeElement.querySelector('.terminal-host-state-command')).toBeNull();
      const link: HTMLAnchorElement =
        fixture.nativeElement.querySelector('.terminal-host-state-link');
      expect(link.getAttribute('href')).toBe('/forge');
      expect(link.textContent).toContain('Ouvrir la Forge');
    });

    it("n'apparaît pas quand les outils tournent dans le bac à sable", () => {
      component.executionTarget = 'SANDBOX';
      fixture.detectChanges();

      expect(fixture.nativeElement.querySelector('.terminal-host-state')).toBeNull();
    });

    it('garde le coupe-circuit dans l\'en-tête — le bouton qu\'on cherche quand ça se passe mal', () => {
      // SF-38-08, confirmé par D7 : quand ça se passe mal, l'utilisateur est DANS le terminal en
      // train de le regarder. L'obliger à naviguer ajouterait une étape au pire moment.
      const emitted: number[] = [];
      component.killRunner.subscribe(() => emitted.push(1));
      fixture.detectChanges();

      fixture.nativeElement.querySelector('.terminal-runner-kill').click();

      expect(emitted.length).toBe(1);
    });
  });

  // ------------------------------------------ mode « Réponse/Plan » vs « Agir » (F-120 / SF-120-02)

  describe('mode du tour', () => {
    it('affiche le sélecteur de mode dans le composer, défaut « Agir »', () => {
      fixture.detectChanges();
      const group = fixture.nativeElement.querySelector('.terminal-mode-toggle');
      expect(group).not.toBeNull();
      const toggles = fixture.nativeElement.querySelectorAll('.terminal-mode-toggle mat-button-toggle');
      expect(toggles.length).toBe(2);
      // Défaut ACT : le bouton « Passer à l'exécution » n'apparaît qu'en Réponse/Plan.
      expect(component.mode).toBe('ACT');
      expect(fixture.nativeElement.querySelector('.terminal-mode-exec')).toBeNull();
    });

    it('n\'affiche PAS le sélecteur en lecture seule (mosaïque)', () => {
      component.readOnly = true;
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('.terminal-mode-toggle')).toBeNull();
    });

    it('émet modeChange quand l\'utilisateur choisit un mode', () => {
      const seen: string[] = [];
      component.modeChange.subscribe((m) => seen.push(m));
      fixture.detectChanges();
      // Émulation du (change) du groupe de toggles.
      component.modeChange.emit('ANSWER_PLAN');
      expect(seen).toEqual(['ANSWER_PLAN']);
    });

    it('n\'affiche « Passer à l\'exécution » qu\'en Réponse/Plan et son clic émet switchToAct', () => {
      const seen: number[] = [];
      component.switchToAct.subscribe(() => seen.push(1));
      component.mode = 'ANSWER_PLAN';
      fixture.detectChanges();

      const exec = fixture.nativeElement.querySelector('.terminal-mode-exec') as HTMLButtonElement;
      expect(exec).not.toBeNull();
      exec.click();
      expect(seen.length).toBe(1);
    });

    it('affiche « Approuver & exécuter » quand un plan attend l\'approbation, même en Agir (SF-121-10)', () => {
      const seen: number[] = [];
      component.switchToAct.subscribe(() => seen.push(1));
      component.mode = 'ACT';
      component.planAwaitingApproval = true;
      fixture.detectChanges();

      const exec = fixture.nativeElement.querySelector('.terminal-mode-exec') as HTMLButtonElement;
      expect(exec).not.toBeNull();
      expect(exec.textContent).toContain('Approuver & exécuter');
      exec.click();
      expect(seen.length).toBe(1);
    });

    it('affiche le plan reporté au repos (aucun tour en cours) — SF-121-10', () => {
      component.mode = 'ACT';
      component.streaming = null;
      component.carriedPlan = [
        { title: 'Poursuivre la migration', status: 'active' },
        { title: 'Lancer les tests', status: 'pending' },
      ];
      fixture.detectChanges();

      const carried = fixture.nativeElement.querySelector('.terminal-plan--carried');
      expect(carried).not.toBeNull();
      expect(carried.textContent).toContain('Poursuivre la migration');
      expect(carried.textContent).toContain('Lancer les tests');
    });
  });

  // ------------------------------------------------ dépôt de fichiers (F-115 / SF-115-02)

  describe('dépôt de fichiers', () => {
    function fileTransfer(...files: File[]): DataTransfer {
      const transfer = new DataTransfer();
      for (const file of files) {
        transfer.items.add(file);
      }
      return transfer;
    }

    function section(): HTMLElement {
      return fixture.nativeElement.querySelector('.terminal-view') as HTMLElement;
    }

    it('affiche le voile « Déposer ici » au survol d\'un fichier et le retire au drop', () => {
      fixture.detectChanges();
      const transfer = fileTransfer(new File(['x'], 'a.txt'));

      section().dispatchEvent(new DragEvent('dragover', { dataTransfer: transfer, bubbles: true }));
      fixture.detectChanges();
      expect(component.dragging()).toBeTrue();
      expect(fixture.nativeElement.querySelector('.terminal-drop-veil')).not.toBeNull();
      expect(text()).toContain('Déposer ici');

      section().dispatchEvent(new DragEvent('drop', { dataTransfer: transfer, bubbles: true }));
      fixture.detectChanges();
      expect(component.dragging()).toBeFalse();
      expect(fixture.nativeElement.querySelector('.terminal-drop-veil')).toBeNull();
    });

    it('émet les fichiers lâchés (glisser-déposer)', () => {
      fixture.detectChanges();
      const seen: File[][] = [];
      component.filesSelected.subscribe((files) => seen.push(files));
      const file = new File(['contenu'], 'capture.png', { type: 'image/png' });

      section().dispatchEvent(new DragEvent('drop', { dataTransfer: fileTransfer(file), bubbles: true }));

      expect(seen.length).toBe(1);
      expect(seen[0][0].name).toBe('capture.png');
    });

    it('émet les fichiers collés depuis le presse-papiers, et ignore un collage de texte', () => {
      fixture.detectChanges();
      const seen: File[][] = [];
      component.filesSelected.subscribe((files) => seen.push(files));

      const withFile = new ClipboardEvent('paste', {
        clipboardData: fileTransfer(new File(['img'], 'collage.png', { type: 'image/png' })),
      });
      component.onPaste(withFile);
      expect(seen.length).toBe(1);

      const textOnly = new ClipboardEvent('paste', { clipboardData: new DataTransfer() });
      component.onPaste(textOnly);
      expect(seen.length).toBe(1); // inchangé
    });

    it('montre le trombone quand le composer existe, et pas en lecture seule', () => {
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('.terminal-attach')).not.toBeNull();

      component.readOnly = true;
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('.terminal-attach')).toBeNull();
    });

    // F-299 / SF-299-03 — dans un terminal de sujet, le ▾ ne garde que les 4 portées de la conversation ouverte.
    it('masque « Toutes mes conversations non lues » hors du terminal du poste', () => {
      component.teamsUiaShown = true;
      fixture.detectChanges();
      (fixture.nativeElement.querySelector('.terminal-teams-scope') as HTMLButtonElement).click();
      fixture.detectChanges();
      const items = Array.from(document.querySelectorAll('.terminal-teams-scope-item')) as HTMLButtonElement[];
      expect(items.map((b) => b.querySelector('span:not(.mat-icon)')?.textContent?.trim())).toEqual([
        'Depuis ma dernière lecture', "Ce qui est à l'écran", "Aujourd'hui", 'Les 50 derniers']);
      expect(document.querySelector('.terminal-teams-unread')).toBeNull();
      document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    });

    // F-283 / SF-283-03 — le bouton « Teams » : montré si le poste peut lire Teams, émet curseur puis lecture.
    it('montre le bouton Teams quand le poste peut lire Teams, et émet le curseur puis la lecture', () => {
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('.terminal-teams-uia')).toBeNull();

      component.teamsUiaShown = true;
      component.teamsUnreadAllowed = true; // F-299 / SF-299-03 — terminal du poste
      fixture.detectChanges();
      const order: string[] = [];
      component.filesCaret.subscribe(() => order.push('caret'));
      component.teamsUiaRead.subscribe((scope) => order.push(`read:${scope}`));
      (fixture.nativeElement.querySelector('.terminal-teams-uia') as HTMLButtonElement).click();
      expect(order).toEqual(['caret', 'read:null']);

      // F-298 / SF-298-02 — le ▾ accolé propose 4 portées ; chacune lance la lecture avec sa portée.
      (fixture.nativeElement.querySelector('.terminal-teams-scope') as HTMLButtonElement).click();
      fixture.detectChanges();
      const items = Array.from(document.querySelectorAll('.terminal-teams-scope-item')) as HTMLButtonElement[];
      // F-299 / SF-299-02 — 5ᵉ entrée : toutes les conversations non lues.
      expect(items.map((b) => b.querySelector('span:not(.mat-icon)')?.textContent?.trim())).toEqual([
        'Depuis ma dernière lecture', "Ce qui est à l'écran", "Aujourd'hui", 'Les 50 derniers',
        'Toutes mes conversations non lues']);
      items[3].click();
      fixture.detectChanges();
      expect(order).toEqual(['caret', 'read:null', 'caret', 'read:last50']);
      (fixture.nativeElement.querySelector('.terminal-teams-scope') as HTMLButtonElement).click();
      fixture.detectChanges();
      (document.querySelector('.terminal-teams-unread') as HTMLButtonElement).click();
      fixture.detectChanges();
      expect(order).toEqual(['caret', 'read:null', 'caret', 'read:last50', 'caret', 'read:unread']);

      component.teamsUiaBusy = true;
      fixture.detectChanges();
      expect((fixture.nativeElement.querySelector('.terminal-teams-uia') as HTMLButtonElement).disabled).toBeTrue();

      component.readOnly = true;
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('.terminal-teams-uia')).toBeNull();
    });

    // F-300 / SF-300-03 — « Ventiler vers les sujets » : seulement au terminal du poste, sur un relevé des non lues.
    it('propose « Ventiler vers les sujets » sur le relevé des non lues du terminal du poste', () => {
      const result = { id: 'r1', title: 'Non lues', newCount: 1, totalCount: 1, block: 'x', deposits: [],
        imageNotice: null, usualSubject: null, includeAll: false,
        messages: [{ id: '1', author: 'A', mine: false, timestamp: null, timestampIso: null, time: '10:00',
          text: 'Bonjour', links: [], hasImage: false, fresh: true }] };
      component.teamsPreview = { workspaceId: 'w1', loading: false, result, scope: 'unread' };
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('.tp__route')).toBeNull();

      component.teamsUnreadAllowed = true;
      fixture.detectChanges();
      (fixture.nativeElement.querySelector('.tp__route') as HTMLButtonElement).click();
      expect(component.teamsRoutingFor()).toBe('r1');

      const cancelled: void[] = [];
      component.teamsPreviewCancel.subscribe(() => cancelled.push(undefined));
      component.onTeamsRoutingClosed(false);
      expect(component.teamsRoutingFor()).toBeNull();
      expect(cancelled.length).toBe(0);
      component.openTeamsRouting();
      component.onTeamsRoutingClosed(true);
      expect(cancelled.length).toBe(1);
    });

    // F-285 / SF-285-02 — l'aperçu au-dessus de la saisie, puis la puce de la carte ajoutée.
    it('montre l\'aperçu Teams, puis la puce de la carte ajoutée qui suffit à envoyer', () => {
      component.teamsPreview = { workspaceId: 'w1', loading: true, result: null, scope: 'screen' };
      component.teamsHostName = 'PORTABLE-01';
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('app-teams-preview')?.textContent)
        .toContain('Lecture de Teams sur PORTABLE-01');

      component.teamsPreview = null;
      component.teamsAttached = { title: 'Naïma Kherbouche', count: 2 };
      component.draft = '';
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('app-teams-preview')).toBeNull();
      const chip = fixture.nativeElement.querySelector('.terminal-teams-chip') as HTMLElement;
      expect(chip.textContent).toContain('Teams · Naïma Kherbouche');
      expect(chip.textContent).toContain('2 messages');
      const sent: void[] = [];
      component.send.subscribe(() => sent.push(undefined));
      component.submit();
      expect(sent.length).toBe(1);
      const removed: void[] = [];
      component.teamsAttachedRemove.subscribe(() => removed.push(undefined));
      (chip.querySelector('.terminal-attachment__remove') as HTMLButtonElement).click();
      expect(removed.length).toBe(1);
    });

    // F-285 / SF-285-03 — les cartes du raccourci en attente, au-dessus de la saisie.
    it('rend les cartes du raccourci en attente et émet Valider / Écarter', () => {
      const card = { id: 'p1', title: 'Naïma Kherbouche', newCount: 1, totalCount: 1, block: 'b', deposits: [],
        imageNotice: null, messages: [{ id: 'm1', author: 'Naïma Kherbouche', mine: false, timestamp: null,
          timestampIso: null, time: '02/12 10:39', text: 'Le lot 4', links: [], hasImage: false, fresh: true }],
        usualSubject: null, includeAll: false };
      component.teamsPending = [card];
      fixture.detectChanges();
      const pending = fixture.nativeElement.querySelector('.terminal-teams-pending') as HTMLElement;
      expect(pending.textContent).toContain('en attente de validation');
      const events: string[] = [];
      component.teamsPendingValidate.subscribe((id) => events.push(`ok:${id}`));
      component.teamsPendingDismiss.subscribe((id) => events.push(`ko:${id}`));
      (pending.querySelector('.tp__add') as HTMLButtonElement).click();
      (pending.querySelector('.tp__cancel') as HTMLButtonElement).click();
      expect(events).toEqual(['ok:p1', 'ko:p1']);
    });

    it('rend une barre de progression annulable pendant un dépôt', () => {
      component.depositing = true;
      component.depositProgress = 40;
      fixture.detectChanges();
      const seen: void[] = [];
      component.depositCancel.subscribe(() => seen.push(undefined));

      expect(fixture.nativeElement.querySelector('.terminal-deposit-progress')).not.toBeNull();
      const cancel = fixture.nativeElement.querySelector(
        '.terminal-deposit-progress button') as HTMLButtonElement;
      cancel.click();
      expect(seen.length).toBe(1);
    });

    // F-169 / SF-169-01 — les pièces jointes sont des PUCES DANS le composer (plus une bande figée).
    it('rend les pièces jointes comme des puces DANS le composer, jamais en bande hors-scrollback', () => {
      component.depositNotices = [
        { id: '1', path: 'entrees/capture.png', sizeLabel: '2,3 Mo' },
        { id: '2', error: 'Le poste est hors ligne.' },
        { id: '3', cancelled: true },
      ];
      fixture.detectChanges();

      // L'ancien rendu empilé hors du fil a disparu.
      expect(fixture.nativeElement.querySelector('.terminal-deposit-notice')).toBeNull();

      // Les puces vivent DANS le composer (`.terminal-input`).
      const chips = fixture.nativeElement.querySelectorAll('.terminal-input .terminal-attachment');
      expect(chips.length).toBe(3);
    });

    it('affiche nom court + taille (tabular) pour une pièce jointe de succès', () => {
      component.depositNotices = [{ id: '1', path: 'entrees/sous/capture.png', sizeLabel: '2,3 Mo' }];
      fixture.detectChanges();

      const name = fixture.nativeElement.querySelector('.terminal-attachment__name') as HTMLElement;
      expect(name.textContent?.trim()).toBe('capture.png'); // nom court, pas le chemin entier
      expect(name.getAttribute('title')).toBe('entrees/sous/capture.png'); // chemin complet au survol
      expect(text()).toContain('2,3 Mo');
    });

    it('lève le flou : un libellé « joint au message » coiffe les pièces jointes', () => {
      component.depositNotices = [{ id: '1', path: 'entrees/notes.txt', sizeLabel: '1 Ko' }];
      fixture.detectChanges();

      const label = fixture.nativeElement.querySelector('.terminal-attachments__label') as HTMLElement;
      expect(label).not.toBeNull();
      expect(label.textContent).toContain('Joint au message');
    });

    it('un dépôt en échec / annulé devient une puce d\'échec / d\'annulation (sans libellé « joint »)', () => {
      component.depositNotices = [
        { id: '1', error: 'Le poste est hors ligne.' },
        { id: '2', cancelled: true },
      ];
      fixture.detectChanges();

      expect(fixture.nativeElement.querySelector('.terminal-attachment--error')).not.toBeNull();
      expect(fixture.nativeElement.querySelector('.terminal-attachment--cancelled')).not.toBeNull();
      expect(text()).toContain('Le poste est hors ligne.');
      expect(text()).toContain('Dépôt annulé');
      // Aucune pièce n'est réellement jointe → pas de libellé « joint au message ».
      expect(fixture.nativeElement.querySelector('.terminal-attachments__label')).toBeNull();
    });

    it('la croix d\'une puce émet depositRemove avec l\'id de la notice', () => {
      component.depositNotices = [{ id: 'dep-42', path: 'entrees/capture.png', sizeLabel: '2,3 Mo' }];
      fixture.detectChanges();
      const seen: string[] = [];
      component.depositRemove.subscribe((id) => seen.push(id));

      const cross = fixture.nativeElement.querySelector(
        '.terminal-attachment__remove') as HTMLButtonElement;
      cross.click();
      expect(seen).toEqual(['dep-42']);
    });

    // Garde-fou de style (CSSOM, indépendant du viewport, patron SF-158) : les puces vivent dans le
    // composer `flex-wrap` (ligne pleine largeur) et la croix reste une cible tactile >= 44 px.
    it('les puces prennent une ligne pleine du composer et la croix fait >= 44 px', () => {
      fixture.detectChanges();
      let css = '';
      for (const sheet of Array.from(document.styleSheets)) {
        let rules: CSSRuleList;
        try {
          rules = sheet.cssRules;
        } catch {
          continue;
        }
        for (const rule of Array.from(rules)) {
          css += rule.cssText + '\n';
        }
      }
      css = css.replace(/\s+/g, ' ');
      // Le groupe de puces occupe une ligne entière du composer `flex-wrap`.
      // (patron CSSOM tolérant à l'attribut d'encapsulation `[_ngcontent-…]`, comme SF-158)
      expect(css).toMatch(/terminal-attachments[^}]*flex:\s*1\s+1\s+100%/);
      // La croix de suppression est une cible tactile d'au moins 44 px.
      expect(css).toMatch(/terminal-attachment__remove[^}]*min-height:\s*44px/);
      // Les tailles sont alignées (tabular-nums).
      expect(css).toMatch(/terminal-attachment__size[^}]*tabular-nums/);
    });
  });

  // ------------------------------------------------ rejouer la dernière requête (F-131 / SF-131-01)

  describe('réponse non reçue / rejouer (F-131 / SF-131-01)', () => {
    it('affiche la bannière « Réponse non reçue » + bouton Rejouer quand unanswered', () => {
      component.unanswered = true;
      component.submitting = false;
      fixture.detectChanges();

      const banner = fixture.nativeElement.querySelector('.terminal-unanswered') as HTMLElement;
      expect(banner).not.toBeNull();
      expect(text()).toContain('Réponse non reçue');
      // Le message dit clairement qu'un rejeu PRODUIT UNE NOUVELLE RÉPONSE.
      expect(text()).toContain('nouvelle réponse');
      expect(banner.querySelector('.terminal-unanswered-action')).not.toBeNull();
    });

    it('la bannière n’apparaît pas tant qu’un tour est en cours', () => {
      component.unanswered = true;
      component.submitting = true;
      fixture.detectChanges();

      expect(fixture.nativeElement.querySelector('.terminal-unanswered')).toBeNull();
    });

    it('le clic sur Rejouer (bannière) émet replay', () => {
      component.unanswered = true;
      component.submitting = false;
      let emitted = 0;
      component.replay.subscribe(() => (emitted += 1));
      fixture.detectChanges();

      (fixture.nativeElement.querySelector('.terminal-unanswered-action') as HTMLButtonElement).click();
      expect(emitted).toBe(1);
    });

    it('pose un bouton Rejouer sur le DERNIER message utilisateur quand aucun tour ne tourne', () => {
      const messages: AtelierThreadItem[] = [
        { id: 'u1', role: 'USER', content: 'première', actions: [] },
        { id: 'a1', role: 'ASSISTANT', content: 'réponse', actions: [] },
        { id: 'u2', role: 'USER', content: 'dernière', actions: [] },
      ];
      component.messages = messages;
      component.submitting = false;
      fixture.detectChanges();

      const buttons = fixture.nativeElement.querySelectorAll('.terminal-replay-inline');
      // Un seul : sur le dernier message utilisateur.
      expect(buttons.length).toBe(1);
      expect(component.isLastUserMessage(messages[2])).toBeTrue();
      expect(component.isLastUserMessage(messages[0])).toBeFalse();

      let emitted = 0;
      component.replay.subscribe(() => (emitted += 1));
      (buttons[0] as HTMLButtonElement).click();
      expect(emitted).toBe(1);
    });

    it('cache le bouton Rejouer en ligne pendant qu’un tour tourne (anti-doublon)', () => {
      component.messages = [{ id: 'u1', role: 'USER', content: 'x', actions: [] }];
      component.submitting = true;
      fixture.detectChanges();

      expect(fixture.nativeElement.querySelector('.terminal-replay-inline')).toBeNull();
    });
  });

  // ------------------------------------------------ filet humain de rappel (F-162 / SF-162-05)

  describe('filet humain de rappel (F-162 / SF-162-05)', () => {
    const thread: AtelierThreadItem[] = [
      { id: 'u1', role: 'USER', content: 'Quel port pour la base ?', actions: [] },
      { id: 'a1', role: 'ASSISTANT', content: 'Une réponse ancienne.', actions: [] },
      { id: 'u2', role: 'USER', content: 'Et pour le cache ?', actions: [] },
      { id: 'a2', role: 'ASSISTANT', content: 'La dernière réponse.', actions: [] },
    ];

    it('pose l’action « Chercher dans l’historique » SOUS la dernière réponse de l’assistant', () => {
      component.messages = thread;
      component.submitting = false;
      component.readOnly = false;
      fixture.detectChanges();

      const nets = fixture.nativeElement.querySelectorAll('.terminal-recall-net');
      // Une seule : sur la dernière réponse de l'assistant, pas sur l'ancienne.
      expect(nets.length).toBe(1);
      expect(component.isLastAssistantMessage(thread[3])).toBeTrue();
      expect(component.isLastAssistantMessage(thread[1])).toBeFalse();
      expect((nets[0] as HTMLElement).textContent).toContain('Chercher dans l\'historique');
    });

    it('le clic émet recallContext (une fois)', () => {
      component.messages = thread;
      component.submitting = false;
      let emitted = 0;
      component.recallContext.subscribe(() => (emitted += 1));
      fixture.detectChanges();

      (fixture.nativeElement.querySelector('.terminal-recall-net') as HTMLButtonElement).click();
      expect(emitted).toBe(1);
    });

    it('n’affiche rien pendant qu’un tour tourne (anti-doublon) ni en lecture seule', () => {
      component.messages = thread;
      component.submitting = true;
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('.terminal-recall-net')).toBeNull();

      component.submitting = false;
      component.readOnly = true;
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('.terminal-recall-net')).toBeNull();
    });

    it('n’affiche rien sous une réponse assistant sans contenu (rien à approfondir)', () => {
      component.messages = [
        { id: 'u1', role: 'USER', content: 'lance', actions: [] },
        { id: 'a1', role: 'ASSISTANT', content: '', actions: [], terminal: [] },
      ];
      component.submitting = false;
      component.readOnly = false;
      fixture.detectChanges();

      expect(fixture.nativeElement.querySelector('.terminal-recall-net')).toBeNull();
    });
  });

  // ------------------------------------------------ @-mentions de fichiers (F-121 / SF-121-24)
  describe('@-mentions de fichiers (F-121 / SF-121-24)', () => {
    function mentionField(): HTMLInputElement {
      return fixture.nativeElement.querySelector(
        '.terminal-mentions .terminal-field',
      ) as HTMLInputElement;
    }

    it('ouvre la liste en tapant @, filtrée sur les fichiers du projet', () => {
      component.filePaths = ['src/app/app.ts', 'README.md'];
      fixture.detectChanges();
      const input = mentionField();
      input.value = '@app';
      input.selectionStart = 4;
      component.onDraftInput('@app', input);
      fixture.detectChanges();

      const items = fixture.nativeElement.querySelectorAll('.terminal-mentions__item');
      expect(component.mentionOpen()).toBeTrue();
      expect(items.length).toBe(1);
      expect((items[0] as HTMLElement).textContent).toContain('src/app/app.ts');
    });

    it('insère @chemin et referme la liste à la sélection', fakeAsync(() => {
      component.filePaths = ['src/app/app.ts'];
      const emissions: string[] = [];
      component.draftChange.subscribe((v) => emissions.push(v));
      component.draft = '@app';
      fixture.detectChanges();
      const input = mentionField();
      input.value = '@app';
      input.selectionStart = 4;
      component.onDraftInput('@app', input);
      fixture.detectChanges();
      expect(component.mentionOpen()).toBeTrue();

      component.pickMention('src/app/app.ts', input, new MouseEvent('mousedown'));
      tick();

      expect(emissions[emissions.length - 1]).toBe('@src/app/app.ts ');
      expect(component.mentionOpen()).toBeFalse();
    }));

    it('n\'ouvre aucune liste et ne rend aucun composer en lecture seule', () => {
      component.readOnly = true;
      component.filePaths = ['README.md'];
      fixture.detectChanges();

      expect(fixture.nativeElement.querySelector('.terminal-mentions')).toBeNull();
    });
  });

  // ------------------------------------------------ repli de l'historique (F-117 / SF-117-06)

  describe('repli de l\'historique après un nouveau départ', () => {
    const thread = (): AtelierThreadItem[] => [
      { id: 'u1', role: 'USER', content: 'Question 1 ?', actions: [] },
      { id: 'a1', role: 'ASSISTANT', content: 'Réponse 1.', actions: [] },
      { id: 'u2', role: 'USER', content: 'Question 2 ?', actions: [] },
      { id: 'a2', role: 'ASSISTANT', content: 'Réponse 2.', actions: [] },
    ];

    it('replie les N premiers messages derrière « Voir l\'historique » avec le compte', () => {
      component.messages = thread();
      component.foldedTurns = 2;
      fixture.detectChanges();

      const fold = fixture.nativeElement.querySelector('.terminal-history-fold') as HTMLElement;
      expect(fold).not.toBeNull();
      expect(fold.textContent).toContain('Voir l\'historique (2 messages)');
      // Les 2 premiers sont masqués, les 2 suivants restés visibles.
      expect(text()).not.toContain('Question 1 ?');
      expect(text()).toContain('Question 2 ?');
      expect(text()).toContain('Réponse 2.');
    });

    it('révèle puis replie l\'historique au tap', () => {
      component.messages = thread();
      component.foldedTurns = 2;
      fixture.detectChanges();

      component.toggleHistory();
      fixture.detectChanges();
      expect(text()).toContain('Question 1 ?');
      expect(fixture.nativeElement.querySelector('.terminal-history-fold')?.textContent)
        .toContain('Masquer l\'historique');

      component.toggleHistory();
      fixture.detectChanges();
      expect(text()).not.toContain('Question 1 ?');
    });

    it('n\'affiche aucun affordance et rend tout le fil sans repli (foldedTurns = 0)', () => {
      component.messages = thread();
      component.foldedTurns = 0;
      fixture.detectChanges();

      expect(fixture.nativeElement.querySelector('.terminal-history-fold')).toBeNull();
      expect(text()).toContain('Question 1 ?');
      expect(text()).toContain('Question 2 ?');
    });

    it('borne le repli : jamais plus de messages que le fil n\'en contient', () => {
      component.messages = thread();
      component.foldedTurns = 99;
      fixture.detectChanges();

      expect(component.foldedCount()).toBe(4);
      // Tout est replié : aucune question visible, mais pas de plantage.
      expect(text()).not.toContain('Question 1 ?');
      expect(text()).not.toContain('Question 2 ?');
      expect(fixture.nativeElement.querySelector('.terminal-history-fold')).not.toBeNull();
    });

    it('le rail « Vos questions » ne liste que les questions affichées', () => {
      component.readOnly = false;
      component.messages = thread();
      component.foldedTurns = 2;
      fixture.detectChanges();

      // Q1 est repliée : le rail ne propose que Q2 (numérotation globale conservée).
      const rail = fixture.nativeElement.querySelector('.terminal-qrail') as HTMLElement;
      expect(rail?.textContent).toContain('Question 2 ?');
      expect(rail?.textContent).not.toContain('Question 1 ?');
    });
  });

  // -------------------------------- repli réactif à l'ordre d'arrivée des entrées (F-117 / SF-117-07)

  describe('« Voir l\'historique » quel que soit l\'ordre d\'arrivée de foldedTurns et messages', () => {
    // Fil de 28 messages (14 tours) : reproduit l'échelle réelle où le bug est apparu en prod.
    const bigThread = (): AtelierThreadItem[] => {
      const items: AtelierThreadItem[] = [];
      for (let turn = 1; turn <= 14; turn += 1) {
        items.push({ id: `u${turn}`, role: 'USER', content: `Question ${turn} ?`, actions: [] });
        items.push({ id: `a${turn}`, role: 'ASSISTANT', content: `Réponse ${turn}.`, actions: [] });
      }
      return items;
    };

    it('affiche le repli quand foldedTurns arrive AVANT les messages (ordre réel prod)', () => {
      // Ordre prod : l'état de reprise (foldedTurns) arrive vite, le fil (messages) plus tard.
      component.foldedTurns = 26;
      fixture.detectChanges();

      // Les messages arrivent ENSUITE : le calcul du repli doit se réactualiser (sinon foldedCount
      // reste mémoïsé à min(26, 0) = 0 et l'affordance ne s'affiche jamais — le bug de prod).
      component.messages = bigThread();
      fixture.detectChanges();

      expect(component.hasFoldedHistory()).toBeTrue();
      expect(component.foldedCount()).toBe(26);
      expect(component.displayedMessages.length).toBe(2);

      const fold = fixture.nativeElement.querySelector('.terminal-history-fold') as HTMLElement;
      expect(fold).not.toBeNull();
      expect(fold.textContent).toContain('Voir l\'historique (26 messages)');
      // Seuls les 2 derniers messages (dernier tour) restent affichés.
      expect(text()).not.toContain('Question 1 ?');
      expect(text()).toContain('Question 14 ?');
      expect(text()).toContain('Réponse 14.');
    });

    it('affiche le repli quand messages arrive AVANT foldedTurns (non-régression SF-117-06)', () => {
      component.messages = bigThread();
      fixture.detectChanges();

      component.foldedTurns = 26;
      fixture.detectChanges();

      expect(component.hasFoldedHistory()).toBeTrue();
      expect(component.foldedCount()).toBe(26);
      expect(component.displayedMessages.length).toBe(2);
      expect(fixture.nativeElement.querySelector('.terminal-history-fold')).not.toBeNull();
    });
  });

  // F-162 / SF-162-03 — la compaction et le recall deviennent VISIBLES : barre pendant la compaction,
  // marqueurs persistants dans le flux. On teste le RENDU RÉEL (élément présent, dimensions), pas la
  // seule présence d'une règle CSS.
  describe('visibilité compaction / recall (F-162 / SF-162-03)', () => {
    function live(over: Record<string, unknown> = {}) {
      component.streaming = {
        status: 'running',
        blocks: [],
        text: '',
        tokens: null,
        ...over,
      } as AtelierTerminalComponent['streaming'];
      fixture.detectChanges();
    }

    function markerBlock(kind: 'compaction' | 'recall', label: string): AtelierTerminalBlock {
      return {
        tool: kind,
        toolUseId: kind,
        threadId: null,
        output: '',
        hasOutput: false,
        error: false,
        expanded: false,
        marker: { kind, label },
      } as AtelierTerminalBlock;
    }

    it('affiche une barre de progression pendant la compaction, rendue réellement', () => {
      live({ compacting: true });

      const bar = (fixture.nativeElement as HTMLElement).querySelector('.terminal-compaction-bar');
      expect(bar).not.toBeNull();
      expect(bar?.textContent).toContain('Compaction de la conversation…');
      const fill = bar?.querySelector('.terminal-compaction-bar-fill') as HTMLElement | null;
      // Rendu réel : la jauge occupe de la place (mise en page effective), pas juste une classe posée.
      expect(fill).not.toBeNull();
      expect(fill!.getBoundingClientRect().width).toBeGreaterThan(0);
    });

    it('retire la barre quand la compaction est finie', () => {
      live({ compacting: false });

      expect((fixture.nativeElement as HTMLElement).querySelector('.terminal-compaction-bar')).toBeNull();
    });

    it('pose un marqueur « Conversation compactée · N tours résumés » dans le flux vivant', () => {
      live({ blocks: [markerBlock('compaction', 'Conversation compactée · 12 tours résumés')] });

      const marker = (fixture.nativeElement as HTMLElement)
        .querySelector('.terminal-flux-marker[data-kind="compaction"]');
      expect(marker).not.toBeNull();
      expect(marker?.textContent).toContain('Conversation compactée · 12 tours résumés');
      // Ce n'est PAS une sortie de commande : pas de shell « $ » dans un marqueur.
      expect(marker?.querySelector('.terminal-dollar')).toBeNull();
    });

    it('pose un marqueur « Détail rappelé · tour N » dans le flux vivant', () => {
      live({ blocks: [markerBlock('recall', 'Détail rappelé · tour 34')] });

      const marker = (fixture.nativeElement as HTMLElement)
        .querySelector('.terminal-flux-marker[data-kind="recall"]');
      expect(marker).not.toBeNull();
      expect(marker?.textContent).toContain('Détail rappelé · tour 34');
    });

    it('un marqueur ne compte pas comme une étape de la ligne vivante', () => {
      live({ blocks: [markerBlock('compaction', 'Conversation compactée · 2 tours résumés')] });

      // Aucune étape réelle : la ligne vivante annonce le démarrage, pas « 1 étape ».
      const line = (fixture.nativeElement as HTMLElement).querySelector('.terminal-live')?.textContent ?? '';
      expect(line).not.toContain('étape');
    });
  });

  // F-198 / SF-198-01 : l'historique révélé appartient au terminal ouvert.
  it('changer de terminal replie l\'historique révélé du précédent', () => {
    component.projectId = 'w1';
    component.toggleHistory();
    expect(component.historyRevealed()).toBeTrue();

    component.projectId = 'w2';

    expect(component.historyRevealed()).toBeFalse();
  });
});

/** F-225 / SF-225-03 — l'ouverture d'elle-même du point de situation : où, quand, et jamais par-dessus un tour. */
describe('AtelierTerminalComponent — point de situation à l’entrée (SF-225-03)', () => {
  let fixture: ComponentFixture<AtelierTerminalComponent>;
  let component: AtelierTerminalComponent;
  let http: HttpTestingController;
  const URL = '/api/workspaces/w-sit/situation';
  const LONG_AGO = new Date(Date.now() - 30 * 3_600_000).toISOString();

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [AtelierTerminalComponent, NoopAnimationsModule],
      providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])],
    }).compileComponents();
    fixture = TestBed.createComponent(AtelierTerminalComponent);
    component = fixture.componentInstance;
    http = TestBed.inject(HttpTestingController);
    localStorage.removeItem('cg.situation.visits');
    localStorage.removeItem('cg.situation.idleHours');
  });

  afterEach(() => {
    localStorage.removeItem('cg.situation.visits');
    TestBed.inject(MatDialog).closeAll();
  });

  function situation(extra: Record<string, unknown> = {}) {
    return { generatedAt: new Date().toISOString(), lastActivityAt: new Date().toISOString(), idleHours: 0,
      mode: 'LIBRE', chantiers: [], attentes: [], envois: [], exchange: null, pieces: [], suites: [],
      lastUserMessageAt: LONG_AGO, turnLive: false, ...extra };
  }

  /** SF-225-04 : le point de situation est une pop-up, plus un panneau du fil. */
  function situationOpen(): boolean {
    return component.situationDialogOpen();
  }

  it('inactif depuis 30 h (dernier message écrit, aucune visite) : la carte s’ouvre et la visite est notée', async () => {
    component.projectId = 'w-sit';
    await Promise.resolve();
    http.match(URL).forEach((r) => r.flush(situation()));
    expect(situationOpen()).toBeTrue();
    expect(localStorage.getItem('cg.situation.visits')).toContain('w-sit');
  });

  it('venu sur cet appareil il y a une heure : rien ne s’ouvre, même sans message écrit depuis 30 h', async () => {
    localStorage.setItem('cg.situation.visits',
      JSON.stringify({ 'w-sit': new Date(Date.now() - 3_600_000).toISOString() }));
    component.projectId = 'w-sit';
    await Promise.resolve();
    http.match(URL).forEach((r) => r.flush(situation()));
    expect(situationOpen()).toBeFalse();
  });

  it('un tour tourne dans le fil montré : la carte ne s’impose pas', async () => {
    component.projectId = 'w-sit';
    await Promise.resolve();
    http.match(URL).forEach((r) => r.flush(situation({ turnLive: true })));
    expect(situationOpen()).toBeFalse();
  });

  it('SF-225-04 : à l’entrée, la pop-up reçoit la lecture déjà faite (pas de seconde lecture)', async () => {
    const open = spyOn(TestBed.inject(MatDialog), 'open').and.callThrough();
    component.projectId = 'w-sit';
    await Promise.resolve();
    http.match(URL).forEach((r) => r.flush(situation()));
    expect(open).toHaveBeenCalledTimes(1);
    expect((open.calls.mostRecent().args[1]?.data as { situation: unknown }).situation).toBeTruthy();
    expect(component.slashPanels().some((p) => p.panelKind === 'situation')).toBeFalse();
  });

  it('SF-225-04 : le bouton de la barre et /situation ouvrent la pop-up, une seule fois, sans panneau ni tour', () => {
    component.projectId = 'w-sit';
    localStorage.setItem('cg.situation.idleHours', '0');
    const sent = jasmine.createSpy('send');
    component.send.subscribe(sent);
    fixture.detectChanges();
    const open = spyOn(TestBed.inject(MatDialog), 'open').and.callThrough();

    (fixture.nativeElement.querySelector('.terminal-situation-open') as HTMLButtonElement).click();
    expect(situationOpen()).toBeTrue();
    component.dispatchPanelCommand(findPanelCommand('situation')!, '');

    expect(open).toHaveBeenCalledTimes(1);
    expect(component.slashPanels().some((p) => p.panelKind === 'situation')).toBeFalse();
    expect(sent).not.toHaveBeenCalled();
    localStorage.removeItem('cg.situation.idleHours');
  });

  it('dans un volet du split : aucune lecture, aucune ouverture, aucune visite notée', async () => {
    component.laneChantier = 2;
    component.projectId = 'w-sit';
    await Promise.resolve();
    expect(http.match(URL).length).toBe(0);
    expect(situationOpen()).toBeFalse();
    expect(localStorage.getItem('cg.situation.visits')).toBeNull();
  });
});
