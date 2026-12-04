import { HttpClient, HttpParams, HttpResponse } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { GeneratedDocument, GeneratedDocumentVersion } from '../models/generated-documents.models';

/**
 * **L'espace Documents d'un sujet** (F-281). Aucun appel ne porte d'identifiant de compte : la gateway part du JWT
 * et ne rend que les documents du compte, dans le sujet demandé.
 */
@Injectable({ providedIn: 'root' })
export class GeneratedDocumentsService {
  private readonly http = inject(HttpClient);

  /** Les documents du sujet, le plus récent d'abord. */
  list(workspaceId: string): Observable<GeneratedDocument[]> {
    return this.http.get<GeneratedDocument[]>(`${base(workspaceId)}`);
  }

  /** Les versions d'un document, la plus récente d'abord. */
  versions(workspaceId: string, documentId: string): Observable<GeneratedDocumentVersion[]> {
    return this.http.get<GeneratedDocumentVersion[]>(`${base(workspaceId)}/${encodeURIComponent(documentId)}/versions`);
  }

  /** Le fichier d'une version, en blob : `download` le sert en pièce jointe, sinon en ligne (aperçu). */
  file(workspaceId: string, documentId: string, version: number, download: boolean): Observable<HttpResponse<Blob>> {
    const params = download ? new HttpParams().set('download', 'true') : undefined;
    return this.http.get(`${base(workspaceId)}/${encodeURIComponent(documentId)}/versions/${version}/file`, {
      params,
      observe: 'response',
      responseType: 'blob',
    });
  }

  /** Supprime un document et ses versions. */
  remove(workspaceId: string, documentId: string): Observable<void> {
    return this.http.delete<void>(`${base(workspaceId)}/${encodeURIComponent(documentId)}`);
  }
}

function base(workspaceId: string): string {
  return `/api/workspaces/${encodeURIComponent(workspaceId)}/documents`;
}
