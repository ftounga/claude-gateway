package fr.claudegateway.quota;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Écriture d'une ligne du journal de consommation (F-61 / SF-61-01), dans une transaction
 * <b>propre</b>.
 *
 * <p>Pourquoi un composant séparé de {@link UsageLedgerService} : la garde qui avale les erreurs
 * doit se trouver <b>en dehors</b> de la frontière transactionnelle. Placée à l'intérieur, elle
 * attraperait bien l'exception, mais la transaction resterait marquée {@code rollback-only} et
 * relèverait au moment du commit — c'est-à-dire après la garde, chez l'appelant, dont on veut
 * précisément qu'il ne soit jamais interrompu par un relevé.</p>
 *
 * <p>{@code REQUIRES_NEW} pour la même raison : le relevé est une observation, pas une partie du
 * tour. Il ne doit pas entraîner la transaction appelante dans son échec.</p>
 */
@Component
class UsageTurnWriter {

    private final UsageTurnRepository usageTurnRepository;
    private final Clock clock;

    UsageTurnWriter(UsageTurnRepository usageTurnRepository, Clock clock) {
        this.usageTurnRepository = usageTurnRepository;
        this.clock = clock;
    }

    /**
     * Ajoute la ligne. Les volumes sont déjà normalisés par {@link UsageLedgerService}.
     *
     * @param tokens tokens du tour par nature ; {@code inputTokens} de la ligne reçoit le volume
     *               <b>traité</b> (cache compris), inchangé depuis F-61, et les deux colonnes de
     *               cache le ventilent
     * @param extras dépenses hors tokens du tour (F-133 / SF-133-08)
     * @param cost   coût réel du tour (F-133), ou {@code null} si aucun n'a pu être établi
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void write(UUID userId, UUID workspaceId, UUID hostId, TurnTokens tokens, TurnExtras extras,
            TurnCost cost) {
        write(userId, workspaceId, hostId, tokens, extras, cost, UsageTurn.Kind.TOUR);
    }

    /** Même ligne, de nature {@code kind} ({@code TOUR} ou {@code ANNEXE}, F-224 / SF-224-03). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void write(UUID userId, UUID workspaceId, UUID hostId, TurnTokens tokens, TurnExtras extras,
            TurnCost cost, UsageTurn.Kind kind) {
        write(userId, workspaceId, hostId, tokens, extras, cost, kind, UsageTag.GATEWAY);
    }

    /** Même ligne, étiquetée de son origine et de son poste Jarvis (F-244 / SF-244-01). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void write(UUID userId, UUID workspaceId, UUID hostId, TurnTokens tokens, TurnExtras extras,
            TurnCost cost, UsageTurn.Kind kind, UsageTag tag) {
        UsageTag label = UsageTag.orGateway(tag);
        usageTurnRepository.save(UsageTurn.builder()
                .kind(kind)
                .origin(label.origin())
                .jarvisPart(label.jarvisPart())
                // F-277 / SF-277-02 : le canal du dernier appel IA de ce fil (cadrage D9).
                .provider(fr.claudegateway.ai.failover.ServedChannel.last())
                .userId(userId)
                .workspaceId(workspaceId)
                .hostId(hostId)
                .inputTokens(tokens.processedInputTokens())
                .outputTokens(tokens.outputTokens())
                .cacheReadTokens(tokens.cacheReadTokens())
                .cacheWriteTokens(tokens.cacheWriteTokens())
                .cacheWriteShortTokens(tokens.cacheWriteShortTokens())
                .webSearchRequests(extras == null ? 0L : extras.webSearchRequests())
                .sandboxSeconds(extras == null ? 0L : extras.sandboxSeconds())
                .providerCostUsd(cost == null ? null : cost.amountUsd())
                .costSource(cost == null ? null : cost.source())
                .model(cost == null ? null : cost.model())
                .pricingVersion(cost == null ? null : cost.pricingVersion())
                .pricingFallback(cost != null && cost.pricingFallback())
                .occurredAt(OffsetDateTime.now(clock))
                .build());
    }
}
