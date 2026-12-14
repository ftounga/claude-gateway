package fr.claudegateway.atelier.skills;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import fr.claudegateway.atelier.SubjectPasses;

/**
 * <b>Le coût réel des derniers passages par sujet</b> (F-301 / SF-301-02), pour estimer celui d'un suivi avant de le
 * lancer. Lecture seule, en dollars (la monnaie du fournisseur) ; l'appelant convertit.
 *
 * <p>Un passage est un message {@code [passage par sujet]} rangé dans le terminal du sujet ; son coût est la première
 * ligne {@code usage_turns} de ce terminal qui le suit (dans les 2 h). L'agrégation est la première ligne du terminal
 * de lancement qui suit le message de lancement (il est rangé après les passages). Même calcul que
 * {@code docs/ops/F-301-cout-par-suivi.md}.</p>
 *
 * <p><b>Isolation</b> : toutes les lectures sont filtrées par {@code user_id}. Ne lève jamais : une panne rend une
 * liste vide, et l'appelant prend ses valeurs par défaut.</p>
 */
@Component
public class SubjectPassCostEstimator {

    private static final Logger log = LoggerFactory.getLogger(SubjectPassCostEstimator.class);

    /** Fenêtre des mesures. */
    static final Duration HISTORY = Duration.ofDays(30);
    /** Délai maximal entre une demande et la ligne d'usage de son tour. */
    static final Duration TURN_WINDOW = Duration.ofHours(3);
    private static final String PASS_LIKE = "%" + SubjectPasses.PASS_MARK + "%";

    private final JdbcTemplate jdbc;

    public SubjectPassCostEstimator(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Coût des {@code limit} derniers passages dans ce terminal. */
    public List<BigDecimal> passCosts(UUID userId, UUID workspaceId, int limit) {
        try {
            List<Instant> asked = jdbc.query("select created_at from atelier_messages where user_id = ? "
                    + "and workspace_id = ? and role = 'USER' and content like ? and created_at > ? "
                    + "order by created_at desc limit " + limit,
                    (rs, i) -> rs.getTimestamp(1).toInstant(), userId, workspaceId, PASS_LIKE, since());
            return costsAfter(userId, workspaceId, asked);
        } catch (RuntimeException ex) {
            log.debug("Coût des passages non lu ({})", ex.getClass().getSimpleName());
            return List.of();
        }
    }

    /** Coût des {@code limit} derniers passages sur l'ensemble des terminaux {@code workspaceIds} du compte. */
    public List<BigDecimal> passCosts(UUID userId, List<UUID> workspaceIds, int limit) {
        if (workspaceIds == null || workspaceIds.isEmpty()) {
            return List.of();
        }
        try {
            String in = String.join(",", workspaceIds.stream().map(id -> "?").toList());
            List<Object> args = new ArrayList<>();
            args.add(userId);
            args.addAll(workspaceIds);
            args.add(PASS_LIKE);
            args.add(since());
            List<Object[]> asked = jdbc.query("select workspace_id, created_at from atelier_messages where user_id = ? "
                    + "and workspace_id in (" + in + ") and role = 'USER' and content like ? and created_at > ? "
                    + "order by created_at desc limit " + limit,
                    (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant()},
                    args.toArray());
            List<BigDecimal> costs = new ArrayList<>();
            for (Object[] row : asked) {
                firstCostAfter(userId, (UUID) row[0], (Instant) row[1]).ifPresent(costs::add);
            }
            return costs;
        } catch (RuntimeException ex) {
            log.debug("Coût des passages du poste non lu ({})", ex.getClass().getSimpleName());
            return List.of();
        }
    }

    /**
     * Coût des {@code limit} dernières agrégations : lancements de {@code phrase} dans ce terminal, précédés d'au moins
     * un passage sur {@code hostWorkspaceIds} dans les 3 h.
     */
    public List<BigDecimal> aggregationCosts(UUID userId, UUID launchWorkspaceId, List<UUID> hostWorkspaceIds,
            String phrase, int limit) {
        if (phrase == null || hostWorkspaceIds == null || hostWorkspaceIds.isEmpty()) {
            return List.of();
        }
        try {
            List<Instant> launches = jdbc.query("select created_at from atelier_messages where user_id = ? "
                    + "and workspace_id = ? and role = 'USER' and lower(trim(content)) = ? and created_at > ? "
                    + "order by created_at desc limit 20",
                    (rs, i) -> rs.getTimestamp(1).toInstant(), userId, launchWorkspaceId,
                    phrase.strip().toLowerCase(Locale.ROOT), since());
            String in = String.join(",", hostWorkspaceIds.stream().map(id -> "?").toList());
            List<BigDecimal> costs = new ArrayList<>();
            for (Instant launch : launches) {
                if (costs.size() >= limit) {
                    break;
                }
                List<Object> args = new ArrayList<>();
                args.add(userId);
                args.addAll(hostWorkspaceIds);
                args.add(PASS_LIKE);
                args.add(Timestamp.from(launch.minus(TURN_WINDOW)));
                args.add(Timestamp.from(launch));
                Integer passes = jdbc.queryForObject("select count(*) from atelier_messages where user_id = ? "
                        + "and workspace_id in (" + in + ") and role = 'USER' and content like ? "
                        + "and created_at >= ? and created_at <= ?", Integer.class, args.toArray());
                if (passes != null && passes > 0) {
                    firstCostAfter(userId, launchWorkspaceId, launch).ifPresent(costs::add);
                }
            }
            return costs;
        } catch (RuntimeException ex) {
            log.debug("Coût des agrégations non lu ({})", ex.getClass().getSimpleName());
            return List.of();
        }
    }

    /** Moyenne, ou {@code null} sur une liste vide. */
    public static BigDecimal mean(List<BigDecimal> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        return values.stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(values.size()), 4, RoundingMode.HALF_UP);
    }

    private List<BigDecimal> costsAfter(UUID userId, UUID workspaceId, List<Instant> asked) {
        List<BigDecimal> costs = new ArrayList<>();
        for (Instant at : asked) {
            firstCostAfter(userId, workspaceId, at).ifPresent(costs::add);
        }
        return costs;
    }

    private java.util.Optional<BigDecimal> firstCostAfter(UUID userId, UUID workspaceId, Instant at) {
        List<BigDecimal> rows = jdbc.query("select provider_cost_usd from usage_turns where user_id = ? "
                + "and workspace_id = ? and occurred_at >= ? and occurred_at < ? order by occurred_at limit 1",
                (rs, i) -> rs.getBigDecimal(1), userId, workspaceId, Timestamp.from(at),
                Timestamp.from(at.plus(TURN_WINDOW)));
        return rows.stream().filter(java.util.Objects::nonNull).findFirst();
    }

    private static Timestamp since() {
        return Timestamp.from(Instant.now().minus(HISTORY));
    }
}
