package fr.claudegateway.atelier.sujets;

import java.time.Clock;
import java.time.OffsetDateTime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceNotFoundException;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceService;

/**
 * <b>Vide la corbeille des sujets</b> (F-292 / SF-292-02) : un sujet mis à la corbeille depuis plus de
 * {@link WorkspaceService#TRASH_RETENTION_DAYS} jours est effacé définitivement par le chemin de F-69
 * ({@link WorkspaceService#delete}) — conversation, journal, attentes, fichiers de la gateway. Le dossier du poste
 * n'est jamais touché.
 *
 * <p>Quotidienne. Plusieurs pods peuvent la jouer en même temps : un sujet déjà effacé par un pair est simplement
 * sauté ; une erreur sur un sujet n'arrête pas les suivants.</p>
 */
@Component
public class SubjectTrashPurge {

    private static final Logger log = LoggerFactory.getLogger(SubjectTrashPurge.class);

    private final WorkspaceRepository repository;
    private final WorkspaceService workspaces;
    private final Clock clock;

    public SubjectTrashPurge(WorkspaceRepository repository, WorkspaceService workspaces, Clock clock) {
        this.repository = repository;
        this.workspaces = workspaces;
        this.clock = clock;
    }

    /** Purge quotidienne de la corbeille. */
    @Scheduled(cron = "${app.subjects.trash-purge-cron:0 40 3 * * *}")
    public void purge() {
        purgeOlderThan(OffsetDateTime.now(clock).minusDays(WorkspaceService.TRASH_RETENTION_DAYS));
    }

    /** Efface les sujets à la corbeille depuis avant {@code threshold} ; rend le nombre effacé. */
    int purgeOlderThan(OffsetDateTime threshold) {
        int purged = 0;
        for (Workspace expired : repository.findTrashedBefore(threshold)) {
            try {
                workspaces.delete(expired.getUserId(), expired.getId());
                purged++;
            } catch (WorkspaceNotFoundException ex) {
                // Effacé par un pair entre-temps.
            } catch (RuntimeException ex) {
                log.warn("Sujet de la corbeille non purgé ({}) : {}", expired.getId(), ex.getClass().getSimpleName());
            }
        }
        if (purged > 0) {
            log.info("Corbeille des sujets : {} sujet(s) effacé(s) définitivement", purged);
        }
        return purged;
    }
}
