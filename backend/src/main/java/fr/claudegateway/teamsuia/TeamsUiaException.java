package fr.claudegateway.teamsuia;

/**
 * Une lecture de Teams qui n'a pas abouti (F-283 / SF-283-02) : le code dit pourquoi, le message se lit tel quel
 * à l'écran (« Teams n'est pas ouvert sur ce poste. »).
 */
public class TeamsUiaException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code;

    public TeamsUiaException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
