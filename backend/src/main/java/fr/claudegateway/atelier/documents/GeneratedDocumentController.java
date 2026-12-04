package fr.claudegateway.atelier.documents;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.atelier.AtelierAccessService;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.auth.CurrentUser;

/**
 * <b>L'espace Documents d'un sujet</b> (F-281 / SF-281-01) : la liste, les versions, le fichier, la suppression.
 * Aucune route de dépôt : un document n'entre que par les outils de l'agent.
 *
 * <p>Isolation double : le sujet est relu par {@code requireOwned} (404 si inconnu ou étranger), puis le document
 * par {@code (id, user_id, workspace_id)} ; la clé de stockage est reconstruite depuis l'utilisateur authentifié.</p>
 */
@RestController
@RequestMapping("/workspaces")
public class GeneratedDocumentController {

    private final WorkspaceService workspaceService;
    private final GeneratedDocumentService documents;
    private final AtelierAccessService atelierAccess;
    private final CurrentUser currentUser;

    public GeneratedDocumentController(WorkspaceService workspaceService, GeneratedDocumentService documents,
            AtelierAccessService atelierAccess, CurrentUser currentUser) {
        this.workspaceService = workspaceService;
        this.documents = documents;
        this.atelierAccess = atelierAccess;
        this.currentUser = currentUser;
    }

    /** Un document listé. */
    public record DocumentResponse(UUID id, GeneratedDocumentKind kind, String title, String fileName,
            UUID sourcePageId, int currentVersion, long versionCount, long sizeBytes, OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {

        static DocumentResponse of(GeneratedDocumentService.Listed listed) {
            GeneratedDocument d = listed.document();
            return new DocumentResponse(d.getId(), d.getKind(), d.getTitle(), d.getFileName(), d.getSourcePageId(),
                    d.getCurrentVersion(), listed.versionCount(), listed.sizeBytes(), d.getCreatedAt(),
                    d.getUpdatedAt());
        }
    }

    /** Une version d'un document. */
    public record VersionResponse(int version, long sizeBytes, OffsetDateTime createdAt) {

        static VersionResponse of(GeneratedDocumentVersion v) {
            return new VersionResponse(v.getVersion(), v.getSizeBytes(), v.getCreatedAt());
        }
    }

    /** Les documents du sujet, le plus récent d'abord. */
    @GetMapping("/{id}/documents")
    public List<DocumentResponse> list(@PathVariable UUID id) {
        UUID userId = owner(id);
        return documents.list(userId, id).stream().map(DocumentResponse::of).toList();
    }

    /** Les versions d'un document, la plus récente d'abord, ou {@code 404}. */
    @GetMapping("/{id}/documents/{documentId}/versions")
    public ResponseEntity<List<VersionResponse>> versions(@PathVariable UUID id, @PathVariable UUID documentId) {
        UUID userId = owner(id);
        return documents.versions(userId, id, documentId)
                .map(all -> ResponseEntity.ok(all.stream().map(VersionResponse::of).toList()))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** Le fichier d'une version : {@code inline} par défaut (aperçu), {@code attachment} avec {@code download}. */
    @GetMapping("/{id}/documents/{documentId}/versions/{version}/file")
    public ResponseEntity<byte[]> file(@PathVariable UUID id, @PathVariable UUID documentId,
            @PathVariable int version, @RequestParam(value = "download", required = false) boolean download) {
        UUID userId = owner(id);
        return documents.file(userId, id, documentId, version)
                .map(file -> {
                    HttpHeaders headers = new HttpHeaders();
                    headers.setContentType(MediaType.parseMediaType(file.contentType()));
                    headers.setContentDisposition((download ? ContentDisposition.attachment()
                            : ContentDisposition.inline()).filename(file.fileName(), StandardCharsets.UTF_8).build());
                    headers.setCacheControl("private, no-store");
                    return new ResponseEntity<>(file.content(), headers, HttpStatus.OK);
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** Supprime un document du sujet, ses versions et ses objets. */
    @DeleteMapping("/{id}/documents/{documentId}")
    public ResponseEntity<Void> delete(@PathVariable UUID id, @PathVariable UUID documentId) {
        UUID userId = owner(id);
        return documents.delete(userId, id, documentId) ? ResponseEntity.noContent().build()
                : ResponseEntity.notFound().build();
    }

    private UUID owner(UUID workspaceId) {
        atelierAccess.requireTerminalAccess(workspaceId);
        UUID userId = currentUser.requireId();
        Workspace workspace = workspaceService.requireOwned(userId, workspaceId);
        return workspace.getUserId();
    }
}
