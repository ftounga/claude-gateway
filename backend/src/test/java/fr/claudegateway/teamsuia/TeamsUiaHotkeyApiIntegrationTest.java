package fr.claudegateway.teamsuia;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.OffsetDateTime;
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
    @Autowired private TeamsUiaCollectionRepository collectionRepository;

    private String adaToken;
    private RunnerHost host;
    private Workspace subject;
    private Workspace elsewhere;
    private String runnerToken;
    private String bobToken;
    private String otherRunnerToken;
    private UUID adaId;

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
        otherRunnerToken = tokenService.issue(ada.getId(), other.getId(), "poste-autre").clearToken();
        adaId = ada.getId();
    }

    // ------------------------------------------------------------------ F-285 / SF-285-03

    private TeamsUiaCollection seedCard(String status) {
        return collectionRepository.save(TeamsUiaCollection.builder().id(UUID.randomUUID()).userId(adaId)
                .workspaceId(subject.getId()).conversationKey("naima").title("Naïma Kherbouche")
                .origin(TeamsUiaCollection.ORIGIN_HOTKEY).status(status).includeAll(false).newCount(1).totalCount(1)
                .messagesJson("[{\"id\":\"m1\",\"author\":\"Naïma Kherbouche\",\"mine\":false,"
                        + "\"text\":\"Le lot 4\",\"links\":[],\"hasImage\":false,\"fresh\":true}]")
                .block("Conversation Teams « Naïma Kherbouche » — 1 nouveau message").depositsJson("[]")
                .createdAt(OffsetDateTime.now()).build());
    }

    @Test
    void laCarteEnAttenteSeListeSEcarteEtResteCloisonnee() throws Exception {
        TeamsUiaCollection card = seedCard(TeamsUiaCollection.STATUS_PENDING);
        String pending = "/api/workspaces/" + subject.getId() + "/teams-uia/pending";
        mockMvc.perform(as(get(pending), adaToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(card.getId().toString()))
                .andExpect(jsonPath("$[0].status").value("PENDING"))
                .andExpect(jsonPath("$[0].messages[0].author").value("Naïma Kherbouche"));
        // Un autre compte ne voit, ne valide ni n'écarte rien.
        mockMvc.perform(as(get(pending), bobToken)).andExpect(status().isNotFound());
        String validate = "/api/workspaces/" + subject.getId() + "/teams-uia/collections/" + card.getId() + "/validate";
        mockMvc.perform(as(post(validate), bobToken)).andExpect(status().isNotFound());
        mockMvc.perform(as(delete("/api/workspaces/" + subject.getId() + "/teams-uia/collections/" + card.getId()),
                bobToken)).andExpect(status().isNotFound());
        // Un autre poste du même compte ne valide pas une carte d'un sujet qui n'est pas le sien.
        mockMvc.perform(post("/api/runner/teams-uia/collections/" + card.getId() + "/validate").contextPath("/api")
                .header(TOKEN_HEADER, otherRunnerToken)).andExpect(status().isNotFound());

        // Écarter : rien de consommé, la carte quitte la liste.
        mockMvc.perform(as(delete("/api/workspaces/" + subject.getId() + "/teams-uia/collections/" + card.getId()),
                adaToken)).andExpect(status().isNoContent());
        mockMvc.perform(as(get(pending), adaToken)).andExpect(jsonPath("$.length()").value(0));
        // Une carte écartée ne se valide plus (ni depuis l'écran, ni depuis le poste).
        mockMvc.perform(as(post(validate), adaToken)).andExpect(status().isConflict());
        mockMvc.perform(runner(post("/api/runner/teams-uia/collections/" + card.getId() + "/validate")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.sent").value(false));
    }

    @Test
    void envoyerSansConfirmationSeRegleEtEstEteintParDefaut() throws Exception {
        mockMvc.perform(as(get(url()), adaToken)).andExpect(jsonPath("$.sendWithoutConfirm").value(false));
        mockMvc.perform(as(put(url()), adaToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"combo\":\"Ctrl+Alt+T\",\"workspaceId\":\"" + subject.getId()
                                + "\",\"sendWithoutConfirm\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sendWithoutConfirm").value(true));
        // Un ancien écran (sans le champ) ne l'éteint pas.
        mockMvc.perform(as(put(url()), adaToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"combo\":\"Ctrl+Alt+T\",\"workspaceId\":\"" + subject.getId() + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sendWithoutConfirm").value(true));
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
