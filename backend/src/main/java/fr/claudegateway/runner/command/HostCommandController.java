package fr.claudegateway.runner.command;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import fr.claudegateway.atelier.AtelierAccessService;
import fr.claudegateway.auth.CurrentUser;
import fr.claudegateway.shared.error.ErrorResponse;

/**
 * API de la <b>file de commandes du poste</b> (F-284 / SF-284-02), JWT de l'application : déposer une
 * commande, la lire (statut, sortie, code), lister celles du poste, et les gestes humains — approuver,
 * refuser, annuler. Droit Forge exigé ; cloisonnement {@code user_id} porté par le service (jamais un
 * {@code user_id} de paramètre). Le serveur MCP (jetons d'IA) n'atteint pas ces routes : il est servi par
 * sa propre chaîne de sécurité ({@code /mcp}).
 */
@RestController
@RequestMapping("/runner-hosts/{hostId}/commands")
public class HostCommandController {

    /** Attente maximale d'un {@code GET ?wait=} (s), pour un script qui veut la sortie sans boucler. */
    static final int MAX_WAIT_SECONDS = 50;

    private final HostCommandService service;
    private final CurrentUser currentUser;
    private final AtelierAccessService atelierAccess;

    public HostCommandController(HostCommandService service, CurrentUser currentUser,
            AtelierAccessService atelierAccess) {
        this.service = service;
        this.currentUser = currentUser;
        this.atelierAccess = atelierAccess;
    }

    /** Corps d'un dépôt. Délais en secondes. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SubmitRequest(String command, String shell, UUID projectId, Integer timeoutSeconds,
            Integer queueTimeoutSeconds, String clientLabel) {
    }

    /** Une commande, telle que l'API la rend. */
    public record HostCommandResponse(UUID id, UUID hostId, UUID projectId, String origin, String clientLabel,
            String command, String shell, String status, String notice, Integer exitCode, Long durationMs,
            String output, boolean outputTruncated, String errorCode, String errorMessage,
            OffsetDateTime createdAt, OffsetDateTime expiresAt, OffsetDateTime startedAt,
            OffsetDateTime finishedAt) {

        static HostCommandResponse of(HostCommand c, boolean withOutput) {
            return new HostCommandResponse(c.getId(), c.getHostId(), c.getWorkspaceId(), c.getOrigin().name(),
                    c.getClientLabel(), c.getCommand(), c.getShell(), c.getStatus().name(), c.getNotice(),
                    c.getExitCode(), c.getDurationMs(), withOutput ? c.getOutput() : null, c.isOutputTruncated(),
                    c.getErrorCode(), c.getErrorMessage(), c.getCreatedAt(), c.getExpiresAt(), c.getStartedAt(),
                    c.getFinishedAt());
        }
    }

    @PostMapping
    public ResponseEntity<HostCommandResponse> submit(@PathVariable("hostId") UUID hostId,
            @RequestBody SubmitRequest request) {
        atelierAccess.requireAccess();
        if (request == null) {
            throw new HostCommandException(HttpStatus.BAD_REQUEST, "Corps de requête manquant.");
        }
        HostCommand created = service.submit(new HostCommandService.Submission(currentUser.requireId(), hostId,
                request.projectId(), request.command(), request.shell(), seconds(request.timeoutSeconds()),
                seconds(request.queueTimeoutSeconds()), HostCommandOrigin.REST, request.clientLabel()));
        return ResponseEntity.status(HttpStatus.CREATED).body(HostCommandResponse.of(created, true));
    }

    /** Les 20 dernières commandes du poste, sans leur sortie. */
    @GetMapping
    public List<HostCommandResponse> list(@PathVariable("hostId") UUID hostId) {
        atelierAccess.requireAccess();
        return service.list(currentUser.requireId(), hostId).stream()
                .map(c -> HostCommandResponse.of(c, false)).toList();
    }

    /**
     * Une commande, sortie comprise. {@code wait} (0 à 50 s) : attendre qu'elle ait fini, ou qu'elle ne
     * puisse plus avancer sans un humain, avant de répondre.
     */
    @GetMapping("/{id}")
    public HostCommandResponse get(@PathVariable("hostId") UUID hostId, @PathVariable("id") UUID id,
            @RequestParam(name = "wait", required = false, defaultValue = "0") int waitSeconds) {
        atelierAccess.requireAccess();
        UUID userId = currentUser.requireId();
        service.require(userId, hostId, id);
        int wait = Math.max(0, Math.min(MAX_WAIT_SECONDS, waitSeconds));
        HostCommand command = wait == 0 ? service.require(userId, hostId, id)
                : service.await(userId, id, wait * 1000L).orElseGet(() -> service.require(userId, hostId, id));
        return HostCommandResponse.of(command, true);
    }

    @PostMapping("/{id}/approve")
    public HostCommandResponse approve(@PathVariable("hostId") UUID hostId, @PathVariable("id") UUID id) {
        atelierAccess.requireAccess();
        return HostCommandResponse.of(service.approve(currentUser.requireId(), hostId, id), false);
    }

    @PostMapping("/{id}/deny")
    public HostCommandResponse deny(@PathVariable("hostId") UUID hostId, @PathVariable("id") UUID id) {
        atelierAccess.requireAccess();
        return HostCommandResponse.of(service.deny(currentUser.requireId(), hostId, id), false);
    }

    @PostMapping("/{id}/cancel")
    public HostCommandResponse cancel(@PathVariable("hostId") UUID hostId, @PathVariable("id") UUID id) {
        atelierAccess.requireAccess();
        return HostCommandResponse.of(service.cancel(currentUser.requireId(), hostId, id), false);
    }

    @ExceptionHandler(HostCommandException.class)
    public ResponseEntity<ErrorResponse> handle(HostCommandException ex) {
        String code = switch (ex.status()) {
            case NOT_FOUND -> "not_found";
            case CONFLICT -> "conflict";
            default -> "invalid_input";
        };
        return ResponseEntity.status(ex.status()).body(new ErrorResponse(code, ex.getMessage()));
    }

    private static Long seconds(Integer value) {
        return value == null ? null : value * 1000L;
    }
}
