package fr.claudegateway.runner.process;

import java.util.Map;

import fr.claudegateway.agent.AgentTool;

/**
 * <b>L'agent lit l'avancement des travaux de fond</b> (F-293 / SF-293-03, D6 et D7 du cadrage).
 *
 * <p>Deux littéraux <b>stables</b> (préfixe caché F-134 : rien de volatil) : l'outil {@code process_status}, et le
 * paragraphe de convention ajouté à la description de {@code bash}. Tous deux ne sont donnés que si le poste annonce
 * la capacité {@link #CAPABILITY} — une propriété stable du poste.</p>
 */
public final class ProcessToolCatalog {

    /** Nom de l'outil. */
    public static final String STATUS = "process_status";
    /** Capacité du runner (SF-293-02). */
    public static final String CAPABILITY = "process_progress";

    /** La convention, ajoutée à la description de {@code bash} : c'est elle qui fait instrumenter les scripts longs. */
    public static final String BASH_CONVENTION = " TRAVAUX LONGS (plus d'une minute : audit, collecte, migration, "
            + "build) : lance-les avec run_in_background, jamais en « nohup … & » muet — sinon personne ne voit "
            + "qu'ils avancent. Tout script long que tu écris PUBLIE sa progression (convention CG_PROGRESS) en "
            + "ajoutant des lignes JSON à \"$CG_PROGRESS_DIR/<nom>.jsonl\" (variable posée par le poste ; repli "
            + "~/.claude-gateway/progress) : au début name, total, unit et pid ; puis done et step à chaque étape ; "
            + "à la fin state \"done\" ou \"failed\" avec exit (et msg). Champs facultatifs, une ligne complète les "
            + "précédentes ; log = chemin d'un journal dont on montre la fin. "
            + "Bash : P=\"${CG_PROGRESS_DIR:-$HOME/.claude-gateway/progress}/audit.jsonl\"; mkdir -p \"$(dirname "
            + "\"$P\")\"; echo \"{\\\"name\\\":\\\"Audit\\\",\\\"total\\\":$N,\\\"pid\\\":$(cat /proc/$$/winpid "
            + "2>/dev/null || echo $$)}\" >> \"$P\". "
            + "Python : open(path, \"a\").write(json.dumps({\"done\": i, \"step\": s}) + \"\\n\"), pid=os.getpid(). "
            + "PowerShell : Add-Content $p (@{done=$i; step=$s} | ConvertTo-Json -Compress), pid=$PID. "
            + "Une commande de fond peut aussi écrire CG_PROGRESS {…} sur sa sortie. "
            + "L'utilisateur voit l'avancement dans le terminal ; process_status te le rend.";

    static final AgentTool STATUS_TOOL = new AgentTool(STATUS,
            "Où en sont les travaux de fond de ce poste (scripts qui publient leur progression, commandes lancées "
                    + "avec run_in_background) : nom, état (en cours, fini, échec, arrêté, perdu de vue, silencieux), "
                    + "étape, avancement et pourcentage, débit et fin estimée, durée, dernières lignes. Lecture "
                    + "seule, sans passer par le poste. À utiliser pour répondre à « où en est … ? » avant de "
                    + "fouiller les journaux. nom (facultatif) filtre sur le nom.",
            Map.of("type", "object",
                    "properties", Map.of("nom", Map.of("type", "string",
                            "description", "Partie du nom du travail (facultatif)."))));

    private ProcessToolCatalog() {
    }

    /** L'outil (littéral stable). */
    public static AgentTool tool() {
        return STATUS_TOOL;
    }

    /** Vrai si ce nom est l'outil de ce catalogue. */
    public static boolean isProcessTool(String name) {
        return STATUS.equals(name);
    }
}
