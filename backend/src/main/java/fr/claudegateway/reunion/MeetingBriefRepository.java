package fr.claudegateway.reunion;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Les fiches réunion (F-306 / SF-306-01). Toute méthode filtre {@code user_id}. */
public interface MeetingBriefRepository extends JpaRepository<MeetingBrief, UUID> {

    /** La fiche la plus récente d'un sujet. */
    Optional<MeetingBrief> findFirstByUserIdAndWorkspaceIdOrderByProducedAtDesc(UUID userId, UUID workspaceId);

    /** La fiche la plus récente de chaque sujet du compte. */
    @Query("select b from MeetingBrief b where b.userId = :userId and b.producedAt = ("
            + "select max(o.producedAt) from MeetingBrief o where o.userId = :userId "
            + "and o.workspaceId = b.workspaceId)")
    List<MeetingBrief> findLatestOfEachSubject(@Param("userId") UUID userId);

    @Modifying
    @Query("delete from MeetingBrief b where b.userId = :userId")
    int deleteByUserId(@Param("userId") UUID userId);
}
