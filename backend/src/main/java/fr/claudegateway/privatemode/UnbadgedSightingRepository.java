package fr.claudegateway.privatemode;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Appareils vus sans badge (F-289). Toute lecture filtre {@code user_id}. */
public interface UnbadgedSightingRepository extends JpaRepository<UnbadgedSighting, UUID> {

    Optional<UnbadgedSighting> findByUserIdAndUserAgentHash(UUID userId, String userAgentHash);

    List<UnbadgedSighting> findByUserIdAndLastSeenAtAfterOrderByLastSeenAtDesc(UUID userId, OffsetDateTime since);

    @Modifying
    @Query("delete from UnbadgedSighting s where s.userId = :userId and s.userAgentHash = :hash")
    int deleteByUserIdAndUserAgentHash(@Param("userId") UUID userId, @Param("hash") String hash);

    @Modifying
    @Query("delete from UnbadgedSighting s where s.lastSeenAt < :before")
    int deleteSeenBefore(@Param("before") OffsetDateTime before);

    @Modifying
    @Query("delete from UnbadgedSighting s where s.userId = :userId")
    int deleteByUserId(@Param("userId") UUID userId);
}
