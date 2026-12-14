package fr.claudegateway.atelier.skills;

/** Requête de sujets invalide (F-301 / SF-301-02) : 400 explicite. */
public class InvalidSubjectChoiceException extends RuntimeException {

    public InvalidSubjectChoiceException(String message) {
        super(message);
    }
}
