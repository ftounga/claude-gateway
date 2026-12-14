package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import fr.claudegateway.agent.AgentTool;
import fr.claudegateway.agent.AiAgentProvider;
import fr.claudegateway.agent.StubAiAgentProvider;
import fr.claudegateway.atelier.skills.SkillCatalogService;
import fr.claudegateway.atelier.skills.SkillEntry;
import fr.claudegateway.byok.ByokKeyService;
import fr.claudegateway.quota.QuotaService;

/**
 * F-177 / SF-177-03 — {@code /nom texte} charge le skill de façon déterministe (dans le message, jamais
 * dans la consigne système) ; l'outil {@code skill} est offert hors Teams.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AtelierChatServiceSkillInvocationTest {

    @Mock private WorkspaceService workspaceService;
    @Mock private AtelierMessageRepository messageRepository;
    @Mock private ByokKeyService byokKeyService;
    @Mock private QuotaService quotaService;
    @Mock private fr.claudegateway.git.GitTokenService gitTokenService;
    @Mock private fr.claudegateway.git.GitHubClient gitHubClient;
    @Mock private fr.claudegateway.runner.exec.RunnerToolGateway runnerToolGateway;
    @Mock private fr.claudegateway.runner.channel.RunnerCallDispatcher runnerCallDispatcher;
    @Mock private fr.claudegateway.runner.exec.RunnerConfirmationGate confirmationGate;
    @Mock private fr.claudegateway.runner.audit.RunnerAuditService runnerAuditService;
    @Mock private fr.claudegateway.runner.host.RunnerHostService runnerHostService;
    @Mock private SkillCatalogService skills;

    private StubAiAgentProvider agentProvider;
    private AtelierChatService service;
    private final UUID userId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();
    private Workspace workspace;

    @BeforeEach
    void setUp() {
        agentProvider = new StubAiAgentProvider();
        service = new AtelierChatService(workspaceService, messageRepository, (AiAgentProvider) agentProvider,
                byokKeyService, quotaService,
                new fr.claudegateway.atelier.git.GitWorkspaceService(workspaceService, gitTokenService,
                        gitHubClient, new fr.claudegateway.git.GitProperties(null, null, null, null, null, null)),
                runnerToolGateway, runnerCallDispatcher, confirmationGate, runnerAuditService,
                fr.claudegateway.runner.relay.RunnerRelayBroadcaster.disabled(),
                runnerHostService,
                new AtelierProperties(null, null, null, null, null, null, null, null, null, null, null, null, true));
        service.setSkillCatalog(skills);
        when(byokKeyService.resolveActiveApiKey(userId)).thenReturn(Optional.empty());
        when(quotaService.currentUsage(userId)).thenReturn(
                new fr.claudegateway.quota.UsageSnapshot(0L, 12_000_000L, 12_000_000L, null, null));
        when(messageRepository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(workspaceId, userId))
                .thenReturn(List.of());
        when(messageRepository.save(any(AtelierMessage.class))).thenAnswer(invocation -> {
            AtelierMessage saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(UUID.randomUUID());
            }
            return saved;
        });
        workspace = new Workspace();
        workspace.setId(workspaceId);
        workspace.setUserId(userId);
        workspace.setSource(WorkspaceSource.ARCHIVE);
        when(workspaceService.requireOwned(userId, workspaceId)).thenReturn(workspace);
        when(workspaceService.tree(userId, workspaceId)).thenReturn(List.of());
    }

    @Test
    void slashSkillJoinsTheSkillToTheMessageNotTheSystem() {
        SkillEntry entry = new SkillEntry("ticket-jira", ".claude/skills/ticket-jira.md", "", "POSTE");
        when(skills.load(eq(userId), eq(workspace), eq("ticket-jira")))
                .thenReturn(Optional.of(new SkillCatalogService.LoadedSkill(entry, "ÉTAPES_DU_TICKET")));
        agentProvider.enqueueFinal("ok");

        service.chat(userId, workspaceId, "/ticket-jira DECPB-200");

        String messages = String.valueOf(agentProvider.lastRequest.messages());
        assertThat(messages).contains(AtelierChatService.INVOKED_SKILL_HEADER + "ticket-jira")
                .contains("ÉTAPES_DU_TICKET").contains("/ticket-jira DECPB-200");
        assertThat(agentProvider.lastRequest.system()).doesNotContain("ÉTAPES_DU_TICKET");
    }

    // ------------------------------------------------------------------ F-296 / SF-296-02

    @Test
    void aMessageEqualToATriggerLoadsItsSkillAndShowsTheLoad() {
        SkillEntry entry = new SkillEntry("suivi-hebdo", ".claude/skills/suivi-hebdo.md", "", "POSTE");
        when(skills.skillForTrigger(eq(userId), eq(workspace), eq("suivi du jour")))
                .thenReturn(Optional.of("suivi-hebdo"));
        when(skills.load(eq(userId), eq(workspace), eq("suivi-hebdo")))
                .thenReturn(Optional.of(new SkillCatalogService.LoadedSkill(entry, "ÉTAPES_DU_SUIVI")));
        agentProvider.enqueueFinal("ok");
        List<AtelierProgressListener.AtelierStepEvent> steps = new java.util.concurrent.CopyOnWriteArrayList<>();

        service.chatStreaming(userId, workspaceId, "suivi du jour", new AtelierProgressListener() {
            @Override
            public void onAction(AtelierStepEvent step) {
                steps.add(step);
            }

            @Override
            public void onText(String text) {
            }
        });

        String messages = String.valueOf(agentProvider.lastRequest.messages());
        assertThat(messages).contains(AtelierChatService.TRIGGERED_SKILL_HEADER + "« suivi du jour » : /suivi-hebdo")
                .contains("ÉTAPES_DU_SUIVI");
        assertThat(agentProvider.lastRequest.system()).doesNotContain("ÉTAPES_DU_SUIVI");
        assertThat(steps).anySatisfy(step -> {
            assertThat(step.type()).isEqualTo("skill");
            assertThat(step.path()).startsWith("skill suivi-hebdo chargé par « suivi du jour » · 15 caractères");
        });
    }

    // ------------------------------------------------------------------ F-296 / SF-296-04

    private void history() {
        java.time.OffsetDateTime t = java.time.OffsetDateTime.now().minusHours(1);
        when(messageRepository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(workspaceId, userId)).thenReturn(List.of(
                AtelierMessage.builder().id(UUID.randomUUID()).workspaceId(workspaceId).userId(userId).role("USER")
                        .content("ANCIENNE_QUESTION").createdAt(t).build(),
                AtelierMessage.builder().id(UUID.randomUUID()).workspaceId(workspaceId).userId(userId)
                        .role("ASSISTANT").content("ANCIENNE_REPONSE").createdAt(t.plusMinutes(1)).build()));
        SkillEntry entry = new SkillEntry("suivi-hebdo", ".claude/skills/suivi-hebdo.md", "", "POSTE");
        when(skills.skillForTrigger(eq(userId), eq(workspace), eq("suivi du jour")))
                .thenReturn(Optional.of("suivi-hebdo"));
        when(skills.load(eq(userId), eq(workspace), eq("suivi-hebdo")))
                .thenReturn(Optional.of(new SkillCatalogService.LoadedSkill(entry, "ÉTAPES_DU_SUIVI")));
    }

    @Test
    void aTriggeredRoutineStartsFromAFreshContext() {
        history();
        agentProvider.enqueueFinal("ok");

        service.chat(userId, workspaceId, "suivi du jour");

        assertThat(String.valueOf(agentProvider.lastRequest.messages())).contains("ÉTAPES_DU_SUIVI")
                .doesNotContain("ANCIENNE_QUESTION").doesNotContain("ANCIENNE_REPONSE");
    }

    @Test
    void aSlashInvocationAndTheKillSwitchKeepTheHistory() {
        history();
        agentProvider.enqueueFinal("ok");
        service.chat(userId, workspaceId, "/suivi-hebdo fais-le");
        assertThat(String.valueOf(agentProvider.lastRequest.messages())).contains("ANCIENNE_REPONSE");

        service.setRoutineFreshContext(false);
        agentProvider.enqueueFinal("ok");
        service.chat(userId, workspaceId, "suivi du jour");
        assertThat(String.valueOf(agentProvider.lastRequest.messages())).contains("ANCIENNE_REPONSE");
    }

    // ------------------------------------------------------------------ F-296 / SF-296-05

    @Test
    void aSkillDeclaringSubjectsRunsOnePassPerSubjectThenAggregatesTheResultsAsIs() {
        history();
        SkillEntry entry = new SkillEntry("suivi-hebdo", ".claude/skills/suivi-hebdo.md", "", "POSTE");
        when(skills.load(eq(userId), eq(workspace), eq("suivi-hebdo"))).thenReturn(Optional.of(
                new SkillCatalogService.LoadedSkill(entry, "---\nsujets: [appsec, mercury]\n---\nÉTAPES_DU_SUIVI")));
        List<List<String>> asked = new java.util.ArrayList<>();
        service.setSubjectPasses((u, launch, skill, content, subjects, cap, progress) -> {
            asked.add(subjects);
            progress.accept("passage « appsec » : fait");
            return List.of(new SubjectPasses.Pass("appsec", true, null, "fait: SECU-1597", java.math.BigDecimal.ONE),
                    SubjectPasses.Pass.incomplete("mercury", "sujet occupé, un tour y tourne déjà"));
        });
        agentProvider.enqueueFinal("agrégé");

        service.chat(userId, workspaceId, "suivi du jour");

        assertThat(asked).containsExactly(List.of("appsec", "mercury"));
        assertThat(String.valueOf(agentProvider.lastRequest.messages())).contains("ÉTAPES_DU_SUIVI")
                .contains("### Sujet « appsec » — fait\nfait: SECU-1597")
                .contains("INCOMPLET (sujet occupé, un tour y tourne déjà)")
                .doesNotContain("ANCIENNE_REPONSE");
        assertThat(agentProvider.lastRequest.system()).doesNotContain("SECU-1597");
    }

    // ------------------------------------------------------------------ F-301 / SF-301-02

    private void suiviDeclaring(String header) {
        history();
        SkillEntry entry = new SkillEntry("suivi-hebdo", ".claude/skills/suivi-hebdo.md", "", "POSTE");
        when(skills.load(eq(userId), eq(workspace), eq("suivi-hebdo"))).thenReturn(Optional.of(
                new SkillCatalogService.LoadedSkill(entry, "---\n" + header + "\n---\nÉTAPES_DU_SUIVI")));
    }

    @Test
    void onlyTheChosenSubjectsArePassedAndTheAggregationSaysWhichWereNot() {
        suiviDeclaring("sujets: [appsec, mercury, waf]");
        List<List<String>> asked = new java.util.ArrayList<>();
        service.setSubjectPasses((u, launch, skill, content, subjects, cap, progress) -> {
            asked.add(subjects);
            return List.of(new SubjectPasses.Pass("appsec", true, null, "fait: SECU-1597", java.math.BigDecimal.ONE));
        });
        agentProvider.enqueueFinal("agrégé");

        service.chat(userId, workspaceId, SubjectSelection.attach("suivi du jour", List.of("appsec")));

        assertThat(asked).containsExactly(List.of("appsec"));
        String messages = String.valueOf(agentProvider.lastRequest.messages());
        assertThat(messages).contains("### Sujet « appsec » — fait\nfait: SECU-1597")
                .contains("suivi sur 1 sujets sur 3 (appsec)")
                .contains("non suivis aujourd'hui : mercury, waf")
                .doesNotContain(SubjectSelection.MARK);
        assertThat(agentProvider.lastRequest.system()).doesNotContain("non suivis");
        // La marque n'atteint pas la base : le message rangé est la parole de l'utilisateur.
        org.mockito.ArgumentCaptor<AtelierMessage> saved = org.mockito.ArgumentCaptor.forClass(AtelierMessage.class);
        org.mockito.Mockito.verify(messageRepository, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        assertThat(saved.getAllValues()).allSatisfy(m -> assertThat(m.getContent()).doesNotContain(SubjectSelection.MARK));
        assertThat(saved.getAllValues()).anySatisfy(m -> assertThat(m.getContent()).isEqualTo("suivi du jour"));
    }

    @Test
    void withoutSelectionTheAggregationNoteIsUnchanged() {
        suiviDeclaring("sujets: [appsec, mercury]");
        List<List<String>> asked = new java.util.ArrayList<>();
        List<SubjectPasses.Pass> passes = List.of(
                new SubjectPasses.Pass("appsec", true, null, "fait: A", java.math.BigDecimal.ONE),
                new SubjectPasses.Pass("mercury", true, null, "fait: M", java.math.BigDecimal.ONE));
        service.setSubjectPasses((u, launch, skill, content, subjects, cap, progress) -> {
            asked.add(subjects);
            return passes;
        });
        agentProvider.enqueueFinal("agrégé");

        service.chat(userId, workspaceId, "suivi du jour");

        assertThat(asked).containsExactly(List.of("appsec", "mercury"));
        String messages = String.valueOf(agentProvider.lastRequest.messages());
        assertThat(messages).contains(SubjectPasses.aggregationNote("suivi-hebdo", passes))
                .doesNotContain("Choix de l'utilisateur au lancement");
    }

    @Test
    void theControlCommandReceivesTheFollowedSubjects() {
        workspace.setName("reporting-securite");
        suiviDeclaring("sujets: [appsec, reporting-securite, waf]\nsortie:\n  controle: python3 c.py --sujets={sujets}");
        service.setSubjectPasses((u, launch, skill, content, subjects, cap, progress) -> List.of());
        fr.claudegateway.atelier.skills.OutputContractGate gate =
                org.mockito.Mockito.mock(fr.claudegateway.atelier.skills.OutputContractGate.class);
        org.mockito.ArgumentCaptor<fr.claudegateway.atelier.skills.SkillOutputContract> contract =
                org.mockito.ArgumentCaptor.forClass(fr.claudegateway.atelier.skills.SkillOutputContract.class);
        when(gate.check(any(), any(), contract.capture(), any(), any(), any())).thenReturn(List.of());
        service.setOutputContractGate(gate);
        agentProvider.enqueueFinal("agrégé");

        service.chat(userId, workspaceId, SubjectSelection.attach("suivi du jour", List.of("appsec")));

        // Le sujet de lancement, décoché ou non, est suivi par l'agrégation elle-même.
        assertThat(contract.getValue().control()).isEqualTo("python3 c.py --sujets=appsec,reporting-securite");
    }

    @Test
    void subjectsDeclaredForAnotherTriggerLaunchNoPass() {
        history();
        SkillEntry entry = new SkillEntry("suivi-hebdo", ".claude/skills/suivi-hebdo.md", "", "POSTE");
        when(skills.load(eq(userId), eq(workspace), eq("suivi-hebdo"))).thenReturn(Optional.of(
                new SkillCatalogService.LoadedSkill(entry,
                        "---\nsujets:\n  point hebdo: [appsec]\n---\nÉTAPES_DU_SUIVI")));
        service.setSubjectPasses((u, launch, skill, content, subjects, cap, progress) -> {
            throw new AssertionError("« suivi du jour » n'a pas de sujets");
        });
        agentProvider.enqueueFinal("ok");

        service.chat(userId, workspaceId, "suivi du jour");

        assertThat(String.valueOf(agentProvider.lastRequest.messages())).contains("ÉTAPES_DU_SUIVI")
                .doesNotContain("Passages par sujet");
    }

    @Test
    void aPassTurnStartsFreshAndNeverLaunchesPasses() {
        history();
        SkillEntry entry = new SkillEntry("suivi-hebdo", ".claude/skills/suivi-hebdo.md", "", "POSTE");
        when(skills.load(eq(userId), eq(workspace), eq("suivi-hebdo"))).thenReturn(Optional.of(
                new SkillCatalogService.LoadedSkill(entry, "---\nsujets: [appsec]\n---\nÉTAPES_DU_SUIVI")));
        service.setSubjectPasses((u, launch, skill, content, subjects, cap, progress) -> {
            throw new AssertionError("un passage ne relance jamais de passages");
        });
        agentProvider.enqueueFinal("ok");

        service.chat(userId, workspaceId, SubjectPasses.demand("suivi-hebdo", "appsec", null));

        assertThat(String.valueOf(agentProvider.lastRequest.messages())).contains("ÉTAPES_DU_SUIVI")
                .doesNotContain("ANCIENNE_REPONSE");
    }

    @Test
    void aMessageThatIsNotATriggerLoadsNothing() {
        when(skills.skillForTrigger(any(), any(), any())).thenReturn(Optional.empty());
        agentProvider.enqueueFinal("ok");

        service.chat(userId, workspaceId, "fais le suivi du jour stp");

        assertThat(String.valueOf(agentProvider.lastRequest.messages()))
                .doesNotContain(AtelierChatService.TRIGGERED_SKILL_HEADER)
                .doesNotContain(AtelierChatService.INVOKED_SKILL_HEADER);
    }

    @Test
    void aTruncatedSkillIsSaidInTheTrace() {
        SkillEntry entry = new SkillEntry("suivi-hebdo", ".claude/skills/suivi-hebdo.md", "", "POSTE");
        SkillCatalogService.LoadedSkill loaded = new SkillCatalogService.LoadedSkill(entry, "x".repeat(20_000),
                21_234, "2059e3a1ffff");

        String label = AtelierChatService.skillLoadedLabel(loaded, null);

        assertThat(label).isEqualTo("skill suivi-hebdo chargé · 21 234 caractères · empreinte 2059e3a1"
                + " · TRONQUÉ à 20 000 caractères : la fin du skill n'est pas chargée");
    }

    @Test
    void anUnknownSlashLeavesTheMessageUntouched() {
        when(skills.load(any(), any(), any())).thenReturn(Optional.empty());
        agentProvider.enqueueFinal("ok");

        service.chat(userId, workspaceId, "/inconnu fais ceci");

        assertThat(String.valueOf(agentProvider.lastRequest.messages()))
                .doesNotContain(AtelierChatService.INVOKED_SKILL_HEADER);
    }

    @Test
    void theSkillToolIsOfferedOutsideTeams() {
        agentProvider.enqueueFinal("ok");
        service.chat(userId, workspaceId, "bonjour");
        assertThat(agentProvider.lastRequest.tools()).extracting(AgentTool::name)
                .contains(AtelierChatService.SKILL_TOOL_NAME);
    }

    @Test
    void theSkillToolReturnsTheContent() {
        SkillEntry entry = new SkillEntry("deploy", ".claude/skills/deploy.md", "", "SUJET");
        when(skills.load(eq(userId), eq(workspace), eq("deploy")))
                .thenReturn(Optional.of(new SkillCatalogService.LoadedSkill(entry, "CONTENU_DEPLOY")));
        agentProvider.enqueueToolCall(AtelierChatService.SKILL_TOOL_NAME, "nom", "deploy");
        agentProvider.enqueueFinal("ok");

        service.chat(userId, workspaceId, "déploie");

        assertThat(String.valueOf(agentProvider.lastRequest.messages())).contains("CONTENU_DEPLOY");
    }
}
