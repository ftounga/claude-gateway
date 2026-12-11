package fr.claudegateway.atelier.journey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.dashboard.ChantierSnooze;
import fr.claudegateway.atelier.dashboard.ChantierSnoozeRepository;
import fr.claudegateway.atelier.dashboard.IdleChantierCloser;
import fr.claudegateway.auth.JwtService;
import fr.claudegateway.billing.PlanCode;
import fr.claudegateway.billing.Subscription;
import fr.claudegateway.billing.SubscriptionRepository;
import fr.claudegateway.billing.SubscriptionStatus;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * F-295 / SF-295-02 — <b>un chantier sans geste depuis 14 jours se ferme de lui-même</b>, sans rien perdre, et se
 * rouvre dans sa phase d'avant ; un chantier actif ou reporté n'est pas touché ; Bob ne rouvre rien chez Alice.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ChantierAutoCloseIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private WorkspaceRepository workspaceRepository;
    @Autowired
    private SubscriptionRepository subscriptionRepository;
    @Autowired
    private SubjectJourneyRepository journeyRepository;
    @Autowired
    private SubjectJourneyChantierRepository chantierRepository;
    @Autowired
    private SubjectJourneyEventRepository eventRepository;
    @Autowired
    private ChantierSnoozeRepository snoozeRepository;
    @Autowired
    private SubjectJourneyService service;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private JourneyToolExecutor journeyTools;
    @Autowired
    private IdleChantierCloser closer;

    private String aliceToken;
    private String bobToken;
    private String workspaceId;
    private UUID aliceId;

    @BeforeEach
    void setUp() throws Exception {
        snoozeRepository.deleteAll();
        eventRepository.deleteAll();
        chantierRepository.deleteAll();
        journeyRepository.deleteAll();
        workspaceRepository.deleteAll();
        subscriptionRepository.deleteAll();
        userRepository.deleteAll();
        aliceToken = tokenFor("alice-autoclose@ex.com");
        bobToken = tokenFor("bob-autoclose@ex.com");
        aliceId = userRepository.findByEmail("alice-autoclose@ex.com").orElseThrow().getId();
        workspaceId = createWorkspace(aliceToken);
    }

    private String tokenFor(String email) {
        User user = userRepository.save(User.builder().email(email).emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.USER).build());
        subscriptionRepository.save(Subscription.builder().userId(user.getId())
                .planCode(PlanCode.GOLD).status(SubscriptionStatus.ACTIVE).build());
        return jwtService.generateToken(user);
    }

    private String createWorkspace(String token) throws Exception {
        String body = mockMvc.perform(multipart("/api/workspaces").file(zip()).contextPath("/api")
                        .param("name", "Agenor").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    private static MockMultipartFile zip() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            zos.putNextEntry(new ZipEntry("README.md"));
            zos.write("hello".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return new MockMultipartFile("file", "project.zip", "application/zip", out.toByteArray());
    }

    private UUID ws() {
        return UUID.fromString(workspaceId);
    }

    private ResultActions getJourney(String token) throws Exception {
        return mockMvc.perform(get("/api/workspaces/" + workspaceId + "/journey").contextPath("/api")
                .header("Authorization", "Bearer " + token));
    }

    private ResultActions closedList(String token) throws Exception {
        return mockMvc.perform(get("/api/workspaces/" + workspaceId + "/journey/chantiers").contextPath("/api")
                .header("Authorization", "Bearer " + token));
    }

    private ResultActions post(String token, String path, String body) throws Exception {
        return mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/workspaces/" + workspaceId + "/journey/" + path).contextPath("/api")
                .contentType(MediaType.APPLICATION_JSON).content(body == null ? "{}" : body)
                .header("Authorization", "Bearer " + token));
    }

    private static JourneyPlan plan(String title) throws Exception {
        return JourneyPlan.fromToolInput(new ObjectMapper().readTree(
                "[{\"title\":\"" + title + "\",\"risk\":\"REVERSIBLE\"}]"));
    }

    /** Chantier 1 guidé jusqu'à l'Exécution, plan validé, puis un amendement non validé (rien ne doit se perdre). */
    private void chantierOneExecuting() throws Exception {
        mockMvc.perform(put("/api/workspaces/" + workspaceId + "/journey/mode").contextPath("/api")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"GUIDE\",\"title\":\"Ingress\"}")
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk());
        service.submitDiagnosis(aliceId, ws(), "cert expiré", "openssl", "ELEVEE");
        service.confirmDiagnosis(aliceId, ws());
        service.setPlan(aliceId, ws(), plan("Remplacer le certificat"));
        service.validatePlan(aliceId, ws(), null);
    }

    /** Vieillit la ligne du chantier {@code number} : aucun geste depuis {@code days} jours. */
    private void age(int number, int days) {
        SubjectJourneyChantier row = chantierRepository.findFirstByUserIdAndWorkspaceIdAndNumber(aliceId, ws(), number)
                .orElseThrow();
        row.setUpdatedAt(OffsetDateTime.now().minusDays(days));
        chantierRepository.save(row);
    }

    private SubjectJourneyChantier row(int number) {
        return chantierRepository.findFirstByUserIdAndWorkspaceIdAndNumber(aliceId, ws(), number).orElseThrow();
    }

    private List<SubjectJourneyEvent> events(String type) {
        return eventRepository.findAll().stream().filter(e -> type.equals(e.getType())).toList();
    }

    @Test
    @DisplayName("focus seul, 15 jours sans geste → fermé, phase notée, plan intact, journalisé ; sujet en Libre")
    void closesIdleFocus() throws Exception {
        chantierOneExecuting();
        String planBefore = row(1).getPlanJson();
        age(1, 15);

        assertThat(closer.run(OffsetDateTime.now())).isEqualTo(1);

        SubjectJourneyChantier closed = row(1);
        assertThat(closed.isOpen()).isFalse();
        assertThat(closed.isAutoClosed()).isTrue();
        assertThat(closed.getAutoClosedFrom()).isEqualTo(JourneyPhase.EXECUTION);
        assertThat(closed.getPlanJson()).isEqualTo(planBefore);
        assertThat(closed.getDiagnosis()).isEqualTo("cert expiré");
        assertThat(events(SubjectJourneyEvent.CHANTIER_AUTO_CLOSED)).singleElement()
                .satisfies(e -> {
                    assertThat(e.getUserId()).isEqualTo(aliceId);
                    assertThat(e.getDetail()).isEqualTo("chantier 1 · inactif depuis 15 j · phase EXECUTION");
                });
        getJourney(aliceToken).andExpect(jsonPath("$.mode", is("LIBRE")))
                .andExpect(jsonPath("$.gateClosed", is(false)));
        closedList(aliceToken).andExpect(jsonPath("$[0].number", is(1)))
                .andExpect(jsonPath("$[0].autoClosed", is(true)));
        // Idempotent : un second passage (un autre pod) ne ferme rien et n'écrit aucun second événement.
        assertThat(closer.run(OffsetDateTime.now())).isZero();
        assertThat(events(SubjectJourneyEvent.CHANTIER_AUTO_CLOSED)).hasSize(1);
    }

    @Test
    @DisplayName("un chantier inactif à côté ferme ; le focus actif reste au focus, sans être daté de maintenant")
    void closingFocusMovesFocus() throws Exception {
        chantierOneExecuting();
        post(aliceToken, "chantiers", "{\"title\":\"Migration DNS\"}").andExpect(status().isOk());
        age(1, 20);
        age(2, 2);
        OffsetDateTime secondBefore = row(2).getUpdatedAt();
        // Chantier 2 au focus : seul le 1 (ouvert à côté, inactif) ferme.
        assertThat(closer.run(OffsetDateTime.now())).isEqualTo(1);
        assertThat(row(1).isAutoClosed()).isTrue();
        getJourney(aliceToken).andExpect(jsonPath("$.mode", is("GUIDE")))
                .andExpect(jsonPath("$.chantier.number", is(2)))
                .andExpect(jsonPath("$.chantiers.length()", is(1)));
        assertThat(row(2).getUpdatedAt()).isEqualToIgnoringNanos(secondBefore);
    }

    @Test
    @DisplayName("le focus inactif ferme ; l'autre chantier ouvert prend le focus, le sujet reste guidé")
    void idleFocusHandsOver() throws Exception {
        chantierOneExecuting();
        post(aliceToken, "chantiers", "{\"title\":\"Migration DNS\"}").andExpect(status().isOk());
        age(2, 30);
        age(1, 1);
        assertThat(closer.run(OffsetDateTime.now())).isEqualTo(1);
        getJourney(aliceToken).andExpect(jsonPath("$.mode", is("GUIDE")))
                .andExpect(jsonPath("$.chantier.number", is(1)))
                .andExpect(jsonPath("$.phase", is("EXECUTION")));
        assertThat(row(2).getAutoClosedFrom()).isEqualTo(JourneyPhase.INVESTIGATION);
    }

    @Test
    @DisplayName("un geste il y a 13 jours, ou un rappel reporté, et le chantier reste ouvert")
    void activeOrSnoozedStaysOpen() throws Exception {
        chantierOneExecuting();
        age(1, 13);
        assertThat(closer.run(OffsetDateTime.now())).isZero();
        assertThat(row(1).isOpen()).isTrue();
        age(1, 40);
        snoozeRepository.save(ChantierSnooze.builder().userId(aliceId).workspaceId(ws()).chantierNumber(1)
                .snoozedUntil(OffsetDateTime.now().plusDays(3)).createdAt(OffsetDateTime.now())
                .updatedAt(OffsetDateTime.now()).build());
        assertThat(closer.run(OffsetDateTime.now())).isZero();
        assertThat(row(1).isOpen()).isTrue();
        assertThat(events(SubjectJourneyEvent.CHANTIER_AUTO_CLOSED)).isEmpty();
    }

    @Test
    @DisplayName("[Rouvrir] : phase d'avant, au focus, guidé ; le passage suivant ne le referme pas")
    void reopenByClick() throws Exception {
        chantierOneExecuting();
        age(1, 15);
        closer.run(OffsetDateTime.now());

        post(aliceToken, "chantiers/1/reopen", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.mode", is("GUIDE")))
                .andExpect(jsonPath("$.chantier.number", is(1)))
                .andExpect(jsonPath("$.phase", is("EXECUTION")))
                .andExpect(jsonPath("$.plan.steps[0].title", is("Remplacer le certificat")))
                .andExpect(jsonPath("$.gateClosed", is(false)));
        assertThat(row(1).isOpen()).isTrue();
        assertThat(row(1).getAutoClosedFrom()).isNull();
        assertThat(events(SubjectJourneyEvent.CHANTIER_REOPENED)).singleElement()
                .satisfies(e -> assertThat(e.getDetail()).isEqualTo("chantier 1 · clic"));
        assertThat(closer.run(OffsetDateTime.now())).isZero();
        closedList(aliceToken).andExpect(jsonPath("$.length()", is(0)));
    }

    @Test
    @DisplayName("rouvrir_chantier sur la demande écrite ; refus sans citation, en autonome, ou chantier clos à la main")
    void reopenByWordsAndRefusals() throws Exception {
        chantierOneExecuting();
        post(aliceToken, "chantiers", "{\"title\":\"Migration DNS\"}").andExpect(status().isOk());
        age(1, 15);
        closer.run(OffsetDateTime.now());
        Workspace workspace = workspaceRepository.findById(ws()).orElseThrow();
        ObjectMapper mapper = new ObjectMapper();

        JourneyToolExecutor.Outcome headless = journeyTools.execute(aliceId, workspace, JourneyToolCatalog.REOPEN_CHANTIER,
                mapper.readTree("{\"chantier\":1,\"user_words\":\"rouvre le chantier 1\"}"));
        assertThat(headless.error()).isTrue();
        JourneyToolExecutor.Outcome invented = journeyTools.execute(aliceId, workspace,
                JourneyToolCatalog.REOPEN_CHANTIER, mapper.readTree("{\"chantier\":1,\"user_words\":\"rouvre-le\"}"),
                JourneyToolExecutor.TurnContext.ofUser(List.of("où en est le DNS ?")));
        assertThat(invented.error()).isTrue();
        assertThat(row(1).isOpen()).isFalse();

        JourneyToolExecutor.Outcome out = journeyTools.execute(aliceId, workspace, JourneyToolCatalog.REOPEN_CHANTIER,
                mapper.readTree("{\"chantier\":1,\"user_words\":\"rouvre le chantier 1\"}"),
                JourneyToolExecutor.TurnContext.ofUser(List.of("Rouvre le chantier 1, on reprend l'ingress.")));
        assertThat(out.error()).isFalse();
        assertThat(out.content()).contains("Rouvert sur la demande de l'utilisateur").contains("Exécution");
        getJourney(aliceToken).andExpect(jsonPath("$.chantier.number", is(1)))
                .andExpect(jsonPath("$.chantiers.length()", is(2)));
        assertThat(events(SubjectJourneyEvent.CHANTIER_REOPENED)).singleElement()
                .satisfies(e -> assertThat(e.getDetail()).startsWith("chantier 1 · écrit « rouvre le chantier 1"));

        // Un chantier clos par l'utilisateur ne se rouvre pas ainsi ; un chantier ouvert non plus.
        post(aliceToken, "chantiers/2/close", null).andExpect(status().isOk());
        post(aliceToken, "chantiers/2/reopen", null).andExpect(status().isBadRequest());
        post(aliceToken, "chantiers/1/reopen", null).andExpect(status().isBadRequest());
        post(aliceToken, "chantiers/9/reopen", null).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("ISOLATION : Bob ne rouvre pas le chantier d'Alice ; la fermeture n'écrit que sous le compte de la ligne")
    void isolation() throws Exception {
        chantierOneExecuting();
        age(1, 15);
        closer.run(OffsetDateTime.now());
        post(bobToken, "chantiers/1/reopen", null).andExpect(status().isNotFound());
        assertThat(row(1).isOpen()).isFalse();
        assertThat(eventRepository.findAll()).allMatch(e -> aliceId.equals(e.getUserId()));
    }
}
