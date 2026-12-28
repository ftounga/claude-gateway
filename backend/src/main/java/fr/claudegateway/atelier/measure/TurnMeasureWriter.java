package fr.claudegateway.atelier.measure;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Écrit et purge les mesures de tour (F-188 / SF-188-03). <b>N'échoue jamais vers l'appelant</b> :
 * une mesure perdue ne doit pas coûter un tour.
 */
@Component
public class TurnMeasureWriter {

    private static final Logger log = LoggerFactory.getLogger(TurnMeasureWriter.class);

    /** Au-delà, une mesure n'éclaire plus une décision : elle est purgée. */
    public static final long RETENTION_DAYS = 180L;

    private static final int MAX_MODEL_CHARS = 64;
    private static final int MAX_STOP_CHARS = 64;
    private static final int MAX_REASON_CHARS = 40;
    private static final int MAX_RESPONSE_ID_CHARS = 80;
    /** Empreintes de la consigne et des outils (F-305 / SF-305-01) : 16 caractères hexadécimaux. */
    private static final int HASH_CHARS = 16;

    private final JdbcTemplate jdbcTemplate;

    public TurnMeasureWriter(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Range la mesure ; journalise et oublie toute panne. */
    public void write(TurnMeasure measure) {
        try {
            TurnMeasure.Ribbon ribbon = measure.ribbon();
            RibbonDivergence divergence = ribbon == null ? null : ribbon.divergence();
            TurnMeasure.Provider provider = measure.provider();
            TurnMeasure.Delegations delegations = measure.delegations();
            jdbcTemplate.update("INSERT INTO atelier_turn_measures (id, user_id, workspace_id, "
                            + "host_id, model, occurred_at, duration_ms, iterations, stop_cause, "
                            + "max_context_tokens, total_context_tokens, first_pass_cache_write, "
                            + "later_cache_write, input_tokens, output_tokens, cache_read_tokens, "
                            + "cache_write_tokens, web_search_requests, runner_refusals, "
                            + "runner_busy_waits, chantier_number, ribbon_fingerprint, "
                            + "prefix_divergence_index, prefix_lost_chars, prefix_divergence_cause, "
                            + "replay_cut_chars, first_cache_miss_reason, first_cache_missed_tokens, "
                            + "thinking_replayed, thinking_dropped, thinking_dropped_total, last_response_id, "
                            + "ribbon_replayed_turns, ribbon_chars, provider, read_delegations, "
                            + "read_delegation_failures, read_delegation_denials, system_hash, tools_hash, "
                            + "cache_write_short_tokens) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, "
                            + "?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                            + "?, ?, ?)",
                    UUID.randomUUID(), measure.userId(), measure.workspaceId(), measure.hostId(),
                    bounded(measure.model(), MAX_MODEL_CHARS),
                    Timestamp.from(measure.occurredAt()), measure.durationMs(), measure.iterations(),
                    bounded(measure.stopCause() == null ? "inconnu" : measure.stopCause(),
                            MAX_STOP_CHARS),
                    measure.maxContextTokens(), measure.totalContextTokens(),
                    measure.firstPassCacheWrite(), measure.laterCacheWrite(),
                    measure.inputTokens(), measure.outputTokens(), measure.cacheReadTokens(),
                    measure.cacheWriteTokens(), measure.webSearchRequests(),
                    measure.runnerRefusals(), measure.runnerBusyWaits(), measure.chantierNumber(),
                    fingerprint(ribbon), divergence == null ? null : divergence.index(),
                    divergence == null ? null : nonNegative(divergence.lostChars()),
                    divergence == null || divergence.cause() == null ? null : divergence.cause().name(),
                    ribbon == null ? null : nonNegative(ribbon.replayCutChars()),
                    provider == null ? null : bounded(provider.firstCacheMissReason(), MAX_REASON_CHARS),
                    provider == null ? null : nonNegative(provider.firstCacheMissedTokens()),
                    provider == null ? null : provider.thinkingReplayed(),
                    provider == null ? null : provider.thinkingDropped(),
                    provider == null ? null : provider.thinkingDroppedTotal(),
                    provider == null ? null : bounded(provider.lastResponseId(), MAX_RESPONSE_ID_CHARS),
                    ribbon == null ? null : ribbon.ribbonReplayedTurns(),
                    ribbon == null ? null : nonNegative(ribbon.ribbonChars()),
                    // F-277 / SF-277-02 : le canal du dernier appel IA de ce fil (cadrage D9).
                    fr.claudegateway.ai.failover.ServedChannel.last().name(),
                    // F-296 / SF-296-03 : les lectures déléguées du tour (NULL = aucune).
                    delegations == null ? null : delegations.calls(),
                    delegations == null ? null : delegations.failures(),
                    delegations == null ? null : delegations.accessDenied(),
                    // F-305 / SF-305-01 : empreintes de la consigne et des outils envoyés (aucun contenu).
                    ribbon == null ? null : bounded(ribbon.systemHash(), HASH_CHARS),
                    ribbon == null ? null : bounded(ribbon.toolsHash(), HASH_CHARS),
                    nonNegative(measure.cacheWriteShortTokens()));
        } catch (RuntimeException e) {
            log.warn("Mesure du tour non enregistrée (workspace={}) : {}", measure.workspaceId(),
                    e.getMessage());
        }
    }

    /**
     * Empreinte du ruban du <b>dernier tour mesuré du même fil</b> (F-229 / SF-229-01) : même utilisateur,
     * même terminal, même chantier ({@code null} = fil commun). Jamais celle d'un autre utilisateur ni
     * d'un autre chantier. {@code null} s'il n'y en a pas, si la dernière ligne n'en porte pas, ou sur
     * panne — une mesure perdue ne coûte jamais un tour.
     */
    public String previousFingerprint(UUID userId, UUID workspaceId, Integer chantierNumber) {
        if (userId == null || workspaceId == null) {
            return null;
        }
        try {
            List<String> rows = chantierNumber == null
                    ? jdbcTemplate.query("SELECT ribbon_fingerprint FROM atelier_turn_measures WHERE user_id = ? "
                                    + "AND workspace_id = ? AND chantier_number IS NULL "
                                    + "ORDER BY occurred_at DESC LIMIT 1",
                            (rs, i) -> rs.getString(1), userId, workspaceId)
                    : jdbcTemplate.query("SELECT ribbon_fingerprint FROM atelier_turn_measures WHERE user_id = ? "
                                    + "AND workspace_id = ? AND chantier_number = ? "
                                    + "ORDER BY occurred_at DESC LIMIT 1",
                            (rs, i) -> rs.getString(1), userId, workspaceId, chantierNumber);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (RuntimeException e) {
            log.debug("Empreinte du tour précédent illisible (workspace={}) : {}", workspaceId, e.getMessage());
            return null;
        }
    }

    /**
     * Empreintes de la consigne et des outils du <b>dernier tour mesuré du même fil</b> (F-305 / SF-305-01) — même
     * utilisateur, même terminal, même chantier ({@code null} = fil commun) : {@code [system_hash, tools_hash]},
     * chacun pouvant être {@code null}. {@code null} sans tour précédent ou sur panne.
     */
    public String[] previousPrefixHashes(UUID userId, UUID workspaceId, Integer chantierNumber) {
        if (userId == null || workspaceId == null) {
            return null;
        }
        try {
            List<String[]> rows = chantierNumber == null
                    ? jdbcTemplate.query("SELECT system_hash, tools_hash FROM atelier_turn_measures WHERE user_id = ? "
                                    + "AND workspace_id = ? AND chantier_number IS NULL "
                                    + "ORDER BY occurred_at DESC LIMIT 1",
                            (rs, i) -> new String[] {rs.getString(1), rs.getString(2)}, userId, workspaceId)
                    : jdbcTemplate.query("SELECT system_hash, tools_hash FROM atelier_turn_measures WHERE user_id = ? "
                                    + "AND workspace_id = ? AND chantier_number = ? "
                                    + "ORDER BY occurred_at DESC LIMIT 1",
                            (rs, i) -> new String[] {rs.getString(1), rs.getString(2)}, userId, workspaceId,
                            chantierNumber);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (RuntimeException e) {
            log.debug("Empreintes du tour précédent illisibles (workspace={}) : {}", workspaceId, e.getMessage());
            return null;
        }
    }

    /**
     * Identifiant de la dernière réponse du <b>dernier tour mesuré du même fil</b> (F-276 / SF-276-01) —
     * même utilisateur, même terminal, même chantier ({@code null} = fil commun) : le premier appel du tour
     * s'y chaîne pour le diagnostic de cache. {@code null} s'il n'y en a pas ou sur panne.
     */
    public String previousResponseId(UUID userId, UUID workspaceId, Integer chantierNumber) {
        if (userId == null || workspaceId == null) {
            return null;
        }
        try {
            List<String> rows = chantierNumber == null
                    ? jdbcTemplate.query("SELECT last_response_id FROM atelier_turn_measures WHERE user_id = ? "
                                    + "AND workspace_id = ? AND chantier_number IS NULL "
                                    + "ORDER BY occurred_at DESC LIMIT 1",
                            (rs, i) -> rs.getString(1), userId, workspaceId)
                    : jdbcTemplate.query("SELECT last_response_id FROM atelier_turn_measures WHERE user_id = ? "
                                    + "AND workspace_id = ? AND chantier_number = ? "
                                    + "ORDER BY occurred_at DESC LIMIT 1",
                            (rs, i) -> rs.getString(1), userId, workspaceId, chantierNumber);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (RuntimeException e) {
            log.debug("Réponse du tour précédent illisible (workspace={}) : {}", workspaceId, e.getMessage());
            return null;
        }
    }

    /** Purge à la suppression du compte. */
    public int deleteByUserId(UUID userId) {
        return jdbcTemplate.update("DELETE FROM atelier_turn_measures WHERE user_id = ?", userId);
    }

    /** Purge des mesures plus anciennes que {@code before}. */
    public int purgeOlderThan(Instant before) {
        return jdbcTemplate.update("DELETE FROM atelier_turn_measures WHERE occurred_at < ?",
                Timestamp.from(before));
    }

    /** L'empreinte à ranger, seulement si elle respecte son contrat ; sinon rien. */
    private static String fingerprint(TurnMeasure.Ribbon ribbon) {
        if (ribbon == null || ribbon.fingerprint() == null) {
            return null;
        }
        return RibbonFingerprint.parse(ribbon.fingerprint()) == null ? null : ribbon.fingerprint();
    }

    private static Long nonNegative(Long value) {
        return value == null ? null : Math.max(0L, value);
    }

    private static String bounded(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
