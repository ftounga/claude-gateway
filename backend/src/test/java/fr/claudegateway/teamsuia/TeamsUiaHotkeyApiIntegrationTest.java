package fr.claudegateway.teamsuia;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import fr.claudegateway.auth.JwtService;
import fr.claudegateway.runner.RunnerTokenService;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * Raccourci Teams du poste (F-283 / SF-283-04) sur la base de test : réglage depuis la carte (désactivé par
 * défaut, validation, isolation), lecture et appui côté runner (jeton du poste).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TeamsUiaHotkeyApiIntegrationTest {

    private static final String TOKEN_HEADER = "X-Runner-Token";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private RunnerHostRepository hostRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private RunnerTokenService tokenService;
    @Autowired private JwtService jwtService;

    private String adaToken;
    private RunnerHost host;
    private Workspace subject;
    private Workspace elsewhere;
    private String runnerToken;
    private String bobToken;

    @BeforeEach
    void setUp() {
        User ada = seedUser("ada-" + UUID.randomUUID() + "@example.com");
        adaToken = jwtService.generateToken(ada);
        RunnerHost h = RunnerHost.builder().userId(ada.getId()).name("EDENRED").rootName("dev").os("linux")
                .shell("posix").elevated(false).build();
        h.setRunnerCapabilities("files,teams-uia,teams-uia-hotkey");
        host = hostRepository.save(h);
        RunnerHost other = hostRepository.save(RunnerHost.builder().userId(ada.getId()).name("AUTRE").rootName("dev")
                .os("linux").shell("posix").elevated(false).build());
        subject = workspaceRepository.save(Workspace.builder().userId(ada.getId()).name("ER1J").hostId(host.getId())
                .projectPath("er1j").executionTarget(WorkspaceExecutionTarget.RUNNER).build());
        elsewhere = workspaceRepository.save(Workspace.builder().userId(ada.getId()).name("X").hostId(other.getId())
                .projectPath("x").executionTarget(WorkspaceExecutionTarget.RUNNER).build());
        runnerToken = tokenService.issue(ada.getId(), host.getId(), "poste-edenred").clearToken();
        bobToken = jwtService.generateToken(seedUser("bob-" + UUID.randomUUID() + "@example.com"));
    }

    @Test
    void desactiveParDefautPuisRegleEtLuParLeRunner() throws Exception {
        mockMvc.perform(as(get(url()), adaToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.combo").value("Ctrl+Alt+T"))
                .andExpect(jsonPath("$.supported").value(true))
                .andExpect(jsonPath("$.subjects[0].name").value("ER1J"));
        mockMvc.perform(runner(get("/api/runner/teams-uia/hotkey")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false));

        mockMvc.perform(as(put(url()), adaToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"combo\":\"ctrl + alt + y\",\"workspaceId\":\"" + subject.getId() + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.combo").value("Ctrl+Alt+Y"))
                .andExpect(jsonPath("$.workspaceId").value(subject.getId().toString()));
        mockMvc.perform(runner(get("/api/runner/teams-uia/hotkey")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.combo").value("Ctrl+Alt+Y"));
    }

    @Test
    void reglagesRefusesLisiblement() throws Exception {
        mockMvc.perform(as(put(url()), adaToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"combo\":\"T\",\"workspaceId\":\"" + subject.getId() + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Combinaison")));
        mockMvc.perform(as(put(url()), adaToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"combo\":\"Ctrl+Alt+T\",\"workspaceId\":\"" + elsewhere.getId() + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Ce sujet n'est pas sur ce poste."));
    }

    @Test
    void unAppuiSansReglageNEnvoieRienEtUnJetonInvalideEstRefuse() throws Exception {
        mockMvc.perform(runner(post("/api/runner/teams-uia/hotkey")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sent").value(false));
        mockMvc.perform(post("/api/runner/teams-uia/hotkey").contextPath("/api").header(TOKEN_HEADER, "faux"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void unAutreCompteNAtteintPasLeReglage() throws Exception {
        mockMvc.perform(as(get(url()), bobToken)).andExpect(status().isNotFound());
        mockMvc.perform(as(put(url()), bobToken).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false,\"combo\":\"Ctrl+Alt+T\"}")).andExpect(status().isNotFound());
    }

    private User seedUser(String email) {
        return userRepository.save(User.builder().email(email).emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.ADMIN).build());
    }

    private String url() {
        return "/api/runner-hosts/" + host.getId() + "/teams-uia/hotkey";
    }

    private MockHttpServletRequestBuilder runner(MockHttpServletRequestBuilder request) {
        return request.contextPath("/api").header(TOKEN_HEADER, runnerToken);
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String token) {
        return request.contextPath("/api").header("Authorization", "Bearer " + token);
    }
}
