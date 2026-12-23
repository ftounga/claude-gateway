package fr.claudegateway.runner;

import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Registre <b>machine</b> des commandes lancées en arrière-plan (F-121 / SF-121-07).
 *
 * <p>Un serveur de dev ou un build long appartient à la <b>machine</b>, pas à un dossier de projet :
 * ce registre est donc un singleton partagé par tous les {@link ProjectScopes routeurs de projet},
 * pour que {@code bash_output} et {@code kill_shell} retrouvent un processus quel que soit le projet
 * du tour qui le relit.</p>
 *
 * <p>Il est <b>borné</b> à {@link #MAX_SHELLS} commandes de fond simultanées : au-delà, on fait
 * d'abord le ménage des processus terminés, puis on refuse — une machine ne doit pas se remplir de
 * processus détachés qu'on n'observe plus.</p>
 */
public final class BackgroundShells {

    /** Nombre maximal de commandes de fond simultanées sur une machine. */
    static final int MAX_SHELLS = 8;

    private final Map<String, BackgroundShell> shells = new ConcurrentHashMap<>();
    private final AtomicInteger counter = new AtomicInteger();

    /**
     * F-293 / SF-293-02 : les registres vivants de ce runner, que le suivi des process relit sans les posséder
     * (références faibles : un registre abandonné — tests, montage remplacé — disparaît seul).
     */
    private static final java.util.Set<BackgroundShells> LIVE =
            java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()));

    public BackgroundShells() {
        LIVE.add(this);
    }

    /**
     * F-293 / SF-293-02 : l'instantané de toutes les commandes de fond de ce runner — en cours, ou finies depuis
     * moins de 24 h (une commande finie reste relisible tant que le registre ne l'a pas libérée).
     */
    public static java.util.List<fr.claudegateway.runner.progress.TrackedProcess> trackedAll() {
        java.util.List<BackgroundShells> registries;
        synchronized (LIVE) {
            registries = new java.util.ArrayList<>(LIVE);
        }
        java.util.List<fr.claudegateway.runner.progress.TrackedProcess> out = new java.util.ArrayList<>();
        for (BackgroundShells registry : registries) {
            out.addAll(registry.tracked());
        }
        return out;
    }

    /** Les commandes de CE registre à montrer : en cours, ou finies depuis moins de 24 h. */
    java.util.List<fr.claudegateway.runner.progress.TrackedProcess> tracked() {
        long horizon = System.currentTimeMillis() - java.time.Duration.ofHours(24).toMillis();
        java.util.List<fr.claudegateway.runner.progress.TrackedProcess> out = new java.util.ArrayList<>();
        for (BackgroundShell shell : shells.values()) {
            Long ended = shell.endedAt();
            if (ended == null || ended >= horizon) {
                out.add(shell.snapshot());
            }
        }
        return out;
    }

    /**
     * Enregistre un processus déjà démarré et rend son identifiant, ou {@link Optional#empty()} si le
     * registre est plein (après ménage). L'appelant ({@link BashTool}) a construit et démarré le
     * processus ; ici on ne fait que le suivre.
     */
    public synchronized Optional<String> register(String command, Process process) {
        return register(command, process, null);
    }

    /**
     * Même chose, en retenant l'appel d'outil qui a lancé la commande (F-293 / SF-293-02) : la gateway en déduit
     * le sujet.
     */
    public synchronized Optional<String> register(String command, Process process, String callId) {
        // Ménage SEULEMENT sous pression : un processus terminé garde sa sortie finale (et son code)
        // relisible par bash_output tant qu'il reste de la place — on ne l'efface que pour libérer un
        // emplacement au profit d'une nouvelle commande.
        if (shells.size() >= MAX_SHELLS) {
            reap();
        }
        if (shells.size() >= MAX_SHELLS) {
            return Optional.empty();
        }
        String id = "bash_" + counter.incrementAndGet();
        shells.put(id, new BackgroundShell(id, command, process, callId));
        return Optional.of(id);
    }

    /** Sortie nouvelle d'une commande de fond, ou {@link Optional#empty()} si l'identifiant est inconnu. */
    public Optional<String> output(String id) {
        BackgroundShell shell = shells.get(id);
        return shell == null ? Optional.empty() : Optional.of(shell.drain());
    }

    /** Tue une commande de fond, ou {@link Optional#empty()} si l'identifiant est inconnu. */
    public Optional<String> kill(String id) {
        BackgroundShell shell = shells.get(id);
        return shell == null ? Optional.empty() : Optional.of(shell.kill());
    }

    /**
     * Arrête <b>toutes</b> les commandes de fond encore en cours (arbre de processus compris, via
     * {@link BackgroundShell#kill()}) et rend un récapitulatif confirmant ce qui a été arrêté
     * (F-308 / SF-308-04). Idempotent : aucune commande en cours ⇒ le dit, sans erreur.
     */
    public synchronized String killAll() {
        java.util.List<String> arretees = new java.util.ArrayList<>();
        for (BackgroundShell shell : shells.values()) {
            if (!shell.finished()) {
                shell.kill();
                arretees.add(shell.id() + " (" + shell.commandLabel() + ")");
            }
        }
        if (arretees.isEmpty()) {
            return "Aucune tâche de fond en cours à arrêter.";
        }
        return "Arrêté " + arretees.size() + " tâche"
                + (arretees.size() > 1 ? "s" : "") + " de fond : " + String.join(", ", arretees) + ".";
    }

    /** Nombre de commandes actuellement suivies — pour les tests et le ménage. */
    int size() {
        return shells.size();
    }

    /** Retire du registre les processus terminés ou tués : ils ne sont plus à observer. */
    private void reap() {
        Iterator<Map.Entry<String, BackgroundShell>> it = shells.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().finished()) {
                it.remove();
            }
        }
    }
}
