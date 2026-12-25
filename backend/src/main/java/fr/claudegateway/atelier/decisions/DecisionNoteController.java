package fr.claudegateway.atelier.decisions;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.atelier.AtelierAccessService;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.auth.CurrentUser;

/**
 * Ce qui a été noté depuis un terminal, et dans quelle fiche (F-311 / SF-311-01). Lecture seule ; terminal d'autrui :
 * 404 ({@code requireOwned}).
 */
@RestController
@RequestMapping("/workspaces/{workspaceId}/messages/decision-notes")
public class DecisionNoteController {

    private final DecisionNoteRepository notes;
    private final WorkspaceRepository workspaces;
    private final WorkspaceService workspaceService;
    private final AtelierAccessService access;
    private final CurrentUser currentUser;

    public DecisionNoteController(DecisionNoteRepository notes, WorkspaceRepository workspaces,
            WorkspaceService workspaceService, AtelierAccessService access, CurrentUser currentUser) {
        this.notes = notes;
        this.workspaces = workspaces;
        this.workspaceService = workspaceService;
        this.access = access;
        this.currentUser = currentUser;
    }

    @GetMapping
    public List<NoteResponse> list(@PathVariable UUID workspaceId) {
        access.requireTerminalAccess(workspaceId);
        UUID userId = currentUser.requireId();
        workspaceService.requireOwned(userId, workspaceId);
        List<DecisionNote> found = notes.findTop200ByUserIdAndSourceWorkspaceIdOrderBySaidAtDescPositionAsc(userId,
                workspaceId);
        if (found.isEmpty()) {
            return List.of();
        }
        Map<UUID, String> names = workspaces.findAllIncludingArchived(userId).stream()
                .collect(Collectors.toMap(Workspace::getId, w -> w.getName() == null ? "" : w.getName()));
        return found.stream().map(n -> NoteResponse.of(n, names.getOrDefault(n.getTargetWorkspaceId(), ""))).toList();
    }

    /** Une note telle que l'écran la montre. */
    public record NoteResponse(UUID id, UUID messageId, UUID subjectId, String subject, String kind, String text,
            String oldValue, boolean doubtful, String status, String reason, List<String> staleDeliverables,
            OffsetDateTime saidAt) {

        static NoteResponse of(DecisionNote n, String subject) {
            return new NoteResponse(n.getId(), n.getMessageId(), n.getTargetWorkspaceId(), subject,
                    n.getKind().name(), n.getBody(), n.getOldValue(), n.isDoubtful(), n.getStatus().name(),
                    n.getReason(), n.getStaleDeliverables() == null ? List.of()
                            : n.getStaleDeliverables().lines().toList(), n.getSaidAt());
        }
    }
}
