package fr.claudegateway.atelier.journey;

import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * <b>La mesure du parcours du sujet</b> (F-176 / SF-176-06) : ce que le mode guidé a changé, avant /
 * après un pivot, et guidé / libre sur la même fenêtre.
 *
 * <p>Trois sources, toutes sous {@code user_id} :</p>
 * <ul>
 *   <li>le <b>journal du parcours</b> ({@code subject_journey_events}) : propositions, acceptations,
 *       plans validés, amendements, refus de la porte (par classe), retours en investigation,
 *       vérifications en échec, clôtures ;</li>
 *   <li>le <b>journal d'exécution</b> ({@code runner_audit}) : appels d'outil, échecs, et <b>retours
 *       arrière</b> (commandes {@code git revert}, {@code git reset --hard}, {@code rollback},
 *       {@code rollout undo}) — par terminal guidé ou libre ;</li>
 *   <li>les <b>chantiers à la demande</b> (F-295 / SF-295-05) : propositions par motif, messages de
 *       l'utilisateur rattachés à un chantier, tours non aboutis ({@code atelier_turn_measures}) et
 *       corrections de l'utilisateur (lexique sur ses messages), plus les chantiers ouverts à l'instant ;</li>
 *   <li>la <b>lecture humaine</b>, pour ce qu'aucune table ne porte : les incidents (audit F-172) et
 *       les relances du PO — dite dans les notes, jamais inventée.</li>
 * </ul>
 */
@Service
public class JourneyMeasureService {

    static final String EVENTS_SQL = "SELECT type, count(*) AS n FROM subject_journey_events "
            + "WHERE user_id = ? AND created_at >= ? AND created_at < ? GROUP BY type";

    static final String GATE_SQL = "SELECT detail FROM subject_journey_events "
            + "WHERE user_id = ? AND created_at >= ? AND created_at < ? AND type = 'GATE_BLOCKED'";

    static final String GUIDED_SQL = "SELECT DISTINCT workspace_id FROM subject_journey_events "
            + "WHERE user_id = ? AND created_at >= ? AND created_at < ? AND mode = 'GUIDE'";

    static final String STEP_FAILED_SQL = "SELECT count(*) FROM subject_journey_events "
            + "WHERE user_id = ? AND created_at >= ? AND created_at < ? AND type = 'STEP_UPDATED' "
            + "AND detail LIKE '% · ECHEC'";

    static final String CALLS_SQL = "SELECT workspace_id, count(*) AS calls, "
            + "sum(CASE WHEN outcome <> 'OK' THEN 1 ELSE 0 END) AS failures, "
            + "sum(CASE WHEN tool = 'bash' AND (lower(target) LIKE '%git revert%' "
            + "OR lower(target) LIKE '%git reset --hard%' OR lower(target) LIKE '%rollback%' "
            + "OR lower(target) LIKE '%rollout undo%') THEN 1 ELSE 0 END) AS rollbacks "
            + "FROM runner_audit WHERE user_id = ? AND created_at >= ? AND created_at < ? "
            + "AND workspace_id IS NOT NULL GROUP BY workspace_id";

    /** F-295 / SF-295-05 — le motif de chaque proposition de chantier (« motif LONG », « chantier de plus · motif RISQUE »). */
    static final String PROPOSALS_SQL = "SELECT detail FROM subject_journey_events "
            + "WHERE user_id = ? AND created_at >= ? AND created_at < ? AND type = 'GUIDED_PROPOSED'";

    /** F-295 / SF-295-05 — messages de l'utilisateur, et ceux rattachés à un chantier. */
    static final String MESSAGES_SQL = "SELECT count(*) AS total, "
            + "sum(CASE WHEN chantier_number IS NOT NULL THEN 1 ELSE 0 END) AS attached "
            + "FROM atelier_messages WHERE user_id = ? AND role = 'USER' AND created_at >= ? AND created_at < ?";

    /** F-295 / SF-295-05 — tours mesurés, et ceux qui n'ont pas abouti (interruption, coupure, budget…). */
    static final String TURNS_SQL = "SELECT count(*) AS total, "
            + "sum(CASE WHEN stop_cause <> 'réponse rendue' THEN 1 ELSE 0 END) AS unfinished "
            + "FROM atelier_turn_measures WHERE user_id = ? AND occurred_at >= ? AND occurred_at < ?";

    /**
     * F-295 / SF-295-05 — les <b>corrections</b> de l'utilisateur : un lexique figé (le même avant et après, pour que
     * la comparaison ait un sens), sur ses messages. Un signal, pas un verdict : à relire à la main.
     */
    static final String CORRECTIONS_SQL = "SELECT count(*) FROM atelier_messages "
            + "WHERE user_id = ? AND role = 'USER' AND created_at >= ? AND created_at < ? AND ("
            + "lower(content) LIKE '%tu t''es trompé%' OR lower(content) LIKE '%tu t’es trompé%' "
            + "OR lower(content) LIKE '%c''est faux%' OR lower(content) LIKE '%c’est faux%' "
            + "OR lower(content) LIKE '%pas ce que je%' OR lower(content) LIKE '%je t''avais%' "
            + "OR lower(content) LIKE '%je t’avais%' OR lower(content) LIKE '%ce n''est pas ça%' "
            + "OR lower(content) LIKE '%ce n’est pas ça%' OR lower(content) LIKE '%c''est pas ça%' "
            + "OR lower(content) LIKE '%c’est pas ça%' OR lower(content) LIKE 'non,%' OR lower(content) LIKE 'non %' "
            + "OR lower(content) LIKE '%tu n''as pas%' OR lower(content) LIKE '%tu n’as pas%' "
            + "OR lower(content) LIKE '%pourquoi tu as%')";

    /** F-295 / SF-295-05 — les chantiers ouverts à l'instant (photographie, pas une fenêtre). */
    static final String OPEN_CHANTIERS_SQL = "SELECT count(*) FROM subject_journey_chantiers "
            + "WHERE user_id = ? AND status = 'OPEN'";

    private final JdbcTemplate jdbc;

    public JourneyMeasureService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Une fenêtre.
     *
     * @param events          nombre de chaque geste du parcours
     * @param gateBlocked     refus de la porte par classe de risque
     * @param guidedSubjects  terminaux passés par le mode guidé sur la fenêtre
     * @param stepsFailed     vérifications en échec
     * @param guided          l'exécution des terminaux guidés
     * @param libre           l'exécution des autres terminaux
     */
    public record Window(OffsetDateTime from, OffsetDateTime to, Map<String, Long> events,
                         Map<String, Long> gateBlocked, long guidedSubjects, long stepsFailed,
                         Execution guided, Execution libre, Chantiers chantiers) {
    }

    /**
     * Les chantiers à la demande sur une fenêtre (F-295 / SF-295-05).
     *
     * @param proposalsByMotif propositions de chantier par motif ({@code LONG}, {@code RISQUE}, {@code sans motif}
     *                         pour celles d'avant F-295)
     * @param userMessages     messages écrits par l'utilisateur
     * @param attachedMessages ceux rattachés à un chantier
     * @param turns            tours mesurés
     * @param unfinishedTurns  tours qui n'ont pas rendu leur réponse (interruption, coupure, budget…)
     * @param corrections      messages de l'utilisateur qui corrigent l'agent (lexique figé)
     */
    public record Chantiers(Map<String, Long> proposalsByMotif, long userMessages, long attachedMessages,
                            long turns, long unfinishedTurns, long corrections) {

        /** Part des messages de l'utilisateur rattachés à un chantier, en %. */
        public double attachedPercent() {
            return userMessages == 0 ? 0 : 100.0 * attachedMessages / userMessages;
        }

        /** Tours non aboutis pour 100 tours. */
        public double unfinishedPer100Turns() {
            return turns == 0 ? 0 : 100.0 * unfinishedTurns / turns;
        }

        /** Corrections pour 100 messages de l'utilisateur. */
        public double correctionsPer100Messages() {
            return userMessages == 0 ? 0 : 100.0 * corrections / userMessages;
        }
    }

    /** L'exécution d'un groupe de terminaux : appels, échecs, retours arrière. */
    public record Execution(long terminals, long calls, long failures, long rollbacks) {

        /** Retours arrière par terminal actif. */
        public double rollbacksPerTerminal() {
            return terminals == 0 ? 0 : (double) rollbacks / terminals;
        }

        /** Échecs d'outil pour 100 appels. */
        public double failuresPer100Calls() {
            return calls == 0 ? 0 : 100.0 * failures / calls;
        }
    }

    /** La comparaison : avant et après le pivot, et ce qu'il faut lire en plus. */
    public record Comparison(Window before, Window after, long openChantiersNow, List<String> notes) {
    }

    /** Une fenêtre {@code [from, to)} pour ce compte. */
    @Transactional(readOnly = true)
    public Window window(UUID userId, OffsetDateTime from, OffsetDateTime to) {
        Timestamp start = Timestamp.from(from.toInstant());
        Timestamp end = Timestamp.from(to.toInstant());
        Map<String, Long> events = new TreeMap<>();
        jdbc.query(EVENTS_SQL, rs -> {
            events.put(rs.getString("type"), rs.getLong("n"));
        }, userId, start, end);
        Map<String, Long> gate = new TreeMap<>();
        jdbc.query(GATE_SQL, rs -> {
            String detail = rs.getString("detail");
            String risk = detail == null ? "?" : detail.split(" · ", 2)[0];
            gate.merge(risk, 1L, Long::sum);
        }, userId, start, end);
        Set<String> guidedIds = new HashSet<>();
        jdbc.query(GUIDED_SQL, rs -> {
            guidedIds.add(rs.getString("workspace_id"));
        }, userId, start, end);
        Long failedSteps = jdbc.queryForObject(STEP_FAILED_SQL, Long.class, userId, start, end);
        long[] g = new long[4];
        long[] l = new long[4];
        Map<String, Boolean> seen = new HashMap<>();
        jdbc.query(CALLS_SQL, rs -> {
            String workspace = rs.getString("workspace_id");
            long[] acc = guidedIds.contains(workspace) ? g : l;
            if (seen.putIfAbsent(workspace, Boolean.TRUE) == null) {
                acc[0]++;
            }
            acc[1] += rs.getLong("calls");
            acc[2] += rs.getLong("failures");
            acc[3] += rs.getLong("rollbacks");
        }, userId, start, end);
        return new Window(from, to, events, gate, guidedIds.size(), failedSteps == null ? 0 : failedSteps,
                new Execution(g[0], g[1], g[2], g[3]), new Execution(l[0], l[1], l[2], l[3]),
                chantiers(userId, start, end));
    }

    /** F-295 / SF-295-05 — les chantiers à la demande sur la fenêtre. */
    private Chantiers chantiers(UUID userId, Timestamp start, Timestamp end) {
        Map<String, Long> proposals = new TreeMap<>();
        jdbc.query(PROPOSALS_SQL, rs -> {
            proposals.merge(motifOf(rs.getString("detail")), 1L, Long::sum);
        }, userId, start, end);
        long[] messages = new long[2];
        jdbc.query(MESSAGES_SQL, rs -> {
            messages[0] = rs.getLong("total");
            messages[1] = rs.getLong("attached");
        }, userId, start, end);
        long[] turns = new long[2];
        jdbc.query(TURNS_SQL, rs -> {
            turns[0] = rs.getLong("total");
            turns[1] = rs.getLong("unfinished");
        }, userId, start, end);
        Long corrections = jdbc.queryForObject(CORRECTIONS_SQL, Long.class, userId, start, end);
        return new Chantiers(proposals, messages[0], messages[1], turns[0], turns[1],
                corrections == null ? 0 : corrections);
    }

    /** Le motif lu dans le détail d'une proposition : {@code LONG}, {@code RISQUE}, sinon {@code sans motif}. */
    static String motifOf(String detail) {
        if (detail == null) {
            return "sans motif";
        }
        int at = detail.lastIndexOf("motif ");
        return at < 0 ? "sans motif" : detail.substring(at + "motif ".length()).strip();
    }

    /**
     * Avant / après {@code pivot}, sur {@code days} jours de chaque côté (l'après s'arrête à
     * {@code now}).
     */
    @Transactional(readOnly = true)
    public Comparison compare(UUID userId, OffsetDateTime pivot, int days, OffsetDateTime now) {
        OffsetDateTime afterEnd = pivot.plusDays(days).isAfter(now) ? now : pivot.plusDays(days);
        Window before = window(userId, pivot.minusDays(days), pivot);
        Window after = window(userId, pivot, afterEnd.isBefore(pivot) ? pivot : afterEnd);
        List<String> notes = new ArrayList<>();
        if (after.guidedSubjects() == 0) {
            notes.add("Aucun sujet guidé sur la fenêtre d'après : rien à comparer encore.");
        } else {
            notes.add(String.format(java.util.Locale.ROOT,
                    "Retours arrière par terminal : guidé %.2f · libre %.2f (avant : %.2f).",
                    after.guided().rollbacksPerTerminal(), after.libre().rollbacksPerTerminal(),
                    before.libre().rollbacksPerTerminal() + before.guided().rollbacksPerTerminal()));
            notes.add(String.format(java.util.Locale.ROOT,
                    "Échecs d'outil pour 100 appels : guidé %.1f · libre %.1f.",
                    after.guided().failuresPer100Calls(), after.libre().failuresPer100Calls()));
            long blocked = after.gateBlocked().values().stream().mapToLong(Long::longValue).sum();
            notes.add("Modifications retenues par la porte avant validation : " + blocked + ".");
        }
        Chantiers c = after.chantiers();
        notes.add(String.format(java.util.Locale.ROOT,
                "Chantiers à la demande (F-295) : propositions %s · hors plan %d · fermés faute d'activité %d · "
                        + "rouverts %d · messages rattachés %.0f %% (avant : %.0f %%).",
                c.proposalsByMotif(), after.events().getOrDefault(SubjectJourneyEvent.OUT_OF_PLAN, 0L),
                after.events().getOrDefault(SubjectJourneyEvent.CHANTIER_AUTO_CLOSED, 0L),
                after.events().getOrDefault(SubjectJourneyEvent.CHANTIER_REOPENED, 0L),
                c.attachedPercent(), before.chantiers().attachedPercent()));
        notes.add(String.format(java.util.Locale.ROOT,
                "Justesse : tours non aboutis %.1f / 100 (avant %.1f) · corrections %.1f / 100 messages (avant %.1f).",
                c.unfinishedPer100Turns(), before.chantiers().unfinishedPer100Turns(),
                c.correctionsPer100Messages(), before.chantiers().correctionsPer100Messages()));
        notes.add("À compléter par la lecture humaine : incidents (grille F-172 — vérification, compréhension, "
                + "raisonnement) et relances du PO, qu'aucune table ne porte.");
        Long open = jdbc.queryForObject(OPEN_CHANTIERS_SQL, Long.class, userId);
        return new Comparison(before, after, open == null ? 0 : open, notes);
    }
}
