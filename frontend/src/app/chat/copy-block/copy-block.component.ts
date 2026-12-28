import { Component, OnDestroy, computed, inject, input, output, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTooltipModule } from '@angular/material/tooltip';

import { CopyBlock } from '../../shared/copy-block.model';
import { MarkdownPipe } from '../../shared/markdown.pipe';
import { MessageFactCheck } from '../../shared/message-fact-check';
import { ClipboardImage, clipboardHtml, writeMessageWithImages } from '../../shared/message-clipboard';
import { isMessageBlockType, splitHeaders } from '../../shared/message-segments';
import { SendGesture } from '../../shared/message-review/message-review-gate';

/**
 * Bloc copiable inline façon ChatGPT (F-26). Affiche l'en-tête (icône + libellé du type/langage),
 * le contenu **brut** en monospace, et un bouton « Copier » qui écrit le contenu dans le
 * presse-papiers.
 *
 * <p>F-203 : sert aussi d'<b>encart message</b> dans le terminal de l'Atelier — objet présenté à
 * part, corps copié en texte riche « propre », feedback « Copié », peau sombre ({@link tone}).</p>
 *
 * <p>Composant de présentation pur : il ne charge aucune donnée et n'appelle aucun backend ni
 * fournisseur IA. Le bloc lui est fourni via l'entrée {@link block}. Le code est rendu par
 * interpolation de texte Angular ; les blocs riches passent par le pipe `markdown` (DOMPurify).</p>
 */
@Component({
  selector: 'app-copy-block',
  imports: [MatButtonModule, MatIconModule, MatTooltipModule, MarkdownPipe],
  templateUrl: './copy-block.component.html',
  styleUrl: './copy-block.component.scss',
  host: { '[class.copy-block-host--dark]': "tone() === 'dark'" },
})
export class CopyBlockComponent implements OnDestroy {
  private readonly snackBar = inject(MatSnackBar);

  /** Bloc copiable à présenter (déjà extrait du message par le parent). */
  readonly block = input.required<CopyBlock>();

  /**
   * Peau de l'encart (F-203) : `dark` reprend la peau sombre de charte (déjà portée sous 820 px) pour
   * le terminal de l'Atelier. `light` (défaut) : rendu F-26 inchangé.
   */
  readonly tone = input<'light' | 'dark'>('light');

  /**
   * « Marquer envoyé » (F-211) : vrai quand l'encart désigne un bloc d'une réponse persistée — le
   * parent sait alors le repérer. Faux (défaut) : aucun bouton, rendu F-26 / F-203 inchangé.
   */
  readonly sendable = input(false);

  /** Instant de l'envoi marqué (ISO), ou `null` s'il n'est pas marqué (F-211). */
  readonly sentAt = input<string | null>(null);

  /** F-302 / SF-302-02 — l'envoi a été reconnu dans une capture Teams : « Envoyé (vu dans Teams) ». */
  readonly sentDetected = input(false);

  /**
   * F-303 / SF-303-02 — « Déposer dans Teams » : vrai quand le poste du sujet sait déposer un brouillon et que
   * l'encart est un bloc ```message d'une réponse persistée. Jamais d'envoi : l'utilisateur relit dans Teams.
   */
  readonly depositable = input(false);

  /** F-303 — vrai pendant le dépôt (le poste ouvre la conversation et colle). */
  readonly depositBusy = input(false);

  /** F-303 — [Déposer dans Teams]. */
  readonly deposit = output<void>();

  /** Vrai pendant l'appel au serveur : les gestes d'envoi sont désactivés (F-211). */
  readonly sendBusy = input(false);

  /** Lecture seule (F-211) : l'état « Envoyé » se lit, sans bouton ni « Annuler ». */
  readonly sendReadOnly = input(false);

  /**
   * Images jointes à l'encart (F-212 / SF-212-05, captures de preuve) : « Copier » copie alors le
   * message ET les images en un seul collage ; « Texte seul » copie le message sans elles.
   */
  readonly images = input<readonly ClipboardImage[]>([]);

  /**
   * F-304 / SF-304-03 — le contrôle des faits du bloc : ce que rien n'a relu, ce qui est déjà parti, et la source
   * des valeurs retrouvées. `null` (défaut) : rien n'est affiché. N'empêche ni la copie ni l'envoi.
   */
  readonly factCheck = input<MessageFactCheck | null>(null);

  /**
   * F-313 / SF-313-02 — la garde des gestes d'envoi : reçoit le geste et son exécution, et peut demander confirmation
   * avant. `null` (défaut) : le geste part tout de suite.
   */
  readonly guard = input<((gesture: SendGesture, proceed: () => void) => void) | null>(null);

  /** « heure « 14:00 », ticket « NEM-12 » », ou `null` si tout est retrouvé. */
  readonly unverifiedLabel = computed(() => {
    const facts = this.factCheck()?.unverified ?? [];
    return facts.length > 0 ? facts.map((fact) => `${fact.label} « ${fact.text} »`).join(', ') : null;
  });

  /** « le 18/12 23:44 (« Accès forge ») », chaîne vide sans date ni titre, ou `null` hors doublon. */
  readonly alreadySentLabel = computed(() => {
    const sent = this.factCheck()?.alreadySent;
    if (!sent) {
      return null;
    }
    return `${sent.atLabel ? ` le ${sent.atLabel}` : ''}${sent.title ? ` (${sent.title})` : ''}${
      sent.terminal ? `, terminal « ${sent.terminal} »` : ''}`;
  });

  /** F-312 / SF-312-04 — « le 15/12 13:10 (terminal « accès ») » si la personne relancée a déjà répondu. */
  readonly repliedLabel = computed(() => {
    const followUp = this.factCheck()?.followUp;
    if (followUp?.state !== 'REPONDU') {
      return null;
    }
    return `${followUp.atLabel ? ` le ${followUp.atLabel}` : ''}${
      followUp.terminal ? ` (terminal « ${followUp.terminal} »)` : ''}`;
  });

  /** F-312 / SF-312-04 — relance dont personne n'a cherché la réponse. */
  readonly replyUnchecked = computed(() => this.factCheck()?.followUp?.state === 'NON_LU');

  /** Vrai si au moins un motif d'alerte est à montrer. */
  readonly hasAlert = computed(() => this.unverifiedLabel() !== null || this.alreadySentLabel() !== null
    || !!this.factCheck()?.followUp || !!this.factCheck()?.singleFinding || this.unbackedCounts().length > 0);

  /** Les totaux sans relevé valable (F-314 / SF-314-03), chacun avec sa raison. */
  readonly unbackedCounts = computed(() => (this.factCheck()?.counts ?? []).filter((count) => !count.backed));

  /** Les totaux adossés, dépliables sur leur relevé. */
  readonly backedCounts = computed(() => (this.factCheck()?.counts ?? []).filter((count) => count.backed && count.releve));

  /** Les valeurs retrouvées dans une source, et lesquelles : une présence, pas une exactitude (SF-312-04). */
  readonly verifiedFacts = computed(() => {
    const facts = this.factCheck()?.verified ?? [];
    if (facts.length === 0) {
      return null;
    }
    return {
      label: facts.length === 1 ? '1 valeur retrouvée dans les sources'
        : `${facts.length} valeurs retrouvées dans les sources`,
      detail: 'Présence contrôlée, pas l’exactitude.\n' + facts.map((fact) => `${fact.text} — ${fact.source}${fact.atLabel ? `, ${fact.atLabel}` : ''}`).join('\n'),
    };
  });

  /** Vrai pendant le chargement des images à copier. */
  readonly copyBusy = signal(false);

  /** Libellé accessible du bouton principal. */
  readonly copyLabel = computed(() => {
    const count = this.withImages() ? this.images().length : 0;
    if (count === 0) {
      return 'Copier le bloc';
    }
    return count === 1 ? 'Copier le message et sa capture' : `Copier le message et ses ${count} captures`;
  });

  /** [Marquer envoyé] (F-211). */
  readonly markSent = output<void>();

  /** [Annuler] l'envoi marqué (F-211). */
  readonly cancelSent = output<void>();

  /** « 24/10 17:42 » — l'heure locale de l'envoi marqué. */
  readonly sentLabel = computed(() => {
    const at = this.sentAt();
    if (!at) {
      return null;
    }
    const date = new Date(at);
    if (Number.isNaN(date.getTime())) {
      return null;
    }
    const pad = (value: number) => String(value).padStart(2, '0');
    return `${pad(date.getDate())}/${pad(date.getMonth() + 1)} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
  });

  /** Vrai pendant 2 s après une copie réussie : le bouton affiche « Copié ». */
  readonly copied = signal(false);
  private copiedTimer: ReturnType<typeof setTimeout> | null = null;

  /**
   * Objet et corps (F-203) : pour un e-mail ou un message, une première ligne « Objet : … » est
   * présentée à part et n'est pas copiée avec le corps. Les autres blocs : corps = contenu.
   */
  readonly parts = computed(() => {
    const block = this.block();
    return isMessageBlockType(block.type)
      ? splitHeaders(block.content)
      : { subject: null, recipient: null, body: block.content };
  });

  /** Vrai pour un encart mail/message : seuls ceux-là se marquent envoyés (F-211). */
  isMessage(): boolean {
    return isMessageBlockType(this.block().type);
  }

  /** F-303 — le bouton « Déposer dans Teams » : un message Teams (pas un mail), hors lecture seule. */
  canDeposit(): boolean {
    return this.depositable() && this.block().type === 'message' && !this.sendReadOnly();
  }

  /** Icône Material par type de bloc. */
  private static readonly TYPE_ICONS = {
    code: 'code',
    doc: 'description',
    mail: 'mail_outline',
    message: 'chat_bubble_outline',
  } as const;

  iconFor(type: CopyBlock['type']): string {
    return CopyBlockComponent.TYPE_ICONS[type];
  }

  /**
   * Bloc « riche » (document / e-mail / message) : rendu en Markdown formaté et copié en <b>texte
   * enrichi</b> (gras, italique, listes… préservés au collage dans Word, Outlook, Teams…). Le code,
   * lui, reste brut.
   */
  isRich(): boolean {
    const type = this.block().type;
    return type === 'doc' || type === 'mail' || type === 'message';
  }

  /**
   * Copie le bloc (son corps, sans l'objet). Pour un bloc riche : écrit à la fois le HTML propre
   * (mise en forme préservée) et le texte brut de repli. Pour du code : texte brut uniquement.
   * Erreur douce si le presse-papiers est indisponible. Avec des images jointes (F-212 / SF-212-05) :
   * le message ET les images, en un seul collage.
   */
  copy(): void {
    this.guarded(() => this.copyNow());
  }

  /** « Texte seul » : le même geste, sans les captures. */
  copyTextOnly(): void {
    this.guarded(() => this.copyText());
  }

  private guarded(proceed: () => void): void {
    const guard = this.guard();
    if (guard) {
      guard('copy', proceed);
    } else {
      proceed();
    }
  }

  private copyNow(): void {
    if (this.withImages()) {
      void this.copyWithImages();
      return;
    }
    this.copyText();
  }

  /** Vrai quand « Copier » porte aussi des images (encart riche avec captures jointes). */
  withImages(): boolean {
    return this.isRich() && this.images().length > 0;
  }

  /**
   * Message + images (F-212 / SF-212-05) : une entrée text/html (images en data:) + text/plain.
   * Sans presse-papiers riche, ou si le navigateur refuse : repli sur le texte seul, signalé.
   */
  private async copyWithImages(): Promise<void> {
    const clipboard = navigator.clipboard;
    if (!clipboard || typeof clipboard.write !== 'function' || typeof ClipboardItem === 'undefined') {
      this.copyText('Texte copié ; les captures ne se copient pas ici : copiez chaque image.');
      return;
    }
    this.copyBusy.set(true);
    try {
      const total = this.images().length;
      const copied = await writeMessageWithImages(clipboard, this.parts().body, this.images());
      this.markCopied();
      const what =
        copied === 0 ? 'Message copié' : copied === 1 ? 'Message et 1 capture copiés' : `Message et ${copied} captures copiés`;
      const missing = total - copied;
      this.snackBar.open(
        missing > 0 ? `${what} (${missing} indisponible${missing > 1 ? 's' : ''}).` : `${what}.`,
        'Fermer',
        { duration: 2500 },
      );
    } catch {
      this.copyText('Texte copié ; les captures n’ont pas pu l’être : copiez chaque image.');
    } finally {
      this.copyBusy.set(false);
    }
  }

  /**
   * Le texte seul (comportement F-26 / F-203) : HTML propre + texte brut pour un bloc riche, texte
   * brut pour du code. `notice` remplace le message de réussite (repli de la copie avec images).
   */
  copyText(notice = 'Contenu copié.'): void {
    const clipboard = navigator.clipboard;
    if (!clipboard || typeof clipboard.writeText !== 'function') {
      this.snackBar.open('Copie impossible dans ce contexte.', 'Fermer', { duration: 3000 });
      return;
    }
    const content = this.parts().body;
    const ok = () => {
      this.markCopied();
      this.snackBar.open(notice, 'Fermer', { duration: notice === 'Contenu copié.' ? 2000 : 3500 });
    };
    const ko = () => this.snackBar.open('Copie impossible dans ce contexte.', 'Fermer', { duration: 3000 });

    // Copie enrichie (HTML) pour les blocs riches, si l'API le permet ; sinon repli sur le texte brut.
    if (this.isRich() && typeof clipboard.write === 'function' && typeof ClipboardItem !== 'undefined') {
      const html = clipboardHtml(content);
      const item = new ClipboardItem({
        'text/html': new Blob([html], { type: 'text/html' }),
        'text/plain': new Blob([content], { type: 'text/plain' }),
      });
      clipboard.write([item]).then(ok, () => clipboard.writeText(content).then(ok, ko));
      return;
    }
    clipboard.writeText(content).then(ok, ko);
  }

  /** Copie l'objet seul, en texte brut (F-203) — à coller dans le champ Objet du client de messagerie. */
  copySubject(): void {
    const subject = this.parts().subject;
    const clipboard = navigator.clipboard;
    if (!subject || !clipboard || typeof clipboard.writeText !== 'function') {
      this.snackBar.open('Copie impossible dans ce contexte.', 'Fermer', { duration: 3000 });
      return;
    }
    clipboard.writeText(subject).then(
      () => this.snackBar.open('Objet copié.', 'Fermer', { duration: 2000 }),
      () => this.snackBar.open('Copie impossible dans ce contexte.', 'Fermer', { duration: 3000 }),
    );
  }

  ngOnDestroy(): void {
    if (this.copiedTimer) {
      clearTimeout(this.copiedTimer);
    }
  }

  private markCopied(): void {
    this.copied.set(true);
    if (this.copiedTimer) {
      clearTimeout(this.copiedTimer);
    }
    this.copiedTimer = setTimeout(() => this.copied.set(false), 2000);
  }
}
