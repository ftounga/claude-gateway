/**
 * Une décision relevée dans un échange et rangée dans la fiche de son sujet (F-311). Réponse de
 * `GET /api/workspaces/{id}/messages/decision-notes`.
 */
export interface DecisionNoteView {
  id: string;
  /** La réponse qui clôt l'échange. */
  messageId: string;
  subjectId: string;
  subject: string | null;
  kind: 'DECISION' | 'CORRECTION' | 'RESPONSABLE' | 'ECHEANCE';
  text: string;
  oldValue: string | null;
  /** Le sujet n'était pas certain : rangée chez le terminal courant. */
  doubtful: boolean;
  status: 'A_ECRIRE' | 'ECRITE' | 'DEJA_NOTEE' | 'NON_ECRITE';
  /** Pourquoi elle attend, ou pourquoi elle n'a pas été écrite. */
  reason: string | null;
  /** Livrables qui portent encore l'ancienne valeur ; jamais modifiés. */
  staleDeliverables: string[];
  saidAt: string;
}
