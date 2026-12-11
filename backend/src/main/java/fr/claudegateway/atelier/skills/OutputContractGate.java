package fr.claudegateway.atelier.skills;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.actions.TerminalAction;
import fr.claudegateway.atelier.actions.TerminalActionQui;
import fr.claudegateway.atelier.actions.TerminalActionRepository;
import fr.claudegateway.atelier.actions.TerminalActionStatus;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.exec.RunnerToolGateway;

/**
 * <b>La porte du contrat de sortie</b> (F-296 / SF-296-06) : rassemble les faits du tour que la réponse doit
 * refléter — code de sortie de la commande de contrôle et fichier d'actions (lus sur le poste, à sa racine), attentes
 * ouvertes de l'utilisateur dans ce terminal — puis laisse {@link OutputContractCheck} les comparer à la réponse.
 * Aucune IA ne juge. Ne lève jamais : une panne devient un KO nommé.
 *
 * <p><b>Isolation</b> : le terminal est celui du tour (déjà possédé) ; les attentes sont relues par
 * {@code user_id + workspace_id} ; la cible runner est le poste <b>de ce terminal</b>.</p>
 */
@Service
public class OutputContractGate {

    private static final Logger log = LoggerFactory.getLogger(OutputContractGate.class);
    /** Délai de la commande de contrôle. */
    static final long CONTROL_TIMEOUT_MS = 120_000L;
    static final long READ_TIMEOUT_MS = 30_000L;
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");

    private final RunnerToolGateway gateway;
    private final TerminalActionRepository actions;

    public OutputContractGate(RunnerToolGateway gateway, TerminalActionRepository actions) {
        this.gateway = gateway;
        this.actions = actions;
    }

    /** Les KO du tour ; vide = contrat tenu. */
    public List<String> check(UUID userId, Workspace workspace, SkillOutputContract contract, String reply,
            List<String> publishedPages, List<String> toolOutputs) {
        boolean onHost = workspace.getHostId() != null && workspace.isRunnerTarget();
        RunnerTarget root = onHost ? new RunnerTarget(workspace.getHostId(), workspace.getId(), "") : null;
        Integer exit = null;
        String controlError = null;
        if (contract.control() != null) {
            if (root == null) {
                controlError = "ce terminal n'a pas de poste";
            } else {
                RunnerCallResult run = safeBash(root, contract.control(), CONTROL_TIMEOUT_MS);
                if (run == null || (run.exitCode() == null && !run.ok())) {
                    controlError = run == null ? "poste injoignable"
                            : (run.errorMessage() == null ? run.errorCode() : run.errorMessage());
                } else {
                    exit = run.exitCode() == null ? (run.ok() ? 0 : null) : run.exitCode();
                }
            }
        }
        String actionsFile = contract.actionsFileFor(LocalDate.now(PARIS));
        String actionsContent = null;
        String actionsError = null;
        if (actionsFile != null) {
            if (root == null) {
                actionsError = "ce terminal n'a pas de poste";
            } else {
                RunnerCallResult read = safeBash(root, catCommand(actionsFile), READ_TIMEOUT_MS);
                if (read == null || !read.ok() || (read.exitCode() != null && read.exitCode() != 0)) {
                    actionsError = "absent ou illisible";
                } else {
                    actionsContent = read.content();
                }
            }
        }
        List<String> openMine = openUserActions(userId, workspace);
        List<String> kos = OutputContractCheck.kos(contract, new OutputContractCheck.Facts(reply, exit, controlError,
                actionsFile, actionsContent, actionsError, publishedPages, toolOutputs, openMine));
        log.info("Contrôle de sortie du skill (workspace={}) : {} KO", workspace.getId(), kos.size());
        return kos;
    }

    /** {@code cat} du fichier, {@code ~/} ramené à {@code $HOME} (développé par bash comme par PowerShell). */
    static String catCommand(String path) {
        String p = path.strip();
        String target = p.startsWith("~/") ? "$HOME/" + p.substring(2) : p;
        return "cat \"" + target.replace("\"", "") + "\"";
    }

    private RunnerCallResult safeBash(RunnerTarget target, String command, long timeoutMs) {
        try {
            return gateway.bash(target, UUID.randomUUID().toString(), command, null, timeoutMs, null);
        } catch (RuntimeException ex) {
            log.debug("Contrôle de sortie : commande non lancée ({})", ex.getClass().getSimpleName());
            return null;
        }
    }

    private List<String> openUserActions(UUID userId, Workspace workspace) {
        try {
            return actions.findByUserIdAndWorkspaceIdAndStatusInOrderByCreatedAtAsc(userId, workspace.getId(),
                    TerminalActionStatus.OPEN_STATES).stream()
                    .filter(a -> a.getQui() == TerminalActionQui.MOI)
                    .map(TerminalAction::getDescription)
                    .toList();
        } catch (RuntimeException ex) {
            log.debug("Contrôle de sortie : attentes non lues ({})", ex.getClass().getSimpleName());
            return List.of();
        }
    }
}
