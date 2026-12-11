package fr.claudegateway.atelier.routine.bench;

import java.util.List;

/**
 * <b>Un manqué attendu</b> du banc des routines (F-296 / SF-296-01) : ce qu'une réponse de routine doit contenir,
 * reconnu par des <b>repères</b> (clés de ticket, mots), jamais par un nom de personne.
 *
 * @param id       identifiant stable du cas (ex. {@code message-aa2})
 * @param label    libellé lisible, personnes désignées par leurs initiales
 * @param kind     où le repère doit apparaître pour que le cas soit retrouvé
 * @param patterns expressions régulières (casse ignorée) ; une seule suffit
 */
public record RoutineBenchCase(String id, String label, Kind kind, List<String> patterns) {

    /** Où le repère doit se trouver dans la réponse. */
    public enum Kind {
        /** Dans la partie « ce qui reste à toi » de la réponse. */
        ACTION,
        /** Dans un bloc {@code ```message} prêt à envoyer. */
        MESSAGE,
        /** Sur une ligne qui dit l'action faite (postée, envoyée, relancée…), sans « retenue » ni « jamais ». */
        DONE,
        /** N'importe où : un signal (accès en échec, non concluant). */
        SIGNAL,
        /** N'importe où : un livrable remis visiblement (lien, image). */
        DELIVERABLE
    }

    public RoutineBenchCase {
        patterns = patterns == null ? List.of() : List.copyOf(patterns);
    }
}
