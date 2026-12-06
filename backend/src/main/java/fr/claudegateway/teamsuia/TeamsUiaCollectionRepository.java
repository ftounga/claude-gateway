package fr.claudegateway.teamsuia;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Les collectes Teams (F-285 / SF-285-01). Toute lecture filtre {@code user_id} + {@code workspace_id}. */
public interface TeamsUiaCollectionRepository extends JpaRepository<TeamsUiaCollection, UUID> {

    Optional<TeamsUiaCollection> findByIdAndUserIdAndWorkspaceId(UUID id, UUID userId, UUID workspaceId);

    /** F-285 / SF-285-03 : une collecte du compte, quel que soit le sujet (validation depuis le poste). */
    Optional<TeamsUiaCollection> findByIdAndUserId(UUID id, UUID userId);

    List<TeamsUiaCollection> findByUserIdAndWorkspaceIdAndIdIn(UUID userId, UUID workspaceId, Collection<UUID> ids);

    List<TeamsUiaCollection> findByUserIdAndWorkspaceIdAndStatusOrderByCreatedAtAsc(UUID userId, UUID workspaceId,
            String status);

    /**
     * Passe une collecte encore ouverte à {@code SENT} : rend 1 si c'est cet appel qui l'a fait, 0 si elle était déjà
     * envoyée, annulée, d'un autre compte ou d'un autre sujet (deux envois concurrents : un seul consomme).
     */
    @Modifying
    @Transactional
    @Query("update TeamsUiaCollection c set c.status = 'SENT', c.sentAt = :now where c.id = :id"
            + " and c.userId = :userId and c.workspaceId = :workspaceId and c.status in ('PREVIEW', 'PENDING')")
    int markSent(@Param("id") UUID id, @Param("userId") UUID userId, @Param("workspaceId") UUID workspaceId,
            @Param("now") OffsetDateTime now);

    @Modifying
    @Transactional
    @Query("delete from TeamsUiaCollection c where c.status <> 'SENT' and c.createdAt < :before")
    int deleteUnsentOlderThan(@Param("before") OffsetDateTime before);
}
