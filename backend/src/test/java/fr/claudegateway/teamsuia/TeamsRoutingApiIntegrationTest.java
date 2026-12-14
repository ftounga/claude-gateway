package fr.claudegateway.teamsuia;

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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.auth.JwtService;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * F-300 / SF-300-01 sur la base de test : propositions depuis la mémoire réelle ({@code teams_uia_sent_messages}) et
 * les tickets cités dans les fils ({@code atelier_messages}), terminal du poste seulement, cloisonnées par compte.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TeamsRoutingApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private RunnerHostRepository hostRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private TeamsUiaSentMessageRepository sentRepository;
    @Autowired private TeamsUiaCollectionRepository collectionRepository;
    @Autowired private AtelierMessageRepository messageRepository;
    @Autowired private JwtService jwtService;

    private User ada;
    private String adaToken;
    private String bobToken;
    private Workspace central;
    private Workspace waf;
    private Workspace vulnman;
    private TeamsUiaCollection releve;

    @BeforeEach
    void setUp() {
        ada = seedUser("ada-" + UUID.randomUUID() + "@example.com");
        adaToken = jwtService.generateToken(ada);
        User bob = seedUser("bob-" + UUID.randomUUID() + "@example.com");
        bobToken = jwtService.generateToken(bob);
        RunnerHost host = hostRepository.save(RunnerHost.builder().userId(ada.getId()).name("EDENRED").rootName("dev")
                .os("windows").shell("powershell").elevated(false).build());
        central = workspaceRepository.save(Workspace.builder().userId(ada.getId()).name("Terminal du poste")
                .hostId(host.getId()).projectPath("").hostTerminal(true)
                .executionTarget(WorkspaceExecutionTarget.RUNNER).build());
        waf = subject(ada, host, "waf");
        vulnman = subject(ada, host, "vulnman");
        // Mémoire : « Projet WAF » a déjà été envoyée à waf.
        sentRepository.save(TeamsUiaSentMessage.builder().id(UUID.randomUUID()).userId(ada.getId())
                .workspaceId(waf.getId()).conversationKey("projet waf").messageId("0")
                .sentAt(OffsetDateTime.now().minusDays(2)).build());
        // Tickets : SECU-1597 n'est cité que dans vulnman.
        messageRepository.save(AtelierMessage.builder().workspaceId(vulnman.getId()).userId(ada.getId())
                .role("USER").content("Relancer SECU-1597 demain.").build());
        // Un autre compte, sur un sujet homonyme, cite et reçoit tout : jamais lu.
        RunnerHost bobHost = hostRepository.save(RunnerHost.builder().userId(bob.getId()).name("B").rootName("dev")
                .os("windows").shell("powershell").elevated(false).build());
        Workspace bobWaf = subject(bob, bobHost, "waf");
        messageRepository.save(AtelierMessage.builder().workspaceId(bobWaf.getId()).userId(bob.getId())
                .role("USER").content("ECS-77").build());
        String messages = "[{\"id\":\"1\",\"author\":\"Bob\",\"mine\":false,\"text\":\"On reprend\",\"links\":[],"
                + "\"hasImage\":false,\"fresh\":true,\"conversation\":\"Projet WAF\"},"
                + "{\"id\":\"2\",\"author\":\"Léa\",\"mine\":false,\"text\":\"SECU-1597 est rouvert\",\"links\":[],"
                + "\"hasImage\":false,\"fresh\":true,\"conversation\":\"Alertes\"},"
                + "{\"id\":\"3\",\"author\":\"Léa\",\"mine\":false,\"text\":\"ECS-77\",\"links\":[],"
                + "\"hasImage\":false,\"fresh\":true,\"conversation\":\"Divers\"}]";
        releve = collectionRepository.save(TeamsUiaCollection.builder().id(UUID.randomUUID()).userId(ada.getId())
                .workspaceId(central.getId()).conversationKey(TeamsUiaCollectService.UNREAD_KEY)
                .title("Conversations non lues (3)").origin(TeamsUiaCollection.ORIGIN_SUBJECT)
                .status(TeamsUiaCollection.STATUS_PREVIEW).newCount(3).totalCount(3).messagesJson(messages)
                .createdAt(OffsetDateTime.now()).build());
    }

    @Test
    void proposeDepuisLaMemoireEtLesTicketsEtRendLesMemesLignes() throws Exception {
        String url = "/api/workspaces/" + central.getId() + "/teams-routing/" + releve.getId();
        mockMvc.perform(as(get(url), adaToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proposals.length()").value(3))
                .andExpect(jsonPath("$.proposals[0].conversation").value("Projet WAF"))
                .andExpect(jsonPath("$.proposals[0].proposed.name").value("waf"))
                .andExpect(jsonPath("$.proposals[0].source").value("MEMOIRE"))
                .andExpect(jsonPath("$.proposals[1].proposed.name").value("vulnman"))
                .andExpect(jsonPath("$.proposals[1].source").value("TICKETS"))
                .andExpect(jsonPath("$.proposals[2].proposed").isEmpty())
                .andExpect(jsonPath("$.proposals[2].source").value("AUCUNE"))
                .andExpect(jsonPath("$.subjects.length()").value(2));
        // Idempotent : les mêmes lignes au second appel.
        String first = mockMvc.perform(as(get(url), adaToken)).andReturn().getResponse().getContentAsString();
        String second = mockMvc.perform(as(get(url), adaToken)).andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(second).isEqualTo(first);
    }

    @Test
    void refusHorsTerminalDuPosteEtCloisonnement() throws Exception {
        mockMvc.perform(as(get("/api/workspaces/" + waf.getId() + "/teams-routing/" + releve.getId()), adaToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("unread_central_only"));
        mockMvc.perform(as(get("/api/workspaces/" + central.getId() + "/teams-routing/" + releve.getId()), bobToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(as(get("/api/workspaces/" + central.getId() + "/teams-routing/" + UUID.randomUUID()),
                adaToken)).andExpect(status().isNotFound());
    }

    /** SF-300-02 — décider dépose une carte en attente dans le sujet ; réglages ; cloisonnement. */
    @Test
    void deciderDeposeUneCarteEnAttenteDansLeSujet() throws Exception {
        String base = "/api/workspaces/" + central.getId() + "/teams-routing/";
        String body = mockMvc.perform(as(get(base + releve.getId()), adaToken)).andReturn().getResponse()
                .getContentAsString();
        String wafProposal = com.jayway.jsonpath.JsonPath.read(body, "$.proposals[0].id");
        String other = com.jayway.jsonpath.JsonPath.read(body, "$.proposals[2].id");

        mockMvc.perform(as(post(base + releve.getId() + "/decide"), adaToken).contentType("application/json")
                .content("{\"choices\":[{\"proposalId\":\"" + wafProposal + "\",\"workspaceId\":\"" + waf.getId()
                        + "\"},{\"proposalId\":\"" + other + "\",\"workspaceId\":null}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proposals[0].decision").value("VALIDE"))
                .andExpect(jsonPath("$.proposals[0].deposited").value(true))
                .andExpect(jsonPath("$.proposals[2].decision").value("A_RANGER"))
                .andExpect(jsonPath("$.proposals[2].deposited").value(true));
        mockMvc.perform(as(get("/api/workspaces/" + central.getId() + "/teams-uia/pending"), adaToken))
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].title").value("Divers"));
        mockMvc.perform(as(get("/api/workspaces/" + waf.getId() + "/teams-uia/pending"), adaToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].title").value("Projet WAF"));

        // Un sujet d'un autre compte n'est jamais une destination ; un autre compte n'atteint rien.
        Workspace foreign = workspaceRepository.findAll().stream()
                .filter(w -> "waf".equals(w.getName()) && !w.getUserId().equals(ada.getId())).findFirst().orElseThrow();
        mockMvc.perform(as(post(base + releve.getId() + "/decide"), adaToken).contentType("application/json")
                .content("{\"choices\":[{\"proposalId\":\"" + other + "\",\"workspaceId\":\"" + foreign.getId()
                        + "\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_subject"));
        mockMvc.perform(as(post(base + releve.getId() + "/decide"), bobToken).contentType("application/json")
                .content("{\"choices\":[{\"proposalId\":\"" + other + "\",\"workspaceId\":null}]}"))
                .andExpect(status().isNotFound());

        mockMvc.perform(as(get(base + "settings"), adaToken)).andExpect(status().isOk())
                .andExpect(jsonPath("$.direct").value(false)).andExpect(jsonPath("$.autoProcess").value(false));
        mockMvc.perform(as(post(base + releve.getId() + "/direct"), adaToken)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("not_direct"));
        mockMvc.perform(as(put(base + "settings"), adaToken).contentType("application/json")
                .content("{\"direct\":true,\"autoProcess\":false}")).andExpect(status().isOk());
        mockMvc.perform(as(get(base + "settings"), adaToken)).andExpect(jsonPath("$.direct").value(true));
        mockMvc.perform(as(get(base + "settings"), bobToken)).andExpect(status().isNotFound());
    }

    /** SF-300-04 — traiter : rien à traiter ⇒ 409 ; hors terminal du poste ⇒ 409 ; autre compte ⇒ 404 ; état lisible. */
    @Test
    void traiterRefusLisiblesEtEtat() throws Exception {
        String base = "/api/workspaces/" + central.getId() + "/teams-routing/" + releve.getId() + "/process";
        mockMvc.perform(as(post(base), adaToken)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("nothing_to_process"));
        mockMvc.perform(as(get(base), adaToken)).andExpect(status().isOk())
                .andExpect(jsonPath("$.running").value(false));
        mockMvc.perform(as(post("/api/workspaces/" + waf.getId() + "/teams-routing/" + releve.getId() + "/process"),
                adaToken)).andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("unread_central_only"));
        mockMvc.perform(as(post(base), bobToken)).andExpect(status().isNotFound());
        mockMvc.perform(as(get(base), bobToken)).andExpect(status().isNotFound());
    }

    private Workspace subject(User owner, RunnerHost host, String name) {
        return workspaceRepository.save(Workspace.builder().userId(owner.getId()).name(name).hostId(host.getId())
                .projectPath(name).executionTarget(WorkspaceExecutionTarget.RUNNER).build());
    }

    private User seedUser(String email) {
        return userRepository.save(User.builder().email(email).emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.ADMIN).build());
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String token) {
        return request.contextPath("/api").header("Authorization", "Bearer " + token);
    }
}
