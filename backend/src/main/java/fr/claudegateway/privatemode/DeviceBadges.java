package fr.claudegateway.privatemode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Le <b>badge d'appareil</b> sur le fil (F-289 / SF-289-01) : nom et attributs du cookie, tirage, empreinte. Pur.
 *
 * <p>Cookie {@value #COOKIE_NAME} : le préfixe {@code __Host-} impose {@code Secure}, {@code Path=/} et l'absence de
 * {@code Domain} — le navigateur refuse tout autre réglage. {@code HttpOnly} (aucun script ne le lit),
 * {@code SameSite=Lax} (les retours de navigation de premier niveau — Google, Stripe, consentement MCP — l'emportent),
 * un an, reposé à chaque chargement de l'application (glissant). Valeur opaque de 32 octets aléatoires ; seule son
 * empreinte SHA-256 est stockée.</p>
 */
public final class DeviceBadges {

    public static final String COOKIE_NAME = "__Host-cg_d";
    public static final Duration MAX_AGE = Duration.ofDays(365);

    private static final int BADGE_BYTES = 32;
    /** Borne haute raisonnable d'un badge lu : 32 octets en base64url = 43 caractères. */
    private static final int MAX_BADGE_LENGTH = 64;
    private static final SecureRandom RANDOM = new SecureRandom();

    private DeviceBadges() {
    }

    /** Un badge neuf : 32 octets aléatoires, base64url sans remplissage. */
    public static String newBadge() {
        byte[] bytes = new byte[BADGE_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Empreinte SHA-256 hexadécimale (64 caractères) — la seule forme stockée d'un secret. */
    public static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 indisponible", e);
        }
    }

    /** Le badge porté par la requête, s'il a une forme plausible. */
    public static Optional<String> read(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return Optional.empty();
        }
        for (Cookie cookie : cookies) {
            if (COOKIE_NAME.equals(cookie.getName())) {
                String value = cookie.getValue();
                if (value != null && !value.isBlank() && value.length() <= MAX_BADGE_LENGTH) {
                    return Optional.of(value);
                }
            }
        }
        return Optional.empty();
    }

    /** Pose (ou reconduit) le badge sur la réponse. */
    public static void write(HttpServletResponse response, String badge) {
        ResponseCookie cookie = ResponseCookie.from(COOKIE_NAME, badge)
                .httpOnly(true)
                .secure(true)
                .sameSite("Lax")
                .path("/")
                .maxAge(MAX_AGE)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }
}
