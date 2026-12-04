package fr.claudegateway.runner.command;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * La file de commandes des postes (F-284 / SF-284-02). Toute lecture <b>pour un utilisateur</b> filtre
 * {@code user_id} ; seul le répartiteur lit la file entière, pour l'envoyer aux postes connectés.
 */
public interface HostCommandRepository extends JpaRepository<HostCommand, UUID> {

    Optional<HostCommand> findByIdAndUserId(UUID id, UUID userId);

    Optional<HostCommand> findByIdAndUserIdAndHostId(UUID id, UUID userId, UUID hostId);

    List<HostCommand> findByUserIdAndHostIdOrderByCreatedAtDesc(UUID userId, UUID hostId, Pageable pageable);

    /** Répartiteur : les commandes d'un statut, les plus anciennes d'abord. */
    List<HostCommand> findByStatusOrderByCreatedAtAsc(HostCommandStatus status, Pageable pageable);

    /**
     * Fait passer une commande d'un statut à un autre <b>seulement</b> si elle y est encore : deux pods qui
     * répartissent, deux onglets qui approuvent, n'exécutent jamais deux fois.
     *
     * @return 1 si la transition a eu lieu, 0 sinon
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("update HostCommand c set c.status = :to, c.decidedAt = :at"
            + " where c.id = :id and c.userId = :userId and c.status = :from")
    int transition(@Param("id") UUID id, @Param("userId") UUID userId,
            @Param("from") HostCommandStatus from, @Param("to") HostCommandStatus to,
            @Param("at") OffsetDateTime at);

    @Modifying
    @Transactional
    @Query("delete from HostCommand c where c.createdAt < :before")
    int purgeBefore(@Param("before") OffsetDateTime before);
}
