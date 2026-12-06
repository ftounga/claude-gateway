package fr.claudegateway.teamsuia;

/** Collecte Teams inconnue, d'un autre compte ou d'un autre sujet (F-285 / SF-285-01) : 404, sans rien dire de plus. */
public class TeamsUiaCollectionNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public TeamsUiaCollectionNotFoundException(String message) {
        super(message);
    }
}
