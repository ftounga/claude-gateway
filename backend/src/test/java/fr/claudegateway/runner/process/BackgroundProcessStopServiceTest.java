package fr.claudegateway.runner.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.exec.RunnerToolGateway;

/** F-308 / SF-308-05 — « Tout arrêter » côté service : isolation par requireOwned, issue toujours rendue. */
class BackgroundProcessStopServiceTest {

    private final WorkspaceService workspaceService = mock(WorkspaceService.class);
    private final RunnerToolGateway runnerToolGateway = mock(RunnerToolGateway.class);
    private final BackgroundProcessStopService service =
            new BackgroundProcessStopService(workspaceService, runnerToolGateway);

    private static RunnerCallResult ok(String content) {
        return new RunnerCallResult(true, content, false, null, 0L, null, null, null, "", false);
    }

    @Test
    @DisplayName("sujet possédé : appelle killAllShells avec la cible du sujet et rend la confirmation")
    void ownedCallsKillAllShells() {
        UUID userId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID hostId = UUID.randomUUID();
        Workspace workspace = mock(Workspace.class);
        when(workspace.getHostId()).thenReturn(hostId);
        when(workspace.getId()).thenReturn(workspaceId);
        when(workspace.getProjectPath()).thenReturn("sujet");
        when(workspaceService.requireOwned(userId, workspaceId)).thenReturn(workspace);
        when(runnerToolGateway.killAllShells(any(RunnerTarget.class), any()))
                .thenReturn(ok("2 commande(s) de fond arrêtée(s)."));

        BackgroundProcessStopService.StopAllResponse response = service.stopAll(userId, workspaceId);

        assertThat(response.ok()).isTrue();
        assertThat(response.message()).isEqualTo("2 commande(s) de fond arrêtée(s).");
        verify(runnerToolGateway).killAllShells(eq(new RunnerTarget(hostId, workspaceId, "sujet")), any());
    }

    @Test
    @DisplayName("runner indisponible : issue ok=false avec un message lisible, aucune exception")
    void runnerErrorBecomesCleanIssue() {
        UUID userId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        when(workspaceService.requireOwned(userId, workspaceId)).thenReturn(mock(Workspace.class));
        when(runnerToolGateway.killAllShells(any(RunnerTarget.class), any()))
                .thenReturn(RunnerCallResult.backendError("runner_unavailable", "Aucun poste connecté."));

        BackgroundProcessStopService.StopAllResponse response = service.stopAll(userId, workspaceId);

        assertThat(response.ok()).isFalse();
        assertThat(response.message()).isEqualTo("Aucun poste connecté.");
    }

    @Test
    @DisplayName("ISOLATION : un sujet d'autrui (requireOwned lève) n'arrête rien")
    void notOwnedNeverCallsRunner() {
        UUID userId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        when(workspaceService.requireOwned(userId, workspaceId))
                .thenThrow(new IllegalStateException("not owned"));

        assertThatThrownBy(() -> service.stopAll(userId, workspaceId)).isInstanceOf(RuntimeException.class);
        verify(runnerToolGateway, never()).killAllShells(any(), any());
    }
}
