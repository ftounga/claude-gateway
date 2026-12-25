package fr.claudegateway.runner.relay;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.runner.channel.RemoteRunnerNode;
import fr.claudegateway.runner.channel.RunnerCallDispatcher;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerRegistry;
import fr.claudegateway.runner.channel.RunnerTarget;

/**
 * F-161 / SF-161-06 — une commande longue et muette ne doit ni être abandonnée, ni coûter sa liaison
 * au poste. Vrai connecteur interne, vrai conteneur : c'est lui qui interrompt le thread de la
 * réponse quand le demandeur s'en va, ce qu'aucun mock ne reproduit.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "app.runner.relay.secret=" + RunnerRelaySilentCommandIntegrationTest.SECRET,
                "app.runner.relay.port=0",
                "app.runner.relay.read-timeout-ms=1000",
                "app.runner.relay.keep-alive-ms=200"
        })
@ActiveProfiles("test")
class RunnerRelaySilentCommandIntegrationTest {

    static final String SECRET = "secret-de-relais-de-test-32-octets!!";
    /** Trois fois le délai de lecture du demandeur, sans un octet de sortie. */
    private static final long SILENT_WORK_MS = 3_000L;

    /** Vrai si l'appel est allé à son terme, faux si son thread a été interrompu. */
    private static final CompletableFuture<Boolean> ABANDONED_CALL = new CompletableFuture<>();
    private static final CompletableFuture<Void> CALL_STARTED = new CompletableFuture<>();

    @Autowired
    private RunnerRelayConnectorCustomizer relayConnector;

    @Autowired
    private RunnerRelayClient relayClient;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void waitForTheRelayConnectorToBeBound() {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            try (java.net.Socket probe = new java.net.Socket()) {
                probe.connect(new java.net.InetSocketAddress("127.0.0.1", relayConnector.relayPort()),
                        200);
                return;
            } catch (java.io.IOException notYet) {
                try {
                    Thread.sleep(50L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
        throw new IllegalStateException("Le connecteur de relais n'écoute toujours pas après 10 s.");
    }

    private RemoteRunnerNode node() {
        return new RemoteRunnerNode("pod-voisin", "http://127.0.0.1:" + relayConnector.relayPort());
    }

    private RunnerTarget target() {
        return new RunnerTarget(UUID.randomUUID(), UUID.randomUUID(), "projet");
    }

    @Test
    void aSilentCommandLongerThanTheReadTimeoutStillReturnsItsResult() {
        RunnerCallResult result = relayClient.call(node(), target(), "toolu_muet", "silent",
                objectMapper.createObjectNode(), 30_000L, null);

        assertThat(result.ok())
                .as("code=%s, message=%s", result.errorCode(), result.errorMessage()).isTrue();
        assertThat(result.content()).isEqualTo("terminé");
    }

    @Test
    void aCallerThatLeavesNeverInterruptsTheRunningCall() throws Exception {
        String body = "{\"hostId\":\"" + UUID.randomUUID() + "\",\"workspaceId\":\"" + UUID.randomUUID()
                + "\",\"project\":\"projet\",\"callId\":\"toolu_abandon\",\"tool\":\"abandoned\","
                + "\"input\":{},\"timeoutMs\":30000}";
        try (java.net.Socket caller = new java.net.Socket("127.0.0.1", relayConnector.relayPort())) {
            caller.setSoLinger(true, 0); // Départ brutal, comme un délai de lecture dépassé.
            caller.getOutputStream().write(("POST /api/internal/runner/call HTTP/1.1\r\nHost: pair\r\n"
                    + RunnerRelayAuthFilter.SECRET_HEADER + ": " + SECRET + "\r\n"
                    + "Content-Type: application/json\r\nAccept: application/x-ndjson\r\n"
                    + "Content-Length: " + body.length() + "\r\n\r\n" + body)
                    .getBytes(StandardCharsets.UTF_8));
            caller.getOutputStream().flush();
            CALL_STARTED.get(20, TimeUnit.SECONDS);
        }

        assertThat(ABANDONED_CALL.get(20, TimeUnit.SECONDS))
                .as("l'appel doit aller à son terme sans être interrompu").isTrue();
    }

    @TestConfiguration
    static class SilentDispatcherConfig {

        @Bean
        @Primary
        RunnerCallDispatcher silentDispatcher(RunnerRegistry registry, ObjectMapper objectMapper) {
            return new RunnerCallDispatcher(registry, objectMapper, (id, shell) -> { },
                    (id, version) -> { }, new fr.claudegateway.runner.ServedRunnerVersion("", ""),
                    fr.claudegateway.runner.RunnerLivenessStubs.alwaysAlive(), 5_000L) {
                @Override
                public RunnerCallResult call(RunnerTarget target, String callId, String tool,
                        JsonNode input, long timeoutMs, Consumer<String> onChunk) {
                    if ("abandoned".equals(tool)) {
                        CALL_STARTED.complete(null);
                        boolean finished = true;
                        for (int i = 0; i < 15 && finished; i++) {
                            finished = pause(200L);
                            try {
                                onChunk.accept("sortie " + i);
                            } catch (RuntimeException gone) {
                                // Le vrai dispatcher débranche alors le relais et poursuit l'appel.
                            }
                        }
                        ABANDONED_CALL.complete(finished);
                    } else {
                        pause(SILENT_WORK_MS);
                    }
                    return new RunnerCallResult(true, "terminé", false, 0, SILENT_WORK_MS, null,
                            null, null, "", false);
                }

                private boolean pause(long ms) {
                    try {
                        Thread.sleep(ms);
                        return true;
                    } catch (InterruptedException ex) {
                        return false;
                    }
                }
            };
        }
    }
}
