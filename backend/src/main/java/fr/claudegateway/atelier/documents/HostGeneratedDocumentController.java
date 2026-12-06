package fr.claudegateway.atelier.documents;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.auth.CurrentUser;

/**
 * <b>L'onglet Documents d'un poste ou d'un client</b> (F-281 / SF-281-03) : les documents générés de tous ses sujets,
 * dans un espace — {@code FORGE} (terminaux du poste) ou {@code VIGIE} (terminal Teams du client), la règle des pages
 * et des présentations. Lecture seule : versions, fichier et suppression restent sous le sujet
 * ({@link GeneratedDocumentController}), avec le {@code workspaceId} rendu ici.
 *
 * <p>Préfixe {@code /generated-documents} (comme {@code /generated-images}) : rien à voir avec {@code /documents}
 * (F-85, dépôts de l'utilisateur). Isolation : l'utilisateur vient du JWT, jamais d'un paramètre.</p>
 */
@RestController
@RequestMapping("/generated-documents")
public class HostGeneratedDocumentController {

    private static final String FORGE = "FORGE";
    private static final String VIGIE = "VIGIE";

    private final GeneratedDocumentService documents;
    private final CurrentUser currentUser;

    public HostGeneratedDocumentController(GeneratedDocumentService documents, CurrentUser currentUser) {
        this.documents = documents;
        this.currentUser = currentUser;
    }

    /** Un document de l'onglet : celui de la liste par sujet, plus le sujet qui le porte. */
    public record HostDocumentResponse(UUID id, GeneratedDocumentKind kind, String title, String fileName,
            UUID sourcePageId, int currentVersion, long versionCount, long sizeBytes, OffsetDateTime createdAt,
            OffsetDateTime updatedAt, UUID workspaceId, String workspaceName) {

        static HostDocumentResponse of(GeneratedDocumentService.HostListed entry) {
            GeneratedDocument d = entry.listed().document();
            return new HostDocumentResponse(d.getId(), d.getKind(), d.getTitle(), d.getFileName(), d.getSourcePageId(),
                    d.getCurrentVersion(), entry.listed().versionCount(), entry.listed().sizeBytes(), d.getCreatedAt(),
                    d.getUpdatedAt(), entry.workspaceId(), entry.workspaceName());
        }
    }

    /** Les documents des sujets de ce poste du compte, dans l'espace demandé, le plus récent d'abord. */
    @GetMapping
    public ResponseEntity<List<HostDocumentResponse>> list(@RequestParam UUID hostId, @RequestParam String space) {
        String wanted = space == null ? "" : space.trim().toUpperCase(Locale.ROOT);
        if (!FORGE.equals(wanted) && !VIGIE.equals(wanted)) {
            return ResponseEntity.badRequest().build();
        }
        UUID userId = currentUser.requireId();
        return ResponseEntity.ok(documents.listForHost(userId, hostId, VIGIE.equals(wanted)).stream()
                .map(HostDocumentResponse::of).toList());
    }
}
