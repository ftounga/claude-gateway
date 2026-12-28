package fr.claudegateway.runner.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.auth.JwtService;
import fr.claudegateway.billing.PlanCode;
import fr.claudegateway.billing.Subscription;
import fr.claudegateway.billing.SubscriptionRepository;
import fr.claudegateway.billing.SubscriptionStatus;
import fr.claudegateway.runner.RunnerTokenRepository;
import fr.claudegateway.runner.RunnerTokenService;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * <b>Les process de fond, de bout en bout</b> (F-293 / SF-293-01) : le runner pousse son instantané sous son jeton,
 * le propriétaire le lit, un autre compte ne le voit jamais — même en nommant le poste.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BackgroundProcessApiIntegrationTest {

    private static final String RUNNER_URL = "/api/runner/processes";
    private static final String TOKEN_HEADER = "X-Runner-Token";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private RunnerHostRepository hostRepository;
    @Autowired private RunnerTokenRepository runnerTokenRepository;
    @Autowired private RunnerTokenService tokenService;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private BackgroundProcessRepository processRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private JwtService jwtService;

    private String veraJwt;
    private UUID veraUserId;
    private UUID veraHostId;
    private String veraRunnerToken;
    private String bobJwt;
    private UUID bobUserId;
    private UUID bobHostId;
    private String bobRunnerToken;

    @BeforeEach
    void setUp() {
        processRepository.deleteAll();
        workspaceRepository.deleteAll();
        runnerTokenRepository.deleteAll();
        hostRepository.deleteAll();
        subscriptionRepository.deleteAll();
        userRepository.deleteAll();
        SecurityContextHolder.clearContext();

        User vera = seedUser("vera-process@example.com");
        veraUserId = vera.getId();
        veraJwt = jwtService.generateToken(vera);
        veraHostId = hostRepository.save(RunnerHost.builder().userId(vera.getId()).name("EDENRED").build()).getId();
        veraRunnerToken = tokenService.issue(vera.getId(), veraHostId, "poste-vera").clearToken();

        User bob = seedUser("bob-process@example.com");
        bobUserId = bob.getId();
        bobJwt = jwtService.generateToken(bob);
        bobHostId = hostRepository.save(RunnerHost.builder().userId(bob.getId()).name("CAGIP").build()).getId();
        bobRunnerToken = tokenService.issue(bob.getId(), bobHostId, "poste-bob").clearToken();
    }

    private UUID seedWorkspace(UUID userId, UUID hostId, String name) {
        return workspaceRepository.save(Workspace.builder().userId(userId).name(name)
                .hostId(hostId).projectPath(name).executionTarget(WorkspaceExecutionTarget.RUNNER).build()).getId();
    }

    @Test
    @DisplayName("sans jeton runner, l'instantané est refusé en 401")
    void reportWithoutTokenIsUnauthorized() throws Exception {
        mockMvc.perform(post(RUNNER_URL).contextPath("/api").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"processes\":[]}"))
                .andExpect(status().isUnauthorized());
        assertThat(processRepository.count()).isZero();
    }

    @Test
    @DisplayName("sans corps, l'instantané est refusé en 400")
    void reportWithoutBodyIsBadRequest() throws Exception {
        mockMvc.perform(post(RUNNER_URL).contextPath("/api").header(TOKEN_HEADER, veraRunnerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("le runner pousse, le propriétaire lit : nom, étape, avancement, poste")
    void reportedProcessIsReadByOwner() throws Exception {
        mockMvc.perform(post(RUNNER_URL).contextPath("/api").header(TOKEN_HEADER, veraRunnerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"processes\":[{\"key\":\"file:toolu_1/audit-aws\",\"source\":\"FILE\","
                                + "\"name\":\"Audit AWS\",\"step\":\"Collecte IAM\",\"done\":12,\"total\":43,"
                                + "\"unit\":\"comptes\",\"tail\":[\"ok compte 12\"]},"
                                + "{\"key\":\"bad key with spaces\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stored").value(1));

        mockMvc.perform(get("/api/processes").contextPath("/api").header("Authorization", "Bearer " + veraJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.now").exists())
                .andExpect(jsonPath("$.processes", Matchers.hasSize(1)))
                .andExpect(jsonPath("$.processes[0].name").value("Audit AWS"))
                .andExpect(jsonPath("$.processes[0].state").value("RUNNING"))
                .andExpect(jsonPath("$.processes[0].done").value(12.0))
                .andExpect(jsonPath("$.processes[0].total").value(43.0))
                .andExpect(jsonPath("$.processes[0].hostName").value("EDENRED"))
                .andExpect(jsonPath("$.processes[0].tail[0]").value("ok compte 12"));
    }

    @Test
    @DisplayName("ISOLATION : un autre compte ne voit rien, même en nommant le poste ; son runner n'écrit que chez lui")
    void anotherAccountSeesNothing() throws Exception {
        mockMvc.perform(post(RUNNER_URL).contextPath("/api").header(TOKEN_HEADER, veraRunnerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"processes\":[{\"key\":\"file:toolu_1/audit-aws\"}]}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/processes").contextPath("/api").param("hostId", veraHostId.toString())
                        .header("Authorization", "Bearer " + bobJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processes", Matchers.hasSize(0)));

        // Le runner de Bob pousse la MÊME clé : elle est rangée chez Bob, jamais sur le poste de Vera.
        mockMvc.perform(post(RUNNER_URL).contextPath("/api").header(TOKEN_HEADER, bobRunnerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"processes\":[{\"key\":\"file:toolu_1/audit-aws\",\"state\":\"FAILED\"}]}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/processes").contextPath("/api").header("Authorization", "Bearer " + veraJwt))
                .andExpect(jsonPath("$.processes", Matchers.hasSize(1)))
                .andExpect(jsonPath("$.processes[0].state").value("RUNNING"));
    }

    @Test
    @DisplayName("un process en cours absent de l'instantané suivant est perdu de vue")
    void missingRunningProcessBecomesLost() throws Exception {
        mockMvc.perform(post(RUNNER_URL).contextPath("/api").header(TOKEN_HEADER, veraRunnerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"processes\":[{\"key\":\"bg:bash_1@1\",\"source\":\"BACKGROUND\"}]}"))
                .andExpect(status().isOk());
        mockMvc.perform(post(RUNNER_URL).contextPath("/api").header(TOKEN_HEADER, veraRunnerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"processes\":[]}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/processes").contextPath("/api").header("Authorization", "Bearer " + veraJwt))
                .andExpect(jsonPath("$.processes[0].state").value("LOST"))
                .andExpect(jsonPath("$.processes[0].endedAt").exists());
    }

    @Test
    @DisplayName("sans session, la lecture est refusée")
    void readWithoutSessionIsRefused() throws Exception {
        mockMvc.perform(get("/api/processes").contextPath("/api"))
                .andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("ISOLATION : « tout arrêter » sur le sujet d'un autre compte est refusé en 404")
    void stopAllOfAnotherAccountIsNotFound() throws Exception {
        UUID bobWorkspace = seedWorkspace(bobUserId, bobHostId, "sujet-bob");
        mockMvc.perform(post("/api/processes/stop-all").contextPath("/api")
                        .param("workspaceId", bobWorkspace.toString())
                        .header("Authorization", "Bearer " + veraJwt))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("sans session, « tout arrêter » est refusé")
    void stopAllWithoutSessionIsRefused() throws Exception {
        mockMvc.perform(post("/api/processes/stop-all").contextPath("/api")
                        .param("workspaceId", UUID.randomUUID().toString()))
                .andExpect(status().is4xxClientError());
    }

    private User seedUser(String email) {
        User user = userRepository.save(User.builder().email(email).emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.USER).build());
        subscriptionRepository.save(Subscription.builder().userId(user.getId()).planCode(PlanCode.GOLD_VIGIE)
                .status(SubscriptionStatus.ACTIVE).build());
        return user;
    }
}
