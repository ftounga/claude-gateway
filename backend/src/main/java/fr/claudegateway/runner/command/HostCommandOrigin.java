package fr.claudegateway.runner.command;

/** Par où une commande est entrée dans la file du poste (F-284). */
public enum HostCommandOrigin {
    /** API REST (script {@code tools/poste-exec.sh}, intégration). */
    REST,
    /** Outil MCP d'une IA connectée. */
    MCP,
    /** Écran de l'application. */
    ECRAN
}
