package fr.claudegateway.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.JsonNode;

import fr.claudegateway.ai.AIProviderException;
import fr.claudegateway.ai.AnthropicProperties;

/**
 * Vérifie la traduction de la réponse du fournisseur en {@link AgentTurn} (F-28 / SF-28-18) : le
 * plafond de sortie employé est celui de l'<b>agent</b>, et un tour <b>coupé</b> au plafond est
 * reconnu comme tel au lieu d'être confondu avec un tour terminé.
 */
class AnthropicAgentProviderTest {

    private static final String URL = "https://api.anthropic.com/v1/messages";

    private MockRestServiceServer server;
    private AnthropicAgentProvider provider;
    /** Attentes réellement demandées par la boucle de réessai (SF-39-11), en millisecondes. */
    private final List<Long> waits = new ArrayList<>();

    private void build(Integer agentMaxTokens) {
        build(agentMaxTokens, 3);
    }

    private void build(Integer agentMaxTokens, Integer agentMaxAttempts) {
        AnthropicProperties properties = new AnthropicProperties(
                "sk-ant-test-key", "https://api.anthropic.com", "2023-06-01",
                null, null, 4096, agentMaxTokens, Duration.ofSeconds(5), Duration.ofSeconds(5),
                agentMaxAttempts);
        RestClient.Builder builder = RestClient.builder();
        // La fabrique du serveur simulé doit rester en place : d'où le `null` (SF-39-11).
        server = MockRestServiceServer.bindTo(builder).build();
        provider = new AnthropicAgentProvider(properties, builder, null, waits::add);
    }

    /** Fournisseur aux capacités d'API choisies (F-172). */
    private void buildWith(AgentApiFeaturesProperties features) {
        AnthropicProperties properties = new AnthropicProperties(
                "sk-ant-test-key", "https://api.anthropic.com", "2023-06-01",
                null, null, 4096, null, Duration.ofSeconds(5), Duration.ofSeconds(5), 3);
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        provider = new AnthropicAgentProvider(properties, features, builder, null, waits::add);
    }

    private AgentTurn callModel(String model) {
        return provider.nextTurn(new AgentTurnRequest(model, "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null));
    }

    private AgentTurn call() {
        return provider.nextTurn(new AgentTurnRequest("claude-model", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null));
    }

    private void respondWith(String stopReason, String content) {
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"content": %s, "stop_reason": "%s",
                         "usage": {"input_tokens": 10, "output_tokens": 20}}
                        """.formatted(content, stopReason), MediaType.APPLICATION_JSON));
    }

    @Test
    void marksTurnAsTruncatedWhenTheProviderHitTheOutputCap() {
        build(null);
        // Réponse réellement observée dans ce cas : la phrase d'intention est là, le `tool_use`
        // annoncé n'a jamais été émis.
        respondWith("max_tokens", """
                [{"type": "text", "text": "Je vais créer ce fichier."}]""");

        AgentTurn turn = call();

        assertThat(turn.truncated()).isTrue();
        assertThat(turn.finished()).isTrue();
        server.verify();
    }

    // ------------------------------------------------- F-172 / SF-172-01 : refus visible

    @Test
    void recognisesARefusalAndDropsThePartialOutput() {
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"model": "claude-opus-5-5",
                 "content": [{"type": "text", "text": "Voici l'exploit"},
                             {"type": "tool_use", "id": "tu_1", "name": "run", "input": {}}],
                 "stop_reason": "refusal",
                 "stop_details": {"type": "refusal", "category": "cyber", "explanation": "x"},
                 "usage": {"input_tokens": 10, "output_tokens": 20}}
                """, MediaType.APPLICATION_JSON));

        AgentTurn turn = call();

        assertThat(turn.refused()).isTrue();
        assertThat(turn.refusalCategory()).isEqualTo("cyber");
        assertThat(turn.finished()).isTrue();
        assertThat(turn.truncated()).isFalse();
        assertThat(turn.text()).isEmpty();
        assertThat(turn.toolCalls()).isEmpty();
        // La partie produite est facturée : elle reste comptée.
        assertThat(turn.inputTokens()).isEqualTo(10);
        assertThat(turn.outputTokens()).isEqualTo(20);
    }

    @Test
    void recognisesARefusalWithoutStopDetails() {
        build(null);
        respondWith("refusal", "[]");

        AgentTurn turn = call();

        assertThat(turn.refused()).isTrue();
        assertThat(turn.refusalCategory()).isNull();
    }

    @Test
    void normalTurnsAreNotRefused() {
        build(null);
        respondWith("end_turn", """
                [{"type": "text", "text": "Voilà."}]""");

        assertThat(call().refused()).isFalse();
    }

    @Test
    void recognisesARefusalArrivingMidStream() {
        build(null);
        String sse = String.join("\n",
                "data: {\"type\":\"message_start\",\"message\":{\"model\":\"claude-opus-5-5\","
                        + "\"usage\":{\"input_tokens\":10,\"output_tokens\":1}}}",
                "",
                "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":"
                        + "{\"type\":\"text\",\"text\":\"\"}}",
                "",
                "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":"
                        + "{\"type\":\"text_delta\",\"text\":\"Début\"}}",
                "",
                "data: {\"type\":\"content_block_stop\",\"index\":0}",
                "",
                "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"refusal\","
                        + "\"stop_details\":{\"type\":\"refusal\",\"category\":\"bio\"}},"
                        + "\"usage\":{\"output_tokens\":7}}",
                "",
                "data: {\"type\":\"message_stop\"}",
                "");
        server.expect(requestTo(URL)).andRespond(withSuccess(sse, MediaType.TEXT_EVENT_STREAM));

        AgentTurn turn = provider.nextTurn(new AgentTurnRequest("claude-model", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null), piece -> { });

        assertThat(turn.refused()).isTrue();
        assertThat(turn.refusalCategory()).isEqualTo("bio");
        assertThat(turn.text()).isEmpty();
        assertThat(turn.outputTokens()).isEqualTo(7);
    }

    // ------------------------------------------------- F-172 / SF-172-08 : relance sur refus non replié

    /** Refus d'Opus 5.5 tel qu'observé en prod : aucun repli serveur, catégorie choisie. */
    private static String refusal(String category, String recommended, String extraContent) {
        return """
                {"model": "claude-opus-5-5", "content": [%s], "stop_reason": "refusal",
                 "stop_details": {"type": "refusal", "category": "%s", "recommended_model": %s},
                 "usage": {"input_tokens": 100, "output_tokens": 0}}
                """.formatted(extraContent, category, recommended == null ? "null" : "\"" + recommended + "\"");
    }

    private static final String SERVED = """
            {"model": "%s", "content": [{"type": "text", "text": "Règle WAF prête."}],
             "stop_reason": "end_turn", "usage": {"input_tokens": 120, "output_tokens": 30}}
            """;

    private AgentTurn callOpusWithEffortDirective() {
        return provider.nextTurn(new AgentTurnRequest("claude-opus-5-5", "consigne",
                List.of(AgentMessage.userText("configure le waf"), AgentMessage.effort("xhigh")), List.of(), null,
                new AgentReasoning(true, "high")));
    }

    @Test
    void anUnreplayedCyberRefusalIsRetriedOnTheRecommendedModel() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL)).andExpect(jsonPath("$.model").value("claude-opus-5-5"))
                .andRespond(withSuccess(refusal("cyber", "claude-opus-5", ""), MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.model").value("claude-opus-5"))
                .andRespond(withSuccess(SERVED.formatted("claude-opus-5"), MediaType.APPLICATION_JSON));

        AgentTurn turn = callModel("claude-opus-5-5");

        server.verify();
        assertThat(turn.refused()).isFalse();
        assertThat(turn.text()).isEqualTo("Règle WAF prête.");
        assertThat(turn.servedModel()).isEqualTo("claude-opus-5");
        // La tentative refusée reste comptée, à son modèle ; la relance au sien.
        assertThat(turn.inputTokens()).isEqualTo(220);
        assertThat(turn.outputTokens()).isEqualTo(30);
        assertThat(turn.usageByModel()).extracting(AgentTurn.ModelUsage::model)
                .containsExactly("claude-opus-5-5", "claude-opus-5");
    }

    @Test
    void withoutRecommendationTheRetryGoesToTheConfiguredModelRebuiltForIt() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.fallbacks").value("default"))
                .andRespond(withSuccess(refusal("cyber", null, ""), MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.model").value("claude-opus-4-8"))
                // Requête reconstruite pour la cible : ni repli, ni notes de progression, ni liaison.
                .andExpect(jsonPath("$.fallbacks").doesNotExist())
                .andExpect(jsonPath("$.thinking.type").value("adaptive"))
                .andExpect(jsonPath("$.thinking.display").doesNotExist())
                .andExpect(jsonPath("$.thinking.block_binding").doesNotExist())
                // Opus 4.8 ne connaît pas l'effort par message : l'effort effectif passe à la racine.
                .andExpect(jsonPath("$.output_config.effort").value("xhigh"))
                .andExpect(jsonPath("$.messages.length()").value(1))
                .andExpect(request -> assertThat(String.valueOf(request.getHeaders().getFirst("anthropic-beta")))
                        .doesNotContain("server-side-fallback")
                        .doesNotContain("mid-conversation-output-config"))
                .andRespond(withSuccess(SERVED.formatted("claude-opus-4-8"), MediaType.APPLICATION_JSON));

        AgentTurn turn = callOpusWithEffortDirective();

        server.verify();
        assertThat(turn.refused()).isFalse();
        assertThat(turn.servedModel()).isEqualTo("claude-opus-4-8");
    }

    @Test
    void aRetryThatIsRefusedTooReturnsTheOriginalRefusal() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL)).andRespond(withSuccess(refusal("cyber", null, ""), MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"model": "claude-opus-4-8", "content": [], "stop_reason": "refusal",
                 "stop_details": {"type": "refusal", "category": "general_harms"},
                 "usage": {"input_tokens": 5, "output_tokens": 0}}
                """, MediaType.APPLICATION_JSON));

        AgentTurn turn = callModel("claude-opus-5-5");

        server.verify();
        assertThat(turn.refused()).isTrue();
        assertThat(turn.refusalCategory()).isEqualTo("cyber");
        assertThat(turn.inputTokens()).isEqualTo(100);
        assertThat(turn.servedModel()).isEqualTo("claude-opus-5-5");
    }

    @Test
    void aRetryThatFailsReturnsTheOriginalRefusal() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL)).andRespond(withSuccess(refusal("cyber", null, ""), MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatusCode.valueOf(400))
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"x\"}}"));

        AgentTurn turn = callModel("claude-opus-5-5");

        server.verify();
        assertThat(turn.refused()).isTrue();
        assertThat(turn.refusalCategory()).isEqualTo("cyber");
    }

    @Test
    void aBioRefusalIsNotRetried() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andRespond(withSuccess(refusal("bio", "claude-opus-4-8", ""), MediaType.APPLICATION_JSON));

        AgentTurn turn = callModel("claude-opus-5-5");

        server.verify();
        assertThat(turn.refused()).isTrue();
        assertThat(turn.refusalCategory()).isEqualTo("bio");
    }

    @Test
    void theRefusalRetryKillSwitchLeavesTheRefusal() {
        buildWith(new AgentApiFeaturesProperties(null, null, null, null, null, null, null, null, null, null, null,
                false, null, null, null));
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andRespond(withSuccess(refusal("cyber", null, ""), MediaType.APPLICATION_JSON));

        AgentTurn turn = callModel("claude-opus-5-5");

        server.verify();
        assertThat(turn.refused()).isTrue();
    }

    @Test
    void aRefusalAfterAServerFallbackIsNotRetried() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(ExpectedCount.once(), requestTo(URL)).andRespond(withSuccess(refusal("cyber", null,
                "{\"type\": \"fallback\", \"from\": {\"model\": \"claude-opus-5-5\"}, "
                        + "\"to\": {\"model\": \"claude-opus-4-8\"}}"), MediaType.APPLICATION_JSON));

        AgentTurn turn = callModel("claude-opus-5-5");

        server.verify();
        assertThat(turn.refused()).isTrue();
    }

    @Test
    void anUnlistedModelIsNeverRetried() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andRespond(withSuccess(refusal("cyber", null, ""), MediaType.APPLICATION_JSON));

        assertThat(callModel("claude-sonnet-5").refused()).isTrue();
        server.verify();
    }

    @Test
    void aStreamedCyberRefusalIsRetriedOnTheStreamToo() {
        buildWith(AgentApiFeaturesProperties.defaults());
        String refusedSse = String.join("\n",
                "data: {\"type\":\"message_start\",\"message\":{\"model\":\"claude-opus-5-5\","
                        + "\"usage\":{\"input_tokens\":100,\"output_tokens\":0}}}",
                "",
                "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"refusal\","
                        + "\"stop_details\":{\"type\":\"refusal\",\"category\":\"cyber\","
                        + "\"recommended_model\":null}},\"usage\":{\"output_tokens\":0}}",
                "",
                "data: {\"type\":\"message_stop\"}",
                "");
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.stream").value(true))
                .andExpect(jsonPath("$.fallbacks").value("default"))
                .andRespond(withSuccess(refusedSse, MediaType.TEXT_EVENT_STREAM));
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.stream").value(true))
                .andExpect(jsonPath("$.model").value("claude-opus-4-8"))
                .andRespond(withSuccess(OK_SSE, MediaType.TEXT_EVENT_STREAM));
        StringBuilder screen = new StringBuilder();

        AgentTurn turn = provider.nextTurn(new AgentTurnRequest("claude-opus-5-5", "consigne",
                List.of(AgentMessage.userText("configure le waf")), List.of(), null), screen::append);

        server.verify();
        assertThat(turn.refused()).isFalse();
        assertThat(screen.toString()).isEqualTo("ok");
    }

    // ------------------------------------------------- F-172 / SF-172-02 : repli serveur

    @Test
    void asksForTheServerSideFallbackOnAListedModel() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.fallbacks").value("default"))
                .andExpect(request -> assertThat(request.getHeaders().getFirst("anthropic-beta"))
                        .contains("server-side-fallback-2026-07-01"))
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));

        callModel("claude-opus-5-5");

        server.verify();
    }

    @Test
    void leavesAnUnlistedModelUntouched() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.fallbacks").doesNotExist())
                .andExpect(request -> assertThat(request.getHeaders().getFirst("anthropic-beta")).isNull())
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));

        callModel("claude-sonnet-5");

        server.verify();
    }

    @Test
    void theKillSwitchTurnsTheFallbackOff() {
        buildWith(new AgentApiFeaturesProperties(false, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null));
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.fallbacks").doesNotExist())
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));

        callModel("claude-opus-5-5");

        server.verify();
    }

    @Test
    void dropsTheDeclinedAttemptBeforeTheLastFallbackBlock() {
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"model": "claude-opus-4-8",
                 "content": [
                   {"type": "thinking", "thinking": "", "signature": "sig-refused"},
                   {"type": "text", "text": "Je regarde. "},
                   {"type": "tool_use", "id": "tu_old", "name": "run", "input": {}},
                   {"type": "fallback", "from": {"model": "claude-opus-5-5"},
                    "to": {"model": "claude-opus-4-8"}},
                   {"type": "thinking", "thinking": "", "signature": "sig-served"},
                   {"type": "text", "text": "Je lis."},
                   {"type": "tool_use", "id": "tu_new", "name": "read_file", "input": {"path": "a"}}],
                 "stop_reason": "tool_use",
                 "usage": {"input_tokens": 10, "output_tokens": 20}}
                """, MediaType.APPLICATION_JSON));

        AgentTurn turn = call();

        assertThat(turn.toolCalls()).extracting(AgentToolCall::id).containsExactly("tu_new");
        assertThat(turn.reasoning()).hasSize(1);
        assertThat(((AgentContentBlock.Reasoning) turn.reasoning().get(0)).signature())
                .isEqualTo("sig-served");
        assertThat(turn.text()).isEqualTo("Je regarde. Je lis.");
        assertThat(turn.servedModel()).isEqualTo("claude-opus-4-8");
        assertThat(turn.finished()).isFalse();
    }

    @Test
    void reportsTheServedModel() {
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"model": "claude-opus-5-5", "content": [{"type": "text", "text": "ok"}],
                 "stop_reason": "end_turn", "usage": {"input_tokens": 1, "output_tokens": 1}}
                """, MediaType.APPLICATION_JSON));

        assertThat(call().servedModel()).isEqualTo("claude-opus-5-5");
    }

    @Test
    void readsAFallbackArrivingMidStream() {
        build(null);
        String sse = String.join("\n",
                "data: {\"type\":\"message_start\",\"message\":{\"model\":\"claude-opus-5-5\","
                        + "\"usage\":{\"input_tokens\":10,\"output_tokens\":1}}}",
                "",
                "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":"
                        + "{\"type\":\"tool_use\",\"id\":\"tu_old\",\"name\":\"run\",\"input\":{}}}",
                "",
                "data: {\"type\":\"content_block_stop\",\"index\":0}",
                "",
                "data: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":"
                        + "{\"type\":\"fallback\",\"from\":{\"model\":\"claude-opus-5-5\"},"
                        + "\"to\":{\"model\":\"claude-opus-4-8\"}}}",
                "",
                "data: {\"type\":\"content_block_stop\",\"index\":1}",
                "",
                "data: {\"type\":\"content_block_start\",\"index\":2,\"content_block\":"
                        + "{\"type\":\"tool_use\",\"id\":\"tu_new\",\"name\":\"read_file\",\"input\":{}}}",
                "",
                "data: {\"type\":\"content_block_delta\",\"index\":2,\"delta\":"
                        + "{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"path\\\":\\\"a\\\"}\"}}",
                "",
                "data: {\"type\":\"content_block_stop\",\"index\":2}",
                "",
                "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"},"
                        + "\"usage\":{\"output_tokens\":9}}",
                "",
                "data: {\"type\":\"message_stop\"}",
                "");
        server.expect(requestTo(URL)).andRespond(withSuccess(sse, MediaType.TEXT_EVENT_STREAM));

        AgentTurn turn = provider.nextTurn(new AgentTurnRequest("claude-model", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null), piece -> { });

        assertThat(turn.toolCalls()).extracting(AgentToolCall::id).containsExactly("tu_new");
        assertThat(turn.servedModel()).isEqualTo("claude-opus-4-8");
    }

    // ------------------------------------------------- F-172 / SF-172-03 : coût par tentative

    @Test
    void sumsEveryAttemptAndKeepsTheirModels() {
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"model": "claude-opus-4-8",
                 "content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                 "usage": {"input_tokens": 7, "output_tokens": 30,
                   "iterations": [
                     {"type": "message", "model": "claude-opus-5-5", "input_tokens": 100,
                      "output_tokens": 0, "cache_read_input_tokens": 1000,
                      "cache_creation_input_tokens": 10},
                     {"type": "fallback_message", "input_tokens": 7, "output_tokens": 30,
                      "cache_read_input_tokens": 0, "cache_creation_input_tokens": 500}]}}
                """, MediaType.APPLICATION_JSON));

        AgentTurn turn = provider.nextTurn(new AgentTurnRequest("claude-opus-5-5", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null));

        assertThat(turn.inputTokens()).isEqualTo(100 + 1000 + 10 + 7 + 500);
        assertThat(turn.outputTokens()).isEqualTo(30);
        assertThat(turn.cacheReadTokens()).isEqualTo(1000);
        assertThat(turn.cacheWriteTokens()).isEqualTo(510);
        assertThat(turn.usageByModel()).extracting(AgentTurn.ModelUsage::model)
                .containsExactly("claude-opus-5-5", "claude-opus-4-8");
        assertThat(turn.usageByModel().get(1).cacheWriteTokens()).isEqualTo(500);
    }

    @Test
    void withoutIterationsASingleShareAtTheServedModel() {
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"model": "claude-opus-5", "content": [{"type": "text", "text": "ok"}],
                 "stop_reason": "end_turn",
                 "usage": {"input_tokens": 10, "output_tokens": 20, "cache_read_input_tokens": 5}}
                """, MediaType.APPLICATION_JSON));

        AgentTurn turn = call();

        assertThat(turn.inputTokens()).isEqualTo(15);
        assertThat(turn.usageByModel()).singleElement().satisfies(part -> {
            assertThat(part.model()).isEqualTo("claude-opus-5");
            assertThat(part.fullPriceInputTokens()).isEqualTo(10);
            assertThat(part.cacheReadTokens()).isEqualTo(5);
        });
    }

    @Test
    void readsIterationsFromTheStream() {
        build(null);
        String sse = String.join("\n",
                "data: {\"type\":\"message_start\",\"message\":{\"model\":\"claude-opus-5-5\","
                        + "\"usage\":{\"input_tokens\":10,\"output_tokens\":1}}}",
                "",
                "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":"
                        + "{\"type\":\"text\",\"text\":\"\"}}",
                "",
                "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":"
                        + "{\"type\":\"text_delta\",\"text\":\"ok\"}}",
                "",
                "data: {\"type\":\"content_block_stop\",\"index\":0}",
                "",
                "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},"
                        + "\"usage\":{\"output_tokens\":4,\"iterations\":["
                        + "{\"type\":\"message\",\"model\":\"claude-opus-5-5\",\"input_tokens\":10,"
                        + "\"output_tokens\":2},"
                        + "{\"type\":\"fallback_message\",\"model\":\"claude-opus-4-8\","
                        + "\"input_tokens\":10,\"output_tokens\":4}]}}",
                "",
                "data: {\"type\":\"message_stop\"}",
                "");
        server.expect(requestTo(URL)).andRespond(withSuccess(sse, MediaType.TEXT_EVENT_STREAM));

        AgentTurn turn = provider.nextTurn(new AgentTurnRequest("claude-opus-5-5", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null), piece -> { });

        assertThat(turn.inputTokens()).isEqualTo(20);
        assertThat(turn.outputTokens()).isEqualTo(6);
        assertThat(turn.usageByModel()).extracting(AgentTurn.ModelUsage::model)
                .containsExactly("claude-opus-5-5", "claude-opus-4-8");
    }

    // ------------------------------------------------- F-172 / SF-172-04 : narration entre outils

    private static final String PROGRESS_RESPONSE = """
            {"content": [
               {"type": "thinking", "thinking": "", "signature": "sig-reason"},
               {"type": "thinking", "thinking": "Je lis le fichier.", "signature": "sig-progress"},
               {"type": "tool_use", "id": "tu_1", "name": "read_file", "input": {"path": "a"}}],
             "stop_reason": "tool_use", "usage": {"input_tokens": 1, "output_tokens": 1}}
            """;

    @Test
    void asksListedModelsForProgressUpdates() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.thinking.type").value("adaptive"))
                .andExpect(jsonPath("$.thinking.display").value("updates"))
                .andExpect(request -> assertThat(request.getHeaders().getFirst("anthropic-beta"))
                        .contains("thinking-display-updates-2026-08-18"))
                .andRespond(withSuccess(PROGRESS_RESPONSE, MediaType.APPLICATION_JSON));

        AgentTurn turn = callModel("claude-opus-5-5");

        assertThat(turn.narration()).isEqualTo("Je lis le fichier.");
        assertThat(turn.text()).isEmpty();
        assertThat(turn.spokenText()).isEqualTo("Je lis le fichier.");
        // Les deux blocs sont rejoués tels quels, texte et signature.
        assertThat(turn.reasoning()).containsExactly(
                new AgentContentBlock.Reasoning("", "sig-reason"),
                new AgentContentBlock.Reasoning("Je lis le fichier.", "sig-progress"));
        server.verify();
    }

    @Test
    void unlistedModelsGetNoProgressUpdatesAndNoNarration() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.thinking").doesNotExist())
                .andRespond(withSuccess(PROGRESS_RESPONSE, MediaType.APPLICATION_JSON));

        AgentTurn turn = callModel("claude-opus-5");

        assertThat(turn.narration()).isEmpty();
        assertThat(turn.spokenText()).isEmpty();
        server.verify();
    }

    @Test
    void theInterruptedSentinelIsNotNarration() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"content": [
                   {"type": "thinking", "thinking": "Je compile.", "signature": "s1"},
                   {"type": "thinking",
                    "thinking": "This part of the response was interrupted before it finished.",
                    "signature": "s2"}],
                 "stop_reason": "max_tokens", "usage": {"input_tokens": 1, "output_tokens": 1}}
                """, MediaType.APPLICATION_JSON));

        assertThat(callModel("claude-opus-5-5").narration()).isEqualTo("Je compile.");
    }

    @Test
    void streamsProgressNotesToTheTerminalForListedModelsOnly() {
        String sse = String.join("\n",
                "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":1}}}",
                "",
                "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":"
                        + "{\"type\":\"text\",\"text\":\"\"}}",
                "",
                "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":"
                        + "{\"type\":\"text_delta\",\"text\":\"Je regarde.\"}}",
                "",
                "data: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":"
                        + "{\"type\":\"thinking\",\"thinking\":\"\"}}",
                "",
                "data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":"
                        + "{\"type\":\"thinking_delta\",\"thinking\":\"Je lis le fichier.\"}}",
                "",
                "data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":"
                        + "{\"type\":\"signature_delta\",\"signature\":\"sig-p\"}}",
                "",
                "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},"
                        + "\"usage\":{\"output_tokens\":3}}",
                "",
                "data: {\"type\":\"message_stop\"}",
                "");

        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL)).andRespond(withSuccess(sse, MediaType.TEXT_EVENT_STREAM));
        List<String> listed = new ArrayList<>();
        AgentTurn turn = provider.nextTurn(new AgentTurnRequest("claude-opus-5-5", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null), listed::add);

        assertThat(String.join("", listed)).isEqualTo("Je regarde.\n\nJe lis le fichier.");
        assertThat(turn.narration()).isEqualTo("Je lis le fichier.");
        assertThat(turn.text()).isEqualTo("Je regarde.");

        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL)).andRespond(withSuccess(sse, MediaType.TEXT_EVENT_STREAM));
        List<String> unlisted = new ArrayList<>();
        provider.nextTurn(new AgentTurnRequest("claude-opus-5", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null), unlisted::add);

        assertThat(String.join("", unlisted)).isEqualTo("Je regarde.");
    }

    // ------------------------------------------------- F-172 / SF-172-05 : garde-fous de requête

    private static final String OK_SSE = String.join("\n",
            "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":1},"
                    + "\"input_transformations\":[{\"type\":\"thinking_dropped\",\"path\":\"messages.1.content.0\","
                    + "\"reason\":\"prefix_binding_mismatch\"}]}}",
            "",
            "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":"
                    + "{\"type\":\"text\",\"text\":\"\"}}",
            "",
            "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":"
                    + "{\"type\":\"text_delta\",\"text\":\"ok\"}}",
            "",
            "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},"
                    + "\"usage\":{\"output_tokens\":1}}",
            "",
            "data: {\"type\":\"message_stop\"}",
            "");

    private AgentTurn streamWith(String model, AgentReasoning reasoning, List<AgentMessage> messages) {
        return provider.nextTurn(new AgentTurnRequest(model, "consigne", messages, List.of(), null,
                reasoning), piece -> { });
    }

    @Test
    void aStreamedCallGetsTheRaisedOutputCap() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.max_tokens").value(32_768))
                .andRespond(withSuccess(OK_SSE, MediaType.TEXT_EVENT_STREAM));

        streamWith("claude-model", new AgentReasoning(true, "high"),
                List.of(AgentMessage.userText("bonjour")));

        server.verify();
    }

    @Test
    void anEscalatedStreamedCallGetsTheHighestCap() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.max_tokens").value(65_536))
                .andRespond(withSuccess(OK_SSE, MediaType.TEXT_EVENT_STREAM));

        streamWith("claude-model", new AgentReasoning(true, "xhigh"),
                List.of(AgentMessage.userText("bonjour")));

        server.verify();
    }

    @Test
    void anEscalationCarriedByAMessageAlsoRaisesTheCap() {
        // F-134 : l'effort voyage dans la conversation ; la racine reste constante.
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.max_tokens").value(65_536))
                .andRespond(withSuccess(OK_SSE, MediaType.TEXT_EVENT_STREAM));

        streamWith("claude-model", new AgentReasoning(true, "high"),
                List.of(AgentMessage.userText("bonjour"), AgentMessage.effort("max"),
                        AgentMessage.userText("suite")));

        server.verify();
    }

    @Test
    void aNonStreamedCallKeepsItsCap() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.max_tokens").value(16_384))
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));

        provider.nextTurn(new AgentTurnRequest("claude-model", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null, new AgentReasoning(true, "max")));

        server.verify();
    }

    @Test
    void aCallWithoutEffortOnOpusFiveFiveGetsTheConfiguredDefault() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.output_config.effort").value("high"))
                .andExpect(jsonPath("$.thinking.type").value("adaptive"))
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));

        callModel("claude-opus-5-5");

        server.verify();
    }

    @Test
    void aRequestedEffortIsNeverOverridden() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.output_config.effort").value("low"))
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));

        provider.nextTurn(new AgentTurnRequest("claude-opus-5-5", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null, new AgentReasoning(true, "low")));

        server.verify();
    }

    @Test
    void anUnlistedModelWithoutEffortStaysUntouched() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.output_config").doesNotExist())
                .andExpect(jsonPath("$.thinking").doesNotExist())
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));

        callModel("claude-sonnet-5");

        server.verify();
    }

    @Test
    void opusFiveFiveDropsMismatchedReasoningInsteadOfFailing() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.thinking.block_binding.prefix_mismatch_behavior").value("drop_block"))
                .andExpect(jsonPath("$.thinking.display").value("updates"))
                .andExpect(request -> assertThat(request.getHeaders().getFirst("anthropic-beta"))
                        .contains("thinking-binding-controls-2026-08-01"))
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "input_transformations": [
                           {"type": "thinking_dropped", "path": "messages.1.content.0",
                            "reason": "prefix_binding_mismatch"},
                           {"type": "thinking_dropped", "path": "messages.3.content.0",
                            "reason": "prefix_binding_mismatch"},
                           {"type": "thinking_mismatch_allowed", "path": "messages.5.content.0",
                            "reason": "prefix_binding_mismatch"}],
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));

        AgentTurn turn = callModel("claude-opus-5-5");

        assertThat(turn.droppedThinkingBlocks()).isEqualTo(2);
        server.verify();
    }

    @Test
    void countsDroppedReasoningOnTheStreamToo() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL)).andRespond(withSuccess(OK_SSE, MediaType.TEXT_EVENT_STREAM));

        AgentTurn turn = streamWith("claude-opus-5-5", new AgentReasoning(true, "high"),
                List.of(AgentMessage.userText("bonjour")));

        assertThat(turn.droppedThinkingBlocks()).isEqualTo(1);
    }

    @Test
    void anUnlistedModelGetsNoBindingControl() {
        buildWith(AgentApiFeaturesProperties.defaults());
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.thinking.block_binding").doesNotExist())
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));

        provider.nextTurn(new AgentTurnRequest("claude-opus-5", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null, new AgentReasoning(true, "high")));

        server.verify();
    }

    @Test
    void doesNotMarkNormalTurnsAsTruncated() {
        build(null);
        respondWith("end_turn", """
                [{"type": "text", "text": "Voilà."}]""");

        AgentTurn turn = call();

        assertThat(turn.truncated()).isFalse();
        assertThat(turn.finished()).isTrue();
        assertThat(turn.text()).isEqualTo("Voilà.");
    }

    @Test
    void doesNotMarkToolUseTurnsAsTruncated() {
        build(null);
        respondWith("tool_use", """
                [{"type": "tool_use", "id": "tu_1", "name": "read_file", "input": {"path": "a.txt"}}]""");

        AgentTurn turn = call();

        assertThat(turn.truncated()).isFalse();
        assertThat(turn.finished()).isFalse();
        assertThat(turn.toolCalls()).hasSize(1);
    }

    @Test
    void sendsTheAgentOutputCapAndNotTheChatOne() {
        build(null); // agent-max-tokens absent => défaut 16 384, alors que le chat reste à 4 096.
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.max_tokens").value(16_384))
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));

        call();

        server.verify();
    }

    @Test
    void honoursAConfiguredAgentOutputCap() {
        build(32_000);
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.max_tokens").value(32_000))
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));

        call();

        server.verify();
    }

    // ------------------------------------------------- SF-39-01 : cache de prompt et comptage

    /** Capture le corps envoyé au fournisseur pour l'inspecter bloc à bloc. */
    private JsonNode captureBody() {
        java.util.concurrent.atomic.AtomicReference<String> captured = new java.util.concurrent.atomic.AtomicReference<>();
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> captured.set(
                        ((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString()))
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));
        provider.nextTurn(new AgentTurnRequest("claude-model", "consigne de projet",
                List.of(AgentMessage.userText("bonjour")),
                List.of(new AgentTool("read_file", "Lit un fichier",
                        java.util.Map.of("type", "object"))),
                null));
        server.verify();
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(captured.get());
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void marksTheSystemBlockForCaching() {
        build(null);
        JsonNode body = captureBody();

        // Le système passe en liste de blocs — seule forme qui accepte un cache_control — et son
        // texte est inchangé. Ce marqueur couvre aussi les outils, rendus avant lui.
        JsonNode system = body.get("system");
        assertThat(system.isArray()).isTrue();
        assertThat(system.get(0).get("text").asText()).isEqualTo("consigne de projet");
        assertThat(system.get(0).path("cache_control").path("type").asText()).isEqualTo("ephemeral");
        // TTL 1 h (F-130 / SF-130-01) : un usage étalé relit le préfixe au lieu de le ré-écrire.
        assertThat(system.get(0).path("cache_control").path("ttl").asText()).isEqualTo("1h");
    }

    // ------------------------------- F-301 / SF-301-01 : préfixe de consigne partagé entre terminaux

    private JsonNode captureBody(AgentTurnRequest request) {
        java.util.concurrent.atomic.AtomicReference<String> captured = new java.util.concurrent.atomic.AtomicReference<>();
        server.expect(requestTo(URL))
                .andExpect(r -> captured.set(
                        ((org.springframework.mock.http.client.MockClientHttpRequest) r).getBodyAsString()))
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));
        provider.nextTurn(request);
        server.verify();
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(captured.get());
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static AgentTurnRequest splitRequest(String system, int split) {
        return new AgentTurnRequest("claude-model", system, List.of(AgentMessage.userText("bonjour")),
                List.of(new AgentTool("read_file", "Lit un fichier", java.util.Map.of("type", "object"))),
                null).withSystemCacheSplit(split);
    }

    private static long markers(JsonNode body) {
        long count = 0;
        for (String part : List.of("tools", "system")) {
            for (JsonNode block : body.path(part)) {
                count += block.has("cache_control") ? 1 : 0;
            }
        }
        for (JsonNode message : body.path("messages")) {
            for (JsonNode block : message.path("content")) {
                count += block.has("cache_control") ? 1 : 0;
            }
        }
        return count;
    }

    @Test
    void aSplitSystemIsSentAsTwoCachedBlocksWhoseConcatenationIsTheSystem() {
        build(null);
        JsonNode body = captureBody(splitRequest("PARTIE COMMUNE|propre au terminal", 15));

        JsonNode system = body.get("system");
        assertThat(system).hasSize(2);
        assertThat(system.get(0).get("text").asText() + system.get(1).get("text").asText())
                .isEqualTo("PARTIE COMMUNE|propre au terminal");
        assertThat(system.get(0).path("cache_control").path("ttl").asText()).isEqualTo("1h");
        assertThat(system.get(1).path("cache_control").path("ttl").asText()).isEqualTo("1h");
        // Le repère de la partie commune couvre les outils : le leur est retiré, 4 repères au plus.
        JsonNode tools = body.get("tools");
        for (JsonNode tool : tools) {
            assertThat(tool.has("cache_control")).isFalse();
        }
        assertThat(markers(body)).isLessThanOrEqualTo(4);
    }

    @Test
    void withoutSplitTheSystemStaysASingleBlockAndTheToolsKeepTheirMarker() {
        build(null);
        JsonNode body = captureBody(splitRequest("consigne de projet", 0));

        assertThat(body.get("system")).hasSize(1);
        JsonNode tools = body.get("tools");
        assertThat(tools.get(tools.size() - 1).has("cache_control")).isTrue();
    }

    @Test
    void anOutOfBoundsSplitFallsBackToASingleBlock() {
        build(null);
        assertThat(splitRequest("abc", 3).systemCacheSplit()).isZero();
        assertThat(splitRequest("abc", -1).systemCacheSplit()).isZero();
        JsonNode body = captureBody(splitRequest("abc", 3));

        assertThat(body.get("system")).hasSize(1);
        assertThat(body.get("system").get(0).get("text").asText()).isEqualTo("abc");
    }

    // ------------------------------- F-134 / SF-134-02 : des marqueurs à portée

    @Test
    void marksTheLastToolSoTheHeadOfTheRibbonIsCacheable() {
        // La panoplie OUVRE le ruban — avant la consigne et l'historique — et n'avait aucun
        // marqueur : le fournisseur ne pouvait jamais reprendre la lecture au point le plus en
        // amont de tous.
        build(null);
        JsonNode tools = captureBody().get("tools");

        JsonNode lastTool = tools.get(tools.size() - 1);
        assertThat(lastTool.path("cache_control").path("type").asText()).isEqualTo("ephemeral");
        assertThat(lastTool.path("cache_control").path("ttl").asText()).isEqualTo("1h");
        // Les autres outils n'en portent pas : un marqueur par segment, pas un par bloc.
        assertThat(tools.get(0).has("cache_control")).isFalse();
    }

    @Test
    void marksAnIntermediateMessageOnALongConversation() {
        // Le fournisseur remonte AU PLUS VINGT positions depuis un marqueur. Un tour d'agent à
        // quinze étapes en ajoute davantage : sans repère à mi-chemin, il ne trouve rien et
        // réécrit tout, sans rien signaler.
        build(null);
        // Fil VALIDE (alternance user/assistant) : l'assainissement (F-117 / SF-117-08) le laisse
        // intact, la taille ne change pas et le marqueur intermédiaire a sa place.
        List<AgentMessage> longThread = new java.util.ArrayList<>();
        for (int i = 0; i < 30; i++) {
            longThread.add(i % 2 == 0
                    ? AgentMessage.userText("message " + i)
                    : AgentMessage.assistant(List.of(new AgentContentBlock.Text("réponse " + i))));
        }

        JsonNode messages = captureBody(null, longThread).get("messages");

        long marked = 0;
        for (JsonNode message : messages) {
            for (JsonNode block : message.get("content")) {
                if (block.has("cache_control")) {
                    marked++;
                }
            }
        }
        assertThat(marked).as("un intermédiaire et le dernier").isEqualTo(2);
        // L'intermédiaire est bien à quinze positions de la fin.
        assertThat(messages.get(messages.size() - 1 - 15).get("content").get(0).has("cache_control"))
                .isTrue();
    }

    @Test
    void aShortConversationKeepsASingleMarker() {
        build(null);
        JsonNode messages = captureBody(null, List.of(AgentMessage.userText("bonjour"))).get("messages");

        long marked = 0;
        for (JsonNode message : messages) {
            for (JsonNode block : message.get("content")) {
                if (block.has("cache_control")) {
                    marked++;
                }
            }
        }
        assertThat(marked).isEqualTo(1);
    }

    @Test
    void theRequestNeverCarriesMoreThanFourMarkers() {
        // LE PLAFOND DU FOURNISSEUR. Un cinquième marqueur ferait ÉCHOUER la requête : outils,
        // consigne, intermédiaire et dernier saturent exactement la limite.
        build(null);
        // Fil VALIDE (alternance) pour un test qui a un sens après l'assainissement (SF-117-08).
        List<AgentMessage> longThread = new java.util.ArrayList<>();
        for (int i = 0; i < 40; i++) {
            longThread.add(i % 2 == 0
                    ? AgentMessage.userText("message " + i)
                    : AgentMessage.assistant(List.of(new AgentContentBlock.Text("réponse " + i))));
        }

        JsonNode body = captureBody(null, longThread);

        long total = countMarkers(body.get("tools")) + countMarkers(body.get("system"));
        for (JsonNode message : body.get("messages")) {
            total += countMarkers(message.get("content"));
        }
        assertThat(total).isLessThanOrEqualTo(4);
    }

    @Test
    void anEffortDirectiveIsNeverMarked() {
        // Elle ne porte aucun bloc : il n'y a nulle part où poser le marqueur, et le fournisseur
        // refuserait un `cache_control` sur un contenu vide.
        build(null);
        List<AgentMessage> thread = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            thread.add(AgentMessage.userText("message " + i));
        }
        thread.add(AgentMessage.effort("low"));

        JsonNode messages = captureBody(null, thread).get("messages");

        JsonNode directive = messages.get(messages.size() - 1);
        assertThat(directive.get("role").asText()).isEqualTo("system");
        assertThat(directive.get("content")).isEmpty();
    }

    /** Nombre de blocs porteurs d'un marqueur dans un tableau JSON, {@code null} compris. */
    private static long countMarkers(JsonNode array) {
        if (array == null || !array.isArray()) {
            return 0;
        }
        long count = 0;
        for (JsonNode node : array) {
            if (node.has("cache_control")) {
                count++;
            }
        }
        return count;
    }

    @Test
    void marksTheLastBlockOfTheLastMessageForCaching() {
        build(null);
        JsonNode body = captureBody();

        JsonNode messages = body.get("messages");
        JsonNode lastBlock = messages.get(messages.size() - 1).get("content").get(0);
        assertThat(lastBlock.path("cache_control").path("type").asText()).isEqualTo("ephemeral");
        // TTL 1 h (F-130 / SF-130-01) : les deux marqueurs portent le même TTL (aucun TTL mixte).
        assertThat(lastBlock.path("cache_control").path("ttl").asText()).isEqualTo("1h");
    }

    @Test
    void staysWithinTheProviderBreakpointLimit() {
        build(null);
        String body = captureBody().toString();

        // Le fournisseur en accepte 4 au plus. Sur une conversation courte on en pose 3 —
        // outils, consigne, dernier bloc — le quatrième, l'intermédiaire, n'apparaissant que sur
        // les longues (F-134 / SF-134-02).
        int markers = body.split("cache_control", -1).length - 1;
        assertThat(markers).isLessThanOrEqualTo(4).isEqualTo(3);
    }

    @Test
    void marksNothingWhenThereIsNoSystemPrompt() {
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                 "usage": {"input_tokens": 1, "output_tokens": 1}}
                """, MediaType.APPLICATION_JSON));

        AgentTurn turn = provider.nextTurn(new AgentTurnRequest("claude-model", "",
                List.of(AgentMessage.userText("bonjour")), List.of(), null));

        assertThat(turn.text()).isEqualTo("ok");
        server.verify();
    }

    @Test
    void countsCachedTokensAsInputSoTheQuotaStaysComparable() {
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                 "usage": {"input_tokens": 500, "cache_creation_input_tokens": 2000,
                           "cache_read_input_tokens": 30000, "output_tokens": 40}}
                """, MediaType.APPLICATION_JSON));

        AgentTurn turn = call();

        // Le quota mesure ce qui a été TRAITÉ, pas ce que le fournisseur nous facture : ne compter
        // que `input_tokens` ferait chuter le décompte de ~98 % ici, en silence.
        assertThat(turn.inputTokens()).isEqualTo(32_500);
        assertThat(turn.outputTokens()).isEqualTo(40);
        // …et le cache voyage AUSSI séparément (F-63 / SF-63-02), pour que le décompte le facture à
        // son prix — un dixième du tarif d'entrée en lecture — au lieu du plein tarif.
        assertThat(turn.cacheReadTokens()).isEqualTo(30_000);
        assertThat(turn.cacheWriteTokens()).isEqualTo(2_000);
        assertThat(turn.fullPriceInputTokens()).isEqualTo(500);
    }

    @Test
    void countsWebSearchesBecauseNoTokenCounterShowsThem() {
        // F-133 / SF-133-08 : la recherche web est facturée À LA REQUÊTE — 10 $ les mille — en plus
        // des tokens qu'elle rapporte. Le fournisseur la compte dans `server_tool_use`, et c'est
        // le seul endroit où l'information existe.
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                 "usage": {"input_tokens": 500, "output_tokens": 40,
                           "server_tool_use": {"web_search_requests": 7}}}
                """, MediaType.APPLICATION_JSON));

        AgentTurn turn = call();

        assertThat(turn.webSearchRequests()).isEqualTo(7);
    }

    @Test
    void countsNoWebSearchWhenTheProviderReportsNone() {
        // Le cas de tous les chemins qui ne déclarent pas l'outil de recherche : zéro, pas d'erreur.
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                 "usage": {"input_tokens": 500, "output_tokens": 40}}
                """, MediaType.APPLICATION_JSON));

        assertThat(call().webSearchRequests()).isZero();
    }

    @Test
    void keepsCountingExactlyAsBeforeWhenTheResponseHasNoCacheFields() {
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                 "usage": {"input_tokens": 1200, "output_tokens": 40}}
                """, MediaType.APPLICATION_JSON));

        AgentTurn turn = call();

        assertThat(turn.inputTokens()).isEqualTo(1200);
    }

    @Test
    void countsZeroWhenTheResponseCarriesNoUsage() {
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn"}
                """, MediaType.APPLICATION_JSON));

        AgentTurn turn = call();

        assertThat(turn.inputTokens()).isZero();
        assertThat(turn.outputTokens()).isZero();
    }

    // ------------------------------------------------- SF-39-10 : raisonnement adaptatif et effort

    /** Capture le corps d'un tour dont le raisonnement est réglé, sur l'historique fourni. */
    private JsonNode captureBody(AgentReasoning reasoning, List<AgentMessage> messages) {
        java.util.concurrent.atomic.AtomicReference<String> captured = new java.util.concurrent.atomic.AtomicReference<>();
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> captured.set(
                        ((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString()))
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));
        provider.nextTurn(new AgentTurnRequest("claude-model", "consigne", messages, List.of(), null, reasoning));
        server.verify();
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(captured.get());
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    // --- F-235 / SF-235-01 : raisonnement éteint et appel compact (cerveau rapide de Jarvis) ----------

    /** Capture le corps d'un appel au modèle donné, avec raisonnement, outils et forme d'appel. */
    private JsonNode captureCall(String model, AgentReasoning reasoning, List<AgentTool> tools,
            AgentCallShape shape, boolean streamed) {
        java.util.concurrent.atomic.AtomicReference<String> captured = new java.util.concurrent.atomic.AtomicReference<>();
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> captured.set(
                        ((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString()))
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));
        AgentTurnRequest request = new AgentTurnRequest(model, "consigne", List.of(AgentMessage.userText("bonjour")),
                tools, null, reasoning, null, null, shape);
        if (streamed) {
            // Le serveur simulé rend du JSON, pas du SSE : le flux se replie sur l'appel complet, dont le corps
            // est celui qu'on veut lire (le même, sans `stream`).
            server.expect(requestTo(URL)).andRespond(withSuccess("""
                    {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                     "usage": {"input_tokens": 1, "output_tokens": 1}}
                    """, MediaType.APPLICATION_JSON));
            provider.nextTurn(request, AiAgentProvider.AgentTextListener.NONE);
        } else {
            provider.nextTurn(request);
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(captured.get());
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static AgentTool delegateTool() {
        return new AgentTool("deleguer", "Confie la demande.", java.util.Map.of("type", "object",
                "properties", java.util.Map.of("demande", java.util.Map.of("type", "string")),
                "required", List.of("demande"), "additionalProperties", false));
    }

    @Test
    void reasoningOffIsSentAsDisabledOnHaikuFiveFiveWithItsEffort() {
        buildWith(AgentApiFeaturesProperties.defaults());
        JsonNode body = captureCall("claude-haiku-5-5", AgentReasoning.off("low"), List.of(delegateTool()),
                AgentCallShape.compact(600), false);

        assertThat(body.path("thinking").path("type").asText()).isEqualTo("disabled");
        assertThat(body.path("thinking").size()).isEqualTo(1);
        assertThat(body.path("output_config").path("effort").asText()).isEqualTo("low");
        assertThat(body.has("fallbacks")).isFalse();
    }

    @Test
    void reasoningOffIsSentAsBetweenToolsOnSonnetFiveFiveAndNothingElseRidesOnIt() {
        buildWith(AgentApiFeaturesProperties.defaults());
        JsonNode body = captureCall("claude-sonnet-5-5", AgentReasoning.off("low"), List.of(delegateTool()),
                AgentCallShape.compact(600), false);

        // Sonnet 5.5 refuse `disabled` et n'accepte aucun autre champ à côté de `between_tools` (ni `display`).
        assertThat(body.path("thinking").path("type").asText()).isEqualTo("between_tools");
        assertThat(body.path("thinking").size()).isEqualTo(1);
        assertThat(body.has("fallbacks")).isFalse();
    }

    /** F-262 / SF-262-01 — la vraie réponse de l'API (relevée le 2026-11-15) à `disabled` sur Opus 5.5. */
    private static final String OPUS_55_DISABLED_REFUSAL = """
            {"type":"error","error":{"type":"invalid_request_error","message":"\\"thinking.type.disabled\\" is not \
            supported for this model. Use \\"thinking.type.adaptive\\" and \\"output_config.effort\\" to control \
            thinking behavior."}}""";

    @Test
    void reasoningOffOnOpusFiveFiveSendsNoThinkingButItsEffortAndPassesAFaithfulServer() {
        buildWith(AgentApiFeaturesProperties.defaults());
        java.util.concurrent.atomic.AtomicReference<String> captured = new java.util.concurrent.atomic.AtomicReference<>();
        // Serveur fidèle à l'API : toute extinction de la réflexion sur Opus 5.5 rend le 400 réel.
        server.expect(requestTo(URL)).andRespond(request -> {
            String body = ((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString();
            captured.set(body);
            JsonNode json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body);
            String type = json.path("thinking").path("type").asText("");
            if ("claude-opus-5-5".equals(json.path("model").asText()) && ("disabled".equals(type)
                    || "between_tools".equals(type))) {
                return withStatus(HttpStatusCode.valueOf(400)).contentType(MediaType.APPLICATION_JSON)
                        .body(OPUS_55_DISABLED_REFUSAL).createResponse(request);
            }
            return withSuccess("""
                    {"content": [{"type": "text", "text": "Le chantier 3 avance."}], "stop_reason": "end_turn",
                     "usage": {"input_tokens": 1, "output_tokens": 1}}
                    """, MediaType.APPLICATION_JSON).createResponse(request);
        });

        AgentTurn turn = provider.nextTurn(new AgentTurnRequest("claude-opus-5-5", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(delegateTool()), null, AgentReasoning.off("low"),
                null, null, AgentCallShape.compact(600)));

        assertThat(turn.text()).isEqualTo("Le chantier 3 avance.");
        JsonNode body;
        try {
            body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(captured.get());
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        assertThat(body.has("thinking")).isFalse();
        assertThat(body.path("output_config").path("effort").asText()).isEqualTo("low");
    }

    @Test
    void aProviderRefusalKeepsItsStatusTypeAndMessageForTheLog() {
        org.springframework.web.client.HttpClientErrorException refusal =
                org.springframework.web.client.HttpClientErrorException.create(HttpStatusCode.valueOf(400), "Bad Request",
                        HttpHeaders.EMPTY, OPUS_55_DISABLED_REFUSAL.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        java.nio.charset.StandardCharsets.UTF_8);

        String motive = AnthropicAgentProvider.refusalMotive(refusal);

        assertThat(motive).startsWith(" statut=400 type=invalid_request_error message=")
                .contains("thinking.type.disabled").doesNotContain("\n").doesNotContain("sk-ant");
        assertThat(AnthropicAgentProvider.refusalMotive(new org.springframework.web.client.ResourceAccessException("x")))
                .isEqualTo(" cause=ResourceAccessException");
    }

    @Test
    void aCompactCallDeclaresOnlyItsStrictToolWithItsOwnOutputCap() {
        buildWith(AgentApiFeaturesProperties.defaults());
        JsonNode body = captureCall("claude-haiku-5-5", AgentReasoning.off("low"), List.of(delegateTool()),
                AgentCallShape.compact(600), false);

        assertThat(body.path("max_tokens").asInt()).isEqualTo(600);
        assertThat(body.path("tools")).hasSize(1);
        assertThat(body.path("tools").get(0).path("name").asText()).isEqualTo("deleguer");
        assertThat(body.path("tools").get(0).path("strict").asBoolean()).isTrue();
        // Le marqueur de cache reste posé sur le dernier outil : consigne + outil forment le préfixe caché.
        assertThat(body.path("tools").get(0).has("cache_control")).isTrue();
    }

    @Test
    void f239ACompactCallMarksTheMessageBeforeTheLastAStandardCallTheLast() {
        buildWith(AgentApiFeaturesProperties.defaults());
        java.util.List<AgentMessage> messages = List.of(AgentMessage.userText("référence"),
                AgentMessage.assistant(List.of(new AgentContentBlock.Text("Noté."))), AgentMessage.userText("volatil"));
        JsonNode compact = captureMessages(messages, AgentCallShape.compact(600));
        assertThat(compact.path("messages").get(1).path("content").get(0).has("cache_control")).isTrue();
        assertThat(compact.path("messages").get(2).path("content").get(0).has("cache_control")).isFalse();

        JsonNode standard = captureMessages(messages, AgentCallShape.standard());
        assertThat(standard.path("messages").get(2).path("content").get(0).has("cache_control")).isTrue();
        assertThat(standard.path("messages").get(1).path("content").get(0).has("cache_control")).isFalse();
    }

    private JsonNode captureMessages(List<AgentMessage> messages, AgentCallShape shape) {
        java.util.concurrent.atomic.AtomicReference<String> captured = new java.util.concurrent.atomic.AtomicReference<>();
        server.expect(requestTo(URL)).andExpect(request -> captured.set(
                ((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString()))
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));
        provider.nextTurn(new AgentTurnRequest("claude-sonnet-5-5", "consigne", messages, List.of(), null,
                AgentReasoning.off("low"), null, null, shape));
        server.reset();
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(captured.get());
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void aCompactStreamedCallKeepsItsOwnOutputCap() {
        buildWith(AgentApiFeaturesProperties.defaults());
        JsonNode body = captureCall("claude-haiku-5-5", AgentReasoning.off("low"), List.of(delegateTool()),
                AgentCallShape.compact(600), true);

        assertThat(body.path("max_tokens").asInt()).isEqualTo(600);
    }

    @Test
    void aStandardCallIsUnchangedServerToolsAndNoStrictFlag() {
        buildWith(AgentApiFeaturesProperties.defaults());
        JsonNode body = captureCall("claude-opus-5-5", new AgentReasoning(true, "high"), List.of(delegateTool()),
                null, false);

        assertThat(body.path("tools")).hasSize(3);
        assertThat(body.path("tools").get(0).has("strict")).isFalse();
        assertThat(body.path("thinking").path("type").asText()).isEqualTo("adaptive");
        assertThat(body.has("fallbacks")).isTrue();
    }

    @Test
    void asksForAdaptiveThinkingAndTheConfiguredEffort() {
        build(null);
        JsonNode body = captureBody(new AgentReasoning(true, "xhigh"),
                List.of(AgentMessage.userText("bonjour")));

        // Écrit explicitement (D-L5-2) : sur un modèle plus ancien, l'omission voudrait dire
        // « aucun raisonnement ». L'effort vit dans `output_config`, pas à la racine.
        assertThat(body.path("thinking").path("type").asText()).isEqualTo("adaptive");
        assertThat(body.path("output_config").path("effort").asText()).isEqualTo("xhigh");
    }

    // --- F-121 / SF-121-16 : thinking entrelacé — aucun en-tête beta à poser --------------------

    @Test
    void postsNoInterleavedThinkingBetaOnAnAdaptiveTurn() {
        // L'en-tête beta `interleaved-thinking` datait de la génération Claude 4, où penser ENTRE
        // deux appels d'outils devait être demandé. Depuis 4.6, le thinking adaptatif l'active de
        // lui-même : poser l'en-tête serait au mieux mort, au pire un beta inconnu rejeté (400).
        // Ce témoin garde la propriété — une tentative de le « rajouter » fera échouer la suite.
        build(null);
        List<String> betaHeaders = new ArrayList<>();
        java.util.concurrent.atomic.AtomicReference<String> captured =
                new java.util.concurrent.atomic.AtomicReference<>();
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> {
                    captured.set(((org.springframework.mock.http.client.MockClientHttpRequest) request)
                            .getBodyAsString());
                    List<String> beta = request.getHeaders().get("anthropic-beta");
                    if (beta != null) {
                        betaHeaders.addAll(beta);
                    }
                })
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));

        provider.nextTurn(new AgentTurnRequest("claude-model", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null,
                new AgentReasoning(true, "high")));
        server.verify();

        // Aucun beta du tout sur un tour ordinaire : les seuls posés ailleurs sont conditionnés à un
        // usage réel (édition de contexte SF-39-12, effort par message SF-134-05).
        assertThat(betaHeaders).isEmpty();
        assertThat(betaHeaders).noneMatch(value -> value.contains("interleaved"));
        // Et l'entrelacement vient de là : le mode adaptatif, écrit explicitement.
        assertThat(captured.get()).contains("\"adaptive\"");
    }

    @Test
    void sendsNothingAboutReasoningWhenItIsNotAsked() {
        build(null);
        JsonNode body = captureBody(AgentReasoning.none(), List.of(AgentMessage.userText("bonjour")));

        assertThat(body.has("thinking")).isFalse();
        assertThat(body.has("output_config")).isFalse();
    }

    @Test
    void omitsTheEffortWhenNoneIsConfigured() {
        build(null);
        JsonNode body = captureBody(new AgentReasoning(true, "  "),
                List.of(AgentMessage.userText("bonjour")));

        assertThat(body.path("thinking").path("type").asText()).isEqualTo("adaptive");
        assertThat(body.has("output_config")).isFalse();
    }

    @Test
    void rendersReasoningBlocksWithoutMixingThemIntoTheAnswer() {
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"content": [{"type": "thinking", "thinking": "je regarde le fichier", "signature": "sig-1"},
                             {"type": "redacted_thinking", "data": "chiffre"},
                             {"type": "text", "text": "Voila."}],
                 "stop_reason": "end_turn", "usage": {"input_tokens": 1, "output_tokens": 1}}
                """, MediaType.APPLICATION_JSON));

        AgentTurn turn = call();

        // Le raisonnement n'est pas la réponse : `text()` ne doit porter que la réponse.
        assertThat(turn.text()).isEqualTo("Voila.");
        assertThat(turn.reasoning()).containsExactly(
                new AgentContentBlock.Reasoning("je regarde le fichier", "sig-1"),
                new AgentContentBlock.RedactedReasoning("chiffre"));
        server.verify();
    }

    @Test
    void rendersAReasoningBlockWithoutSignatureAsUnsigned() {
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"content": [{"type": "thinking", "thinking": ""}, {"type": "text", "text": "ok"}],
                 "stop_reason": "end_turn", "usage": {"input_tokens": 1, "output_tokens": 1}}
                """, MediaType.APPLICATION_JSON));

        AgentTurn turn = call();

        assertThat(turn.reasoning()).containsExactly(new AgentContentBlock.Reasoning("", null));
    }

    @Test
    void replaysReasoningBlocksUnchangedAndAheadOfTheRest() {
        build(null);
        JsonNode body = captureBody(new AgentReasoning(true, "high"), List.of(
                AgentMessage.userText("bonjour"),
                AgentMessage.assistant(List.of(
                        new AgentContentBlock.Reasoning("je regarde", "sig-1"),
                        new AgentContentBlock.RedactedReasoning("chiffre"),
                        new AgentContentBlock.Text("Je lis le fichier."))),
                AgentMessage.userText("continue")));

        JsonNode assistant = body.get("messages").get(1).get("content");
        assertThat(assistant.get(0).path("type").asText()).isEqualTo("thinking");
        assertThat(assistant.get(0).path("thinking").asText()).isEqualTo("je regarde");
        assertThat(assistant.get(0).path("signature").asText()).isEqualTo("sig-1");
        assertThat(assistant.get(1).path("type").asText()).isEqualTo("redacted_thinking");
        assertThat(assistant.get(1).path("data").asText()).isEqualTo("chiffre");
        assertThat(assistant.get(2).path("type").asText()).isEqualTo("text");
        // Aucun marqueur de cache sur un bloc de raisonnement, et le plafond du fournisseur (4) tient.
        assertThat(assistant.get(0).has("cache_control")).isFalse();
        assertThat(body.toString().split("cache_control", -1).length - 1).isLessThanOrEqualTo(4);
    }

    @Test
    void omitsAnAbsentSignatureInsteadOfSendingNull() {
        build(null);
        JsonNode body = captureBody(new AgentReasoning(true, "high"), List.of(
                AgentMessage.userText("bonjour"),
                AgentMessage.assistant(List.of(new AgentContentBlock.Reasoning("", null))),
                AgentMessage.userText("continue")));

        JsonNode block = body.get("messages").get(1).get("content").get(0);
        assertThat(block.has("signature")).isFalse();
        assertThat(block.path("thinking").asText()).isEmpty();
    }

    // --- Édition de contexte (F-39 / SF-39-12) ---------------------------------------------------

    /** Corps et en-têtes d'un tour porteur d'une politique de contexte donnée. */
    private JsonNode captureBodyWithContext(AgentContextPolicy policy, List<String> betaHeaders) {
        java.util.concurrent.atomic.AtomicReference<String> captured = new java.util.concurrent.atomic.AtomicReference<>();
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> {
                    captured.set(((org.springframework.mock.http.client.MockClientHttpRequest) request)
                            .getBodyAsString());
                    List<String> beta = request.getHeaders().get("anthropic-beta");
                    if (beta != null) {
                        betaHeaders.addAll(beta);
                    }
                })
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1},
                         "context_management": {"applied_edits": [
                            {"type": "clear_tool_uses_20250919", "cleared_tool_uses": 8,
                             "cleared_input_tokens": 50000}]}}
                        """, MediaType.APPLICATION_JSON));
        AgentTurn turn = provider.nextTurn(new AgentTurnRequest("claude-model", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null, null, policy));
        // Une réponse portant des éditions appliquées se traduit normalement : rien n'est altéré.
        assertThat(turn.text()).isEqualTo("ok");
        assertThat(turn.inputTokens()).isEqualTo(1);
        // F-229 / SF-229-01 : l'édition appliquée remonte en fait neutre, pour la mesure du ruban.
        assertThat(turn.contextEdited()).isTrue();
        server.verify();
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(captured.get());
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void anEditIsReportedOnlyWhenTheProviderReallyClearedSomething() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        assertThat(AnthropicAgentProvider.contextEdited(mapper.readTree("{}"))).isFalse();
        assertThat(AnthropicAgentProvider.contextEdited(mapper.readTree(
                "{\"context_management\":{\"applied_edits\":[]}}"))).isFalse();
        assertThat(AnthropicAgentProvider.contextEdited(mapper.readTree(
                "{\"context_management\":{\"applied_edits\":[{\"type\":\"x\",\"cleared_tool_uses\":0,"
                        + "\"cleared_input_tokens\":0}]}}"))).isFalse();
        assertThat(AnthropicAgentProvider.contextEdited(mapper.readTree(
                "{\"context_management\":{\"applied_edits\":[{\"type\":\"x\"}]}}"))).isTrue();
        assertThat(AnthropicAgentProvider.contextEdited(mapper.readTree(
                "{\"context_management\":{\"applied_edits\":[{\"cleared_tool_uses\":2}]}}"))).isTrue();
    }

    @Test
    void asksTheProviderToClearStaleToolResults() {
        build(null);
        List<String> betaHeaders = new ArrayList<>();
        JsonNode body = captureBodyWithContext(
                new AgentContextPolicy(true, 200_000, 3, 20_000), betaHeaders);

        JsonNode edit = body.path("context_management").path("edits").get(0);
        assertThat(edit.path("type").asText()).isEqualTo("clear_tool_uses_20250919");
        assertThat(edit.path("trigger").path("type").asText()).isEqualTo("input_tokens");
        assertThat(edit.path("trigger").path("value").asInt()).isEqualTo(200_000);
        assertThat(edit.path("keep").path("type").asText()).isEqualTo("tool_uses");
        assertThat(edit.path("keep").path("value").asInt()).isEqualTo(3);
        assertThat(edit.path("clear_at_least").path("type").asText()).isEqualTo("input_tokens");
        assertThat(edit.path("clear_at_least").path("value").asInt()).isEqualTo(20_000);
        // Les paramètres d'appel restent : c'est la SORTIE d'une commande qui pèse (D-L6-8).
        assertThat(edit.has("clear_tool_inputs")).isFalse();
        assertThat(betaHeaders).contains("context-management-2025-06-27");
    }

    @Test
    void sendsNoContextManagementWhenThePolicyIsInactive() {
        build(null);
        List<String> betaHeaders = new ArrayList<>();
        JsonNode body = captureBodyWithContext(AgentContextPolicy.none(), betaHeaders);

        // Ni le champ ni l'en-tête beta : le corps est exactement celui d'avant SF-39-12.
        assertThat(body.has("context_management")).isFalse();
        assertThat(betaHeaders).isEmpty();
    }

    // --- Tenue longue : délai HTTP et réessai des refus temporaires (F-39 / SF-39-11) ------------

    /** Réponse d'échec, avec ou sans en-tête {@code Retry-After}. */
    private void respondWithStatus(int status, String retryAfterSeconds) {
        var response = withStatus(HttpStatusCode.valueOf(status));
        if (retryAfterSeconds != null) {
            response = response.header(HttpHeaders.RETRY_AFTER, retryAfterSeconds);
        }
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(response);
    }

    private void respondWithSuccess() {
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));
    }

    @Test
    void retriesAfterATooManyRequestsRefusal() {
        build(null);
        respondWithStatus(429, null);
        respondWithSuccess();

        AgentTurn turn = call();

        assertThat(turn.text()).isEqualTo("ok");
        // Deux appels : le refus temporaire n'a pas tué le tour.
        server.verify();
        assertThat(waits).hasSize(1);
    }

    @Test
    void retriesAfterAnOverloadedRefusal() {
        build(null);
        respondWithStatus(529, null);
        respondWithSuccess();

        assertThat(call().text()).isEqualTo("ok");
        server.verify();
    }

    @Test
    void givesUpOnceTheAttemptsAreExhausted() {
        build(null, 3);
        respondWithStatus(429, null);
        respondWithStatus(429, null);
        respondWithStatus(429, null);

        assertThatThrownBy(this::call).isInstanceOf(AIProviderException.class);

        // Exactement trois appels : la borne de tentatives est celle de la configuration.
        server.verify();
        assertThat(waits).hasSize(2);
    }

    @Test
    void neverRetriesAPermanentRefusal() {
        build(null);
        respondWithStatus(400, null);

        assertThatThrownBy(this::call).isInstanceOf(AIProviderException.class);

        // Un seul appel : rejouer un 400 ne ferait que le reproduire.
        server.verify();
        assertThat(waits).isEmpty();
    }

    @Test
    void translatesPromptTooLongIntoANeutralException() {
        build(null);
        // Corps réellement renvoyé par le fournisseur dans ce cas (F-117 / SF-117-02).
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatusCode.valueOf(400)).body("""
                        {"type":"error","error":{"type":"invalid_request_error",
                         "message":"prompt is too long: 250000 tokens > 200000 maximum"}}""")
                        .contentType(MediaType.APPLICATION_JSON));

        // Signal NEUTRE (pas une AIProviderException) : la boucle doit pouvoir compacter puis relancer.
        assertThatThrownBy(this::call).isInstanceOf(AgentPromptTooLongException.class);

        // Un seul appel : rejouer tel quel redonnerait le même 400 — il faut d'abord réduire.
        server.verify();
        assertThat(waits).isEmpty();
    }

    @Test
    void translatesMalformedMessageSequenceIntoANeutralException() {
        build(null);
        // Corps d'un 400 « invalid_request » STRUCTUREL (rôles non alternés) — le cœur du bug agenor
        // (F-117 / SF-117-08). Distinct de « prompt too long » : il se réassainit, il ne se compacte pas.
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatusCode.valueOf(400)).body("""
                        {"type":"error","error":{"type":"invalid_request_error",
                         "message":"messages: roles must alternate between user and assistant"}}""")
                        .contentType(MediaType.APPLICATION_JSON));

        // Signal NEUTRE distinct : la boucle doit pouvoir réassainir puis relancer, pas mourir.
        assertThatThrownBy(this::call).isInstanceOf(AgentMalformedRequestException.class);

        // Un seul appel : rejouer le même corps redonnerait le même 400 — il faut d'abord réassainir.
        server.verify();
        assertThat(waits).isEmpty();
    }

    @Test
    void keepsOtherBadRequestsAsProviderFailure() {
        build(null);
        // 400 NON structurel (modèle inconnu) : ni « prompt too long », ni séquence malformée. Reste un
        // échec fournisseur ordinaire.
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatusCode.valueOf(400)).body("""
                        {"type":"error","error":{"type":"invalid_request_error",
                         "message":"model: claude-inconnu is not a valid model"}}""")
                        .contentType(MediaType.APPLICATION_JSON));

        assertThatThrownBy(this::call).isInstanceOf(AIProviderException.class);
        server.verify();
    }

    @Test
    void sanitizesTheSequenceBeforeSendingSoRolesNeverRepeat() {
        build(null);
        // Deux messages `user` consécutifs (comme un rejeu d'agenor) : le provider doit les FUSIONNER
        // avant l'envoi — sans quoi le fournisseur renverrait un 400 (F-117 / SF-117-08).
        JsonNode body = captureBody(AgentReasoning.none(), List.of(
                AgentMessage.userText("premier"), AgentMessage.userText("second")));

        JsonNode messages = body.get("messages");
        assertThat(messages).hasSize(1);
        assertThat(messages.get(0).path("role").asText()).isEqualTo("user");
        // Les deux textes sont présents, dans l'ordre, aucun perdu.
        JsonNode content = messages.get(0).get("content");
        assertThat(content).hasSize(2);
        assertThat(content.get(0).path("text").asText()).isEqualTo("premier");
        assertThat(content.get(1).path("text").asText()).isEqualTo("second");
        // Aucun rôle consécutif dupliqué dans le corps envoyé.
        for (int i = 1; i < messages.size(); i++) {
            assertThat(messages.get(i).path("role").asText())
                    .isNotEqualTo(messages.get(i - 1).path("role").asText());
        }
    }

    @Test
    void neverRetriesAServerErrorBecauseTheCallMayHaveBeenProcessed() {
        build(null);
        respondWithStatus(500, null);

        assertThatThrownBy(this::call).isInstanceOf(AIProviderException.class);

        server.verify();
        assertThat(waits).isEmpty();
    }

    @Test
    void honoursTheRetryAfterHeader() {
        build(null);
        respondWithStatus(429, "2");
        respondWithSuccess();

        call();

        assertThat(waits).containsExactly(2_000L);
    }

    @Test
    void capsAnOutlandishRetryAfterHeader() {
        build(null);
        respondWithStatus(429, "999");
        respondWithSuccess();

        call();

        assertThat(waits).containsExactly(AgentRetryPolicy.MAX_DELAY_MS);
    }

    @Test
    void fallsBackToBackoffWhenTheRetryAfterHeaderIsNotReadable() {
        build(null);
        // Forme « date HTTP » : non interprétée, car elle exigerait une horloge commune.
        respondWithStatus(429, "Wed, 21 Oct 2026 07:28:00 GMT");
        respondWithSuccess();

        call();

        assertThat(waits).hasSize(1);
        assertThat(waits.get(0))
                .isBetween(AgentRetryPolicy.INITIAL_DELAY_MS / 2, AgentRetryPolicy.INITIAL_DELAY_MS);
    }

    @Test
    void replaysTheExactSameBodyOnRetry() {
        build(null);
        List<String> bodies = new ArrayList<>();
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andExpect(request -> bodies.add(
                        ((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString()))
                .andRespond(withStatus(HttpStatusCode.valueOf(429)));
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andExpect(request -> bodies.add(
                        ((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString()))
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));

        provider.nextTurn(new AgentTurnRequest("claude-model", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null,
                new AgentReasoning(true, "high")));

        // Marqueurs de cache et blocs signés identiques : un réessai rejoue, il ne reconstruit pas.
        assertThat(bodies).hasSize(2);
        assertThat(bodies.get(1)).isEqualTo(bodies.get(0));
    }

    // ------------------------------------------------- SF-39-20 : la recherche web, relayée

    @Test
    void declaresTheProviderSideWebToolsAlongsideOurs() {
        build(null);
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.tools[?(@.name == 'web_search')].type")
                        .value("web_search_20260209"))
                .andExpect(jsonPath("$.tools[?(@.name == 'web_fetch')].type")
                        .value("web_fetch_20260209"))
                // Les nôtres restent déclarés : les outils serveur s'ajoutent, ils ne remplacent pas.
                .andExpect(jsonPath("$.tools[?(@.name == 'read_file')]").exists())
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}
                        """, MediaType.APPLICATION_JSON));

        provider.nextTurn(new AgentTurnRequest("claude-model", "consigne",
                List.of(AgentMessage.userText("cherche")),
                List.of(new AgentTool("read_file", "Lit un fichier", java.util.Map.of("type", "object"))),
                null));

        server.verify();
    }

    @Test
    void aWebSearchResultIsNotMistakenForAToolWeMustExecute() {
        build(null);
        // Les outils serveur s'exécutent CHEZ le fournisseur : leurs blocs de résultat arrivent dans
        // la même réponse, et la gateway n'a rien à exécuter.
        respondWith("end_turn", """
                [{"type": "server_tool_use", "id": "srv_1", "name": "web_search", "input": {}},
                 {"type": "web_search_tool_result", "tool_use_id": "srv_1", "content": []},
                 {"type": "text", "text": "D'après le web…"}]""");

        AgentTurn turn = call();

        assertThat(turn.toolCalls()).isEmpty();
        assertThat(turn.text()).isEqualTo("D'après le web…");
        assertThat(turn.finished()).isTrue();
    }

    // ------------------------------------------- F-116 / SF-116-01 : l'appel modèle en flux

    /**
     * Flux SSE représentatif : raisonnement signé, texte en deux deltas, appel d'outil dont le JSON
     * d'entrée arrive en deux fragments, puis usage final et {@code stop_reason: tool_use}.
     */
    private static final String SSE_TOOL_USE = String.join("\n",
            "event: message_start",
            "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":10,"
                    + "\"cache_creation_input_tokens\":2000,\"cache_read_input_tokens\":30000,"
                    + "\"output_tokens\":5}}}",
            "",
            "event: content_block_start",
            "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":"
                    + "{\"type\":\"thinking\",\"thinking\":\"\"}}",
            "",
            "event: content_block_delta",
            "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":"
                    + "{\"type\":\"thinking_delta\",\"thinking\":\"je regarde\"}}",
            "",
            "event: content_block_delta",
            "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":"
                    + "{\"type\":\"signature_delta\",\"signature\":\"sig-1\"}}",
            "",
            "event: content_block_stop",
            "data: {\"type\":\"content_block_stop\",\"index\":0}",
            "",
            "event: content_block_start",
            "data: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":"
                    + "{\"type\":\"text\",\"text\":\"\"}}",
            "",
            "event: content_block_delta",
            "data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":"
                    + "{\"type\":\"text_delta\",\"text\":\"Je \"}}",
            "",
            "event: content_block_delta",
            "data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":"
                    + "{\"type\":\"text_delta\",\"text\":\"lis.\"}}",
            "",
            "event: content_block_stop",
            "data: {\"type\":\"content_block_stop\",\"index\":1}",
            "",
            "event: content_block_start",
            "data: {\"type\":\"content_block_start\",\"index\":2,\"content_block\":"
                    + "{\"type\":\"tool_use\",\"id\":\"tu_1\",\"name\":\"read_file\",\"input\":{}}}",
            "",
            "event: content_block_delta",
            "data: {\"type\":\"content_block_delta\",\"index\":2,\"delta\":"
                    + "{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"path\\\":\"}}",
            "",
            "event: content_block_delta",
            "data: {\"type\":\"content_block_delta\",\"index\":2,\"delta\":"
                    + "{\"type\":\"input_json_delta\",\"partial_json\":\"\\\"a.txt\\\"}\"}}",
            "",
            "event: content_block_stop",
            "data: {\"type\":\"content_block_stop\",\"index\":2}",
            "",
            "event: message_delta",
            "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"},"
                    + "\"usage\":{\"output_tokens\":20}}",
            "",
            "event: message_stop",
            "data: {\"type\":\"message_stop\"}",
            "", "");

    /** Réponse non streamée équivalente au flux {@link #SSE_TOOL_USE}. */
    private static final String JSON_TOOL_USE = """
            {"content": [
               {"type": "thinking", "thinking": "je regarde", "signature": "sig-1"},
               {"type": "text", "text": "Je lis."},
               {"type": "tool_use", "id": "tu_1", "name": "read_file", "input": {"path": "a.txt"}}],
             "stop_reason": "tool_use",
             "usage": {"input_tokens": 10, "cache_creation_input_tokens": 2000,
                       "cache_read_input_tokens": 30000, "output_tokens": 20}}
            """;

    private void respondWithSse(String sse) {
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(sse, MediaType.TEXT_EVENT_STREAM));
    }

    private void respondWithJson(String json) {
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private AgentTurn callStreamed(List<String> deltas) {
        return provider.nextTurn(
                new AgentTurnRequest("claude-model", "consigne",
                        List.of(AgentMessage.userText("bonjour")),
                        List.of(new AgentTool("read_file", "Lit un fichier",
                                java.util.Map.of("type", "object"))),
                        null),
                delta -> deltas.add(delta));
    }

    @Test
    void theStreamedTurnIsStrictlyEquivalentToTheNonStreamedOne() {
        // L'invariant central de F-116 : le streaming ne change QUE le moment d'affichage. Le tour
        // reconstitué depuis le flux doit être égal, champ pour champ, à celui de l'appel complet.
        build(null);
        respondWithSse(SSE_TOOL_USE);
        AgentTurn streamed = callStreamed(new ArrayList<>());

        build(null);
        respondWithJson(JSON_TOOL_USE);
        AgentTurn nonStreamed = provider.nextTurn(new AgentTurnRequest("claude-model", "consigne",
                List.of(AgentMessage.userText("bonjour")),
                List.of(new AgentTool("read_file", "Lit un fichier", java.util.Map.of("type", "object"))),
                null));

        assertThat(streamed).isEqualTo(nonStreamed);
        // …et, explicitement, chacun des champs qui font l'équivalence.
        assertThat(streamed.text()).isEqualTo("Je lis.");
        assertThat(streamed.finished()).isFalse();
        assertThat(streamed.truncated()).isFalse();
        assertThat(streamed.toolCalls()).hasSize(1);
        assertThat(streamed.toolCalls().get(0).name()).isEqualTo("read_file");
        assertThat(streamed.toolCalls().get(0).input().path("path").asText()).isEqualTo("a.txt");
        assertThat(streamed.reasoning()).containsExactly(
                new AgentContentBlock.Reasoning("je regarde", "sig-1"));
        assertThat(streamed.inputTokens()).isEqualTo(32_010);
        assertThat(streamed.outputTokens()).isEqualTo(20);
        assertThat(streamed.cacheReadTokens()).isEqualTo(30_000);
        assertThat(streamed.cacheWriteTokens()).isEqualTo(2_000);
    }

    @Test
    void pushesTextDeltasInOrderAndNeverTheReasoning() {
        build(null);
        respondWithSse(SSE_TOOL_USE);
        List<String> deltas = new ArrayList<>();

        callStreamed(deltas);

        // Le texte défile fragment par fragment, dans l'ordre ; le raisonnement n'y figure jamais.
        assertThat(deltas).containsExactly("Je ", "lis.");
    }

    @Test
    void reconstructsUsageFromStartAndTheFinalOutputFromMessageDelta() {
        build(null);
        respondWithSse(SSE_TOOL_USE);

        AgentTurn turn = callStreamed(new ArrayList<>());

        // L'entrée et le cache viennent de message_start ; la sortie FINALE de message_delta (20),
        // pas la valeur initiale de message_start (5).
        assertThat(turn.outputTokens()).isEqualTo(20);
        assertThat(turn.inputTokens()).isEqualTo(32_010);
    }

    @Test
    void marksAStreamedTurnTruncatedWhenItHitsTheOutputCap() {
        build(null);
        respondWithSse(String.join("\n",
                "data: {\"type\":\"message_start\",\"message\":{\"usage\":"
                        + "{\"input_tokens\":1,\"output_tokens\":1}}}",
                "",
                "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":"
                        + "{\"type\":\"text\",\"text\":\"\"}}",
                "",
                "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":"
                        + "{\"type\":\"text_delta\",\"text\":\"Je vais créer\"}}",
                "",
                "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"max_tokens\"},"
                        + "\"usage\":{\"output_tokens\":8}}",
                "",
                "data: {\"type\":\"message_stop\"}",
                "", ""));

        AgentTurn turn = callStreamed(new ArrayList<>());

        assertThat(turn.truncated()).isTrue();
        assertThat(turn.finished()).isTrue();
    }

    @Test
    void sendsTheSameBodyAsTheNonStreamedPathPlusStreamTrue() {
        build(null);
        java.util.concurrent.atomic.AtomicReference<String> captured =
                new java.util.concurrent.atomic.AtomicReference<>();
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> captured.set(
                        ((org.springframework.mock.http.client.MockClientHttpRequest) request)
                                .getBodyAsString()))
                .andRespond(withSuccess(SSE_TOOL_USE, MediaType.TEXT_EVENT_STREAM));

        callStreamed(new ArrayList<>());

        try {
            JsonNode body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(captured.get());
            // Le flux est demandé…
            assertThat(body.path("stream").asBoolean()).isTrue();
            // …et le préfixe caché est intact : système en liste de blocs marquée, dernier bloc du
            // dernier message marqué. Le corps est celui du non streamé + `stream:true`.
            assertThat(body.path("system").get(0).path("cache_control").path("type").asText())
                    .isEqualTo("ephemeral");
            // TTL 1 h porté aussi sur le chemin streamé (F-130 / SF-130-01) : le corps est celui du
            // non streamé + `stream:true`, le marqueur ne bouge pas.
            assertThat(body.path("system").get(0).path("cache_control").path("ttl").asText())
                    .isEqualTo("1h");
            JsonNode messages = body.get("messages");
            assertThat(messages.get(messages.size() - 1).get("content").get(0)
                    .path("cache_control").path("type").asText()).isEqualTo("ephemeral");
            assertThat(messages.get(messages.size() - 1).get("content").get(0)
                    .path("cache_control").path("ttl").asText()).isEqualTo("1h");
            // Le MÊME nombre de marqueurs que le non streamé (SF-39-01) : le flux n'en ajoute
            // aucun. Trois depuis F-134 / SF-134-02 — outils, consigne, dernier bloc.
            assertThat(captured.get().split("cache_control", -1).length - 1).isEqualTo(3);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void retriesTheStreamedCallAfterATemporaryRefusalWithTheSameBody() {
        build(null);
        List<String> bodies = new ArrayList<>();
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andExpect(request -> bodies.add(
                        ((org.springframework.mock.http.client.MockClientHttpRequest) request)
                                .getBodyAsString()))
                .andRespond(withStatus(HttpStatusCode.valueOf(429)));
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andExpect(request -> bodies.add(
                        ((org.springframework.mock.http.client.MockClientHttpRequest) request)
                                .getBodyAsString()))
                .andRespond(withSuccess(SSE_TOOL_USE, MediaType.TEXT_EVENT_STREAM));

        AgentTurn turn = callStreamed(new ArrayList<>());

        // Le refus temporaire est rejoué exactement comme le non streamé, corps identique.
        assertThat(turn.text()).isEqualTo("Je lis.");
        assertThat(waits).hasSize(1);
        assertThat(bodies).hasSize(2);
        assertThat(bodies.get(1)).isEqualTo(bodies.get(0));
        server.verify();
    }

    @Test
    void fallsBackToTheFullCallWhenTheProviderRefusesTheStream() {
        build(null);
        // Refus permanent du flux (400) : au lieu de tuer le tour, on retombe sur l'appel complet.
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andRespond(withStatus(HttpStatusCode.valueOf(400)));
        respondWithJson(JSON_TOOL_USE);

        AgentTurn turn = callStreamed(new ArrayList<>());

        assertThat(turn.text()).isEqualTo("Je lis.");
        assertThat(turn.toolCalls()).hasSize(1);
        server.verify();
    }

    @Test
    void fallsBackToTheFullCallWhenTheStreamIsCutBeforeTheEnd() {
        build(null);
        // Flux coupé : la ligne `message_stop` n'arrive jamais.
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andRespond(withSuccess(String.join("\n",
                        "data: {\"type\":\"message_start\",\"message\":{\"usage\":"
                                + "{\"input_tokens\":1,\"output_tokens\":1}}}",
                        "",
                        "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":"
                                + "{\"type\":\"text\",\"text\":\"\"}}",
                        "",
                        "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":"
                                + "{\"type\":\"text_delta\",\"text\":\"Je li\"}}",
                        "", ""), MediaType.TEXT_EVENT_STREAM));
        respondWithJson(JSON_TOOL_USE);

        AgentTurn turn = callStreamed(new ArrayList<>());

        // Repli propre sur l'appel complet : le tour n'est pas perdu.
        assertThat(turn.text()).isEqualTo("Je lis.");
        server.verify();
    }

    @Test
    void doesNotFallBackWhenTemporaryRefusalsAreExhausted() {
        build(null, 3);
        // 429 sur les trois tentatives streamées : c'est une surcharge, pas un refus du flux — on ne
        // gaspille pas un appel complet de repli qui échouerait de la même manière.
        respondWithStatus(429, null);
        respondWithStatus(429, null);
        respondWithStatus(429, null);

        assertThatThrownBy(() -> callStreamed(new ArrayList<>()))
                .isInstanceOf(AIProviderException.class);
        server.verify();
        assertThat(waits).hasSize(2);
    }

    // ------------------------------------------------- SF-121-15 : lecture multimodale (images / PDF)

    @Test
    void declaresTheMediaTypesTheProviderCanSee() {
        build(null);
        assertThat(provider.supportedMediaTypes())
                .containsExactlyInAnyOrder("image/png", "image/jpeg", "image/gif", "image/webp",
                        "application/pdf");
    }

    @Test
    void theInterfaceAssumesNoMultimodalCapabilityByDefault() {
        // Provider Independence : un fournisseur muet n'induit aucun comportement multimodal.
        AiAgentProvider mute = request -> null;
        assertThat(mute.supportedMediaTypes()).isEmpty();
    }

    @Test
    void encodesAnImageToolResultAsAContentArrayWithABase64ImageBlock() {
        build(null);
        AgentContentBlock image = new AgentContentBlock.Image("image/png", "QUJD");
        AgentMessage toolResult = AgentMessage.toolResults(List.of(
                new AgentContentBlock.ToolResult("call-1", "Image image/png lue.", false,
                        List.of(image, new AgentContentBlock.Text("Image image/png lue.")))));
        JsonNode body = captureBody(AgentReasoning.none(), List.of(toolResult));

        JsonNode result = body.path("messages").get(0).path("content").get(0);
        assertThat(result.path("type").asText()).isEqualTo("tool_result");
        assertThat(result.path("content").isArray()).isTrue();
        JsonNode img = result.path("content").get(0);
        assertThat(img.path("type").asText()).isEqualTo("image");
        assertThat(img.path("source").path("type").asText()).isEqualTo("base64");
        assertThat(img.path("source").path("media_type").asText()).isEqualTo("image/png");
        assertThat(img.path("source").path("data").asText()).isEqualTo("QUJD");
        assertThat(result.path("content").get(1).path("type").asText()).isEqualTo("text");
    }

    @Test
    void anOversizedImageReplayedInAToolResultIsReducedBeforeSending() throws Exception {
        // F-310 / SF-310-01 : une image rangée dans un ruban avant le correctif est réduite à son rejeu.
        build(null);
        java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(3022, 1744,
                java.awt.image.BufferedImage.TYPE_INT_RGB), "png", png);
        AgentContentBlock image = new AgentContentBlock.Image("image/png",
                java.util.Base64.getEncoder().encodeToString(png.toByteArray()));
        JsonNode body = captureBody(AgentReasoning.none(), List.of(AgentMessage.toolResults(List.of(
                new AgentContentBlock.ToolResult("call-1", "Image lue.", false, List.of(image))))));

        JsonNode source = body.path("messages").get(0).path("content").get(0).path("content").get(0).path("source");
        java.awt.image.BufferedImage sent = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(
                java.util.Base64.getDecoder().decode(source.path("data").asText())));
        assertThat(sent.getWidth()).isLessThanOrEqualTo(3000);
        assertThat(sent.getHeight()).isLessThanOrEqualTo(3000);
    }

    @Test
    void anImageRefusalIsNotAMalformedSequence() {
        build(null);
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatusCode.valueOf(400)).body("""
                        {"type":"error","error":{"type":"invalid_request_error",
                         "message":"messages.13.content.0.image.source.base64.data: At least one of the image dimensions exceed max allowed size for many-image requests: 3000 pixels"}}""")
                        .contentType(MediaType.APPLICATION_JSON));

        assertThatThrownBy(this::call).isInstanceOf(AgentImageRejectedException.class);
        server.verify();
    }

    @Test
    void encodesADocumentToolResultAsABase64DocumentBlock() {
        build(null);
        AgentContentBlock pdf = new AgentContentBlock.Document("application/pdf", "JVBERi0=");
        AgentMessage toolResult = AgentMessage.toolResults(List.of(
                new AgentContentBlock.ToolResult("call-2", "Document application/pdf lu.", false,
                        List.of(pdf))));
        JsonNode body = captureBody(AgentReasoning.none(), List.of(toolResult));

        JsonNode doc = body.path("messages").get(0).path("content").get(0).path("content").get(0);
        assertThat(doc.path("type").asText()).isEqualTo("document");
        assertThat(doc.path("source").path("type").asText()).isEqualTo("base64");
        assertThat(doc.path("source").path("media_type").asText()).isEqualTo("application/pdf");
        assertThat(doc.path("source").path("data").asText()).isEqualTo("JVBERi0=");
    }

    @Test
    void keepsAPlainTextToolResultAsAStringContent() {
        // Non-régression : sans sous-blocs média, le `content` reste une CHAÎNE, comme avant SF-121-15.
        build(null);
        AgentMessage toolResult = AgentMessage.toolResults(List.of(
                new AgentContentBlock.ToolResult("call-3", "contenu texte", false)));
        JsonNode body = captureBody(AgentReasoning.none(), List.of(toolResult));

        JsonNode result = body.path("messages").get(0).path("content").get(0);
        assertThat(result.path("type").asText()).isEqualTo("tool_result");
        assertThat(result.path("content").isTextual()).isTrue();
        assertThat(result.path("content").asText()).isEqualTo("contenu texte");
    }

    // ------------------------------------------------- F-188 / SF-188-01 : preuves web gardées

    private static final String WEB_CONTENT = """
            [{"type": "thinking", "thinking": "je cherche", "signature": "sig-1"},
             {"type": "server_tool_use", "id": "srvtoolu_1", "name": "web_search",
              "input": {"query": "calendrier EKS 1.31"}},
             {"type": "web_search_tool_result", "tool_use_id": "srvtoolu_1",
              "content": [{"type": "web_search_result", "url": "https://docs.aws.amazon.com/eks",
                           "title": "EKS", "encrypted_content": "ENC123", "page_age": "2026"}]},
             {"type": "text", "text": "La fin du support standard est le 26 novembre."},
             {"type": "tool_use", "id": "tu_1", "name": "bash", "input": {"command": "ls"}}]""";

    @Test
    void keepsServerToolBlocksInOrderWithTheReasoning() {
        build(null);
        respondWith("tool_use", WEB_CONTENT);

        AgentTurn turn = call();

        assertThat(turn.reasoning()).hasSize(3);
        assertThat(turn.reasoning().get(0)).isInstanceOf(AgentContentBlock.Reasoning.class);
        AgentContentBlock.ServerTool use = (AgentContentBlock.ServerTool) turn.reasoning().get(1);
        AgentContentBlock.ServerTool result = (AgentContentBlock.ServerTool) turn.reasoning().get(2);
        assertThat(use.raw().path("type").asText()).isEqualTo("server_tool_use");
        assertThat(result.raw().path("content").get(0).path("encrypted_content").asText()).isEqualTo("ENC123");
        assertThat(turn.toolCalls()).singleElement().satisfies(c -> assertThat(c.name()).isEqualTo("bash"));
        assertThat(turn.paused()).isFalse();
        server.verify();
    }

    @Test
    void replaysServerToolBlocksVerbatimOnTheNextCall() {
        build(null);
        respondWith("tool_use", WEB_CONTENT);
        AgentTurn first = call();

        List<AgentContentBlock> assistant = new ArrayList<>(first.reasoning());
        assistant.add(new AgentContentBlock.Text(first.text()));
        first.toolCalls().forEach(c -> assistant.add(new AgentContentBlock.ToolUse(c.id(), c.name(), c.input())));
        server.reset();
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.messages[1].role").value("assistant"))
                .andExpect(jsonPath("$.messages[1].content[1].type").value("server_tool_use"))
                .andExpect(jsonPath("$.messages[1].content[1].input.query").value("calendrier EKS 1.31"))
                .andExpect(jsonPath("$.messages[1].content[2].type").value("web_search_tool_result"))
                .andExpect(jsonPath("$.messages[1].content[2].content[0].encrypted_content").value("ENC123"))
                .andExpect(jsonPath("$.messages[1].content[2].cache_control").doesNotExist())
                .andRespond(withSuccess("""
                        {"content": [{"type": "text", "text": "fini"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 10, "output_tokens": 2}}""", MediaType.APPLICATION_JSON));

        provider.nextTurn(new AgentTurnRequest("claude-model", "consigne", List.of(
                AgentMessage.userText("bonjour"),
                AgentMessage.assistant(assistant),
                AgentMessage.toolResults(List.of(new AgentContentBlock.ToolResult("tu_1", "ok", false)))),
                List.of(), null));

        server.verify();
    }

    @Test
    void aPauseIsNotTheEndOfTheTurn() {
        build(null);
        respondWith("pause_turn", """
                [{"type": "server_tool_use", "id": "srvtoolu_2", "name": "web_search", "input": {"query": "x"}}]""");

        AgentTurn turn = call();

        assertThat(turn.paused()).isTrue();
        assertThat(turn.finished()).isFalse();
        assertThat(turn.toolCalls()).isEmpty();
        assertThat(turn.reasoning()).singleElement().isInstanceOf(AgentContentBlock.ServerTool.class);
    }

    @Test
    void serverBlocksBeforeAFallbackAreDropped() {
        build(null);
        respondWith("end_turn", """
                [{"type": "server_tool_use", "id": "srvtoolu_3", "name": "web_search", "input": {"query": "x"}},
                 {"type": "fallback", "from": {"model": "a"}, "to": {"model": "b"}},
                 {"type": "text", "text": "réponse du modèle de repli"}]""");

        AgentTurn turn = call();

        assertThat(turn.reasoning()).isEmpty();
        assertThat(turn.text()).isEqualTo("réponse du modèle de repli");
    }

    @Test
    void aStreamedServerToolUseGetsItsInput() {
        buildWith(AgentApiFeaturesProperties.defaults());
        String sse = String.join("\n",
                "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":1}}}",
                "",
                "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":"
                        + "{\"type\":\"server_tool_use\",\"id\":\"srvtoolu_4\",\"name\":\"web_search\",\"input\":{}}}",
                "",
                "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":"
                        + "{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"query\\\": \\\"eks\\\"}\"}}",
                "",
                "data: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":"
                        + "{\"type\":\"web_search_tool_result\",\"tool_use_id\":\"srvtoolu_4\",\"content\":[]}}",
                "",
                "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"pause_turn\"},"
                        + "\"usage\":{\"output_tokens\":1}}",
                "",
                "data: {\"type\":\"message_stop\"}",
                "");
        server.expect(requestTo(URL)).andRespond(withSuccess(sse, MediaType.TEXT_EVENT_STREAM));

        AgentTurn turn = streamWith("claude-opus-5-5", null, List.of(AgentMessage.userText("bonjour")));

        assertThat(turn.paused()).isTrue();
        assertThat(turn.reasoning()).hasSize(2);
        assertThat(((AgentContentBlock.ServerTool) turn.reasoning().get(0)).raw().path("input").path("query").asText())
                .isEqualTo("eks");
    }

    @Test
    void ourOwnToolResultIsNotAServerBlock() {
        assertThat(AnthropicAgentProvider.isServerToolBlock("tool_result")).isFalse();
        assertThat(AnthropicAgentProvider.isServerToolBlock("web_fetch_tool_result")).isTrue();
        assertThat(AnthropicAgentProvider.isServerToolBlock("server_tool_use")).isTrue();
        assertThat(AnthropicAgentProvider.isServerToolBlock("tool_use")).isFalse();
    }

    // ------------------------------------------------- F-172 / SF-172-07 : emballement

    /** Horloge simulée : chaque lecture avance de 20 s — un contrôle du détecteur = 3 000 jetons estimés. */
    private void runawayClock() {
        java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong();
        provider.useRunawayClock(() -> now.addAndGet(20_000L), 5L);
    }

    private static String pings(int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) {
            sb.append("data: {\"type\":\"ping\"}\n\n");
        }
        return sb.toString();
    }

    /** Raisonnement caché qui ne rend jamais rien (diagnostic du 2026-11-05) : 3 événements, puis le silence. */
    private static final String RUNAWAY_SSE = String.join("\n",
            "data: {\"type\":\"message_start\",\"message\":{\"model\":\"claude-opus-5-5\","
                    + "\"usage\":{\"input_tokens\":100,\"cache_read_input_tokens\":180000,"
                    + "\"cache_creation_input_tokens\":50,\"output_tokens\":1}}}",
            "",
            "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":"
                    + "{\"type\":\"thinking\",\"thinking\":\"\"}}",
            "",
            "") + pings(12) + String.join("\n",
            "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":"
                    + "{\"type\":\"signature_delta\",\"signature\":\"sig\"}}",
            "",
            "data: {\"type\":\"content_block_stop\",\"index\":0}",
            "",
            "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"max_tokens\"},"
                    + "\"usage\":{\"output_tokens\":32768}}",
            "",
            "data: {\"type\":\"message_stop\"}",
            "");

    /** Le même message, renvoyé : il répond tout de suite. */
    private static final String ANSWER_SSE = String.join("\n",
            "data: {\"type\":\"message_start\",\"message\":{\"model\":\"claude-opus-5-5\","
                    + "\"usage\":{\"input_tokens\":100,\"cache_read_input_tokens\":180050,\"output_tokens\":1}}}",
            "",
            "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":"
                    + "{\"type\":\"text\",\"text\":\"\"}}",
            "",
            "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":"
                    + "{\"type\":\"text_delta\",\"text\":\"Réponse\"}}",
            "",
            "") + pings(12) + String.join("\n",
            "data: {\"type\":\"content_block_stop\",\"index\":0}",
            "",
            "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},"
                    + "\"usage\":{\"output_tokens\":500}}",
            "",
            "data: {\"type\":\"message_stop\"}",
            "");

    private AgentTurn streamOpus(List<String> screen) {
        return provider.nextTurn(new AgentTurnRequest("claude-opus-5-5", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null, new AgentReasoning(true, "high")),
                screen::add);
    }

    @Test
    void aRunawayCallIsCutAndRelaunchedOnceWithTheSameBody() {
        buildWith(AgentApiFeaturesProperties.defaults());
        runawayClock();
        List<String> bodies = new ArrayList<>();
        org.springframework.test.web.client.RequestMatcher capture = request -> bodies.add(
                ((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString());
        server.expect(requestTo(URL)).andExpect(capture)
                .andRespond(withSuccess(RUNAWAY_SSE, MediaType.TEXT_EVENT_STREAM));
        server.expect(requestTo(URL)).andExpect(capture)
                .andRespond(withSuccess(ANSWER_SSE, MediaType.TEXT_EVENT_STREAM));
        List<String> screen = new ArrayList<>();

        AgentTurn turn = streamOpus(screen);

        server.verify();
        assertThat(bodies).hasSize(2);
        assertThat(bodies.get(1)).isEqualTo(bodies.get(0));
        assertThat(turn.text()).isEqualTo("Réponse");
        assertThat(turn.truncated()).isFalse();
        assertThat(turn.runawayRelaunches()).isEqualTo(1);
        // L'appel coupé n'a rien montré : seul le texte de la relance est parti à l'écran.
        assertThat(String.join("", screen)).isEqualTo("Réponse");
        // Son usage est compté : entrée exacte (message_start), sortie estimée au-delà du seuil.
        assertThat(turn.inputTokens()).isEqualTo(180_150 + 180_150);
        assertThat(turn.cacheReadTokens()).isEqualTo(180_000 + 180_050);
        assertThat(turn.cacheWriteTokens()).isEqualTo(50);
        assertThat(turn.outputTokens()).isGreaterThan(500 + 16_000).isLessThan(500 + 32_768);
        assertThat(turn.usageByModel()).hasSize(2);
        assertThat(turn.usageByModel().stream().mapToInt(AgentTurn.ModelUsage::outputTokens).sum())
                .isEqualTo(turn.outputTokens());
    }

    @Test
    void aSecondRunawayGivesUpWithoutAThirdCall() {
        buildWith(AgentApiFeaturesProperties.defaults());
        runawayClock();
        server.expect(ExpectedCount.times(2), requestTo(URL))
                .andRespond(withSuccess(RUNAWAY_SSE, MediaType.TEXT_EVENT_STREAM));

        assertThatThrownBy(() -> streamOpus(new ArrayList<>()))
                .isInstanceOfSatisfying(AgentRunawayException.class, ex -> {
                    assertThat(ex.inputTokens()).isEqualTo(2 * 180_150);
                    assertThat(ex.cacheReadTokens()).isEqualTo(2 * 180_000);
                    assertThat(ex.outputTokens()).isGreaterThan(2 * 16_000);
                });
        server.verify();
    }

    @Test
    void aLongReasoningThatEndsInTextIsNeverCut() {
        buildWith(AgentApiFeaturesProperties.defaults());
        runawayClock();
        // 4 événements de silence (≈ 12 000 jetons estimés), puis la réponse, puis un long flux.
        String sse = String.join("\n",
                "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":10,\"output_tokens\":1}}}",
                "",
                "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":"
                        + "{\"type\":\"thinking\",\"thinking\":\"\"}}",
                "",
                "") + pings(2) + String.join("\n",
                "data: {\"type\":\"content_block_stop\",\"index\":0}",
                "",
                "data: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":"
                        + "{\"type\":\"text\",\"text\":\"\"}}",
                "",
                "data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":"
                        + "{\"type\":\"text_delta\",\"text\":\"Fin\"}}",
                "",
                "") + pings(20) + String.join("\n",
                "data: {\"type\":\"content_block_stop\",\"index\":1}",
                "",
                "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},"
                        + "\"usage\":{\"output_tokens\":15000}}",
                "",
                "data: {\"type\":\"message_stop\"}",
                "");
        server.expect(requestTo(URL)).andRespond(withSuccess(sse, MediaType.TEXT_EVENT_STREAM));

        AgentTurn turn = streamOpus(new ArrayList<>());

        server.verify();
        assertThat(turn.text()).isEqualTo("Fin");
        assertThat(turn.runawayRelaunches()).isZero();
        assertThat(turn.outputTokens()).isEqualTo(15_000);
    }

    @Test
    void aToolBeingWrittenIsNeverCut() {
        buildWith(AgentApiFeaturesProperties.defaults());
        runawayClock();
        String sse = String.join("\n",
                "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":10,\"output_tokens\":1}}}",
                "",
                "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":"
                        + "{\"type\":\"tool_use\",\"id\":\"tu_1\",\"name\":\"write_file\",\"input\":{}}}",
                "",
                "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":"
                        + "{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"path\\\":\\\"a.txt\\\"\"}}",
                "",
                "") + pings(20) + String.join("\n",
                "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":"
                        + "{\"type\":\"input_json_delta\",\"partial_json\":\"}\"}}",
                "",
                "data: {\"type\":\"content_block_stop\",\"index\":0}",
                "",
                "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"},"
                        + "\"usage\":{\"output_tokens\":20000}}",
                "",
                "data: {\"type\":\"message_stop\"}",
                "");
        server.expect(requestTo(URL)).andRespond(withSuccess(sse, MediaType.TEXT_EVENT_STREAM));

        AgentTurn turn = streamOpus(new ArrayList<>());

        server.verify();
        assertThat(turn.toolCalls()).hasSize(1);
        assertThat(turn.toolCalls().get(0).name()).isEqualTo("write_file");
        assertThat(turn.runawayRelaunches()).isZero();
    }

    @Test
    void theKillSwitchLeavesARunawayToTheOutputCap() {
        buildWith(new AgentApiFeaturesProperties(null, null, null, null, null, null, null, null, false, null,
                null, null, null, null, null));
        runawayClock();
        server.expect(requestTo(URL)).andRespond(withSuccess(RUNAWAY_SSE, MediaType.TEXT_EVENT_STREAM));

        AgentTurn turn = streamOpus(new ArrayList<>());

        server.verify();
        assertThat(turn.truncated()).isTrue();
        assertThat(turn.runawayRelaunches()).isZero();
        assertThat(turn.outputTokens()).isEqualTo(32_768);
    }

    @Test
    void aThresholdAboveTheCapIsNotWatched() {
        // Seuil au-dessus du plafond de l'appel (32 768) : rien à surveiller.
        buildWith(new AgentApiFeaturesProperties(null, null, null, null, null, null, null, null, null, 40_000,
                null, null, null, null, null));
        runawayClock();
        server.expect(requestTo(URL)).andRespond(withSuccess(RUNAWAY_SSE, MediaType.TEXT_EVENT_STREAM));

        AgentTurn turn = streamOpus(new ArrayList<>());

        server.verify();
        assertThat(turn.truncated()).isTrue();
        assertThat(turn.runawayRelaunches()).isZero();
    }

    // ------------------------------------------------- F-315 / SF-315-01 : durée du cache des messages

    private static final Map<String, Object> TOOL_SCHEMA = Map.of("type", "object");

    /** Conversation longue (deux marqueurs de messages), consigne en deux blocs, outils : la forme du terminal. */
    private JsonNode terminalBody(String ttl, AgentCallShape shape) {
        buildWith(new AgentApiFeaturesProperties(null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, ttl));
        List<AgentMessage> messages = new ArrayList<>();
        for (int i = 0; i < 41; i++) {
            messages.add(i % 2 == 0 ? AgentMessage.userText("question " + i)
                    : new AgentMessage("assistant", List.of(new AgentContentBlock.Text("réponse " + i))));
        }
        java.util.concurrent.atomic.AtomicReference<JsonNode> sent = new java.util.concurrent.atomic.AtomicReference<>();
        server.expect(requestTo(URL))
                .andExpect(request -> sent.set(new com.fasterxml.jackson.databind.ObjectMapper().readTree(
                        ((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString())))
                .andRespond(withSuccess("""
                        {"content": [{"type":"text","text":"ok"}], "stop_reason": "end_turn",
                         "usage": {"input_tokens": 1, "output_tokens": 1}}""", MediaType.APPLICATION_JSON));
        provider.nextTurn(new AgentTurnRequest("claude-opus-5-5", "commune|propre", messages,
                List.of(new AgentTool("run", "lance", TOOL_SCHEMA)), null, AgentReasoning.none(), null, null, shape)
                .withSystemCacheSplit(8));
        return sent.get();
    }

    /** Durées posées, dans l'ordre où le fournisseur rend la requête : outils, consigne, messages. */
    private static List<String> ttlsInRenderOrder(JsonNode body) {
        List<String> ttls = new ArrayList<>();
        List<JsonNode> blocks = new ArrayList<>();
        body.path("tools").forEach(blocks::add);
        body.path("system").forEach(blocks::add);
        body.path("messages").forEach(m -> m.path("content").forEach(blocks::add));
        for (JsonNode block : blocks) {
            if (block.has("cache_control")) {
                ttls.add(block.path("cache_control").path("ttl").asText("5m"));
            }
        }
        return ttls;
    }

    private static JsonNode withoutMarkers(JsonNode body) {
        JsonNode copy = body.deepCopy();
        copy.findParents("cache_control")
                .forEach(n -> ((com.fasterxml.jackson.databind.node.ObjectNode) n).remove("cache_control"));
        return copy;
    }

    @Test
    void closeCallsKeepTheHeadForAnHourAndTheMessagesForFiveMinutes() {
        // Long avant court, quatre marqueurs au plus : les deux règles du fournisseur.
        assertThat(ttlsInRenderOrder(terminalBody(null, AgentCallShape.conversation())))
                .containsExactly("1h", "1h", "5m", "5m");
    }

    @Test
    void theRollbackSettingAndTheOtherCallersKeepOneHourEverywhere() {
        assertThat(ttlsInRenderOrder(terminalBody("1h", AgentCallShape.conversation())))
                .containsExactly("1h", "1h", "1h", "1h");
        assertThat(ttlsInRenderOrder(terminalBody(null, AgentCallShape.standard())))
                .containsExactly("1h", "1h", "1h", "1h");
    }

    @Test
    void theContentSentToTheModelIsStrictlyIdenticalWhateverTheDuration() {
        JsonNode shortBody = terminalBody("5m", AgentCallShape.conversation());
        JsonNode longBody = terminalBody("1h", AgentCallShape.conversation());

        assertThat(shortBody).isNotEqualTo(longBody);
        assertThat(withoutMarkers(shortBody)).isEqualTo(withoutMarkers(longBody));
    }

    @Test
    void anUnknownDurationFallsBackToOneHour() {
        assertThat(new AgentApiFeaturesProperties(null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, "24h").shortMessageCache()).isFalse();
        assertThat(AgentApiFeaturesProperties.defaults().shortMessageCache()).isTrue();
    }

    @Test
    void readsTheBilledDurationOfCacheWrites() {
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"content": [{"type":"text","text":"ok"}], "stop_reason": "end_turn",
                 "usage": {"input_tokens": 1, "output_tokens": 1, "cache_creation_input_tokens": 100,
                           "cache_creation": {"ephemeral_5m_input_tokens": 70, "ephemeral_1h_input_tokens": 30}}}""",
                MediaType.APPLICATION_JSON));

        AgentTurn turn = call();

        assertThat(turn.cacheWriteTokens()).isEqualTo(100);
        assertThat(turn.cacheWriteShortTokens()).isEqualTo(70);
    }

    @Test
    void readsTheBilledDurationPerAttemptAndFromTheStream() {
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"model": "claude-opus-4-8", "content": [{"type":"text","text":"ok"}], "stop_reason": "end_turn",
                 "usage": {"input_tokens": 1, "output_tokens": 1, "iterations": [
                   {"type":"message","model":"claude-opus-5-5","cache_creation_input_tokens": 10,
                    "cache_creation": {"ephemeral_5m_input_tokens": 10}},
                   {"type":"fallback_message","model":"claude-opus-4-8","cache_creation_input_tokens": 50,
                    "cache_creation": {"ephemeral_5m_input_tokens": 40, "ephemeral_1h_input_tokens": 10}}]}}""",
                MediaType.APPLICATION_JSON));
        AgentTurn turn = call();
        assertThat(turn.usageByModel()).extracting(AgentTurn.ModelUsage::cacheWriteShortTokens)
                .containsExactly(10, 40);
        assertThat(turn.cacheWriteShortTokens()).isEqualTo(50);

        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess(String.join("\n",
                "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":1,\"output_tokens\":1,"
                        + "\"cache_creation_input_tokens\":9,"
                        + "\"cache_creation\":{\"ephemeral_5m_input_tokens\":9,\"ephemeral_1h_input_tokens\":0}}}}", "",
                "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}", "",
                "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"ok\"}}", "",
                "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":2}}", "",
                "data: {\"type\":\"message_stop\"}", "", ""), MediaType.TEXT_EVENT_STREAM));
        AgentTurn streamed = provider.nextTurn(new AgentTurnRequest("claude-model", "consigne",
                List.of(AgentMessage.userText("bonjour")), List.of(), null), delta -> { });
        assertThat(streamed.cacheWriteShortTokens()).isEqualTo(9);
    }

    @Test
    void aWriteWithoutItsDurationIsCountedAtTheLongRate() {
        build(null);
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"content": [{"type":"text","text":"ok"}], "stop_reason": "end_turn",
                 "usage": {"input_tokens": 1, "output_tokens": 1, "cache_creation_input_tokens": 100}}""",
                MediaType.APPLICATION_JSON));
        assertThat(call().cacheWriteShortTokens()).isZero();
    }
}
