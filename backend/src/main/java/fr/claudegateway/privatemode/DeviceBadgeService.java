package fr.claudegateway.privatemode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.http.HttpHeaders;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Les <b>badges d'appareil</b> (F-289 / SF-289-01) : délivrer, reconnaître, lister, renommer, retirer — et noter les
 * appareils vus sans badge.
 *
 * <p>Isolation : toute liste, tout renommage, tout retrait filtre {@code user_id}. La reconnaissance d'un badge
 * ({@link #resolveValid}) ne filtre pas : la garde du mode privé répond à « cet appareil est-il connu ? », pas à « qui
 * est-ce ? » — l'authentification reste celle du JWT.</p>
 */
@Service
public class DeviceBadgeService {

    /** La dernière visite n'est réécrite qu'au plus toutes les 5 minutes par appareil. */
    static final Duration TOUCH_EVERY = Duration.ofMinutes(5);
    /** Une note « vu sans badge » n'est réécrite qu'au plus une fois par minute par (compte, User-Agent). */
    static final Duration SIGHTING_EVERY = Duration.ofMinutes(1);
    static final Duration SIGHTING_RETENTION = Duration.ofDays(30);
    private static final int SIGHTING_CACHE_MAX = 10_000;

    private final ApprovedDeviceRepository devices;
    private final UnbadgedSightingRepository sightings;
    private final Clock clock;
    private final Map<String, Instant> lastSighting = new ConcurrentHashMap<>();

    public DeviceBadgeService(ApprovedDeviceRepository devices, UnbadgedSightingRepository sightings, Clock clock) {
        this.devices = devices;
        this.sightings = sightings;
        this.clock = clock;
    }

    /** L'appareil actif dont la requête porte le badge, s'il y en a un. */
    @Transactional(readOnly = true)
    public Optional<ApprovedDevice> resolveValid(HttpServletRequest request) {
        return DeviceBadges.read(request)
                .flatMap(badge -> devices.findByBadgeHash(DeviceBadges.sha256(badge)))
                .filter(ApprovedDevice::isActive);
    }

    /**
     * Le pré-badgeage : le badge de la requête, s'il est valide et du même compte, est reconduit (cookie reposé,
     * dernière visite) ; sinon un nouvel appareil est créé et son badge posé.
     *
     * @return l'appareil et {@code true} s'il vient d'être créé
     */
    @Transactional
    public Ensured ensure(UUID userId, HttpServletRequest request, HttpServletResponse response, DeviceOrigin origin) {
        Optional<String> presented = DeviceBadges.read(request);
        if (presented.isPresent()) {
            Optional<ApprovedDevice> existing = devices.findByBadgeHash(DeviceBadges.sha256(presented.get()))
                    .filter(ApprovedDevice::isActive)
                    .filter(device -> device.getUserId().equals(userId));
            if (existing.isPresent()) {
                ApprovedDevice device = existing.get();
                device.setLastSeenAt(now());
                DeviceBadges.write(response, presented.get());
                forgetSighting(userId, request);
                return new Ensured(device, false);
            }
        }
        return new Ensured(issue(userId, request, response, origin), true);
    }

    /** Délivre un badge neuf à l'appareil de la requête, pour ce compte. */
    @Transactional
    public ApprovedDevice issue(UUID userId, HttpServletRequest request, HttpServletResponse response,
            DeviceOrigin origin) {
        String badge = DeviceBadges.newBadge();
        String userAgent = request.getHeader(HttpHeaders.USER_AGENT);
        OffsetDateTime now = now();
        ApprovedDevice device = devices.save(ApprovedDevice.builder()
                .userId(userId)
                .badgeHash(DeviceBadges.sha256(badge))
                .label(DeviceLabels.fromUserAgent(userAgent))
                .userAgent(DeviceLabels.stored(userAgent).isEmpty() ? null : DeviceLabels.stored(userAgent))
                .origin(origin)
                .createdAt(now)
                .lastSeenAt(now)
                .build());
        DeviceBadges.write(response, badge);
        forgetSighting(userId, request);
        return device;
    }

    /** Met à jour la dernière visite, au plus toutes les {@link #TOUCH_EVERY}. */
    @Transactional
    public void touch(ApprovedDevice device) {
        OffsetDateTime now = now();
        if (device.getLastSeenAt() == null || device.getLastSeenAt().plus(TOUCH_EVERY).isBefore(now)) {
            devices.findById(device.getId()).ifPresent(d -> d.setLastSeenAt(now));
        }
    }

    /** Les appareils actifs du compte, dernière visite d'abord. */
    @Transactional(readOnly = true)
    public List<ApprovedDevice> list(UUID userId) {
        return devices.findByUserIdAndRevokedAtIsNullOrderByLastSeenAtDesc(userId);
    }

    /** Renomme un appareil du compte. */
    @Transactional
    public ApprovedDevice rename(UUID userId, UUID deviceId, String label) {
        String normalized = DeviceLabels.normalize(label);
        if (normalized == null) {
            throw new InvalidDeviceLabelException();
        }
        ApprovedDevice device = devices.findByIdAndUserIdAndRevokedAtIsNull(deviceId, userId)
                .orElseThrow(DeviceNotFoundException::new);
        device.setLabel(normalized);
        return device;
    }

    /** Retire un appareil du compte : son badge n'ouvre plus rien, dès la requête suivante. */
    @Transactional
    public void revoke(UUID userId, UUID deviceId) {
        ApprovedDevice device = devices.findByIdAndUserIdAndRevokedAtIsNull(deviceId, userId)
                .orElseThrow(DeviceNotFoundException::new);
        device.setRevokedAt(now());
    }

    /**
     * Note qu'une requête authentifiée de ce compte est arrivée sans badge valide — au plus une écriture par minute
     * par (compte, User-Agent).
     */
    @Transactional
    public void recordSighting(UUID userId, String userAgent) {
        String stored = DeviceLabels.stored(userAgent);
        String hash = DeviceBadges.sha256(stored);
        Instant now = clock.instant();
        String key = userId + ":" + hash;
        Instant previous = lastSighting.get(key);
        if (previous != null && previous.plus(SIGHTING_EVERY).isAfter(now)) {
            return;
        }
        if (lastSighting.size() > SIGHTING_CACHE_MAX) {
            lastSighting.clear();
        }
        lastSighting.put(key, now);
        UnbadgedSighting sighting = sightings.findByUserIdAndUserAgentHash(userId, hash)
                .orElseGet(() -> UnbadgedSighting.builder()
                        .userId(userId)
                        .userAgentHash(hash)
                        .userAgent(stored.isEmpty() ? null : stored)
                        .build());
        sighting.setLastSeenAt(now());
        sightings.save(sighting);
    }

    /** Les appareils du compte vus sans badge depuis {@code since}, les plus récents d'abord. */
    @Transactional(readOnly = true)
    public List<UnbadgedSighting> recentSightings(UUID userId, OffsetDateTime since) {
        return sightings.findByUserIdAndLastSeenAtAfterOrderByLastSeenAtDesc(userId, since);
    }

    /** Purge quotidienne des notes de plus de 30 jours. */
    @Scheduled(cron = "${app.private-mode.sightings-purge-cron:0 55 3 * * *}")
    @Transactional
    public void purgeOldSightings() {
        sightings.deleteSeenBefore(now().minus(SIGHTING_RETENTION));
    }

    private void forgetSighting(UUID userId, HttpServletRequest request) {
        String hash = DeviceBadges.sha256(DeviceLabels.stored(request.getHeader(HttpHeaders.USER_AGENT)));
        sightings.deleteByUserIdAndUserAgentHash(userId, hash);
        lastSighting.remove(userId + ":" + hash);
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock);
    }

    /** Résultat du pré-badgeage. */
    public record Ensured(ApprovedDevice device, boolean created) {
    }
}
