package fr.claudegateway.atelier;

import java.time.OffsetDateTime;
import java.util.UUID;

import fr.claudegateway.agent.AgentTurnMode;

/**
 * Où vit la consigne système figée d'un terminal, une par mode (F-305 / SF-305-02). Chaque accès est filtré par
 * {@code user_id}. Best-effort : une panne rend la consigne du tour, jamais un tour raté.
 */
public interface FrozenSystemStore {

    /** Vrai si la consigne est figée. À {@code false} (coupe-circuit), la consigne du tour part telle quelle. */
    boolean enabled();

    /** La consigne figée du terminal dans ce mode, ou {@code null}. */
    FrozenSystem.Frozen frozen(UUID userId, UUID workspaceId, AgentTurnMode mode);

    /** Fige {@code text} pour ce terminal et ce mode, sous la frontière {@code threadStartedAt}. */
    void freeze(UUID userId, UUID workspaceId, AgentTurnMode mode, OffsetDateTime threadStartedAt,
            FrozenSystem.Text text);

    /** Purge d'un terminal supprimé. */
    int deleteByWorkspace(UUID userId, UUID workspaceId);

    /** Purge d'un compte supprimé. Rend le nombre de lignes effacées. */
    int deleteByUserId(UUID userId);
}
