package fr.claudegateway.teamsuia;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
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

    /**
     * État du bouton ; {@code NO_HOST} pour un sujet sans poste. {@code hostName} (F-285 / SF-285-01) : le poste lu
     * (« Lecture de Teams sur … »).
     */
    public record StateResponse(String state, String message, String hostName, boolean deposit) {

        public StateResponse(String state, String message, String hostName) {
            this(state, message, hostName, false);
        }
    }

    /** F-303 / SF-303-01 — le bloc à déposer, et la conversation choisie après une liste « CHOOSE ». */
    public record DepositRequest(UUID messageId, Integer blockIndex, String aid, String label) {
    }

    private final TeamsUiaCollectService service;
    private final CurrentUser currentUser;
    private final AtelierAccessService atelierAccess;
    private TeamsUiaHotkeyService hotkeyService;
    private TeamsUiaDepositService depositService;

    /** F-303 / SF-303-01 : « Déposer dans Teams ». */
    @org.springframework.beans.factory.annotation.Autowired
    void setDepositService(TeamsUiaDepositService depositService) {
        this.depositService = depositService;
    }

    /** F-285 / SF-285-03 : la validation d'une carte du raccourci (même chemin que la bulle du poste). */
    @org.springframework.beans.factory.annotation.Autowired
    void setHotkeyService(TeamsUiaHotkeyService hotkeyService) {
        this.hotkeyService = hotkeyService;
    }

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
        UUID userId = currentUser.requireId();
        return availability == null
                ? new StateResponse("NO_HOST", TeamsUiaCollectService.NO_HOST, null)
                : new StateResponse(availability.state().name(), availability.message(),
                        service.hostName(userId, workspaceId),
                        availability.ready() && depositService != null
                                && depositService.available(userId, workspaceId));
    }

    /**
     * F-303 / SF-303-01 — dépose le bloc ```message dans Teams (brouillon, <b>jamais envoyé</b>) ; {@code CHOOSE} :
     * la conversation est ambiguë ou introuvable, rien n'a bougé, l'utilisateur choisit.
     */
    @PostMapping("/deposit")
    public TeamsUiaDepositService.DepositResult deposit(@PathVariable("workspaceId") UUID workspaceId,
            @org.springframework.web.bind.annotation.RequestBody DepositRequest request) {
        atelierAccess.requireAccess();
        if (request == null || request.messageId() == null || request.blockIndex() == null) {
            throw new TeamsUiaCollectionNotFoundException(TeamsUiaDepositService.NOT_FOUND);
        }
        return depositService.deposit(currentUser.requireId(), workspaceId, request.messageId(),
                request.blockIndex(), request.aid(), request.label());
    }

    @PostMapping("/collect")
    public TeamsUiaCollectService.CollectResult collect(@PathVariable("workspaceId") UUID workspaceId,
            @RequestParam(name = "all", required = false, defaultValue = "false") boolean all,
            @RequestParam(name = "scope", required = false,
                    defaultValue = TeamsUiaCollectService.SCOPE_LAST_READ) String scope) {
        atelierAccess.requireAccess();
        // F-298 : la portée ; par défaut, remonter jusqu'au dernier envoi à ce sujet (inconnue : 400).
        return service.collect(currentUser.requireId(), workspaceId, all, "sujet",
                TeamsUiaCollection.STATUS_PREVIEW, scope);
    }

    /**
     * F-299 / SF-299-01 — les conversations Teams non lues du poste du sujet, <b>sans rien ouvrir</b>, et l'annonce
     * de ce que le relevé fera ({@code POST …/collect?scope=unread}).
     */
    @GetMapping("/unread")
    public TeamsUiaCollectService.UnreadListView unread(@PathVariable("workspaceId") UUID workspaceId) {
        atelierAccess.requireAccess();
        return service.unreadList(currentUser.requireId(), workspaceId);
    }

    /** « Tout inclure » (F-285 / SF-285-01) : tous les messages visibles, sans relire Teams. */
    @PostMapping("/collections/{collectionId}/include-all")
    public TeamsUiaCollectService.CollectResult includeAll(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("collectionId") UUID collectionId) {
        atelierAccess.requireAccess();
        return service.includeAll(currentUser.requireId(), workspaceId, collectionId);
    }

    /** F-285 / SF-285-03 — les cartes du raccourci en attente de validation dans ce sujet. */
    @GetMapping("/pending")
    public java.util.List<TeamsUiaCollectService.CollectResult> pending(@PathVariable("workspaceId") UUID workspaceId) {
        atelierAccess.requireAccess();
        return service.pending(currentUser.requireId(), workspaceId);
    }

    /** F-285 / SF-285-03 — valider une carte en attente : tour (ou précision), carte rattachée au message. */
    @PostMapping("/collections/{collectionId}/validate")
    public TeamsUiaHotkeyService.PressResult validate(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("collectionId") UUID collectionId) {
        atelierAccess.requireAccess();
        return hotkeyService.validate(currentUser.requireId(), workspaceId, collectionId);
    }

    /** Annuler l'aperçu (F-285 / SF-285-01) : rien n'est consommé. */
    @DeleteMapping("/collections/{collectionId}")
    public ResponseEntity<Void> cancel(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("collectionId") UUID collectionId) {
        atelierAccess.requireAccess();
        service.cancel(currentUser.requireId(), workspaceId, collectionId);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(TeamsUiaCollectionNotFoundException.class)
    public ResponseEntity<ErrorResponse> notFound(TeamsUiaCollectionNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorResponse("not_found", ex.getMessage()));
    }

    /** F-298 : portée de lecture inconnue. */
    @ExceptionHandler(TeamsUiaCollectService.InvalidScopeException.class)
    public ResponseEntity<ErrorResponse> invalidScope(TeamsUiaCollectService.InvalidScopeException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponse("invalid_scope", ex.getMessage()));
    }

    @ExceptionHandler(TeamsUiaException.class)
    public ResponseEntity<ErrorResponse> handle(TeamsUiaException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorResponse(ex.code(), ex.getMessage()));
    }
}
