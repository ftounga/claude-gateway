package fr.claudegateway.ai.bedrock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** F-277 / SF-277-05 : un modèle surchargé passe par ses routes de secours, sans erreur visible. */
class BedrockRoutesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String GLOBAL = "eu-west-3 global.anthropic.claude-opus-5-5";
    private static final String US = "us-east-1 us.anthropic.claude-opus-5-5";
    private static final String OPUS5 = "eu-west-3 global.anthropic.claude-opus-5";
    private static final String BODY = """
            {"model":"claude-opus-5-5","output_config":{"effort":"high"},"messages":[
              {"role":"user","content":"a"},{"role":"system","content":[],"output_config":{"effort":"low"}},
              {"role":"assistant","content":"b"},{"role":"system","content":[],"output_config":{"effort":"xhigh"}},
              {"role":"user","content":"c"}]}""";

    private final Deque<Object> answers = new ArrayDeque<>();
    private final List<String> calls = new ArrayList<>();
    private final List<JsonNode> bodies = new ArrayList<>();
    private final List<String> signedFor = new ArrayList<>();
    private Instant now = Instant.parse("2026-12-17T09:06:00Z");
    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    };
    private BedrockRequestAdapter adapter = adapter(BedrockProperties.defaults());

    private BedrockRequestAdapter adapter(BedrockProperties properties) {
        return new BedrockRequestAdapter(properties, region -> (uri, headers, body) -> {
            signedFor.add(region);
            return Map.of();
        }, clock);
    }

    private ClientHttpResponse call() throws IOException {
        return adapter.intercept(new MockClientHttpRequest(HttpMethod.POST, URI.create("https://x/v1/messages")),
                BODY.getBytes(StandardCharsets.UTF_8), (request, body) -> {
                    String[] host = request.getURI().getHost().split("\\.");
                    calls.add(host[1] + " " + request.getURI().getPath().split("/")[2]);
                    bodies.add(MAPPER.readTree(body));
                    Object answer = answers.removeFirst();
                    if (answer instanceof IOException failure) {
                        throw failure;
                    }
                    return new MockClientHttpResponse("{\"message\":\"m\"}".getBytes(StandardCharsets.UTF_8),
                            (HttpStatus) answer);
                });
    }

    private int status(Object... next) throws IOException {
        calls.clear();
        bodies.clear();
        answers.clear();
        answers.addAll(List.of(next));
        int status = call().getStatusCode().value();
        assertThat(answers).isEmpty();
        return status;
    }

    private static final HttpStatus OK = HttpStatus.OK;
    private static final HttpStatus BUSY = HttpStatus.SERVICE_UNAVAILABLE;

    @Test
    void theNormalRouteServesAlone() throws IOException {
        assertThat(status(OK)).isEqualTo(200);
        assertThat(calls).containsExactly(GLOBAL);
    }

    @Test
    void anOverloadedModelIsServedByItsOtherAccessSignedForItsRegion() throws IOException {
        assertThat(status(BUSY, OK)).isEqualTo(200);
        assertThat(calls).containsExactly(GLOBAL, US);
        assertThat(signedFor).containsExactly("eu-west-3", "us-east-1");
        // Même modèle : même corps, consignes d'effort comprises.
        assertThat(bodies.get(1)).isEqualTo(bodies.get(0));
        assertThat(bodies.get(1).path("messages")).hasSize(5);
    }

    @Test
    void thenByTheStandInModelWithTheEffortInEffectAtTheRoot() throws IOException {
        assertThat(status(HttpStatus.TOO_MANY_REQUESTS, BUSY, OK)).isEqualTo(200);
        assertThat(calls).containsExactly(GLOBAL, US, OPUS5);
        JsonNode body = bodies.get(2);
        assertThat(body.path("messages")).hasSize(3);
        assertThat(body.path("output_config").path("effort").asText()).isEqualTo("xhigh");
    }

    @Test
    void theRescueRouteIsHeldThenTheNormalOneIsTriedAgain() throws IOException {
        status(BUSY, OK);
        now = now.plusSeconds(4 * 60);
        assertThat(status(OK)).isEqualTo(200);
        assertThat(calls).containsExactly(US);
        // Servir pendant la tenue ne la prolonge pas.
        now = now.plusSeconds(2 * 60);
        assertThat(status(OK)).isEqualTo(200);
        assertThat(calls).containsExactly(GLOBAL);
        assertThat(status(OK)).isEqualTo(200);
        assertThat(calls).containsExactly(GLOBAL);
    }

    @Test
    void aHeldRouteThatFailsFallsBackOnTheOthers() throws IOException {
        status(BUSY, OK);
        assertThat(status(BUSY, OK)).isEqualTo(200);
        assertThat(calls).containsExactly(US, GLOBAL);
        assertThat(status(OK)).isEqualTo(200);
        assertThat(calls).containsExactly(GLOBAL);
    }

    @Test
    void aBadRequestIsReturnedAtOnce() throws IOException {
        assertThat(status(HttpStatus.BAD_REQUEST)).isEqualTo(400);
        assertThat(calls).containsExactly(GLOBAL);
        // Sur l'autre accès au même modèle aussi : la requête est en cause, pas la route.
        assertThat(status(BUSY, HttpStatus.BAD_REQUEST)).isEqualTo(400);
        assertThat(calls).containsExactly(GLOBAL, US);
    }

    @Test
    void aForbiddenOrUnreachableRescueNeverHidesTheOriginalError() throws IOException {
        assertThat(status(BUSY, HttpStatus.FORBIDDEN, HttpStatus.BAD_REQUEST)).isEqualTo(529);
        assertThat(calls).containsExactly(GLOBAL, US, OPUS5);
        assertThat(status(BUSY, new SocketTimeoutException("x"), OK)).isEqualTo(200);
        assertThat(calls).containsExactly(GLOBAL, US, OPUS5);
    }

    @Test
    void allRoutesDownGivesTheOverloadOfTheNormalRoute() throws IOException {
        assertThat(status(BUSY, BUSY, BUSY)).isEqualTo(529);
    }

    @Test
    void anUnreachableNormalRouteKeepsItsUsualPath() {
        answers.add(new SocketTimeoutException("x"));
        assertThatThrownBy(this::call).isInstanceOf(SocketTimeoutException.class);
        assertThat(calls).containsExactly(GLOBAL);
    }

    @Test
    void withoutRoutesNothingChanges() throws IOException {
        adapter = adapter(new BedrockProperties(null, null, null, null, null, null, null, Map.of(), null, null));
        assertThat(status(BUSY)).isEqualTo(529);
        assertThat(calls).containsExactly(GLOBAL);
    }

    @Test
    void malformedRoutesAreIgnored() {
        BedrockProperties properties = new BedrockProperties(null, null, null, null, null, null, null,
                Map.of("claude-opus-5-5", List.of("", "sans-region", "@us-east-1", "p@../x", "p@us-east-1")), null, null);
        assertThat(properties.routesFor("claude-opus-5-5")).extracting(BedrockProperties.Route::profile)
                .containsExactly("global.anthropic.claude-opus-5-5", "p");
        assertThat(properties.routesFor("inconnu")).hasSize(1);
        assertThat(new BedrockProperties.Route("global.anthropic.claude-opus-5", "r").serves("claude-opus-5-5")).isFalse();
        assertThat(new BedrockProperties.Route("us.anthropic.claude-opus-5-5", "r").serves("claude-opus-5")).isFalse();
    }

    @Test
    void theEffortStaysAsIsWithoutDirective() throws IOException {
        ObjectNode body = (ObjectNode) MAPPER.readTree(
                "{\"output_config\":{\"effort\":\"high\"},\"messages\":[{\"role\":\"user\",\"content\":\"a\"}]}");
        assertThat(BedrockRequestAdapter.withoutEffortDirectives(body)).isEqualTo(body);
    }
}
