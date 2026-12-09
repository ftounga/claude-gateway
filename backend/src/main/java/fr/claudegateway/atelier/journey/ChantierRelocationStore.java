package fr.claudegateway.atelier.journey;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Le <b>déplacement en base</b> d'un chantier d'un sujet vers un autre (F-292 / SF-292-03) : sa ligne, l'historique
 * de son plan, ses attentes, sa mise en sourdine et ses courses autonomes changent de sujet et de numéro <b>en un
 * seul geste</b>, dans la transaction de l'appelant.
 *
 * <p>SQL direct plutôt que JPA : {@code workspace_id} est {@code updatable = false} sur ces entités (un chantier ne
 * change jamais de sujet, sauf ici). Chaque requête filtre {@code user_id} ; le contexte de persistance est vidé
 * avant (rien de non écrit ne se perd) et après (aucune entité périmée ne survit).</p>
 */
@Component
public class ChantierRelocationStore {

    private final JdbcTemplate jdbc;

    @PersistenceContext
    private EntityManager entityManager;

    public ChantierRelocationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Ce qui a suivi le chantier. */
    public record Moved(int rows, int attentes) {
    }

    /** Déplace le chantier {@code number} de {@code sourceId} vers {@code targetId}, sous le numéro {@code to}. */
    public Moved moveChantier(UUID userId, UUID sourceId, int number, UUID targetId, int to) {
        flush();
        int rows = jdbc.update("UPDATE subject_journey_chantiers SET workspace_id = ?, number = ? "
                + "WHERE user_id = ? AND workspace_id = ? AND number = ?", targetId, to, userId, sourceId, number);
        jdbc.update("UPDATE subject_journey_plan_versions SET workspace_id = ?, chantier_number = ? "
                + "WHERE user_id = ? AND workspace_id = ? AND chantier_number = ?", targetId, to, userId, sourceId,
                number);
        int attentes = jdbc.update("UPDATE terminal_actions SET workspace_id = ?, chantier_number = ? "
                + "WHERE user_id = ? AND workspace_id = ? AND chantier_number = ?", targetId, to, userId, sourceId,
                number);
        jdbc.update("UPDATE chantier_snoozes SET workspace_id = ?, chantier_number = ? "
                + "WHERE user_id = ? AND workspace_id = ? AND chantier_number = ?", targetId, to, userId, sourceId,
                number);
        jdbc.update("UPDATE chantier_autonomy_runs SET workspace_id = ?, chantier_number = ? "
                + "WHERE user_id = ? AND workspace_id = ? AND chantier_number = ?", targetId, to, userId, sourceId,
                number);
        clear();
        return new Moved(rows, attentes);
    }

    /**
     * À la fusion, ce qui reste au sujet source après ses chantiers : ses attentes sans chantier (ou rattachées à un
     * chantier qui n'a jamais eu de ligne — rattachement effacé, elles restent du sujet) et ses routines.
     *
     * @return le nombre d'attentes reprises
     */
    public int moveRemaining(UUID userId, UUID sourceId, UUID targetId) {
        flush();
        int attentes = jdbc.update("UPDATE terminal_actions SET workspace_id = ?, chantier_number = NULL "
                + "WHERE user_id = ? AND workspace_id = ?", targetId, userId, sourceId);
        jdbc.update("UPDATE subject_routines SET workspace_id = ? WHERE user_id = ? AND workspace_id = ?", targetId,
                userId, sourceId);
        clear();
        return attentes;
    }

    private void flush() {
        if (entityManager != null && entityManager.isJoinedToTransaction()) {
            entityManager.flush();
        }
    }

    private void clear() {
        if (entityManager != null && entityManager.isJoinedToTransaction()) {
            entityManager.clear();
        }
    }
}
