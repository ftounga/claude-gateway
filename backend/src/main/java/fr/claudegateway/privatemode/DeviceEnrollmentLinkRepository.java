package fr.claudegateway.privatemode;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Liens d'ajout d'appareil (F-289 / SF-289-03). */
public interface DeviceEnrollmentLinkRepository extends JpaRepository<DeviceEnrollmentLink, UUID> {

    Optional<DeviceEnrollmentLink> findByTokenHash(String tokenHash);

    /** Consommation atomique : une seule requête concurrente gagne (1 ligne), les autres lisent 0. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update DeviceEnrollmentLink l set l.usedAt = :now where l.tokenHash = :hash and l.usedAt is null "
            + "and l.expiresAt > :now")
    int consume(@Param("hash") String hash, @Param("now") OffsetDateTime now);

    @Modifying
    @Query("delete from DeviceEnrollmentLink l where l.expiresAt < :before")
    int deleteExpiredBefore(@Param("before") OffsetDateTime before);

    @Modifying
    @Query("delete from DeviceEnrollmentLink l where l.userId = :userId")
    int deleteByUserId(@Param("userId") UUID userId);
}
