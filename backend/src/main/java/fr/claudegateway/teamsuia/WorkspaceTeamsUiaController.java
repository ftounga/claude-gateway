package fr.claudegateway.teamsuia;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.atelier.AtelierAccessService;
import fr.claudegateway.auth.CurrentUser;
import fr.claudegateway.shared.error.ErrorResponse;

/**
 * Le bouton « Teams » du sujet (F-283 / SF-283-03). Droit Forge exigé ; cloisonnement par le service.
 */
@RestController
@RequestMapping("/workspaces/{workspaceId}/teams-uia")
public class WorkspaceTeamsUiaController {

    /** État du bouton ; {@code NO_HOST} pour un sujet sans poste. */
    public record StateResponse(String state, String message) {
    }

    private final TeamsUiaCollectService service;
    private final CurrentUser currentUser;
    private final AtelierAccessService atelierAccess;

    public WorkspaceTeamsUiaController(TeamsUiaCollectService service, CurrentUser currentUser,
            AtelierAccessService atelierAccess) {
        this.service = service;
        this.currentUser = currentUser;
        this.atelierAccess = atelierAccess;
    }

    @GetMapping
    public StateResponse state(@PathVariable("workspaceId") UUID workspaceId) {
        atelierAccess.requireAccess();
        TeamsUiaService.Availability availability = service.availability(currentUser.requireId(), workspaceId);
        return availability == null
                ? new StateResponse("NO_HOST", TeamsUiaCollectService.NO_HOST)
                : new StateResponse(availability.state().name(), availability.message());
    }

    @PostMapping("/collect")
    public TeamsUiaCollectService.CollectResult collect(@PathVariable("workspaceId") UUID workspaceId,
            @RequestParam(name = "all", required = false, defaultValue = "false") boolean all) {
        atelierAccess.requireAccess();
        return service.collect(currentUser.requireId(), workspaceId, all, "sujet");
    }

    @ExceptionHandler(TeamsUiaException.class)
    public ResponseEntity<ErrorResponse> handle(TeamsUiaException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorResponse(ex.code(), ex.getMessage()));
    }
}
