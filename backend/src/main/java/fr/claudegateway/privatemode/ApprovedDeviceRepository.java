package fr.claudegateway.privatemode;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Appareils approuvés (F-289). Toute lecture de liste filtre {@code user_id}. */
public interface ApprovedDeviceRepository extends JpaRepository<ApprovedDevice, UUID> {

    /** L'appareil d'un badge (empreinte), retiré ou non : l'appelant décide. */
    Optional<ApprovedDevice> findByBadgeHash(String badgeHash);

    /** Les appareils actifs d'un compte, dernière visite d'abord. */
    List<ApprovedDevice> findByUserIdAndRevokedAtIsNullOrderByLastSeenAtDesc(UUID userId);

    /** Un appareil actif d'un compte (jamais celui d'un autre). */
    Optional<ApprovedDevice> findByIdAndUserIdAndRevokedAtIsNull(UUID id, UUID userId);

    @Modifying
    @Query("delete from ApprovedDevice d where d.userId = :userId")
    int deleteByUserId(@Param("userId") UUID userId);
}
