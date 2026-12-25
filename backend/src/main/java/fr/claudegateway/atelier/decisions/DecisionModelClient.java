package fr.claudegateway.atelier.decisions;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import fr.claudegateway.ai.AIProvider;
import fr.claudegateway.ai.ChatCompletionRequest;
import fr.claudegateway.ai.ChatCompletionResult;
import fr.claudegateway.ai.ChatMessage;
import fr.claudegateway.ai.ChatRole;
import fr.claudegateway.byok.ByokKeyService;
import fr.claudegateway.quota.ProviderPricingProperties;
import fr.claudegateway.quota.QuotaService;
import fr.claudegateway.quota.TurnTokens;

/**
 * L'appel au modèle du rangement des décisions (F-311) : par {@link AIProvider}, avec la clé du compte s'il en a une,
 * et décompté comme un tour sinon. Lève si la réponse manque ou a été coupée : une moitié de réponse n'est pas une
 * réponse, l'appelant réessaiera.
 */
@Component
class DecisionModelClient {

    private static final Logger log = LoggerFactory.getLogger(DecisionModelClient.class);
    /** Place laissée au raisonnement du modèle autour d'une réponse courte. */
    static final int MAX_TOKENS = 6_000;
    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000L);

    private final AIProvider provider;
    private final ByokKeyService byokKeys;
    private final QuotaService quota;
    private final ProviderPricingProperties pricing;

    DecisionModelClient(AIProvider provider, ByokKeyService byokKeys, QuotaService quota,
            ProviderPricingProperties pricing) {
        this.provider = provider;
        this.byokKeys = byokKeys;
        this.quota = quota;
        this.pricing = pricing;
    }

    /** Une réponse et ce qu'elle a coûté (USD). */
    record Answer(String text, BigDecimal costUsd) {
    }

    Answer ask(UUID userId, UUID workspaceId, UUID hostId, String model, String system, String message) {
        String apiKey = byokKeys.resolveActiveApiKey(userId).orElse(null);
        ChatCompletionResult result = provider.complete(new ChatCompletionRequest(model,
                List.of(new ChatMessage(ChatRole.USER, message)), List.of(), apiKey, system, MAX_TOKENS));
        if (result == null) {
            throw new IllegalStateException("réponse absente");
        }
        if (apiKey == null) {
            try {
                quota.recordUsage(userId, result.turnTokens(), null, result.model(), workspaceId, hostId);
            } catch (RuntimeException e) {
                log.warn("Consommation du rangement des décisions non décomptée ({})", e.getClass().getSimpleName());
            }
        }
        if (result.truncated() || result.content() == null || result.content().isBlank()) {
            throw new IllegalStateException("réponse coupée ou vide");
        }
        return new Answer(result.content(), cost(result));
    }

    private BigDecimal cost(ChatCompletionResult result) {
        TurnTokens t = result.turnTokens();
        ProviderPricingProperties.ModelPricing p = pricing.pricingOrFallback(result.model());
        return p.input().multiply(BigDecimal.valueOf(t.inputTokens()))
                .add(p.output().multiply(BigDecimal.valueOf(t.outputTokens())))
                .add(p.cacheRead().multiply(BigDecimal.valueOf(t.cacheReadTokens())))
                .add(p.cacheWrite().multiply(BigDecimal.valueOf(t.cacheWriteTokens())))
                .divide(MILLION, 6, java.math.RoundingMode.HALF_UP);
    }
}
