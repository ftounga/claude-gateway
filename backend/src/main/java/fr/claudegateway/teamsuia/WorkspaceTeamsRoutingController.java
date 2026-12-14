package fr.claudegateway.teamsuia;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.atelier.AtelierAccessService;
import fr.claudegateway.auth.CurrentUser;
import fr.claudegateway.shared.error.ErrorResponse;

/**
 * Ventiler Teams vers les sujets (F-300) — depuis le terminal du poste seulement. Droit Forge exigé ; cloisonnement
 * par le service.
 */
@RestController
@RequestMapping("/workspaces/{workspaceId}/teams-routing")
public class WorkspaceTeamsRoutingController {

    private final TeamsRoutingService service;
    private final CurrentUser currentUser;
    private final AtelierAccessService atelierAccess;

    public WorkspaceTeamsRoutingController(TeamsRoutingService service, CurrentUser currentUser,
            AtelierAccessService atelierAccess) {
        this.service = service;
        this.currentUser = currentUser;
        this.atelierAccess = atelierAccess;
    }

    /** F-300 / SF-300-01 — les propositions de ventilation d'un relevé des non lues. */
    @GetMapping("/{collectionId}")
    public TeamsRoutingService.RoutingView proposals(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("collectionId") UUID collectionId) {
        atelierAccess.requireAccess();
        return service.proposals(currentUser.requireId(), workspaceId, collectionId);
    }

    @ExceptionHandler(TeamsUiaCollectionNotFoundException.class)
    public ResponseEntity<ErrorResponse> notFound(TeamsUiaCollectionNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorResponse("not_found", ex.getMessage()));
    }

    @ExceptionHandler(TeamsUiaException.class)
    public ResponseEntity<ErrorResponse> handle(TeamsUiaException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorResponse(ex.code(), ex.getMessage()));
    }
}
