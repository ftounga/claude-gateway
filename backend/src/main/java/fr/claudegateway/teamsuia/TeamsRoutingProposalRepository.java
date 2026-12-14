package fr.claudegateway.teamsuia;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

/** Propositions de ventilation (F-300) ; toute lecture filtre {@code user_id}. */
public interface TeamsRoutingProposalRepository extends JpaRepository<TeamsRoutingProposal, UUID> {

    List<TeamsRoutingProposal> findByUserIdAndCollectionIdOrderByPositionAsc(UUID userId, UUID collectionId);

    /** La dernière décision (vers un sujet) pour cette conversation sur ce poste : la mémoire des validations. */
    Optional<TeamsRoutingProposal>
            findFirstByUserIdAndHostIdAndConversationKeyAndDecidedAtIsNotNullAndFinalWorkspaceIdInOrderByDecidedAtDesc(
                    UUID userId, UUID hostId, String conversationKey, Collection<UUID> workspaceIds);
}
