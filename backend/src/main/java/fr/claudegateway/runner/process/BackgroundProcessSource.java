package fr.claudegateway.runner.process;

import java.util.Locale;

/**
 * D'où le runner tient un process (F-293 / SF-293-01) : un fichier {@code CG_PROGRESS} ({@link #FILE}) ou une
 * commande qu'il a lancée lui-même avec {@code run_in_background} ({@link #BACKGROUND}).
 */
public enum BackgroundProcessSource {
    FILE, BACKGROUND;

    /** La source lue dans un instantané ; inconnue ou absente = {@link #FILE}. */
    public static BackgroundProcessSource parse(String raw) {
        if (raw != null && "BACKGROUND".equals(raw.strip().toUpperCase(Locale.ROOT))) {
            return BACKGROUND;
        }
        return FILE;
    }
}
