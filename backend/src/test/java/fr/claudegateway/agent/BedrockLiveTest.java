package fr.claudegateway.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.ai.AnthropicProperties;
import fr.claudegateway.ai.AnthropicProvider;
import fr.claudegateway.ai.ChatCompletionRequest;
import fr.claudegateway.ai.ChatCompletionResult;
import fr.claudegateway.ai.ChatMessage;
import fr.claudegateway.ai.ChatRole;
import fr.claudegateway.ai.bedrock.BedrockChannel;
import fr.claudegateway.ai.bedrock.BedrockProperties;

/**
 * F-277 / SF-277-01 — vrais appels Bedrock, à quelques centimes (Haiku 5.5). <b>Manuel</b> : ne tourne qu'avec
 * {@code BEDROCK_LIVE_TEST=1} et des identifiants AWS ({@code AWS_PROFILE}). Jamais dans la suite courante.
 */
@EnabledIfEnvironmentVariable(named = "BEDROCK_LIVE_TEST", matches = "1")
class BedrockLiveTest {

    private static final String MODEL = "claude-haiku-5-5";

    private final AnthropicProperties anthropic = new AnthropicProperties("unused", null, null, null, null, 200, 200,
            Duration.ofSeconds(60), Duration.ofSeconds(60), 2);
    private final BedrockChannel channel = new BedrockChannel(BedrockProperties.defaults());

    @Test
    void agentTurnNonStreamedAndStreamed() {
        AnthropicAgentProvider agent = new AnthropicAgentProvider(channel.anthropicProperties(anthropic),
                AgentApiFeaturesProperties.defaults(), channel.restClientBuilder(RestClient.builder()));
        AgentTurnRequest request = new AgentTurnRequest(MODEL, "Réponds en trois mots.",
                List.of(AgentMessage.userText("Dis bonjour.")), List.of(), null);

        AgentTurn plain = agent.nextTurn(request);
        StringBuilder screen = new StringBuilder();
        AgentTurn streamed = agent.nextTurn(request, screen::append);

        assertThat(plain.text()).isNotBlank();
        assertThat(plain.servedModel()).isEqualTo(MODEL);
        assertThat(streamed.text()).isNotBlank();
        assertThat(screen.toString()).isEqualTo(streamed.text());
        assertThat(streamed.outputTokens()).isPositive();
    }

    /**
     * Le corps réel de l'Atelier sur Opus 5.5 : outils serveur, diagnostic, repli serveur, liaison du raisonnement,
     * notes de progression et effort explicite sont tous demandés — le canal doit les nettoyer et aboutir.
     */
    @Test
    void fullAtelierBodyOnOpus55IsAccepted() {
        AnthropicAgentProvider agent = new AnthropicAgentProvider(channel.anthropicProperties(anthropic),
                AgentApiFeaturesProperties.defaults(), channel.restClientBuilder(RestClient.builder()));
        AgentTurnRequest request = new AgentTurnRequest("claude-opus-5-5", "Réponds en un mot.",
                List.of(AgentMessage.userText("Dis oui.")),
                List.of(new AgentTool("noter", "note un fait", java.util.Map.of("type", "object",
                        "properties", java.util.Map.of("fait", java.util.Map.of("type", "string"))))), null);

        StringBuilder screen = new StringBuilder();
        AgentTurn turn = agent.nextTurn(request, screen::append);

        assertThat(turn.servedModel()).isEqualTo("claude-opus-5-5");
        assertThat(turn.outputTokens()).isPositive();
    }

    /**
     * SF-277-03 — un fil réel de l'Atelier : consignes d'effort (contenu vide) au milieu de la conversation. Le
     * 26/11, le canal les remplissait d'une note et Bedrock refusait la séquence (« role 'system' must… »).
     */
    @Test
    void midConversationEffortDirectivesAreAccepted() {
        AnthropicAgentProvider agent = new AnthropicAgentProvider(channel.anthropicProperties(anthropic),
                AgentApiFeaturesProperties.defaults(), channel.restClientBuilder(RestClient.builder()));
        AgentTurnRequest request = new AgentTurnRequest("claude-opus-5-5", "Réponds en un mot.",
                List.of(AgentMessage.effort("high"), AgentMessage.userText("Dis oui."),
                        AgentMessage.assistant(List.of(new AgentContentBlock.Text("Oui."))),
                        AgentMessage.effort("low"), AgentMessage.userText("Redis-le.")),
                List.of(), null);

        StringBuilder screen = new StringBuilder();
        AgentTurn turn = agent.nextTurn(request, screen::append);

        assertThat(turn.outputTokens()).isPositive();
    }

    /** SF-277-04 — un tour passé modifié n'échoue plus : son raisonnement seul est écarté, et compté. */
    @Test
    void aChangedPastTurnOnlyLosesItsOwnReasoning() {
        AnthropicProperties roomy = new AnthropicProperties("unused", null, null, null, null, 4000, 4000,
                Duration.ofSeconds(120), Duration.ofSeconds(120), 2);
        AnthropicAgentProvider agent = new AnthropicAgentProvider(channel.anthropicProperties(roomy),
                AgentApiFeaturesProperties.defaults(), channel.restClientBuilder(RestClient.builder()));
        String question = "Trouve le plus petit entier n > 200 tel que n, n+2, n+6 et n+8 soient premiers.";
        AgentTurn first = agent.nextTurn(new AgentTurnRequest("claude-opus-5-5", "Sois précis.",
                List.of(AgentMessage.userText(question)), List.of(), null));
        List<AgentContentBlock> answer = new java.util.ArrayList<>(first.reasoning());
        answer.add(new AgentContentBlock.Text(first.text()));
        org.junit.jupiter.api.Assumptions.assumeFalse(first.reasoning().isEmpty());

        AgentTurn same = agent.nextTurn(new AgentTurnRequest("claude-opus-5-5", "Sois précis.",
                List.of(AgentMessage.userText(question), AgentMessage.assistant(answer),
                        AgentMessage.userText("Et le suivant ?")), List.of(), null));
        AgentTurn changed = agent.nextTurn(new AgentTurnRequest("claude-opus-5-5", "Sois précis.",
                List.of(AgentMessage.userText(question + " Merci."), AgentMessage.assistant(answer),
                        AgentMessage.userText("Et le suivant ?")), List.of(), null));

        assertThat(same.droppedThinkingBlocks()).isZero();
        assertThat(changed.droppedThinkingBlocks()).isPositive();
        assertThat(changed.text()).isNotBlank();
    }

    /** SF-277-05 — chaque route de secours d'Opus 5.5 répond vraiment, consignes d'effort au milieu comprises. */
    @Test
    void everyRescueRouteOfOpus55Answers() {
        for (BedrockProperties.Route route : BedrockProperties.defaults().routesFor("claude-opus-5-5")) {
            java.util.concurrent.atomic.AtomicBoolean normalDown = new java.util.concurrent.atomic.AtomicBoolean();
            BedrockProperties only = new BedrockProperties(null, null, null, null,
                    java.util.Map.of("claude-opus-5-5", "global.anthropic.inexistant"), null, null,
                    java.util.Map.of("claude-opus-5-5", List.of(route.profile() + "@" + route.region())), null, 1);
            // La route normale est rendue surchargée localement : seule la route de secours part chez AWS.
            RestClient.Builder builder = new BedrockChannel(only).restClientBuilder(RestClient.builder())
                    .requestInterceptor((request, body, execution) -> {
                        if (request.getURI().getPath().contains("inexistant")) {
                            normalDown.set(true);
                            return new org.springframework.mock.http.client.MockClientHttpResponse(new byte[0],
                                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
                        }
                        return execution.execute(request, body);
                    });
            AnthropicAgentProvider agent = new AnthropicAgentProvider(channel.anthropicProperties(anthropic),
                    AgentApiFeaturesProperties.defaults(), builder);
            AgentTurn turn = agent.nextTurn(new AgentTurnRequest("claude-opus-5-5", "Réponds en un mot.",
                    List.of(AgentMessage.userText("Dis oui."),
                            AgentMessage.assistant(List.of(new AgentContentBlock.Text("Oui."))),
                            AgentMessage.effort("low"), AgentMessage.userText("Redis-le.")), List.of(), null));
            System.out.println("ROUTE " + route + " -> " + turn.servedModel());
            assertThat(normalDown).isTrue();
            assertThat(route.profile()).endsWith(turn.servedModel());
            assertThat(turn.outputTokens()).isPositive();
        }
    }

    @Test
    void chatCompletionNonStreamedAndStreamed() {
        AnthropicProvider chat = new AnthropicProvider(channel.anthropicProperties(anthropic),
                channel.restClientBuilder(RestClient.builder()), new ObjectMapper());
        ChatCompletionRequest request = new ChatCompletionRequest(MODEL,
                List.of(new ChatMessage(ChatRole.USER, "Dis oui, en un mot.")));

        ChatCompletionResult plain = chat.complete(request);
        StringBuilder screen = new StringBuilder();
        ChatCompletionResult streamed = chat.streamComplete(request, screen::append);

        assertThat(plain.content()).isNotBlank();
        assertThat(streamed.content()).isEqualTo(screen.toString()).isNotBlank();
        assertThat(streamed.outputTokens()).isPositive();
    }
}
