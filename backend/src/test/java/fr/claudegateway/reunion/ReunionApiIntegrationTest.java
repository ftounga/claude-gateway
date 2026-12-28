package fr.claudegateway.reunion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.routine.SubjectRoutine;
import fr.claudegateway.atelier.routine.SubjectRoutineRepository;
import fr.claudegateway.auth.JwtService;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * F-306 / SF-306-01 — la fiche du matin de bout en bout : sujets possibles, programmation par la routine « Fiche
 * réunion », fiches captées puis lues, « Préparer maintenant » qui rend le refus d'un poste hors ligne ; isolation.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@org.springframework.context.annotation.Import(fr.claudegateway.agent.StubAiAgentProviderTestConfig.class)
class ReunionApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtService jwtService;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private RunnerHostRepository hostRepository;
    @Autowired private SubjectRoutineRepository routineRepository;
    @Autowired private MeetingBriefRepository briefRepository;
    @Autowired private MeetingBriefCapture capture;
    @Autowired private fr.claudegateway.agent.StubAiAgentProvider aiProvider;
    @Autowired private fr.claudegateway.atelier.promptsource.PromptSourceFileRepository promptSources;
    @Autowired private fr.claudegateway.account.AccountService accountService;

    private User alice;
    private String aliceToken;
    private User bob;
    private String bobToken;
    private Workspace paiement;
    private Workspace securite;
    private Workspace bobSubject;

    @BeforeEach
    void setUp() {
        routineRepository.deleteAll();
        briefRepository.deleteAll();
        alice = user("alice");
        aliceToken = jwtService.generateToken(alice);
        bob = user("bob");
        bobToken = jwtService.generateToken(bob);
        paiement = subject(alice, "paiement");
        securite = subject(alice, "securite");
        bobSubject = subject(bob, "secret-de-bob");
        workspaceRepository.save(Workspace.builder().userId(alice.getId()).name("bac-a-sable")
                .executionTarget(WorkspaceExecutionTarget.SANDBOX).build());
    }

    /** Le rôle ADMIN ouvre l'Atelier sans abonnement ; l'isolation, elle, ne connaît pas de rôle. */
    private User user(String name) {
        return user(name, UserRole.ADMIN);
    }

    private User user(String name, UserRole role) {
        return userRepository.save(User.builder().email("reunion-" + name + "-" + UUID.randomUUID() + "@example.com")
                .emailVerified(true).provider(AuthProvider.LOCAL).role(role).build());
    }

    private Workspace subject(User owner, String name) {
        RunnerHost host = hostRepository.save(RunnerHost.builder().userId(owner.getId()).name("poste-" + name)
                .rootName("dev").os("linux").shell("posix").elevated(false).lastSeenAt(OffsetDateTime.now())
                .build());
        return workspaceRepository.save(Workspace.builder().userId(owner.getId()).name(name).hostId(host.getId())
                .projectPath(name).executionTarget(WorkspaceExecutionTarget.RUNNER).build());
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String token) {
        return request.contextPath("/api").header("Authorization", "Bearer " + token);
    }

    @Test
    void listsOnlyTheSubjectsOnHostOfTheCaller() throws Exception {
        mockMvc.perform(as(get("/api/reunion/subjects"), aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].name").value("paiement"))
                .andExpect(jsonPath("$[0].scheduled").value(false))
                .andExpect(jsonPath("$[0].lastBrief").doesNotExist())
                .andExpect(jsonPath("$[1].name").value("securite"));
        mockMvc.perform(get("/api/reunion/subjects").contextPath("/api")).andExpect(status().isUnauthorized());
    }

    @Test
    void schedulingCreatesPausesAndReactivatesTheBriefRoutine() throws Exception {
        mockMvc.perform(as(put("/api/reunion/schedule"), aliceToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workspaceIds\":[\"" + paiement.getId() + "\"],\"runTime\":\"07:15\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].scheduled").value(true))
                .andExpect(jsonPath("$[0].runTime").value("07:15"))
                .andExpect(jsonPath("$[1].scheduled").value(false));
        List<SubjectRoutine> routines = routineRepository.findByUserIdAndWorkspaceIdOrderByCreatedAtAsc(alice.getId(),
                paiement.getId());
        assertThat(routines).hasSize(1);
        SubjectRoutine routine = routines.get(0);
        assertThat(routine.getName()).isEqualTo(MeetingBriefInstruction.ROUTINE_NAME);
        assertThat(routine.getInstruction()).isEqualTo(MeetingBriefInstruction.TEXT);
        assertThat(routine.getCadence().name()).isEqualTo("WEEKDAYS");
        assertThat(routine.getMaxRunUsd()).isEqualByComparingTo("3.00");
        assertThat(routine.isActive()).isTrue();

        mockMvc.perform(as(put("/api/reunion/schedule"), aliceToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workspaceIds\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].scheduled").value(false));
        assertThat(routineRepository.findById(routine.getId()).orElseThrow().isActive()).isFalse();

        mockMvc.perform(as(put("/api/reunion/schedule"), aliceToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workspaceIds\":[\"" + paiement.getId() + "\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].scheduled").value(true))
                .andExpect(jsonPath("$[0].runTime").value("07:30"));
        assertThat(routineRepository.count()).isEqualTo(1);
    }

    @Test
    void refusesAnotherUsersSubjectABadTimeAndAHostedTerminal() throws Exception {
        mockMvc.perform(as(put("/api/reunion/schedule"), aliceToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workspaceIds\":[\"" + bobSubject.getId() + "\"]}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(as(put("/api/reunion/schedule"), aliceToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workspaceIds\":[\"" + paiement.getId() + "\"],\"runTime\":\"25:00\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("reunion_invalid"));
        Workspace hosted = workspaceRepository.save(Workspace.builder().userId(alice.getId()).name("heberge")
                .executionTarget(WorkspaceExecutionTarget.SANDBOX).build());
        mockMvc.perform(as(post("/api/reunion/briefs/prepare"), aliceToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workspaceIds\":[\"" + hosted.getId() + "\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("routine_unsupported"));
        assertThat(routineRepository.count()).isZero();
    }

    @Test
    void capturedBriefsAreReadLatestFirstAndNeverByAnotherUser() throws Exception {
        capture.capture(alice.getId(), paiement, null, "```fiche-reunion\n# paiement — ancienne\n```");
        Thread.sleep(5);
        capture.capture(alice.getId(), paiement, null, "```fiche-reunion\n# paiement — du jour\n```");
        capture.capture(bob.getId(), bobSubject, null, "```fiche-reunion\n# secret\n```");

        mockMvc.perform(as(get("/api/reunion/briefs"), aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].subjectName").value("paiement"))
                .andExpect(jsonPath("$[0].content").value("# paiement — du jour"));
        mockMvc.perform(as(get("/api/reunion/subjects"), aliceToken))
                .andExpect(jsonPath("$[0].lastBrief.chars").value("# paiement — du jour".length()));
        mockMvc.perform(as(get("/api/reunion/briefs"), bobToken))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].content").value("# secret"));
    }

    @Test
    void prepareCreatesAPausedRoutineAndReportsAnOfflineHost() throws Exception {
        mockMvc.perform(as(post("/api/reunion/briefs/prepare"), aliceToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workspaceIds\":[\"" + securite.getId() + "\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].subjectName").value("securite"))
                .andExpect(jsonPath("$[0].started").value(false))
                .andExpect(jsonPath("$[0].code").value("routine_host_offline"));
        List<SubjectRoutine> routines = routineRepository.findByUserIdAndWorkspaceIdOrderByCreatedAtAsc(alice.getId(),
                securite.getId());
        assertThat(routines).hasSize(1);
        assertThat(routines.get(0).isActive()).isFalse();
        mockMvc.perform(as(post("/api/reunion/briefs/prepare"), aliceToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workspaceIds\":[]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void deletingAnAccountErasesItsBriefsOnly() {
        capture.capture(alice.getId(), paiement, null, "```fiche-reunion\n# paiement\n```");
        capture.capture(bob.getId(), bobSubject, null, "```fiche-reunion\n# secret\n```");

        accountService.deleteAccount(alice.getId());

        assertThat(briefRepository.findLatestOfEachSubject(alice.getId())).isEmpty();
        assertThat(briefRepository.findLatestOfEachSubject(bob.getId())).hasSize(1);
    }

    @Test
    void requiresASessionAndTheAtelierRight() throws Exception {
        String carol = jwtService.generateToken(user("carol", UserRole.USER));
        mockMvc.perform(get("/api/reunion/briefs").contextPath("/api")).andExpect(status().isUnauthorized());
        mockMvc.perform(as(get("/api/reunion/briefs"), carol)).andExpect(status().isForbidden());
        mockMvc.perform(as(put("/api/reunion/schedule"), carol).contentType(MediaType.APPLICATION_JSON)
                .content("{\"workspaceIds\":[]}")).andExpect(status().isForbidden());
    }

    @Test
    void askAnswersFromTheCallersBriefsOnly() throws Exception {
        aiProvider.reset();
        capture.capture(alice.getId(), paiement, null, "```fiche-reunion\n# paiement\n- 42 tickets (18/12, Jira)\n```");
        capture.capture(bob.getId(), bobSubject, null, "```fiche-reunion\n# secret de bob\n```");
        aiProvider.enqueueFinal("42 tickets (fait du 18/12).");

        mockMvc.perform(as(post("/api/reunion/ask"), aliceToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Combien de tickets ?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("42 tickets (fait du 18/12)."))
                .andExpect(jsonPath("$.found").value(true))
                .andExpect(jsonPath("$.sources.length()").value(1))
                .andExpect(jsonPath("$.sources[0].kind").value("FICHE"))
                .andExpect(jsonPath("$.sources[0].ofToday").value(true));
        assertThat(String.valueOf(aiProvider.lastRequest.messages())).contains("42 tickets").doesNotContain("secret de bob");

        aiProvider.reset();
        mockMvc.perform(as(post("/api/reunion/ask"), aliceToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Et chez Bob ?\",\"workspaceIds\":[\"" + bobSubject.getId() + "\"]}"))
                .andExpect(status().isNotFound());
        assertThat(aiProvider.lastRequest).isNull();
    }

    @Test
    void askFallsBackToTheStateFileAndRefusesAnEmptyQuestionOrAUserWithoutRight() throws Exception {
        aiProvider.reset();
        promptSources.save(fr.claudegateway.atelier.promptsource.PromptSourceFile.builder().userId(alice.getId())
                .hostId(securite.getHostId()).workspaceId(securite.getId()).path("STATE.md")
                .content("- audit prévu (17/12)").digest("d").observedAt(OffsetDateTime.now()).build());
        aiProvider.enqueueFinal("D'après STATE.md : audit prévu (fait du 17/12).");

        mockMvc.perform(as(post("/api/reunion/ask"), aliceToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Et l'audit ?\",\"workspaceIds\":[\"" + securite.getId() + "\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sources[0].kind").value("STATE"))
                .andExpect(jsonPath("$.notices[0]").value(org.hamcrest.Matchers.containsString("STATE.md lu le")));
        mockMvc.perform(as(post("/api/reunion/ask"), aliceToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\" \"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("reunion_invalid"));
        String carol = jwtService.generateToken(user("carole", UserRole.USER));
        mockMvc.perform(as(post("/api/reunion/ask"), carol).contentType(MediaType.APPLICATION_JSON)
                .content("{\"question\":\"ok ?\"}")).andExpect(status().isForbidden());
    }
}
