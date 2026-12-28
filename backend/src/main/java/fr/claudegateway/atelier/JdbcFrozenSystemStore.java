package fr.claudegateway.atelier;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import fr.claudegateway.agent.AgentTurnMode;

/**
 * Consignes figées en base, table {@code atelier_thread_systems} (F-305 / SF-305-02). Lecture et écriture best-effort ;
 * les purges, elles, lèvent : un effacement manqué doit se voir.
 */
@Component
public class JdbcFrozenSystemStore implements FrozenSystemStore {

    private static final Logger log = LoggerFactory.getLogger(JdbcFrozenSystemStore.class);

    private final JdbcTemplate jdbcTemplate;
    private final boolean enabled;

    public JdbcFrozenSystemStore(JdbcTemplate jdbcTemplate,
            @Value("${app.atelier.freeze-system:true}") boolean enabled) {
        this.jdbcTemplate = jdbcTemplate;
        this.enabled = enabled;
    }

    @Override
    public boolean enabled() {
        return enabled;
    }

    @Override
    public FrozenSystem.Frozen frozen(UUID userId, UUID workspaceId, AgentTurnMode mode) {
        try {
            List<FrozenSystem.Frozen> rows = jdbcTemplate.query("SELECT system_text, shared_prefix_chars, "
                            + "directives_chars, thread_started_at FROM atelier_thread_systems "
                            + "WHERE user_id = ? AND workspace_id = ? AND turn_mode = ?",
                    (rs, i) -> {
                        Timestamp started = rs.getTimestamp(4);
                        return new FrozenSystem.Frozen(
                                new FrozenSystem.Text(rs.getString(1), rs.getInt(2), rs.getInt(3)),
                                started == null ? null : started.toInstant().atOffset(ZoneOffset.UTC));
                    }, userId, workspaceId, mode.name());
            return rows.isEmpty() ? null : rows.get(0);
        } catch (RuntimeException e) {
            log.warn("Consigne figée illisible (workspace={}) : {}", workspaceId, e.getMessage());
            return null;
        }
    }

    @Override
    public void freeze(UUID userId, UUID workspaceId, AgentTurnMode mode, OffsetDateTime threadStartedAt,
            FrozenSystem.Text text) {
        Timestamp started = threadStartedAt == null ? null : Timestamp.from(threadStartedAt.toInstant());
        Timestamp now = Timestamp.from(Instant.now());
        try {
            int updated = jdbcTemplate.update("UPDATE atelier_thread_systems SET system_text = ?, "
                            + "shared_prefix_chars = ?, directives_chars = ?, thread_started_at = ?, updated_at = ? "
                            + "WHERE user_id = ? AND workspace_id = ? AND turn_mode = ?",
                    text.value(), text.sharedPrefixChars(), text.directivesChars(), started, now, userId, workspaceId,
                    mode.name());
            if (updated == 0) {
                jdbcTemplate.update("INSERT INTO atelier_thread_systems (user_id, workspace_id, turn_mode, "
                                + "system_text, shared_prefix_chars, directives_chars, thread_started_at, updated_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        userId, workspaceId, mode.name(), text.value(), text.sharedPrefixChars(),
                        text.directivesChars(), started, now);
            }
        } catch (RuntimeException e) {
            log.warn("Consigne non figée (workspace={}) : {}", workspaceId, e.getMessage());
        }
    }

    @Override
    public int deleteByWorkspace(UUID userId, UUID workspaceId) {
        return jdbcTemplate.update("DELETE FROM atelier_thread_systems WHERE user_id = ? AND workspace_id = ?", userId,
                workspaceId);
    }

    @Override
    public int deleteByUserId(UUID userId) {
        return jdbcTemplate.update("DELETE FROM atelier_thread_systems WHERE user_id = ?", userId);
    }
}
