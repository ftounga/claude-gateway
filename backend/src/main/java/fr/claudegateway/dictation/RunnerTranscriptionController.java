package fr.claudegateway.dictation;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.runner.RunnerIdentity;
import fr.claudegateway.runner.RunnerTokenAuthenticator;
import fr.claudegateway.teams.meeting.stt.TranscriptionProvider.SegmentTranscript;
import fr.claudegateway.teams.meeting.stt.TranscriptionProvider.TimedSegment;
import fr.claudegateway.teams.meeting.stt.TranscriptionProviderException;
import fr.claudegateway.teams.meeting.stt.TranscriptionProviderUnavailableException;
import jakarta.servlet.http.HttpServletRequest;

/**
 * <b>La tranche d'audio d'un poste</b> (F-309 / SF-309-01), quand sa machine n'a pas de moteur de
 * transcription. Jeton runner vérifié ici (401 générique), droit du compte (403), puis relais.
 * Le corps n'est lu qu'<b>après</b> ces gardes, et jamais au-delà de la borne.
 */
@RestController
public class RunnerTranscriptionController {

    /** En-tête portant le jeton runner (jamais {@code Authorization}, D9). */
    public static final String TOKEN_HEADER = "X-Runner-Token";

    private final RunnerTokenAuthenticator authenticator;
    private final DepositedAudioService service;

    public RunnerTranscriptionController(RunnerTokenAuthenticator authenticator, DepositedAudioService service) {
        this.authenticator = authenticator;
        this.service = service;
    }

    /** Les répliques d'une tranche ; les instants sont relatifs à <b>cette</b> tranche. */
    record Reply(List<TimedSegment> segments, String language) {
    }

    @PostMapping(value = "/runner/transcription", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> transcribe(
            @RequestHeader(value = TOKEN_HEADER, required = false) String token,
            HttpServletRequest request) throws IOException {
        Optional<RunnerIdentity> identity = authenticator.authenticate(token == null ? "" : token.strip());
        if (identity.isEmpty()) {
            return refuse(HttpStatus.UNAUTHORIZED, "Jeton runner refusé.");
        }
        if (!service.isAllowed(identity.get().userId())) {
            return refuse(HttpStatus.FORBIDDEN, "Ce compte n'a pas accès à la transcription.");
        }
        if (!service.accepts(request.getContentType())) {
            return refuse(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Ce format audio n'est pas accepté.");
        }
        int max = (int) Math.min(Integer.MAX_VALUE - 16L, service.maxBytes());
        byte[] audio = request.getContentLengthLong() > max ? null : request.getInputStream().readNBytes(max + 1);
        if (audio == null || audio.length > max) {
            return refuse(HttpStatus.PAYLOAD_TOO_LARGE, "Extrait trop long pour être transcrit.");
        }
        if (audio.length == 0) {
            return refuse(HttpStatus.BAD_REQUEST, "Aucun son reçu.");
        }
        try {
            SegmentTranscript transcript = service.transcribe(audio, request.getContentType());
            return ResponseEntity.ok(new Reply(transcript.segments(), transcript.language()));
        } catch (TranscriptionProviderUnavailableException ex) {
            return refuse(HttpStatus.SERVICE_UNAVAILABLE,
                    "La transcription n'est pas configurée sur cette installation.");
        } catch (TranscriptionProviderException ex) {
            // Le message du fournisseur n'est pas relayé : il peut porter des détails d'appel.
            return refuse(HttpStatus.BAD_GATEWAY, "Le service de transcription a échoué.");
        }
    }

    private static ResponseEntity<Object> refuse(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }
}
