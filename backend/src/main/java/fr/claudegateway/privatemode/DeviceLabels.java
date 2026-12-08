package fr.claudegateway.privatemode;

import java.util.Locale;

/**
 * Le libellé lisible d'un appareil, déduit de son User-Agent (F-289 / SF-289-01) : « Chrome · Windows »,
 * « Compagnon · Android »… Renommable ensuite par l'utilisateur. Pur.
 */
public final class DeviceLabels {

    static final int MAX_LABEL = 60;
    static final int MAX_USER_AGENT = 400;

    private DeviceLabels() {
    }

    /** Le libellé par défaut d'un User-Agent ; « Navigateur » si rien n'est reconnu. */
    public static String fromUserAgent(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return "Navigateur";
        }
        String ua = userAgent.toLowerCase(Locale.ROOT);
        String browser = browser(ua);
        String os = os(ua);
        return os == null ? browser : browser + " · " + os;
    }

    private static String browser(String ua) {
        // La WebView Android porte « ; wv) » : c'est le compagnon Jarvis (seule WebView qui charge le portail).
        if (ua.contains("; wv)")) {
            return "Compagnon";
        }
        if (ua.contains("edg/")) {
            return "Edge";
        }
        if (ua.contains("opr/") || ua.contains("opera")) {
            return "Opera";
        }
        if (ua.contains("firefox/") || ua.contains("fxios/")) {
            return "Firefox";
        }
        if (ua.contains("chrome/") || ua.contains("crios/") || ua.contains("chromium/")) {
            return "Chrome";
        }
        if (ua.contains("safari/")) {
            return "Safari";
        }
        return "Navigateur";
    }

    private static String os(String ua) {
        if (ua.contains("android")) {
            return "Android";
        }
        if (ua.contains("iphone") || ua.contains("ipad")) {
            return "iOS";
        }
        if (ua.contains("windows")) {
            return "Windows";
        }
        if (ua.contains("mac os x") || ua.contains("macintosh")) {
            return "macOS";
        }
        if (ua.contains("cros")) {
            return "ChromeOS";
        }
        if (ua.contains("linux")) {
            return "Linux";
        }
        return null;
    }

    /** Le User-Agent tel qu'il est stocké : tronqué, jamais nul pour le calcul d'empreinte. */
    public static String stored(String userAgent) {
        if (userAgent == null) {
            return "";
        }
        return userAgent.length() > MAX_USER_AGENT ? userAgent.substring(0, MAX_USER_AGENT) : userAgent;
    }

    /** Un libellé saisi, rogné, ou {@code null} s'il est invalide (vide ou trop long). */
    public static String normalize(String label) {
        if (label == null) {
            return null;
        }
        String trimmed = label.strip();
        return trimmed.isEmpty() || trimmed.length() > MAX_LABEL ? null : trimmed;
    }
}
