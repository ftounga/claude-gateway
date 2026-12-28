package fr.claudegateway.reunion;

import org.springframework.http.HttpStatus;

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

    /** Pas de réponse en réunion : délai dépassé (504) ou fournisseur en échec (502). La fiche, elle, reste lisible. */
    public static class ReunionAnswerException extends RuntimeException {

        private final HttpStatus status;
        private final String code;

        private ReunionAnswerException(HttpStatus status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        static ReunionAnswerException timeout() {
            return new ReunionAnswerException(HttpStatus.GATEWAY_TIMEOUT, "reunion_timeout",
                    "Pas de réponse à temps. Ouvrez la fiche, ou réessayez.");
        }

        static ReunionAnswerException failed() {
            return new ReunionAnswerException(HttpStatus.BAD_GATEWAY, "reunion_unavailable",
                    "La réponse n'a pas pu être écrite. Ouvrez la fiche, ou réessayez.");
        }

        public HttpStatus status() {
            return status;
        }

        public String code() {
            return code;
        }
    }
}
