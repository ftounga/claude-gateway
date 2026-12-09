package fr.claudegateway.runner.process;

import java.util.Locale;

/**
 * L'état d'un process de fond (F-293 / SF-293-01). {@link #LOST} n'est posé que par la gateway : un process en
 * cours qui disparaît de l'instantané du runner (runner redémarré, fichier supprimé) ou dont le {@code pid} déclaré
 * est mort sans qu'il ait dit sa fin.
 */
public enum BackgroundProcessState {
    RUNNING, DONE, FAILED, KILLED, LOST;

    /** Vrai pour un état final. */
    public boolean ended() {
        return this != RUNNING;
    }

    /** L'état lu dans un instantané ; inconnu ou absent = {@link #RUNNING}. */
    public static BackgroundProcessState parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return RUNNING;
        }
        try {
            return valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return RUNNING;
        }
    }
}
