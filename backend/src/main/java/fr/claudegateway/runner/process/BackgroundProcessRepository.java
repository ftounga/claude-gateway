package fr.claudegateway.runner.process;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * Les process de fond des postes (F-293 / SF-293-01). Toute lecture filtre {@code user_id} ; l'ingestion lit en plus
 * le poste du jeton.
 */
public interface BackgroundProcessRepository extends JpaRepository<BackgroundProcess, UUID> {

    /** Les process d'un poste, pour l'ingestion d'un instantané (compte ET poste du jeton). */
    List<BackgroundProcess> findByUserIdAndHostId(UUID userId, UUID hostId);

    /** Ce que l'écran montre : en cours, ou mis à jour depuis {@code since}. */
    @Query("""
            select p from BackgroundProcess p
            where p.userId = :userId
              and (p.state = fr.claudegateway.runner.process.BackgroundProcessState.RUNNING or p.updatedAt >= :since)
            """)
    List<BackgroundProcess> findVisible(@Param("userId") UUID userId, @Param("since") OffsetDateTime since);

    /** Ménage : les process d'un poste finis avant {@code before}. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("""
            delete from BackgroundProcess p
            where p.userId = :userId and p.hostId = :hostId
              and p.state <> fr.claudegateway.runner.process.BackgroundProcessState.RUNNING
              and p.updatedAt < :before
            """)
    int purgeEnded(@Param("userId") UUID userId, @Param("hostId") UUID hostId, @Param("before") OffsetDateTime before);
}
