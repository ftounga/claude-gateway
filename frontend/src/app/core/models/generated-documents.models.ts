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

/** L'espace d'un onglet Documents (F-281 / SF-281-03) : le poste (Forge) ou le client (Vigie, terminal Teams). */
export type GeneratedDocumentSpace = 'FORGE' | 'VIGIE';

/** Un document de l'onglet Documents d'un poste : celui du sujet, plus le sujet qui le porte (SF-281-03). */
export interface HostGeneratedDocument extends GeneratedDocument {
  workspaceId: string;
  workspaceName: string | null;
}

/** Une version d'un document. */
export interface GeneratedDocumentVersion {
  version: number;
  sizeBytes: number;
  createdAt: string;
}
