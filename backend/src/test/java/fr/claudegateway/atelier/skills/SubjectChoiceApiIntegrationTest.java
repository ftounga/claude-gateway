package fr.claudegateway.atelier.skills;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.SubjectPasses;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceSource;
import fr.claudegateway.auth.JwtService;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * F-301 / SF-301-02 — les sujets d'un déclencheur et le coût estimé d'un suivi, de bout en bout : montants calculés sur
 * les derniers passages réels pour l'administrateur, {@code null} pour un autre compte ; 404 sur le terminal d'autrui ;
 * 400 sans phrase.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SubjectChoiceApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private AtelierMessageRepository messageRepository;
    @Autowired private JwtService jwtService;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private SkillCatalogService skills;

    private User admin;
    private String adminToken;
    private String bobToken;
    private Workspace launch;
    private Workspace alarm;
    private Workspace bobTerminal;

    @BeforeEach
    void setUp() {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        admin = save("admin-sujets-" + tag + "@ex.com", UserRole.ADMIN);
        User bob = save("bob-sujets-" + tag + "@ex.com", UserRole.USER);
        adminToken = jwtService.generateToken(admin);
        bobToken = jwtService.generateToken(bob);
        UUID host = UUID.randomUUID();
        launch = terminal(admin, "reporting-securite", host);
        alarm = terminal(admin, "alarm4tech", host);
        terminal(admin, "vulnman", host);
        bobTerminal = terminal(bob, "reporting-securite", UUID.randomUUID());
        SkillEntry entry = new SkillEntry("suivi-hebdo", ".claude/skills/suivi-hebdo.md", "", "POSTE");
        when(skills.skillForTrigger(any(), any(), eq("suivi du jour"))).thenReturn(Optional.of("suivi-hebdo"));
        when(skills.load(any(), any(), eq("suivi-hebdo"))).thenReturn(Optional.of(new SkillCatalogService.LoadedSkill(
                entry, "---\nsujets:\n  suivi du jour: [alarm4tech, vulnman, reporting-securite]\n---\nétapes")));
        // Un suivi réel il y a deux jours : passage alarm4tech 1,50 $, agrégation 3,00 $.
        Instant t = Instant.now().minus(2, ChronoUnit.DAYS);
        message(alarm, SubjectPasses.demand("suivi-hebdo", "alarm4tech", null), t);
        usage(alarm, t.plusSeconds(120), "1.50");
        message(launch, "suivi du jour", t.plusSeconds(300));
        usage(launch, t.plusSeconds(900), "3.00");
    }

    private User save(String email, UserRole role) {
        return userRepository.save(User.builder().email(email).emailVerified(true)
                .provider(AuthProvider.LOCAL).role(role).build());
    }

    private Workspace terminal(User owner, String name, UUID host) {
        return workspaceRepository.save(Workspace.builder().userId(owner.getId()).name(name).hostId(host)
                .source(WorkspaceSource.ARCHIVE).build());
    }

    private void message(Workspace ws, String content, Instant at) {
        UUID id = messageRepository.save(AtelierMessage.builder().workspaceId(ws.getId()).userId(ws.getUserId())
                .role("USER").content(content).createdAt(OffsetDateTime.ofInstant(at, ZoneOffset.UTC)).build()).getId();
        // L'horodatage est posé à l'enregistrement : on le recule à la date du suivi simulé.
        jdbc.update("update atelier_messages set created_at = ? where id = ?", Timestamp.from(at), id);
    }

    private void usage(Workspace ws, Instant at, String costUsd) {
        jdbc.update("insert into usage_turns (id, user_id, workspace_id, input_tokens, output_tokens, cache_read_tokens,"
                + " cache_write_tokens, provider_cost_usd, pricing_fallback, web_search_requests, sandbox_seconds,"
                + " occurred_at, kind, origin, provider) values (?, ?, ?, 0, 0, 0, 0, ?, false, 0, 0, ?, 'TOUR',"
                + " 'GATEWAY', 'ANTHROPIC')", UUID.randomUUID(), ws.getUserId(), ws.getId(), new BigDecimal(costUsd),
                Timestamp.from(at));
    }

    @Test
    void the_admin_gets_the_declared_subjects_and_an_estimate_from_the_last_real_passes() throws Exception {
        mockMvc.perform(get("/workspaces/" + launch.getId() + "/skills/subjects").param("phrase", "suivi du jour")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skill").value("suivi-hebdo"))
                .andExpect(jsonPath("$.subjects.length()").value(3))
                .andExpect(jsonPath("$.subjects[0].name").value("alarm4tech"))
                .andExpect(jsonPath("$.subjects[0].measuredPasses").value(1))
                .andExpect(jsonPath("$.subjects[0].estimatedEur").isNumber())
                // vulnman n'a pas d'historique : la moyenne du poste.
                .andExpect(jsonPath("$.subjects[1].measuredPasses").value(0))
                .andExpect(jsonPath("$.subjects[1].estimatedEur").isNumber())
                // Le terminal de lancement est suivi par l'agrégation elle-même.
                .andExpect(jsonPath("$.subjects[2].launch").value(true))
                .andExpect(jsonPath("$.subjects[2].estimatedEur").doesNotExist())
                .andExpect(jsonPath("$.aggregationEur").isNumber())
                .andExpect(jsonPath("$.defaultPassEur").isNumber());
    }

    @Test
    void a_phrase_that_is_not_a_trigger_proposes_no_subject() throws Exception {
        mockMvc.perform(get("/workspaces/" + launch.getId() + "/skills/subjects").param("phrase", "bonjour")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subjects.length()").value(0));
    }

    @Test
    void amounts_are_never_sent_to_a_non_admin() throws Exception {
        mockMvc.perform(get("/workspaces/" + bobTerminal.getId() + "/skills/subjects").param("phrase", "suivi du jour")
                        .header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subjects.length()").value(3))
                .andExpect(jsonPath("$.subjects[0].estimatedEur").doesNotExist())
                .andExpect(jsonPath("$.aggregationEur").doesNotExist());
    }

    @Test
    void another_account_terminal_is_not_found() throws Exception {
        mockMvc.perform(get("/workspaces/" + launch.getId() + "/skills/subjects").param("phrase", "suivi du jour")
                        .header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void a_missing_or_too_long_phrase_is_refused() throws Exception {
        mockMvc.perform(get("/workspaces/" + launch.getId() + "/skills/subjects")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/workspaces/" + launch.getId() + "/skills/subjects").param("phrase", "x".repeat(201))
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());
    }
}
