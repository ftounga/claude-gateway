package fr.claudegateway.runner.process;

import java.util.UUID;

import org.springframework.stereotype.Service;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.exec.RunnerTargets;
import fr.claudegateway.runner.exec.RunnerToolGateway;

/**
 * <b>« Tout arrêter » depuis l'écran</b> (F-308 / SF-308-05) : déclenche, pour le terminal d'un sujet, le même
 * arrêt que la commande agent {@code kill_all_shells} (SF-308-04) — toutes les commandes de fond et leurs enfants.
 *
 * <p><b>Isolation.</b> Le sujet est chargé par {@link WorkspaceService#requireOwned(UUID, UUID)} : un sujet
 * d'autrui rend un 404 indiscernable, et la cible d'exécution est construite <b>à partir de l'entité possédée</b>
 * ({@link RunnerTargets#of(Workspace)}), jamais d'un identifiant venu du client. Le résultat porté au client est
 * neutre ({@code ok} + message en français) : jamais de trace technique.</p>
 */
@Service
public class BackgroundProcessStopService {

    /** Ce que l'écran reçoit : l'issue et un message lisible (confirmation du runner, ou erreur propre). */
    public record StopAllResponse(boolean ok, String message) {
    }

    private final WorkspaceService workspaceService;
    private final RunnerToolGateway runnerToolGateway;

    public BackgroundProcessStopService(WorkspaceService workspaceService, RunnerToolGateway runnerToolGateway) {
        this.workspaceService = workspaceService;
        this.runnerToolGateway = runnerToolGateway;
    }

    /**
     * Arrête toutes les commandes de fond du terminal du sujet. Lève si le sujet n'est pas possédé
     * ({@code requireOwned}) ; sinon rend toujours une issue, même quand le runner refuse ou est absent.
     */
    public StopAllResponse stopAll(UUID userId, UUID workspaceId) {
        Workspace workspace = workspaceService.requireOwned(userId, workspaceId);
        RunnerTarget target = RunnerTargets.of(workspace);
        RunnerCallResult result = runnerToolGateway.killAllShells(target, UUID.randomUUID().toString());
        if (result.ok()) {
            return new StopAllResponse(true, result.content());
        }
        String message = result.errorMessage() == null || result.errorMessage().isBlank()
                ? "Impossible d'arrêter les commandes de fond pour le moment."
                : result.errorMessage();
        return new StopAllResponse(false, message);
    }
}
