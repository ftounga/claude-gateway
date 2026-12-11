package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;

import fr.claudegateway.ai.AIProviderException;

/** F-296 / SF-296-03 — le motif d'une lecture déléguée en échec, et la note jointe à la réponse. */
class ReadDelegationFailuresTest {

    private static RuntimeException refused(HttpStatus status, String type) {
        String body = type == null ? "" : "{\"type\":\"error\",\"error\":{\"type\":\"" + type + "\"}}";
        RuntimeException http = status.is4xxClientError()
                ? HttpClientErrorException.create(status, status.getReasonPhrase(), null,
                        body.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)
                : HttpServerErrorException.create(status, status.getReasonPhrase(), null,
                        body.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        return new IllegalStateException("enveloppe", new AIProviderException("Échec", http));
    }

    @Test
    void a_403_permission_error_deep_in_the_causes_is_an_access_refusal() {
        ReadDelegationFailures.Motive motive = ReadDelegationFailures.motiveOf(
                refused(HttpStatus.FORBIDDEN, "permission_error"));

        assertThat(motive.accessDenied()).isTrue();
        assertThat(motive.label()).isEqualTo("statut 403, permission_error");
    }

    @Test
    void a_404_and_a_401_are_access_refusals_too() {
        assertThat(ReadDelegationFailures.motiveOf(refused(HttpStatus.NOT_FOUND, "not_found_error")).accessDenied())
                .isTrue();
        assertThat(ReadDelegationFailures.motiveOf(refused(HttpStatus.UNAUTHORIZED, null)).accessDenied()).isTrue();
    }

    @Test
    void a_server_error_or_a_plain_exception_is_not_an_access_refusal() {
        ReadDelegationFailures.Motive server = ReadDelegationFailures.motiveOf(
                refused(HttpStatus.INTERNAL_SERVER_ERROR, "api_error"));
        assertThat(server.accessDenied()).isFalse();
        assertThat(server.label()).isEqualTo("statut 500, api_error");

        ReadDelegationFailures.Motive plain = ReadDelegationFailures.motiveOf(new IllegalStateException("x"));
        assertThat(plain.accessDenied()).isFalse();
        assertThat(plain.label()).isEqualTo("cause inconnue");
    }

    @Test
    void the_tool_message_tells_the_agent_what_to_say_first() {
        String message = ReadDelegationFailures.toolMessage("L'exploration", "claude-sonnet-5",
                new ReadDelegationFailures.Motive(true, 403, "permission_error"));

        assertThat(message).contains("claude-sonnet-5").contains("statut 403, permission_error")
                .contains("Lecture des sujets dégradée").contains("un sujet à la fois");
    }

    @Test
    void no_failure_no_note() {
        ReadDelegationFailures.Tally tally = new ReadDelegationFailures.Tally();
        tally.called();

        assertThat(ReadDelegationFailures.turnNote(tally)).isEmpty();
        assertThat(ReadDelegationFailures.turnNote(null)).isEmpty();
    }

    @Test
    void the_note_counts_failures_and_names_the_refused_model() {
        ReadDelegationFailures.Tally tally = new ReadDelegationFailures.Tally();
        for (int i = 0; i < 3; i++) {
            tally.called();
        }
        ReadDelegationFailures.Motive denied = new ReadDelegationFailures.Motive(true, 403, "permission_error");
        tally.failed("claude-sonnet-5", denied);
        tally.failed("claude-sonnet-5", denied);

        String note = ReadDelegationFailures.turnNote(tally);

        assertThat(note).contains("2 délégation(s) de lecture sur 3")
                .contains("dont 2 refusée(s) par le fournisseur (accès au modèle `claude-sonnet-5`, statut 403")
                .contains("peut être incomplète");
    }
}
