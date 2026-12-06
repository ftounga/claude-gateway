package fr.claudegateway.teamsuia;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
 * Bouton « Teams » du sujet (F-283 / SF-283-03) sur la base de test : état par sujet, collecte d'un poste hors
 * ligne ⇒ 409 lisible, isolation entre comptes, mémoire cloisonnée (table de la migration 283-03).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TeamsUiaCollectApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private RunnerHostRepository hostRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private TeamsUiaSentMessageRepository sentRepository;
    @Autowired private JwtService jwtService;

    private User ada;
    private String adaToken;
    private Workspace subject;
    private Workspace sandbox;
    private String bobToken;

    @BeforeEach
    void setUp() {
        ada = seedUser("ada-" + UUID.randomUUID() + "@example.com");
        adaToken = jwtService.generateToken(ada);
        RunnerHost host = RunnerHost.builder().userId(ada.getId()).name("EDENRED").rootName("dev").os("linux")
                .shell("posix").elevated(false).build();
        host.setRunnerCapabilities("files,teams-uia");
        host = hostRepository.save(host);
        subject = workspaceRepository.save(Workspace.builder().userId(ada.getId()).name("ER1J").hostId(host.getId())
                .projectPath("er1j").executionTarget(WorkspaceExecutionTarget.RUNNER).build());
        sandbox = workspaceRepository.save(Workspace.builder().userId(ada.getId()).name("bac")
                .executionTarget(WorkspaceExecutionTarget.SANDBOX).build());
        bobToken = jwtService.generateToken(seedUser("bob-" + UUID.randomUUID() + "@example.com"));
    }

    @Test
    void etatParSujet() throws Exception {
        mockMvc.perform(as(get(url(subject, "")), adaToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("OFFLINE"));
        mockMvc.perform(as(get(url(sandbox, "")), adaToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("NO_HOST"));
    }

    @Test
    void collecteSurPosteHorsLigneRefuseeLisiblement() throws Exception {
        mockMvc.perform(as(post(url(subject, "/collect")), adaToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(TeamsUiaService.MSG_OFFLINE));
        mockMvc.perform(as(post(url(sandbox, "/collect")), adaToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(TeamsUiaCollectService.NO_HOST));
    }

    @Test
    void unAutreCompteNAtteintNiLeSujetNiSaMemoire() throws Exception {
        mockMvc.perform(as(get(url(subject, "")), bobToken)).andExpect(status().isNotFound());
        mockMvc.perform(as(post(url(subject, "/collect")), bobToken)).andExpect(status().isNotFound());

        sentRepository.save(TeamsUiaSentMessage.builder().id(UUID.randomUUID()).userId(ada.getId())
                .workspaceId(subject.getId()).conversationKey("david martin").messageId("17")
                .sentAt(OffsetDateTime.now()).build());
        assertThat(sentRepository.findMessageIds(ada.getId(), subject.getId(), "david martin")).containsExactly("17");
        assertThat(sentRepository.findMessageIds(UUID.randomUUID(), subject.getId(), "david martin")).isEmpty();
        assertThat(sentRepository.findMessageIds(ada.getId(), sandbox.getId(), "david martin")).isEmpty();
    }

    private User seedUser(String email) {
        return userRepository.save(User.builder().email(email).emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.ADMIN).build());
    }

    private static String url(Workspace workspace, String suffix) {
        return "/api/workspaces/" + workspace.getId() + "/teams-uia" + suffix;
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String token) {
        return request.contextPath("/api").header("Authorization", "Bearer " + token);
    }
}
