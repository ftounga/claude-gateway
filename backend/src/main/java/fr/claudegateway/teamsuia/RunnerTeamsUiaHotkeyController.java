package fr.claudegateway.teamsuia;

import java.util.Optional;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.runner.RunnerIdentity;
import fr.claudegateway.runner.RunnerPollController;
import fr.claudegateway.runner.RunnerTokenAuthenticator;

/**
 * Le raccourci Teams vu du runner (F-283 / SF-283-04), jeton du poste ({@code X-Runner-Token}, vérifié ici, rien
 * dans le SecurityContext) : lire le réglage au démarrage, signaler un appui. Le poste et le compte viennent du
 * jeton, jamais du corps.
 */
@RestController
public class RunnerTeamsUiaHotkeyController {

    private final RunnerTokenAuthenticator authenticator;
    private final TeamsUiaHotkeyService service;

    public RunnerTeamsUiaHotkeyController(RunnerTokenAuthenticator authenticator, TeamsUiaHotkeyService service) {
        this.authenticator = authenticator;
        this.service = service;
    }

    @GetMapping("/runner/teams-uia/hotkey")
    public ResponseEntity<?> config(
            @RequestHeader(value = RunnerPollController.TOKEN_HEADER, required = false) String token) {
        Optional<RunnerIdentity> identity = authenticator.authenticate(token == null ? null : token.strip());
        if (identity.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(service.runnerConfig(identity.get().userId(), identity.get().hostId()));
    }

    @PostMapping("/runner/teams-uia/hotkey")
    public ResponseEntity<?> press(
            @RequestHeader(value = RunnerPollController.TOKEN_HEADER, required = false) String token) {
        Optional<RunnerIdentity> identity = authenticator.authenticate(token == null ? null : token.strip());
        if (identity.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(service.press(identity.get().userId(), identity.get().hostId()));
    }

    /**
     * F-285 / SF-285-03 — « Valider » dans la bulle du poste : la carte doit être du compte du jeton et d'un sujet de
     * ce poste (404 sinon) ; déjà envoyée ou écartée : 409.
     */
    @PostMapping("/runner/teams-uia/collections/{collectionId}/validate")
    public ResponseEntity<?> validate(
            @RequestHeader(value = RunnerPollController.TOKEN_HEADER, required = false) String token,
            @PathVariable("collectionId") UUID collectionId) {
        Optional<RunnerIdentity> identity = authenticator.authenticate(token == null ? null : token.strip());
        if (identity.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(service.validateFromHost(identity.get().userId(), identity.get().hostId(),
                collectionId));
    }

    @ExceptionHandler(TeamsUiaCollectionNotFoundException.class)
    public ResponseEntity<TeamsUiaHotkeyService.PressResult> notFound(TeamsUiaCollectionNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new TeamsUiaHotkeyService.PressResult(false,
                ex.getMessage()));
    }

    @ExceptionHandler(TeamsUiaException.class)
    public ResponseEntity<TeamsUiaHotkeyService.PressResult> closed(TeamsUiaException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new TeamsUiaHotkeyService.PressResult(false,
                ex.getMessage()));
    }
}
