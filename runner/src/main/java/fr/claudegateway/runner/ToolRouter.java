package fr.claudegateway.runner;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Aiguillage des outils du runner (F-38 / SF-38-07) : {@code bash} va au {@link BashTool}, les
 * outils {@code teams_*} à la liaison Teams (F-87 / SF-87-03), tout le reste au {@link FileTools}.
 * Une seule ligne de décision, isolée ici pour rester testable — et pour que l'ajout d'un outil ne
 * touche ni l'aiguilleur de trames ni les outils existants.
 */
public final class ToolRouter implements ToolExecutor {

    /** Préfixe commun des outils du volet Teams. Le reste du runner n'en sait pas davantage. */
    static final String TEAMS_PREFIX = "teams_";

    private final FileTools files;
    private final BashTool bash;
    private final fr.claudegateway.runner.teams.TeamsTools teams;
    private final WorktreeTool worktree;
    /** Regarder une vidéo (F-190 / SF-190-01), ou {@code null} : l'appel est alors refusé. */
    private final fr.claudegateway.runner.video.VideoTools.Bound video;
    /** Rendre une vidéo (F-215 / SF-215-02), ou {@code null} : l'appel est alors refusé. */
    private final fr.claudegateway.runner.video.render.RenderTools.Bound render;
    /** Lire la conversation Teams ouverte (F-283 / SF-283-02), ou {@code null} : rien n'est annoncé. */
    private final fr.claudegateway.runner.teamsuia.TeamsUiaTools teamsUia;

    public ToolRouter(FileTools files, BashTool bash) {
        this(files, bash, null, null);
    }

    public ToolRouter(FileTools files, BashTool bash,
            fr.claudegateway.runner.teams.TeamsTools teams) {
        this(files, bash, teams, null);
    }

    /**
     * @param teams    outils du volet Teams, ou {@code null} quand ce runner n'en a pas : un appel
     *                 {@code teams_*} est alors refusé comme n'importe quel outil non supporté
     * @param worktree cycle de vie des worktrees isolés de {@code task} (F-150 / SF-150-01), ou
     *                 {@code null} : un appel {@code worktree_*} est alors refusé en
     *                 {@code unsupported_tool} — exactement ce que fait un runner antérieur
     */
    public ToolRouter(FileTools files, BashTool bash,
            fr.claudegateway.runner.teams.TeamsTools teams, WorktreeTool worktree) {
        this(files, bash, teams, worktree, null);
    }

    /**
     * @param video outils vidéo liés au projet (F-190 / SF-190-01), ou {@code null} : la capacité
     *              {@code video} n'est alors pas annoncée et la gateway ne les déclare pas
     */
    public ToolRouter(FileTools files, BashTool bash,
            fr.claudegateway.runner.teams.TeamsTools teams, WorktreeTool worktree,
            fr.claudegateway.runner.video.VideoTools.Bound video) {
        this(files, bash, teams, worktree, video, null);
    }

    /**
     * @param render rendu vidéo lié au projet (F-215 / SF-215-02), ou {@code null} : la capacité
     *               {@code video_render} n'est alors pas annoncée
     */
    public ToolRouter(FileTools files, BashTool bash,
            fr.claudegateway.runner.teams.TeamsTools teams, WorktreeTool worktree,
            fr.claudegateway.runner.video.VideoTools.Bound video,
            fr.claudegateway.runner.video.render.RenderTools.Bound render) {
        this(files, bash, teams, worktree, video, render, null);
    }

    /**
     * @param teamsUia lecture de Teams par l'accessibilité Windows (F-283 / SF-283-02), ou {@code null} (volet
     *                 Teams interdit par {@code --no-teams}) : ni {@code teams-uia} ni {@code teams-uia-off}
     */
    public ToolRouter(FileTools files, BashTool bash,
            fr.claudegateway.runner.teams.TeamsTools teams, WorktreeTool worktree,
            fr.claudegateway.runner.video.VideoTools.Bound video,
            fr.claudegateway.runner.video.render.RenderTools.Bound render,
            fr.claudegateway.runner.teamsuia.TeamsUiaTools teamsUia) {
        this.teamsUia = teamsUia;
        this.render = render;
        this.video = video;
        this.files = files;
        this.bash = bash;
        this.teams = teams;
        this.worktree = worktree;
    }

    @Override
    public ToolOutcome execute(String tool, JsonNode input, ToolContext context) {
        // F-283 / SF-283-02 : lecture seule de la fenêtre Teams, indépendante de la liaison Chrome (teams_*).
        if (fr.claudegateway.runner.teamsuia.TeamsUiaTools.handles(tool)) {
            return teamsUia == null
                    ? ToolOutcome.error("unsupported_tool",
                            "La lecture de Teams n'est pas permise sur ce poste (--no-teams).")
                    : teamsUia.execute(tool, input, context);
        }
        if (tool != null && tool.startsWith(TEAMS_PREFIX)) {
            return teams == null
                    ? ToolOutcome.error("unsupported_tool",
                            "Le volet Teams n'est pas actif sur cette machine : " + tool)
                    : teams.execute(tool, input, context);
        }
        // F-121 / SF-121-07 : relecture et arrêt d'une commande de fond. La gateway ne les émet que si
        // la capacité bash_background est annoncée ; un montage sans arrière-plan les refuse proprement.
        if ("bash_output".equals(tool)) {
            return bash.outputOf(input);
        }
        if ("kill_shell".equals(tool)) {
            return bash.killOf(input);
        }
        // F-308 / SF-308-04 : « tout arrêter » — arrêt de toutes les commandes de fond du poste (arbre compris).
        if ("kill_all_shells".equals(tool)) {
            return bash.killAllShells();
        }
        // Rendre une vidéo (F-215 / SF-215-02) : il lance des programmes — refusé si l'exécution de
        // commandes est interdite sur ce poste, comme bash.
        if (fr.claudegateway.runner.video.render.RenderTools.handles(tool)) {
            if (render == null) {
                return ToolOutcome.error("unsupported_tool",
                        "Ce runner ne sait pas rendre de vidéo : mettez-le à jour (" + tool + ").");
            }
            if (!bash.enabled()) {
                return ToolOutcome.error("unsupported_tool",
                        "L'exécution de commandes est désactivée sur ce poste : le rendu vidéo aussi.");
            }
            return render.execute(tool, input, context);
        }
        // Regarder une vidéo (F-190 / SF-190-01) : indépendant du volet Teams.
        if (fr.claudegateway.runner.video.VideoTools.handles(tool)) {
            return video == null
                    ? ToolOutcome.error("unsupported_tool",
                            "Ce runner ne sait pas extraire les images d'une vidéo : " + tool)
                    : video.execute(tool, input, context);
        }
        // Worktrees isolés de `task` (F-150 / SF-150-01). Un runner sans ce montage — ou un runner
        // antérieur — n'entre pas ici : l'appel file au `unsupported_tool` de FileTools, ce qui est
        // exactement la rétro-compatibilité attendue.
        if (WorktreeTool.handles(tool) && worktree != null) {
            return worktree.execute(tool, input, context);
        }
        // Captures de preuve (F-212 / SF-212-01) : une session de commandes dans un même shell.
        if (ProofRun.TOOL.equals(tool)) {
            return bash.proofRun(input, context);
        }
        return "bash".equals(tool) ? bash.run(input, context) : files.execute(tool, input, context);
    }

    /**
     * Capacités annoncées à la gateway dans la trame {@code ready} (contrat §2.1). {@code bash}
     * n'apparaît que si la machine l'a autorisé : la gateway refuse alors l'appel avant même de
     * l'émettre, et l'utilisateur voit pourquoi.
     */
    public List<String> capabilities() {
        List<String> capabilities = new ArrayList<>();
        capabilities.add("files");
        if (bash.enabled()) {
            capabilities.add("bash");
            // F-195 / SF-195-02 : combien de commandes ce poste accepte à la fois. Sans cette annonce
            // (runner ancien), la gateway compte 1 et n'envoie rien en parallèle.
            capabilities.add(BashTool.PARALLEL_CAPABILITY_PREFIX + bash.concurrency());
            // F-212 / SF-212-01 : sessions de preuve (proof_run). Sans cette annonce (runner ancien),
            // la gateway répond « mettez à jour le poste » au lieu d'émettre l'appel.
            capabilities.add(ProofRun.CAPABILITY);
            // F-247 / SF-247-06 : ce poste sait céder la place (priorité basse, refus busy_deferred,
            // préemption). Sans cette annonce, la gateway n'envoie AUCUN relevé.
            capabilities.add(BashTool.LOW_PRIORITY_CAPABILITY);
            // F-284 / SF-284-01 : le champ `shell` d'un appel est compris, et voici les interpréteurs
            // présents. Sans cette annonce (runner ancien), la gateway n'envoie jamais le champ.
            capabilities.add(BashTool.SHELL_CHOICE_CAPABILITY);
            for (ShellElection.Kind kind : bash.availableShells()) {
                capabilities.add(BashTool.SHELL_CAPABILITY_PREFIX + kind.declared());
            }
        }
        // F-121 / SF-121-07 : l'arrière-plan (run_in_background + bash_output/kill_shell) n'est annoncé
        // que si l'exécution est autorisée ET qu'un registre est monté. Sans cette annonce, la gateway
        // sait d'avance de ne pas émettre ces outils, et le comportement d'un runner ancien est intact.
        if (bash.backgroundEnabled()) {
            capabilities.add("bash_background");
            // F-293 / SF-293-02 : le poste suit les process de fond (convention CG_PROGRESS, commandes de fond) et
            // en pousse l'instantané à la gateway. Un runner ancien ne l'annonce pas : ni outil, ni doctrine.
            capabilities.add(fr.claudegateway.runner.progress.ProcessWatcher.CAPABILITY);
        }
        // Teams (F-87 / SF-87-03) : annoncée seulement si la machine l'autorise. Sans elle, la
        // gateway sait d'avance que ce poste ne lira pas Teams, et l'écran le dit sans appeler.
        if (teams != null && teams.enabled()) {
            capabilities.add(fr.claudegateway.runner.teams.TeamsTools.CAPABILITY);
        }
        // F-190 / SF-190-01 : annoncée dès que les outils vidéo sont montés, Teams ou pas.
        if (video != null) {
            capabilities.add(fr.claudegateway.runner.video.VideoTools.CAPABILITY);
        }
        // F-215 / SF-215-02 : le rendu lance des programmes — annoncé seulement si bash est autorisé.
        if (render != null && bash.enabled()) {
            capabilities.add(fr.claudegateway.runner.video.render.RenderTools.CAPABILITY);
        }
        // F-249 / SF-249-02 : ce poste surveille <racine>/jarvis/mails/ et dépose les mails Outlook. Sans cette
        // annonce (runner ancien), l'écran dit « mettez le poste à jour ».
        capabilities.add(fr.claudegateway.runner.mail.MailDepositWatcher.CAPABILITY);
        // F-311 / SF-311-02 : insertion dans un fichier avec contrôle d'empreinte. Sans cette annonce, les décisions
        // relevées attendent et l'écran dit « mettez le poste à jour ».
        capabilities.add(FileInsertion.CAPABILITY);
        // F-283 / SF-283-02 : `teams-uia` (Windows PowerShell joignable) ou `teams-uia-off` (poste non Windows).
        // Sans aucune des deux (runner ancien), l'écran dit « mettez à jour le runner ».
        if (teamsUia != null) {
            capabilities.addAll(teamsUia.capabilities());
        }
        return List.copyOf(capabilities);
    }
}
