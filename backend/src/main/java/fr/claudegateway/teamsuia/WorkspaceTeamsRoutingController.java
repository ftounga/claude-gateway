package fr.claudegateway.teamsuia;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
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

    /** SF-300-02 — corps de la décision. */
    public record DecideRequest(List<TeamsRoutingService.Choice> choices) {
    }

    /** SF-300-02 — corps du réglage. */
    public record SettingsRequest(boolean direct, boolean autoProcess) {
    }

    private final TeamsRoutingService service;
    private final CurrentUser currentUser;
    private final AtelierAccessService atelierAccess;
    private final TeamsRoutingProcessor processor;

    public WorkspaceTeamsRoutingController(TeamsRoutingService service, CurrentUser currentUser,
            AtelierAccessService atelierAccess, TeamsRoutingProcessor processor) {
        this.processor = processor;
        this.service = service;
        this.currentUser = currentUser;
        this.atelierAccess = atelierAccess;
    }

    /** F-300 / SF-300-02 — le mode de ventilation du poste. */
    @GetMapping("/settings")
    public TeamsRoutingService.SettingsView settings(@PathVariable("workspaceId") UUID workspaceId) {
        atelierAccess.requireAccess();
        return service.settings(currentUser.requireId(), workspaceId);
    }

    @PutMapping("/settings")
    public TeamsRoutingService.SettingsView updateSettings(@PathVariable("workspaceId") UUID workspaceId,
            @RequestBody SettingsRequest body) {
        atelierAccess.requireAccess();
        return service.updateSettings(currentUser.requireId(), workspaceId, body.direct(), body.autoProcess());
    }

    /** F-300 / SF-300-01 — les propositions de ventilation d'un relevé des non lues. */
    @GetMapping("/{collectionId}")
    public TeamsRoutingService.RoutingView proposals(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("collectionId") UUID collectionId) {
        atelierAccess.requireAccess();
        return service.proposals(currentUser.requireId(), workspaceId, collectionId);
    }

    /** F-300 / SF-300-02 — valider / corriger / laisser à ranger, et déposer dans les sujets. */
    @PostMapping("/{collectionId}/decide")
    public TeamsRoutingService.RoutingView decide(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("collectionId") UUID collectionId, @RequestBody DecideRequest body) {
        atelierAccess.requireAccess();
        UUID userId = currentUser.requireId();
        TeamsRoutingService.RoutingView view = service.decide(userId, workspaceId, collectionId,
                body == null ? null : body.choices());
        processor.afterDeposit(userId, workspaceId, collectionId); // SF-300-04 : seulement si « enchaîné »
        return view;
    }

    /** F-300 / SF-300-02 — ventilation directe (mode direct du poste). */
    @PostMapping("/{collectionId}/direct")
    public TeamsRoutingService.RoutingView direct(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("collectionId") UUID collectionId) {
        atelierAccess.requireAccess();
        UUID userId = currentUser.requireId();
        TeamsRoutingService.RoutingView view = service.direct(userId, workspaceId, collectionId);
        processor.afterDeposit(userId, workspaceId, collectionId);
        return view;
    }

    /** F-300 / SF-300-04 — traiter les cartes en attente, un sous-agent par sujet, en parallèle (asynchrone). */
    @PostMapping("/{collectionId}/process")
    public ResponseEntity<TeamsRoutingProcessor.ProcessView> process(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("collectionId") UUID collectionId) {
        atelierAccess.requireAccess();
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(processor.start(currentUser.requireId(), workspaceId, collectionId));
    }

    /** F-300 / SF-300-04 — l'état du traitement (pour l'écran). */
    @GetMapping("/{collectionId}/process")
    public TeamsRoutingProcessor.ProcessView processStatus(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("collectionId") UUID collectionId) {
        atelierAccess.requireAccess();
        return processor.status(currentUser.requireId(), workspaceId, collectionId);
    }

    @ExceptionHandler(TeamsUiaCollectionNotFoundException.class)
    public ResponseEntity<ErrorResponse> notFound(TeamsUiaCollectionNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorResponse("not_found", ex.getMessage()));
    }

    @ExceptionHandler(TeamsRoutingService.InvalidChoiceException.class)
    public ResponseEntity<ErrorResponse> invalid(TeamsRoutingService.InvalidChoiceException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponse(ex.code(), ex.getMessage()));
    }

    @ExceptionHandler(TeamsUiaException.class)
    public ResponseEntity<ErrorResponse> handle(TeamsUiaException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorResponse(ex.code(), ex.getMessage()));
    }
}
