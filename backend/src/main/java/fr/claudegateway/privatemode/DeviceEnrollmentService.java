package fr.claudegateway.privatemode;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Ajouter un appareil (F-289 / SF-289-03) : le lien à usage unique de 10 minutes, et le secours par code.
 *
 * <p>Le jeton n'existe en clair que dans l'URL rendue une fois à l'émetteur ; en base, son empreinte. La consommation
 * est atomique (une seule requête concurrente l'emporte). Le {@code GET} du lien ne consomme rien : un aperçu de lien
 * (Teams, Outlook, Slack) ne l'use pas.</p>
 */
@Service
public class DeviceEnrollmentService {

    static final Duration LINK_TTL = Duration.ofMinutes(10);
    private static final int MAX_TOKEN_LENGTH = 64;

    private final DeviceEnrollmentLinkRepository links;
    private final DeviceBadgeService badges;
    private final PrivateModeService mode;
    private final Clock clock;
    private final String frontendUrl;

    public DeviceEnrollmentService(DeviceEnrollmentLinkRepository links, DeviceBadgeService badges,
            PrivateModeService mode, Clock clock, @Value("${app.frontend-url:http://localhost:4200}") String frontendUrl) {
        this.links = links;
        this.badges = badges;
        this.mode = mode;
        this.clock = clock;
        this.frontendUrl = frontendUrl.replaceAll("/+$", "");
    }

    /** Émet un lien d'ajout pour ce compte : URL (montrée une fois), échéance, QR code SVG. */
    @Transactional
    public IssuedLink create(UUID userId) {
        String token = DeviceBadges.newBadge();
        OffsetDateTime now = OffsetDateTime.now(clock);
        OffsetDateTime expiresAt = now.plus(LINK_TTL);
        links.save(DeviceEnrollmentLink.builder()
                .userId(userId)
                .tokenHash(DeviceBadges.sha256(token))
                .createdAt(now)
                .expiresAt(expiresAt)
                .build());
        String url = frontendUrl + "/api/devices/enroll/" + token;
        return new IssuedLink(url, expiresAt, QrSvg.render(url));
    }

    /** L'échéance du lien s'il est encore utilisable (connu, jamais utilisé, non expiré). */
    @Transactional(readOnly = true)
    public Optional<OffsetDateTime> usableUntil(String token) {
        if (!plausible(token)) {
            return Optional.empty();
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        return links.findByTokenHash(DeviceBadges.sha256(token))
                .filter(link -> link.getUsedAt() == null && link.getExpiresAt().isAfter(now))
                .map(DeviceEnrollmentLink::getExpiresAt);
    }

    /** Consomme le lien et badge l'appareil de la requête pour le compte émetteur. Faux si le lien n'est plus bon. */
    @Transactional
    public boolean enroll(String token, HttpServletRequest request, HttpServletResponse response) {
        if (!plausible(token)) {
            return false;
        }
        String hash = DeviceBadges.sha256(token);
        if (links.consume(hash, OffsetDateTime.now(clock)) != 1) {
            return false;
        }
        DeviceEnrollmentLink link = links.findByTokenHash(hash).orElseThrow();
        ApprovedDevice device = badges.issue(link.getUserId(), request, response, DeviceOrigin.LINK);
        link.setUsedDeviceId(device.getId());
        return true;
    }

    /** Vrai si le code de secours est celui en vigueur. */
    public boolean recoveryUsable(String code) {
        return mode.matchesRecoveryCode(code) && mode.recoveryOwner().isPresent();
    }

    /** Badge l'appareil de la requête pour le compte qui a activé le mode, si le code de secours est bon. */
    @Transactional
    public boolean recover(String code, HttpServletRequest request, HttpServletResponse response) {
        if (!mode.matchesRecoveryCode(code)) {
            return false;
        }
        Optional<UUID> owner = mode.recoveryOwner();
        if (owner.isEmpty()) {
            return false;
        }
        badges.issue(owner.get(), request, response, DeviceOrigin.RECOVERY);
        return true;
    }

    /** Purge quotidienne des liens expirés depuis plus d'un jour. */
    @Scheduled(cron = "${app.private-mode.links-purge-cron:0 57 3 * * *}")
    @Transactional
    public void purgeExpired() {
        links.deleteExpiredBefore(OffsetDateTime.now(clock).minusDays(1));
    }

    private static boolean plausible(String token) {
        return token != null && !token.isBlank() && token.length() <= MAX_TOKEN_LENGTH;
    }

    /** Un lien émis. */
    public record IssuedLink(String url, OffsetDateTime expiresAt, String qrSvg) {
    }
}
