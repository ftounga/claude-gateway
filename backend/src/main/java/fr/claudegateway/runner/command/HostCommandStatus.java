package fr.claudegateway.runner.command;

/** Statut d'une commande de la file du poste (F-284 / SF-284-02). */
public enum HostCommandStatus {

    /** La politique demande une approbation humaine, dans l'application. */
    EN_ATTENTE_APPROBATION,
    /** Autorisée : attend que le poste la prenne (connecté, runner à jour). */
    EN_ATTENTE,
    /** Prise par un pod et envoyée au runner. */
    EN_COURS,
    /** Le runner l'a exécutée ; le code de sortie dit son issue. */
    FAITE,
    /** Elle n'a pas abouti (poste perdu, délai, refus du runner, serveur redémarré). */
    ECHEC,
    /** Personne ne l'a approuvée, ou le poste ne l'a pas prise, dans le délai. Rien n'est parti. */
    EXPIREE,
    /** Annulée avant de partir. */
    ANNULEE,
    /** Refusée par une règle ou par l'humain. Rien n'est parti. */
    REFUSEE;

    /** Vrai si le statut ne bougera plus. */
    public boolean terminal() {
        return this != EN_ATTENTE_APPROBATION && this != EN_ATTENTE && this != EN_COURS;
    }
}
