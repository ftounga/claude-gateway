package fr.claudegateway.privatemode;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * L'état du <b>mode privé</b> (F-289 / SF-289-02) : actif ou non, activation sûre, code de secours.
 *
 * <p>Lu par la garde à chaque requête : la valeur est gardée <b>3 s</b> par pod ({@link #CACHE_TTL}) — une bascule
 * est visible partout en 3 s au plus, et sur ce pod tout de suite. La coupure d'urgence
 * ({@link PrivateModeProperties#forceOff()}) l'emporte sur la base.</p>
 */
@Service
public class PrivateModeService {

    static final Duration CACHE_TTL = Duration.ofSeconds(3);
    /** Base32 sans caractères ambigus (ni I, L, O, U, 0, 1). */
    static final String RECOVERY_ALPHABET = "ABCDEFGHJKMNPQRSTVWXYZ23456789";
    private static final int RECOVERY_GROUPS = 4;
    private static final int RECOVERY_GROUP_LENGTH = 5;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final PrivateModeSettingsRepository repository;
    private final DeviceBadgeService badges;
    private final PrivateModeProperties properties;
    private final Clock clock;
    private final String frontendUrl;

    private volatile Cached cached;

    public PrivateModeService(PrivateModeSettingsRepository repository, DeviceBadgeService badges,
            PrivateModeProperties properties, Clock clock,
            @Value("${app.frontend-url:http://localhost:4200}") String frontendUrl) {
        this.repository = repository;
        this.badges = badges;
        this.properties = properties;
        this.clock = clock;
        this.frontendUrl = frontendUrl.replaceAll("/+$", "");
    }

    /** Vrai si la garde doit s'appliquer : mode activé en base et pas de coupure d'urgence. */
    public boolean isActive() {
        if (properties.forceOff()) {
            return false;
        }
        Instant now = clock.instant();
        Cached current = cached;
        if (current == null || current.readAt().plus(CACHE_TTL).isBefore(now)) {
            boolean enabled = repository.findById(PrivateModeSettings.SINGLETON_ID)
                    .map(PrivateModeSettings::isEnabled).orElse(false);
            current = new Cached(enabled, now);
            cached = current;
        }
        return current.enabled();
    }

    /** Vrai si la coupure d'urgence est posée. */
    public boolean isForcedOff() {
        return properties.forceOff();
    }

    /** Quand le mode a été activé, s'il l'est. */
    @Transactional(readOnly = true)
    public OffsetDateTime activatedAt() {
        return repository.findById(PrivateModeSettings.SINGLETON_ID)
                .filter(PrivateModeSettings::isEnabled)
                .map(PrivateModeSettings::getActivatedAt).orElse(null);
    }

    /**
     * L'activation sûre : l'appareil de la requête reçoit (ou reconduit) son badge dans la même réponse, puis le mode
     * passe actif et un code de secours neuf est tiré. Le code n'est rendu qu'ici, une fois.
     */
    @Transactional
    public Activation activate(UUID adminId, HttpServletRequest request, HttpServletResponse response) {
        if (properties.forceOff()) {
            throw new PrivateModeForcedOffException();
        }
        DeviceBadgeService.Ensured ensured = badges.ensure(adminId, request, response, DeviceOrigin.ACTIVATION);
        String code = newRecoveryCode();
        OffsetDateTime now = OffsetDateTime.now(clock);
        PrivateModeSettings settings = repository.findById(PrivateModeSettings.SINGLETON_ID)
                .orElseGet(() -> PrivateModeSettings.builder().id(PrivateModeSettings.SINGLETON_ID).build());
        settings.setEnabled(true);
        settings.setRecoveryCodeHash(DeviceBadges.sha256(normalizeRecoveryCode(code)));
        settings.setActivatedAt(now);
        settings.setActivatedBy(adminId);
        settings.setUpdatedAt(now);
        repository.save(settings);
        invalidateCache();
        return new Activation(code, recoveryUrl(code), ensured.device().getId());
    }

    /** Désactive le mode ; le code de secours est effacé. */
    @Transactional
    public void deactivate() {
        repository.findById(PrivateModeSettings.SINGLETON_ID).ifPresent(settings -> {
            settings.setEnabled(false);
            settings.setRecoveryCodeHash(null);
            settings.setUpdatedAt(OffsetDateTime.now(clock));
        });
        invalidateCache();
    }

    /** Vrai si le code présenté est le code de secours en vigueur (mode actif). Comparaison à temps constant. */
    @Transactional(readOnly = true)
    public boolean matchesRecoveryCode(String code) {
        if (code == null || code.isBlank() || code.length() > 64) {
            return false;
        }
        String expected = repository.findById(PrivateModeSettings.SINGLETON_ID)
                .filter(PrivateModeSettings::isEnabled)
                .map(PrivateModeSettings::getRecoveryCodeHash).orElse(null);
        if (expected == null) {
            return false;
        }
        String presented = DeviceBadges.sha256(normalizeRecoveryCode(code));
        return MessageDigest.isEqual(expected.getBytes(), presented.getBytes());
    }

    /** Le compte qui a activé le mode : celui à qui le code de secours rattache un appareil. */
    @Transactional(readOnly = true)
    public java.util.Optional<UUID> recoveryOwner() {
        return repository.findById(PrivateModeSettings.SINGLETON_ID)
                .filter(PrivateModeSettings::isEnabled)
                .map(PrivateModeSettings::getActivatedBy);
    }

    /** Oublie l'état gardé en mémoire (bascule sur ce pod, tests). */
    public void invalidateCache() {
        cached = null;
    }

    /** L'adresse qui, ouverte sur un appareil, propose de l'approuver avec ce code. */
    public String recoveryUrl(String code) {
        return frontendUrl + "/api/devices/recover/" + code;
    }

    /** Un code de secours neuf : 4 groupes de 5 caractères, ~98 bits. */
    static String newRecoveryCode() {
        StringBuilder code = new StringBuilder();
        for (int g = 0; g < RECOVERY_GROUPS; g++) {
            if (g > 0) {
                code.append('-');
            }
            for (int i = 0; i < RECOVERY_GROUP_LENGTH; i++) {
                code.append(RECOVERY_ALPHABET.charAt(RANDOM.nextInt(RECOVERY_ALPHABET.length())));
            }
        }
        return code.toString();
    }

    /** Majuscules, sans tirets ni espaces : un code recopié à la main reste reconnu. */
    static String normalizeRecoveryCode(String code) {
        return code.replaceAll("[\\s-]", "").toUpperCase(java.util.Locale.ROOT);
    }

    private record Cached(boolean enabled, Instant readAt) {
    }

    /** Résultat de l'activation : le code et son URL, montrés une seule fois ; l'appareil badgé dans le geste. */
    public record Activation(String recoveryCode, String recoveryUrl, UUID deviceId) {
    }
}
