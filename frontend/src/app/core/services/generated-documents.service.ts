import { HttpClient, HttpParams, HttpResponse } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import {
  GeneratedDocumentSpace,
  GeneratedDocumentVersion,
  HostGeneratedDocument,
} from '../models/generated-documents.models';

/**
 * **Les documents générés** (F-281). Aucun appel ne porte d'identifiant de compte : la gateway part du JWT et ne rend
 * que les documents du compte. La liste se lit par poste (l'onglet Documents, SF-281-03) ; versions, fichier et
 * suppression sous le sujet du document.
 */
@Injectable({ providedIn: 'root' })
export class GeneratedDocumentsService {
  private readonly http = inject(HttpClient);

  /** Les documents de tous les sujets d'un poste, dans un espace, le plus récent d'abord (SF-281-03). */
  listForHost(hostId: string, space: GeneratedDocumentSpace): Observable<HostGeneratedDocument[]> {
    return this.http.get<HostGeneratedDocument[]>('/api/generated-documents', { params: { hostId, space } });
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
