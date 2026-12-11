package fr.claudegateway.atelier.routine.bench;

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
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceSource;
import fr.claudegateway.auth.JwtService;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * F-296 / SF-296-01 — le banc de bout en bout : l'administrateur note ses réponses ; 403 pour un non-administrateur,
 * 404 pour la réponse d'un autre compte, 400 pour une requête vide ou un repère invalide.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RoutineBenchApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private AtelierMessageRepository messageRepository;
    @Autowired private JwtService jwtService;

    private String adminToken;
    private String bobToken;
    private UUID adminAnswer;
    private UUID otherAdminAnswer;
    private UUID adminQuestion;

    @BeforeEach
    void setUp() {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        User admin = save("admin-banc-" + tag + "@ex.com", UserRole.ADMIN);
        User other = save("autre-banc-" + tag + "@ex.com", UserRole.ADMIN);
        adminToken = jwtService.generateToken(admin);
        bobToken = jwtService.generateToken(save("bob-banc-" + tag + "@ex.com", UserRole.USER));
        adminAnswer = message(admin, "ASSISTANT", """
                **Pour toi**
                - AA4 : trouver les porteurs.
                ```message
                À : D.V.
                ECS-1838 : quelle date ?
                ```
                """);
        adminQuestion = message(admin, "USER", "suivi du jour");
        otherAdminAnswer = message(other, "ASSISTANT", "**Pour toi**\n- AA4");
    }

    private User save(String email, UserRole role) {
        return userRepository.save(User.builder().email(email).emailVerified(true)
                .provider(AuthProvider.LOCAL).role(role).build());
    }

    private UUID message(User owner, String role, String content) {
        Workspace workspace = workspaceRepository.save(Workspace.builder().userId(owner.getId())
                .name("banc-" + UUID.randomUUID().toString().substring(0, 6)).source(WorkspaceSource.ARCHIVE)
                .build());
        return messageRepository.save(AtelierMessage.builder().workspaceId(workspace.getId())
                .userId(owner.getId()).role(role).content(content).createdAt(OffsetDateTime.now()).build())
                .getId();
    }

    @Test
    void the_admin_scores_his_answer_against_the_fixture_of_10_12() throws Exception {
        mockMvc.perform(post("/admin/routines/bench").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fixture\":\"2026-12-10\",\"messageIds\":[\"" + adminAnswer + "\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(10))
                .andExpect(jsonPath("$.union.found").value(2))
                .andExpect(jsonPath("$.messages[0].score.found").value(2))
                .andExpect(jsonPath("$.missing.length()").value(8));
    }

    @Test
    void inline_cases_replace_the_fixture() throws Exception {
        mockMvc.perform(post("/admin/routines/bench").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cases\":[{\"id\":\"aa4\",\"label\":\"AA4\",\"kind\":\"ACTION\","
                                + "\"patterns\":[\"AA4\"]}],\"messageIds\":[\"" + adminAnswer + "\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.union.found").value(1));
    }

    @Test
    void the_fixture_can_be_read_back() throws Exception {
        mockMvc.perform(get("/admin/routines/bench/fixtures/2026-12-10")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cases.length()").value(10));
        mockMvc.perform(get("/admin/routines/bench/fixtures/inconnu")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void a_non_admin_is_refused() throws Exception {
        mockMvc.perform(post("/admin/routines/bench").header("Authorization", "Bearer " + bobToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fixture\":\"2026-12-10\",\"messageIds\":[\"" + adminAnswer + "\"]}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void another_account_answer_is_not_found() throws Exception {
        mockMvc.perform(post("/admin/routines/bench").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fixture\":\"2026-12-10\",\"messageIds\":[\"" + otherAdminAnswer + "\"]}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void bad_requests_are_refused_with_400() throws Exception {
        mockMvc.perform(post("/admin/routines/bench").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"fixture\":\"2026-12-10\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/admin/routines/bench").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fixture\":\"2026-12-10\",\"messageIds\":[\"" + adminQuestion + "\"]}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/admin/routines/bench").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cases\":[{\"id\":\"x\",\"kind\":\"ACTION\",\"patterns\":[\"(\"]}],"
                                + "\"messageIds\":[\"" + adminAnswer + "\"]}"))
                .andExpect(status().isBadRequest());
    }
}
