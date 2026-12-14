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

/** Mémoire des messages Teams envoyés à un sujet (F-283 / SF-283-03). Toute lecture filtre {@code user_id}. */
public interface TeamsUiaSentMessageRepository extends JpaRepository<TeamsUiaSentMessage, UUID> {

    @Query("select s.messageId from TeamsUiaSentMessage s where s.userId = :userId"
            + " and s.workspaceId = :workspaceId and s.conversationKey = :conversationKey")
    List<String> findMessageIds(@Param("userId") UUID userId, @Param("workspaceId") UUID workspaceId,
            @Param("conversationKey") String conversationKey);

    /**
     * Le dernier envoi de cette conversation, tous sujets du compte confondus (F-285 / SF-285-01, garde-fou D3) :
     * le sujet où elle part « d'habitude ».
     */
    Optional<TeamsUiaSentMessage> findFirstByUserIdAndConversationKeyOrderBySentAtDesc(UUID userId,
            String conversationKey);

    /**
     * F-300 / SF-300-01 — le dernier envoi de cette conversation vers l'un des sujets candidats du poste (mémoire de la
     * ventilation). Filtré {@code user_id}.
     */
    Optional<TeamsUiaSentMessage> findFirstByUserIdAndConversationKeyAndWorkspaceIdInOrderBySentAtDesc(UUID userId,
            String conversationKey, Collection<UUID> workspaceIds);

    /**
     * F-298 / SF-298-01 — les derniers messages envoyés à ce sujet (toutes conversations) : leurs identifiants arrêtent
     * la remontée de l'historique (« depuis ma dernière lecture »). Filtré {@code user_id} + {@code workspace_id}.
     */
    List<TeamsUiaSentMessage> findTop200ByUserIdAndWorkspaceIdOrderBySentAtDesc(UUID userId, UUID workspaceId);

    @Modifying
    @Transactional
    @Query("delete from TeamsUiaSentMessage s where s.sentAt < :before")
    int deleteOlderThan(@Param("before") OffsetDateTime before);
}
