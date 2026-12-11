package fr.claudegateway.atelier.skills;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.actions.TerminalAction;
import fr.claudegateway.atelier.actions.TerminalActionQui;
import fr.claudegateway.atelier.actions.TerminalActionRepository;
import fr.claudegateway.atelier.actions.TerminalActionStatus;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.exec.RunnerToolGateway;

/** F-296 / SF-296-06 — les faits rassemblés par la porte du contrat de sortie. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OutputContractGateTest {

    @Mock private RunnerToolGateway gateway;
    @Mock private TerminalActionRepository actions;

    private final UUID userId = UUID.randomUUID();

    private static RunnerCallResult exit(int code, String content) {
        return new RunnerCallResult(code == 0, content, false, code, 5L, null, null, null, "", false);
    }

    private Workspace onHost() {
        Workspace w = new Workspace();
        w.setId(UUID.randomUUID());
        w.setUserId(userId);
        w.setExecutionTarget(WorkspaceExecutionTarget.RUNNER);
        w.setHostId(UUID.randomUUID());
        w.setProjectPath("reporting");
        return w;
    }

    private static TerminalAction action(TerminalActionQui qui, String description) {
        TerminalAction a = new TerminalAction();
        a.setQui(qui);
        a.setDescription(description);
        return a;
    }

    @Test
    void the_gate_reads_the_control_code_the_actions_file_and_my_open_waits_of_this_terminal() {
        Workspace workspace = onHost();
        SkillOutputContract contract = new SkillOutputContract("python3 controle.py", "~/dev/a/{date}/actions.md",
                List.of());
        when(gateway.bash(any(), anyString(), eq("python3 controle.py"), isNull(), anyLong(), isNull()))
                .thenReturn(exit(2, "KO"));
        when(gateway.bash(any(), anyString(), org.mockito.ArgumentMatchers.startsWith("cat \"$HOME/dev/a/"),
                isNull(), anyLong(), isNull())).thenReturn(exit(0, "message : AppSec RH SECU-1597\n"));
        when(actions.findByUserIdAndWorkspaceIdAndStatusInOrderByCreatedAtAsc(userId, workspace.getId(),
                TerminalActionStatus.OPEN_STATES)).thenReturn(List.of(action(TerminalActionQui.MOI, "Relancer ECS-1838"),
                        action(TerminalActionQui.TIERS, "Attendre SIP-1")));

        List<String> kos = new OutputContractGate(gateway, actions).check(userId, workspace, contract, "rien",
                List.of(), List.of());

        assertThat(kos).hasSize(3);
        assertThat(kos.get(0)).contains("code de sortie 2");
        assertThat(kos.get(1)).contains("SECU-1597");
        assertThat(kos.get(2)).contains("ECS-1838");
    }

    @Test
    void without_a_host_nothing_is_launched_and_the_ko_says_why() {
        Workspace hosted = new Workspace();
        hosted.setId(UUID.randomUUID());
        hosted.setUserId(userId);

        List<String> kos = new OutputContractGate(gateway, actions).check(userId, hosted,
                new SkillOutputContract("python3 c.py", null, List.of()), "ok", List.of(), List.of());

        assertThat(kos).containsExactly("contrôle « python3 c.py » non lancé : ce terminal n'a pas de poste");
        verifyNoInteractions(gateway);
    }

    @Test
    void the_cat_command_expands_home() {
        assertThat(OutputContractGate.catCommand("~/dev/x.md")).isEqualTo("cat \"$HOME/dev/x.md\"");
        assertThat(OutputContractGate.catCommand("/tmp/x.md")).isEqualTo("cat \"/tmp/x.md\"");
    }
}
