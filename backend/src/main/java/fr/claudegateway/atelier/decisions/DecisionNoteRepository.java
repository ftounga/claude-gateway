package fr.claudegateway.atelier.decisions;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Pageable;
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

    /** Un sujet qui a des notes à écrire. */
    interface Waiting {
        UUID getUserId();

        UUID getTargetWorkspaceId();
    }

    /** Les sujets dont une note attend et que personne ne traite, le plus ancien d'abord. */
    @Query("select n.userId as userId, n.targetWorkspaceId as targetWorkspaceId from DecisionNote n "
            + "where n.status = fr.claudegateway.atelier.decisions.DecisionNote.Status.A_ECRIRE "
            + "and (n.leaseUntil is null or n.leaseUntil < :now) "
            + "group by n.userId, n.targetWorkspaceId order by min(n.createdAt)")
    List<Waiting> waiting(@Param("now") OffsetDateTime now, Pageable page);

    /** Les notes à écrire dans une fiche, dans l'ordre où elles ont été dites. */
    @Query("select n from DecisionNote n where n.userId = :userId and n.targetWorkspaceId = :targetId "
            + "and n.status = fr.claudegateway.atelier.decisions.DecisionNote.Status.A_ECRIRE "
            + "and (n.leaseUntil is null or n.leaseUntil < :now) order by n.saidAt, n.position")
    List<DecisionNote> toWrite(@Param("userId") UUID userId, @Param("targetId") UUID targetId,
            @Param("now") OffsetDateTime now, Pageable page);

    /** Réserve des notes jusqu'à {@code until} ; rend le nombre obtenu (moins = un autre pod les a prises). */
    @Modifying
    @Transactional
    @Query("update DecisionNote n set n.leaseUntil = :until where n.id in :ids "
            + "and n.status = fr.claudegateway.atelier.decisions.DecisionNote.Status.A_ECRIRE "
            + "and (n.leaseUntil is null or n.leaseUntil < :now)")
    int lease(@Param("ids") Collection<UUID> ids, @Param("until") OffsetDateTime until,
            @Param("now") OffsetDateTime now);

    @Modifying
    @Transactional
    @Query("delete from DecisionNote n where n.userId = :userId")
    void purgeUser(@Param("userId") UUID userId);
}
