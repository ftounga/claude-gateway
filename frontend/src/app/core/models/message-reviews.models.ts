/** Ce que le relecteur indépendant reproche à un message (F-313). */
export type ReviewNature = 'CONTREDIT' | 'NON_SOUTENU' | 'RESERVE_ABSENTE';

/** Un constat : ce que dit le message, la preuve citée, et une phrase d'explication. */
export interface ReviewFinding {
  nature: ReviewNature;
  passage: string;
  preuve: string;
  explication: string;
}

/** Un bloc mail/message signalé, ou encore en cours de relecture. */
export interface MessageReviewState {
  messageId: string;
  blockIndex: number;
  pending: boolean;
  findings: ReviewFinding[];
}

/** L'état des relectures d'un terminal ; `active` est faux en observation, et rien n'est alors listé. */
export interface MessageReviews {
  active: boolean;
  reviews: MessageReviewState[];
}
