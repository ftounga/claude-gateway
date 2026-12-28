package fr.claudegateway.reunion;

/** Les erreurs du mode réunion (F-306), chacune avec un code stable. */
public final class ReunionExceptions {

    private ReunionExceptions() {
    }

    /** Demande invalide (400 {@code reunion_invalid}). */
    public static class InvalidReunionRequestException extends RuntimeException {
        public InvalidReunionRequestException(String message) {
            super(message);
        }
    }
}
