package fr.claudegateway.atelier.routine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.AtelierChatService;
import fr.claudegateway.atelier.AtelierChatService.AtelierChatResult;
import fr.claudegateway.atelier.AtelierMcpTurnLauncher;
import fr.claudegateway.atelier.AtelierProgressListener;
import fr.claudegateway.atelier.SubjectPasses;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.live.LiveTurnRegistry;
import fr.claudegateway.atelier.skills.SkillCatalogService;
import fr.claudegateway.atelier.skills.SkillEntry;

/** F-296 / SF-296-05 — un sujet, un passage : terminal du sujet, tour sans écran, résultat tel quel. */
class SubjectPassRunnerTest {

    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private AtelierChatService chat;
    private LiveTurnRegistry liveTurns;
    private WorkspaceRepository workspaces;
    private SkillCatalogService skills;
    private SubjectPassRunner runner;
    private Workspace launch;
    private Workspace appsec;
    private Workspace mercury;

    private Workspace ws(String name, String path) {
        Workspace w = new Workspace();
        w.setId(UUID.randomUUID());
        w.setUserId(userId);
        w.setHostId(hostId);
        w.setName(name);
        w.setProjectPath(path);
        return w;
    }

    @BeforeEach
    void setUp() {
        chat = mock(AtelierChatService.class);
        liveTurns = new LiveTurnRegistry(new ObjectMapper());
        AtelierMcpTurnLauncher headless = mock(AtelierMcpTurnLauncher.class);
        when(headless.headlessListener(any(), any())).thenReturn(AtelierProgressListener.NOOP);
        workspaces = mock(WorkspaceRepository.class);
        skills = mock(SkillCatalogService.class);
        runner = new SubjectPassRunner(chat, liveTurns, headless, workspaces, skills);
        launch = ws("reporting", "dev/reporting");
        appsec = ws("AppSec", "dev/appsec");
        mercury = ws("autre nom", "/home/u/dev/mercury/");
        when(workspaces.findByUserIdAndHostId(userId, hostId)).thenReturn(List.of(launch, appsec, mercury));
    }

    private static AtelierChatResult result(String reply, boolean budgetReached, String cost) {
        return new AtelierChatResult(reply, List.of(), UUID.randomUUID(), 10, 5, 3, budgetReached,
                new BigDecimal(cost), null);
    }

    @Test
    void each_subject_runs_in_its_own_terminal_one_after_the_other_and_returns_its_result() {
        when(skills.load(eq(userId), any(), eq("suivi-hebdo"))).thenReturn(Optional.of(
                new SkillCatalogService.LoadedSkill(new SkillEntry("suivi-hebdo", "p", "", "POSTE"), "C")));
        when(chat.chatStreaming(eq(userId), eq(appsec.getId()), anyString(), any()))
                .thenReturn(result("ok\n```resultat\nfait: SECU-1597\n```", false, "0.40"));
        when(chat.chatStreaming(eq(userId), eq(mercury.getId()), anyString(), any()))
                .thenReturn(result("coupé", true, "0.60"));
        List<String> progress = new ArrayList<>();

        List<SubjectPasses.Pass> passes = runner.run(userId, launch, "suivi-hebdo", "C",
                List.of("appsec", "mercury", "absent"), new BigDecimal("4.00"), progress::add);

        assertThat(passes).extracting(SubjectPasses.Pass::subject).containsExactly("appsec", "mercury", "absent");
        assertThat(passes.get(0).complete()).isTrue();
        assertThat(passes.get(0).result()).isEqualTo("fait: SECU-1597");
        assertThat(passes.get(1).complete()).isFalse();
        assertThat(passes.get(1).reason()).isEqualTo("plafond atteint");
        assertThat(passes.get(2).reason()).isEqualTo("aucun terminal de ce nom sur le poste");
        assertThat(progress).hasSize(3);
        // Plafond 4 $ réparti entre 3 passages et l'agrégation.
        verify(chat).capSpend(userId, appsec.getId(), new BigDecimal("1.0000"));
        verify(chat).chatStreaming(eq(userId), eq(appsec.getId()),
                org.mockito.ArgumentMatchers.startsWith("/suivi-hebdo " + SubjectPasses.PASS_MARK), any());
        verify(chat).releaseSpendCap(userId, appsec.getId());
        verify(chat).unmuteOutcomePush(userId, mercury.getId());
        assertThat(liveTurns.anyLive(userId, appsec.getId())).isFalse();
    }

    @Test
    void a_busy_subject_is_never_interrupted_and_the_launch_terminal_is_skipped() {
        liveTurns.open(userId, appsec.getId());

        List<SubjectPasses.Pass> passes = runner.run(userId, launch, "suivi-hebdo", "C",
                List.of("appsec", "reporting"), null, null);

        assertThat(passes).extracting(SubjectPasses.Pass::reason).containsExactly(
                "sujet occupé, un tour y tourne déjà",
                "c'est le terminal de lancement (agrégé par le tour lui-même)");
        verify(chat, never()).chatStreaming(any(), any(), anyString(), any());
    }

    @Test
    void a_skill_absent_from_the_subject_catalog_is_embedded_and_a_failure_is_named() {
        when(skills.load(any(), any(), anyString())).thenReturn(Optional.empty());
        when(chat.chatStreaming(eq(userId), eq(appsec.getId()), anyString(), any()))
                .thenThrow(new IllegalStateException("boom"));

        List<SubjectPasses.Pass> passes = runner.run(userId, launch, "suivi-hebdo", "ÉTAPES", List.of("appsec"),
                null, null);

        assertThat(passes.get(0).reason()).isEqualTo("échec du tour (IllegalStateException)");
        verify(chat).chatStreaming(eq(userId), eq(appsec.getId()),
                org.mockito.ArgumentMatchers.contains("--- Skill suivi-hebdo ---\nÉTAPES"), any());
        verify(chat, never()).capSpend(any(), any(), any(BigDecimal.class));
    }
}
