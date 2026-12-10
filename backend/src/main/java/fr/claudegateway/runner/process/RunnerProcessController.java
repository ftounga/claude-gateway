package fr.claudegateway.runner.process;

import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.runner.RunnerIdentity;
import fr.claudegateway.runner.RunnerPollController;
import fr.claudegateway.runner.RunnerTokenAuthenticator;

/**
 * <b>Le runner pousse l'instantané de ses process de fond</b> (F-293 / SF-293-01) : {@code POST /runner/processes}.
 *
 * <p>Authentification (D9 de F-38), comme la Vigie et le dépôt des mails : le jeton {@code X-Runner-Token} est
 * vérifié <b>ici</b>, jamais par un filtre ; rien n'est posé dans le contexte de sécurité. Refus en 401 générique.
 * Le compte et le poste viennent <b>du jeton seul</b> : un runner ne range que pour lui-même.</p>
 */
@RestController
public class RunnerProcessController {

    private final RunnerTokenAuthenticator authenticator;
    private final BackgroundProcessService service;

    public RunnerProcessController(RunnerTokenAuthenticator authenticator, BackgroundProcessService service) {
        this.authenticator = authenticator;
        this.service = service;
    }

    @PostMapping(value = "/runner/processes", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> report(
            @RequestHeader(value = RunnerPollController.TOKEN_HEADER, required = false) String token,
            @RequestBody(required = false) ProcessSnapshot snapshot) {
        Optional<RunnerIdentity> identity = authenticator.authenticate(token == null ? "" : token.strip());
        if (identity.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Jeton runner refusé."));
        }
        if (snapshot == null || snapshot.processes() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Instantané manquant : {\"processes\":[…]}."));
        }
        int stored = service.ingest(identity.get(), snapshot);
        return ResponseEntity.ok(Map.of("stored", stored));
    }
}
