package fr.claudegateway.atelier.decisions;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Les notes de décision (F-311 / SF-311-01) — toute lecture d'un compte filtre {@code user_id}. */
public interface DecisionNoteRepository extends JpaRepository<DecisionNote, UUID> {

    /** L'échange a-t-il déjà été relevé ? */
    boolean existsByUserIdAndMessageId(UUID userId, UUID messageId);

    /** Les notes nées dans un terminal, la plus récente d'abord. */
    List<DecisionNote> findTop200ByUserIdAndSourceWorkspaceIdOrderBySaidAtDescPositionAsc(UUID userId,
            UUID sourceWorkspaceId);

    @Modifying
    @Transactional
    @Query("delete from DecisionNote n where n.userId = :userId")
    void purgeUser(@Param("userId") UUID userId);
}
