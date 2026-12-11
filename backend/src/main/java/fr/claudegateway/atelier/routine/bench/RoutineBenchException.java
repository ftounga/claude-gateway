package fr.claudegateway.atelier.routine.bench;

/** Requête du banc refusée (F-296 / SF-296-01) : {@code notFound} = 404, sinon 400. */
public class RoutineBenchException extends RuntimeException {

    private final boolean notFound;

    public RoutineBenchException(String message, boolean notFound) {
        super(message);
        this.notFound = notFound;
    }

    public boolean notFound() {
        return notFound;
    }
}
