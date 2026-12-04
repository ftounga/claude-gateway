package fr.claudegateway.runner.command;

import org.springframework.http.HttpStatus;

/**
 * Refus d'une opération sur la file du poste (F-284 / SF-284-02), avec le statut HTTP à rendre et un
 * message en clair, sans détail technique.
 */
public class HostCommandException extends RuntimeException {

    private final HttpStatus status;

    public HostCommandException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }
}
