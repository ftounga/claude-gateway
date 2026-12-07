package fr.claudegateway.atelier;

/**
 * F-288 / SF-288-02 — un refus NOMMÉ d'un tour, levé AVANT tout appel par un module extrait du noyau (le budget de
 * Jarvis d'abord, F-244 / SF-244-03) : le flux du tour échoue avec {@link #code()} et la phrase du message, jamais
 * en {@code internal_error}. Le noyau l'intercepte sans connaître le module.
 */
public class NamedTurnRefusalException extends RuntimeException {

    private final String code;

    public NamedTurnRefusalException(String code, String phrase) {
        super(phrase);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
