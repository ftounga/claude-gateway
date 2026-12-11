package fr.claudegateway.atelier.sujets;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.auth.JwtService;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/** F-292 / SF-292-04 — devenir, corbeille, restauration, historiques repris : par HTTP, isolés {@code user_id}. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SubjectArchiveApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository users;
    @Autowired private RunnerHostRepository hosts;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private WorkspaceService service;
    @Autowired private SubjectMergeService merger;
    @Autowired private JwtService jwt;

    private User alice;
    private User bob;
    private UUID host;

    @BeforeEach
    void setUp() {
        alice = seedUser();
        bob = seedUser();
        host = hosts.save(RunnerHost.builder().userId(alice.getId()).name("Poste").rootName("dev").os("linux")
                .shell("posix").elevated(false).lastSeenAt(OffsetDateTime.now()).build()).getId();
    }

    private User seedUser() {
        // ADMIN : le droit Forge est ouvert par défaut à l'administrateur (règle du service de droits).
        return users.save(User.builder().email("f292api-" + UUID.randomUUID() + "@example.com").emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.ADMIN).build());
    }

    private Workspace seed(String name) {
        return workspaces.save(Workspace.builder().userId(alice.getId()).name(name).hostId(host).projectPath(name)
                .executionTarget(WorkspaceExecutionTarget.RUNNER).build());
    }

    private String bearer(User user) {
        return "Bearer " + jwt.generateToken(user);
    }

    @Test
    @DisplayName("Corbeille : devenir TRASHED, liste du poste, restauration ; 404 pour autrui")
    void trashed() throws Exception {
        Workspace aemi = seed("pentest-aemi");
        service.trash(alice.getId(), aemi.getId());

        mockMvc.perform(get("/api/workspaces/" + aemi.getId() + "/devenir").contextPath("/api")
                        .header("Authorization", bearer(alice)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("TRASHED"))
                .andExpect(jsonPath("$.restoreUntil").exists());
        mockMvc.perform(get("/api/workspaces/corbeille").param("hostId", host.toString()).contextPath("/api")
                        .header("Authorization", bearer(alice)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("pentest-aemi"));
        mockMvc.perform(get("/api/workspaces/" + aemi.getId() + "/devenir").contextPath("/api")
                        .header("Authorization", bearer(bob)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/workspaces/corbeille").param("hostId", host.toString()).contextPath("/api")
                        .header("Authorization", bearer(bob)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(post("/api/workspaces/" + aemi.getId() + "/restaurer").contextPath("/api")
                        .header("Authorization", bearer(bob)))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/workspaces/" + aemi.getId() + "/restaurer").contextPath("/api")
                        .header("Authorization", bearer(alice)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("LIVE"));
    }

    @Test
    @DisplayName("Fusion : devenir MERGED avec la cible ; la cible liste ses historiques repris")
    void merged() throws Exception {
        Workspace opera = seed("pentest-opera");
        Workspace pentests = seed("pentests");
        merger.merge(alice.getId(), opera.getId(), pentests.getId());

        mockMvc.perform(get("/api/workspaces/" + opera.getId() + "/devenir").contextPath("/api")
                        .header("Authorization", bearer(alice)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("MERGED"))
                .andExpect(jsonPath("$.mergedIntoId").value(pentests.getId().toString()))
                .andExpect(jsonPath("$.mergedIntoName").value("pentests"));
        mockMvc.perform(get("/api/workspaces/" + pentests.getId() + "/historiques-repris").contextPath("/api")
                        .header("Authorization", bearer(alice)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("pentest-opera"));
        mockMvc.perform(get("/api/workspaces/" + pentests.getId() + "/historiques-repris").contextPath("/api")
                        .header("Authorization", bearer(bob)))
                .andExpect(status().isNotFound());
    }
}
