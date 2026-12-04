/** Le type d'un document généré (F-281). */
export type GeneratedDocumentKind = 'PDF' | 'DOCX' | 'XLSX';

/** Un document de l'espace Documents d'un sujet (F-281 / SF-281-01). */
export interface GeneratedDocument {
  id: string;
  kind: GeneratedDocumentKind;
  title: string;
  /** Nom déposé dans le projet (Word/Excel), ou nom du PDF. */
  fileName: string;
  /** Page d'origine d'un PDF, sinon `null`. */
  sourcePageId: string | null;
  /** Dernière version ; pour un PDF, la version de la page imprimée. */
  currentVersion: number;
  versionCount: number;
  sizeBytes: number;
  createdAt: string;
  updatedAt: string;
}

/** Une version d'un document. */
export interface GeneratedDocumentVersion {
  version: number;
  sizeBytes: number;
  createdAt: string;
}
