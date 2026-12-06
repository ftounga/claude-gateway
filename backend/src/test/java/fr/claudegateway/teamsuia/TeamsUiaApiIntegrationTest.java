package fr.claudegateway.teamsuia;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import fr.claudegateway.auth.JwtService;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * « Teams lisible » (F-283 / SF-283-02) de bout en bout sur la base de test : états sans appel au poste, test sur
 * un poste hors ligne, isolation entre comptes. Aucun runner n'est connecté.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TeamsUiaApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private RunnerHostRepository hostRepository;
    @Autowired private JwtService jwtService;

    private String adaToken;
    private RunnerHost windowsHost;
    private RunnerHost linuxHost;
    private String bobToken;

    @BeforeEach
    void setUp() {
        User ada = seedUser("ada-" + UUID.randomUUID() + "@example.com");
        adaToken = jwtService.generateToken(ada);
        windowsHost = seedHost(ada.getId(), "PC-ADA", "files,bash,teams-uia");
        linuxHost = seedHost(ada.getId(), "LINUX-ADA", "files,bash,teams-uia-off");
        User bob = seedUser("bob-" + UUID.randomUUID() + "@example.com");
        bobToken = jwtService.generateToken(bob);
    }

    @Test
    void lEtatSeDitSansAppelerLePoste() throws Exception {
        mockMvc.perform(as(get(url(windowsHost, "")), adaToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("OFFLINE"))
                .andExpect(jsonPath("$.message").value(TeamsUiaService.MSG_OFFLINE));
        mockMvc.perform(as(get(url(linuxHost, "")), adaToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("NOT_WINDOWS"));
    }

    @Test
    void leTestDUnPosteHorsLigneRendUnVerdictSansContenu() throws Exception {
        mockMvc.perform(as(post(url(windowsHost, "/test")), adaToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readable").value(false))
                .andExpect(jsonPath("$.code").value("offline"))
                .andExpect(jsonPath("$.messageCount").value(0));
    }

    @Test
    void unAutreCompteNeVoitNiNeTesteLePoste() throws Exception {
        mockMvc.perform(as(get(url(windowsHost, "")), bobToken)).andExpect(status().isNotFound());
        mockMvc.perform(as(post(url(windowsHost, "/test")), bobToken)).andExpect(status().isNotFound());
    }

    private User seedUser(String email) {
        return userRepository.save(User.builder().email(email).emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.ADMIN).build());
    }

    private RunnerHost seedHost(UUID userId, String name, String capabilities) {
        RunnerHost host = RunnerHost.builder().userId(userId).name(name).rootName("dev")
                .os("windows").shell("posix").elevated(false).build();
        host.setRunnerCapabilities(capabilities);
        return hostRepository.save(host);
    }

    private static String url(RunnerHost host, String suffix) {
        return "/api/runner-hosts/" + host.getId() + "/teams-uia" + suffix;
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String token) {
        return request.contextPath("/api").header("Authorization", "Bearer " + token);
    }
}
