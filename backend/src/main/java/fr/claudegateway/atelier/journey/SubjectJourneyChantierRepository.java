package fr.claudegateway.atelier.journey;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Les chantiers d'un sujet, clos (F-176 / SF-176-11) ou ouverts (F-206) — toujours sous {@code user_id}. */
public interface SubjectJourneyChantierRepository extends JpaRepository<SubjectJourneyChantier, UUID> {

    /** Les chantiers d'un statut ({@code OPEN} ou {@code CLOSED}), le plus récent d'abord. */
    List<SubjectJourneyChantier> findByUserIdAndWorkspaceIdAndStatusOrderByNumberDesc(UUID userId, UUID workspaceId,
            String status);

    /** Les chantiers d'un statut, par numéro croissant (F-206). */
    List<SubjectJourneyChantier> findByUserIdAndWorkspaceIdAndStatusOrderByNumberAsc(UUID userId, UUID workspaceId,
            String status);

    /** Les chantiers d'un statut, tous sujets d'un utilisateur (F-271 / SF-271-01 : chantiers par clé de ticket). */
    List<SubjectJourneyChantier> findByUserIdAndStatus(UUID userId, String status);

    /** Tous les chantiers d'un sujet, ouverts et clos, par numéro croissant (F-292 / SF-292-03 : la fusion). */
    List<SubjectJourneyChantier> findByUserIdAndWorkspaceIdOrderByNumberAsc(UUID userId, UUID workspaceId);

    long countByUserIdAndWorkspaceIdAndStatus(UUID userId, UUID workspaceId, String status);

    /** Le chantier d'un numéro, quel que soit son statut (F-206). */
    java.util.Optional<SubjectJourneyChantier> findFirstByUserIdAndWorkspaceIdAndNumber(UUID userId, UUID workspaceId,
            int number);

    /** Le plus grand numéro de chantier du sujet, 0 s'il n'y en a aucun (F-206). */
    @Query("select coalesce(max(c.number), 0) from SubjectJourneyChantier c "
            + "where c.userId = :userId and c.workspaceId = :workspaceId")
    int maxNumber(@Param("userId") UUID userId, @Param("workspaceId") UUID workspaceId);

    /**
     * Les chantiers d'un statut sans mise à jour depuis {@code before} — tous comptes : le rappel des chantiers
     * dormants (F-220 / SF-220-05), tâche de fond dont chaque émission porte le {@code user_id} de la ligne.
     */
    List<SubjectJourneyChantier> findByStatusAndUpdatedAtBefore(String status, java.time.OffsetDateTime before);

    /** Purge à la suppression du compte. */
    @Modifying
    @Query("delete from SubjectJourneyChantier c where c.userId = :userId")
    int purgeUser(@Param("userId") UUID userId);
}
